package com.duolauncher.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.duolauncher.data.DuoState
import com.duolauncher.ui.DuoStatusBar

/**
 * 「其他应用里也显示」的悬浮状态栏：SYSTEM_ALERT_WINDOW 悬浮窗，把同一套 DuoStatusBar
 * （三合一 / iOS 风格跟随状态栏设置）装在半透明玻璃胶囊里，挂在系统状态栏正下方。
 *
 * 为什么是状态栏「正下方」而不是系统状态栏里面：系统状态栏（SystemUI）的层级高于任何
 * 三方悬浮窗，两侧的时钟 / 通知 / 运营商图标既不能隐藏也不能被盖住（除非 root），
 * 硬塞进状态栏行内会和系统时钟或图标重叠（Android 12+ 不少 ROM 时钟居中）。
 * 贴在状态栏下沿则对所有 ROM 布局都零重叠，全屏应用（状态栏隐藏）时它就在屏幕最顶。
 *
 * 回到 DuoLauncher 桌面时不挂（桌面自己画状态栏），避免两条重复。
 */
class StatusOverlayService : Service() {

    /** Service 里没有 Activity 的生命周期，给 ComposeView 补一个最小 Owner */
    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
        fun start() {
            savedState.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private var wm: WindowManager? = null
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = manager
        val o = OverlayOwner().also { it.start() }
        owner = o
        // 替换模式：系统状态栏已被全局沉浸式隐藏，悬浮栏钉到屏幕最顶接管整条
        val topMode = false
        val cv = ComposeView(this)
        // 必须先挂 ViewTree Owner 再 setContent：ComposeView 的 Recomposer / 失效调度
        // 依赖 ViewTreeLifecycleOwner。这里用等价运行时写法（ViewTreeXxx.set 的本质就是
        // 按固定 id 资源 setTag），避开个别构建环境下静态符号解析不到的问题。
        attachViewTreeOwner(cv, o)
        cv.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalLifecycleOwner provides o,
                androidx.compose.ui.platform.LocalSavedStateRegistryOwner provides o
            ) { StripContent(topMode) }
        }
        view = cv

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // 常规：系统状态栏下沿 + 2dp 缝隙；FLAG_LAYOUT_IN_SCREEN 保证 y 从屏幕真顶算起
            y = if (topMode) 0 else statusBarHeightPx() + (2 * resources.displayMetrics.density).toInt()
        }
        runCatching { manager.addView(cv, p) }
    }

    override fun onDestroy() {
        view?.let { runCatching { wm?.removeView(it) } }
        owner?.stop()
        view = null
        owner = null
        wm = null
        super.onDestroy()
    }

    /** ViewTreeLifecycleOwner.set / ViewTreeSavedStateRegistryOwner.set 的等价运行时实现 */
    private fun attachViewTreeOwner(view: android.view.View, owner: OverlayOwner) {
        val res = view.context.resources
        val pkg = view.context.packageName
        val lId = res.getIdentifier("view_tree_lifecycle_owner", "id", pkg)
        val sId = res.getIdentifier("view_tree_saved_state_registry_owner", "id", pkg)
        if (lId != 0) view.setTag(lId, owner)
        if (sId != 0) view.setTag(sId, owner)
    }

    private fun statusBarHeightPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) return resources.getDimensionPixelSize(id)
        return (24 * resources.displayMetrics.density).toInt()
    }
}

/** 玻璃胶囊 + 状态栏内容：白字配半透明黑底，任何应用背景上都看得清 */
@Composable
private fun StripContent(topMode: Boolean) {
    // 时钟停摆兜底：个别 ROM 灭屏 / 唤醒后采集总线漏掉开关广播，悬浮栏时间会停
    // （2026-12-08 实机复现）。这里独立按整分主动强刷一次，不依赖总线门控。
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val ms = 60_000L - System.currentTimeMillis() % 60_000L
            kotlinx.coroutines.delay(ms.coerceIn(500L, 60_000L))
            com.duolauncher.ui.StatusBusForce.refresh()
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x66000000))
                .padding(horizontal = 10.dp, vertical = if (topMode) 2.dp else 4.dp)
        ) {
            DuoStatusBar(
                dark = true,
                forceInk = Color.White,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** 启停入口：设置开关、悬浮窗权限变化、桌面进出前台都走这里统一判断 */
object StatusOverlayController {
    /** DuoLauncher 桌面（MainActivity）是否在前台；在前台时桌面自绘，不挂悬浮窗 */
    @Volatile
    var homeVisible = false

    fun setHomeVisible(v: Boolean, ctx: Context) {
        homeVisible = v
        sync(ctx)
    }

    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        // 366：按「隐藏其他系统图标」开关同步 icon_blacklist。有权限才写（静默，不打扰）；
        // 无权限时跳过，等用户在设置里点开关时走授权流程。应用内状态栏的 iOS / 三合一
        // 替换由外部 Xposed 模块（duo_statusbar / BB10）在 SystemUI 内完成，启动器不介入。
        if (SysBarPolicy.hasPermission(app)) {
            Thread { SysBarPolicy.applyIconBlacklist(app, DuoState.hideStatusBar) }.start()
        }
    }

    /** 设置变更后强制重建悬浮窗（布局参数 y 取决于替换模式） */
    fun restart(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { app.stopService(Intent(app, StatusOverlayService::class.java)) }
        sync(ctx)
    }
}

/** WRITE_SECURE_SETTINGS 授权（Shizuku / Root 一次授予）与系统状态栏图标黑名单写入 */
object SysBarPolicy {

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED

    /** 以 root（su -c）执行命令；设备无 su、超时或失败返回 false */
    fun runAsRoot(cmd: String, timeoutMs: Long = 8000): Boolean = runCatching {
        val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) { proc.destroy(); return@runCatching false }
        proc.exitValue() == 0
    }.getOrDefault(false)

    /** Root 方式：应用内自动授予 WRITE_SECURE_SETTINGS（首次会弹一次 su 授权框） */
    fun tryRootGrant(ctx: Context): Boolean {
        if (hasPermission(ctx)) return true
        val ok = runAsRoot("pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS")
        return ok && hasPermission(ctx)
    }

    // ── 隐藏其他系统图标：写 Settings.Secure.icon_blacklist ──
    // 只藏静音/振动、蓝牙、闹钟、运营商这几类次要图标；通知图标与信号/WiFi/电量/时间
    // 等核心元素保留（后者由外部 Xposed 模块在 SystemUI 内替换成 iOS / 三合一样式）。
    // 复用 WRITE_SECURE_SETTINGS（Shizuku / Root 一次授权）。写入系统设置，
    // 卸载应用不会自动还原；关闭开关会清回 null。
    private const val BLACKLIST_KEY = "icon_blacklist"
    private const val BLACKLIST_VAL = "volume,bluetooth,alarm_clock,cdma_eri"

    /** 已知问题厂商：这些 ROM 上 icon_blacklist 一旦非空，SystemUI 会额外强加一个
     * 空心手机占位图标（Unihertz Titan 2 / AGUI 2026-12-08 实机复现：藏蓝牙 glyph 本身
     * 生效，但「藏一个多一个」，占位图标无法用 blacklist 去掉，且改值需重启 SystemUI 才生效）。
     * 这些厂商直接跳过写入，只清理自己写过的残留值。 */
    private fun blacklistBrokenVendor(): Boolean = runCatching {
        val m = Build.MANUFACTURER.orEmpty()
        val f = Build.FINGERPRINT.orEmpty()
        m.equals("Unihertz", ignoreCase = true) || f.contains("Unihertz", ignoreCase = true)
    }.getOrDefault(false)

    /** 返回是否真正生效（无权限时返回 false，调用方提示用户） */
    fun applyIconBlacklist(ctx: Context, enabled: Boolean): Boolean {
        if (!hasPermission(ctx)) return false
        val cr = ctx.contentResolver
        return runCatching {
            val cur = android.provider.Settings.Secure.getString(cr, BLACKLIST_KEY)
            if (blacklistBrokenVendor()) {
                // 受影响 ROM 不写新值（写了就出占位图标），只清理自己写过的残留
                if (cur == BLACKLIST_VAL) android.provider.Settings.Secure.putString(cr, BLACKLIST_KEY, null)
                return@runCatching true
            }
            if (enabled) {
                if (cur != BLACKLIST_VAL) android.provider.Settings.Secure.putString(cr, BLACKLIST_KEY, BLACKLIST_VAL)
            } else {
                // 只清我们自己写进去的值，用户另设的黑名单不动
                if (cur == BLACKLIST_VAL) android.provider.Settings.Secure.putString(cr, BLACKLIST_KEY, null)
            }
            true
        }.getOrDefault(false)
    }
}

