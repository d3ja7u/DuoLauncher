package com.duolauncher.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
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
        val topMode = DuoState.statusReplaceSys && SysBarPolicy.hasPermission(this)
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
        // 替换模式优先走外部模块联动（模块在 SystemUI 内整体接管，含隐藏原生栏）；
        // 没有模块时才写 policy_control 全局沉浸式兜底。
        val moduleDriven = SysBarPolicy.moduleDriven(app)
        if (moduleDriven) SysBarPolicy.apply(app, false)
        else SysBarPolicy.apply(app, DuoState.statusReplaceSys)
        val want = DuoState.showStatusOverlay && !homeVisible && !moduleDriven &&
                android.provider.Settings.canDrawOverlays(app)
        if (want) {
            runCatching { app.startService(Intent(app, StatusOverlayService::class.java)) }
        } else {
            runCatching { app.stopService(Intent(app, StatusOverlayService::class.java)) }
        }
    }

    /** 设置变更后强制重建悬浮窗（布局参数 y 取决于替换模式） */
    fun restart(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { app.stopService(Intent(app, StatusOverlayService::class.java)) }
        sync(ctx)
    }
}

/**
 * 「替换系统状态栏」的系统侧开关：借 WRITE_SECURE_SETTINGS（Shizuku / adb 一次性授予）
 * 写 Settings.Global.policy_control = immersive.status=*，让所有应用进沉浸式、
 * 系统状态栏整体隐藏 —— 免 root 能做到的上限。Shell 权限也改不了 SystemUI 的视图树，
 * 真往系统栏里画自定义内容只有 root / 自定义 ROM 一条路。
 *
 * 注意：该策略写在系统设置里，卸载应用不会自动还原；关闭开关会清回 null。
 */
object SysBarPolicy {
    private const val POLICY_KEY = "policy_control"
    private const val POLICY_VAL = "immersive.status=*"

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

    // ── 外部联动：duo_statusbar（LSPosed 模块，在 SystemUI 内接管原生状态栏）──
    // 2026-12-08 实机拆解结论：该模块配置存在自己 app 的 shared_prefs/duo_settings.xml，
    // 对外只暴露只读 ContentProvider（无 update 通道）；开关只能 root 直写 enabled +
    // revision++ 后 force-stop 丢弃内存缓存，SystemUI 再经 Provider 重读即实时生效
    // （锁屏 / 第三方应用全部接管，原生栏图标整体消失）。
    private const val MODULE_PKG = "io.github.kvmy666.duostatusbar"
    private const val MODULE_URI = "content://io.github.kvmy666.duostatusbar.settings"
    private const val MODULE_PREF =
        "/data/data/io.github.kvmy666.duostatusbar/shared_prefs/duo_settings.xml"

    fun moduleInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(MODULE_PKG, 0)
        true
    }.getOrDefault(false)

    /** 模块总开关（Provider enabled 列）；未安装或读失败返回 false */
    fun moduleEnabled(ctx: Context): Boolean = runCatching {
        ctx.contentResolver.query(
            android.net.Uri.parse(MODULE_URI), arrayOf("enabled"),
            null, null, null
        )?.use { c -> c.moveToFirst() && c.getInt(0) == 1 } ?: false
    }.getOrDefault(false)

    /** 替换模式当前是否由外部模块接管 */
    fun moduleDriven(ctx: Context): Boolean =
        DuoState.statusReplaceSys && DuoState.statusReplModule && moduleInstalled(ctx)

    /** root 直写模块配置开 / 关，返回回读校验是否一致；内部含 su 与 force-stop */
    fun setModuleEnabled(ctx: Context, on: Boolean): Boolean {
        if (!moduleInstalled(ctx)) return false
        val v = if (on) "true" else "false"
        val cmd = "f=" + MODULE_PREF + "; " +
                "sed -i 's|<boolean name=\"enabled\" value=\"[a-z]*\" />|<boolean name=\"enabled\" value=\"" + v + "\" />|' \$f; " +
                "r=\$(sed -n 's|.*<long name=\"revision\" value=\"\\([0-9]*\\)\" />.*|\\1|p' \$f | head -1); " +
                "[ -n \"\$r\" ] && sed -i \"s|<long name=\\\"revision\\\" value=\\\"\$r\\\" />|<long name=\\\"revision\\\" value=\\\"\$((r+1))\\\" />|\" \$f; " +
                "am force-stop " + MODULE_PKG
        if (!runAsRoot(cmd)) return false
        return moduleEnabled(ctx) == on
    }

    /** 返回是否真正生效（无权限时返回 false，调用方提示用户） */
    fun apply(ctx: Context, enabled: Boolean): Boolean {
        if (!hasPermission(ctx)) return false
        val cr = ctx.contentResolver
        return runCatching {
            val cur = android.provider.Settings.Global.getString(cr, POLICY_KEY)
            if (enabled) {
                if (cur != POLICY_VAL) android.provider.Settings.Global.putString(cr, POLICY_KEY, POLICY_VAL)
            } else {
                // 只清我们自己写进去的值，用户另设的策略不动
                if (cur == POLICY_VAL) android.provider.Settings.Global.putString(cr, POLICY_KEY, null)
            }
            true
        }.getOrDefault(false)
    }
}
