package com.duolauncher.util

import android.content.Context
import android.net.Uri
import com.duolauncher.data.DuoState
import java.io.File
import java.io.FileOutputStream

/**
 * 369：duostatus 独立模块（LSPosed，scope=SystemUI）的启动器侧桥接。
 * 模块负责在 SystemUI 内隐藏原生次要图标并自绘 iOS / 三合一状态栏；
 * 启动器只通过它的 ContentProvider 探测安装状态、写入开关与风格。
 */
object DuoStatusModule {

    private const val AUTHORITY = "com.duolauncher.duostatus.settings"
    private val URI: Uri = Uri.parse("content://$AUTHORITY/state")

    /** 模块是否已安装（Provider 查询失败/未安装一律 false，静默） */
    fun isInstalled(ctx: Context): Boolean = runCatching {
        ctx.contentResolver.query(URI, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex("installed")
            c.moveToFirst() && i >= 0 && c.getInt(i) == 1
        } ?: false
    }.getOrDefault(false)

    /** 373/375/384：已装模块是否旧版——直接比 versionCode（缺列判定保留兜底） */
    fun isOutdated(ctx: Context): Boolean = runCatching {
        val inst = installedVersionCode(ctx)
        if (inst in 0 until bundledVersionCode(ctx)) return@runCatching true
        ctx.contentResolver.query(URI, null, null, null, null)?.use { c ->
            c.moveToFirst() &&
                    (c.getColumnIndex("hide_icons") < 0 || c.getColumnIndex("time_side") < 0 ||
                            c.getColumnIndex("antiburn") < 0)
        } ?: false
    }.getOrDefault(false)

    /** 模块栏风格选择（0=三合一 Duo 状态，1=iOS 原始）→ 模块 Provider 风格（0=iOS 横排，1=三合一胶囊） */
    private fun moduleStyle(barStyle: Int): Int = if (barStyle == 1) 0 else 1

    /** 375：把模块四项配置（应用内状态栏/隐藏系统图标/时间左右/风格）写入模块；未安装或写入失败静默返回 false */
    fun apply(
        ctx: Context,
        appBar: Boolean,
        hideIcons: Boolean,
        timeRight: Boolean,
        barStyle: Int,
        antiBurn: Boolean = DuoState.moduleAntiBurn,
        coverLock: Boolean = DuoState.moduleCoverLock,
        coverShade: Boolean = DuoState.moduleCoverShade,
        coverCC: Boolean = DuoState.moduleCoverCC
    ): Boolean = runCatching {
        val cv = android.content.ContentValues().apply {
            put("enabled", if (appBar) 1 else 0)
            put("hide_icons", if (hideIcons) 1 else 0)
            put("time_side", if (timeRight) 1 else 0)
            put("style", moduleStyle(barStyle))
            put("antiburn", if (antiBurn) 1 else 0)
            put("mark", DuoState.statusMark)
            put("mark_above", if (DuoState.markAbove) 1 else 0)
            put("home_fg", if (DuoState.homeForeground) 1 else 0)
            put("mark_bmp", DuoState.markCustomBmp)
            put("notif_mono", if (DuoState.notifMono) 1 else 0)
            put("cover_lock", if (coverLock) 1 else 0)
            put("cover_shade", if (coverShade) 1 else 0)
            put("cover_cc", if (coverCC) 1 else 0)
        }
        ctx.contentResolver.update(URI, cv, null, null) > 0
    }.getOrDefault(false)

    /** 534：桌面/应用内前台态推给模块（应用内接管栏时间贴右簇、桌面保持靠左） */
    fun pushHomeFg(ctx: Context, home: Boolean) = runCatching {
        val cv = android.content.ContentValues().apply { put("home_fg", if (home) 1 else 0) }
        ctx.contentResolver.update(URI, cv, null, null)
    }

    /** 按当前 DuoState 同步一次（启动/设置变更时调用） */
    fun sync(ctx: Context): Boolean = apply(
        ctx,
        DuoState.moduleAppBar,
        DuoState.moduleHideIcons,
        DuoState.moduleTimeRight,
        DuoState.moduleBarStyle
    )

    /** 释放内置模块 APK 到私有缓存并交给系统安装器 */
    fun installBundled(ctx: Context): Boolean = runCatching {
        ApkUpdater.install(ctx, extractBundled(ctx))
    }.getOrDefault(false)

    /** 378：释放内置模块 APK 到缓存（手动更新与静默自动更新共用） */
    private fun extractBundled(ctx: Context): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "duostatus.apk")
        ctx.assets.open("duostatus.apk").use { input ->
            FileOutputStream(out).use { o -> input.copyTo(o) }
        }
        return out
    }

    private const val PKG = "com.duolauncher.duostatus"

    /** 378：已装模块 versionCode；未安装 -1 */
    fun installedVersionCode(ctx: Context): Int = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(PKG, 0).versionCode
    }.getOrDefault(-1)

    /** 378：内置模块 APK 的 versionCode；465：内置包进程生命周期内不变，解析一次后内存缓存，
     *  避免每次回桌面（onResume 60s 节流）都重新释放 2.5MB asset 到磁盘再解析 manifest。 */
    private var bundledVcCache = -2
    fun bundledVersionCode(ctx: Context): Int {
        if (bundledVcCache >= -1) return bundledVcCache
        bundledVcCache = runCatching {
            val info = ctx.packageManager.getPackageArchiveInfo(extractBundled(ctx).absolutePath, 0)
            @Suppress("DEPRECATION")
            info?.versionCode ?: -1
        }.getOrDefault(-1)
        return bundledVcCache
    }

    fun rootAvailable(): Boolean = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
        p.waitFor() == 0 && p.inputStream.bufferedReader().readText().contains("uid=0")
    }.getOrDefault(false)

    /**
     * 378：模块静默自动更新——内置包比已装版本新且设备有 root 时，直接 pm install -r
     * 并重启 SystemUI 让新模块代码注入生效；无 root / 版本已新 / 未安装返回 false
     * （未安装走设置里的引导安装，无 root 走手动更新行）。
     */
    fun autoUpdateIfNeeded(ctx: Context): Boolean = runCatching {
        val inst = installedVersionCode(ctx)
        if (inst < 0) return@runCatching false
        val bun = bundledVersionCode(ctx)
        if (bun <= inst) return@runCatching false
        if (!rootAvailable()) return@runCatching false
        val out = extractBundled(ctx)
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "pm install -r " + out.absolutePath))
        val txt = p.inputStream.bufferedReader().readText()
        p.waitFor()
        // 397：以 pm  stdout 的 Success 为准；退出码与本进程 PackageManager 缓存都不可信
        // （缓存滞后时版本号复查会误判失败，导致装上了却不重启 SystemUI）
        var ok = txt.contains("Success")
        if (!ok) {
            Thread.sleep(2000)
            ok = installedVersionCode(ctx) == bun
        }
        if (!ok) return@runCatching false
        restartSystemUi()
        true
    }.getOrDefault(false)

    /** 372：root 重启 SystemUI（勾选 scope 后让 LSPosed hook 重新注入）；无 root 权限返回 false */
    fun restartSystemUi(): Boolean = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "killall com.android.systemui"))
        p.waitFor() == 0
    }.getOrDefault(false)
}
