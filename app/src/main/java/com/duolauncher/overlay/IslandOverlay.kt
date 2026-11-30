package com.duolauncher.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.animation.ValueAnimator
import com.duolauncher.data.DuoState
import com.duolauncher.service.DuoNotificationListener
import kotlin.math.roundToInt

/**
 * 灵动岛窗口控制器。
 *
 * 参照 LiquidIsland 的两条关键做法：
 * 1) 窗口尺寸 = 内容尺寸（胶囊多大窗口就多大），不做全屏窗口——否则整屏触摸
 *    都会被窗口吃掉，状态栏、桌面手势全废；
 * 2) 渲染交给 [IslandView] 自己画，窗口只负责 `addView` / `updateViewLayout`。
 *
 * 展开时窗口先撑到「全宽 × 卡片高」再播形状动画，收起动画结束后才缩回胶囊大小，
 * 这样动画期间不会有画布裁切。
 */
object IslandOverlay {

    private var ctx: Context? = null
    private var wm: WindowManager? = null
    private var view: IslandView? = null
    private var attached = false
    private var expanded = false
    private var animator: ValueAnimator? = null

    /** 设置页「预览」用：临时显示演示内容，到点自动收回 */
    private var previewMode = false
    private var previewEndsAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var fakePos = 0L

    private val listener: (IslandState.Content?) -> Unit = { applyContent(it) }

    private val ticker = object : Runnable {
        override fun run() {
            val v = view ?: return
            if (!expanded) return
            if (previewMode) {
                fakePos = (fakePos + 500L).coerceAtMost(264_000L)
                v.posMs = fakePos
                v.durMs = 264_000L
                v.invalidate()
            } else {
                val snap = runCatching { DuoNotificationListener.snapshot() }.getOrNull()
                if (snap != null && snap.duration > 0) {
                    v.posMs = snap.positionNow()
                    v.durMs = snap.duration
                }
            }
            v.invalidate()
            handler.postDelayed(this, 500L)
        }
    }

    // ───────────────────────── 生命周期 ─────────────────────────

    /** 只在无障碍服务里调用 */
    fun ensure(context: Context) {
        ctx = context
        if (!DuoState.islandEnabled && !previewMode) {
            remove()
            return
        }
        if (attached) {
            refresh()
            IslandState.addListener(listener)
            return
        }
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val v = IslandView(context)
        bind(v)
        view = v
        val lp = pillParams(context)
        val added = runCatching { manager.addView(v, lp) }
        if (added.isFailure) {
            android.util.Log.w("IslandOverlay", "addView failed", added.exceptionOrNull())
            view = null
            return
        }
        wm = manager
        attached = true
        IslandState.addListener(listener)
    }

    /** 设置项变化后调用 */
    fun refresh() {
        val context = ctx ?: return
        if (!DuoState.islandEnabled && !previewMode) {
            remove()
            return
        }
        if (!attached) {
            ensure(context)
            return
        }
        val v = view ?: return
        val manager = wm ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        if (expanded) {
            lp.width = screenW(context)
            lp.height = v.cardHeightPx()
            lp.x = 0
            lp.y = 0
        } else {
            lp.width = v.pillWidthPx()
            lp.height = v.pillHeightPx()
            lp.x = pillX(context, lp.width)
            lp.y = pillY(context)
        }
        runCatching { manager.updateViewLayout(v, lp) }
        v.invalidate()
    }

    fun remove() {
        animator?.cancel()
        animator = null
        handler.removeCallbacksAndMessages(null)
        if (attached) {
            IslandState.removeListener(listener)
            runCatching { view?.let { wm?.removeView(it) } }
        }
        attached = false
        expanded = false
        view = null
        wm = null
        // ctx 留着：用户可能是在设置页拨开关，那一刻只有 refresh() 会被调用
    }

    // ───────────────────────── 内容 ─────────────────────────

    private fun bind(v: IslandView) {
        v.onTapPill = { toggleExpanded() }
        v.onCollapse = { collapse(false) }
        v.onOpenApp = { openApp() }
        v.onPlayPause = {
            if (previewMode) v.playing = !v.playing
            else IslandState.current?.action?.invoke()
        }
        v.onPrev = { if (!previewMode) DuoNotificationListener.skipPrevious() }
        v.onNext = { if (!previewMode) DuoNotificationListener.skipNext() }
        v.onSeek = { f ->
            if (previewMode) {
                fakePos = (264_000L * f).toLong()
                v.posMs = fakePos
                v.durMs = 264_000L
                v.invalidate()
            } else {
                val snap = runCatching { DuoNotificationListener.snapshot() }.getOrNull()
                if (snap != null && snap.duration > 0) {
                    DuoNotificationListener.seekTo((snap.duration * f).toLong())
                }
            }
        }
    }

    private fun applyContent(c: IslandState.Content?) {
        val v = view ?: return
        if (c == null) {
            // 内容没了只隐藏内容，不拆窗口：拆了下次得重新 addView，期间谁都点不到。
            // 但窗口还在屏幕上（状态栏中间那一块），必须设成不接收触摸，
            // 否则观感上「消失了的胶囊」照样把下拉通知栏、点状态栏的点击吃掉。
            if (expanded) collapse(true)
            v.visibility = View.GONE
            setTouchable(false)
            return
        }
        setTouchable(true)
        v.visibility = View.VISIBLE
        v.content = c
        val playing = if (previewMode) (c.key == "music" && v.playing) else DuoState.nowPlaying?.playing == true
        v.playing = playing
        if (expanded) {
            refreshCardHeight()
            if (playing) startTicker() else stopTicker()
        } else {
            // 音乐胶囊会收窄成「封面 + 频谱」，窗口宽度要跟着改，否则一边留一截透明
            val lp = v.layoutParams as? WindowManager.LayoutParams
            if (lp != null && (lp.width != v.pillWidthPx() || lp.height != v.pillHeightPx())) refresh()
        }
        v.invalidate()
    }

    /**
     * 内容为空时窗口还留着（避免反复 add/remove），但必须同时设成不接收触摸，
     * 否则屏幕顶部中间这一块会把状态栏的点击吞掉。
     */
    private fun setTouchable(on: Boolean) {
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val blocked = (lp.flags and flag) != 0
        if (on != blocked) return
        lp.flags = if (on) lp.flags and flag.inv() else lp.flags or flag
        v.layoutParams = lp
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun stopTicker() {
        handler.removeCallbacks(ticker)
    }

    // ───────────────────────── 展开 / 收起 ─────────────────────────

    fun toggleExpanded() {
        // 常驻态只有时间和电量，没有详情可展开
        if (IslandState.current?.key == "idle") return
        if (expanded) collapse(false) else expand()
    }

    private fun expand() {
        val v = view ?: return
        val manager = wm ?: return
        val c = ctx ?: return
        if (v.content == null) return
        expanded = true
        val lp = v.layoutParams as WindowManager.LayoutParams
        // 先撑满，再动画：动画期间画布不会把卡片裁掉
        lp.width = screenW(c)
        lp.height = v.cardHeightPx()
        lp.x = 0
        lp.y = 0
        runCatching { manager.updateViewLayout(v, lp) }

        animator?.cancel()
        animator = ValueAnimator.ofFloat(v.expand, 1f).apply {
            duration = 240
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { v.expand = it.animatedValue as Float }
            start()
        }
        if (v.playing) startTicker()
    }

    private fun collapse(instant: Boolean) {
        val v = view ?: return
        val manager = wm ?: return
        val c = ctx ?: return
        if (!expanded) {
            if (instant) { v.visibility = View.GONE }
            return
        }
        stopTicker()
        animator?.cancel()
        if (instant) {
            v.expand = 0f
            shrinkToPill(v, manager, c)
            expanded = false
            return
        }
        animator = ValueAnimator.ofFloat(v.expand, 0f).apply {
            duration = 200
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { v.expand = it.animatedValue as Float }
            doOnEndCompat { shrinkToPill(v, manager, c); expanded = false }
            start()
        }
    }

    /**
     * 收起：窗口缩回胶囊大小并挪到屏幕中间。
     *
     * `lp.x` 与宽高一起改，视图下一帧就按新尺寸重绘（`pillX()` 读的是视图自身宽度），
     * 不会出现「窗口还没挪、胶囊先画到最左边」的跳一下。
     */
    private fun shrinkToPill(v: IslandView, manager: WindowManager, c: Context) {
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = v.pillWidthPx()
        lp.height = v.pillHeightPx()
        lp.x = pillX(c, lp.width)
        lp.y = pillY(c)
        runCatching { manager.updateViewLayout(v, lp) }
        v.invalidate()
    }

    private fun refreshCardHeight() {
        val v = view ?: return
        val manager = wm ?: return
        val c = ctx ?: return
        if (!expanded) return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = screenW(c)
        lp.height = v.cardHeightPx()
        runCatching { manager.updateViewLayout(v, lp) }
    }

    private inline fun ValueAnimator.doOnEndCompat(crossinline block: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = block()
        })
    }

    // ───────────────────────── 窗口参数 ─────────────────────────

    private fun pillParams(context: Context): WindowManager.LayoutParams {
        val v = view
        val w = v?.pillWidthPx() ?: 450
        val h = v?.pillHeightPx() ?: 95
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pillX(context, w)
            y = pillY(context)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (android.os.Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun pillX(context: Context, width: Int): Int = (screenW(context) - width) / 2

    private fun pillY(context: Context): Int = (DuoState.islandTopDp * context.resources.displayMetrics.density).roundToInt()

    private fun screenW(context: Context): Int = context.resources.displayMetrics.widthPixels

    private fun openApp() {
        val c = IslandState.current ?: return
        val ok = runCatching {
            val pi = c.sessionIntent
            if (pi != null) {
                pi.send()
                true
            } else {
                val pkg = c.pkg
                val i = if (pkg != null) ctx?.packageManager?.getLaunchIntentForPackage(pkg) else null
                if (i != null) {
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx?.startActivity(i)
                    true
                } else false
            }
        }.getOrDefault(false)
        if (ok) collapse(true)
    }

    // ───────────────────────── 预览 ─────────────────────────

    /**
     * 设置页「预览灵动岛」：放一段演示内容，10 秒后自动退回真实状态。
     * 不依赖设备上有没有正在播放的音乐，方便调外观。
     */
    fun preview(context: Context) {
        ctx = context
        previewMode = true
        previewEndsAt = SystemClock.uptimeMillis() + 10_000L
        fakePos = 48_000L
        val v = view
        if (v != null) {
            v.playing = true
            v.posMs = fakePos
            v.durMs = 264_000L
        }
        if (!attached) {
            IslandState.publish(sampleContent())
            ensure(context)
        } else {
            view?.visibility = View.VISIBLE
            IslandState.publish(sampleContent())
        }
        if (!expanded) expand()
        handler.postDelayed({
            if (SystemClock.uptimeMillis() >= previewEndsAt) stopPreview()
        }, 10_000L)
    }

    private fun sampleContent() = IslandState.Content(
        key = "music",
        text = "晴天 · 预览模式",
        detail = "周杰伦",
        action = { },
        pkg = null,
        sessionIntent = null,
        art = IslandView.demoArt(),
        accent = Color.rgb(255, 76, 120)
    )

    private fun stopPreview() {
        previewMode = false
        fakePos = 0L
        IslandTriggers.recompute()
    }

    fun isPreviewing() = previewMode

    /** 窗口是否真的挂上去了（设置页诊断 / 自愈检查用） */
    fun isAttached(): Boolean = attached

    /**
     * 设置页显示的一行诊断：窗口到底挂没挂上、多大、什么内容。
     *
     * 「灵动岛不显示」时先看这行——未挂载说明无障碍服务没连上（覆盖层只能由服务添加），
     * 已挂载但隐藏说明内容被判成空了。比让用户反复截图快得多。
     */
    fun statusText(): String {
        val v = view ?: return "未挂载 · 无障碍服务未连接"
        val lp = v.layoutParams as? WindowManager.LayoutParams
        val size = if (lp != null) "${lp.width}×${lp.height}" else "?"
        val pos = if (lp != null) " (${lp.x},${lp.y})" else ""
        val state = if (v.visibility == View.VISIBLE) "显示" else "隐藏"
        val key = IslandState.current?.key ?: "无内容"
        val mode = when {
            previewMode -> "预览"
            expanded -> "展开"
            else -> "胶囊"
        }
        return "已挂载 $size$pos · $state · $mode · 内容=$key"
    }

    // ───────────────────────── 工具 ─────────────────────────

    /** 从封面里挑一个饱和度最高的色当强调色；取不到就返回 null */
    fun coverAccent(bitmap: Bitmap?): Int? {
        if (bitmap == null || bitmap.width == 0 || bitmap.height == 0) return null
        return runCatching {
            val small = Bitmap.createScaledBitmap(bitmap, 4, 4, true)
            var best = Color.TRANSPARENT
            var bestScore = -1f
            for (y in 0 until 4) for (x in 0 until 4) {
                val c = small.getPixel(x, y)
                val r = Color.red(c) / 255f
                val g = Color.green(c) / 255f
                val b = Color.blue(c) / 255f
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val sat = max - min
                val score = sat + max * 0.25f
                if (score > bestScore && max > 0.22f && sat > 0.12f) {
                    bestScore = score
                    best = c
                }
            }
            if (best == Color.TRANSPARENT) null else Color.rgb(
                Color.red(best).coerceIn(90, 255),
                Color.green(best),
                Color.blue(best)
            )
        }.getOrNull()
    }
}
