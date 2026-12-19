package com.duolauncher.overlay

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Process
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.duolauncher.MainActivity
import com.duolauncher.data.AppRepository
import com.duolauncher.data.DuoActions
import com.duolauncher.data.DuoState
import com.duolauncher.data.SidebarItem
import com.duolauncher.service.DuoLockService
import com.duolauncher.ui.ActionIconCell
import com.duolauncher.ui.AppIconCell
import com.duolauncher.ui.GlassCard
import com.duolauncher.ui.glassSubTextColor
import com.duolauncher.ui.glassTextColor
import com.duolauncher.util.Lang
import androidx.compose.material3.Text
import com.duolauncher.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 全局 Dock：免 Root 的「全局侧边栏」。
 *
 * 挂在无障碍服务（DuoLockService）上，用 TYPE_ACCESSIBILITY_OVERLAY 窗口实现，
 * 与音乐胶囊同一条链路：不需要悬浮窗授权、不需要 Root / LSP 模块。
 *
 * 三层窗口：
 *  1. strip  屏幕左/右边缘的细触控条（画一颗玻璃小把手），点按或向内滑 → 展开
 *  2. panel  展开后的玻璃面板：最近 / 常用 单栏或双栏，点图标启动应用
 *  3. scrim  展开期间铺满全屏的透明层，点面板以外任意位置 → 收起
 */
object GlobalDockOverlay {

    private var ctx: Context? = null
    private var wm: WindowManager? = null
    private var strip: StripView? = null
    private var panel: ComposeView? = null
    private var scrim: View? = null
    private var owner: OverlayOwner? = null
    private var attached = false
    private var expanded = false
    /** 527：前景处于沉浸式全屏（看图 / 放视频等），临时撤掉触控条 */
    private var fullscreenHidden = false

    /** 单栏模式下当前显示哪一栏：true = 最近 */

    // ── iter17 防烧屏：边缘把手周期性微移（±8dp 内换档），避免同一组长亮 ──
    private const val BURN_MS = 10L * 60L * 1000L
    private val BURN_STEPS_DP = floatArrayOf(0f, 4f, -4f, 8f, -8f)
    private var burnIdx = 0
    private val burnHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val burnTick = object : Runnable {
        override fun run() {
            nextBurn()
            burnHandler.postDelayed(this, BURN_MS)
        }
    }
    /** 当前防烧屏偏移（dp）；StripView 绘制/命中与 object 共用 */
    private fun burnShiftDp() = BURN_STEPS_DP[burnIdx % BURN_STEPS_DP.size]
    private fun nextBurn() {
        burnIdx = (burnIdx + 1) % BURN_STEPS_DP.size
        strip?.invalidate()
    }
    private fun startBurn() {
        burnHandler.removeCallbacks(burnTick)
        burnHandler.postDelayed(burnTick, BURN_MS)
    }
    private fun stopBurn() = burnHandler.removeCallbacks(burnTick)

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val context = c ?: ctx ?: return
            when (i?.action) {
                // 灭屏：收面板 + 撤触控条（锁屏界面不露dock）
                Intent.ACTION_SCREEN_OFF -> {
                    collapse()
                    hideStrip()
                }
                // 亮屏：还在锁屏就不挂，已解锁才挂
                Intent.ACTION_SCREEN_ON -> {
                    nextBurn() // 亮屏换一档防烧屏偏移
                    fullscreenHidden = false
                    if (isLocked(context)) hideStrip() else ensure(context)
                }
                Intent.ACTION_USER_PRESENT -> {
                    fullscreenHidden = false
                    ensure(context)
                }
            }
        }
    }
    private var receiverOn = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 服务进程独立于桌面启动时应用快照可能还没加载：后台补一次，避免面板「暂无」 */
    private fun warmApps(c: Context) {
        if (DuoState.apps.isNotEmpty()) return
        scope.launch {
            val list = AppRepository.loadApps(c)
            if (DuoState.apps.isEmpty()) DuoState.apps.addAll(list)
        }
    }

    fun isAttached() = attached

    /**
     * 527：无障碍服务回调——前景进入 / 退出沉浸式全屏。
     * 进入时收面板并撤触控条（看图 / 放视频不打扰），退出时按 ensure 重新挂回。
     */
    fun setFullscreenHidden(hidden: Boolean) {
        if (fullscreenHidden == hidden) return
        fullscreenHidden = hidden
        val c = ctx ?: return
        if (hidden) {
            collapse()
            hideStrip()
        } else if (!isLocked(c)) {
            ensure(c)
        }
    }

    private fun isLocked(c: Context) = runCatching {
        (c.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)
            ?.isKeyguardLocked == true
    }.getOrDefault(false)

    /** 只撤触控条（开关状态不动）；解锁 / 亮屏后由 ensure 重新挂 */
    private fun hideStrip() {
        stopBurn()
        if (!attached) return
        runCatching { strip?.let { wm?.removeView(it) } }
        strip = null
        attached = false
    }

    fun ensure(context: Context) {
        ctx = context
        if (!DuoState.gdockEnabled) {
            remove()
            return
        }
        warmApps(context)
        if (!receiverOn) {
            runCatching {
                context.registerReceiver(
                    screenOffReceiver,
                    IntentFilter().apply {
                        addAction(Intent.ACTION_SCREEN_OFF)
                        addAction(Intent.ACTION_SCREEN_ON)
                        addAction(Intent.ACTION_USER_PRESENT)
                    }
                )
                receiverOn = true
            }
        }
        // 489 iter4：服务重连等时机也可能调 ensure；锁屏界面一律不露 dock / 浮游导航
        if (isLocked(context)) {
            hideStrip()
            return
        }
        // 527：沉浸式全屏期间不挂触控条，退出全屏由 setFullscreenHidden(false) 恢复
        if (fullscreenHidden) {
            hideStrip()
            return
        }
        if (attached) {
            refresh()
            return
        }
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val s = StripView(context, { expand() }, ::dragStrip, ::endStripDrag)
        if (android.os.Build.VERSION.SDK_INT >= 29) s.isForceDarkAllowed = false
        val added = runCatching { manager.addView(s, stripParams(context)) }
        if (added.isFailure) {
            android.util.Log.w("GlobalDock", "addView(strip) failed", added.exceptionOrNull())
            runCatching { manager.removeView(s) }
            retryEnsure(context)  // 527：服务刚绑定时 token 可能还没就绪，延时重试
            return
        }
        ensureRetry = 0
        strip = s
        wm = manager
        attached = true
        if (expanded) s.visibility = View.GONE  // 527：面板开着时重挂，保持收起态
        startBurn()
    }

    // 527：addView 竞态失败后的延时重试（最多 3 次）
    private var ensureRetry = 0
    private fun retryEnsure(c: Context) {
        if (ensureRetry >= 3) return
        ensureRetry++
        burnHandler.postDelayed({
            if (!attached && !fullscreenHidden && !isLocked(c) && DuoState.gdockEnabled) ensure(c)
        }, 1500L)
    }

    /** 设置项变化后调用 */
    fun refresh() {
        val context = ctx ?: return
        if (!DuoState.gdockEnabled) {
            remove()
            return
        }
        if (!attached) {
            ensure(context)
            return
        }
        val s = strip ?: return
        runCatching { wm?.updateViewLayout(s, stripParams(context)) }
        s.invalidate()
        s.updateGestureExclusion()  // iter22：长度变化后同步手势排除区
        // 面板开着时改了位置 / 布局 / 高度：窗口参数同步一次
        val p = panel
        if (p != null) runCatching { wm?.updateViewLayout(p, panelParams(context)) }
    }

    fun remove() {
        stopBurn()
        collapse()
        if (attached) {
            runCatching { strip?.let { wm?.removeView(it) } }
        }
        attached = false
        strip = null
        wm = null
        val c = ctx
        if (receiverOn && c != null) {
            runCatching { c.unregisterReceiver(screenOffReceiver) }
            receiverOn = false
        }
    }

    private fun expand() {
        val context = ctx ?: return
        val manager = wm ?: return
        if (expanded) return
        val sc = View(context)
        sc.setOnClickListener { collapse() }
        if (android.os.Build.VERSION.SDK_INT >= 29) sc.isForceDarkAllowed = false
        val scOk = runCatching { manager.addView(sc, scrimParams()) }
        if (scOk.isFailure) {
            android.util.Log.w("GlobalDock", "addView(scrim) failed", scOk.exceptionOrNull())
            return
        }
        val o = OverlayOwner().also { it.create() }
        val cv = ComposeView(context)
        // ViewTreeLifecycleOwner.set 的底层实现就是这两个 view tag；
        // 工程开了 nonTransitiveRClass 拿不到库的 R.id，运行时按名字从合并资源里取
        val res = context.resources
        val pkg = context.packageName
        val lifeId = res.getIdentifier("view_tree_lifecycle_owner", "id", pkg)
        val ssId = res.getIdentifier("view_tree_saved_state_registry_owner", "id", pkg)
        if (lifeId != 0) cv.setTag(lifeId, o)
        if (ssId != 0) cv.setTag(ssId, o)
        if (android.os.Build.VERSION.SDK_INT >= 29) cv.isForceDarkAllowed = false
        cv.setContent { PanelContent(::collapse) }
        val pOk = runCatching { manager.addView(cv, panelParams(context)) }
        if (pOk.isFailure) {
            android.util.Log.w("GlobalDock", "addView(panel) failed", pOk.exceptionOrNull())
            runCatching { manager.removeView(sc) }
            o.destroy()
            return
        }
        scrim = sc
        panel = cv
        owner = o
        // iter6：面板窗口拿焦点，系统返回（含返回手势）= 收起程序坞
        cv.isFocusable = true
        cv.isFocusableInTouchMode = true
        cv.setOnKeyListener { _, keyCode, ev ->
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (ev.action == KeyEvent.ACTION_UP) collapse()
                true
            } else false
        }
        cv.requestFocus()
        expanded = true
        strip?.visibility = View.GONE
    }

    /** 回桌面 / onNewIntent 时收起面板（MainActivity 调） */
    fun dismissPanel() = collapse()

    private fun collapse() {
        if (!expanded) return
        expanded = false
        runCatching { scrim?.let { wm?.removeView(it) } }
        runCatching { panel?.let { wm?.removeView(it) } }
        owner?.destroy()
        scrim = null
        panel = null
        owner = null
        strip?.visibility = View.VISIBLE
    }

    // ── 窗口参数 ──

    private fun dp(c: Context, v: Float) = (v * c.resources.displayMetrics.density).toInt()

    // iter6：边缘触控带（窗口）与细标签尺寸；底边留白避开桌面程序坞
    private fun tabHPx(c: Context) = dp(c, DuoState.gdockTabH)  // iter22：长度可调 48-160dp
    private fun railHPx(c: Context) = dp(c, 200f)
    private fun edgeTopPadPx(c: Context) = dp(c, 48f)
    private fun dockReservePx(c: Context) = dp(c, if (DuoState.sidebarBottom) 150f else 70f)
    // iter10：底边挂边已移除，只保留左/右
    private fun edgeIsLeft() = DuoState.gdockEdge == "left"

    /** 标签顶边的全局 Y（屏幕坐标），按 gdockStripY 比例落位、避开状态栏与桌面程序坞 */
    private fun tabTopY(c: Context): Int {
        val dm = c.resources.displayMetrics
        val usable = dm.heightPixels - edgeTopPadPx(c) - dockReservePx(c) - tabHPx(c)
        return edgeTopPadPx(c) + (DuoState.gdockStripY * usable.coerceAtLeast(0)).toInt()
    }

    // ── 489 iter6：iOS 式边缘标签——竖拖改位置；左右边由设置决定；上下留白避开程序坞 ──

    private fun dragStrip(rawY: Float) {
        val c = ctx ?: return
        val s = strip ?: return
        val dm = c.resources.displayMetrics
        val top = edgeTopPadPx(c); val th = tabHPx(c)
        val usable = dm.heightPixels - top - dockReservePx(c) - th
        DuoState.gdockStripY = ((rawY - th / 2f - top) / usable.coerceAtLeast(1)).coerceIn(0f, 1f)
        runCatching { wm?.updateViewLayout(s, stripParams(c)) }
        s.invalidate()
    }

    private fun endStripDrag() {
        if (ctx == null) return
        DuoState.save()
    }

    private fun stripParams(c: Context): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val fmt = android.graphics.PixelFormat.TRANSLUCENT
        // 24x200dp 竖带（iter10：仅左/右）
        return WindowManager.LayoutParams(dp(c, 24f), railHPx(c),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, fmt).apply {
            gravity = (if (edgeIsLeft()) Gravity.START else Gravity.END) or Gravity.TOP
            val rh = railHPx(c)
            y = (tabTopY(c) + tabHPx(c) / 2 - rh / 2).coerceIn(0, c.resources.displayMetrics.heightPixels - rh)
        }
    }

    // iter12：桌面侧坞卡片宽度（与 HomePage sidebarWidth 同公式），供面板避让偏移
    private fun desktopDockWidthPx(c: Context): Int {
        val n = DuoState.sidebar.size.coerceAtMost(9)
        val base = 54f * DuoState.sidebarIconScale
        val gapV = DuoState.sidebarGapDp + 15f
        val maxH = c.resources.configuration.screenHeightDp - 24
        val avail = maxH - 18f - (n - 1).coerceAtLeast(0) * gapV
        val byH = if (n > 0) avail / n else base
        val icon = minOf(base, byH).coerceAtLeast(if (n > 1) 30f else 0f)
        return dp(c, icon + 24f)
    }

    private fun panelParams(c: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (edgeIsLeft()) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            // iter19：应用内恒贴屏幕边；仅当前在桌面且同侧显示程序坞时让到它内侧
            // （scrim 是透明触控层，盖不住桌面坞，同侧不避让会重叠）
            // iter20：设置全屏页盖住了桌面坞，此时不避让、恒贴边
            val inset = dp(c, 10f)
            val sameSide = DuoState.homeForeground && DuoState.showSidebar && !DuoState.sidebarBottom &&
                !DuoState.settingsOpen &&
                (edgeIsLeft() == DuoState.sidebarLeft)
            x = if (sameSide) inset + inset + desktopDockWidthPx(c) else 0
        }

    private fun scrimParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        )

    // ── 最近应用数据源 ──

    fun hasUsageAccess(c: Context): Boolean = runCatching {
        val am = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = am.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName
        )
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** 525：无障碍窗口事件自记的前景包 MRU——不依赖「使用情况访问」授权，比 UsageStats 实时 */
    private val mru = ArrayDeque<String>(16)

    /** 525：前景变化计数；面板开着时自增，驱动最近列表原地重组 */
    private val recentsTick = mutableStateOf(0L)

    /**
     * 525：DuoLockService 收到 TYPE_WINDOW_STATE_CHANGED 时调用。
     *
     * 之前最近列表只在展开面板那一刻算一次，且数据源是系统 UsageStats：
     * 没授「使用情况访问」时回退到「只记从桌面启动的应用」，用字母键 / 任务切换器
     * 打开的应用永远不进最近（12-19 用户反馈「打开 QQ 好久了不显示」）。
     * 这里用全局窗口事件自记 MRU：只收桌面可启动的应用（输入法 / 状态栏等
     * 非应用窗口自然被 appOf 滤掉）；面板展开时顺便推动重组、原地刷新。
     */
    fun noteForeground(pkg: String) {
        if (pkg.isEmpty()) return
        if (pkg == ctx?.packageName) return
        if (mru.firstOrNull() == pkg) return
        if (DuoState.appOf(pkg) == null) return
        mru.remove(pkg)
        mru.addFirst(pkg)
        while (mru.size > 16) mru.removeLast()
        if (expanded) recentsTick.value = System.currentTimeMillis()
    }

    /** 最近应用数据源：自记 MRU 优先，系统 UsageStats 补足 24 小时，最后退回启动器自记 */
    fun recentList(c: Context, count: Int = 8): List<com.duolauncher.data.AppInfo> {
        val out = ArrayList<com.duolauncher.data.AppInfo>(count)
        val seen = HashSet<String>()
        mru.forEach { pkg ->
            if (out.size >= count) return@forEach
            if (!seen.add(pkg)) return@forEach
            DuoState.appOf(pkg)?.let { out.add(it) }
        }
        if (out.size < count && hasUsageAccess(c)) {
            runCatching {
                val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val now = System.currentTimeMillis()
                val stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY, now - 24L * 3600_000L, now
                ) ?: return@runCatching
                stats.filter { it.lastTimeUsed > 0 && it.packageName != c.packageName }
                    .sortedByDescending { it.lastTimeUsed }
                    .forEach { s ->
                        if (out.size >= count) return@forEach
                        if (!seen.add(s.packageName)) return@forEach
                        DuoState.appOf(s.packageName)?.let { out.add(it) }
                    }
            }
        }
        if (out.isNotEmpty()) return out
        return DuoState.recentApps(count)
    }

    // ── 边缘触控条 ──

    private class StripView(
        c: Context,
        private val onOpen: () -> Unit,
        private val onDrag: (Float) -> Unit,
        private val onDragEnd: () -> Unit,
    ) : View(c) {
        // iter6/iter21：24dp 宽触控带里的细标签；仅标签上朝内滑展开程序坞，带内其余区域不拦截
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x738E8E93.toInt() }
        private val chev = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val tab = RectF()
        private val path = android.graphics.Path()
        private var downX = 0f
        private var downY = 0f
        private var downT = 0L
        private var inTab = false
        private var dragging = false
        private var swiped = false

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // iter7：手势排除必须等真实布局尺寸；ensure 刚 addView 时 w/h 还是 0
            updateGestureExclusion()
        }

        /** iter21/22：只排除细标签段的手势（±8dp 防烧屏微移余量）；标签长度用户可调（48-160dp） */
        fun updateGestureExclusion() {
            if (android.os.Build.VERSION.SDK_INT < 29 || width <= 0 || height <= 0) return
            val d2 = resources.displayMetrics.density
            val tabH = DuoState.gdockTabH
            val tabTop = (200f - tabH) / 2f * d2   // 标签窗口局部顶边（200dp 带垂直居中标签）
            val m = 8f * d2
            runCatching {
                setSystemGestureExclusionRects(listOf(
                    android.graphics.Rect(0, (tabTop - m).toInt(), width, (tabTop + tabH * d2 + m).toInt())
                ))
            }
        }

        /** 标签矩形（窗口局部坐标）：全局位置与 overlay 共用同一套公式 */
        private fun tabRect(): RectF {
            val d = resources.displayMetrics.density
            val dm = resources.displayMetrics
            val winY = (layoutParams as? WindowManager.LayoutParams)?.y ?: 0
            val top = 48f * d
            val th = DuoState.gdockTabH * d  // iter22
            val usable = dm.heightPixels - top - (if (DuoState.sidebarBottom) 150f else 70f) * d - th
            // iter17：防烧屏微移只动可见标签（±8dp 在 200dp 触控带内富余），窗口与手势排除区不动
            val gTop = top + DuoState.gdockStripY * usable.coerceAtLeast(0f) + burnShiftDp() * d
            val tw = 12f * d
            val x0 = if (DuoState.gdockEdge == "left") 0f else width - tw
            return RectF(x0, gTop - winY, x0 + tw, gTop - winY + th)
        }

        override fun onDraw(c: Canvas) {
            tab.set(tabRect())
            val d = resources.displayMetrics.density
            val r = 6f * d
            path.reset()
            // 贴边侧直角、朝内侧圆角
            val radii = when (DuoState.gdockEdge) {
                "left" -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                else -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
            }
            path.addRoundRect(tab, radii, android.graphics.Path.Direction.CW)
            c.drawPath(path, fill)
            chev.strokeWidth = 2.2f * d
            val sz = 3.8f * d
            path.reset()
            when (DuoState.gdockEdge) {
                "left" -> {
                    val cx = tab.left + tab.width() * 0.55f; val cy = tab.centerY()
                    path.moveTo(cx - sz * 0.4f, cy - sz)
                    path.lineTo(cx + sz * 0.5f, cy)
                    path.lineTo(cx - sz * 0.4f, cy + sz)
                }
                else -> {
                    val cx = tab.right - tab.width() * 0.55f; val cy = tab.centerY()
                    path.moveTo(cx + sz * 0.4f, cy - sz)
                    path.lineTo(cx - sz * 0.5f, cy)
                    path.lineTo(cx + sz * 0.4f, cy + sz)
                }
            }
            c.drawPath(path, chev)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val d = resources.displayMetrics.density
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    downT = System.currentTimeMillis()
                    // iter23：标签外扩 8dp 触摸容差（仍限于 24dp 触控带窗口内），
                    // 擦着标签边起手的滑动也能接住；带内远离标签的区域依旧透给下层
                    val tr = tabRect(); val slop = 8 * d
                    inTab = e.y >= tr.top - slop && e.y <= tr.bottom + slop &&
                            e.x >= tr.left - slop && e.x <= tr.right + slop
                    dragging = false; swiped = false
                    // iter21：只在标签上消费事件；触控带其余区域透给下层窗口（系统返回/应用手势不受影响）
                    if (!inTab) return false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (inTab && !swiped && !dragging) {
                        val dx = e.x - downX; val dy = e.y - downY
                        // 朝屏幕里侧滑 = 展开（仅从标签上起手）
                        // iter23：横向主导即算内滑（去掉 2:1 比例死区），行程 24→18dp，斜向轻扫也能展开
                        val inward = when (DuoState.gdockEdge) {
                            "left" -> dx > 18 * d && Math.abs(dx) > Math.abs(dy)
                            else -> dx < -18 * d && Math.abs(dx) > Math.abs(dy)
                        }
                        // iter22：竖拖改位置与横滑展开互斥——竖向主导才算拖拽；
                        // 展开后不再回写位置，避免横滑把标签顺带拽走
                        if (inward) { swiped = true; onOpen() }
                        else if (Math.abs(dy) > Math.abs(dx) && Math.hypot(dx.toDouble(), dy.toDouble()) > 10 * d) dragging = true
                        if (dragging) onDrag(e.rawY)
                    } else if (inTab && dragging && !swiped) {
                        onDrag(e.rawY)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    // iter8：展开只认「向内滑动」；点按不再触发任何动作
                    if (inTab && dragging && up) onDragEnd()
                    return true
                }
            }
            return true
        }
    }

    // ── 悬浮窗里的 Compose 需要的最小 LifecycleOwner ──

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val ssrc = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry get() = ssrc.savedStateRegistry
        fun create() {
            runCatching { ssrc.performRestore(null) }
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    // ── 面板 UI ──

    @Composable
    private fun CustomColumn(c: Context, collapse: () -> Unit) {
        val iconSize = (54f * DuoState.sidebarIconScale).dp
        val apps = DuoState.gdockCustom.toList().mapNotNull { DuoState.appOf(it) }.take(8)
        if (apps.isEmpty()) {
            Text(
                Lang.s(R.string.gdock_custom_empty),
                fontSize = 12.sp,
                color = glassSubTextColor(true),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
            return
        }
        apps.forEach { app ->
            AppIconCell(
                app = app,
                size = iconSize,
                dark = true,
                showLabel = false,
                onWallpaper = true,
                onClick = {
                    AppRepository.launch(c, app.id)
                    collapse()
                }
            )
        }
    }

    /** iter11：自定义+最近——上段自定义应用、横线分隔、下段最近使用（去重，参考 iPad Dock） */
    @Composable
    private fun MixContent(c: Context, collapse: () -> Unit) {
        val iconSize = (54f * DuoState.sidebarIconScale).dp
        val customIds = DuoState.gdockCustom.toList()
        val customApps = customIds.mapNotNull { DuoState.appOf(it) }.take(4)
        recentsTick.value  // 525：订阅前景变化，面板开着时最近列表原地刷新
        val recents = recentList(c).reversed().filter { it.id !in customIds }.take(8 - customApps.size)
        if (customApps.isEmpty() && recents.isEmpty()) {
            Text(
                Lang.s(R.string.gdock_recent_empty),
                fontSize = 12.sp,
                color = glassSubTextColor(true),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
            return
        }
        // iter21：去掉分段小标签（设置页已有说明），只留图标列+分隔线
        if (customApps.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy((DuoState.sidebarGapDp + 15f).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                customApps.forEach { app ->
                    AppIconCell(app = app, size = iconSize, dark = true, showLabel = false, onWallpaper = true,
                        onClick = { AppRepository.launch(c, app.id); collapse() })
                }
            }
        }
        if (customApps.isNotEmpty() && recents.isNotEmpty()) {
            Box(
                Modifier
                    // iter13：横线定宽=图标宽。fillMaxWidth 会把 WRAP_CONTENT 面板窗撑到约束上限、玻璃卡变巨宽
                    .width(iconSize)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.18f))
            )
        }
        if (recents.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy((DuoState.sidebarGapDp + 15f).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                recents.forEach { app ->
                    AppIconCell(app = app, size = iconSize, dark = true, showLabel = false, onWallpaper = true,
                        onClick = { AppRepository.launch(c, app.id); collapse() })
                }
            }
        }
    }

    @Composable
    private fun PanelContent(collapse: () -> Unit) {
        val c = ctx ?: return
        GlassCard(
            radius = 26.dp,
            level = DuoState.glassLevel,
            fill = DuoState.sidebarGlass,
            dark = true
        ) {
            Column(
                Modifier
                    // iter8：面板不再上下滚动——最多 8 个图标定长展开
                    .padding(vertical = 9.dp, horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy((DuoState.sidebarGapDp + 15f).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (DuoState.gdockContent) {   // iter11
                    "dock" -> FrequentColumn(c, collapse)
                    "custom" -> CustomColumn(c, collapse)
                    "mix" -> MixContent(c, collapse)
                    else -> RecentColumn(c, collapse)
                }
            }
        }
    }

    @Composable
    private fun RecentColumn(c: Context, collapse: () -> Unit) {
        val iconSize = (54f * DuoState.sidebarIconScale).dp
        recentsTick.value  // 525：订阅前景变化，面板开着时最近列表原地刷新
        val recents = recentList(c).reversed()  // iter7：最新的应用排最下面（靠近底部）
        if (recents.isEmpty()) {
            Text(
                Lang.s(R.string.gdock_recent_empty),
                fontSize = 12.sp,
                color = glassSubTextColor(true),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
            return
        }
        recents.forEach { app ->
            AppIconCell(
                app = app,
                size = iconSize,
                dark = true,
                showLabel = false,
                onWallpaper = true,
                onClick = {
                    AppRepository.launch(c, app.id)
                    collapse()
                }
            )
        }
    }

    @Composable
    private fun FrequentColumn(c: Context, collapse: () -> Unit) {
        val iconSize = (54f * DuoState.sidebarIconScale).dp
        val items = DuoState.sidebar.toList().take(8)  // iter8：最多 8 个，面板不可滚动
        if (items.isEmpty()) {
            Text(
                Lang.s(R.string.gdock_recent_empty),
                fontSize = 12.sp,
                color = glassSubTextColor(true),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
            return
        }
        items.forEach { item: SidebarItem ->
            if (item.type == "app") {
                val app = DuoState.appOf(item.value)
                if (app != null) {
                    AppIconCell(
                        app = app,
                        size = iconSize,
                        dark = true,
                        showLabel = false,
                        onWallpaper = true,
                        onClick = {
                            AppRepository.launch(c, item.value)
                            collapse()
                        }
                    )
                }
            } else {
                ActionIconCell(
                    action = DuoActions.of(item.value),
                    size = iconSize,
                    dark = true,
                    showLabel = false,
                    onWallpaper = true,
                    onClick = {
                        DuoActions.perform(c, item.value) { key ->
                            runCatching {
                                if (key == "settings") Lang.markReopenSettings(c)
                                c.startActivity(
                                    Intent(c, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        collapse()
                    }
                )
            }
        }
    }
}
