package com.duolauncher.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.duolauncher.data.DuoState
import com.duolauncher.service.DuoLockService
import com.duolauncher.service.DuoNotificationListener

/**
 * 音乐胶囊的触发源。
 *
 * 现在只剩「音乐胶囊」一种：胶囊只在真的有音乐在播时出现，
 * 其余类别（通知 / 低电量 / 充电 / 耳机 / 录音 / 录屏 / 静音 / 热点 / 免扰 / WiFi / VPN）
 * 整体下线——既不在设置页里出现，运行时也不再读取相应系统状态。
 *
 * 常驻入口只有一个：无障碍服务。这里只注册必要的回调，平时不唤醒；
 * 状态变化都汇到 [recompute]，由它决定要不要发布内容给覆盖层。
 */
object IslandTriggers {

    private var ctx: Context? = null
    private var registered = false

    /**
     * 当前是不是「全屏画面」（视频全屏 / 游戏 / 看图）。
     *
     * 这类界面把系统状态栏藏起来了，胶囊再挂在画面正中间就只有碍事——
     * 全屏时一律不显示，退出全屏自动回来。
     */
    @Volatile private var fullscreen = false

    /**
     * 调试用：强制「全屏」状态。
     *
     * 真实全屏靠状态栏 inset 判据（见 [detectFullscreen]），但那台机器上没有视频应用，
     * 没法复现「进全屏 → 退出全屏」这条路径。这个标志给调试广播用：
     * 设成 true 时 [detectFullscreen] 直接返回 true，探测循环也就不会把它改回去。
     */
    @Volatile private var forcedFullscreen: Boolean? = null

    private val audioHandler = Handler(Looper.getMainLooper())

    /**
     * 自愈心跳：服务刚连上时窗口没挂上的兜底。
     *
     * 15 秒一次就够了——它只在「窗口没挂上」时才做事，平时就是一次空转，
     * 频率高了纯属浪费电。
     */
    private val idleRunnable = object : Runnable {
        override fun run() {
            // 自愈放在开关判断**外面**：DuoState 的存档可能比服务晚一步就位，
            // 若只在「已启用」时补挂，状态没加载完就会一直不挂窗口。
            // ensure() 自己会看开关，关着就 remove，不会误显示。
            if (!IslandOverlay.isAttached()) {
                DuoLockService.current()?.let { IslandOverlay.ensure(it) }
            }
            audioHandler.postDelayed(this, 15_000L)
        }
    }

    /**
     * 全屏检测：状态栏藏没藏起来没有广播可听（无障碍事件按包过滤了，不能为它放开全量监听），
     * 只能定时问一次。
     */
    private val fullscreenRunnable = object : Runnable {
        override fun run() {
            var need = false
            // 探测条件用「音乐在不在播」，**不能**用 IslandState.current：
            // 全屏时我们主动 publish(null) 把内容清掉了，current 会变成 null；
            // 拿它当条件，探测链会自己把自己掐断——退出全屏后再没人触发 recompute，
            // 胶囊就再也回不来（表现就是「从全屏退回来，胶囊不出现」）。
            //
            // 判据用 nowPlaying（音乐会话还在不在）而不是 current（胶囊有没有内容）：
            // 前者不受「全屏时清空内容」影响，探测链才能一直活着。
            // 已经在全屏态时更是必须继续探测——哪怕音乐这时停了，也得知道「退出了全屏」。
            if (DuoState.islandEnabled && (DuoState.nowPlaying != null || fullscreen)) {
                need = true
                val now = detectFullscreen()
                if (now != fullscreen) {
                    fullscreen = now
                    android.util.Log.i("IslandTriggers", "fullscreen=$now → 重算胶囊显示")
                    recompute()
                }
            } else if (fullscreen) {
                // 不在播了但之前判成过全屏：标志要复位，而且必须重算一次，
                // 否则内容还停在「全屏时被清空」的状态上。
                fullscreen = false
                recompute()
            }
            // 没有内容的时候胶囊根本不显示，没必要盯全屏，放慢到 6 秒
            audioHandler.postDelayed(this, if (need) 1_500L else 6_000L)
        }
    }

    /**
     * 调试 / 内部用的广播接收器。
     *
     * 之前这些 receiver 是在 [start] 里用局部变量注册的——局部变量出了函数就没了，
     * **没法反注册**。无障碍服务每重连一次就再注册一遍，旧的那几个还挂着，
     * 于是同一个广播会被处理多次（还都是主线程回调）。
     *
     * 提到字段上来，[stop] 里就能反注册干净。
     */
    private val debugReceivers = mutableListOf<Pair<BroadcastReceiver, IntentFilter>>()

    /**
     * 屏幕开关接收器：息屏后覆盖层不用再重绘（省电），亮屏时叫醒它。
     */
    private var screenReceiver: BroadcastReceiver? = null

    /** 无障碍服务连上后调用一次 */
    @SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
    fun start(c: Context) {
        if (registered) return
        ctx = c.applicationContext
        val context = ctx ?: return
        // 调试/截图入口：adb shell am broadcast -a com.duolauncher.action.ISLAND_PREVIEW
        // 直接让覆盖层显示 10 秒演示卡片，方便在没有播放器的情况下核对外观
        runCatching {
            val dbg = IntentFilter("com.duolauncher.action.ISLAND_PREVIEW")
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    ctx2?.let { IslandOverlay.preview(it) }
                }
            }
            registerDebug(context, r, dbg)
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_PREVIEW_MULTI
            // 演示「音乐 + 通话」并存的两段胶囊
            val dbgMulti = IntentFilter("com.duolauncher.action.ISLAND_PREVIEW_MULTI")
            val r2 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    ctx2?.let { IslandOverlay.preview(it, IslandOverlay.sampleMultiContent(), expand = false) }
                }
            }
            registerDebug(context, r2, dbgMulti)
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_DUMP
            // 把覆盖层的当前状态打一行日志出来：开没开、常驻不常驻、触发了什么内容。
            // 「灵动胶囊不显示」时先看这行，比截图快。
            val dbgDump = IntentFilter("com.duolauncher.action.ISLAND_DUMP")
            val r3 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val c = IslandState.current
                    android.util.Log.i(
                        "IslandDbg",
                        "dump enabled=${DuoState.islandEnabled} " +
                            "attached=${IslandOverlay.isAttached()} status=[${IslandOverlay.statusText()}] " +
                            "content=${c?.key}/${c?.text} fullscreen=$fullscreen"
                    )
                }
            }
            registerDebug(context, r3, dbgDump)
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_FAKE_MEDIA
            // 造一段假的「正在播放」，用来到没有播放器的机器上核对胶囊外观。
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_FAKE_MEDIA --ez stop true
            // 传 stop=true 就把假播放撤掉（相当于「暂停」）。
            // --ez playing false：假播放一开始就是「暂停」状态（用来验「暂停 5 秒后收起」）。
            // --ez toggle true：把假播放的播放态翻一下（用来验「暂停 / 恢复播放」）。
            val dbgFake = IntentFilter("com.duolauncher.action.ISLAND_FAKE_MEDIA")
            val r4 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val it2 = intent
                    if (it2?.getBooleanExtra("stop", false) == true) {
                        DuoState.nowPlaying = null
                    } else if (it2?.getBooleanExtra("toggle", false) == true) {
                        // 翻一下播放态：走的是「暂停 / 恢复播放」同一条路（syncPlaying）
                        DuoState.nowPlaying?.let { DuoState.nowPlaying = it.copy(playing = !it.playing) }
                    } else {
                        DuoState.nowPlaying = com.duolauncher.data.NowPlaying(
                            "测试曲目", "测试歌手", null, "com.duolauncher.debug", null,
                            !(it2?.getBooleanExtra("playing", true) == false), "debug|1"
                        )
                    }
                    recompute()
                    // 调试用：强制把胶囊叫醒。
                    // 造假的内容跟之前一模一样，publish 会因相等判断跳过，
                    // 「暂停 5 秒后收起」把胶囊收着的时候，光靠 recompute 叫不回来。
                    IslandOverlay.wakeUp()
                }
            }
            registerDebug(context, r4, dbgFake)
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_FAKE_FULLSCREEN --ez on true
            // 强制进入/退出「全屏」状态，用来在没有视频应用的机器上核对
            // 「全屏时收起胶囊、退出全屏后自动恢复」这条链路。
            val dbgFs = IntentFilter("com.duolauncher.action.ISLAND_FAKE_FULLSCREEN")
            val r5 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val on = intent?.getBooleanExtra("on", true) ?: true
                    forcedFullscreen = if (intent?.hasExtra("release") == true) null else on
                    android.util.Log.i("IslandTriggers", "fake fullscreen=$forcedFullscreen")
                    // 让探测循环立刻走一遍：模拟「退出全屏」时全靠它把胶囊叫回来
                    fullscreenRunnable.run()
                }
            }
            registerDebug(context, r5, dbgFs)
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_NOTIF_TEST --es pkg com.xxx
            // 单独试「撤掉某 App 的媒体通知」这一步的效果，以及它还在不在：
            // 撤不掉说明它带媒体前台服务活着（Android 不让第三方强杀这种进程）。
            val dbgNotif = IntentFilter("com.duolauncher.action.ISLAND_NOTIF_TEST")
            val r6 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val pkg = intent?.getStringExtra("pkg").orEmpty()
                    if (pkg.isBlank()) return
                    val n = com.duolauncher.service.DuoNotificationListener.dismissMediaNotification(pkg)
                    val alive = com.duolauncher.service.DuoNotificationListener.hasMediaNotification(pkg)
                    android.util.Log.i("IslandDbg", "撤媒体通知 $pkg 请求 $n 条，仍在=$alive")
                }
            }
            registerDebug(context, r6, dbgNotif)
        }

        // 屏幕开关：息屏后覆盖层不重绘（省电），亮屏时把频谱 / 滚动叫醒。
        runCatching {
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val on = intent?.action == Intent.ACTION_SCREEN_ON
                    IslandOverlay.onScreenStateChanged(on)
                }
            }
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(r, f)
            }
            screenReceiver = r
        }

        registered = true
        audioHandler.post(idleRunnable)
        audioHandler.post(fullscreenRunnable)
        recompute()
    }

    /**
     * 注册一个调试用广播接收器。
     *
     * 这些广播是给 `adb shell am broadcast` 用的，所以必须 EXPORTED——
     * 否则 adb（另一个 uid）发过来的广播收不到。
     * 记进 [debugReceivers]，方便 [stop] 反注册。
     */
    private fun registerDebug(context: Context, r: BroadcastReceiver, f: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(r, f, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(r, f)
        }
        debugReceivers.add(r to f)
    }

    fun stop() {
        registered = false
        audioHandler.removeCallbacks(idleRunnable)
        audioHandler.removeCallbacks(fullscreenRunnable)
        // 反注册：服务重连时不留一堆孤儿 receiver（每个都会在主线程跑一遍回调）
        val context = ctx
        if (context != null) {
            debugReceivers.forEach { (r, f) ->
                runCatching { context.unregisterReceiver(r) }
            }
            screenReceiver?.let { r -> runCatching { context.unregisterReceiver(r) } }
        }
        debugReceivers.clear()
        screenReceiver = null
        IslandState.publish(null)
    }

    /** 通知监听服务每次刷新媒体 / 通知计数后调用 */
    fun onNotificationStateChanged() = recompute()

    /**
     * 判据：**系统状态栏此刻是「被藏起来」而不是「本来就没有」**。
     *
     * 沉浸式全屏（视频全屏、游戏、看图）下，状态栏的 InsetsSource 会变成不可见，
     * 于是 `getInsets(statusBars())` 返回 0，而 `getInsetsIgnoringVisibility` 仍是状态栏高度——
     * 这一对差值就是「藏起来了」。窗口列表判断不了这件事：状态栏窗口在沉浸态下
     * 照样报满整条 bounds（实测 Android 13）。
     *
     * 唯一的例外是桌面自己：桌面本来就是贴着状态栏画的全屏界面，状态栏那一条也藏，
     * 所以桌面在前台时直接判「不全屏」，否则一桌面胶囊就被藏没了。
     *
     * 读不到就判「不全屏」：宁可多显示一次，也不能因为读不到就让胶囊永远不出现。
     */
    private fun detectFullscreen(): Boolean {
        forcedFullscreen?.let { return it }
        if (DuoState.homeForeground) return false
        if (Build.VERSION.SDK_INT < 30) return false
        val svc = DuoLockService.current() ?: return false
        return runCatching {
            val wm = svc.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            val ins = wm.currentWindowMetrics.windowInsets
            val sb = ins.getInsets(android.view.WindowInsets.Type.statusBars()).top
            val full = ins.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
            full > 0 && sb == 0
        }.getOrDefault(false)
    }

    /**
     * 封面主导色：按封面 Bitmap 缓存。
     *
     * 算一次主色要把封面缩到 12×12 再逐像素采样（144 次 getPixel + 一次缩放），
     * 一张几百 KB 的封面算一遍不便宜；而 recompute 一秒要被叫好几次，
     * 不缓存就是纯浪费。封面换了 Bitmap 自然就换了缓存。
     */
    private var accentArt: Bitmap? = null
    private var accentValue: Int? = null

    private fun accentOf(art: Bitmap?): Int? {
        if (art == null) return null
        if (art === accentArt) return accentValue
        accentArt = art
        accentValue = IslandOverlay.coverAccent(art)
        return accentValue
    }

    /**
     * 媒体状态的指纹：包名 + 歌名 + 歌手 + 播放态。
     *
     * 它变了 = 用户切歌了 / 暂停了 / 继续了。这时候要把胶囊叫醒——
     * 「暂停 5 秒后收起」把胶囊收掉之后，内容一样的话 `publish` 会因相等判断
     * 直接跳过，胶囊就再也回不来了（切歌能回来是靠内容变了，播放态变了没人管）。
     */
    private var lastMediaSig: String? = null

    /**
     * 被长按「关闭」掉的那次播放：包名。
     *
     * 长按只关**这一次**胶囊，功能总开关不动（下次再放歌胶囊照常出来）。
     * 但放歌 App 被杀之后，系统的媒体会话不会立刻消失（要等系统回收，
     * 中间监听服务还会回调几次「还在播」），这段时间胶囊会立刻又冒出来。
     * 所以这里把那个包名按住，等会话真的没了或者换成别的 App 再解除。
     */
    private var dismissedPkg: String? = null

    /** 按住到什么时候（uptimeMillis）。会话先没了会提前解除。 */
    private var dismissedUntil = 0L

    /** 长按后最多按住多久（毫秒）。App 没被杀掉的话，到点后胶囊照旧回来。 */
    private const val DISMISS_HOLD_MS = 15_000L

    /**
     * 长按胶囊：关掉**当前这个**胶囊，并停掉正在放歌的那个 App。
     *
     * 注意这里**不动** [DuoState.islandEnabled]——那是功能总开关，
     * 长按只管这一次；下次再放歌，胶囊还会出来。
     */
    fun dismissCurrent(pkg: String?) {
        dismissedPkg = pkg
        dismissedUntil = android.os.SystemClock.uptimeMillis() + DISMISS_HOLD_MS
        android.util.Log.i("IslandTriggers", "长按关闭当前胶囊：按住 $pkg")
        // 内容先清掉：胶囊立刻消失，不用等会话回收
        IslandState.publish(null)
        recompute()
    }

    /** 任何状态变化都汇到这里，按优先级挑一条 */
    fun recompute() {
        if (!DuoState.islandEnabled) {
            IslandState.publish(null)
            return
        }
        // 全屏画面（视频全屏、游戏、看图）里不挂胶囊：预览除外，否则设置页没法调外观
        if (fullscreen && !IslandOverlay.isPreviewing()) {
            IslandState.publish(null)
            return
        }

        // 唯一的内容：音乐真的在播才上岛，其余情况胶囊整体消失
        val np = DuoState.nowPlaying

        // 被长按关掉的那次播放：放歌 App 被杀之后，系统媒体会话不会立刻消失
        // （要等系统回收，中间还会回调几次「还在播」），这段时间胶囊会立刻又冒出来。
        // 这里按住那个包名：同一个 App 的内容一律不显示，
        // 直到会话真的没了（可以立刻恢复）、换成别的 App 在播，或者按住时限到了。
        var suppressed = false
        if (dismissedPkg != null) {
            val expired = android.os.SystemClock.uptimeMillis() >= dismissedUntil
            val gone = np == null
            val otherApp = np != null && np.packageName != dismissedPkg
            if (expired || gone || otherApp) {
                dismissedPkg = null
            } else {
                suppressed = true
            }
        }

        val content: IslandState.Content? = if (np != null && !suppressed) {
            IslandState.Content(
                "music", np.title, np.artist,
                { DuoNotificationListener.togglePlayPause() }, np.packageName, np.sessionActivity,
                np.art, accentOf(np.art)
            )
        } else null

        // 没有内容时什么都不显示
        IslandState.publish(content)

        // 媒体状态变了 → 胶囊重新出现（哪怕刚被「暂停 5 秒后收起」收掉）
        val sig = if (np == null) "" else "${np.packageName}|${np.title}|${np.artist}|${np.playing}"
        if (sig != lastMediaSig) {
            lastMediaSig = sig
            // 只有「还在放」才把胶囊叫回来：
            // 只是暂停的话就别叫了——刚被自动消失收掉，又冒出来一个暂停的胶囊很别扭。
            // 被长按按住的那次播放同样不叫。
            if (np != null && np.playing && !suppressed) IslandOverlay.wakeUp() else IslandOverlay.syncPlaying()
        }
    }
}
