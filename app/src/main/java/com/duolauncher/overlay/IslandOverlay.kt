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
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.service.DuoNotificationListener
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 灵动岛窗口控制器。
 *
 * **两层窗口**（这是被实机教训换来的结构）：
 *
 * 1. **绘制层**：整屏宽 × 固定高，位置和尺寸从挂上那一刻起**再也不动**。
 *    内容（胶囊 / 展开卡）全在屏幕坐标系里画，胶囊居中、卡片从上往下落。
 * 2. **触摸层**：完全透明、不画任何东西，尺寸和位置跟着当前形状走（胶囊大小 / 整卡大小）。
 *
 * 为什么不能像以前那样用一个窗口「胶囊小、展开时撑成全宽」：这颗机器（以及不少
 * 定制 ROM）会把窗口的**几何变化**当成一段约 300ms 的窗口动画——位置和尺寸被系统
 * 慢慢插值，而客户端手里的 lp 已经是终值、日志里每一帧坐标都对。结果就是收起时
 * 胶囊先被拉到屏幕左上角、还被拉伸，再滑回中间，用户看到的就是「胶囊往左跳一下」。
 * 绘制层永不动、只有透明的触摸层在动，就彻底没有这个动画了。
 *
 * 触摸层不画东西（`render = false`），内容只用于算点击热区；它上面的手势语义和
 * 以前完全一致：点胶囊展开、点卡片空白/外面收起、点歌名开应用。
 */
object IslandOverlay {

    /** 绘制层高度（dp）：按最高的那张卡留够余量，挂上后不再变 */
    private const val CANVAS_H_DP = 240f

    /**
     * 卡片展开 / 收起动画的时长（毫秒）。
     *
     * 原来展开 240、收起 200。展开是「点一下胶囊 → 卡片出来」这条链路上的最后一段，
     * 前面还有一段双击判定要等，所以这里再慢就叠成「点了没反应」了。
     * 收到 180 / 150：观感上依然是从胶囊舒展开，但明显利落。
     */
    private const val EXPAND_MS = 180L
    private const val COLLAPSE_MS = 150L

    private var ctx: Context? = null
    private var wm: WindowManager? = null
    private var view: IslandView? = null
    private var touch: IslandView? = null
    private var attached = false
    private var expanded = false
    private var animator: ValueAnimator? = null

    /** 设置页「预览」用：临时显示演示内容，到点自动收回 */
    private var previewMode = false
    private var previewEndsAt = 0L

    /**
     * 屏幕亮着吗。
     *
     * 息屏之后覆盖层不需要再重绘——频谱、歌名滚动都是给人看的，
     * 屏幕黑着的时候每帧重画纯属把 CPU 唤醒（常驻耗电的大头）。
     * 状态由 ACTION_SCREEN_ON / OFF 广播维护，不在每帧去问 PowerManager
     * （那是一次跨进程调用，更不能每帧做）。
     */
    @Volatile
    var screenOn: Boolean = true
        private set

    /** 屏幕亮灭变化时调用：息屏时停掉重绘循环，亮屏时把它叫回来 */
    fun onScreenStateChanged(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        if (on) {
            // 亮屏：把重绘循环叫回来（息屏期间它是停着的）
            view?.invalidate()
            touch?.invalidate()
            if (expanded) startTicker()
        } else {
            // 息屏：进度条的 ticker 也没必要跑了（它要跨进程读播放位置）
            stopTicker()
        }
    }

    // ── 暂停后自动收起 ──
    /**
     * 胶囊是不是正被「自动收起」藏起来了。
     *
     * 收起来之后**窗口不拆**，只是绘制层 GONE、触摸层不接收触摸：
     * 拆窗口要重新 addView，中间谁都点不到。
     */
    private var autoHidden = false

    /** 收起来那一刻的内容指纹：内容没变就一直藏着，变了（切歌 / 暂停再播）就回来 */
    private var hiddenSig = ""

    /** 当前显示着的内容指纹 */
    private var shownSig = ""

    /** 暂停后延迟多少毫秒收起胶囊 */
    private const val PAUSE_HIDE_MS = 5_000L

    /** 「5 秒后收起」的计时是不是已经在跑（避免反复重置，导致永远收不起来） */
    private var pauseHidePending = false

    private val pauseHideRunnable = object : Runnable {
        override fun run() {
            if (previewMode) { pauseHidePending = false; return }
            if (!DuoState.islandEnabled) { pauseHidePending = false; return }
            if (IslandState.current == null) { pauseHidePending = false; return }
            // 这 5 秒里又恢复播放了 → 不收
            if (DuoState.nowPlaying?.playing == true) { pauseHidePending = false; return }
            pauseHidePending = false
            // 卡片开着也一起收：暂停了就说明用户不听了，弹窗留着没意义
            if (expanded) collapse(true, suppressPauseSync = true)
            autoHidden = true
            hiddenSig = shownSig
            view?.visibility = View.GONE
            setTouchable(false)
            android.util.Log.i("IslandDbg", "胶囊暂停 5 秒，自动收起")
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var fakePos = 0L

    /**
     * 内容瞬时为空时，卡片开着的那份宽限期（毫秒）。
     *
     * 切歌、播放器刷新状态都会让内容短暂变 null，等新内容到了又回来。
     * 取 1.2 秒：比实测的 ~0.6 秒抖动长一倍，又短到「App 真退了」时不会让卡片挂着不动。
     */
    private const val EMPTY_GRACE_MS = 1_200L

    /** 宽限期到点还是没内容：这时才真的把卡片收掉、胶囊藏起来 */
    private val emptyCollapse = object : Runnable {
        override fun run() {
            if (IslandState.current != null) return
            val v = view ?: return
            if (expanded) collapse(true)
            v.visibility = View.GONE
            setTouchable(false)
        }
    }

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
                    touch?.posMs = v.posMs
                    touch?.durMs = v.durMs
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

        // 绘制层：整屏宽 × 固定高，位置固定 (0,0)，不吃触摸
        val draw = IslandView(context)
        bind(draw)
        // 系统「强制所有应用深色」会在合成层把自绘悬浮窗反色（白胶囊变黑，2026-12-07 实机踩到），
        // 胶囊颜色是用户显式选的，不允许被系统改写。
        // isForceDarkAllowed 是 API 29+；低版本系统没有强制深色机制，跳过即正确
        if (android.os.Build.VERSION.SDK_INT >= 29) draw.isForceDarkAllowed = false
        val added = runCatching { manager.addView(draw, drawParams(context)) }
        if (added.isFailure) {
            android.util.Log.w("IslandOverlay", "addView(draw) failed", added.exceptionOrNull())
            return
        }

        // 触摸层：透明，先按胶囊大小挂上
        val t = IslandView(context)
        // isForceDarkAllowed 是 API 29+；低版本系统没有强制深色机制，跳过即正确
        if (android.os.Build.VERSION.SDK_INT >= 29) { t.isForceDarkAllowed = false }
        t.render = false
        // 展开进度跟着绘制层走，两层不再各记一份（见 IslandView.mirrorExpand）
        t.mirrorExpand = draw
        // 按压状态也由绘制层画（触摸层什么都不画）
        t.mirrorPress = draw
        bind(t)
        val touchLp = touchParams(context, draw, collapsed = true)
        val added2 = runCatching { manager.addView(t, touchLp) }
        if (added2.isFailure) {
            android.util.Log.w("IslandOverlay", "addView(touch) failed", added2.exceptionOrNull())
            runCatching { manager.removeView(draw) }
            return
        }

        view = draw
        touch = t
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
        // 透明度 / 配色变化：图层透明度直接同步，底色重画即可
        // 绘制层几何不动，只重画；只有「内容比画布还高」这种极端设置才补一次高度
        val need = canvasHeightPx(context)
        val lp = v.layoutParams as? WindowManager.LayoutParams
        if (lp != null && lp.height < need) {
            lp.height = need
            runCatching { wm?.updateViewLayout(v, lp) }
        }
        touchGeom(collapsed = !expanded)
        // 收藏态 / 歌词支持也跟着刷新：换歌后五角星实不实心、「词」字画不画都会变
        syncFavState()
        syncLyricSupport()
        v.invalidate()
    }

    fun remove() {
        animator?.cancel()
        animator = null
        handler.removeCallbacksAndMessages(null)
        if (attached) {
            IslandState.removeListener(listener)
            runCatching { touch?.let { wm?.removeView(it) } }
            runCatching { view?.let { wm?.removeView(it) } }
        }
        attached = false
        expanded = false
        view = null
        touch = null
        wm = null
        // ctx 留着：用户可能是在设置页拨开关，那一刻只有 refresh() 会被调用
    }

    // ───────────────────────── 内容 ─────────────────────────

    private fun bind(v: IslandView) {
        // 点按胶囊动作可配置：0 = 打开弹窗（默认），1 = 跳转播放的 APP（预览态仍只展开卡片）
        v.onTapPill = {
            android.util.Log.i("IslandDbg", "onTapPill preview=$previewMode act=${DuoState.islandTapAction}")
            if (!previewMode && DuoState.islandTapAction == 1) openApp() else toggleExpanded()
        }
        // 点右段：直接展开那一项的卡片（点录音就弹录音卡，带暂停 / 结束）
        v.onTapAlt = { if (!previewMode) expandAlt() }
        v.onCollapse = { collapse(false) }
        v.onOpenApp = { openApp() }
        v.onPlayPause = {
            android.util.Log.i("IslandDbg", "onPlayPause preview=$previewMode")
            if (previewMode) view?.let { it.playing = !it.playing }
            else IslandState.current?.action?.invoke()
            // 立刻同步播放态：
            // 1) 卡片里的播放/暂停图标立刻翻，不等播放器的回调；
            // 2) 暂停 → 启动「5 秒后收起」的计时（这条链路的触发点就是它）。
            syncPlaying()
        }
        v.onPrev = {
            android.util.Log.i("IslandDbg", "onPrev preview=$previewMode")
            if (!previewMode) DuoNotificationListener.skipPrevious()
        }
        v.onNext = {
            android.util.Log.i("IslandDbg", "onNext preview=$previewMode")
            if (!previewMode) DuoNotificationListener.skipNext()
        }
        v.onFavorite = {
            android.util.Log.i("IslandDbg", "onFavorite preview=$previewMode")
            if (!previewMode) {
                ctx?.let { DuoNotificationListener.toggleFavorite(it) }
                syncFavState()
            }
        }
        v.onLyric = {
            android.util.Log.i("IslandDbg", "onLyric preview=$previewMode")
            if (!previewMode) ctx?.let { DuoNotificationListener.openLyrics(it) }
        }
        v.onSeek = { f ->
            if (previewMode) {
                fakePos = (264_000L * f).toLong()
                view?.let {
                    it.posMs = fakePos
                    it.durMs = 264_000L
                    it.invalidate()
                }
            } else {
                val snap = runCatching { DuoNotificationListener.snapshot() }.getOrNull()
                if (snap != null && snap.duration > 0) {
                    DuoNotificationListener.seekTo((snap.duration * f).toLong())
                }
            }
        }
        // ── 胶囊手势 ──
        // 左滑 = 上一曲，右滑 = 下一曲
        v.onSwipe = { toRight ->
            android.util.Log.i("IslandDbg", "onSwipe right=$toRight preview=$previewMode")
            if (!previewMode) {
                if (toRight) DuoNotificationListener.skipNext() else DuoNotificationListener.skipPrevious()
            }
        }
        // 长按胶囊动作可配置：0 = 暂停音乐并关闭胶囊（默认，恢复播放了它会再出来），
        // 1 = 打开弹窗，2 = 跳转播放的 APP
        v.onLongPress = {
            val act = DuoState.islandLongPressAction
            android.util.Log.i("IslandDbg", "onLongPress preview=$previewMode act=$act")
            if (previewMode) {
                if (act == 1) toggleExpanded()
            } else when (act) {
                1 -> toggleExpanded()
                2 -> openApp()
                else -> pauseAndHide()
            }
        }
        // 碰一下就把「5 秒后收起」的计时重新对一次表（还在放就取消，已暂停就重新起 5 秒）
        v.onInteract = { syncPauseHide() }
    }

    /**
     * 播放 / 暂停状态同步到两层视图。
     *
     * 内容没变时 `publish` 会因相等判断直接跳过，`applyContent` 不会再被调用——
     * 播放键的图标就停在旧状态。这个方法专门补这一下。
     *
     * 顺带在这里处理「暂停 5 秒后收起胶囊」：**暂停时内容没变**，
     * `publish` 相等会跳过，`applyContent` 根本不会被调用，
     * 所以这个计时只能挂在播放态变化的地方。
     */
    fun syncPlaying() {
        val v = view ?: return
        val playing = if (previewMode) v.playing else DuoState.nowPlaying?.playing == true
        v.playing = playing
        touch?.playing = playing
        v.invalidate()
        onPlayingChanged(playing)
    }

    /**
     * 媒体状态变了（切歌 / 暂停 / 继续）：把胶囊叫醒。
     *
     * 「暂停后自动收起」把胶囊收掉之后，内容指纹没变的话 `publish` 会直接跳过，
     * 胶囊就再也回不来了（切歌能回来是因为内容变了、暂停再播能回来是因为
     * 播放态变了 —— 但这两种变化都要有人主动叫它一声）。
     */
    fun wakeUp() {
        val c = IslandState.current ?: return
        autoHidden = false
        hiddenSig = ""
        applyContent(c)
        syncPlaying()
    }

    /**
     * 长按胶囊：暂停播放，并把胶囊收起来。
     *
     * 之后**恢复播放了胶囊会再出来**（[IslandTriggers.dismissUntilPlaying] 负责这个），
     * 所以这里不用去管播放 App 的进程——用户要是想彻底关掉那个 App，
     * 自己从通知中心或者多任务里关就行，替他跳系统设置页反而是越俎代庖。
     *
     * 注意：**不动功能总开关**（`DuoState.islandEnabled`）。
     * 总开关是「音乐胶囊这个功能要不要用」，长按只是「这次别再冒出来了」。
     */
    private fun pauseAndHide() {
        val pkg = DuoState.nowPlaying?.packageName
        // 先暂停：暂停之后播放态变了，「有播放才显示」的判断才成立
        DuoNotificationListener.pausePlayback(pkg)
        // 收起胶囊：内容清空 + 记住这个包名，直到它真的又开始播
        IslandTriggers.dismissUntilPlaying(pkg)
        android.util.Log.i("IslandDbg", "长按胶囊：已暂停并收起胶囊 $pkg")
    }

    /**
     * 安排「暂停 5 秒后收起胶囊」。
     *
     * 只在**暂停**的时候计时：还在放歌时胶囊一直挂着（那是它的本职），
     * 暂停了就没必要占着屏幕，5 秒后自己收起来。
     */
    private fun schedulePauseHide() {
        cancelPauseHide()
        if (previewMode) return
        if (!DuoState.islandEnabled) return
        if (IslandState.current == null) return
        pauseHidePending = true
        handler.postDelayed(pauseHideRunnable, PAUSE_HIDE_MS)
    }

    /** 取消「5 秒后收起」的计时 */
    private fun cancelPauseHide() {
        handler.removeCallbacks(pauseHideRunnable)
        pauseHidePending = false
    }

    /**
     * 播放态变了：暂停 → 安排 5 秒后收起；恢复播放 → 取消计时。
     *
     * 已经在计时的话不重置（重置会让倒计时一直往后推，永远收不起来）。
     */
    private fun onPlayingChanged(playing: Boolean) {
        if (playing) cancelPauseHide() else if (!pauseHidePending) schedulePauseHide()
    }

    /**
     * 用户主动碰了胶囊一下：按当前播放态重新对一次表。
     *
     * 还在放 → 取消计时；已暂停 → **重新**起 5 秒（用户碰到了就是还想用它，
     * 给足时间）。这里会重置倒计时，跟 [onPlayingChanged] 的「不重置」是两种语义。
     */
    private fun syncPauseHide() {
        val playing = if (previewMode) view?.playing == true else DuoState.nowPlaying?.playing == true
        if (playing) cancelPauseHide() else schedulePauseHide()
    }

    private fun applyContent(c: IslandState.Content?) {
        val v = view ?: return
        if (c == null) {
            // 内容没了只隐藏，不拆窗口：拆了下次得重新 addView，期间谁都点不到。
            // 触摸层必须同时设成不接收触摸，否则屏幕顶部那一块会把状态栏的点击吃掉。
            cancelPauseHide()
            autoHidden = false
            hiddenSig = ""
            if (expanded) {
                // 切歌时播放器会短暂「报不出内容」（实测点下一曲后约 0.6 秒会来一次 null，
                // 然后新歌的内容才到）。以前这里立刻收起，表现就是「点切歌卡片自己关了」。
                // 卡片开着说明用户正在操作它，要关也是他自己关 —— 留一小段宽限期，
                // 期间有内容回来就当作什么都没发生，真的空了才收。
                handler.removeCallbacks(emptyCollapse)
                handler.postDelayed(emptyCollapse, EMPTY_GRACE_MS)
                return
            }
            v.visibility = View.GONE
            setTouchable(false)
            return
        }
        // 内容回来了：把「宽限期到点就收起」这颗定时炸弹拆掉
        if (expanded) handler.removeCallbacks(emptyCollapse)
        val playing = if (previewMode) (c.key == "music" && v.playing) else DuoState.nowPlaying?.playing == true
        val sig = contentSig(c, playing)
        if (autoHidden) {
            if (sig == hiddenSig) {
                // 还是同一首歌：继续藏着，不重新显示
                v.visibility = View.GONE
                setTouchable(false)
                return
            }
            // 内容变了（切歌 / 暂停再播）→ 重新出现
            autoHidden = false
            hiddenSig = ""
        }
        setTouchable(true)
        v.visibility = View.VISIBLE
        v.content = c
        // 展开的是第二活动时，内容变了要跟着换（录音计时每秒都在变）
        if (v.cardContent != null) v.cardContent = c?.alt
        touch?.content = c
        touch?.cardContent = v.cardContent
        v.playing = playing
        touch?.playing = playing
        // 收藏态与歌词支持：五角星实不实心、「词」字画不画，都跟着这两项走
        syncFavState()
        syncLyricSupport()
        if (expanded) {
            touchGeom(collapsed = false)
            if (playing) startTicker() else stopTicker()
        } else {
            // 胶囊宽度会随内容变（音乐紧凑条 / 普通胶囊），触摸层要跟着改
            touchGeom(collapsed = true)
        }
        shownSig = sig
        v.invalidate()
        // 播放态决定要不要安排「暂停 5 秒后收起」
        onPlayingChanged(playing)
    }

    /** 内容指纹：歌名 / 歌手 / 包名 + 播放态——变了就说明「还是同一首歌」这个前提不成立 */
    private fun contentSig(c: IslandState.Content, playing: Boolean): String =
        "${c.pkg ?: ""}|${c.text}|${c.detail}|$playing"

    /**
     * 收藏态同步：五角星已收藏画实心金色，没收藏画描边。
     *
     * 收藏的 key 是「包名|歌名|歌手」，换歌就换一把钥匙。
     */
    private fun syncFavState() {
        val np = DuoState.nowPlaying
        val fav = np != null && DuoState.mediaFavorites[DuoNotificationListener.favoriteKey(np)] == true
        view?.favorited = fav
        touch?.favorited = fav
    }

    /**
     * 歌词按钮是否画出来。
     *
     * 只有播放器自己暴露了歌词入口（网易云的 lyric 自定义 action）才有意义，
     * 不支持时按钮整个不画，五个键的间距保持不变。
     *
     * 预览模式例外：没有播放器时五键形态就少了一个，核对布局不方便，
     * 所以预览一律把「词」字画出来。
     */
    private fun syncLyricSupport() {
        val ok = previewMode || runCatching {
            DuoState.showLyricButton && DuoNotificationListener.hasLyricAction()
        }.getOrDefault(false)
        view?.lyricSupported = ok
        touch?.lyricSupported = ok
    }

    /**
     * 内容为空时窗口还留着（避免反复 add/remove），但触摸层必须同时设成不接收触摸，
     * 否则屏幕顶部中间这一块会把状态栏的点击吞掉。
     */
    private fun setTouchable(on: Boolean) {
        val t = touch ?: return
        val lp = t.layoutParams as? WindowManager.LayoutParams ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val blocked = (lp.flags and flag) != 0
        if (on != blocked) return
        lp.flags = if (on) lp.flags and flag.inv() else lp.flags or flag
        t.layoutParams = lp
        runCatching { wm?.updateViewLayout(t, lp) }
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
        // 按「画面上是不是展开着」判断，而不是按内部那个标志：
        // 标志可能和实际动画进度对不上（动画被打断），那时候按标志会把「展开」做成「收起」，
        // 看起来就是胶囊点了没反应。
        if (isCardOpen()) collapse(false) else expand()
    }

    /** 卡片现在是不是真的展开着（看实际动画进度，不看标志位） */
    private fun isCardOpen(): Boolean = (view?.expand ?: 0f) >= 0.5f

    private fun expand() {
        val v = view ?: return
        if (v.content == null) return
        // 先把上一段动画停掉：它的结束回调会把 expanded 改回去
        animator?.cancel()
        expanded = true
        // 卡片开着的时候不自动收起：用户正在用
        cancelPauseHide()

        // 动画先起，触摸层的几何随后再改。
        //
        // 触摸层撑到整卡是一次跨进程调用（updateViewLayout），而且这颗机器
        // 会把窗口几何变化当成一段约 300 毫秒的窗口动画。放在动画前面做，
        // 跨进程那一拍的等待就压在「卡片冒出来」之前——点一下胶囊要等它走完
        // 才看得到卡片。放到动画后面，卡片立刻就动起来了。
        animator = ValueAnimator.ofFloat(v.expand, 1f).apply {
            duration = EXPAND_MS
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                v.expand = it.animatedValue as Float
            }
            start()
        }
        // 触摸层先撑到整卡（它不画东西，怎么变都看不见）
        touchGeom(collapsed = false)
        if (v.playing) startTicker()
    }

    /**
     * 点胶囊右段：直接展开第二项的卡片。
     *
     * 两个活动时它们是两颗挨着的胶囊：点哪颗就展开哪颗——
     * 点录音直接弹录音卡（带暂停 / 结束），不用先交换主次再点开。
     */
    private fun expandAlt() {
        val v = view ?: return
        val alt = IslandState.current?.alt ?: return
        if (v.content == null) return
        v.cardContent = alt
        // 触摸层也要换成同一份内容，否则按钮命中会按主内容判（点不到）
        touch?.cardContent = alt
        if (!isCardOpen()) expand()
        else {
            touchGeom(collapsed = false)
            v.invalidate()
        }
    }

    /**
     * 收起卡片。
     *
     * [suppressPauseSync]：收起后要不要重新对一次「暂停 5 秒后收起」的表。
     * 「5 秒后收起」自己走的那条路要关掉——它已经把胶囊整个藏起来了，
     * 再对一次表会又把计时挂上，等于凭空多一次 5 秒后的无用动作。
     */
    private fun collapse(instant: Boolean, suppressPauseSync: Boolean = false) {
        val v = view ?: return
        handler.removeCallbacks(emptyCollapse)
        v.cardContent = null
        // 触摸层也要一起清：否则下一次展开时，它还按上一份「第二活动」的内容判点击，
        // 按钮命中会算错（表现为控制键点了没反应）。
        touch?.cardContent = null
        stopTicker()
        // 先停上一段动画（它的结束回调会顺手改标志），再把标志改过来
        animator?.cancel()
        expanded = false
        if (instant) {
            v.expand = 0f
            touchGeom(collapsed = true)
            // 收起只是回到胶囊形态，内容还在，不能把绘制层藏了：
            // 内容不变时 publish 会因相等判断跳过，applyContent 不会再被调用，
            // 绘制层就永远停在 GONE，胶囊再也不出现。
            v.visibility = View.VISIBLE
            // 收起后重新对一次表：还在放就取消计时，已暂停就重新起 5 秒
            if (!suppressPauseSync) syncPauseHide()
            return
        }
        animator = ValueAnimator.ofFloat(v.expand, 0f).apply {
            duration = COLLAPSE_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                v.expand = it.animatedValue as Float
            }
            doOnEndCompat {
                touchGeom(collapsed = true)
                // 回到胶囊形态了，重新对一次表
                if (!suppressPauseSync) syncPauseHide()
            }
            start()
        }
    }

    private inline fun ValueAnimator.doOnEndCompat(crossinline block: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = block()
        })
    }

    // ───────────────────────── 窗口参数 ─────────────────────────

    /**
     * 绘制层：整屏宽 × 固定高，挂在 (0,0)，永远不接收触摸也不会被移动。
     * 所有内容都按屏幕坐标画，所以这一层不需要任何几何变化。
     */
    private fun drawParams(context: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            screenW(context), canvasHeightPx(context),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            applyCutoutMode()
        }

    /**
     * 触摸层：完全透明，只负责接手势。尺寸/位置跟着当前形状走——
     * 它变形状看不见，所以系统想怎么动画都无所谓。
     */
    private fun touchParams(context: Context, v: IslandView, collapsed: Boolean): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            if (collapsed) v.pillWidthPx() else screenW(context),
            if (collapsed) v.pillHeightPx() else v.cardHeightPx(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (collapsed) (screenW(context) - v.pillWidthPx()) / 2 else 0
            y = if (collapsed) pillY(context) else 0
            applyCutoutMode()
        }

    private fun touchGeom(collapsed: Boolean) {
        val t = touch ?: return
        val v = view ?: return
        val manager = wm ?: return
        val context = ctx ?: return
        val lp = t.layoutParams as? WindowManager.LayoutParams ?: return
        val newW: Int
        val newH: Int
        val newX: Int
        val newY: Int
        if (collapsed) {
            newW = v.pillWidthPx()
            newH = v.pillHeightPx()
            newX = (screenW(context) - newW) / 2
            newY = pillY(context)
        } else {
            newW = screenW(context)
            newH = v.cardHeightPx()
            newX = 0
            newY = 0
        }
        // 尺寸没变就别动窗口：updateViewLayout 是一次跨进程调用，
        // 内容一变就被调一次的话，光这一项就够吃电了。
        if (lp.width == newW && lp.height == newH && lp.x == newX && lp.y == newY) return
        lp.width = newW
        lp.height = newH
        lp.x = newX
        lp.y = newY
        t.layoutParams = lp
        runCatching { manager.updateViewLayout(t, lp) }
    }

    private fun WindowManager.LayoutParams.applyCutoutMode() {
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }


    /** 绘制层高度：固定值，但要盖得住「离顶距离 + 胶囊高度」这种极端设置 */
    private fun canvasHeightPx(context: Context): Int {
        val dm = context.resources.displayMetrics
        val base = (CANVAS_H_DP * dm.density).roundToInt()
        val pillBottom = pillY(context) + (DuoState.islandHeightDp * dm.density).roundToInt()
        return max(base, pillBottom + (8 * dm.density).roundToInt())
    }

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
    fun preview(context: Context, content: IslandState.Content = sampleContent(), expand: Boolean = true) {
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
            IslandState.publish(content)
            ensure(context)
        } else {
            view?.visibility = View.VISIBLE
            IslandState.publish(content)
        }
        if (expand && !isCardOpen()) expand()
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

    /** 多活动演示：音乐 + 通话两段并列（广播手动触发，用来核对外观） */
    fun sampleMultiContent(): IslandState.Content = sampleContent().copy(
        alt = IslandState.Content("call", "通话中", "01:23")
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
        val lp = touch?.layoutParams as? WindowManager.LayoutParams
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

    /**
     * 封面「主导色」：缩到 12×12 采样，按饱和度平方加权求平均。
     *
     * 以前是取 16 个采样点里饱和度最高的那一个——封面里往往只有很小的红章、花、
     * 商标，结果整块卡片被那一个小色块染色，和音乐 App 播放页的底色（封面主导色）
     * 完全不是一回事。现在把大片灰白黑排除在权重外，剩下的颜色一起平均，
     * 得到的才是「这张封面整体看上去是什么颜色」。
     */
    fun coverAccent(bitmap: Bitmap?): Int? {
        if (bitmap == null || bitmap.width == 0 || bitmap.height == 0) return null
        return runCatching {
            val side = 12
            // 采样图用完就丢掉引用，交给 GC 回收。
            // 不手动 recycle()：createScaledBitmap 在尺寸本来就一样时会直接返回原图，
            // 回收它就是把别人还在用的封面给毁了。
            // （API 26 以后位图像素在 native heap，GC 会管内存。）
            val small = Bitmap.createScaledBitmap(bitmap, side, side, true)
            var wr = 0f; var wg = 0f; var wb = 0f; var ws = 0f
            var ar = 0f; var ag = 0f; var ab = 0f
            var n = 0
            for (y in 0 until side) for (x in 0 until side) {
                val c = small.getPixel(x, y)
                val r = Color.red(c) / 255f
                val g = Color.green(c) / 255f
                val b = Color.blue(c) / 255f
                ar += r; ag += g; ab += b; n++
                val mx = maxOf(r, g, b)
                val sat = mx - minOf(r, g, b)
                // 灰/白/黑不参与：它们会把主色冲成一片灰
                if (sat < 0.06f || mx < 0.12f) continue
                val w = sat * sat * (0.35f + mx)
                wr += r * w; wg += g * w; wb += b * w; ws += w
            }
            val (r, g, b) = if (ws > 0.02f && n > 0) Triple(wr / ws, wg / ws, wb / ws)
            else if (n > 0) Triple(ar / n, ag / n, ab / n)
            else Triple(0.6f, 0.6f, 0.6f)
            Color.rgb(
                (r * 255f).roundToInt().coerceIn(0, 255),
                (g * 255f).roundToInt().coerceIn(0, 255),
                (b * 255f).roundToInt().coerceIn(0, 255)
            )
        }.getOrNull()
    }
}
