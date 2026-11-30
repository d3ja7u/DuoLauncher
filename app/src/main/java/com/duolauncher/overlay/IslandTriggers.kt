package com.duolauncher.overlay

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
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
import com.duolauncher.service.NotifyViewButtons
import com.duolauncher.util.Lang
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

    /**
     * 「空闲」要连续这么久才认定通话真的结束（毫秒）。
     *
     * 挂断和紧接着打进来的新电话之间状态会抖一下，
     * 太早认定空闲会让胶囊上闪一次「来电」，所以留个缓冲。
     */
    private const val IDLE_CONFIRM_MS = 1_500L

    /** key 到名称资源，设置页按这个顺序渲染开关 */
    val ALL: List<Pair<String, Int>> = listOf(
        "notification" to com.duolauncher.R.string.island_t_notification,
        "call" to com.duolauncher.R.string.island_t_call,
        "music" to com.duolauncher.R.string.island_t_music,
        "recorder" to com.duolauncher.R.string.island_t_recorder,
        "screenrecord" to com.duolauncher.R.string.island_t_screenrecord,
        "battery" to com.duolauncher.R.string.island_t_battery,
        "charger" to com.duolauncher.R.string.island_t_charger,
        "headset" to com.duolauncher.R.string.island_t_headset,
        "bluetooth" to com.duolauncher.R.string.island_t_bluetooth,
        "vpn" to com.duolauncher.R.string.island_t_vpn,
        "ringer" to com.duolauncher.R.string.island_t_ringer,
        "hotspot" to com.duolauncher.R.string.island_t_hotspot,
        "dnd" to com.duolauncher.R.string.island_t_dnd,
        "wifi" to com.duolauncher.R.string.island_t_wifi
    )

    private var ctx: Context? = null
    private var registered = false

    @Volatile private var callActive = false
    @Volatile private var recorderActive = false
    /**
     * 录音的两个判据。
     *
     * [recorderByConfig] 走 AudioManager.activeRecordingConfigurations：准，但录音机
     * 退到后台后 Android 15 起就不再返回（后台麦克风隐私限制），所以前台录音时才有值。
     * [recorderByNotice] 走录音应用的常驻通知：录音时它必然在，后台也在。
     * 两个判据取或，才是「正在录音」。
     */
    @Volatile private var recorderByConfig = false
    @Volatile private var recorderByNotice = false
    @Volatile private var screenRecordActive = false
    @Volatile private var batteryLow = false
    @Volatile private var batteryText = ""
    @Volatile private var batteryPct = -1
    @Volatile private var ringerText = ""
    @Volatile private var hotspotOn = false
    @Volatile private var dndOn = false
    @Volatile private var wifiOn = false
    @Volatile private var charging = false
    @Volatile private var headsetOn = false
    @Volatile private var btAudioOn = false
    @Volatile private var vpnOn = false
    @Volatile private var callRinging = false

    /**
     * 通话状态机的内部状态。
     *
     * [rawCallState] 是各路信号源报上来的「原始状态」，只有它变了才动界面，
     * 免得每秒轮询都触发一次重绘。
     * [idleSince] 记下「第一次读到空闲」的时刻：要连续空闲一小段时间才认定通话真结束，
     * 否则挂断和紧接着的新来电之间会抖一下，胶囊上会闪一次「来电」。
     */
    @Volatile private var rawCallState = -1
    @Volatile private var idleSince = 0L

    /** 用户点了右段：把第二活动提到主位 */
    @Volatile private var preferSecond = false

    /** 计时类活动的开始时刻（elapsedRealtime），0 = 没在计时 */
    @Volatile private var callStart = 0L
    @Volatile private var recorderStart = 0L
    @Volatile private var screenRecordStart = 0L

    /** 录音应用包名（系统自带录音机；别的 ROM 可能是别的包） */
    @Volatile private var recorderPkg: String? = null

    /**
     * 录音现在是「暂停」还是「在录」。
     *
     * 以录音机自己通知里的按钮可见性为准（它显示暂停按钮就是在录，显示继续按钮就是暂停了）；
     * 通知读不到时退回「我们自己发的指令」来记。
     */
    @Volatile private var recorderPaused = false

    /** 录音通知里几个按钮的视图名候选 */
    private val REC_PAUSE_IDS = listOf("btn_pause", "btn_pause_record", "iv_pause", "btn_record_pause")
    private val REC_RESUME_IDS = listOf(
        "btn_goon_record", "btn_resume", "btn_continue", "btn_record_start", "btn_goon_play"
    )
    private val REC_STOP_IDS = listOf("btn_stop", "btn_record_stop", "iv_stop", "btn_stop_record")
    private val REC_BTN_GROUPS = mapOf(
        "pause" to REC_PAUSE_IDS,
        "resume" to REC_RESUME_IDS,
        "stop" to REC_STOP_IDS
    )

    /**
     * 卡片里的操作按钮缓存。
     *
     * 挂断 / 暂停 / 结束都靠通知里的动作，通知可能比通话状态晚一步才到，
     * 所以按钮列表单独缓存、每两秒半刷一次；状态没变就不换新对象，
     * 免得每秒钟重建一批 lambda 让胶囊白白重绘。
     */
    @Volatile private var callBtns: List<IslandState.Btn> = emptyList()
    @Volatile private var recBtns: List<IslandState.Btn> = emptyList()

    /**
     * 当前是不是「全屏画面」（视频全屏 / 游戏 / 看图）。
     *
     * 这类界面把系统状态栏藏起来了，胶囊再挂在画面正中间就只有碍事——
     * 全屏时一律不显示，退出全屏自动回来。
     */
    @Volatile private var fullscreen = false

    private var telephonyCallback: Any? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val audioHandler = Handler(Looper.getMainLooper())
    /** 常驻态每秒只看一次分钟有没有变；内容不变时 publish 会被短路，不会重绘 */
    private val idleRunnable = object : Runnable {
        override fun run() {
            // 自愈放在开关判断**外面**：DuoState 的存档可能比服务晚一步就位，
            // 若只在「已启用」时补挂，状态没加载完就会一直不挂窗口。
            // ensure() 自己会看开关，关着就 remove，不会误显示。
            if (!IslandOverlay.isAttached()) {
                DuoLockService.current()?.let { IslandOverlay.ensure(it) }
            }
            if (DuoState.islandEnabled) {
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
                recorderByConfig = active
                updateRecorderState()
            } else if (recorderActive) {
                recorderByConfig = false
                recorderByNotice = false
                updateRecorderState()
            }
            // 蓝牙耳机/音箱：getDevices 不需要权限，比监听蓝牙广播稳（后者要 BLUETOOTH_CONNECT）
            if (DuoState.islandEnabled && "bluetooth" in DuoState.islandTriggers) {
                val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val bt = runCatching {
                    am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        ?.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true
                }.getOrDefault(false)
                if (bt != btAudioOn) {
                    btAudioOn = bt
                    stateEvent("bluetooth", if (bt) "蓝牙音频已连接" else "")
                }
            } else if (btAudioOn) {
                btAudioOn = false
            }
            // 卡片操作按钮跟着通知走：通知可能晚一步才挂上，所以定期重取一次
            if (DuoState.islandEnabled) {
                refreshActionButtons()
            }
            audioHandler.postDelayed(this, 2_500L)
        }
    }

    /**
     * 重新收集卡片里的操作按钮。
     *
     * 挂断 / 接听 / 暂停 / 结束都复用对应应用「正在显示的通知」里的动作按钮：
     * 动作由原应用自己执行，不需要申请电话类的额外权限，各家 ROM 的兼容性也最好。
     */
    private fun refreshActionButtons() {
        callBtns = when {
            callRinging -> {
                // 拿到了「电话筛选」角色：系统来电界面已经被我们挡住，接听/拒接走自己的通道
                if (com.duolauncher.service.DuoCallController.hasIncoming) {
                    listOf(
                        IslandState.Btn(
                            Lang.s(com.duolauncher.R.string.island_btn_answer),
                            action = { com.duolauncher.service.DuoCallController.accept() }
                        ),
                        IslandState.Btn(
                            Lang.s(com.duolauncher.R.string.island_btn_hangup),
                            action = { com.duolauncher.service.DuoCallController.reject() },
                            danger = true, icon = 2
                        )
                    )
                } else {
                    val a = DuoNotificationListener.notificationAction(null, "接听", "接听电话", "answer")
                    if (a == null) emptyList()
                    else listOf(IslandState.Btn(Lang.s(com.duolauncher.R.string.island_btn_answer), action = { a.second() }))
                }
            }
            callActive -> {
                // 优先用通话通知里的挂断动作；没有就按媒体键挂断（不需要任何电话类权限）
                val a = DuoNotificationListener.notificationAction(
                    null, "挂断", "结束通话", "end call", "hang up"
                )
                val c = ctx
                listOf(
                    IslandState.Btn(
                        Lang.s(com.duolauncher.R.string.island_btn_hangup),
                        action = {
                            if (a != null) a.second()
                            else if (c != null) com.duolauncher.service.DuoCallController.hangUp(c)
                        },
                        danger = true, icon = 2
                    )
                )
            }
            else -> emptyList()
        }

        recBtns = if (recorderActive) {
            buildRecorderButtons()
        } else {
            recorderPaused = false
            emptyList()
        }
    }

    /**
     * 每秒探一次录音通知，判断「在录 / 已暂停」，并把状态喂给 [RecorderTiming]。
     *
     * 通知里的按钮是录音机自己摆的：在录时挂暂停按钮，已暂停时挂继续按钮。
     * 按钮藏起来了也照样能点（见 [NotifyViewButtons]），所以这里只看可见性。
     */
    private fun refreshRecorderState() {
        val rp = recorderPkg ?: return
        val c = ctx ?: return
        val sbn = DuoNotificationListener.activeNotificationOf(rp) ?: return
        val st = runCatching {
            NotifyViewButtons.probe(c, sbn, REC_BTN_GROUPS)
        }.getOrNull().orEmpty()
        val pause = st["pause"]
        val resume = st["resume"]
        var paused = recorderPaused
        if (pause?.visible == true && resume?.visible != true) paused = false
        else if (resume?.visible == true && pause?.visible != true) paused = true
        if (pause?.exists == true || resume?.exists == true) recorderPaused = paused
        RecorderTiming.update(!paused, sbn.postTime, System.currentTimeMillis())
    }

    /**
     * 录音卡上的「暂停 / 继续」和「结束」。
     *
     * 按钮直接点录音应用常驻通知里的那两个图标（见 [NotifyViewButtons]）：
     * 那些 PendingIntent 是录音应用自己创建的，发过去等于「它启自己的服务」，
     * 不受我们后台启动服务的限制；而且按钮隐藏了也照样能发
     * （本机录音机录音时只显示录音红点，暂停按钮是藏着的）。
     *
     * 点不动（别的录音机换了写法）时退回无障碍：把通知栏拉下来点通知里的按钮。
     */
    private fun buildRecorderButtons(): List<IslandState.Btn> {
        val rp = recorderPkg ?: return emptyList()
        val sbn = DuoNotificationListener.activeNotificationOf(rp)
        val c = ctx
        val out = ArrayList<IslandState.Btn>(2)

        // 录音机自己的通知会告诉我们现在是「在录」还是「已暂停」：
        // 在录时它显示暂停按钮，已暂停时显示继续按钮。
        val paused = recorderPaused
        // 暂停 / 继续 是同一个开关：按当前状态点不同的那个按钮
        out += IslandState.Btn(
            Lang.s(
                if (paused) com.duolauncher.R.string.island_btn_resume
                else com.duolauncher.R.string.island_btn_pause
            ),
            action = {
                val ids = if (paused) REC_RESUME_IDS else REC_PAUSE_IDS
                val ok = c != null && sbn != null &&
                    runCatching { NotifyViewButtons.click(c, sbn, ids) }.getOrDefault(false)
                recorderPaused = if (ok) !paused else paused
                android.util.Log.i("IslandDbg", "recorder toggle paused=$paused click=$ok")
                if (!ok) {
                    DuoLockService.current()?.clickRecorderControl(
                        rp,
                        listOf("暂停", "pause"),
                        listOf("btn_pause", "action0", "recordButton")
                    )
                }
                refreshActionButtons()
                recompute()
            },
            icon = if (paused) 3 else 1
        )

        out += IslandState.Btn(
            Lang.s(com.duolauncher.R.string.island_btn_stop),
            action = {
                val ok = c != null && sbn != null &&
                    runCatching { NotifyViewButtons.click(c, sbn, REC_STOP_IDS) }.getOrDefault(false)
                android.util.Log.i("IslandDbg", "recorder stop click=$ok")
                if (!ok) {
                    DuoLockService.current()?.clickRecorderControl(
                        rp,
                        listOf("停止", "结束", "完成", "stop", "save"),
                        listOf("btn_stop", "action1", "stopButton")
                    )
                }
                recorderPaused = false
                refreshActionButtons()
                recompute()
            },
            danger = true,
            icon = 2
        )
        return out
    }

    /**
     * 通话 / 录音 / 录屏的计时：只在这类活动进行时才每秒重算一次。
     * 平时完全不跑，不会为了一个秒数让整个覆盖层每秒刷新。
     */
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (DuoState.islandEnabled) {
                // 通话状态主动对一次：有些 ROM 不把「接通」这一跳回调给监听器
                syncCallState()
                if (callActive || recorderActive || screenRecordActive) {
                    // 录音：每秒确认一次「在录 / 已暂停」，计时器才知道该不该继续涨
                    if (recorderActive) refreshRecorderState()
                    recompute()
                }
            }
            audioHandler.postDelayed(this, 1_000L)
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
                    // 「plugged」才是 ACTION_BATTERY_CHANGED 里真正的插电标志
                    // （0 未插 / 1 交流 / 2 USB / 4 无线）。没有 plugType 这个 extra。
                    val plugged = intent.getIntExtra("plugged", 0) != 0
                    val status = intent.getIntExtra("status", -1)
                    charging = plugged && status != 1
                    batteryLow = level in 0..20 && !plugged
                    if ("charger" in DuoState.islandTriggers) {
                        // 三种状态分开说：正在充 / 已充满 / 只是插着电源（涓流、充电暂停）
                        val text = when {
                            !plugged -> ""
                            status == 2 -> "正在充电 · $pct%"
                            status == 5 -> "已充满 · $pct%"
                            else -> "已接入电源 · $pct%"
                        }
                        // 判重用「插没插电」，不拿带百分比的文本判重——否则电量一格一格变就反复弹。
                        stateEvent("charger", text, dedup = if (plugged) "on" else "")
                    }
                }
                // 有线耳机插拔（免权限）；蓝牙音频由 audioRunnable 轮询
                Intent.ACTION_HEADSET_PLUG -> {
                    val on = intent.getIntExtra("state", 0) == 1
                    if (on != headsetOn) {
                        headsetOn = on
                        if ("headset" in DuoState.islandTriggers) {
                            stateEvent("headset", if (on) "耳机已连接" else "")
                        }
                    }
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
                        "dump enabled=${DuoState.islandEnabled} always=${DuoState.islandAlwaysOn} " +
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
            // adb shell am broadcast -a com.duolauncher.action.ISLAND_FAKE \
            //     --es key charger --es text "正在充电 · 65%"
            // 模拟某个触发项弹出来的样子，用来核对单个活动的外观，
            // 不用真去插耳机、开 VPN 这些。
            val dbgFake = IntentFilter("com.duolauncher.action.ISLAND_FAKE")
            val r4 = object : BroadcastReceiver() {
                override fun onReceive(ctx2: Context?, intent: Intent?) {
                    val key = intent?.getStringExtra("key") ?: return
                    val text = intent.getStringExtra("text") ?: ""
                    val detail = intent.getStringExtra("detail") ?: ""
                    val hold = intent.getLongExtra("hold", 10_000L)
                    if (!DuoState.islandEnabled) return
                    fireEvent(key, text, detail, hold = hold)
                    recompute()
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(r4, dbgFake, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(r4, dbgFake)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(Intent.ACTION_HEADSET_PLUG)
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
                    feedCallState(state, "cb")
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
                    feedCallState(state, "listener")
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
            // VPN：单独挂一个回调，连上/断开时弹 6 秒
            val vpnCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    vpnOn = true
                    if ("vpn" in DuoState.islandTriggers) stateEvent("vpn", "VPN 已连接")
                    recompute()
                }
                override fun onLost(network: Network) {
                    vpnOn = false
                    recompute()
                }
            }
            runCatching {
                cm.registerNetworkCallback(
                    NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(), vpnCb
                )
                vpnCallback = vpnCb
            }
        }
        // 先读一遍当前状态，避免服务重连时把「本来就在充电/连着耳机」当成刚发生的变化弹一遍
        initStates(context)
        lastState["charger"] = if (charging) "on" else ""
        lastState["headset"] = if (headsetOn) "耳机已连接" else ""
        lastState["bluetooth"] = if (btAudioOn) "蓝牙音频已连接" else ""
        lastState["vpn"] = if (vpnOn) "VPN 已连接" else ""

        registered = true
        audioHandler.post(audioRunnable)
        audioHandler.post(idleRunnable)
        audioHandler.post(tickRunnable)
        audioHandler.post(fullscreenRunnable)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ringerText = when (am?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "静音模式"
            AudioManager.RINGER_MODE_VIBRATE -> "振动模式"
            else -> ""
        }
        recompute()
    }

    /** 启动时的一次性状态快照（sticky 电池广播 + 当前音频输出设备） */
    private fun initStates(c: Context) {
        runCatching {
            val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching
            val level = i.getIntExtra("level", -1)
            val scale = i.getIntExtra("scale", 100).coerceAtLeast(1)
            val pct = level * 100 / scale
            val plugged = i.getIntExtra("plugged", 0) != 0
            val status = i.getIntExtra("status", -1)
            batteryPct = pct
            batteryText = "电量 $pct%"
            charging = plugged && status != 1
            batteryLow = level in 0..20 && !plugged
        }
        runCatching {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val outs = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            headsetOn = outs.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            }
            btAudioOn = outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        }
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
        vpnCallback?.let { cb ->
            runCatching {
                (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.unregisterNetworkCallback(cb)
            }
        }
        telephonyCallback = null
        networkCallback = null
        vpnCallback = null
        registered = false
        // 状态机归零：下次重新 listen 时从头来，别把上一轮的「通话中」带过来
        rawCallState = -1
        idleSince = 0L
        audioHandler.removeCallbacks(tickRunnable)
        audioHandler.removeCallbacks(audioRunnable)
        audioHandler.removeCallbacks(idleRunnable)
        audioHandler.removeCallbacks(fullscreenRunnable)
        IslandState.publish(null)
    }

    /**
     * 各路信号（电话回调 / 每秒轮询）报上来的通话状态，统一走这里。
     *
     * 以前只有一个来源，而且挂断那一跳有 ROM 不回调：
     * 电话早就挂了，胶囊还停在「来电」，只能手动关开关才恢复。
     * 现在做三件事：
     * - 状态记在 rawCallState，真变了才动界面；
     * - 「空闲」要连续 IDLE_CONFIRM_MS 才认定通话结束（防抖）；
     * - 空闲判定优先用 Telecom 层（通话的实际管理者），Phone 层只作备胎。
     */
    private fun feedCallState(st: Int, from: String) {
        if (st < 0) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (st == TelephonyManager.CALL_STATE_IDLE) {
            if (idleSince == 0L) idleSince = now
            if (now - idleSince < IDLE_CONFIRM_MS) return
        } else {
            idleSince = 0L
        }
        if (st == rawCallState) return
        rawCallState = st
        android.util.Log.i("IslandDbg", "call state $from -> $st")
        onCallState(st)
    }

    /**
     * 通话状态变化：记下开始时刻，收起态就能像系统那样走秒。
     * 来电（RINGING）只显示「来电」不计时；接通（OFFHOOK）才开始计时。
     */
    private fun onCallState(state: Int) {
        callActive = state != TelephonyManager.CALL_STATE_IDLE
        callRinging = state == TelephonyManager.CALL_STATE_RINGING
        if (!callActive) {
            callStart = 0L
        } else if (!callRinging && callStart == 0L) {
            // 响铃期间不设开始时刻，转成接通才起算；通话中又来一路响铃时已有开始时刻，不重置
            callStart = android.os.SystemClock.elapsedRealtime()
        }
        recompute()
    }

    /**
     * 主动对一次通话状态。
     *
     * 不能只靠回调：Phone 层（TelephonyRegistry）在部分 ROM 上不把「挂断」这一跳
     * 通知给监听器，胶囊就永远停在「来电」了。
     * 每秒直接问一次系统当前状态最稳，不用指望回调一次不落。
     *
     * 取值优先 Telecom：我们的通话是 Telecom 层在管的（自己接听 + 呼叫筛选），
     * Phone 层有时压根不知道有这么一通电话；Phone 层只在 Telecom 读不到时顶班。
     */
    private fun syncCallState() {
        val c = ctx ?: return
        val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val tcm = c.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
        // Telecom 是通话的实际管理者，它说「在通话」就是真在通话；
        // 但它分不清响铃还是已接通，那个还得问 Phone 层。
        // Telecom 说「没有通话」才当作空闲；读不到（没给「电话状态」权限）时不能瞎猜，
        // 否则会凭空判成空闲、通话时胶囊反而不显示。
        val inCallRes = runCatching { tcm?.isInCall }
        val inCall: Boolean? = if (tcm != null && inCallRes.isSuccess) inCallRes.getOrNull() else null
        val pState = runCatching { tm?.callState ?: -1 }.getOrDefault(-1)
        val st = when {
            inCall == false -> TelephonyManager.CALL_STATE_IDLE
            inCall == true && pState == TelephonyManager.CALL_STATE_IDLE ->
                TelephonyManager.CALL_STATE_OFFHOOK
            pState >= 0 -> pState
            inCall == true -> TelephonyManager.CALL_STATE_OFFHOOK
            else -> -1
        }
        feedCallState(st, if (inCall == true) "telecom" else "phone")
    }

    /** 计时文案：分:秒，超过一小时补时:分:秒 */
    private fun clock(startedAt: Long): String {
        if (startedAt <= 0L) return ""
        val s = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).coerceAtLeast(0)
        return durText(s * 1000L)
    }

    /** 把毫秒时长排成 分:秒 / 时:分:秒 */
    private fun durText(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0)
        val h = s / 3600
        return if (h > 0) "%d:%02d:%02d".format(h, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    /** 用户点了胶囊右段：把第二活动切到主位 */
    fun swapActivities() {
        if (IslandState.current?.alt == null) return
        preferSecond = !preferSecond
        recompute()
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
            if (screenRecordActive != posted) {
                screenRecordActive = posted
                screenRecordStart = if (posted) android.os.SystemClock.elapsedRealtime() else 0L
            }
            recompute()
        }
    }

    /** 录音检测由通知服务侧定时刷新（getActiveRecordingConfigurations 需要 RECORD_AUDIO） */
    fun setRecorderActive(active: Boolean) {
        if (recorderActive == active) return
        recorderActive = active
        if (active) {
            val now = android.os.SystemClock.elapsedRealtime()
            // 起点存过就接着用：服务重启不该把录音时长重新从头算（否则和录音机里的对不上）
            val saved = DuoState.recorderStartAt
            recorderStart = if (saved > 0 && saved <= now) saved else now
            if (DuoState.recorderStartAt != recorderStart) {
                DuoState.recorderStartAt = recorderStart
                DuoState.save()
            }
        } else {
            recorderStart = 0L
            recorderPaused = false
            // 录音结束：计时器作废，下次重新按通知发布时间起算
            RecorderTiming.reset()
            if (DuoState.recorderStartAt != 0L) {
                DuoState.recorderStartAt = 0L
                DuoState.save()
            }
        }
        recompute()
    }

    /** 两个判据合并后是否「正在录音」 */
    private fun updateRecorderState() {
        setRecorderActive(recorderByConfig || recorderByNotice)
    }

    /**
     * 录音应用的通知来了 / 撤了。
     *
     * 录音时录音应用一定有一条常驻通知（后台录音时系统不再暴露录音配置，
     * 只剩这条通知能用），所以它既是「正在录音」的判据，也是「暂停 / 结束」按钮的来源。
     */
    fun onRecorderNotification(pkg: String, posted: Boolean) {
        if (!DuoState.islandEnabled || "recorder" !in DuoState.islandTriggers) return
        val rp = recorderPkg ?: resolveRecorderPkg()?.also { recorderPkg = it } ?: return
        if (pkg != rp) return
        recorderByNotice = posted
        updateRecorderState()
    }

    /**
     * 通知服务重连后主动对一次账。
     *
     * 录音通知可能早就挂着了（通知服务重连不会再回调 posted），只靠回调会漏判，
     * 于是「正在录音」永远显示不出来。
     */
    fun syncRecorderNotice(notificationPkgs: List<String>) {
        if (!DuoState.islandEnabled || "recorder" !in DuoState.islandTriggers) return
        val rp = recorderPkg ?: resolveRecorderPkg()?.also { recorderPkg = it } ?: return
        recorderByNotice = notificationPkgs.contains(rp)
        updateRecorderState()
    }

    /** 系统录音机包名（各家 ROM 的录音机包名不一样，用系统录音入口反查） */    private fun resolveRecorderPkg(): String? = runCatching {
        val rec = Intent(android.provider.MediaStore.Audio.Media.RECORD_SOUND_ACTION)
        ctx?.packageManager?.resolveActivity(rec, 0)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it.isNotBlank() }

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

    /**
     * 状态类触发项：值变了才弹一次，值回到空（状态解除）不弹。
     *
     * [dedup] 是判重用的键，默认跟显示文本一样。充电那种「文本里带百分比」的场景要单独给：
     * 电量从 80 变到 79 会让文本变，但状态其实没变，不该再弹一次。
     */
    private fun stateEvent(key: String, value: String, pkg: String? = null, dedup: String = value) {
        if (lastState[key] == dedup) return
        lastState[key] = dedup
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

        val recorderPkgNow = resolveRecorderPkg()
        recorderPkg = recorderPkgNow

        // 活动类先全部收齐：它们可以同时在（音乐 + 通话、音乐 + 录音…），前两个并存显示
        val actives = ArrayList<IslandState.Content>(4)
        if ("call" in on && callActive) actives +=
            if (callRinging) IslandState.Content(
                "call", Lang.s(com.duolauncher.R.string.island_call_incoming),
                pkg = dialerPkg, buttons = callBtns
            )
            else IslandState.Content(
                "call", Lang.s(com.duolauncher.R.string.island_call_active),
                clock(callStart), pkg = dialerPkg, buttons = callBtns
            )
        if ("music" in on && DuoState.nowPlaying != null) {
            val np = DuoState.nowPlaying!!
            actives += IslandState.Content(
                "music", np.title, np.artist,
                { DuoNotificationListener.togglePlayPause() }, np.packageName, np.sessionActivity,
                np.art, IslandOverlay.coverAccent(np.art)
            )
        }
        if ("recorder" in on && recorderActive) {
            // 时长以「通知发布时间」为起点、按在录段累计，跟录音机应用里显示的一致；
            // 探不到状态时退回我们自己记的起点。
            val dur = if (RecorderTiming.inited) RecorderTiming.durationMs(System.currentTimeMillis())
            else -1L
            val text = if (dur >= 0L) durText(dur) else clock(recorderStart)
            actives += IslandState.Content(
                "recorder",
                if (recorderPaused) Lang.s(com.duolauncher.R.string.island_rec_paused)
                else Lang.s(com.duolauncher.R.string.island_rec_recording),
                text, pkg = recorderPkgNow, buttons = recBtns
            )
        }
        if ("screenrecord" in on && screenRecordActive) actives +=
            IslandState.Content("screenrecord", "正在录屏", clock(screenRecordStart))
        if (actives.size >= 2 && preferSecond) {
            val first = actives[0]
            actives[0] = actives[1]
            actives[1] = first
        }
        if (actives.size < 2) preferSecond = false

        val content: IslandState.Content? = when {
            actives.isNotEmpty() -> {
                val primary = actives[0]
                val second = actives.getOrNull(1)
                if (second == null) primary else primary.copy(alt = second)
            }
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