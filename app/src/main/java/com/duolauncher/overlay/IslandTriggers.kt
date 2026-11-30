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
 * 灵动胶囊的触发源。
 *
 * 现在只剩「音乐胶囊」一种：胶囊只在真的有音乐在播时出现，
 * 其余类别（通知 / 低电量 / 充电 / 耳机 / 录音 / 录屏 / 静音 / 热点 / 免扰 / WiFi / VPN）
 * 整体下线——既不在设置页里出现，运行时也不再读取相应系统状态。
 *
 * 常驻入口只有一个：无障碍服务。这里只注册必要的回调，平时不唤醒；
 * 状态变化都汇到 [recompute]，由它决定要不要发布内容给覆盖层。
 */
object IslandTriggers {

    /**
     * key 到名称资源，设置页按这个顺序渲染开关。
     *
     * 只留音乐这一项：胶囊的定位已经收敛成「音乐胶囊」，
     * 其他类别既没人用，又要多注册一堆广播/回调白费电。
     */
    val ALL: List<Pair<String, Int>> = listOf(
        "music" to com.duolauncher.R.string.island_t_music
    )

    /** ALL 里的全部 key（存档迁移时用来裁掉已下线的项） */
    val ALL_KEYS: Set<String> = ALL.map { it.first }.toSet()

    private var ctx: Context? = null
    private var registered = false

    /**
     * 当前是不是「全屏画面」（视频全屏 / 游戏 / 看图）。
     *
     * 这类界面把系统状态栏藏起来了，胶囊再挂在画面正中间就只有碍事——
     * 全屏时一律不显示，退出全屏自动回来。
     */
    @Volatile private var fullscreen = false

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
            if (DuoState.islandEnabled && IslandState.current != null) {
                need = true
                val now = detectFullscreen()
                if (now != fullscreen) {
                    fullscreen = now
                    android.util.Log.i("IslandTriggers", "fullscreen=$now → 重算胶囊显示")
                    recompute()
                }
            } else if (fullscreen) {
                fullscreen = false
            }
            // 没有内容的时候胶囊根本不显示，没必要盯全屏，放慢到 6 秒
            audioHandler.postDelayed(this, if (need) 1_500L else 6_000L)
        }
    }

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
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r, dbg, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(r, dbg)
            }
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_PREVIEW_MULTI
            // 演示「音乐 + 通话」并存的两段胶囊
            val dbgMulti = IntentFilter("com.duolauncher.action.ISLAND_PREVIEW_MULTI")
            val r2 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    ctx2?.let { IslandOverlay.preview(it, IslandOverlay.sampleMultiContent(), expand = false) }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r2, dbgMulti, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(r2, dbgMulti)
            }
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
                            "content=${c?.key}/${c?.text} trig=${DuoState.islandTriggers}"
                    )
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r3, dbgDump, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(r3, dbgDump)
            }
        }

        registered = true
        audioHandler.post(idleRunnable)
        audioHandler.post(fullscreenRunnable)
        recompute()
    }

    fun stop() {
        registered = false
        audioHandler.removeCallbacks(idleRunnable)
        audioHandler.removeCallbacks(fullscreenRunnable)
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
        val on = DuoState.islandTriggers

        // 只有音乐一种内容：真的在播才上岛，其余情况胶囊整体消失
        val content: IslandState.Content? = if ("music" in on && DuoState.nowPlaying != null) {
            val np = DuoState.nowPlaying!!
            IslandState.Content(
                "music", np.title, np.artist,
                { DuoNotificationListener.togglePlayPause() }, np.packageName, np.sessionActivity,
                np.art, accentOf(np.art)
            )
        } else null

        // 没有内容时什么都不显示
        IslandState.publish(content)
    }
}
