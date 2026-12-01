package com.duolauncher.util

import android.content.Context
import android.os.Build
import android.view.WindowManager
import android.util.Log
import com.duolauncher.data.DuoState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * 可关闭的匿名使用统计。
 *
 * 设计原则：
 * - 只发「随机匿名 ID + 版本 + 界面语言 + Android API + 设备机型名 + 上报类型」，
 *   机型取 Build.MODEL 这一通用型号名（如 Titan 2），再附上屏幕像素（如 1080×1200）
 *   用来区分共用同一型号名的不同版本；
 *   不含序列号 / IMEI / Android ID / 广告 ID 等任何唯一标识，也不含位置、
 *   通讯录、已安装应用列表；服务端也不落盘 IP。
 * - 匿名 ID 单独存一份 SharedPreferences，**不进 DuoState 的备份**，避免导入别人的备份后串号。
 * - 开关关闭时立即删除本地匿名 ID；再次打开会生成全新的 ID，无法与之前关联。
 * - 只有用户确认过首次告知（DuoState.statsConsentShown）后才会联网；地址留空也完全不发。
 * - 失败静默（不弹提示、不反复重试），心跳按 24 小时节流，绝不影响桌面使用。
 */
object InstallStats {

    /** 默认接收端（自托管：家里软路由上的 stats.d3ja7u.top，走 8443 的 HTTPS） */
    const val DEFAULT_URL = "https://stats.d3ja7u.top:8443/ping"
    /** 人看的统计页，设置里「查看统计数据」打开它 */
    const val STATS_PAGE = "https://stats.d3ja7u.top:8443/?sharecode=DUOD91F4B87"

    /**
     * 上报用的常驻协程域。
     *
     * 以前每次上报都 `CoroutineScope(Dispatchers.IO).launch {}` 新建一个域：
     * 新建的域没有 Job 也没有 SupervisorJob，一次性的任务跑完就作废，
     * 但它**不会自动取消**——进程还在的话这些域就一直挂着。
     * 改成一个单例的 SupervisorJob 域，进程内所有上报共用它。
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private const val PREF = "duo_stats_v1"
    private const val K_ID = "anon_id"
    private const val K_VER = "last_version"
    /** 上次成功上报的「版本名#versionCode」，换包但版本名不变时也能识别出变化 */
    private const val K_STAMP = "last_stamp"
    /** 上次成功上报的机型标签：机型标签变了（新增字段、换机型）当天就补报一次 */
    private const val K_MODEL = "last_model"
    private const val K_LAST = "last_ping"
    private const val DAY = 24 * 60 * 60 * 1000L
    private const val TAG = "DuoStats"

    private fun sp(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 当前匿名 ID（未开启 / 已清除时为 null），设置页用来展示状态 */
    fun anonymousId(ctx: Context): String? = runCatching {
        sp(ctx).getString(K_ID, null)
    }.getOrNull()

    /** 同步取（必要时生成）匿名 ID，供设置页打开开关后立即展示状态 */
    fun ensureId(ctx: Context): String = runCatching {
        val p = sp(ctx)
        p.getString(K_ID, null) ?: UUID.randomUUID().toString().also {
            p.edit().putString(K_ID, it).apply()
        }
    }.getOrDefault("")

    /** 关闭统计：抹掉本地一切统计痕迹 */
    fun clear(ctx: Context) {
        runCatching { sp(ctx).edit().clear().apply() }
    }

    private fun versionCode(ctx: Context): Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)

    private fun language(ctx: Context): String = runCatching {
        if (Build.VERSION.SDK_INT >= 24) ctx.resources.configuration.locales[0].language
        else @Suppress("DEPRECATION") ctx.resources.configuration.locale.language
    }.getOrDefault(Lang.get(ctx)).take(8)

    /**
     * 设备机型名（`Build.MODEL` + 屏幕像素，如 "Titan 2 · 1080×1200"、"SM-S918B · 1080×2340"）。
     *
     * 只取通用型号名与整机规格，绝不含序列号 / IMEI / Android ID 等唯一标识。
     * 追加屏幕像素是因为：同系列的不同版本可能共用同一个 `Build.MODEL`
     * （Titan 2 与 Titan 2 Elite 都报 "Titan 2"），只在型号名上根本分不开；
     * 分辨率是整机规格、同型号海量设备一致，不构成对个人设备的唯一识别。
     */
    private fun deviceModel(ctx: Context): String = runCatching {
        val base = (Build.MODEL ?: "").trim()
            // 去掉控制字符，压缩空白，避免畸形机型名破坏 JSON / 看板
            .map { if (it.isISOControl() || it.isWhitespace()) ' ' else it }
            .joinToString("")
            .replace(Regex(" +"), " ")
            .take(32)
        val screen = screenTag(ctx)
        when {
            base.isBlank() -> screen
            screen.isBlank() -> base
            else -> "$base · $screen"
        }
    }.getOrDefault("")

    /** 物理屏幕像素「短边×长边」（横竖屏不影响）；读不到返回空串 */
    private fun screenTag(ctx: Context): String = runCatching {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val mode = wm?.defaultDisplay?.mode
        val w = mode?.physicalWidth ?: 0
        val h = mode?.physicalHeight ?: 0
        if (w <= 0 || h <= 0) "" else "${minOf(w, h)}×${maxOf(w, h)}"
    }.getOrDefault("")

    private fun nextKind(ctx: Context): String {
        val p = sp(ctx)
        val lastVer = runCatching { p.getString(K_VER, "") ?: "" }.getOrDefault("")
        val lastStamp = runCatching { p.getString(K_STAMP, "") ?: "" }.getOrDefault("")
        // 正式版发布前，versionName 一直沿用线上版本号，只比版本名会把「换了测试包」误记成心跳。
        // 优先用「版本名#versionCode」判定换包；老存档没有 stamp 时退回版本名比较。
        if (lastStamp.isNotBlank()) {
            return if (lastStamp != stamp(ctx)) "upgrade" else "heartbeat"
        }
        val ver = UpdateChecker.currentVersion(ctx)
        return when {
            lastVer.isBlank() -> "install"
            lastVer != ver -> "upgrade"
            else -> "heartbeat"
        }
    }

    /** 「版本名#versionCode」：版本名在正式版发布前会冻结，只靠它认不出换包 */
    private fun stamp(ctx: Context): String =
        UpdateChecker.currentVersion(ctx) + "#" + versionCode(ctx)

    /**
     * 在进程启动 / 回到桌面 / 用户确认告知时调用；内部自行判断是否需要真的发请求。
     * [force] 用于「首次确认」这种希望立刻上报一次的场合。
     */
    fun reportIfAllowed(ctx: Context, force: Boolean = false) {
        if (!DuoState.statsEnabled || !DuoState.statsConsentShown) return
        val url = DuoState.statsUrl.trim()
        if (url.isBlank()) return
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return
        val kind = nextKind(ctx)
        val p = sp(ctx)
        val last = runCatching { p.getLong(K_LAST, 0L) }.getOrDefault(0L)
        // 版本名或 versionCode 有变化（装了新包）就立刻上报一次，不必等满 24 小时；
        // 否则同版本名换包时，机型这类新字段要拖到第二天才补得上。
        val stamp = stamp(ctx)
        val lastStamp = runCatching { p.getString(K_STAMP, "") ?: "" }.getOrDefault("")
        // 机型标签也参与比较：设备型号标签本身变了（如新增了屏幕像素）当天就补报，
        // 不必等满 24 小时的心跳
        val lastModel = runCatching { p.getString(K_MODEL, "") ?: "" }.getOrDefault("")
        if (!force && stamp == lastStamp && deviceModel(ctx) == lastModel && kind == "heartbeat" &&
            System.currentTimeMillis() - last < DAY
        ) return
        scope.launch {
            send(ctx.applicationContext, url, kind)
        }
    }

    private fun send(ctx: Context, url: String, kind: String) {
        val p = sp(ctx)
        val id = ensureId(ctx)
        val ver = UpdateChecker.currentVersion(ctx)
        val body = JSONObject()
            .put("v", 1)
            .put("id", id)
            .put("app", ver)
            .put("code", versionCode(ctx))
            .put("lang", language(ctx))
            .put("api", Build.VERSION.SDK_INT)
            .put("model", deviceModel(ctx))
            .put("kind", kind)
            .toString()

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                // 只有成功才推进时间与版本，失败下次启动会自然重试
                p.edit()
                    .putLong(K_LAST, System.currentTimeMillis())
                    .putString(K_VER, ver)
                    .putString(K_STAMP, stamp(ctx))
                    .putString(K_MODEL, deviceModel(ctx))
                    .apply()
            } else {
                Log.d(TAG, "report returned HTTP $code")
            }
        } catch (e: Exception) {
            Log.d(TAG, "report skipped: ${e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }
}
