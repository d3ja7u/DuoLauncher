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
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.accessibilityservice.AccessibilityService
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.Home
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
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
    private var nav: ComposeView? = null
    private var navOwner: OverlayOwner? = null
    private var attached = false
    private var expanded = false

    /** 单栏模式下当前显示哪一栏：true = 最近 */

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
                Intent.ACTION_SCREEN_ON -> if (isLocked(context)) hideStrip() else ensure(context)
                Intent.ACTION_USER_PRESENT -> ensure(context)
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

    private fun isLocked(c: Context) = runCatching {
        (c.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)
            ?.isKeyguardLocked == true
    }.getOrDefault(false)

    /** 只撤触控条（开关状态不动）；解锁 / 亮屏后由 ensure 重新挂 */
    private fun hideStrip() {
        if (!attached) return
        runCatching { strip?.let { wm?.removeView(it) } }
        strip = null
        detachNav()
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
        if (attached) {
            refresh()
            return
        }
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val s = StripView(context) { expand() }
        if (android.os.Build.VERSION.SDK_INT >= 29) s.isForceDarkAllowed = false
        val added = runCatching { manager.addView(s, stripParams(context)) }
        if (added.isFailure) {
            android.util.Log.w("GlobalDock", "addView(strip) failed", added.exceptionOrNull())
            return
        }
        strip = s
        wm = manager
        attached = true
        attachNav(context, manager)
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
        // 面板开着时改了位置 / 布局 / 高度：窗口参数同步一次
        val p = panel
        if (p != null) runCatching { wm?.updateViewLayout(p, panelParams(context)) }
        // 489 iter4：底部浮游导航——开关与挂边同步
        if (DuoState.gdockNav) {
            val n = nav
            val manager = wm ?: return
            if (n == null) attachNav(context, manager) else runCatching { manager.updateViewLayout(n, navParams(context)) }
        } else detachNav()
    }

    fun remove() {
        collapse()
        if (attached) {
            runCatching { strip?.let { wm?.removeView(it) } }
        }
        detachNav()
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
        expanded = true
        strip?.visibility = View.GONE
        nav?.visibility = View.GONE
    }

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
        nav?.visibility = View.VISIBLE
    }

    // ── 窗口参数 ──

    private fun dp(c: Context, v: Float) = (v * c.resources.displayMetrics.density).toInt()

    // ── 489 iter4：底部浮游导航（常驻、近透明：返回 / 主屏 / dock） ──

    private fun navParams(c: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (DuoState.gdockLeft) Gravity.START else Gravity.END) or Gravity.BOTTOM
            y = dp(c, 30f)
        }

    private fun attachNav(c: Context, manager: WindowManager) {
        if (nav != null || !DuoState.gdockNav) return
        val o = OverlayOwner().also { it.create() }
        val cv = ComposeView(c)
        tagComposeView(cv, o, c)
        if (android.os.Build.VERSION.SDK_INT >= 29) cv.isForceDarkAllowed = false
        cv.setContent { NavCluster() }
        val ok = runCatching { manager.addView(cv, navParams(c)) }
        if (ok.isFailure) {
            android.util.Log.w("GlobalDock", "addView(nav) failed", ok.exceptionOrNull())
            o.destroy()
            return
        }
        nav = cv
        navOwner = o
    }

    private fun detachNav() {
        runCatching { nav?.let { wm?.removeView(it) } }
        navOwner?.destroy()
        nav = null
        navOwner = null
    }

    /** ComposeView 挂进 overlay 前必须打生命周期/存储 tag（与面板同款做法） */
    private fun tagComposeView(cv: ComposeView, o: OverlayOwner, context: Context) {
        val res = context.resources
        val pkg = context.packageName
        val lifeId = res.getIdentifier("view_tree_lifecycle_owner", "id", pkg)
        val ssId = res.getIdentifier("view_tree_saved_state_registry_owner", "id", pkg)
        if (lifeId != 0) cv.setTag(lifeId, o)
        if (ssId != 0) cv.setTag(ssId, o)
    }

    private fun duoAction(action: Int) {
        val s = DuoLockService.current() ?: return
        runCatching { s.performGlobalAction(action) }
    }

    @Composable
    private fun NavCluster() {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(4.dp)
        ) {
            NavGlyph(Icons.Filled.ArrowBack) {
                if (expanded) collapse() else duoAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            NavGlyph(Icons.Filled.Home) {
                collapse()
                duoAction(AccessibilityService.GLOBAL_ACTION_HOME)
            }
            NavGlyph(Icons.Filled.FilterNone) { expand() }
        }
    }

    @Composable
    private fun NavGlyph(icon: ImageVector, on: () -> Unit) {
        // 近透明但要在浅色/深色应用上都看得见：淡黑圆底 + 半透白图标
        Box(
            Modifier.size(34.dp).clickable(onClick = on),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(28.dp).background(Color.Black.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(17.dp), Color.White.copy(alpha = 0.62f))
            }
        }
    }

    private fun stripParams(c: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            dp(c, 30f), dp(c, 104f),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (DuoState.gdockLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
        }

    private fun panelParams(c: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (DuoState.gdockLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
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

    /** 有使用情况授权 = 系统级最近；没有就退回启动器自己记的最近 */
    fun recentList(c: Context, count: Int = 8): List<com.duolauncher.data.AppInfo> {
        if (hasUsageAccess(c)) {
            val out = ArrayList<com.duolauncher.data.AppInfo>(count)
            runCatching {
                val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val now = System.currentTimeMillis()
                val stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY, now - 24L * 3600_000L, now
                ) ?: return@runCatching
                val seen = HashSet<String>()
                stats.filter { it.lastTimeUsed > 0 && it.packageName != c.packageName }
                    .sortedByDescending { it.lastTimeUsed }
                    .forEach { s ->
                        if (out.size >= count) return@forEach
                        if (!seen.add(s.packageName)) return@forEach
                        DuoState.appOf(s.packageName)?.let { out.add(it) }
                    }
            }
            if (out.isNotEmpty()) return out
        }
        return DuoState.recentApps(count)
    }

    // ── 边缘触控条 ──

    private class StripView(c: Context, private val onOpen: () -> Unit) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x990A84FF.toInt() }
        private val pill = RectF()
        private var downX = 0f
        private var downY = 0f
        private var downT = 0L
        private var fired = false

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val pw = 5f * d
            val ph = 56f * d
            val top = (height - ph) / 2f
            pill.set(
                if (DuoState.gdockLeft) 0f else width - pw,
                top,
                if (DuoState.gdockLeft) pw else width.toFloat(),
                top + ph
            )
            c.drawRoundRect(pill, pw / 2f, pw / 2f, paint)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val d = resources.displayMetrics.density
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    downT = System.currentTimeMillis()
                    fired = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    // 489 iter3：去掉「向内滑展开」——与系统返回手势同向（边缘横滑），
                    // 每次返回都会误开面板；现在只响应轻点（UP 时位移<14dp），滑动完整交还系统/应用
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dt = System.currentTimeMillis() - downT
                    val dist = Math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble())
                    if (!fired && e.actionMasked == MotionEvent.ACTION_UP && dt < 450 && dist < 14 * d) {
                        onOpen()
                    }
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
                    .heightIn(max = DuoState.gdockHeightDp.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 9.dp, horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy((DuoState.sidebarGapDp + 15f).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (DuoState.gdockShowDock) FrequentColumn(c, collapse) else RecentColumn(c, collapse)
            }
        }
    }

    @Composable
    private fun RecentColumn(c: Context, collapse: () -> Unit) {
        val iconSize = (54f * DuoState.sidebarIconScale).dp
        val recents = recentList(c)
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
        val items = DuoState.sidebar.toList()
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
