package com.duolauncher

import android.app.Application
import android.content.pm.ShortcutManager
import com.duolauncher.util.Lang

class DuoApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 工具类 Lang 从这里拿到全局 Context，进程起来后任何地方都能取当前语言的文案。
        //
        // 这里不再 override attachBaseContext 去换 Locale：Android 17 上系统在
        // handleBindApplication 里会立刻拿 Application 的 baseContext 取 Resources，
        // 换成 createConfigurationContext 返回的 Context 时 resources 还是 null，
        // 直接 NPE（覆盖安装后第一次启动必崩）。语言由两处保证，不需要它：
        //   · Lang.init 用一个本地化后的 Application Context 取文案（Lang.s）；
        //   · MainActivity.attachBaseContext 给界面资源套 Locale。
        Lang.init(this)
        // 状态必须在这里读盘，不能只等 MainActivity：进程可能被无障碍服务 / 通知监听
        // 单独拉起（灭屏、开机、覆盖安装后系统重绑服务），那条路径上不经过任何 Activity，
        // DuoState 就停在字段默认值 —— 音乐胶囊会拿默认主题（深灰）去画，
        // 和用户存档里选的黑 / 白对不上（2026-12-07 实机复现：存档 isleTheme=2 却画深灰）。
        // init 内部有 ready 守卫，MainActivity 再调一次是空操作。
        com.duolauncher.data.DuoState.init(this)
        // 清掉早期测试版注册过、但代码里早已删除的动态快捷方式（系统会把它们一直缓存下来，
        // 在「系统键盘快捷方式 → 所有快捷方式」里显示为 DuoLauncher 的「小窗测试」）。
        runCatching {
            val sm = getSystemService(ShortcutManager::class.java)
            sm?.dynamicShortcuts?.filter { it.id == "bubble_test_shortcut" }
                ?.let { if (it.isNotEmpty()) sm.removeDynamicShortcuts(listOf("bubble_test_shortcut")) }
        }
        // 悬浮状态栏在进程冷启动时没有触发点：重启 / force-stop 后系统可能直接把进程
        // 拉起停在第三方应用前台（不经过任何 Activity 的 onResume/onPause），
        // 悬浮栏就一直不挂（2026-12-08 实机复现）。这里延迟补一次 sync：
        // 留 400ms 窗口给 MainActivity.onResume 先置 homeVisible，避免桌面瞬闪一条。
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            com.duolauncher.service.StatusOverlayController.sync(this)
        }, 400)
    }
}
