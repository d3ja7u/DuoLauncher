package com.duolauncher.util

import android.Manifest
import android.app.NotificationManager
import android.app.UiModeManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager

/**
 * 484：控制中心开关层。
 *
 * 每个开关三级策略：
 *  1. 系统公开 API（有权限时直接生效）；
 *  2. 异步开关（Wi-Fi / 蓝牙）调用后约 1s 复核，没变就用 root `svc` 命令补一刀；
 *  3. 仍不行（无 root / 无权限）→ 打开对应系统设置页，让用户手动完成。
 *
 * 状态读取全部走系统查询，控制中心打开期间轮询刷新，保证与实际状态一致。
 */
object CcToggles {

    private val mainHandler = Handler(Looper.getMainLooper())

    // ── root ──────────────────────────────────────────────
    private var rootCached: Boolean? = null

    fun hasRoot(): Boolean = rootCached ?: runCatching {
        Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0
    }.getOrDefault(false).also { rootCached = it }

    private fun rootExec(cmd: String): Boolean = runCatching {
        Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor() == 0
    }.getOrDefault(false)

    private fun open(ctx: Context, action: String) = runCatching {
        ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ── Wi-Fi ─────────────────────────────────────────────
    fun wifiOn(ctx: Context): Boolean = runCatching {
        (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
    }.getOrDefault(false)

    fun setWifi(ctx: Context, on: Boolean) {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        runCatching { wm.setWifiEnabled(on) }
        // 系统 API 是异步的：1s 后复核，没生效再用 root 补
        mainHandler.postDelayed({
            if (wifiOn(ctx) != on && hasRoot()) {
                rootExec(if (on) "svc wifi enable" else "svc wifi disable")
            } else if (wifiOn(ctx) != on) {
                open(ctx, Settings.ACTION_WIFI_SETTINGS)
            }
        }, 1000)
    }

    // ── 蓝牙 ──────────────────────────────────────────────
    fun btOn(ctx: Context): Boolean = runCatching {
        if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) return@runCatching false
        BluetoothAdapter.getDefaultAdapter()?.isEnabled == true
    }.getOrDefault(false)

    fun setBt(ctx: Context, on: Boolean) {
        val ad = BluetoothAdapter.getDefaultAdapter()
        runCatching { if (on) ad?.enable() else ad?.disable() }
        mainHandler.postDelayed({
            if (btOn(ctx) != on && hasRoot()) {
                rootExec(if (on) "svc bluetooth enable" else "svc bluetooth disable")
            } else if (btOn(ctx) != on) {
                open(ctx, Settings.ACTION_BLUETOOTH_SETTINGS)
            }
        }, 1000)
    }

    // ── 飞行模式 ──────────────────────────────────────────
    fun airOn(ctx: Context): Boolean = runCatching {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    }.getOrDefault(false)

    fun setAir(ctx: Context, on: Boolean) {
        val canSecure = ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
        val direct = canSecure && runCatching {
            Settings.Global.putInt(
                ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, if (on) 1 else 0
            )
        }.getOrDefault(false)
        if (direct) return
        if (hasRoot()) {
            // Android 12+ 有专门命令；老系统回退到写设置 + 广播
            if (!rootExec("cmd connectivity airplane-mode " + if (on) "enable" else "disable")) {
                rootExec(
                    "settings put global airplane_mode_on ${if (on) 1 else 0} && " +
                        "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $on"
                )
            }
        } else open(ctx, Settings.ACTION_WIRELESS_SETTINGS)
    }

    // ── 移动数据 ──────────────────────────────────────────
    fun dataOn(ctx: Context): Boolean = runCatching {
        (ctx.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
            .isDataEnabled
    }.getOrDefault(false)

    fun setData(ctx: Context, on: Boolean) {
        if (hasRoot()) rootExec(if (on) "svc data enable" else "svc data disable")
        else open(ctx, Settings.ACTION_WIRELESS_SETTINGS)
    }

    // ── 手电筒 ────────────────────────────────────────────
    fun torchAvailable(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(CameraManager::class.java)
        cm.cameraIdList.any {
            cm.getCameraCharacteristics(it)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrDefault(false)

    /** 返回是否成功切换；false 一般是缺相机权限，由 UI 去发起授权 */
    fun setTorch(ctx: Context, on: Boolean): Boolean = runCatching {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) return@runCatching false
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return@runCatching false
        cm.setTorchMode(id, on)
        true
    }.getOrDefault(false)

    // ── 自动旋转 ──────────────────────────────────────────
    fun rotOn(ctx: Context): Boolean = runCatching {
        Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    }.getOrDefault(false)

    fun setRot(ctx: Context, on: Boolean) {
        val v = if (on) 1 else 0
        if (runCatching {
                Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, v)
            }.getOrDefault(false)
        ) return
        if (hasRoot()) rootExec("settings put system accelerator_rotation $v")
        else open(ctx, Settings.ACTION_DISPLAY_SETTINGS)
    }

    // ── 勿扰 ──────────────────────────────────────────────
    fun dndOn(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    /** 返回是否成功；false 一般是没给勿扰权限，由 UI 引导去授权页 */
    fun setDnd(ctx: Context, on: Boolean): Boolean = runCatching {
        ctx.getSystemService(NotificationManager::class.java).setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        true
    }.getOrDefault(false)

    fun openDndPolicy(ctx: Context) = open(ctx, Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    // ── 亮度 / 音量 ───────────────────────────────────────
    fun brightness(ctx: Context): Int = runCatching {
        Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
    }.getOrDefault(128)

    fun setBrightness(ctx: Context, v: Int) {
        val c = v.coerceIn(10, 255)
        if (runCatching {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, c)
            }.getOrDefault(false)
        ) return
        if (hasRoot()) rootExec("settings put system screen_brightness $c")
    }

    private fun am(ctx: Context) =
        ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun volume(ctx: Context): Int = runCatching {
        am(ctx).getStreamVolume(AudioManager.STREAM_MUSIC)
    }.getOrDefault(0)

    fun volumeMax(ctx: Context): Int = runCatching {
        am(ctx).getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }.getOrDefault(15)

    fun setVolume(ctx: Context, v: Int) = runCatching {
        am(ctx).setStreamVolume(AudioManager.STREAM_MUSIC, v.coerceAtLeast(0), 0)
    }

    // ── 控制中心右侧信息列 ────────────────────────────────
    /** Wi-Fi 名称：系统对第三方应用限制较多，读不到时返回空串由 UI 兜底文案 */
    fun wifiSsid(ctx: Context): String = runCatching {
        val wi = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .connectionInfo
        wi.ssid?.takeUnless { it.isBlank() || it.startsWith("<") }?.trim('"') ?: ""
    }.getOrDefault("")

    /** Wi-Fi 信号强度 0..4（系统按 RSSI 分档），未连接时返回 0 */
    fun wifiLevel(ctx: Context): Int = runCatching {
        val wi = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .connectionInfo
        WifiManager.calculateSignalLevel(wi.rssi, 5)
    }.getOrDefault(0)

    /** 运营商名称（如「中国联通」） */
    fun carrierName(ctx: Context): String = runCatching {
        (ctx.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
            .networkOperatorName
    }.getOrDefault("")

    // ── 484 补齐：对齐系统自带控制中心的常用开关 ──────────────
    /** 个人热点：隐藏 API 查询 */
    fun hotspotOn(ctx: Context): Boolean = runCatching {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.javaClass.getMethod("isWifiApEnabled").invoke(wm) as? Boolean ?: false
    }.getOrDefault(false)

    fun setHotspot(ctx: Context, on: Boolean): Boolean {
        if (hasRoot() && rootExec(
                if (on) "cmd connectivity tethering start wifi" else "cmd connectivity tethering stop wifi"
            )
        ) return true
        runCatching {
            ctx.startActivity(
                Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return on
    }

    fun nfcOn(ctx: Context): Boolean = runCatching {
        NfcAdapter.getDefaultAdapter(ctx.applicationContext)?.isEnabled == true
    }.getOrDefault(false)

    fun setNfc(ctx: Context, on: Boolean): Boolean {
        if (hasRoot() && rootExec(if (on) "svc nfc enable" else "svc nfc disable")) return true
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return on
    }

    fun locOn(ctx: Context): Boolean = runCatching {
        Settings.Secure.getInt(
            ctx.contentResolver, Settings.Secure.LOCATION_MODE
        ) != Settings.Secure.LOCATION_MODE_OFF
    }.getOrDefault(false)

    fun setLoc(ctx: Context, on: Boolean): Boolean {
        // 有 WRITE_SECURE_SETTINGS 权限直接写；这台 ROM 的 svc 没有 location 子命令
        if (runCatching {
                Settings.Secure.putInt(
                    ctx.contentResolver, Settings.Secure.LOCATION_MODE,
                    if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
                    else Settings.Secure.LOCATION_MODE_OFF
                )
            }.getOrDefault(false)
        ) return true
        if (hasRoot() && rootExec(if (on) "svc location enable" else "svc location disable")) return true
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return on
    }

    /** 静音：铃声模式非正常即为开 */
    fun muteOn(ctx: Context): Boolean = runCatching {
        (ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .ringerMode != AudioManager.RINGER_MODE_NORMAL
    }.getOrDefault(false)

    fun setMute(ctx: Context, on: Boolean): Boolean = runCatching {
        val am = ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.ringerMode =
            if (on) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL
        true
    }.getOrDefault(false)

    fun syncOn(ctx: Context): Boolean = runCatching {
        ContentResolver.getMasterSyncAutomatically()
    }.getOrDefault(false)

    fun setSync(ctx: Context, on: Boolean): Boolean = runCatching {
        ContentResolver.setMasterSyncAutomatically(on)
        true
    }.getOrDefault(false)

    /** 系统深色模式 */
    fun darkOn(ctx: Context): Boolean = runCatching {
        (ctx.applicationContext.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .nightMode == UiModeManager.MODE_NIGHT_YES
    }.getOrDefault(false)

    fun setDark(ctx: Context, on: Boolean): Boolean {
        if (hasRoot() && rootExec(if (on) "cmd uimode night yes" else "cmd uimode night no")) return true
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return on
    }

    /** 投屏：只有设置页入口，做常灰的动作钮 */
    fun openCast(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** 电源钮：root 模拟按一下电源键灭屏 */
    fun screenOff(ctx: Context): Boolean =
        hasRoot() && rootExec("input keyevent 26")

    /** 按包名列表依次尝试拉起 App（快捷动作钮用） */
    private fun launchPkg(ctx: Context, pkgs: List<String>): Boolean {
        for (p in pkgs) {
            val ok = runCatching {
                val it = ctx.packageManager.getLaunchIntentForPackage(p)
                    ?: return@runCatching false
                ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** 计时器：标准 SET_TIMER intent，退回各家时钟包名 */
    fun openTimer(ctx: Context): Boolean = runCatching {
        ctx.startActivity(
            Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false) || launchPkg(
        ctx, listOf("com.coloros.clock", "com.android.deskclock", "com.miui.clock")
    )

    /** 翻译：常见翻译 App，都没有就开网页翻译 */
    fun openTranslate(ctx: Context): Boolean = launchPkg(
        ctx, listOf("com.google.android.apps.translate", "com.baidu.translate", "com.youdao.translator")
    ) || runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://fanyi.baidu.com"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)

    /** 录屏：各家录屏包名 */
    fun openRecorder(ctx: Context): Boolean = launchPkg(
        ctx, listOf("com.coloros.screenrecorder", "com.heytap.screenrecorder", "com.miui.screenrecorder")
    )

    /** 钱包：各家钱包包名 */
    fun openWallet(ctx: Context): Boolean = launchPkg(
        ctx, listOf("com.heytap.wallet", "com.coloros.wallet", "com.mipay.wallet", "com.huawei.wallet")
    )

    /** 计算器：标准 category intent + 包名兜底 */
    fun openCalc(ctx: Context): Boolean = runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false) || launchPkg(
        ctx, listOf("com.coloros.calculator", "com.android.calculator2", "com.miui.calculator")
    )

    /** 相机：标准拍照 intent */
    fun openCamera(ctx: Context): Boolean = runCatching {
        ctx.startActivity(
            Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
}
