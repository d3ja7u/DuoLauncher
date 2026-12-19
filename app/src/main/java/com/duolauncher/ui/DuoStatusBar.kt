package com.duolauncher.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telephony.SignalStrength
import android.util.Log
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.translate
import com.duolauncher.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.duolauncher.data.DuoState
import com.duolauncher.util.WallpaperRotator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * iOS 概念图风格的状态指示器（缩小版）。几何按素材像素实测反推，80×80 视图网格。
 *
 *   ╭─16⚡─╮   环形是「电量刻度轨」，不是整圈变色：
 *   │ ((·  │   · 轨道 33°~147° 为底口（放信号点 / 5G），其余 246° 为可填充区间；
 *   ╰· · · ·╯   · 填充从底口左端 147° 顺时针按电量百分比铺开（16% → 只到 186°，
 *              即素材里左下角那一小段红弧；64% → 越过顶部开口到 304°）；
 *             · 未填充部分为 40% 白轨道（素材为浅灰轨道）。
 *
 * 顶部开口 240°~300°（±30°，与素材一致）：电量数字嵌在开口正中（基线 y=20.4），
 * 充电时数字右侧紧跟一枚同色闪电（素材即如此，不在环底）。
 * 底部开口 33°~147°：已连 WiFi → 沿 R28.4 圆弧的 4 个等大信号点（126/102/78.5/54.5°）；
 * 未连 WiFi → 居中 4 根蜂窝条 + 下方放大的 5G。
 *
 * 颜色：填充 = 黄(省电模式) / 绿(充电) / 红(<20%) / 白(正常)；内容（数字 / 闪电 /
 * WiFi / 信号点 / 制式文字）一律白色 —— 颜色只染电量弧本身。
 * 连接耳机或个人热点时，中间的 WiFi 双弧分别换成耳机 / 共享链环图标，底部信号点不变。
 * 环 R=30 / 描边 3.6 / 圆头；中心 WiFi 外弧 R21.2（圆心 y=+12.3）/ 内弧 R14.5（圆心 y=+13.9）。
 *
 * 同一套坐标与 duolauncher-preview.html 的 renderSig() 严格对应，保证预览与真机一致。
 * 时间、WiFi/蜂窝、电量均取系统真实数据；不显示安卓原生状态栏。
 */
data class DuoStatus(
    val time: String,
    val wifi: Boolean,
    val cellular: Boolean,
    val level: Int,       // 0..4
    val battery: Int,     // 0..100
    val charging: Boolean,
    /**
     * 每张「已启用」SIM 卡各自的信号格，按卡槽顺序（卡1、卡2…）。
     * size >= 2 时徽标改用双排信号点；单卡 / 读不到时留空，保持原来的单排样式。
     */
    val simLevels: List<Int> = emptyList(),
    /** 底部网络制式文字：按真实网络自动识别（2G/3G/LTE/4G/5G/5GA/5GUW） */
    val netLabel: String = "5G",
    /** 已连接耳机（有线 / 蓝牙 / USB）：中间的 WiFi 双弧换成耳机图标 */
    val headphones: Boolean = false,
    /** 已开启个人热点：中间的 WiFi 双弧换成共享链环图标 */
    val hotspot: Boolean = false,
    /** 系统省电模式：电量弧改黄色 */
    val powerSave: Boolean = false,
    /** 电量已充满（BATTERY_STATUS_FULL）；充满时充电图标用插头而非闪电 */
    val full: Boolean = false
)

/**
 * WiFi 信号格（1..4）：RSSI → 5 档后裁掉 0 档（已连上至少算 1 格）。
 * 读不到（老系统限制 / 权限受限抛异常）时回退 3 格，避免连上却显示成没信号。
 */
private fun readWifiLevel(app: Context): Int {
    var lvl: Int? = null
    runCatching {
        val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rssi = wm.connectionInfo?.rssi
        if (rssi != null && rssi < 0) lvl = WifiManager.calculateSignalLevel(rssi, 5)
    }
    return (lvl ?: 3).coerceIn(1, 4)
}

/**
 * dBm → 0..4 格。AOSP 的 `SignalStrength.getLevel()` 很保守（LTE 要 RSRP ≥ -98dBm
 * 才算满格），而国产 ROM 的状态栏普遍宽松得多，直接用它会「系统四格全满、徽标只有一两格」。
 * 这里按厂商常见的宽松档位再算一遍，和 getLevel() 取较大值；信号真差时照样掉格。
 */
private fun levelFromDbm(dbm: Int): Int = when {
    dbm >= -110 -> 4
    dbm >= -118 -> 3
    dbm >= -126 -> 2
    dbm >= -135 -> 1
    else -> 0
}

/**
 * 蜂窝信号格（0..4）。
 *
 * 需要 READ_PHONE_STATE：清单已声明，首次启动由 MainActivity 申请一次；用户拒绝时
 * 这里返回 4（四根条全亮，与旧版外观一致），不会每 30 秒抛一次 SecurityException。
 *
 * 三路取最大值，避免「系统满格、徽标一格」：
 *  ① 默认 TelephonyManager 的聚合 level；
 *  ② 每一条 CellSignalStrength 的 level + dBm 换算（5G NSA 下 LTE 锚点弱、NR 强时必要）；
 *  ③ 双卡时逐张活跃 SIM 再取一遍，外加 NetworkCapabilities 里的 dBm 兜底。
 */
private fun readCellularLevel(app: Context): Int {
    val granted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
    if (!granted) return 4

    var best = 0
    var readAny = false
    fun take(ss: SignalStrength?) {
        ss ?: return
        readAny = true
        best = maxOf(best, ss.level)
        runCatching {
            // cellSignalStrengths 是 API 29+；低版本只保留 ss.level
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                ss.cellSignalStrengths.forEach { c ->
                    best = maxOf(best, c.level, levelFromDbm(c.dbm))
                }
            }
        }
    }

    runCatching {
        val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        take(tm.signalStrength)
    }
    // 双卡：默认 TelephonyManager 未必是状态栏显示的那张卡
    runCatching {
        val sm = app.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        sm.activeSubscriptionInfoList?.forEach { info ->
            runCatching {
                val subTm = (app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
                    .createForSubscriptionId(info.subscriptionId)
                take(subTm.signalStrength)
            }
        }
    }
    if (best < 4) {
        runCatching {
            // NetworkCapabilities.signalStrength 是 API 29+；低版本不读
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val an = cm.activeNetwork
                val caps = if (an == null) null else cm.getNetworkCapabilities(an)
                val dbm = caps?.signalStrength
                if (dbm != null && dbm != Int.MIN_VALUE && dbm < 0) {
                    best = maxOf(best, levelFromDbm(dbm))
                }
            }
        }
    }
    // 一次都没读到（机型限制）时保持满格，别把「读不到」显示成「没信号」
    return if (!readAny) 4 else best.coerceIn(0, 4)
}

/**
 * 逐张已启用 SIM 卡读取信号格（0..4），按 simSlotIndex 排序。
 *
 * 只有「开关打开、能被 SubscriptionManager 列为 active」的卡才会返回；只插一张卡、
 * 或用户关掉其中一张时，列表就只有 1 项 —— 徽标据此自动回到单排样式。
 * 读不到（无权限 / ROM 限制）时留空，绝不凭空造出第二张卡。
 */
@Suppress("DEPRECATION")
private fun readSimLevels(app: Context): List<Int> {
    val granted = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
    if (!granted) return emptyList()
    // 389：多源——部分 ROM/新系统订阅列表返回空：按 phoneId 逐查，
    // 最后退到「双槽 READY」用聚合信号显示双排
    val infos = mutableListOf<android.telephony.SubscriptionInfo>()
    runCatching {
        val sm = app.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        sm.activeSubscriptionInfoList?.sortedBy { it.simSlotIndex }?.let { infos.addAll(it) }
    }
    if (infos.isEmpty()) runCatching {
        val sm = app.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val modems = runCatching {
            (app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).activeModemCount
        }.getOrDefault(2)
        for (pid in 0 until modems.coerceIn(1, 4)) {
            runCatching {
                val mi = sm.javaClass.getMethod("getActiveSubscriptionInfoForSimSlotIndex", Int::class.javaPrimitiveType)
                (mi.invoke(sm, pid) as? android.telephony.SubscriptionInfo)?.let { infos.add(it) }
            }
        }
        infos.sortBy { it.simSlotIndex }
    }
    if (infos.isEmpty()) {
        var ready = 0
        runCatching {
            val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val m = tm.javaClass.getMethod("getSimState", Int::class.javaPrimitiveType)
            for (slot in 0..1) {
                if ((m.invoke(tm, slot) as? Int) == TelephonyManager.SIM_STATE_READY) ready++
            }
        }
        if (ready >= 2) {
            val lv = readCellularLevel(app)
            return listOf(lv, lv)
        }
        return emptyList()
    }
    return runCatching {
        infos.map { info ->
            runCatching {
                val tm = (app.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
                    .createForSubscriptionId(info.subscriptionId)
                val ss = tm.signalStrength
                var best = ss?.level ?: 0
                // cellSignalStrengths 是 API 29+
                if (android.os.Build.VERSION.SDK_INT >= 29) ss?.cellSignalStrengths?.forEach { c ->
                    best = maxOf(best, c.level, levelFromDbm(c.dbm))
                }
                best.coerceIn(0, 4)
            }.getOrDefault(4)   // 单卡读不到时不如显示满格，避免误报「无信号」
        }
    }.getOrDefault(emptyList())
}

/** 是否连着耳机：有线 / 蓝牙 / USB / BLE 耳机都算 */
private fun readHeadphones(app: Context): Boolean = runCatching {
    val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { d ->
        when (d.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLE_HEADSET -> true
            else -> false
        }
    }
}.getOrDefault(false)

/**
 * 个人热点是否开启。系统没有公开 API：优先反射 WifiManager 的隐藏方法，
 * 隐藏接口被限制时退回「存在一个不带 INTERNET 能力的 WiFi 本地网络」判断。
 *
 * 反射查找的结果缓存一次：getDeclaredMethod 每次都做类结构查找，在状态刷新这种
 * 高频路径上属于纯浪费；方法不存在（被隐藏 API 限制）也记住，避免每次抛异常。
 */
private val hotspotMethods: List<java.lang.reflect.Method?> by lazy {
    listOf("isWifiApEnabled", "getWifiApState").map { name ->
        runCatching {
            WifiManager::class.java.getDeclaredMethod(name).apply { isAccessible = true }
        }.getOrNull()
    }
}

private fun readHotspot(app: Context): Boolean {
    val (isEnabled, apState) = hotspotMethods
    isEnabled?.let { m ->
        runCatching {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            (m.invoke(wm) as? Boolean)?.let { return it }
        }
    }
    apState?.let { m ->
        runCatching {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if ((m.invoke(wm) as? Int) == 13) return true   // WIFI_AP_STATE_ENABLED
        }
    }
    return runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }.getOrDefault(false)
}

private fun readPowerSave(app: Context): Boolean = runCatching {
    (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
}.getOrDefault(false)

private fun readStatus(ctx: Context, use24h: Boolean): DuoStatus {
    val app = ctx.applicationContext
    val time = DateFormat
        .format(if (use24h) "HH:mm" else "hh:mm", Calendar.getInstance())
        .toString()

    var wifi = false
    var cellular = false
    var level = 0
    runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps != null) {
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            // 注意：这里不再要求 NET_CAPABILITY_VALIDATED。连上 AP 但没外网时也该有格子，
            // 之前用 online 做门槛，会让「连了 WiFi 但没验证通过」的情况下 level 恒为 0。
            level = when {
                wifi -> readWifiLevel(app)
                cellular -> readCellularLevel(app)
                else -> 0
            }
        }
    }

    var battery = 0
    var charging = false
    var full = false
    // 384：AGUI 广播不可信，sysfs 为准
    val sys = runCatching {
        val f = java.io.File("/sys/class/power_supply/battery/status")
        if (f.canRead()) f.readText().trim() else null
    }.getOrDefault(null)
    runCatching {
        val sticky = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (sticky != null) {
            val levelRaw = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            battery = ((levelRaw * 100f) / scale).toInt().coerceIn(0, 100)
            val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging = (status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL)
            when {
                sys.equals("Charging", true) || sys.equals("Full", true) -> charging = true
                sys.equals("Discharging", true) || sys.equals("Not charging", true) -> charging = false
            }
            // 387：把桌面这份正确的充电真值同步给模块（接管栏环跟桌面一致）
            pushChargingTruth(app, charging)
            full = status == BatteryManager.BATTERY_STATUS_FULL
        }
    }
    return DuoStatus(
        time, wifi, cellular, level, battery, charging, readSimLevels(app),
        com.duolauncher.util.NetworkLabelResolver.label(app, DuoState.status4gLabel),
        readHeadphones(app), readHotspot(app), readPowerSave(app), full
    )
}

// 387：桌面三合一的充电真值回写模块 Provider；仅变化时写一次
private fun pushChargingTruth(ctx: Context, charging: Boolean) {
    // 388：每轮采集都写（心跳）。SystemUI 侧按"收到时间"判真值新鲜度，
    // 仅变化时写会让 60s 新鲜度过期后回落到被 SELinux 挡的 sysfs/趋势路径（环回绿）
    Thread {
        runCatching {
            val cv = android.content.ContentValues()
            cv.put("charging", if (charging) 1 else 0)
            ctx.contentResolver.update(
                android.net.Uri.parse("content://com.duolauncher.duostatus.settings"),
                cv, null, null
            )
        }
    }.start()
}

/**
 * 全应用唯一的状态采集总线。
 *
 * 旧实现：每个 DuoStatusBar 实例都在自己的 produceState 里各起一套「30 秒轮询 +
 * 动态广播接收器」。HorizontalPager 会同时保留多个主屏页，于是有 N 套在跑；而
 * Compose 的 produceState 不随 Activity 停止而取消 —— 熄屏后启动器仍常驻，每秒
 * 响应 RSSI_CHANGED 广播，每次都要做一遍 telephony / 双卡逐小区 / WiFi / 音频 /
 * 反射热点等跨进程查询。这是后台耗电与翻页掉帧的主要来源。
 *
 * 现在：所有主屏页与设置页预览共用一个 State、一套接收器、一个轮询。且只在
 * 「有页面订阅 且 界面可见（STARTED）」时工作 —— 熄屏 / 切到别的应用立即注销
 * 广播、停掉轮询；回到桌面再注册并立即刷新一次。高频广播合并节流，同一时刻
 * 只跑一个 readStatus，避免秒级广播把跨进程查询堆成并发。
 */
private object StatusBus {
    /** RSSI_CHANGED 每秒都来，合并为最多每 10 秒一次完整查询 */
    private const val RSSI_GAP_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Any()
    @Volatile private var enabled = false
    @Volatile private var lastFireAt = 0L

    private var stateRef: androidx.compose.runtime.MutableState<DuoStatus>? = null
    private var subscribers = 0
    /** 生命周期：界面是否可见（STARTED） */
    private var visible = false
    /** 屏幕是否点亮。与 visible 分开，避免 SCREEN_ON 丢失后采集永久停摆 */
    private var screenOn = true
    private var app: Context? = null
    private var use24h = true
    /** 高频业务广播：只在真正采集时注册 */
    private var statusReceiver: BroadcastReceiver? = null
    /** 屏幕开关广播：只要有订阅者就常驻，保证熄屏后仍能收到 SCREEN_ON 恢复 */
    private var screenReceiver: BroadcastReceiver? = null
    private var ticker: Job? = null
    private var pending: Job? = null
    private var inFlight: Job? = null
    /** 388：充电真值后台心跳——界面不可见/息屏时 StatusBus 停采，
     *  但接管栏在其他应用上方仍然显示，真值不能断。
     *  465：改插/拔电广播事件驱动（初始 sticky 读一次），只保留 15 分钟兜底轮询防个别
     *  ROM 吞广播；周期唤醒从每分钟一次（≈1440 次/天）降到 ≈0。 */
    private var heartbeat: Job? = null
    private var powerReceiver: BroadcastReceiver? = null
    private fun ensureHeartbeat(ctx: Context) {
        if (powerReceiver != null) return
        val app = ctx.applicationContext
        val readTruth = {
            runCatching {
                val sys = runCatching {
                    val f = java.io.File("/sys/class/power_supply/battery/status")
                    if (f.canRead()) f.readText().trim() else null
                }.getOrDefault(null)
                var charging = false
                val sticky = app.registerReceiver(
                    null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (sticky != null) {
                    val st = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    charging = st == BatteryManager.BATTERY_STATUS_CHARGING ||
                            st == BatteryManager.BATTERY_STATUS_FULL
                    when {
                        sys.equals("Charging", true) || sys.equals("Full", true) -> charging = true
                        sys.equals("Discharging", true) || sys.equals("Not charging", true) -> charging = false
                    }
                }
                pushChargingTruth(app, charging)
            }
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                readTruth()
                // 插拔瞬间 sticky 广播 / sysfs 可能还没翻转（内核 charger 状态滞后 1~3s），
                // 补两次延时复读，保证模块接管栏与桌面栏的充电真值及时跟上，不用等 15min 心跳
                if (i?.action == Intent.ACTION_POWER_CONNECTED ||
                    i?.action == Intent.ACTION_POWER_DISCONNECTED
                ) {
                    scope.launch {
                        delay(1_500L); readTruth()
                        delay(2_500L); readTruth()
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            app, r,
            IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                // 充电状态翻转时系统会再发一次 BATTERY_CHANGED，跟着复读一次兜底
                addAction(Intent.ACTION_BATTERY_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        powerReceiver = r
        readTruth()
        heartbeat = scope.launch {
            while (isActive) {
                delay(15 * 60_000L)
                readTruth()
            }
        }
    }

    /** 首帧值：全应用只同步读一次系统状态，其余页面直接复用同一个 State */
    fun state(appCtx: Context, h24: Boolean): State<DuoStatus> = synchronized(gate) {
        stateRef ?: mutableStateOf(readStatus(appCtx, h24)).also { stateRef = it }
    }

    fun attach(appCtx: Context, h24: Boolean) {
        synchronized(gate) {
            val formatChanged = use24h != h24
            app = appCtx
            ensureHeartbeat(appCtx)
            use24h = h24
            subscribers++
            syncLocked()
            // 切换 12/24 小时制时立刻重算，不等下一次 30 秒轮询
            if (formatChanged && enabled) refresh(0L)
        }
    }

    fun detach() {
        synchronized(gate) {
            subscribers = (subscribers - 1).coerceAtLeast(0)
            syncLocked()
        }
    }

    fun setVisible(v: Boolean) {
        synchronized(gate) {
            // 回到前台必然是亮屏，顺手把 screenOn 复位：即便某些 ROM 漏发
            // SCREEN_ON，也不会因为熄屏时置的 false 而一直不刷新。
            if (v) screenOn = true
            visible = v
            // 不提前 return：多个页面各自派发同一事件，syncLocked 内部自带短路，
            // 每次都过一遍才能保证 enabled 与三个条件始终一致。
            syncLocked()
        }
    }

    private fun setScreenOn(v: Boolean) {
        synchronized(gate) {
            screenOn = v
            syncLocked()
        }
    }

    /** 采集条件 = 有页面订阅 + 界面可见 + 屏幕点亮；三个条件任一不满足即停 */
    private fun syncLocked() {
        val ctx = app
        // 屏幕开关接收器与采集状态解耦：只要有页面就常驻，否则熄屏后收不到 SCREEN_ON
        val needScreenRx = subscribers > 0 && ctx != null
        if (needScreenRx && screenReceiver == null && ctx != null) {
            val sr = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    when (i?.action) {
                        Intent.ACTION_SCREEN_OFF -> setScreenOn(false)
                        Intent.ACTION_SCREEN_ON -> setScreenOn(true)
                    }
                }
            }
            val sf = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            screenReceiver = sr
            runCatching {
                ContextCompat.registerReceiver(
                    ctx, sr, sf, ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }
        } else if (!needScreenRx && screenReceiver != null) {
            screenReceiver?.let { runCatching { ctx?.unregisterReceiver(it) } }
            screenReceiver = null
        }

        val should = subscribers > 0 && visible && screenOn
        if (should == enabled) return
        enabled = should
        android.util.Log.i("DuoStatusBus",
            "gate: sub=$subscribers visible=$visible screenOn=$screenOn enabled=$should")
        if (should) startLocked() else stopLocked()
    }

    private fun startLocked() {
        val ctx = app ?: return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                // 只有信号强度广播是秒级高频，其余状态类广播走立即刷新
                val gap = if (i?.action == WifiManager.RSSI_CHANGED_ACTION) RSSI_GAP_MS else 0L
                refresh(gap)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            // 插拔 / 启用停用 SIM、飞行模式切换时立即重算双卡信号
            addAction("android.intent.action.SIM_STATE_CHANGED")
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            // 耳机插拔 / 蓝牙耳机 / 个人热点 / 省电模式变化时立即刷新
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED")
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        statusReceiver = r
        runCatching {
            ContextCompat.registerReceiver(
                ctx, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        ticker = scope.launch {
            // 对齐到下一个整分再刷。状态栏显示的是「时:分」，没必要固定 30 秒轮询一次
            // （每轮都要跨进程查电量和两路信号），改成整分对齐后唤醒次数减半，
            // 时间照样不会滞后（系统 ACTION_TIME_TICK 也在这时到达）。
            while (isActive) {
                val nowMs = System.currentTimeMillis()
                delay((60_000L - nowMs % 60_000L).coerceIn(200L, 60_000L))
                refresh(0L)
            }
        }
        refresh(0L)   // 回到桌面 / 亮屏立即刷一次，时间 / 电量不滞后
    }

    private fun stopLocked() {
        ticker?.cancel(); ticker = null
        pending?.cancel(); pending = null
        inFlight?.cancel(); inFlight = null
        statusReceiver?.let { runCatching { app?.unregisterReceiver(it) } }
        statusReceiver = null
        lastFireAt = 0L
    }

    /**
     * [gapMs] 为距上次查询的最小间隔（0 = 立即）。短时间内的多次请求合并成
     * 最后一次，且同一时刻只跑一个 readStatus —— 信号广播每秒都来，旧实现会
     * 为每条广播各起一个 IO 协程并发做全套跨进程查询。
     */
    private fun refresh(gapMs: Long) {
        if (!enabled) return
        val now = android.os.SystemClock.elapsedRealtime()
        val wait = (lastFireAt + gapMs - now).coerceAtLeast(0L)
        val busy = synchronized(gate) { inFlight?.isActive == true }
        if (!busy && wait == 0L) {
            fire(now)
            return
        }
        synchronized(gate) {
            pending?.cancel()
            pending = scope.launch {
                delay(wait.coerceAtLeast(200L))
                if (enabled) fire(android.os.SystemClock.elapsedRealtime())
            }
        }
    }

    private fun fire(now: Long) {
        synchronized(gate) {
            if (!enabled || inFlight?.isActive == true) return@synchronized
            val ctx = app ?: return@synchronized
            val h24 = use24h
            lastFireAt = now
            inFlight = scope.launch {
                // readStatus 全是跨进程 binder 调用，必须留在 IO 线程，不能占用主线程
                val s = runCatching { readStatus(ctx, h24) }.getOrNull() ?: return@launch
                if (enabled) stateRef?.value = s
            }
        }
    }
    /** 兜底采集：不看 enabled 门控，直接读一次写 state（悬浮栏整分 ticker 用） */
    fun forceRefresh() {
        val ctx: Context
        val h24: Boolean
        synchronized(gate) {
            ctx = app ?: return
            h24 = use24h
        }
        scope.launch {
            val s = runCatching { readStatus(ctx, h24) }.getOrNull() ?: return@launch
            stateRef?.value = s
        }
    }
}

/** 悬浮栏整分兜底刷新入口（绕过可见性门控，只读写一次） */
object StatusBusForce {
    fun refresh() = StatusBus.forceRefresh()
}

/** 所有页面共享同一份状态；广播与轮询只在界面可见时运行（见 StatusBus）。 */
@Composable
fun rememberDuoStatus(use24h: Boolean): State<DuoStatus> {
    val app = LocalContext.current.applicationContext
    val state = remember(app) { StatusBus.state(app, use24h) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(app, lifecycleOwner, use24h) {
        StatusBus.attach(app, use24h)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> StatusBus.setVisible(true)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> StatusBus.setVisible(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        StatusBus.setVisible(
            lifecycleOwner.lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        )
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            StatusBus.detach()
        }
    }
    return state
}

@Composable
fun DuoStatusBar(dark: Boolean, modifier: Modifier = Modifier, forceInk: Color? = null) {
    val status = rememberDuoStatus(DuoState.status24h).value
    val scale = DuoState.statusScale.coerceIn(0.55f, 1.8f)
    val netLabel = status.netLabel
    // 关掉电量数字后，顶部不再为数字留缺口，圆环连成完整一段
    val showNum = DuoState.showBatteryNumber

    val iconSize = (50 * scale).dp
    val measurer = rememberTextMeasurer()

    // 只取「时间 + 三合一」正下方那块壁纸区域的明暗，不参考壁纸其他位置。
    // onGloballyPositioned 拿到的就是这两个元素的外接矩形（徽标在右上角也能正确对应）。
    var blockBounds by remember { mutableStateOf<Rect?>(null) }
    val wallpaperDark = rememberWallpaperInk(blockBounds).value
    // 白图标配黑阴影、黑图标配白阴影，两种底色下轮廓都清楚
    // forceInk：悬浮窗场景（其他应用上方）背景不可知，固定白字+黑阴影
    val shade = if (forceInk != null) Color(0x55000000)
    else if (wallpaperDark) Color(0x55000000)
    else Color.White.copy(alpha = if (dark) 0.38f else 0.48f)

    // 填充色：黄=省电模式 / 绿=充电 / 红=<20% / 跟随壁纸自适应=正常。省电模式优先，与系统一致
    val fillColor = when {
        status.powerSave -> Color(0xFFFFCC00)
        status.charging -> Color(0xFF34C759)
        status.battery < 20 -> Color(0xFFFF3B30)
        else -> forceInk ?: if (wallpaperDark) Color.White else Color.Black
    }
    // 内容色（数字 / WiFi / 信号点 / 制式文字 / 充电图标）：根据壁纸区域明暗自动白/黑，
    // 保证在任何壁纸上都看得清；红/绿只用于电量弧本身，不影响内容色。
    val inkColor = forceInk ?: if (wallpaperDark) Color.White else Color.Black
    // 轨道色：与内容色同色系、40% 透明度，深色/亮色壁纸上都稳
    val trackColor = inkColor.copy(alpha = 0.40f)

    // 时间的可用宽度 = 状态块宽度（跟着侧栏图标大小走）。系统字体放大、侧栏图标调小、
    // 时间又走到「20:02」这种 5 位，字号一大会放不下而折成两行、或顶到屏幕右边缘 ——
    // 这里按实测文本宽度等比缩字号（最低 0.62 倍），保证时间永远是单行且整段可见。
    BoxWithConstraints(
        modifier.then(Modifier.onGloballyPositioned { blockBounds = it.boundsInWindow() }),
        // iOS 横排（有挖孔时父层给了系统状态栏高度）垂直居中；三合一徽标仍贴顶
        contentAlignment = if (DuoState.statusBarStyle == 1) Alignment.Center else Alignment.TopCenter
    ) {
        val availPx = constraints.maxWidth
        // 留 3% 余量：贴着边缘看起来就像被裁掉了，留一点空更稳
        val fitPx = (availPx * 0.97f).toInt()
        val fitTimeSize = remember(status.time, availPx, scale) {
            val base = 14f * scale
            if (fitPx <= 0) base else {
                val w = measurer.measure(
                    AnnotatedString(status.time),
                    TextStyle(fontSize = base.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
                ).size.width
                if (w <= fitPx || w <= 0) base else (base * fitPx / w).coerceAtLeast(base * 0.62f)
            }
        }
        if (DuoState.statusBarStyle == 1) {
            // iOS 风格：整行横排，左时间、右信号/WiFi/横电池
            IosStatusRow(status, scale, inkColor, shade, fillColor, measurer)
        } else Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 406：通知镜像图标 + Logo 合并一行置于时间上方（通知在 Logo 左边，最多 4 枚），时间独占下一行
        val duoMarkRes = if (DuoState.statusMark in 1..33)
            com.duolauncher.util.StatusMarks.resIds[DuoState.statusMark - 1] else 0
        val duoMarkPainter = if (duoMarkRes != 0) painterResource(duoMarkRes) else null
        val duoCustomMark = remember(DuoState.markCustomBmp, DuoState.statusMark) {
            if (DuoState.statusMark == 34 && DuoState.markCustomBmp.isNotEmpty())
                runCatching {
                    val b = android.util.Base64.decode(DuoState.markCustomBmp, android.util.Base64.DEFAULT)
                    android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
                }.getOrNull()
            else null
        }
        val duoHasMark = duoMarkPainter != null || duoCustomMark != null
        val duoNotifIcons = rememberNotifIcons().value
        // 410：右上角圆角让位——时间上方的图标行比时间宽，通知多时最右端会伸进
        // 屏幕右上角圆角区（TT2 Elite 圆角约 R95px，黑莓 Logo 被削）。圆角弧心在
        // (屏宽−R, R)，行顶高度 y 处可见边界 x = cx + sqrt(R² − (R−y)²)；
        // 按该边界算越界量、整行左移恰好避开，无圆角或行顶低于弧心时不移。
        val duoRowShiftDp = run {
            val bb = blockBounds
            val rPx = DuoState.cornerTopRightPx
            if (bb == null || rPx <= 0f) 0f else {
                // boundsInWindow 已是像素；角半径/屏宽换算成同单位再算
                val dens = LocalDensity.current.density
                val screenWPx = LocalConfiguration.current.screenWidthDp * dens
                val yPx = bb.top
                if (yPx >= rPx) 0f else {
                    val dy = rPx - yPx
                    val xLimitPx = (screenWPx - rPx) + sqrt(rPx * rPx - dy * dy)
                    val shown = duoNotifIcons.take(4)
                    val rowWDp = shown.sumOf { b ->
                        (13f * scale * b.width / b.height.coerceAtLeast(1)).toDouble()
                    }.toFloat() +
                        (shown.size - 1).coerceAtLeast(0) * (3f * scale) +
                        (if (duoHasMark) (if (shown.isNotEmpty()) 4f * scale else 0f) + 16f * scale else 0f)
                    val naturalRightPx = bb.center.x + (rowWDp / 2f) * dens
                    ((naturalRightPx - xLimitPx) / dens + 2f).coerceAtLeast(0f)
                }
            }
        }
        if (duoHasMark || duoNotifIcons.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.offset(x = (-duoRowShiftDp).dp)
                    .padding(bottom = (1.5f * scale).dp)
            ) {
                if (duoNotifIcons.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((3 * scale).dp)
                    ) {
                        duoNotifIcons.take(4).forEach { bmp ->
                            Image(
                                bitmap = bmp,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.height((13 * scale).dp)
                            )
                        }
                    }
                    if (duoHasMark) Spacer(Modifier.width((4 * scale).dp))
                }
                if (duoHasMark) {
                    Box(Modifier.size((16 * scale).dp)) {
                        if (duoCustomMark != null) {
                            Image(
                                bitmap = duoCustomMark,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (duoMarkPainter != null) {
                            Icon(
                                painter = duoMarkPainter,
                                contentDescription = null,
                                tint = inkColor,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
        if (DuoState.showStatusTime) {
            // 绝不换行：宁可缩字号也不折行（折行会把徽标整块往下顶）
            Text(
                text = status.time,
                fontSize = fitTimeSize.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                color = inkColor,
                maxLines = 1,
                softWrap = false,
                style = TextStyle(shadow = Shadow(shade, Offset(0f, 1.8f * scale), 4f * scale))
            )
        }
        if (DuoState.showStatusTime && DuoState.showStatusBadge) {
            // 时间与三合一徽标的间距：2dp（原来是 6dp）。
            // 徽标整个圆形是画在 50×50 的方框里的，方框上半部分本身就有留白，
            // 6dp 间距叠上去，看起来时间下面空一截、徽标整个挂在下面。
            Spacer(Modifier.height((2 * scale).dp))
        }
        if (DuoState.showStatusBadge) {
        Canvas(Modifier.size(iconSize)) {
            val side = min(size.width, size.height)
            val k = side / 80f           // 80×80 视图网格 → 像素
            val cx = size.width / 2f
            val cy = size.height / 2f
            val off = 1.1f * k
            val R = 30f * k

            // ── 1. 先量「数字(+闪电)」总宽 ──
            val txt = "${status.battery}"
            val boltW = 7.9f * k
            val boltGap = 0.3f * k
            var numStyle = TextStyle(
                color = inkColor,
                fontSize = (16f * k).toSp(),
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.8).sp,
                shadow = Shadow(shade, Offset(0f, 1f * k), 2f * k)
            )
            // 允许的最大数字宽：顶口弦长上限 30.9 - 两侧留白，充电时再让出闪电位
            val allowed = 26.9f * k - if (status.charging) boltGap + boltW else 0f
            var num = measurer.measure(AnnotatedString(txt), numStyle)
            if (num.size.width > allowed) {
                val f = 16f * allowed / num.size.width
                numStyle = numStyle.copy(fontSize = (f * k).toSp())
                num = measurer.measure(AnnotatedString(txt), numStyle)
            }
            val numW = num.size.width
            val total = numW + if (status.charging) boltGap + boltW else 0f

            // ── 2. 顶口角度：素材固定 ±30°，数字过宽时自动再收放 ──
            val edge = 2.0f * k
            val half = Math.toDegrees(
                kotlin.math.asin(((total / 2f + edge) / R).coerceIn(0f, 1f).toDouble())
            ).toFloat()
            // 隐藏电量数字时不留顶口，两段弧在 270° 处对接，上半圈连成完整一段
            val th = if (showNum) maxOf(30f, half) else 0f
            val leftEnd = 270f - th       // 240°
            val rightStart = 270f + th    // 300°
            val botStart = 147f           // 底口 33°~147°
            val botEnd = 33f
            val span = botEnd + 360f - botStart   // 246°

            // ── 3. 轨道：整段 246° 分左右两段（顶部让开数字）──
            drawRingArc(cx, cy, k, trackColor, shade, off, botStart, leftEnd - botStart, false)
            drawRingArc(cx, cy, k, trackColor, shade, off, rightStart, botEnd + 360f - rightStart, false)

            // ── 4. 电量填充：从底口左端 147° 顺时针按百分比铺开，遇顶部开口断开 ──
            val sweep = span * status.battery.coerceIn(0, 100) / 100f
            val fillEnd = botStart + sweep
            if (sweep > 0.6f) {
                val s1 = (minOf(fillEnd, leftEnd) - botStart)
                if (s1 > 0.6f) {
                    drawRingArc(cx, cy, k, fillColor, shade, off, botStart, s1, true)
                }
                if (fillEnd > rightStart) {
                    val s2 = (minOf(fillEnd, botEnd + 360f) - rightStart)
                    if (s2 > 0.6f) {
                        drawRingArc(cx, cy, k, fillColor, shade, off, rightStart, s2, true)
                    }
                }
            }

            // ── 5. 电量数字 + 充电 / 满电图标 ──
            // 充满（仍连着电）显示插头，未充满的充电显示闪电；「关闭数字」时二者也照常显示。
            val chargeGlyph = when {
                status.full -> 2      // 插头
                status.charging -> 1  // 闪电
                else -> 0             // 无
            }
            if (showNum) {
                val startX = cx - total / 2f
                drawText(
                    textLayoutResult = num,
                    topLeft = Offset(startX, cy - 19.6f * k - num.firstBaseline)
                )
                if (chargeGlyph == 1) {
                    drawBoltGlyph(
                        bx = startX + numW + boltGap + boltW / 2f,
                        by = cy - 25.8f * k,
                        k = k, color = inkColor, shade = shade, off = off
                    )
                } else if (chargeGlyph == 2) {
                    drawPlugGlyph(
                        bx = startX + numW + boltGap + boltW / 2f,
                        by = cy - 25.8f * k,
                        k = k, color = inkColor, shade = shade, off = off
                    )
                }
            } else {
                // 关掉数字：顶部圆环连成完整一段，充电 / 满电图标居中显示在环内上部
                if (chargeGlyph == 1) {
                    drawBoltGlyph(bx = cx, by = cy - 25.8f * k, k = k, color = inkColor, shade = shade, off = off)
                } else if (chargeGlyph == 2) {
                    drawPlugGlyph(bx = cx, by = cy - 25.8f * k, k = k, color = inkColor, shade = shade, off = off)
                }
            }

            // ── 6 / 7. 中心 + 底部 ──
            // 双卡（两张卡都处于启用状态）时信号区改成参考图的「双排 4 点」：
            //   上排 = 卡1、下排 = 卡2，各按自己的真实信号格点亮。
            //   连 WiFi → WiFi 双弧保留，双排点移到下半部的信号点位置；
            //   仅蜂窝 → 双排点居中替代原来的 4 根竖条，底部仍是制式文字。
            // 单卡、或读不到 SIM 列表时，一律走原来的画法，外观完全不变。
            val dualSim = status.simLevels.size >= 2
            // 中间图标优先级：个人热点 > 耳机 > WiFi / 蜂窝。前两者占据 WiFi 双弧的位置，
            // 替换后底部信号点仍按当前信号格点亮，与参考图一致。
            val specialGlyph = when {
                status.hotspot -> 2
                status.headphones -> 1
                else -> 0
            }
            if (specialGlyph != 0) {
                if (specialGlyph == 2) drawHotspotGlyph(cx, cy, k, inkColor, shade, off)
                else drawHeadphonesGlyph(cx, cy, k, inkColor, shade, off)
                if (dualSim) {
                    drawDualSimDots(cx, cy, k, inkColor, shade, off, status.simLevels, center = false)
                } else {
                    drawSignalDots(cx, cy, k, inkColor, shade, off, status.level)
                }
                // 耳机形态下制式文字会压在耳机图标/信号点上，只留图标 + 信号点
                if (specialGlyph == 2 && !status.wifi) drawNetLabel(measurer, netLabel, cx, cy, k, inkColor, shade)
            } else if (status.wifi) {
                drawWifiGlyph(cx, cy, k, inkColor, shade, off)
                if (dualSim) {
                    drawDualSimDots(cx, cy, k, inkColor, shade, off, status.simLevels, center = false)
                } else {
                    drawSignalDots(cx, cy, k, inkColor, shade, off, status.level)
                }
            } else {
                if (dualSim) {
                    drawDualSimDots(cx, cy, k, inkColor, shade, off, status.simLevels, center = true)
                } else {
                    drawCellularGlyph(cx, cy, k, inkColor, shade, off, status.level)
                }
                drawNetLabel(measurer, netLabel, cx, cy, k, inkColor, shade)
            }
        }
        }
    }
    }
}

/**
 * iOS 风格状态栏（参考用户截图）：时间居左，右侧「蜂窝信号条 + WiFi 扇 + 横电池（百分比嵌在胶囊内）」。
 * 双卡画两组信号条；连 WiFi 时信号条与电池之间加 WiFi 扇。颜色与三合一徽标同一套
 * 壁纸明暗自适应（inkColor / shade / fillColor），任何壁纸上都看得清。
 */
/** 383：桌面栏镜像系统通知提醒图标；开关关闭或无图标时不占位 */
@Composable
private fun NotifIconRow(scale: Float, sizeDp: Float = 16f, max: Int = 6) {
    val icons = rememberNotifIcons().value
    if (icons.isEmpty()) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((3 * scale).dp),
        modifier = Modifier.padding(bottom = (1.5f * scale).dp)
    ) {
        icons.take(max).forEach { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.height((sizeDp * scale).dp)
            )
        }
    }
}

/** 383：拉取模块 Provider 的通知图标；5s 轮询 + 变更广播即时刷新 */
@Composable
private fun rememberNotifIcons(): State<List<androidx.compose.ui.graphics.ImageBitmap>> {
    val ctx = LocalContext.current
    val enabled = DuoState.deskNotifs
    // 531：窗口前台闸门——息屏/切走时轮询与广播接收器全停（零后台耗电），
    // 回桌面 resume 时立即自愈拉取一次，镜像图标不滞后。
    val resumed = rememberWindowResumed()
    val state = remember { mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap>>(emptyList()) }
    LaunchedEffect(enabled, resumed) {
        if (!enabled) {
            state.value = emptyList()
            return@LaunchedEffect
        }
        if (!resumed) return@LaunchedEffect
        // 388：变更广播是主链路，轮询只做兜底（5s→30s）；raw 串不变跳过解码+重组
        var lastRaw: List<String>? = null
        suspend fun refresh() {
            val raw = withContext(Dispatchers.IO) { com.duolauncher.util.NotifIcons.fetchRaw(ctx) }
            if (raw == lastRaw) return
            lastRaw = raw
            val bmps = withContext(Dispatchers.IO) { com.duolauncher.util.NotifIcons.decode(raw) }
            state.value = bmps.map { it.asImageBitmap() }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action == com.duolauncher.util.NotifIcons.ACTION_CHANGED) {
                    launch { refresh() }
                }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(
                    receiver,
                    IntentFilter(com.duolauncher.util.NotifIcons.ACTION_CHANGED),
                    Context.RECEIVER_EXPORTED
                )
            } else {
                ctx.registerReceiver(
                    receiver,
                    IntentFilter(com.duolauncher.util.NotifIcons.ACTION_CHANGED)
                )
            }
        }
        try {
            refresh()
            // 465：变更由 ACTION_CHANGED 广播即时推送；530：恢复 30s 兜底轮询——
            // 广播偶发丢失（进程切换/接收器空窗）时镜像图标会永久陈旧，轮询保底自愈。
            // lastRaw 不变则跳过解码重组，代价仅一次 Provider 查询。
            while (true) {
                kotlinx.coroutines.delay(30_000)
                refresh()
            }
        } finally {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }
    return state
}

@Composable
private fun IosStatusRow(
    status: DuoStatus,
    scale: Float,
    inkColor: Color,
    shade: Color,
    fillColor: Color,
    measurer: androidx.compose.ui.text.TextMeasurer
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // 383/385：左组 = 时间 + 通知镜像图标（图标在时间右侧）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((4 * scale).dp)
        ) {
            if (DuoState.showStatusTime) {
                Text(
                    text = status.time,
                    fontSize = (15f * scale).sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                    color = inkColor,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(shadow = Shadow(shade, Offset(0f, 1.6f * scale), 3.5f * scale))
                )
            } else {
                Spacer(Modifier.width(1.dp))
            }
            NotifIconRow(scale)
        }
        if (DuoState.showStatusBadge) {
            val dualSim = status.simLevels.size >= 2
            val showWifi = status.wifi
            // 排版常量（dp，进 Canvas 后乘 scale×density）
            val barW = 3.0f * scale; val barGap = 1.6f * scale
            val groupW = 4 * barW + 3 * barGap
            val wifiW = 13f * scale
            val pillW = 28f * scale; val pillH = 14f * scale
            val gap = 5.5f * scale
            // 394：双卡=上排升序圆头条+下排等宽圆角点（iOS 原生样式）
            // 400：信号左侧图标（1-33 Iconify 内置，34 自定义图片）
            val markRes = if (DuoState.statusMark in 1..33)
                com.duolauncher.util.StatusMarks.resIds[DuoState.statusMark - 1] else 0
            val markPainter = if (markRes != 0) painterResource(markRes) else null
            val customMarkBmp = remember(DuoState.markCustomBmp) {
                if (DuoState.statusMark == 34 && DuoState.markCustomBmp.isNotEmpty())
                    runCatching {
                        val b = android.util.Base64.decode(DuoState.markCustomBmp, android.util.Base64.DEFAULT)
                        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
                    }.getOrNull()
                else null
            }
            val hasMark = markPainter != null || customMarkBmp != null
            val markW = if (hasMark) 16f * scale else 0f
            val sigW = (if (dualSim) (3 * 4.9f + 2.2f) * scale else groupW) +
                (if (hasMark) markW + 5.5f * scale else 0f)
            var w = sigW + pillW
            if (showWifi) w += wifiW + gap
            val h = 16.5f * scale
            Canvas(Modifier.size(w.dp, h.dp)) {
                val u = scale * density   // 1dp 对应的像素（含缩放）
                var x = 0f
                if (hasMark) {
                    val mh = 16f * u
                    // 452：黑莓 vector 在 24×24 viewport 内 path 几何居中，Logo 直接几何居中于画布即可与居中族对齐
                    translate(0f, (size.height - mh) / 2f) {
                        if (customMarkBmp != null) {
                            drawImage(customMarkBmp, dstSize = androidx.compose.ui.unit.IntSize(mh.toInt(), mh.toInt()))
                        } else if (markPainter != null) {
                            with(markPainter) {
                                draw(Size(mh, mh), colorFilter = ColorFilter.tint(inkColor, BlendMode.SrcIn))
                            }
                        }
                    }
                    x += mh + gap * u
                }
                // ── 蜂窝信号：390 双卡=双排点阵（参考图样式）；单卡=iOS 4 根升序圆头条 ──
                val heights = floatArrayOf(4.5f, 7f, 9.5f, 12f)
                if (dualSim) {
                    // 394：上排=卡1 四根升序圆头条，下排=卡2 等宽圆角点（亮/灭表示格数）
                    val bw = 2.2f * u; val pitch = 4.9f * u
                    // 395：徽标垂直居中到电池胶囊同高（14dp），上下沿对齐电池
                    val gh = 14f * u
                    val gTop = (size.height - gh) / 2f
                    val gBottom = gTop + gh
                    val dotH = gh * 0.20f; val rowGap = gh * 0.175f
                    val topRowH = gh - dotH - rowGap
                    val topBottom = gBottom - dotH - rowGap
                    val fr = floatArrayOf(0.40f, 0.56f, 0.76f, 1f)
                    val lit0 = status.simLevels.getOrElse(0) { 0 }.coerceIn(0, 4)
                    val lit1 = status.simLevels.getOrElse(1) { 0 }.coerceIn(0, 4)
                    for (i in 0..3) {
                        val bh = topRowH * fr[i]
                        drawRoundRect(
                            color = if (i < lit0) inkColor else inkColor.copy(alpha = 0.35f),
                            topLeft = Offset(x + i * pitch, topBottom - bh),
                            size = Size(bw, bh),
                            cornerRadius = CornerRadius(bw / 2f)
                        )
                        drawRoundRect(
                            color = if (i < lit1) inkColor else inkColor.copy(alpha = 0.35f),
                            topLeft = Offset(x + i * pitch, gBottom - dotH),
                            size = Size(bw, dotH),
                            cornerRadius = CornerRadius(bw * 0.35f)
                        )
                    }
                    x += 3 * pitch + bw
                    if (showWifi) x += gap * u
                } else {
                    val lv = status.level
                    // 452：单卡信号条仍底对齐阶梯，但让最高柱中心与画布中心重合，
                    // 与居中族的 Logo/电池/WiFi 同中心（原 15dp 区间底对齐让信号条视觉偏下）
                    val clBottom = size.height / 2f + heights[3] * u / 2f
                    for (i in 0..3) {
                        val bh = heights[i] * u
                        val bx = x + i * (barW * u + barGap * u)
                        drawRoundRect(
                            color = if (i < lv) inkColor else inkColor.copy(alpha = 0.35f),
                            topLeft = Offset(bx, clBottom - bh),
                            size = Size(barW * u, bh),
                            cornerRadius = CornerRadius(1.2f * u)
                        )
                    }
                    x += groupW * u
                    if (showWifi) x += gap * u
                }
                // ── WiFi 扇：圆点 + 三段实心弧 ──
                if (showWifi) {
                    val cxw = x + wifiW * u / 2f
                    val cyw = (size.height + 13.5f * u) / 2f - 1.7f * u
                    drawCircle(inkColor, radius = 1.7f * u, center = Offset(cxw, cyw))
                    listOf(4.6f, 7.6f, 10.6f).forEach { r ->
                        drawArc(
                            color = inkColor, startAngle = 225f, sweepAngle = 90f, useCenter = false,
                            topLeft = Offset(cxw - r * u, cyw - r * u),
                            size = Size(r * u * 2, r * u * 2),
                            style = Stroke(width = 2.4f * u, cap = StrokeCap.Round)
                        )
                    }
                    x += wifiW * u + gap * u
                }
                // ── 横电池：百分比嵌在胶囊里（参考图样式），填充色跟随电量/充电状态 ──
                val px = x
                // 369 底对齐 → 426：信号条/WiFi 已改垂直居中族，胶囊随之居中，整簇同中心
                val py = (size.height - pillH * u) / 2f
                drawRoundRect(
                    color = inkColor.copy(alpha = 0.35f),
                    topLeft = Offset(px, py),
                    size = Size(pillW * u, pillH * u),
                    cornerRadius = CornerRadius(4f * u),
                    style = Stroke(width = 1.1f * u)
                )
                drawRoundRect(
                    color = inkColor.copy(alpha = 0.35f),
                    topLeft = Offset(px + pillW * u + 1.2f * u, py + pillH * u * 0.3f),
                    size = Size(1.8f * u, pillH * u * 0.4f),
                    cornerRadius = CornerRadius(0.8f * u)
                )
                val inset = 2f * u
                val fw = (pillW * u - inset * 2) * status.battery.coerceIn(0, 100) / 100f
                if (fw > 0.5f) {
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(px + inset, py + inset),
                        size = Size(fw, pillH * u - inset * 2),
                        cornerRadius = CornerRadius(2.4f * u)
                    )
                }
                // 数字：填充过半时换成与填充对比的颜色（参考图白底深字），否则跟内容同色
                val numColor = if (status.battery >= 50) {
                    if (inkColor == Color.White) Color.Black else Color.White
                } else inkColor
                val numStyle = TextStyle(
                    color = numColor,
                    fontSize = (11f * u).toSp(),
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                    shadow = Shadow(shade, Offset(0f, 0.8f * u), 1.6f * u)
                )
                val num = measurer.measure(AnnotatedString("${status.battery}"), numStyle)
                drawText(
                    num,
                    topLeft = Offset(px + (pillW * u - num.size.width) / 2f, py + (pillH * u - num.size.height) / 2f)
                )
            }
        }
    }
}

/** 底部网络制式文字：5GUW / 5GA 这类长标签按可用宽度自动收字号 */
private fun DrawScope.drawNetLabel(
    measurer: androidx.compose.ui.text.TextMeasurer,
    label: String, cx: Float, cy: Float, k: Float, color: Color, shade: Color
) {
    val maxLabelW = 27f * k
    var style = TextStyle(
        color = color,
        fontSize = (17.5f * k).toSp(),
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        shadow = Shadow(shade, Offset(0f, 0.8f * k), 1.8f * k)
    )
    var layout = measurer.measure(AnnotatedString(label), style)
    if (layout.size.width > maxLabelW) {
        val f = 17.5f * maxLabelW / layout.size.width
        style = style.copy(fontSize = (f * k).toSp())
        layout = measurer.measure(AnnotatedString(label), style)
    }
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(cx - layout.size.width / 2f, cy + 30f * k - layout.firstBaseline)
    )
}

/**
 * 耳机：TWS 双耳塞（实心椭圆腔体 + 长柄，左右各一、略向外张），取代 WiFi 双弧。
 * 造型按参考图：腔体实心、柄长度约为腔体的两倍，两只耳塞之间留出明显间隙。
 */
private fun DrawScope.drawHeadphonesGlyph(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float
) {
    val rx = 7f * k
    val ry = 6.8f * k
    val capY = cy - 4.8f * k
    val half = 7.6f * k          // 单侧中心偏移
    val stemW = 5.4f * k
    val stemH = 12.6f * k
    val stemCorner = androidx.compose.ui.geometry.CornerRadius(stemW / 2f)
    fun earbud(dir: Float) {
        val ex = cx + dir * half
        // 外张 9°：左耳塞逆时针、右耳塞顺时针
        withTransform({ rotate(dir * 9f, Offset(ex, capY)) }) {
            // 柄：从腔体下沿往下伸，略向内侧
            val sx = ex - dir * 2f * k
            val top = capY + ry - 1.6f * k
            drawRoundRect(
                shade, Offset(sx - stemW / 2f, top + off),
                Size(stemW, stemH), stemCorner
            )
            drawRoundRect(
                color, Offset(sx - stemW / 2f, top),
                Size(stemW, stemH), stemCorner
            )
            // 腔体：实心椭圆（后画，压住柄的顶部，接缝干净）
            val ovalTopLeft = Offset(ex - rx, capY - ry)
            val ovalSize = Size(rx * 2f, ry * 2f)
            drawOval(shade, ovalTopLeft + Offset(0f, off), ovalSize)
            drawOval(color, ovalTopLeft, ovalSize)
        }
    }
    earbud(-1f)
    earbud(1f)
}

/** 个人热点：两枚相扣的圆环（共享 / 链接），取代 WiFi 双弧 */
private fun DrawScope.drawHotspotGlyph(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float
) {
    val r = 7.2f * k
    val y = cy + 8f * k
    drawArcAt(cx - 5.2f * k, y, r, k, color, shade, off, 0f, 360f)
    drawArcAt(cx + 5.2f * k, y, r, k, color, shade, off, 0f, 360f)
}

/** 圆环单段弧：R=30 / 描边 3.6 / 圆头；起点角 + 扫过角 */
private fun DrawScope.drawRingArc(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float,
    startAngle: Float, sweep: Float, shadow: Boolean = true
) {
    val r = 30f * k
    val topLeft = Offset(cx - r, cy - r)
    val sz = Size(r * 2, r * 2)
    if (shadow) {
        drawArc(shade, startAngle, sweep, false, topLeft + Offset(0f, off), sz,
            style = Stroke(3.6f * k, cap = StrokeCap.Round))
    }
    drawArc(color, startAngle, sweep, false, topLeft, sz,
        style = Stroke(3.6f * k, cap = StrokeCap.Round))
}

/** 任意半径的双色弧（WiFi 用）：圆心 + 半径 + 起角 + 扫角，均按视图单位 */
private fun DrawScope.drawArcAt(
    ccx: Float, ccy: Float, r: Float, k: Float, color: Color, shade: Color, off: Float,
    startAngle: Float, sweep: Float
) {
    val topLeft = Offset(ccx - r, ccy - r)
    val sz = Size(r * 2, r * 2)
    drawArc(shade, startAngle, sweep, false, topLeft + Offset(0f, off), sz,
        style = Stroke(3.6f * k, cap = StrokeCap.Round))
    drawArc(color, startAngle, sweep, false, topLeft, sz,
        style = Stroke(3.6f * k, cap = StrokeCap.Round))
}

/**
 * WiFi：外弧 R21.2（圆心 y=+12.3）/ 内弧 R14.5（圆心 y=+13.9）+ 圆点，整体关于圆心略下 0.5
 * 素材实测：外弧弦长 51px、内弧 32px、点径 11px（按环外径 107px 折算到 80 网格）。
 */
private fun DrawScope.drawWifiGlyph(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float
) {
    // 外弧：以 (cx, cy+12.3) 为心、R21.2，半角 39°（231°→309°）
    drawArcAt(cx, cy + 12.3f * k, 21.2f * k, k, color, shade, off, 231f, 78f)
    // 内弧：以 (cx, cy+13.9) 为心、R14.5，半角 32°（238°→302°）
    drawArcAt(cx, cy + 13.9f * k, 14.5f * k, k, color, shade, off, 238f, 64f)
    // 圆点
    drawCircle(shade, radius = 3.3f * k, center = Offset(cx, cy + 8.3f * k + off))
    drawCircle(color, radius = 3.3f * k, center = Offset(cx, cy + 8.3f * k))
}

/**
 * 蜂窝：4 根递增圆角竖条，底边 y=+8.3、整体垂直居中于圆心（素材信号条即居中），
 * 条宽 3.7 / 间距 2.8（步距 6.5）/ 高 9.4·11.5·13.5·15.6。
 *
 * [level] 为真实信号格 0..4：前 level 根用实心白，其余降到 26% 白当作「未点亮」，
 * 这样 5G 状态下中间这几根条会随手机信号变化，而不是永远四根全亮。
 */
private fun DrawScope.drawCellularGlyph(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float, level: Int
) {
    val barW = 3.7f * k
    val pitch = 6.5f * k
    val baseY = cy + 8.3f * k
    val totalW = barW * 4 + (pitch - barW) * 3
    val startX = cx - totalW / 2f
    listOf(9.4f, 11.5f, 13.5f, 15.6f).forEachIndexed { i, h ->
        val bh = h * k
        val x = startX + i * pitch
        val y = baseY - bh
        val rad = androidx.compose.ui.geometry.CornerRadius(barW * 0.45f)
        val on = i < level.coerceIn(0, 4)
        if (on) drawRoundRect(shade, topLeft = Offset(x, y + off), size = Size(barW, bh), cornerRadius = rad)
        drawRoundRect(
            if (on) color else color.copy(alpha = 0.34f),
            topLeft = Offset(x, y), size = Size(barW, bh), cornerRadius = rad
        )
    }
}

/**
 * 已连 WiFi：沿 R=28.4 圆弧排列的 4 个等大信号点（126/102/78.5/54.5°，半径 3.5）。
 * 素材实测：4 点同在一条以圆心为心的弧上，点径一致，故不再做由大到小的渐隐。
 *
 * [level] 为 WiFi 信号格 1..4：从左（126°）往右依次点亮 level 个，其余 26% 白。
 */
private fun DrawScope.drawSignalDots(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float, level: Int
) {
    val dots = listOf(126f, 102f, 78.5f, 54.5f)
    val lit = level.coerceIn(0, 4)
    dots.forEachIndexed { i, deg ->
        val a = Math.toRadians(deg.toDouble())
        val x = cx + 28.4f * k * cos(a).toFloat()
        val y = cy + 28.4f * k * sin(a).toFloat()
        val on = i < lit
        if (on) drawCircle(shade, radius = 3.5f * k, center = Offset(x, y + off))
        drawCircle(
            if (on) color else color.copy(alpha = 0.34f),
            radius = 3.5f * k, center = Offset(x, y)
        )
    }
}

/**
 * 双卡信号点：两排各 4 个等大圆点，上排 = 卡1、下排 = 卡2，各按自己的信号格点亮
 * （点亮 = 实心白，未点亮 = 26% 白），与单卡时 4 点的视觉语言保持一致。
 *
 * [center] = true  未连 WiFi：放在环内中央，替代原来的 4 根蜂窝竖条；
 * [center] = false 已连 WiFi：放在下半部信号点区域，替代原来的沿弧 4 点，
 *                  上方仍是 WiFi 双弧。
 *
 * 坐标按 80×80 视图网格：点距 8 / 点径 3 / 行距 8，整体落在底口 33°~147° 的
 * 空白扇区内，不会压到电量弧，也不会和 WiFi 圆点（y=+8.3）或底部制式文字相撞。
 */
private fun DrawScope.drawDualSimDots(
    cx: Float, cy: Float, k: Float, color: Color, shade: Color, off: Float,
    levels: List<Int>, center: Boolean
) {
    val pitch = 8f * k
    val rowGap = 8f * k
    val radius = 3f * k
    val baseY = if (center) cy - 1.5f * k else cy + 16.5f * k
    listOf(baseY, baseY + rowGap).forEachIndexed { row, y ->
        val lit = levels.getOrElse(row) { 0 }.coerceIn(0, 4)
        for (i in 0 until 4) {
            val x = cx + (i - 1.5f) * pitch
            val on = i < lit
            if (on) drawCircle(shade, radius, Offset(x, y + off))
            drawCircle(
                if (on) color else color.copy(alpha = 0.34f),
                radius, Offset(x, y)
            )
        }
    }
}

/**
 * 充电闪电：紧跟在电量数字右侧（与素材一致），尺寸 7.2×14、略向右倾 12°。
 * 素材中闪电宽约为数字宽度的 45%、高约为字高的 1.18 倍，此处按此比例定尺。
 * [bx]/[by] 为闪电中心点。
 */
private fun DrawScope.drawBoltGlyph(
    bx: Float, by: Float, k: Float, color: Color, shade: Color, off: Float
) {
    fun ux(v: Float) = bx + v * k
    fun uy(v: Float) = by + v * k
    // 斜向闪电：局部坐标顺时针旋转 12°，形状与预览页 SVG 完全一致
    val a = Math.toRadians(12.0)
    val ca = cos(a).toFloat()
    val sa = sin(a).toFloat()
    fun rx(x: Float, y: Float) = ux(x * ca - y * sa)
    fun ry(x: Float, y: Float) = uy(x * sa + y * ca)
    val p = Path().apply {
        moveTo(rx(2.9f, -7.0f), ry(2.9f, -7.0f))
        lineTo(rx(-3.3f, 0.9f), ry(-3.3f, 0.9f))
        lineTo(rx(0.2f, 0.9f), ry(0.2f, 0.9f))
        lineTo(rx(-2.7f, 7.0f), ry(-2.7f, 7.0f))
        lineTo(rx(3.9f, -0.5f), ry(3.9f, -0.5f))
        lineTo(rx(0.4f, -0.5f), ry(0.4f, -0.5f))
        close()
    }
    withTransform({ translate(0f, off) }) { drawPath(p, shade) }
    drawPath(p, color)
}

/**
 * 充满电插头：两枚插脚 + 壳体 + 底部电源线，尺寸与闪电相仿（约 7×14），居中绘制于 [bx]/[by]。
 * 充电未充满用闪电，充满（仍连着电）改用此插头，一眼区分「正在充」和「已充满」。
 */
private fun DrawScope.drawPlugGlyph(
    bx: Float, by: Float, k: Float, color: Color, shade: Color, off: Float
) {
    fun ux(v: Float) = bx + v * k
    fun uy(v: Float) = by + v * k
    val cr = androidx.compose.ui.geometry.CornerRadius(0.5f * k)
    // 两枚插脚（顶部）
    val prongW = 1.3f * k
    val prongH = 3.0f * k
    listOf(-1.7f, 0.4f).forEach { px ->
        val x = ux(px) - prongW / 2f
        val y = uy(-7.0f)
        drawRoundRect(shade, topLeft = Offset(x, y + off), size = Size(prongW, prongH), cornerRadius = cr)
        drawRoundRect(color, topLeft = Offset(x, y), size = Size(prongW, prongH), cornerRadius = cr)
    }
    // 壳体（中部圆角方块）
    val bodyW = 7.2f * k
    val bodyH = 7.6f * k
    val bodyR = androidx.compose.ui.geometry.CornerRadius(2.2f * k)
    val b0x = ux(0f) - bodyW / 2f
    val b0y = uy(-3.8f)
    drawRoundRect(shade, topLeft = Offset(b0x, b0y + off), size = Size(bodyW, bodyH), cornerRadius = bodyR)
    drawRoundRect(color, topLeft = Offset(b0x, b0y), size = Size(bodyW, bodyH), cornerRadius = bodyR)
    // 底部电源线（短圆角条）
    val cordW = 2.0f * k
    val cordH = 2.2f * k
    val cordR = androidx.compose.ui.geometry.CornerRadius(1f * k)
    val c0x = ux(0f) - cordW / 2f
    val c0y = uy(4.0f)
    drawRoundRect(shade, topLeft = Offset(c0x, c0y + off), size = Size(cordW, cordH), cornerRadius = cordR)
    drawRoundRect(color, topLeft = Offset(c0x, c0y), size = Size(cordW, cordH), cornerRadius = cordR)
}

private const val TAG_INK = "DuoInk"

/**
 * 「时间 + 三合一」正下方那一小块壁纸的亮度分布。
 *
 * 为什么不再只看平均值：夜景 / 霓虹 / 雨棚这类画面往往是「大片深色 + 少量很亮的建筑或灯」，
 * 平均值会被那一小块亮部抬高，恰好落在阈值边界上，于是同一张壁纸只要取样点稍有移动
 * 就在黑白之间来回跳（实测某张壁纸该区域平均 134.4，阈值 135，只差 0.6）。
 * 改看中位数与暗 / 亮像素占比，少量亮块就拉不动结论了。
 *
 * [median] 亮度中位数 0..255；[dark] 亮度 < 90 的占比；[bright] 亮度 > 170 的占比。
 */
private class RegionStats(val median: Float, val dark: Float, val bright: Float) {
    override fun toString(): String =
        "median=%.1f dark=%.2f bright=%.2f".format(median, dark, bright)
}

/**
 * 只统计「时间 + 三合一」正下方那一小块壁纸，壁纸其他区域一律不参与判断。
 * bounds 为 null（首帧尚未布局）时返回 null，宁可这一轮不采样、等布局完成再算，
 * 也不拿「顶部居中」之类猜出来的区域凑数 —— 徽标在右上角，猜会完全错位。
 */
private fun regionStats(bmp: Bitmap, bounds: Rect?, sw: Int, sh: Int): RegionStats? {
    if (bounds == null || bounds.width <= 0f || bounds.height <= 0f) return null
    val bw = bmp.width
    val bh = bmp.height
    // 四周各内缩 8%，进一步排除徽标边框外的背景
    val ix = bounds.width * 0.08f
    val iy = bounds.height * 0.08f
    val x0 = ((bounds.left + ix) / sw * bw).toInt().coerceIn(0, bw - 1)
    val x1 = ((bounds.right - ix) / sw * bw).toInt().coerceIn(x0 + 1, bw)
    val y0 = ((bounds.top + iy) / sh * bh).toInt().coerceIn(0, bh - 1)
    val y1 = ((bounds.bottom - iy) / sh * bh).toInt().coerceIn(y0 + 1, bh)
    // 256 桶直方图：一次遍历同时得到中位数与暗 / 亮占比，不分配任何集合
    val hist = IntArray(256)
    var n = 0
    for (y in y0 until y1) {
        for (x in x0 until x1) {
            val px = bmp.getPixel(x, y)
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val v = (0.299f * r + 0.587f * g + 0.114f * b).toInt().coerceIn(0, 255)
            hist[v]++
            n++
        }
    }
    if (n == 0) return null
    var acc = 0
    var median = 128f
    var darkCnt = 0
    var brightCnt = 0
    var found = false
    for (v in 0..255) {
        acc += hist[v]
        if (!found && acc * 2 >= n) {
            median = v.toFloat()
            found = true
        }
        if (v < 90) darkCnt += hist[v]
        if (v > 170) brightCnt += hist[v]
    }
    return RegionStats(median, darkCnt.toFloat() / n, brightCnt.toFloat() / n)
}

/**
 * 取色数据源优先级：
 * ① 本应用自动切换的壁纸：直接对「当前这张」按屏幕比例 cover 出缩略图采样。
 *    原实现只走 WallpaperManager.getDrawable()，在部分 ROM 上会因权限 / 内部缓存
 *    返回 null 或旧图，导致换壁纸后图标颜色永远不变 —— 现在这条路径与系统服务解耦。
 * ② 用户从图库手动设置的静态壁纸：系统壁纸 drawable。
 * 读不到位图时返回 null（保持上一次结论），不为此申请额外权限。
 */
@SuppressLint("MissingPermission") // 读系统壁纸无需专门权限时直接成功；个别 ROM 拒绝时 runCatching 降级为纯色，不申请 MANAGE_EXTERNAL_STORAGE
private fun computeRegionStats(ctx: Context, bounds: Rect?): RegionStats? {
    if (bounds == null) return null
    val dm = ctx.resources.displayMetrics
    val sw = dm.widthPixels.coerceAtLeast(1)
    val sh = dm.heightPixels.coerceAtLeast(1)
    val bw = 256
    val bh = (bw.toLong() * sh / sw).toInt().coerceAtLeast(1)

    // ① 本应用设置的壁纸：精确、与系统壁纸服务的缓存 / ROM 权限无关
    val own = if (DuoState.wallpaperOwned) runCatching {
        val t = WallpaperRotator.currentThumbnail(ctx, bw, bh) ?: return@runCatching null
        val v = regionStats(t, bounds, sw, sh)
        t.recycle()
        v
    }.getOrNull() else null

    // ② 系统壁纸 drawable：用于识别「用户从图库换了壁纸」并取那块区域的真实明暗
    val sys = runCatching {
        val wm = WallpaperManager.getInstance(ctx.applicationContext)
        val d = wm.getDrawable() ?: wm.peekDrawable() ?: return@runCatching null
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, bw, bh)
        d.draw(android.graphics.Canvas(bmp))
        val v = regionStats(bmp, bounds, sw, sh)
        bmp.recycle()
        v
    }.getOrElse {
        // 部分 ROM 读系统壁纸位图要求运行时存储权限，取不到属正常；
        // 此时以自有图片采样为准，不为此申请额外权限。
        Log.d(TAG_INK, "system sample unavailable: ${it.message}")
        null
    }

    // 两者中位数差异明显 → 用户在别处换了壁纸，改采系统壁纸；刚由本应用 setBitmap 后的
    // 3 秒内不这么判，避免读到系统服务尚未刷新的旧缓存。
    // 全程只用「徽标底下」这一块区域，不看壁纸其他位置、也不做整屏亮度兜底。
    val external = own != null && sys != null &&
        kotlin.math.abs(own.median - sys.median) > 45f &&
        (WallpaperRotator.lastSetAt == 0L ||
            System.currentTimeMillis() - WallpaperRotator.lastSetAt > 3000L)
    val picked = when {
        external -> sys
        own != null -> own
        sys != null -> sys
        else -> null
    }
    Log.d(TAG_INK, "own=$own sys=$sys external=$external rect=$bounds")
    return picked
}

/**
 * 墨色（图标黑 / 白）重算的节流日志。
 *
 * 翻页、换壁纸、旋转都会触发一次重算，重算里要采样位图，
 * 本身就不便宜。日志每次都拼一长串 stats 字符串（toString 还有开销），
 * 但排查时又确实要看——所以这里记下**上次一次**的结论，
 * 结论没变就不打，变了才打一行。
 */
private var inkLastLog: String? = null

private fun inkLogOnce(summary: String) {
    if (inkLastLog == summary) return
    inkLastLog = summary
    Log.d(TAG_INK, summary)
}

/**
 * 跟随「徽标底下」区域明暗自动选图标颜色（白 / 黑），true = 偏暗 → 用白色。
 *
 * 计算时机（只在这几种「壁纸真的变了 / 首帧」时，其余一律不重算，省电）：
 *   ① 首帧拿到真实 bounds：用当前壁纸采样一次作为初始值；
 *   ② 本应用自动 / 上滑 / 立即切换壁纸（wallpaperVersion 递增）；
 *   ③ 系统壁纸颜色变化（含用户从图库手动换壁纸）；
 *   ④ 回到桌面 ON_RESUME（兜底，壁纸可能在别处被换过）。
 *
 * 主屏左右翻页（HorizontalPager）不会触发重算：翻页时徽标的屏幕坐标不变，且
 * bounds 不再作为任何 Launched/Disposable 的 key，页面重组 / 相邻页 mount 都不会
 * 重新解码位图；全应用只维护一份底色结论（inkState），多页 HomePage 共享同一结果，
 * 避免每个分页各自解码位图、重复计算导致滑动掉帧 / 耗电。
 */
// 全应用共享的一份底色结论：只算一次、所有页面同步，杜绝翻页时重复采样。
private val inkState = mutableStateOf(true)   // 默认偏暗 → 白图标，与旧版外观一致
private var inkBooted = false
private val inkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private var inkJob: Job? = null
/** 最近一次真正采样的时刻：回桌面 ON_RESUME 兜底至少隔这么久才重算一次 */
private var inkLastComputeAt = 0L
private const val INK_MIN_GAP_MS = 20_000L
/** 最近一次有效的徽标矩形；各主屏页徽标位置相同，取任一即可 */
@Volatile private var inkBounds: Rect? = null
/** 已处理过的壁纸版本：同一版本只调度一次，避免多页各触发一遍解码 */
private var inkHandledVersion = -1
/** 系统壁纸颜色监听 / 生命周期兜底的引用计数：全应用只注册一套 */
private var inkRefs = 0
private var inkApp: Context? = null
private var inkLifecycle: androidx.lifecycle.Lifecycle? = null
private var inkObserver: androidx.lifecycle.LifecycleEventObserver? = null
private var inkListener: WallpaperManager.OnColorsChangedListener? = null

/**
 * [fromResume] = 回桌面的兜底触发。真正换过壁纸（版本变化 / 系统颜色变化）时必须立刻重算，
 * 不能节流；但 ON_RESUME 是每次按 Home 都来的，没有节流就会反复跨进程读系统壁纸、
 * 解码两张 256px 位图再逐像素统计——桌面一天进出上百次，全是白做功。
 * 这里给兜底触发加 20 秒间隔，既能兜住「在别处换了壁纸」，又不会每次回桌面都采样。
 */
private fun inkSchedule(ctx: Context, bounds: Rect?, fromResume: Boolean = false) {
    if (fromResume) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (inkLastComputeAt > 0L && now - inkLastComputeAt < INK_MIN_GAP_MS) return
    }
    // 一次换壁纸会连发多次事件（wallpaperVersion 变化 / OnColorsChanged / ON_RESUME），
    // 每次都要解码图片并建两张位图。合并成最后一次，降低连续切壁纸时的内存峰值。
    inkJob?.cancel()
    inkJob = inkScope.launch {
        delay(140)
        inkLastComputeAt = android.os.SystemClock.elapsedRealtime()
        val st = computeRegionStats(ctx, bounds) ?: return@launch
        // 判据刻意偏白：白色配深色阴影在深色、彩色、明暗交错的画面上都清楚，
        // 只有真正大面积浅色底才转黑。结论完全由画面决定、不参考上一次的值，
        // 所以同一张壁纸无论何时重算都得到同一个颜色，不会在黑白之间来回跳。
        val next = when {
            // 大面积浅色（浅色壁纸、白天天空、大片留白）→ 黑图标
            st.bright > 0.60f && st.median > 175f -> false
            // 整体很亮、且几乎没有暗块 → 黑图标
            st.median >= 185f && st.dark < 0.10f -> false
            // 其余（深色夜景、霓虹、雨棚、明暗交错）→ 白图标
            else -> true
        }
        inkLogOnce("stats=$st ink ${inkState.value} -> $next")
        withContext(Dispatchers.Main) { inkState.value = next }
    }
}

@Composable
private fun rememberWallpaperInk(bounds: Rect?): State<Boolean> {
    val app = LocalContext.current.applicationContext
    // 只记最新的有效矩形；翻页时徽标坐标不变，这里不做任何重算
    if (bounds != null) inkBounds = bounds
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current

    // ① 首帧拿到真实 bounds 后初始化一次。key 用「是否已有 bounds」而非 bounds 本身：
    // 翻页时 onGloballyPositioned 会不断给出新的 Rect 对象，用布尔值才不会反复起 effect。
    LaunchedEffect(bounds != null) {
        if (!inkBooted && inkBounds != null) {
            inkBooted = true
            inkSchedule(app, inkBounds)
        }
    }
    // ② 切壁纸：同一版本多页只调度一次（多页各自有 effect，但重活只跑一遍）
    LaunchedEffect(DuoState.wallpaperVersion) {
        val v = DuoState.wallpaperVersion
        if (inkBooted && v != inkHandledVersion) {
            inkHandledVersion = v
            inkSchedule(app, inkBounds)
        }
    }
    // ③ / ④ 系统壁纸变化与回到桌面兜底：引用计数，全应用只注册一套监听。
    // 旧版每个主屏页各注册一套 OnColorsChanged + lifecycle observer，翻页时反复注销重注册。
    DisposableEffect(app, lifecycleOwner) {
        if (inkRefs++ == 0) {
            inkApp = app
            inkLifecycle = lifecycleOwner.lifecycle
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && inkBooted) {
                    inkSchedule(app, inkBounds, fromResume = true)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            inkObserver = observer
            val listener = WallpaperManager.OnColorsChangedListener { _, _ ->
                if (inkBooted) inkSchedule(app, inkBounds)
            }
            WallpaperManager.getInstance(app).addOnColorsChangedListener(
                listener, Handler(Looper.getMainLooper())
            )
            inkListener = listener
        }
        onDispose {
            if (--inkRefs == 0) {
                inkObserver?.let { inkLifecycle?.removeObserver(it) }
                inkObserver = null
                inkLifecycle = null
                inkListener?.let { l ->
                    runCatching {
                        WallpaperManager.getInstance(inkApp ?: app)
                            .removeOnColorsChangedListener(l)
                    }
                }
                inkListener = null
                inkApp = null
            }
        }
    }
    return inkState
}

/**
 * 「时间 + 三合一」所在区域的明暗结论，供主屏其他元素复用（目前是音乐胶囊的频谱）：
 * 与时间用同一份判断——浅色壁纸 → 黑，深色壁纸 → 白，所以频谱和上面的时间始终同色。
 * 还没算过（例如状态栏整体关闭）时退回 [fallback]。
 */
@Composable
fun rememberStatusInkColor(fallback: Color): Color =
    if (inkBooted) (if (inkState.value) Color.White else Color.Black) else fallback
