package com.duolauncher.overlay

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import com.duolauncher.data.DuoState
import com.duolauncher.service.DuoLockService
import com.duolauncher.service.DuoNotificationListener
import java.util.concurrent.Executors

/**
 * 灵动岛的十类触发源。
 *
 * 常驻入口只有一个：无障碍服务。这里只注册系统广播 / 回调，平时不唤醒；
 * 任何一项状态变化都汇到 [recompute]，由它按固定优先级挑一条发布给覆盖层。
 * 没有启用的触发项完全不参与判定，也不会去读相应系统状态。
 */
object IslandTriggers {

    /** 瞬时事件停留时长（毫秒），到点退回常驻态 */
    private const val EVENT_HOLD_MS = 6_000L

    /** key 到名称资源，设置页按这个顺序渲染开关 */
    val ALL: List<Pair<String, Int>> = listOf(
        "notification" to com.duolauncher.R.string.island_t_notification,
        "call" to com.duolauncher.R.string.island_t_call,
        "music" to com.duolauncher.R.string.island_t_music,
        "recorder" to com.duolauncher.R.string.island_t_recorder,
        "screenrecord" to com.duolauncher.R.string.island_t_screenrecord,
        "battery" to com.duolauncher.R.string.island_t_battery,
        "ringer" to com.duolauncher.R.string.island_t_ringer,
        "hotspot" to com.duolauncher.R.string.island_t_hotspot,
        "dnd" to com.duolauncher.R.string.island_t_dnd,
        "wifi" to com.duolauncher.R.string.island_t_wifi
    )

    private var ctx: Context? = null
    private var registered = false

    @Volatile private var callActive = false
    @Volatile private var recorderActive = false
    @Volatile private var screenRecordActive = false
    @Volatile private var batteryLow = false
    @Volatile private var batteryText = ""
    @Volatile private var batteryPct = -1
    @Volatile private var ringerText = ""
    @Volatile private var hotspotOn = false
    @Volatile private var dndOn = false
    @Volatile private var wifiOn = false

    /**
     * 当前是不是「全屏画面」（视频全屏 / 游戏 / 看图）。
     *
     * 这类界面把系统状态栏藏起来了，胶囊再挂在画面正中间就只有碍事——
     * 全屏时一律不显示，退出全屏自动回来。
     */
    @Volatile private var fullscreen = false

    private var telephonyCallback: Any? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val audioHandler = Handler(Looper.getMainLooper())
    /** 常驻态每秒只看一次分钟有没有变；内容不变时 publish 会被短路，不会重绘 */
    private val idleRunnable = object : Runnable {
        override fun run() {
            if (DuoState.islandEnabled) {
                // 自愈：个别 ROM 会在解锁、切分辨率、清理后台时把覆盖层窗口收掉，
                // 而服务本身还连着——每 5 秒确认一次，掉了就补挂回来。
                if (!IslandOverlay.isAttached()) {
                    DuoLockService.current()?.let { IslandOverlay.ensure(it) }
                }
                if (DuoState.islandAlwaysOn &&
                    (IslandState.current == null || IslandState.current?.key == "idle")
                ) {
                    recompute()
                }
            }
            audioHandler.postDelayed(this, 5_000L)
        }
    }
    private val audioRunnable = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            // 只有用户开了「录音机」触发项才去问系统，别为关着的功能空转
            if (DuoState.islandEnabled && "recorder" in DuoState.islandTriggers) {
                val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val active = runCatching { am?.activeRecordingConfigurations?.isNotEmpty() == true }
                    .getOrDefault(false)
                setRecorderActive(active)
            } else if (recorderActive) {
                setRecorderActive(false)
            }
            audioHandler.postDelayed(this, 2_500L)
        }
    }

    /**
     * 全屏检测：状态栏藏没藏起来没有广播可听（无障碍事件按包过滤了，不能为它放开全量监听），
     * 只能定时问一次。1.5 秒一次很轻：就一次读系统 insets 的调用。
     */
    private val fullscreenRunnable = object : Runnable {
        override fun run() {
            if (DuoState.islandEnabled) {
                val now = detectFullscreen()
                if (now != fullscreen) {
                    fullscreen = now
                    android.util.Log.i("IslandTriggers", "fullscreen=$now → 重算胶囊显示")
                    recompute()
                }
            } else if (fullscreen) {
                fullscreen = false
            }
            audioHandler.postDelayed(this, 1_500L)
        }
    }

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

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra("level", -1)
                    val scale = intent.getIntExtra("scale", 100).coerceAtLeast(1)
                    val pct = level * 100 / scale
                    batteryText = "电量 $pct%"
                    batteryPct = pct
                    batteryLow = level in 0..20 && intent.getIntExtra("plugType", 0) == 0
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                    val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ringerText = when (am?.ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> "静音模式"
                        AudioManager.RINGER_MODE_VIBRATE -> "振动模式"
                        else -> ""
                    }
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    dndOn = nm?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                }
                "android.net.wifi.WIFI_AP_STATE_CHANGED" -> {
                    hotspotOn = intent.getIntExtra("wifi_state", -1) == 13
                }
                Intent.ACTION_SCREEN_ON -> Unit
            }
            recompute()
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
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
        }

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (Build.VERSION.SDK_INT >= 31 && tm != null) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    callActive = state != TelephonyManager.CALL_STATE_IDLE
                    recompute()
                }
            }
            runCatching {
                tm.registerTelephonyCallback(executor, cb)
                telephonyCallback = cb
            }
        } else if (tm != null) {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                override fun onCallStateChanged(state: Int, incomingNumber: String?) {
                    callActive = state != TelephonyManager.CALL_STATE_IDLE
                    recompute()
                }
            }
            runCatching {
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                telephonyCallback = listener
            }
        }

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    wifiOn = true; recompute()
                }
                override fun onLost(network: Network) {
                    wifiOn = false; recompute()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    wifiOn = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    recompute()
                }
            }
            runCatching {
                cm.registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb
                )
                networkCallback = cb
            }
        }
        registered = true
        audioHandler.post(audioRunnable)
        audioHandler.post(idleRunnable)
        audioHandler.post(fullscreenRunnable)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ringerText = when (am?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "静音模式"
            AudioManager.RINGER_MODE_VIBRATE -> "振动模式"
            else -> ""
        }
        recompute()
    }

    fun stop() {
        val context = ctx ?: return
        if (registered) runCatching { context.unregisterReceiver(receiver) }
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        when (val cb = telephonyCallback) {
            is TelephonyCallback -> runCatching { tm?.unregisterTelephonyCallback(cb) }
            is PhoneStateListener -> runCatching {
                @Suppress("DEPRECATION")
                tm?.listen(cb, PhoneStateListener.LISTEN_NONE)
            }
        }
        networkCallback?.let { cb ->
            runCatching {
                (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.unregisterNetworkCallback(cb)
            }
        }
        telephonyCallback = null
        networkCallback = null
        registered = false
        audioHandler.removeCallbacks(audioRunnable)
        audioHandler.removeCallbacks(idleRunnable)
        audioHandler.removeCallbacks(fullscreenRunnable)
        IslandState.publish(null)
    }

    /** 通知监听服务每次刷新媒体 / 通知计数后调用 */
    fun onNotificationStateChanged() = recompute()

    /**
     * 录屏识别：Android 14+ 的 MediaProjection 一定会发一条常驻通知，
     * 从标题里认「屏幕录制 / Screen recording」，比反射系统服务稳。
     */
    fun onNotificationPosted(title: CharSequence?, posted: Boolean) {
        val t = title?.toString().orEmpty()
        if (t.contains("录制", true) || t.contains("录屏", true) || t.contains("screen record", true)) {
            screenRecordActive = posted
            recompute()
        }
    }

    /** 录音检测由通知服务侧定时刷新（getActiveRecordingConfigurations 需要 RECORD_AUDIO） */
    fun setRecorderActive(active: Boolean) {
        if (recorderActive == active) return
        recorderActive = active
        recompute()
    }

    /**
     * 瞬时事件：通知到达、静音 / 热点 / 勿扰 / WiFi 这类「状态切换」只弹 [EVENT_HOLD_MS] 毫秒，
     * 到点自动退回常驻的时间和电量。
     *
     * 之前这些项是「只要成立就一直占着」——手机常年有未读通知、常年连着 WiFi，
     * 于是常驻的时间电量几乎永远轮不上，看起来就是「灵动岛什么都不显示」。
     */
    private var eventKey: String? = null
    private var eventText: String = ""
    private var eventDetail: String = ""
    private var eventPkg: String? = null
    private var eventAction: (() -> Unit)? = null
    private var eventUntil = 0L
    /** 各状态项上一次的值，用来判断「变了才弹」 */
    private val lastState = HashMap<String, String>()

    private val eventExpire = Runnable { recompute() }

    private fun fireEvent(
        key: String,
        text: String,
        detail: String = "",
        pkg: String? = null,
        action: (() -> Unit)? = null,
        hold: Long = EVENT_HOLD_MS
    ) {
        eventKey = key
        eventText = text
        eventDetail = detail
        eventPkg = pkg
        eventAction = action
        eventUntil = android.os.SystemClock.elapsedRealtime() + hold
        audioHandler.removeCallbacks(eventExpire)
        audioHandler.postDelayed(eventExpire, hold + 60L)
    }

    /** 状态类触发项：值变了才弹一次，值回到空（状态解除）不弹 */
    private fun stateEvent(key: String, value: String, pkg: String? = null) {
        if (lastState[key] == value) return
        lastState[key] = value
        if (value.isNotEmpty()) fireEvent(key, value, pkg = pkg)
    }

    /** 有新通知进来时由通知监听服务调用：弹 6 秒「N 条通知」 */
    fun onNotificationArrived() {
        if (!DuoState.islandEnabled) return
        if ("notification" !in DuoState.islandTriggers) return
        val n = DuoState.notifCounts.values.sum()
        if (n <= 0) return
        val lastPkg = DuoState.notifCounts.keys.firstOrNull()?.substringBefore("@")
        fireEvent(
            "notification", "$n 条通知", pkg = lastPkg,
            action = { DuoLockService.expandNotifications() }
        )
        recompute()
    }

    /** 常驻态内容：时间 + 电量，点开也没有详情可展开 */
    private fun idleContent(): IslandState.Content {
        val cal = java.util.Calendar.getInstance()
        val hh = cal.get(java.util.Calendar.HOUR_OF_DAY).toString().padStart(2, '0')
        val mm = cal.get(java.util.Calendar.MINUTE).toString().padStart(2, '0')
        val bat = if (batteryPct in 0..100) "$batteryPct%" else ""
        return IslandState.Content("idle", "$hh:$mm", detail = bat)
    }

    /** 任意状态变化都汇到这里，按优先级挑一条 */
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
        val settingsPkg = "com.android.settings"
        val dialerPkg = runCatching {
            val dial = Intent(Intent.ACTION_DIAL).setData(android.net.Uri.parse("tel:"))
            ctx?.packageManager?.resolveActivity(dial, 0)?.activityInfo?.packageName
        }.getOrNull()?.takeIf { it.isNotBlank() }

        // 状态类触发项先做「变化检测」，变了就排一条瞬时事件（不做常驻占位）
        if ("ringer" in on) stateEvent("ringer", ringerText, settingsPkg)
        if ("hotspot" in on) stateEvent("hotspot", if (hotspotOn) "个人热点已开启" else "", settingsPkg)
        if ("dnd" in on) stateEvent("dnd", if (dndOn) "勿扰模式已开启" else "", settingsPkg)
        if ("wifi" in on) stateEvent("wifi", if (wifiOn) "WiFi 已连接" else "", settingsPkg)

        val eventAlive = eventKey?.let { it in on } == true &&
            android.os.SystemClock.elapsedRealtime() < eventUntil

        val content: IslandState.Content? = when {
            "call" in on && callActive ->
                IslandState.Content("call", "通话中", pkg = dialerPkg)
            "music" in on && DuoState.nowPlaying != null -> {
                val np = DuoState.nowPlaying!!
                IslandState.Content(
                    "music", np.title, np.artist,
                    { DuoNotificationListener.togglePlayPause() }, np.packageName, np.sessionActivity,
                    np.art, IslandOverlay.coverAccent(np.art)
                )
            }
            "recorder" in on && recorderActive -> IslandState.Content("recorder", "正在录音")
            "screenrecord" in on && screenRecordActive -> IslandState.Content("screenrecord", "正在录屏")
            "battery" in on && batteryLow ->
                IslandState.Content("battery", batteryText.ifBlank { "电量低" }, pkg = settingsPkg)
            eventAlive -> IslandState.Content(
                eventKey!!, eventText, eventDetail, eventAction, eventPkg
            )
            else -> null
        }
        // 没有事件时挂回常驻态；常驻关掉就真的什么都不显示
        IslandState.publish(content ?: if (DuoState.islandAlwaysOn) idleContent() else null)
    }
}