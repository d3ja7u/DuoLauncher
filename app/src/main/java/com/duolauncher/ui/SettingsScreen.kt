package com.duolauncher.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.duolauncher.util.StatusMarks
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.duolauncher.R
import com.duolauncher.util.Lang
import com.duolauncher.data.*
import com.duolauncher.data.IconPacks
import com.duolauncher.service.DuoLockService
import com.duolauncher.service.DuoNotificationListener
import com.duolauncher.util.ApkUpdater
import com.duolauncher.util.BackupManager
import com.duolauncher.util.InstallStats
import com.duolauncher.util.LetterKeys
import com.duolauncher.util.ScreenOff
import com.duolauncher.util.SearchEngines
import com.duolauncher.util.ShortcutManager
import com.duolauncher.util.ShortcutActions
import com.duolauncher.util.SystemLetterShortcuts
import com.duolauncher.util.UpdateChecker
import com.duolauncher.util.WallpaperRotator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    nav: Nav,
    dark: Boolean,
    wallpaper: Bitmap?,
    initialSub: String? = null,
    onClose: () -> Unit
) {
    var sub by remember(initialSub) { mutableStateOf(initialSub) }
    // 主页滚动位置放在外层：切到「快捷键 / 侧边栏编辑」等独立子页再返回时仍能恢复
    val mainListState = rememberLazyListState()
    // 481：主页 tab 也放外层：从用户指南等子页返回时停留在进入前的 tab；重新打开设置仍固定外观
    val tabState = remember { mutableStateOf(0) }

    BackHandler(enabled = sub != null) { sub = null }
    Box(Modifier.fillMaxSize()) {
        // iOS 设置风：整页实心底色 + 不透明卡片，不再透壁纸
        Box(Modifier.fillMaxSize().background(if (dark) Color.Black else Color(0xFFF2F2F7)))
        // 平板 / 折叠屏展开 / 横屏这些大屏上，设置页不跟着拉成一条通栏：
        // 主体限宽 600dp 并水平居中，卡片和开关的视觉密度和手机上一致。
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .fillMaxHeight()
        ) {
            when (sub) {
                "sidebar" -> SidebarEditorScreen(dark, onBack = { sub = null })
                "gdockcustom" -> GdockCustomEditorScreen(dark, onBack = { sub = null })
                "cats" -> CategoryEditorScreen(dark, onBack = { sub = null })
                "hidden" -> HiddenEditorScreen(dark, onBack = { sub = null })
                "batch_add" -> BatchEditScreen(BatchMode.ADD, nav, dark, onBack = { sub = null })
                "batch_remove" -> BatchEditScreen(BatchMode.REMOVE, nav, dark, onBack = { sub = null })
                "shortcuts" -> ShortcutSettingsScreen(nav, dark, onBack = { sub = null })
                "guide" -> GuideScreen(dark, onBack = { sub = null })
                "donate" -> DonateScreen(nav, dark, onBack = { sub = null })
            "onboarding" -> OnboardingScreen(dark) { sub = null }
                else -> MainSettings(nav, dark, onClose, mainListState, tabState) { sub = it }
            }
        }
    }
}

/** 壁纸切换间隔的显示文案 */
// 436：把打赏收款码写进公共相册（固定文件名、覆盖旧图），供微信「扫一扫 → 相册」识别
private fun saveDonateQrToAlbum(ctx: Context) {
    runCatching {
        val resolver = ctx.contentResolver
        val collection = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        resolver.delete(collection, "_display_name = ?", arrayOf("duo_donate_qr.png"))
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "duo_donate_qr.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES)
        }
        val uri = resolver.insert(collection, values) ?: return
        val bmp = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.donate_qr)
        resolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }.onFailure { android.util.Log.w("DonateDbg", "save qr failed", it) }
}

private fun wpIntervalLabel(min: Int): String = when {
    min >= 1440 -> Lang.s(R.string.wp_every_day)
    min >= 60 -> Lang.s(R.string.wp_every_hours, min / 60)
    else -> Lang.s(R.string.wp_every_minutes, min)
}

/** LocalContext 可能包了几层 ContextWrapper，逐层找到 Activity 才能 recreate() */
private fun Context.asActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** 状态徽标读取蜂窝信号 / 逐张 SIM 信号所需的运行时权限 */
private fun phonePermissionGranted(ctx: Context): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(
        ctx, android.Manifest.permission.READ_PHONE_STATE
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

/** 跳到系统的应用权限页；少数 ROM 没有该页时回退到应用详情页 */
private fun openPhonePermissionSettings(ctx: Context) {
    val pkg = Uri.parse("package:" + ctx.packageName)
    val permissionPage = Intent("android.settings.APP_PERMISSION_SETTINGS")
        .setData(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val detailsPage = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching {
        if (permissionPage.resolveActivity(ctx.packageManager) != null) ctx.startActivity(permissionPage)
        else ctx.startActivity(detailsPage)
    }.onFailure { runCatching { ctx.startActivity(detailsPage) } }
}

/**
 * 设置首页的一个分类入口。
 *
 * id 同时是 [MainSettings] 里各 item 的过滤条件（`if (group == id)`），改 id 要同步改过滤。
 * [accent] / [icon] 是 iOS 设置那种彩色圆角方块图标：颜色只做识别，不承载状态。
 */
private class SettingsGroup(
    val id: String,
    val titleRes: Int,
    val descRes: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val accent: Color
)

/** 分类顺序即首页显示顺序：常用的在前 */
private val SETTINGS_GROUPS = listOf(
    SettingsGroup(
        "g_home", R.string.grp_home, R.string.grp_home_desc,
        Icons.Filled.GridView, Color(0xFF0A84FF)
    ),
    SettingsGroup(
        "g_sidebar", R.string.grp_sidebar, R.string.grp_sidebar_desc,
        Icons.Filled.ViewSidebar, Color(0xFF5E5CE6)
    ),
    SettingsGroup(
        "g_sb_mark", R.string.desk_sec_mark, R.string.status_mark_desc,
        Icons.Filled.Star, Color(0xFF64D2FF)
    ),
    SettingsGroup(
        "g_sb_mod", R.string.grp_sb_mod, R.string.grp_sb_mod_desc,
        Icons.Filled.Build, Color(0xFF30D158)
    ),
    SettingsGroup(
        "g_sb_sys", R.string.grp_sb_sys, R.string.grp_sb_sys_desc,
        Icons.Filled.Lock, Color(0xFFFF9F0A)
    ),
    SettingsGroup(
        "g_sb_desk", R.string.grp_sb_desk, R.string.grp_sb_desk_desc,
        Icons.Filled.SignalCellularAlt, Color(0xFF5AC8FA)
    ),
    SettingsGroup(
        "g_sb_env", R.string.grp_sb_env, R.string.grp_sb_env_desc,
        Icons.Filled.Memory, Color(0xFFBF5AF2)
    ),
    SettingsGroup(
        "g_island", R.string.grp_island, R.string.grp_island_desc,
        Icons.Filled.MusicNote, Color(0xFF5AC8FA)
    ),
    SettingsGroup(
        "g_gesture", R.string.grp_gesture, R.string.grp_gesture_desc,
        Icons.Filled.Gesture, Color(0xFFFF9F0A)
    ),
    // 按键设置单独提到一级菜单：字母键和系统快捷键是高频入口，藏在手势页里要多点一层
    SettingsGroup(
        "g_keys", R.string.shortcut_settings, R.string.shortcut_settings_desc,
        Icons.Filled.Keyboard, Color(0xFFAF52DE)
    ),
    SettingsGroup(
        "g_search", R.string.grp_search, R.string.grp_search_desc,
        Icons.Filled.Search, Color(0xFF8E8E93)
    ),
    SettingsGroup(
        "g_look", R.string.grp_look, R.string.grp_look_desc,
        Icons.Filled.Palette, Color(0xFFFF375F)
    ),
    SettingsGroup(
        "g_system", R.string.grp_system, R.string.grp_system_desc,
        Icons.Filled.SystemUpdate, Color(0xFF64D2FF)
    )
)

/** 分类前的彩色圆角图标（26dp 方块 + 白符号，边角弧度按 iOS 设置的比例） */
@Composable
private fun SettingsGroupIcon(group: SettingsGroup) {
    Box(
        Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(group.accent),
        contentAlignment = Alignment.Center
    ) {
        Icon(group.icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/** 「用法」一节：手势、按键与更新关于；其余归「个性化」 */
/** 467：设置主页底部的四个分类 tab——每个 tab 承载若干既有分组条目（id 对应 SETTINGS_GROUPS）。
 * 首页原「用法说明 / 个性化」两段式分区随之撤掉；用户指南 / 新手引导 / 赞助打赏三张固定卡并入「系统」tab。 */
private class SettingsTab(val titleRes: Int, val icon: ImageVector, val groups: List<String>)

/** 534：状态栏 Logo 设置（图标选择 + Logo 位置），直挂状态栏 tab 页顶部 */
@Composable
private fun StatusMarkSection(dark: Boolean) {
    // 534：Logo 选择与位置从「内容与Logo」拆出，独立「状态栏 Logo」分区
    SectionTitle(Lang.s(R.string.desk_sec_mark), dark)
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 6.dp)) {
            // 400：状态栏 Logo（405：桌面与应用内同时生效；应用内需模块）
            val markCtx = LocalContext.current
            var showMarkPicker by remember { mutableStateOf(false) }
            val markLabel = when {
                DuoState.statusMark == 0 -> Lang.s(R.string.mark_none)
                DuoState.statusMark in 1..33 -> StatusMarks.names[DuoState.statusMark - 1]
                else -> Lang.s(R.string.mark_custom)
            }
            val pickMarkImg = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri != null) runCatching {
                    markCtx.contentResolver.openInputStream(uri)?.use { ins ->
                        val src = BitmapFactory.decodeStream(ins)
                        if (src != null) {
                            val bmp = android.graphics.Bitmap.createScaledBitmap(src, 96, 96, true)
                            val bos = ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, bos)
                            DuoState.markCustomBmp = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                            DuoState.statusMark = 34
                            DuoState.save()
                            Thread { com.duolauncher.util.DuoStatusModule.apply(markCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                        }
                    }
                }
            }
            SettingRow(Lang.s(R.string.status_mark), Lang.s(R.string.status_mark_desc), dark,
                trailing = {
                    Text(
                        markLabel,
                        fontSize = 13.sp,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(glassBlue)
                            .clickable { showMarkPicker = true }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                })
            if (showMarkPicker) {
                DuoDialog(Lang.s(R.string.status_mark), dark, level = 0.9f, opaque = true,
                    onDismiss = { showMarkPicker = false }) {
                    LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                modifier = Modifier.fillMaxWidth().height(400.dp),
                                contentPadding = PaddingValues(4.dp)
                            ) {
                                item(key = "none") {
                                    MarkTile(Lang.s(R.string.mark_none), null, DuoState.statusMark == 0, dark) {
                                        DuoState.statusMark = 0; DuoState.save(); showMarkPicker = false
                                        Thread { com.duolauncher.util.DuoStatusModule.apply(markCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                                    }
                                }
                                itemsIndexed(StatusMarks.resIds.toList(), key = { i, _ -> "mark_$i" }) { i, res ->
                                    MarkTile(StatusMarks.names[i], painterResource(res), DuoState.statusMark == i + 1, dark) {
                                        DuoState.statusMark = i + 1; DuoState.save(); showMarkPicker = false
                                        Thread { com.duolauncher.util.DuoStatusModule.apply(markCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                                    }
                                }
                                item(key = "custom") {
                                    MarkTile(Lang.s(R.string.mark_custom), null, DuoState.statusMark == 34, dark, isUpload = true) {
                                        pickMarkImg.launch("image/*")
                                    }
                                }
                    }
                }
            }
            // 430：Logo 位置——叠时间上方（双排）/ 时间左边，三条接管栏统一
            SettingToggle(Lang.s(R.string.mark_above), Lang.s(R.string.mark_above_desc),
                DuoState.markAbove, dark, divider = false) {
                DuoState.markAbove = it; DuoState.save()
                Thread { com.duolauncher.util.DuoStatusModule.apply(markCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
            }
        }
    }
}

private val SETTINGS_TABS = listOf(
    SettingsTab(R.string.settings_tab_look, Icons.Filled.Palette, listOf("g_home", "g_sidebar", "g_look")),
    SettingsTab(R.string.settings_tab_status, Icons.Filled.SignalCellularAlt, listOf("g_sb_mark", "g_sb_mod", "g_sb_sys", "g_sb_desk", "g_sb_env")),
    SettingsTab(R.string.settings_tab_interact, Icons.Filled.TouchApp, listOf("g_island", "g_gesture", "g_keys", "g_search")),
    SettingsTab(R.string.settings_tab_system, Icons.Filled.SystemUpdate, listOf("g_system")),
)

/** 468：分组内容直接平铺在 tab 页里、不再点入口卡进子页的 tab：状态栏、系统 */
private val INLINE_TAB_GROUP = mapOf(1 to "g_status", 3 to "g_system")

/** 设置主页头部：应用图标 + 名称 + 副标题，仿参考设置页的头部排布 */
@Composable
private fun SettingsHeader(dark: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val appIcon = remember { runCatching { ctx.packageManager.getApplicationIcon(ctx.packageName) }.getOrNull() }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (appIcon != null) {
            Image(
                rememberDrawablePainter(appIcon), null,
                Modifier.size(42.dp).clip(RoundedCornerShape(10.dp))
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("DuoLauncher", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = glassTextColor(dark))
            Text(Lang.s(R.string.settings_header_sub), fontSize = 12.sp, color = glassSubTextColor(dark))
        }
    }
}

/** 设置搜索框：胶囊玻璃底，输入即过滤分组标题与说明 */
@Composable
private fun SettingsSearchField(
    query: String,
    onQuery: (String) -> Unit,
    dark: Boolean,
    hint: String = Lang.s(R.string.settings_search_hint)
) {
    val fg = glassTextColor(dark)
    val sub = glassSubTextColor(dark)
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(23.dp))
            .background(fg.copy(alpha = if (dark) 0.08f else 0.06f))
            .border(
                0.5.dp,
                if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f),
                RoundedCornerShape(23.dp)
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Search, null, tint = sub, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(hint, fontSize = 14.sp, color = sub)
            }
            BasicTextField(
                query, onQuery,
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = fg),
                cursorBrush = SolidColor(fg),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Filled.Close, null, tint = sub,
                modifier = Modifier.size(20.dp).clickable { onQuery("") }
            )
        }
    }
}

/**
 * iOS 设置风不透明卡片：实心底色 + 小圆角，无玻璃渐变/描边/高光。
 * 参数签名与 GlassCard 对齐，设置页内调用点可整体替换；radius/level/fill 保留仅为兼容调用点。
 */
@Composable
fun SettingsCard(
    modifier: Modifier = Modifier,
    radius: Dp = 28.dp,
    level: Float = 0.55f,
    dark: Boolean = false,
    fill: Float = 1f,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier
            // iOS 分组卡的弧度比系统默认更圆：16dp 贴近参考图观感（原 12dp 偏方正）
            .clip(RoundedCornerShape(16.dp))
            .background(if (dark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF))
    ) { content() }
}

/** iOS 设置风顶栏：圆形返回钮 + 大标题，底板透明（页面已是实心底色） */
@Composable
private fun SettingsTopBar(title: String, dark: Boolean, onBack: () -> Unit) {
    // 474：返回钮统一回标题左侧（用户最终确认）：磨砂玻璃圆钮+三角箭头
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
            .clickable(onClick = onBack),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsGlassBackButton(dark, onBack)
        Spacer(Modifier.width(10.dp))
        Text(
            title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            color = if (dark) Color.White else Color.Black
        )
    }
}

/** 471：磨砂玻璃圆形返回钮（统一放在标题右侧）：与液态玻璃底栏同族，半透明底+细描边+三角箭头 */
@Composable
private fun SettingsGlassBackButton(dark: Boolean, onBack: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier.size(34.dp).clip(shape)
            .background(if (dark) Color(0x993A3A3C) else Color(0xB3F2F2F7))
            .border(
                width = 1.dp,
                color = if (dark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.9f),
                shape = shape
            )
            .clickable(onClick = onBack),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Filled.ArrowBack, Lang.s(R.string.back),
            tint = if (dark) Color.White else Color.Black,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** 分类入口卡片：接收筛选后的分组，供主页「个性化 / 用法」两节复用 */
@Composable
private fun SettingsGroupCard(groups: List<SettingsGroup>, dark: Boolean, onPick: (String) -> Unit) {
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 4.dp)) {
            groups.forEachIndexed { i, g ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(g.id) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsGroupIcon(g)
                    Spacer(Modifier.width(12.dp))
                    // 参考图是「标题 + 小字说明」左对齐叠放，不再把说明顶到右侧
                    Column(Modifier.weight(1f)) {
                        Text(Lang.s(g.titleRes), fontSize = 15.sp, color = glassTextColor(dark))
                        Text(
                            Lang.s(g.descRes),
                            fontSize = 11.sp,
                            color = glassSubTextColor(dark),
                            // 说明允许折到两行：栏目说明越来越长，限死一行会被截成「……」
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark))
                }
                if (i != groups.lastIndex) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 52.dp)
                            .height(0.5.dp)
                            .background(
                                if (dark) Color.White.copy(alpha = 0.075f)
                                else Color.Black.copy(alpha = 0.08f)
                            )
                    )
                }
            }
        }
    }
}

/** 467：设置主页底部的液态玻璃 tab 条，样式参考 iOS（App Store / 电话）的液态玻璃底栏：
 * 整条是全圆角胶囊磨砂底 + 一道缓慢扫过的斜向高光；选中项是一枚深色胶囊，图标与文字用强调色；
 * 未选中项是浅色图标 + 文字。不做每帧实时 blur（代价太高），用半透明底色 + 渐变高光模拟玻璃质感。 */
@Composable
private fun SettingsGlassTabBar(dark: Boolean, selected: Int, onSelect: (Int) -> Unit) {
    val sweep = remember { Animatable(0f) }
    // 487：扫光从无限循环改为切 tab/首现时单次扫过，设置开着期间不再持续跑 GPU
    LaunchedEffect(selected) {
        sweep.snapTo(0f)
        sweep.animateTo(1f, tween(durationMillis = 1600, easing = LinearEasing))
    }
    val barShape = RoundedCornerShape(50)
    // 未选中项颜色：深色底上用近白，浅色底上用系统灰，跟 iOS 底栏一致
    val idleColor = if (dark) Color.White.copy(alpha = 0.92f) else Color(0xFF6E6E73)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, bottom = 12.dp)
                .clip(barShape)
                .background(if (dark) Color(0x993A3A3C) else Color(0xB3F2F2F7))
                .border(
                    width = 1.dp,
                    color = if (dark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.9f),
                    shape = barShape
                )
                .drawWithContent {
                    drawContent()
                    // 高光带从左到右循环扫过，给玻璃一条「在流动」的高光
                    val w = size.width
                    val x = w * (-0.4f + sweep.value * 1.8f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = if (dark) 0.08f else 0.5f),
                                Color.Transparent
                            ),
                            start = Offset(x - w * 0.3f, 0f),
                            end = Offset(x + w * 0.3f, size.height)
                        )
                    )
                }
        ) {
            Row(Modifier.fillMaxWidth().padding(6.dp)) {
                SETTINGS_TABS.forEachIndexed { i, t ->
                    val sel = i == selected
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            // 选中胶囊：深色底上更深（近黑），浅色底上是白色浮起的一枚
                            .background(
                                if (sel) (if (dark) Color(0xE6111113) else Color(0xFAFFFFFF))
                                else Color.Transparent
                            )
                            .clickable { onSelect(i) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                t.icon, null,
                                tint = if (sel) glassBlue else idleColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                Lang.s(t.titleRes),
                                fontSize = 10.sp,
                                maxLines = 1,
                                color = if (sel) glassBlue else idleColor
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainSettings(nav: Nav, dark: Boolean, onClose: () -> Unit, mainListState: LazyListState, tabState: MutableState<Int>, open: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ver = remember { UpdateChecker.currentVersion(ctx) }

    /**
     * 二级菜单：null = 分类入口页，否则为某一组的设置子页。
     *
     * 设置项已经有十几组，一页铺下来要滑好久；这里只把「分组」搬到首页，
     * 各组的内容仍是原来那些 item（用 if (effGroup == "g_xxx") 圈起来），
     * 所以状态、弹窗、权限回调全都留在同一作用域里，不存在子页拿不到状态的问题。
     */
    var group by remember { mutableStateOf<String?>(null) }
    // 二级页面用独立滚动状态：进入任何分组都从顶部开始，返回主页时主页仍停在原位置。
    val subListState = remember(group) { LazyListState() }
    /** 主页搜索词：只过滤分组标题与说明，进入子页后原样保留，返回还能接着点 */
    var searchText by remember { mutableStateOf("") }
    /** 477/481：打开设置固定首 tab（状态建在外层，重开设置即归零）；从子页返回时回到进入前的 tab */
    var tab by tabState
    val switchTab: (Int) -> Unit = { t ->
        tab = t
        DuoState.settingsTab = t
        DuoState.save()
    }
    // 子页里按返回先退回入口页；入口页的返回交给外层的 SettingsScreen（关闭设置）
    BackHandler(enabled = group != null) { group = null }
    /** 「重置所有设置」的二次确认弹窗 */
    var askReset by remember { mutableStateOf(false) }
    /** 434：赞助打赏改为全屏子页面 DonateScreen（入口见 MainSettings，点开走 sub="donate"） */
    // 打开音乐胶囊开关时若缺无障碍 / 通知使用权，弹窗引导逐项去系统授权页
    var islandPermMissing by remember { mutableStateOf(emptyList<String>()) }

    // 电话权限状态：从系统权限页返回时的刷新挂在下面已有的 onResume 观察者上
    var phoneGranted by remember { mutableStateOf(phonePermissionGranted(ctx)) }

    // 壁纸自动切换：图片导入后复制到私有目录，这里只记录数量用于设置页回显
    var wpCount by remember { mutableStateOf(WallpaperRotator.count(ctx)) }
    var showWpInterval by remember { mutableStateOf(false) }
    // 系统相册选择器（Android 13+ 原生照片选择器，旧版自动回退文件选择器），可多选
    val pickWallpapers = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val n = WallpaperRotator.importUris(ctx, uris)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                wpCount = WallpaperRotator.count(ctx)
                nav.toast(Lang.s(R.string.wp_toast_added, n))
            }
        }
    }

    var pickIconPack by remember { mutableStateOf(false) }
    var pickUpdateSource by remember { mutableStateOf(false) }
    var pickUpdateInterval by remember { mutableStateOf(false) }
    var showLangPicker by remember { mutableStateOf(false) }
    // 480：无障碍「受限制的设置」解除说明弹窗
    var showRestrictedHelp by remember { mutableStateOf(false) }
    var langChoice by remember { mutableStateOf(Lang.get(ctx)) }
    var statsIdPreview by remember { mutableStateOf(InstallStats.anonymousId(ctx)?.take(8) ?: "") }
    var checking by remember { mutableStateOf(false) }
    var showUpdateResult by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }
    /** 待确认的备份：先弹摘要让用户核对，避免误选文件直接覆盖当前配置 */
    var pendingImport by remember { mutableStateOf<BackupManager.Info?>(null) }

    /** 在线更新：下载状态、当前任务、等待安装授权时暂存的 Release */
    var dlState by remember { mutableStateOf<ApkUpdater.State>(ApkUpdater.State.Idle) }
    var dlJob by remember { mutableStateOf<Job?>(null) }
    var pendingRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }

    // 备份走系统文件选择器（SAF），不需要任何存储权限，文件由用户自己决定放哪
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupManager.MIME)
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = BackupManager.writeTo(ctx, uri, BackupManager.buildJson(ctx, ver))
        nav.toast(if (ok) Lang.s(R.string.backup_export_ok) else Lang.s(R.string.backup_export_fail))
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val info = BackupManager.readFrom(ctx, uri)?.let { BackupManager.inspect(it) }
        if (info == null) nav.toast(Lang.s(R.string.backup_invalid))
        else pendingImport = info
    }

    /** silent=true 只更新设置行上的提示，不弹窗打扰 */
    fun doCheck(silent: Boolean) {
        if (checking) return
        checking = true
        scope.launch {
            val r = UpdateChecker.fetch(UpdateChecker.urlFor(DuoState.updateSource), ver)
            checking = false
            r.onSuccess { info ->
                DuoState.lastSeenVersion = info.version
                DuoState.lastUpdateCheck = System.currentTimeMillis()
                DuoState.save()
                if (!silent) {
                    dlState = ApkUpdater.State.Idle
                    updateInfo = info
                    updateError = null
                    showUpdateResult = true
                }
            }.onFailure { e ->
                if (!silent) {
                    dlState = ApkUpdater.State.Idle
                    updateInfo = null
                    updateError = e.message ?: Lang.s(R.string.update_check_failed)
                    showUpdateResult = true
                }
            }
        }
    }

    /** 开始下载；若还没拿到「安装未知来源应用」授权，先跳系统设置，回来自动继续 */
    fun startDownload(rel: UpdateChecker.ReleaseInfo) {
        if (rel.apkUrl.isBlank()) {
            UpdateChecker.openInBrowser(
                ctx,
                rel.pageUrl.ifBlank {
                    if (DuoState.updateSource == UpdateChecker.SOURCE_GITHUB) UpdateChecker.GITHUB_PROJECT
                    else UpdateChecker.GITEE_PROJECT
                }
            )
            return
        }
        if (!ApkUpdater.canInstall(ctx)) {
            pendingRelease = rel
            runCatching { ctx.startActivity(ApkUpdater.permissionIntent(ctx)) }
                .onFailure {
                    dlState = ApkUpdater.State.Failed(Lang.s(R.string.err_install_permission))
                }
            return
        }
        pendingRelease = null
        dlJob?.cancel()
        dlState = ApkUpdater.State.Downloading(0L, rel.apkSize)
        dlJob = scope.launch {
            val r = ApkUpdater.download(ctx, rel.apkUrl, rel.apkName, rel.apkSize) { done, total ->
                dlState = ApkUpdater.State.Downloading(done, total)
            }
            r.onSuccess { file ->
                dlState = ApkUpdater.State.Idle
                if (ApkUpdater.install(ctx, file)) showUpdateResult = false
                else dlState = ApkUpdater.State.Failed(Lang.s(R.string.err_install_start))
            }.onFailure { e ->
                if (e is CancellationException) return@launch
                dlState = ApkUpdater.State.Failed(
                    e.message ?: Lang.s(R.string.update_download_failed)
                )
            }
        }
    }

    fun cancelDownload() {
        dlJob?.cancel()
        dlJob = null
        dlState = ApkUpdater.State.Idle
    }

    // 进设置页时如果距上次超过设定间隔，再静默补查一次（回到桌面时也会查）
    LaunchedEffect(Unit) {
        if (DuoState.autoCheckUpdate &&
            System.currentTimeMillis() - DuoState.lastUpdateCheck >
            UpdateChecker.intervalMillis(DuoState.updateIntervalHours)
        ) {
            doCheck(silent = true)
        }
    }
    // 无障碍服务状态：必须区分「系统设置里已开启」和「服务真的连上了」。
    // 应用被覆盖安装后进程被杀，系统会把服务记成 Crashed services 且不再自动重连，
    // 此时设置页仍显示「已开启」，只认前者就会给出无解提示（旧版「正在启动」）。
    var accEnabled by remember { mutableStateOf(ScreenOff.isEnabled(ctx)) }
    var accReady by remember { mutableStateOf(ScreenOff.isReady()) }
    // 「已开启但没连上」要持续几秒才算真异常：系统重绑是异步的，刚进这一页时
    // 往往还在连接途中，直接报「未连接」会让人以为坏了、跑去关开一遍（越折腾越乱）。
    var accBroken by remember { mutableStateOf(false) }
    // 通知使用权状态，同样需要在从系统页返回时刷新
    var badgeAccess by remember { mutableStateOf(DuoNotificationListener.hasAccess(ctx)) }
    // 有些 ROM 会在后台自行回收第三方无障碍服务，用户并没有再进过系统设置页，
    // 只靠 ON_RESUME 采样会一直停在「已开启」。监听系统「已启用服务列表」的变化，
    // 服务被关掉 / 重新连上时立刻刷新文案，避免出现「开过又变成没开」的错觉。
    DisposableEffect(ctx) {
        val uri = android.provider.Settings.Secure.getUriFor(
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        val obs = object : android.database.ContentObserver(
            android.os.Handler(android.os.Looper.getMainLooper())
        ) {
            override fun onChange(selfChange: Boolean) {
                accEnabled = ScreenOff.isEnabled(ctx)
                accReady = ScreenOff.isReady()
            }
        }
        runCatching { ctx.contentResolver.registerContentObserver(uri, false, obs) }
        onDispose { runCatching { ctx.contentResolver.unregisterContentObserver(obs) } }
    }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    // 页面是否在前台（RESUMED）：退到后台就停掉下面的轮询，别为看不见的界面耗电
    var screenResumed by remember {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    screenResumed = true
                    phoneGranted = phonePermissionGranted(ctx)
                    accEnabled = ScreenOff.isEnabled(ctx)
                    accReady = ScreenOff.isReady()
                    badgeAccess = DuoNotificationListener.hasAccess(ctx)
                    // 从「安装未知来源应用」设置页返回：授权通过就接着下载
                    val waiting = pendingRelease
                    if (waiting != null) {
                        pendingRelease = null
                        if (ApkUpdater.canInstall(ctx)) startDownload(waiting)
                        else dlState = ApkUpdater.State.Failed(Lang.s(R.string.err_install_permission))
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> screenResumed = false
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 服务绑定是异步的：用户拨完开关回到这里时可能还没连上，也可能几秒后才连上。
    // 前台期间轻量轮询（只是读一个静态字段，几乎无开销），文案随之自动纠正。
    LaunchedEffect(screenResumed) {
        if (!screenResumed) return@LaunchedEffect
        while (true) {
            accReady = ScreenOff.isReady()
            accEnabled = ScreenOff.isEnabled(ctx)
            // 记下「确实连上过」，之后万一被系统收权，文案才能说清是被关掉了
            if (accReady && (!DuoState.sleepGrantedOnce || DuoState.sleepRevokedNotified)) {
                DuoState.sleepGrantedOnce = true
                DuoState.sleepRevokedNotified = false
                DuoState.save()
            }
            kotlinx.coroutines.delay(1_500L)
        }
    }
    // 连续 4 秒都是「开着却没连上」才判定为掉线：给系统留出重绑时间。
    // 判定成立后再复核一次，避免延迟期间状态已经恢复却仍显示异常。
    LaunchedEffect(accEnabled, accReady, screenResumed) {
        if (!screenResumed || accReady || !accEnabled) {
            accBroken = false
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(4_000L)
        accBroken = !ScreenOff.isReady() && ScreenOff.isEnabled(ctx)
    }
    val packs = remember { IconPacks.listPacks(ctx) }
    // 468：内联 tab（状态栏 / 系统）在主页直接渲染对应分组的条目；真子页仍用 group
    val effGroup = group ?: INLINE_TAB_GROUP[tab]
    // 467：列表外包一层 Box，方便在主页底部叠放液态玻璃 tab 条
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = if (group == null) mainListState else subListState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Spacer(Modifier.height((DuoState.cutoutPadding.coerceAtLeast(56)).dp))
            val cur = group
            if (cur == null) {
                Column(Modifier.fillMaxWidth()) {
                    SettingsHeader(dark, onClose)
                    Spacer(Modifier.height(14.dp))
                    SettingsSearchField(searchText, { searchText = it }, dark)
                    val q = searchText.trim()
                    // 467：分组条目收进底部四个分类 tab。不搜索时只渲染当前 tab 的条目；
                    // 搜索时跨全部分类平铺结果，点击直接跳进对应 tab 的子页。
                    val openGroup: (String) -> Unit = { id ->
                        val t = SETTINGS_TABS.indexOfFirst { id in it.groups }
                        if (t >= 0) switchTab(t)
                        when {
                            // 内联组（状态栏 / 系统）：切到对应 tab 就直接可见，不用再进子页
                            INLINE_TAB_GROUP.containsValue(id) -> Unit
                            // 按键设置没有分类页，直接进独立子页（返回仍回到设置主页）
                            id == "g_keys" -> open("shortcuts")
                            else -> group = id
                        }
                    }
                    // 按键设置：有 Agui 系统快捷键的机型，或有实体键盘的机型（Q25 / 雷火 M1 这类）
                    val all = SETTINGS_GROUPS.filter {
                        it.id != "g_keys" ||
                            ShortcutManager.hasSystemSupport(ctx) || ShortcutManager.hasHardKeyboard(ctx)
                    }
                    val visible = if (q.isEmpty()) {
                        // 内联 tab（状态栏 / 系统）的条目直接平铺在下面，不进入口卡
                        SETTINGS_TABS[tab].groups
                            .filter { it != INLINE_TAB_GROUP[tab] }
                            .mapNotNull { id -> all.firstOrNull { it.id == id } }
                    } else {
                        all.filter { g ->
                            Lang.s(g.titleRes).contains(q, true) || Lang.s(g.descRes).contains(q, true)
                        }
                    }
                    if (visible.isEmpty() && q.isNotEmpty()) {
                        Text(
                            Lang.s(R.string.settings_search_empty),
                            fontSize = 13.sp,
                            color = glassSubTextColor(dark),
                            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    } else if (visible.isNotEmpty()) {
                        Spacer(Modifier.height(20.dp))
                        SettingsGroupCard(visible, dark) { openGroup(it) }
                    }
                }
            } else {
                // 470：顶部大标题位置 = 三角返回钮（iPhone 式磨砂玻璃圆钮）+ 本级名称（即上一级入口名，字色同大标题）；
                // 底部四个 tab 常保显示
                val def = SETTINGS_GROUPS.firstOrNull { it.id == cur }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                        .clickable { group = null },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsGlassBackButton(dark) { group = null }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        // 478：g_system 子页的上级入口是「更多设置」，与组名不一致，按入口名显示
                        if (cur == "g_system") Lang.s(R.string.sys_more)
                        else if (def != null) Lang.s(def.titleRes) else Lang.s(R.string.settings_title),
                        fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                        color = if (dark) Color.White else Color.Black,
                        maxLines = 1
                    )
                }
            }
        }
        if (effGroup == "g_island") {
            item {
                SectionTitle(Lang.s(R.string.grp_island), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        // 只剩一个总开关：胶囊的内容已经收敛成只有「音乐胶囊」一种，
                        // 原来「启用灵动胶囊」+「显示内容」两层开关合并成这一个。
                        SettingToggle(Lang.s(R.string.island_t_music), Lang.s(R.string.island_music_capsule_desc),
                            DuoState.islandEnabled, dark) {
                            DuoState.islandEnabled = it
                            DuoState.save()
                            com.duolauncher.overlay.IslandOverlay.refresh()
                            com.duolauncher.overlay.IslandTriggers.recompute()
                            // 开着却没授权：胶囊挂不上 / 拿不到歌名，直接把缺的权限列出来引导去开。
                            // 关掉开关时不用提示；权限状态在 ON_RESUME 里会从系统读回。
                            if (it) {
                                val missing = mutableListOf<String>().apply {
                                    if (!ScreenOff.isEnabled(ctx)) add("accessibility")
                                    if (!DuoNotificationListener.hasAccess(ctx)) add("notification")
                                }
                                islandPermMissing = missing
                            }
                        }
                        // 真实窗口状态：不显示时先看这一行，能直接分清「没挂窗」还是「没内容」
                        var isleStat by remember { mutableStateOf("") }
                        // 只在前台轮询：退到后台就没必要为这行诊断文字继续耗电
                        LaunchedEffect(screenResumed) {
                            if (!screenResumed) return@LaunchedEffect
                            while (true) {
                                isleStat = com.duolauncher.overlay.IslandOverlay.statusText()
                                kotlinx.coroutines.delay(2_000L)
                            }
                        }
                        if (isleStat.isNotEmpty()) {
                            Text(
                                isleStat,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 8.dp)
                            )
                        }
                        // 窗口没挂上就是无障碍服务没连上（覆盖安装后系统不会自动重连），给一个直达入口
                        if (DuoState.islandEnabled && !com.duolauncher.overlay.IslandOverlay.isAttached()) {
                            val fixCtx = LocalContext.current
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    Lang.s(R.string.island_need_service),
                                    fontSize = 11.sp, color = Color(0xFFFFB454), modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { ScreenOff.openServiceSettings(fixCtx) }) {
                                    Text(Lang.s(R.string.letter_keys_open_service), fontSize = 12.sp)
                                }
                            }
                        }
                        // 手势四项在「设置 → 手势 → 音乐胶囊手势」里，这里不再重复
                        SectionTitle(Lang.s(R.string.island_look_title), dark)
                        SettingSliderRow(Lang.s(R.string.island_top), "${DuoState.islandTopDp.toInt()} dp",
                            DuoState.islandTopDp, 0f..120f, dark) {
                            DuoState.islandTopDp = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingSliderRow(Lang.s(R.string.island_side_pad), "${DuoState.islandSidePadDp.toInt()} dp",
                            DuoState.islandSidePadDp, 0f..40f, dark) {
                            DuoState.islandSidePadDp = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        // 0 = 跟随屏幕圆角：弹窗弧度跟屏幕边缘一致最顺眼，想自己调再往右拉
                        SettingSliderRow(
                            Lang.s(R.string.island_card_radius),
                            if (DuoState.islandCardRadiusDp < 0.5f) Lang.s(R.string.island_card_radius_auto)
                            else "${DuoState.islandCardRadiusDp.toInt()} dp",
                            DuoState.islandCardRadiusDp, 0f..48f, dark
                        ) {
                            DuoState.islandCardRadiusDp = if (it < 0.5f) 0f else it
                            DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingSliderRow(Lang.s(R.string.island_width), "${DuoState.islandWidthDp.toInt()} dp",
                            DuoState.islandWidthDp, 80f..280f, dark) {
                            DuoState.islandWidthDp = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingSliderRow(Lang.s(R.string.island_height), "${DuoState.islandHeightDp.toInt()} dp",
                            DuoState.islandHeightDp, 24f..72f, dark) {
                            DuoState.islandHeightDp = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingSliderRow(Lang.s(R.string.island_radius), "${DuoState.islandRadiusDp.toInt()} dp",
                            DuoState.islandRadiusDp, 4f..36f, dark) {
                            DuoState.islandRadiusDp = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingRow(Lang.s(R.string.island_color), Lang.s(R.string.island_color_desc), dark,
                            trailing = {
                                Row {
                                    listOf(0 to Lang.s(R.string.island_black), 1 to Lang.s(R.string.island_gray), 2 to Lang.s(R.string.island_white)).forEach { (v, label) ->
                                        val on = DuoState.islandTheme == v
                                        Text(
                                            label, fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable {
                                                    DuoState.islandTheme = v; DuoState.save()
                                                    com.duolauncher.overlay.IslandOverlay.refresh()
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        SettingSliderRow(Lang.s(R.string.island_alpha), "${(DuoState.islandAlpha * 100).toInt()}%",
                            DuoState.islandAlpha, 0.15f..1f, dark) {
                            DuoState.islandAlpha = it; DuoState.save(); com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        SettingToggle(Lang.s(R.string.island_show_title), Lang.s(R.string.island_show_title_desc),
                            DuoState.islandShowTitle, dark) {
                            DuoState.islandShowTitle = it; DuoState.save()
                            com.duolauncher.overlay.IslandOverlay.refresh()
                        }
                        // 胶囊读歌名要的通知使用权：跟胶囊开关放同一页，不再藏在外观里
                        SettingRow(
                            Lang.s(R.string.notif_access),
                            if (DuoNotificationListener.hasAccess(ctx)) Lang.s(R.string.notif_access_on) else Lang.s(R.string.notif_access_off),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            divider = false,
                            onClick = { DuoNotificationListener.openSettings(ctx) }
                        )
                    }
                }
                Text(
                    Lang.s(R.string.now_playing_note),
                    fontSize = 11.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                )
            }
        }
        if (effGroup == "g_sidebar") {
            item {
                SectionTitle(Lang.s(R.string.sec_sidebar), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.show_sidebar),
                            Lang.s(R.string.show_sidebar_desc),
                            DuoState.showSidebar, dark
                        ) { DuoState.showSidebar = it; DuoState.save() }
                        // 位置三选一：左 / 右（纵向通道）+ 新增的底部（横向程序坞）
                        SettingRow(Lang.s(R.string.sidebar_position),
                            when {
                                DuoState.sidebarBottom -> Lang.s(R.string.sidebar_pos_bottom)
                                DuoState.sidebarLeft -> Lang.s(R.string.sidebar_pos_left_long)
                                else -> Lang.s(R.string.sidebar_pos_right)
                            }, dark,
                            trailing = {
                                Row {
                                    listOf(
                                        Triple(Lang.s(R.string.left_short), DuoState.sidebarLeft && !DuoState.sidebarBottom) {
                                            DuoState.sidebarLeft = true; DuoState.sidebarBottom = false
                                        },
                                        Triple(Lang.s(R.string.right_short), !DuoState.sidebarLeft && !DuoState.sidebarBottom) {
                                            DuoState.sidebarLeft = false; DuoState.sidebarBottom = false
                                        },
                                        Triple(Lang.s(R.string.bottom_short), DuoState.sidebarBottom) {
                                            DuoState.sidebarBottom = true
                                        }
                                    ).forEach { (label, on, apply) ->
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { apply(); DuoState.save() }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        SettingRow(Lang.s(R.string.edit_sidebar), Lang.s(R.string.sidebar_edit_desc), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { open("sidebar") })
                        SettingSliderRow(Lang.s(R.string.home_icon_size), "${"%.1f".format(DuoState.iconScale)}×", DuoState.iconScale,
                            0.7f..1.4f, dark) { DuoState.iconScale = it; DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.sidebar_icon_size), "${"%.1f".format(DuoState.sidebarIconScale)}×", DuoState.sidebarIconScale,
                            0.6f..1.1f, dark) { DuoState.sidebarIconScale = it; DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.sidebar_glass), "${"%.1f".format(DuoState.sidebarGlass)}×", DuoState.sidebarGlass,
                            0.4f..2.4f, dark) { DuoState.sidebarGlass = it; DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.sidebar_gap), "${DuoState.sidebarGapDp.toInt()} dp", DuoState.sidebarGapDp,
                            0f..40f, dark) { DuoState.sidebarGapDp = it; DuoState.save() }
                        // 垂直对齐只作用于左/右纵向通道；底部程序坞横向铺开，该选项不适用故隐藏
                        if (!DuoState.sidebarBottom) {
                        SettingRow(Lang.s(R.string.sidebar_align), Lang.s(R.string.sidebar_align), dark)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            SegmentedChips(
                                options = listOf(
                                    "center" to Lang.s(R.string.sidebar_align_center),
                                    "bottom" to Lang.s(R.string.sidebar_align_bottom)
                                ),
                                selected = DuoState.sidebarAlign,
                                dark = dark
                            ) { DuoState.sidebarAlign = it; DuoState.save() }
                        }
                        }
                    }
                }
            }
        }
        if (effGroup == "g_sidebar") {
            item {
                SectionTitle(Lang.s(R.string.sec_gdock), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.gdock_master),
                            Lang.s(R.string.gdock_master_desc),
                            DuoState.gdockEnabled, dark
                        ) {
                            DuoState.gdockEnabled = it
                            DuoState.save()
                            com.duolauncher.overlay.GlobalDockOverlay.refresh()
                        }
                        // 窗口没挂上 = 无障碍服务没连上（或还没开），给一个直达服务设置的入口
                        if (DuoState.gdockEnabled && !com.duolauncher.overlay.GlobalDockOverlay.isAttached()) {
                            val fixCtx = LocalContext.current
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    Lang.s(R.string.gdock_need_service),
                                    fontSize = 11.sp, color = Color(0xFFFFB454), modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { ScreenOff.openServiceSettings(fixCtx) }) {
                                    Text(Lang.s(R.string.letter_keys_open_service), fontSize = 12.sp)
                                }
                            }
                        }
                        SettingRow(Lang.s(R.string.gdock_edge),
                            when (DuoState.gdockEdge) {
                                "left" -> Lang.s(R.string.left_short)
                                else -> Lang.s(R.string.right_short)
                            }, dark,
                            trailing = {
                                SegmentedChips(
                                    options = listOf(
                                        "left" to Lang.s(R.string.left_short),
                                        "right" to Lang.s(R.string.right_short)
                                    ),
                                    selected = DuoState.gdockEdge,
                                    dark = dark
                                ) { v ->
                                    DuoState.gdockEdge = v
                                    DuoState.save()
                                    com.duolauncher.overlay.GlobalDockOverlay.refresh()
                                }
                            })
                        Text(
                            Lang.s(R.string.gdock_drag_hint),
                            fontSize = 11.sp, color = glassSubTextColor(dark),
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp)
                        )
                        // iter22：触控条长度自定义（48-160dp）
                        SettingSliderRow(Lang.s(R.string.gdock_tab_len), "${DuoState.gdockTabH.toInt()} dp",
                            DuoState.gdockTabH, 48f..160f, dark) {
                            DuoState.gdockTabH = it
                            DuoState.save()
                            com.duolauncher.overlay.GlobalDockOverlay.refresh()
                        }
                        var pickGdockContent by remember { mutableStateOf(false) }
                        SettingRow(Lang.s(R.string.gdock_content),
                            when (DuoState.gdockContent) {
                                "dock" -> Lang.s(R.string.gdock_content_dock)
                                "custom" -> Lang.s(R.string.gdock_content_custom)
                                "mix" -> Lang.s(R.string.gdock_content_mix)
                                else -> Lang.s(R.string.gdock_content_recent)
                            }, dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { pickGdockContent = true })
                        if (pickGdockContent) {
                            DuoDialog(Lang.s(R.string.gdock_content), dark, opaque = true, onDismiss = { pickGdockContent = false }) {
                                listOf(
                                    "recent" to Lang.s(R.string.gdock_content_recent),
                                    "dock" to Lang.s(R.string.gdock_content_dock),
                                    "custom" to Lang.s(R.string.gdock_content_custom),
                                    "mix" to Lang.s(R.string.gdock_content_mix)
                                ).forEach { (v, label) ->
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                DuoState.gdockContent = v
                                                DuoState.save()
                                                com.duolauncher.overlay.GlobalDockOverlay.refresh()
                                                pickGdockContent = false
                                            }
                                            .padding(vertical = 10.dp, horizontal = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(label, fontSize = 15.sp, color = glassTextColor(dark), modifier = Modifier.weight(1f))
                                        if (DuoState.gdockContent == v) Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                        if (DuoState.gdockContent == "custom" || DuoState.gdockContent == "mix") {
                            SettingRow(Lang.s(R.string.gdock_content_custom), Lang.s(R.string.gdock_custom_edit_desc), dark,
                                trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                                onClick = { open("gdockcustom") })
                        }
                        SettingRow(Lang.s(R.string.gdock_recent_src),
                            if (com.duolauncher.overlay.GlobalDockOverlay.hasUsageAccess(ctx)) Lang.s(R.string.gdock_recent_sys) else Lang.s(R.string.gdock_recent_local),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            })
                        Text(
                            Lang.s(R.string.gdock_recent_perm_desc),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 8.dp)
                        )
                    }
                }
            }
        }
        if (effGroup == "g_home") {
            item {
                SectionTitle(Lang.s(R.string.sec_home), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(Lang.s(R.string.home_columns), Lang.s(R.string.home_columns_desc), dark)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            SegmentedChips(
                                options = (3..10).map { it.toString() to it.toString() },
                                selected = DuoState.homeColumns.toString(),
                                dark = dark
                            ) { DuoState.homeColumns = it.toInt(); DuoState.save() }
                        }
                        SettingRow(Lang.s(R.string.home_rows), Lang.s(R.string.home_rows_desc), dark)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            SegmentedChips(
                                options = (4..10).map { it.toString() to it.toString() },
                                selected = DuoState.homeRows.toString(),
                                dark = dark
                            ) { DuoState.homeRows = it.toInt(); DuoState.save() }
                        }
                        // 主屏自身的显示与操作：从「手势」分组搬过来的，它们作用于桌面本身，
                        // 与图标行列同属一类；「手势」只留真正的全局手势。
                        SettingToggle(Lang.s(R.string.show_page_dots), null, DuoState.showPageDots, dark) { DuoState.showPageDots = it; DuoState.save() }
                        SettingToggle(Lang.s(R.string.reverse_pages), Lang.s(R.string.reverse_pages_desc),
                            DuoState.reversePages, dark) { DuoState.reversePages = it; DuoState.save() }
                        SettingToggle(Lang.s(R.string.lock_layout), Lang.s(R.string.lock_layout_desc),
                            DuoState.lockLayout, dark) { DuoState.lockLayout = it; DuoState.save() }
                        SettingRow(
                            Lang.s(R.string.batch_add_apps),
                            Lang.s(R.string.batch_add_apps_desc),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) }
                        ) { open("batch_add") }
                        SettingRow(
                            Lang.s(R.string.batch_remove_apps),
                            Lang.s(R.string.batch_remove_apps_desc),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) }
                        ) { open("batch_remove") }
                        SettingToggle(
                            Lang.s(R.string.auto_add_new_apps),
                            Lang.s(R.string.auto_add_new_apps_desc),
                            DuoState.autoAddNewApps, dark
                        ) { DuoState.autoAddNewApps = it; DuoState.save() }
                        SettingToggle(
                            Lang.s(R.string.show_app_library),
                            Lang.s(R.string.show_app_library_desc),
                            DuoState.showLibrary, dark
                        ) { DuoState.showLibrary = it; DuoState.save() }
                        SettingRow(
                            Lang.s(R.string.add_system_widget),
                            Lang.s(R.string.add_system_widget_desc),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            divider = false
                        ) { nav.addHomeWidget() }
                    }
                }
            }
        }
        if (effGroup == "g_search") {
            item {
                SectionTitle(Lang.s(R.string.sec_search), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.recent_count),
                            Lang.s(R.string.recent_count_value, DuoState.recentCount), dark
                        )
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SegmentedChips(
                                options = SearchEngines.RECENT_COUNTS.map { it.toString() to it.toString() },
                                selected = DuoState.recentCount.toString(),
                                dark = dark
                            ) { DuoState.recentCount = it.toInt(); DuoState.save() }
                        }
                        Text(
                            Lang.s(R.string.recent_count_hint),
                            fontSize = 11.sp,
                            color = glassSubTextColor(dark),
                            modifier = Modifier.padding(start = 20.dp, end = 16.dp, bottom = 6.dp)
                        )
                        SettingRow(
                            Lang.s(R.string.search_engine),
                            SearchEngines.label(DuoState.searchEngine), dark
                        )
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SegmentedChips(
                                options = SearchEngines.ALL.map { it.id to Lang.s(it.labelRes) },
                                selected = DuoState.searchEngine,
                                dark = dark
                            ) { DuoState.searchEngine = it; DuoState.save() }
                        }
                        SettingToggle(
                            Lang.s(R.string.search_contacts),
                            Lang.s(R.string.search_contacts_desc),
                            DuoState.searchContacts, dark
                        ) { DuoState.searchContacts = it; DuoState.save() }
                        SettingToggle(
                            Lang.s(R.string.search_show_bar),
                            Lang.s(R.string.search_show_bar_desc),
                            DuoState.showSearchBar, dark
                        ) { DuoState.showSearchBar = it; DuoState.save() }
                        // 搜索页若被整体关闭，页内的设置入口也就进不去了，所以这里必须留一份开关
                        SettingToggle(
                            Lang.s(R.string.search_show_page),
                            Lang.s(R.string.search_show_page_desc),
                            DuoState.showSearchPage, dark,
                            divider = false
                        ) { on ->
                            DuoState.showSearchPage = on; DuoState.save()
                        }
                    }
                }
            }
        }
        // 535：状态栏 Logo 独立子项（入口卡进子页）
        if (effGroup == "g_sb_mark") {
            item { StatusMarkSection(dark) }
        }
        if (effGroup == "g_sb_mod") {
            item {
                val me = rememberModEnv()
                val modCtx = me.ctx
                if (me.installed.value) {
                    SectionTitle(Lang.s(R.string.sec_mod_bar), dark)
                    Text(
                        Lang.s(R.string.mod_bar_device_note),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D6E),
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    )
                    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            // 373：模块独立开关——应用内状态栏与隐藏系统图标（保留通知图标区）
                            SettingToggle(Lang.s(R.string.mod_app_bar), Lang.s(R.string.mod_app_bar_desc),
                                DuoState.moduleAppBar, dark) {
                                DuoState.moduleAppBar = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                            SettingToggle(Lang.s(R.string.mod_hide_icons), Lang.s(R.string.mod_hide_icons_desc),
                                DuoState.moduleHideIcons, dark) {
                                DuoState.moduleHideIcons = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                            // 401：通知图标黑白单色
                            SettingToggle(Lang.s(R.string.mod_notif_mono), Lang.s(R.string.mod_notif_mono_desc),
                                DuoState.notifMono, dark) {
                                DuoState.notifMono = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                            // 376：模块栏风格独立可选（Duo / iOS），与桌面自绘栏解耦
                            SettingRow(Lang.s(R.string.mod_bar_style), Lang.s(R.string.mod_bar_style_desc), dark,
                                trailing = {
                                    Row {
                                        listOf(0 to Lang.s(R.string.status_style_tri), 1 to Lang.s(R.string.status_style_ios)).forEach { (v, label) ->
                                            val on = DuoState.moduleBarStyle == v
                                            Text(
                                                label,
                                                fontSize = 13.sp,
                                                color = if (on) Color.White else glassTextColor(dark),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                    .clickable {
                                                        DuoState.moduleBarStyle = v; DuoState.save()
                                                        Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, v) }.start()
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                    }
                                })
                            // 382：防烧屏微移开关（模块侧内容每分钟亚像素循环位移）
                            SettingToggle(Lang.s(R.string.mod_antiburn), Lang.s(R.string.mod_antiburn_desc),
                                DuoState.moduleAntiBurn, dark, divider = false) {
                                DuoState.moduleAntiBurn = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                        }
                    }
                } else {
                    ModuleMissingCard(dark)
                }
            }
        }
        if (effGroup == "g_sb_sys") {
            item {
                val me = rememberModEnv()
                val modCtx = me.ctx
                if (me.installed.value) {
                    // 427：锁屏界面独立分区
                    SectionTitle(Lang.s(R.string.sec_lock_bar), dark)
                    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            SettingToggle(Lang.s(R.string.mod_cover_lock), Lang.s(R.string.mod_cover_lock_desc),
                                DuoState.moduleCoverLock, dark, divider = false) {
                                DuoState.moduleCoverLock = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                        }
                    }
                    // 427：下拉快捷通知界面独立分区
                    SectionTitle(Lang.s(R.string.sec_shade_bar), dark)
                    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            SettingToggle(Lang.s(R.string.mod_cover_shade), Lang.s(R.string.mod_cover_shade_desc),
                                DuoState.moduleCoverShade, dark, divider = false) {
                                DuoState.moduleCoverShade = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                        }
                    }
                    // 427：控制中心界面独立分区
                    SectionTitle(Lang.s(R.string.sec_cc_bar), dark)
                    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            SettingToggle(Lang.s(R.string.mod_cover_cc), Lang.s(R.string.mod_cover_cc_desc),
                                DuoState.moduleCoverCC, dark, divider = false) {
                                DuoState.moduleCoverCC = it; DuoState.save()
                                Thread { com.duolauncher.util.DuoStatusModule.apply(modCtx, DuoState.moduleAppBar, DuoState.moduleHideIcons, true, DuoState.moduleBarStyle) }.start()
                            }
                        }
                    }
                } else {
                    ModuleMissingCard(dark)
                }
            }
        }
        if (effGroup == "g_sb_env") {
            item {
                val me = rememberModEnv()
                val modCtx = me.ctx
                SectionTitle(Lang.s(R.string.sec_mod_env), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(Lang.s(R.string.duo_module_env),
                            when {
                                !me.installed.value -> Lang.s(R.string.mod_env_not_installed)
                                me.rootOk.value == false -> Lang.s(R.string.mod_env_no_root)
                                else -> Lang.s(R.string.mod_env_ready) + " · v" +
                                    com.duolauncher.util.DuoStatusModule.installedVersionCode(modCtx)
                            }, dark)
                        SettingRow(Lang.s(R.string.duo_module),
                            Lang.s(if (me.installed.value) R.string.duo_module_on else R.string.duo_module_off), dark,
                            divider = me.installed.value,
                            trailing = {
                                Text(
                                    Lang.s(when {
                                        !me.installed.value -> R.string.duo_module_install
                                        me.outdated.value -> R.string.duo_module_update
                                        else -> R.string.duo_module_installed
                                    }),
                                    fontSize = 13.sp,
                                    color = Color.White,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (me.installed.value && !me.outdated.value) glassTextColor(dark).copy(alpha = 0.10f) else glassBlue)
                                        .clickable {
                                            if (!me.installed.value || me.outdated.value) {
                                                val ok = com.duolauncher.util.DuoStatusModule.installBundled(modCtx)
                                                nav.toast(Lang.s(if (ok) R.string.duo_module_installing else R.string.duo_module_fail))
                                            } else {
                                                nav.toast(Lang.s(R.string.duo_module_scope_hint))
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            })
                        // 372：模块已安装时给出手动重启 SystemUI 的入口（root 路径，失败给兜底提示）
                        if (me.installed.value) {
                            SettingRow(Lang.s(R.string.sysui_restart), Lang.s(R.string.sysui_restart_desc), dark,
                                divider = false,
                                trailing = {
                                    Text(
                                        Lang.s(R.string.sysui_restart_action),
                                        fontSize = 13.sp,
                                        color = Color.White,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(glassBlue)
                                            .clickable {
                                                val h = android.os.Handler(android.os.Looper.getMainLooper())
                                                h.post { nav.toast(Lang.s(R.string.sysui_restarting)) }
                                                Thread {
                                                    val ok = com.duolauncher.util.DuoStatusModule.restartSystemUi()
                                                    if (!ok) h.post { nav.toast(Lang.s(R.string.sysui_restart_fail)) }
                                                }.start()
                                            }
                                            .padding(horizontal = 14.dp, vertical = 6.dp)
                                    )
                                })
                        }
                    }
                }
            }
        }
        // 379：桌面状态栏组，与应用内（模块）设置分开；405：拆为实时预览 + 四个子卡
        if (effGroup == "g_sb_desk") {
            item {
                SectionTitle(Lang.s(R.string.sec_desk_bar), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        val st = rememberDuoStatus(DuoState.status24h).value
                        val simInfo = if (st.simLevels.size >= 2)
                            " · " + Lang.s(R.string.status_dual_sim, st.simLevels[0], st.simLevels[1]) else ""
                        val netInfo = if (st.wifi) "" else " · " + st.netLabel
                        SettingRow(
                            Lang.s(R.string.live_status),
                            "${st.time} · " + when {
                                st.wifi -> Lang.s(R.string.status_wifi, st.level)
                                st.cellular -> Lang.s(R.string.status_cellular, st.level)
                                else -> Lang.s(R.string.status_no_network)
                            } + simInfo + netInfo + Lang.s(R.string.status_battery, st.battery) + if (st.charging) " " + Lang.s(R.string.charging) else "",
                            dark,
                            divider = false
                        )
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_layout), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        // 368：自绘状态栏（时间+弧形信号）为必选项，不设总开关；「显示状态」开关置顶，样式选择在其下。
                        // 隐藏系统次要图标、Shizuku/Root 授权已从启动器移除，交由独立模块处理。
                        // 373：「显示状态」只管启动器桌面自绘栏；模块接管由下方「应用内状态栏」独立控制
                        SettingToggle(Lang.s(R.string.show_status), Lang.s(R.string.show_status_desc),
                            DuoState.showDuoStatus, dark) {
                            DuoState.showDuoStatus = it; DuoState.save()
                        }
                        // 状态栏样式：Duo 状态（三合一徽标）/ iOS 原始整行（左时间、右信号·WiFi·电池）
                        SettingRow(Lang.s(R.string.status_style), Lang.s(R.string.status_style_desc), dark,
                            trailing = {
                                Row {
                                    listOf(0 to Lang.s(R.string.status_style_tri), 1 to Lang.s(R.string.status_style_ios)).forEach { (v, label) ->
                                        val on = DuoState.statusBarStyle == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable {
                                                    DuoState.statusBarStyle = v; DuoState.save()
                                                }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        SettingRow(Lang.s(R.string.sidebar_position), if (DuoState.statusRight) Lang.s(R.string.status_pos_right) else Lang.s(R.string.status_pos_left), dark,
                            trailing = {
                                Row {
                                    listOf(true to Lang.s(R.string.right_short), false to Lang.s(R.string.left_short)).forEach { (v, label) ->
                                        val on = DuoState.statusRight == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { DuoState.statusRight = v; DuoState.save() }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        // 431：状态栏额外顶部距离（px）——竖排栏默认贴顶，挖孔压住时自己往下调
                        // 432 补：步长 8px 没法微调，改成点开弹窗：滑条连续选 + ±1px 精确调
                        var showTopGapDialog by remember { mutableStateOf(false) }
                        SettingRow(Lang.s(R.string.status_top_gap), Lang.s(R.string.status_top_gap_desc), dark,
                            trailing = {
                                Text(
                                    Lang.s(R.string.status_top_gap_val, DuoState.statusTopGap),
                                    fontSize = 13.sp, color = glassSubTextColor(dark)
                                )
                            },
                            onClick = { showTopGapDialog = true })
                        if (showTopGapDialog) {
                            AlertDialog(
                                onDismissRequest = { showTopGapDialog = false },
                                confirmButton = {
                                    TextButton(onClick = { showTopGapDialog = false }) {
                                        Text(Lang.s(R.string.done), color = glassBlue)
                                    }
                                },
                                title = { Text(Lang.s(R.string.status_top_gap), color = glassTextColor(dark)) },
                                text = {
                                    Column {
                                        Text(
                                            Lang.s(R.string.status_top_gap_desc),
                                            fontSize = 12.sp, color = glassSubTextColor(dark)
                                        )
                                        Spacer(Modifier.height(14.dp))
                                        Text(
                                            Lang.s(R.string.status_top_gap_val, DuoState.statusTopGap),
                                            fontSize = 15.sp, color = glassTextColor(dark),
                                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                Modifier.size(30.dp).clip(CircleShape)
                                                    .background(glassTextColor(dark).copy(alpha = if (DuoState.statusTopGap > 0) 0.16f else 0.05f))
                                                    .clickable(enabled = DuoState.statusTopGap > 0) {
                                                        DuoState.statusTopGap = (DuoState.statusTopGap - 1).coerceAtLeast(0)
                                                        DuoState.save()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Filled.Remove, null,
                                                    tint = glassTextColor(dark).copy(alpha = if (DuoState.statusTopGap > 0) 1f else 0.35f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Slider(
                                                value = DuoState.statusTopGap.toFloat(),
                                                onValueChange = {
                                                    DuoState.statusTopGap = Math.round(it).coerceIn(0, 400)
                                                    DuoState.save()
                                                },
                                                valueRange = 0f..400f,
                                                modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                                            )
                                            Box(
                                                Modifier.size(30.dp).clip(CircleShape)
                                                    .background(glassTextColor(dark).copy(alpha = if (DuoState.statusTopGap < 400) 0.16f else 0.05f))
                                                    .clickable(enabled = DuoState.statusTopGap < 400) {
                                                        DuoState.statusTopGap = (DuoState.statusTopGap + 1).coerceAtMost(400)
                                                        DuoState.save()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Filled.Add, null,
                                                    tint = glassTextColor(dark).copy(alpha = if (DuoState.statusTopGap < 400) 1f else 0.35f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            )
                        }
                        SettingToggle(Lang.s(R.string.status_show_time), Lang.s(R.string.status_show_time_desc),
                            DuoState.showStatusTime, dark, divider = false) { DuoState.showStatusTime = it; DuoState.save() }
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_content), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        // 383：桌面栏镜像系统通知提醒图标（405：放到 Logo 之后；镜像走通知使用权，不依赖模块）
                        SettingToggle(Lang.s(R.string.desk_notifs), Lang.s(R.string.desk_notifs_desc),
                            DuoState.deskNotifs, dark) { DuoState.deskNotifs = it; DuoState.save() }
                        SettingToggle(Lang.s(R.string.status_24h), Lang.s(R.string.status_24h_desc), DuoState.status24h, dark) {
                            DuoState.status24h = it; DuoState.save()
                        }
                        SettingToggle(
                            Lang.s(R.string.status_battery_number),
                            Lang.s(R.string.status_battery_number_desc),
                            DuoState.showBatteryNumber, dark,
                            divider = false
                        ) { DuoState.showBatteryNumber = it; DuoState.save() }
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_diag), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        // 双卡信号依赖「电话」权限。首次启动拒绝过授权的用户，在这里可以重新开启。
                        val openPhonePerm = { openPhonePermissionSettings(ctx) }
                        SettingRow(
                            Lang.s(R.string.status_phone_permission),
                            Lang.s(R.string.status_phone_permission_desc),
                            dark,
                            trailing = {
                                Text(
                                    if (phoneGranted) Lang.s(R.string.status_phone_granted)
                                    else Lang.s(R.string.status_phone_open),
                                    fontSize = 13.sp,
                                    color = if (phoneGranted) glassTextColor(dark) else Color.White,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (phoneGranted) glassTextColor(dark).copy(alpha = 0.10f)
                                            else glassBlue
                                        )
                                        .clickable(enabled = !phoneGranted) { openPhonePerm() }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            },
                            onClick = if (phoneGranted) null else openPhonePerm,
                            divider = false
                        )
                    }
                }
            }
        }
        if (effGroup == "g_gesture") {
            item {
                SectionTitle(Lang.s(R.string.sec_gesture), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.double_tap_lock),
                            when {
                                accReady -> Lang.s(R.string.double_tap_lock_on)
                                // 连接途中的那一两秒不报警，只说在连
                                accEnabled -> Lang.s(
                                    if (accBroken) R.string.double_tap_lock_broken
                                    else R.string.double_tap_lock_connecting
                                )
                                // 开过又被系统收权（更新、强行停止之后常见），说法要和首次开启分开
                                DuoState.sleepGrantedOnce -> Lang.s(R.string.double_tap_lock_revoked)
                                else -> Lang.s(R.string.double_tap_lock_off)
                            },
                            DuoState.doubleTapSleep, dark
                        ) { on ->
                            DuoState.doubleTapSleep = on; DuoState.save()
                            // 无障碍连上了就无需任何跳转；没连上时按状态引导重绑或首次授权
                            if (on && !accReady) {
                                // 已开启但确实掉线（连了 4 秒还是没连上）：跳到本服务详情页，
                                // 关一次再打开即可恢复，这是系统侧唯一允许的修复方式
                                if (accEnabled && accBroken) ScreenOff.openServiceSettings(ctx)
                                else if (!accEnabled) ScreenOff.requestPermission(ctx)
                            }
                        }
                        SettingToggle(
                            Lang.s(R.string.swipe_down_panels),
                            Lang.s(R.string.swipe_down_panels_desc),
                            DuoState.gesturePanels, dark
                        ) { on -> DuoState.gesturePanels = on; DuoState.save() }
                        SettingToggle(
                            Lang.s(R.string.swipe_right_search),
                            Lang.s(R.string.swipe_right_search_desc),
                            DuoState.gestureSearch, dark,
                            divider = false
                        ) { on -> DuoState.gestureSearch = on; DuoState.save() }
                    }
                }
            }
            // 音乐胶囊自己的手势：滑动切歌是独立开关；点按 / 长按各是一组可选动作
            // （原「双击暂停」与「10 秒后自动消失」都已下线：
            //   暂停改在弹窗里的播放键上做，暂停后 5 秒胶囊自动收起）
            item {
                SectionTitle(Lang.s(R.string.island_gesture_title), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.island_gesture_swipe),
                            Lang.s(R.string.island_gesture_swipe_desc),
                            DuoState.islandGestureSwipe, dark
                        ) {
                            DuoState.islandGestureSwipe = it; DuoState.save()
                        }
                        // 点按动作：打开弹窗（默认）/ 跳转播放的 APP
                        SettingRow(Lang.s(R.string.island_gesture_tap), Lang.s(R.string.island_gesture_tap_desc), dark,
                            trailing = {
                                Row {
                                    listOf(
                                        0 to Lang.s(R.string.island_action_panel),
                                        1 to Lang.s(R.string.island_action_open_app)
                                    ).forEach { (v, label) ->
                                        val on = DuoState.islandTapAction == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { DuoState.islandTapAction = v; DuoState.save() }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        // 长按动作：暂停音乐并关闭胶囊（默认）/ 打开弹窗 / 跳转播放的 APP
                        SettingRow(Lang.s(R.string.island_gesture_long_press), Lang.s(R.string.island_gesture_long_press_desc), dark,
                            divider = false,
                            trailing = {
                                Row {
                                    listOf(
                                        0 to Lang.s(R.string.island_action_pause_hide),
                                        1 to Lang.s(R.string.island_action_panel),
                                        2 to Lang.s(R.string.island_action_open_app)
                                    ).forEach { (v, label) ->
                                        val on = DuoState.islandLongPressAction == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { DuoState.islandLongPressAction = v; DuoState.save() }
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                    }
                }
            }
        }
        // 按键设置已提到一级菜单「用法」里，这里不再保留二级入口
        if (effGroup == "g_home") {
            item {
                SectionTitle(Lang.s(R.string.app_library), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(Lang.s(R.string.smart_category_switch), Lang.s(R.string.smart_category_desc),
                            DuoState.smartCategory, dark) { DuoState.smartCategory = it; DuoState.save() }
                        SettingRow(Lang.s(R.string.edit_app_category), Lang.s(R.string.edit_category_desc), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { open("cats") })
                        SettingRow(Lang.s(R.string.hide_app), Lang.s(R.string.hidden_manage, DuoState.hidden.size), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            divider = false,
                            onClick = { open("hidden") })
                    }
                }
            }
        }
        if (effGroup == "g_look") {
            item {
                SectionTitle(Lang.s(R.string.sec_appearance), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.current_icon_pack),
                            if (DuoState.iconPack.isBlank()) Lang.s(R.string.system_default) else packs.firstOrNull { it.pkg == DuoState.iconPack }?.label ?: DuoState.iconPack,
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { pickIconPack = true }
                        )
                        // 468：更换壁纸从系统 tab 移到「图标与壁纸」
                        SettingRow(Lang.s(R.string.change_wallpaper), dark = dark) { AppRepository.wallpaper(ctx) }
                        SettingToggle(
                            Lang.s(R.string.glass_icons),
                            Lang.s(R.string.glass_icons_desc),
                            DuoState.glassIcons, dark
                        ) { DuoState.glassIcons = it; DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.glass_blur), "${(DuoState.glassLevel * 100).toInt()}%",
                            DuoState.glassLevel, 0f..1f, dark) { DuoState.glassLevel = it; DuoState.save() }
                    }
                }
                Text(
                    Lang.s(R.string.icon_pack_hint),
                    fontSize = 11.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                )
            }
        }
        if (effGroup == "g_look") {
            item {
                SectionTitle(Lang.s(R.string.sec_wallpaper_rotate), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.wp_rotate), Lang.s(R.string.wp_rotate_desc),
                            DuoState.wallpaperRotate, dark
                        ) {
                            DuoState.wallpaperRotate = it; DuoState.save()
                            // 开启且已有图片时立刻换一张，让效果马上可见，并从现在开始计时
                            if (it && wpCount > 0) {
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) { WallpaperRotator.rotateNow(ctx) }
                            }
                        }
                        SettingToggle(
                            Lang.s(R.string.wp_swipe), Lang.s(R.string.wp_swipe_desc),
                            DuoState.wallpaperSwipe, dark
                        ) {
                            DuoState.wallpaperSwipe = it; DuoState.save()
                        }
                        SettingToggle(
                            Lang.s(R.string.wp_sync_ls), Lang.s(R.string.wp_sync_ls_desc),
                            DuoState.wallpaperSyncLockscreen, dark
                        ) {
                            DuoState.wallpaperSyncLockscreen = it; DuoState.save()
                            // 开启时立即按当前设置重设一次，锁屏马上生效（含同步关闭→只换主屏的回退）
                            if (wpCount > 0) {
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    WallpaperRotator.rotateNow(ctx)
                                }
                            }
                        }
                        SettingRow(
                            Lang.s(R.string.wp_pick),
                            Lang.s(R.string.wp_pick_desc, wpCount),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = {
                                runCatching {
                                    pickWallpapers.launch(
                                        androidx.activity.result.PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly
                                        )
                                    )
                                }
                            }
                        )
                        SettingRow(
                            Lang.s(R.string.wp_interval),
                            wpIntervalLabel(DuoState.wallpaperIntervalMin),
                            dark,
                            onClick = { showWpInterval = true }
                        )
                        SettingToggle(
                            Lang.s(R.string.wp_random), Lang.s(R.string.wp_random_desc),
                            DuoState.wallpaperRandom, dark
                        ) { DuoState.wallpaperRandom = it; DuoState.save() }
                        SettingRow(
                            Lang.s(R.string.wp_now), Lang.s(R.string.wp_now_desc), dark,
                            onClick = {
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    val ok = WallpaperRotator.rotateNow(ctx)
                                    if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        nav.toast(Lang.s(R.string.wp_toast_fail))
                                    }
                                }
                            }
                        )
                        SettingRow(
                            Lang.s(R.string.wp_clear), Lang.s(R.string.wp_clear_desc), dark,
                            divider = false,
                            onClick = {
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    WallpaperRotator.clear(ctx)
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { wpCount = 0 }
                                }
                            }
                        )
                    }
                }
            }
        }
        if (effGroup == "g_home") {
            item {
                SectionTitle(Lang.s(R.string.sec_badges), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.show_badge),
                            if (badgeAccess) Lang.s(R.string.show_badge_on)
                            else Lang.s(R.string.show_badge_off),
                            DuoState.showBadges, dark
                        ) { on ->
                            DuoState.showBadges = on; DuoState.save()
                            if (on && !badgeAccess) DuoNotificationListener.openSettings(ctx)
                        }
                        BadgeColorRow(dark, DuoState.badgeColor) { argb ->
                            DuoState.badgeColor = argb; DuoState.save()
                        }
                        SettingRow(
                            Lang.s(R.string.notif_access),
                            if (badgeAccess) Lang.s(R.string.notif_access_on) else Lang.s(R.string.notif_access_off),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { DuoNotificationListener.openSettings(ctx) }
                        )
                        SettingRow(
                            Lang.s(R.string.clear_all_badges),
                            Lang.s(R.string.clear_all_badges_desc),
                            dark,
                            divider = false
                        ) { DuoNotificationListener.dismissAll() }
                    }
                }
                Text(
                    Lang.s(R.string.badge_note),
                    fontSize = 11.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                )
            }
        }
        if (effGroup == "g_system") {
            item {
                // 478：tab 主页把「检查更新 + 关于」合为一卡；子页仍是纯「更新」配置
                SectionTitle(Lang.s(if (group == null) R.string.sec_update_about else R.string.sec_update), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        val hasNew = DuoState.lastSeenVersion.isNotBlank() &&
                                UpdateChecker.isNewer(DuoState.lastSeenVersion, ver)
                        if (group == null) {
                        SettingRow(
                            Lang.s(R.string.check_update),
                            when {
                                checking -> Lang.s(R.string.checking_update)
                                hasNew -> Lang.s(R.string.update_new_found, DuoState.lastSeenVersion)
                                DuoState.lastSeenVersion.isNotBlank() -> Lang.s(R.string.update_latest, ver)
                                else -> Lang.s(R.string.update_current, ver)
                            },
                            dark,
                            trailing = {
                                if (checking) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        if (hasNew) Icons.Filled.NewReleases else Icons.Filled.Refresh,
                                        null,
                                        tint = if (hasNew) glassBlue else glassSubTextColor(dark),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            },
                            onClick = { doCheck(silent = false) }
                        )
                        SettingRow(Lang.s(R.string.about), Lang.s(R.string.about_subtitle, ver), dark = dark, divider = false)
                        }
                        if (group != null) {
                        SettingToggle(
                            Lang.s(R.string.auto_check_update), Lang.s(R.string.auto_check_desc),
                            DuoState.autoCheckUpdate, dark
                        ) { on -> DuoState.autoCheckUpdate = on; DuoState.save() }
                        // 关掉自动检查时间隔就没有意义，整行不渲染，避免死开关
                        if (DuoState.autoCheckUpdate) {
                            SettingRow(
                                Lang.s(R.string.update_interval),
                                Lang.s(R.string.update_interval_value, DuoState.updateIntervalHours),
                                dark,
                                trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                                onClick = { pickUpdateInterval = true }
                            )
                        }
                        SettingRow(
                            Lang.s(R.string.update_server),
                            Lang.s(
                                if (DuoState.updateSource == UpdateChecker.SOURCE_GITHUB)
                                    R.string.update_srv_github else R.string.update_srv_gitee
                            ),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { pickUpdateSource = true }
                        )
                        SettingRow(Lang.s(R.string.open_project_github), "github.com/d3ja7u/DuoLauncher", dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { UpdateChecker.openInBrowser(ctx, UpdateChecker.GITHUB_PROJECT) })
                        SettingRow(Lang.s(R.string.open_project_gitee), "gitee.com/d3ja7u/DuoLauncher", dark,
                            divider = false,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { UpdateChecker.openInBrowser(ctx, UpdateChecker.GITEE_PROJECT) })
                        }
                    }
                }
                if (group != null) {
                    Text(
                        Lang.s(R.string.update_note),
                        fontSize = 11.sp,
                        color = glassSubTextColor(dark),
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                    )
                }
            }
            // 478：通用卡（语言 / 设为默认启动器）仅 tab 主页，语言说明小字跟卡
            if (group == null) {
                item {
                    SectionTitle(Lang.s(R.string.sec_general), dark)
                    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            SettingRow(
                                Lang.s(R.string.language),
                                Lang.displayName(langChoice),
                                dark,
                                trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                                onClick = { showLangPicker = true }
                            )
                            SettingRow(Lang.s(R.string.set_default_launcher), Lang.s(R.string.set_default_desc), dark, divider = false) {
                                AppRepository.setDefaultLauncher(ctx)
                            }
                        }
                    }
                    Text(
                        Lang.s(R.string.language_desc),
                        fontSize = 11.sp,
                        color = glassSubTextColor(dark),
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                    )
                }
            }
        }
        // 468：隐私统计只在「系统」子页里展示
        if (effGroup == "g_system" && group != null) {
            item {
                SectionTitle(Lang.s(R.string.sec_privacy), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingToggle(
                            Lang.s(R.string.stats_toggle),
                            Lang.s(R.string.stats_toggle_desc),
                            DuoState.statsEnabled, dark
                        ) { on ->
                            DuoState.statsEnabled = on
                            if (on) {
                                // 在设置里主动打开即视为已知情，不必再弹首次告知
                                DuoState.statsConsentShown = true
                                statsIdPreview = InstallStats.ensureId(ctx).take(8)
                                InstallStats.reportIfAllowed(ctx, force = true)
                            } else {
                                InstallStats.clear(ctx)
                                statsIdPreview = ""
                            }
                            DuoState.save()
                        }
                        SettingRow(
                            Lang.s(R.string.stats_anon_id),
                            if (statsIdPreview.isBlank()) Lang.s(R.string.stats_anon_id_none) else "$statsIdPreview…",
                            dark,
                            divider = false
                        )
                    }
                }
                Text(
                    Lang.s(R.string.stats_note),
                    fontSize = 11.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                )
            }
        }
        // 468：备份与恢复只在系统 tab 一级展示，子页不重复
        if (effGroup == "g_system" && group == null) {
            item {
                SectionTitle(Lang.s(R.string.sec_backup), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.backup_export), Lang.s(R.string.backup_export_desc), dark,
                            trailing = { Icon(Icons.Filled.ArrowUpward, null, tint = glassSubTextColor(dark)) },
                            onClick = {
                                runCatching { exportLauncher.launch(BackupManager.fileName()) }
                                    .onFailure { nav.toast(Lang.s(R.string.backup_export_fail)) }
                            }
                        )
                        SettingRow(
                            Lang.s(R.string.backup_import), Lang.s(R.string.backup_import_desc), dark,
                            trailing = { Icon(Icons.Filled.ArrowDownward, null, tint = glassSubTextColor(dark)) },
                            divider = false,
                            onClick = {
                                runCatching {
                                    importLauncher.launch(arrayOf(BackupManager.MIME, "text/plain", "*/*"))
                                }.onFailure { nav.toast(Lang.s(R.string.backup_invalid)) }
                            }
                        )
                    }
                }
                Text(
                    Lang.s(R.string.backup_note),
                    fontSize = 11.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp)
                )
            }
        }
        // 478：系统卡仅子页展示（应用信息 + 重置所有设置）；语言/关于已上移到 tab 主页
        if (effGroup == "g_system" && group != null) {
            item {
                SectionTitle(Lang.s(R.string.sec_system), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(Lang.s(R.string.app_info_self), dark = dark, divider = false) {
                            AppRepository.appDetails(ctx, ctx.packageName)
                        }
                    }
                }
                // 「重置所有设置」单独一张卡：与日常项分开，避免手滑
                Spacer(Modifier.height(14.dp))
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.reset_all_settings),
                            Lang.s(R.string.reset_all_settings_desc),
                            dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            divider = false
                        ) { askReset = true }
                    }
                }
            }
        }
        // 478：帮助与支持（指南/新手引导/赞助打赏）；更多设置独立无标题卡垫底进子页
        if (effGroup == "g_system" && group == null) {
            item {
                SectionTitle(Lang.s(R.string.sec_help), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.guide), Lang.s(R.string.guide_desc), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { open("guide") }
                        )
                        SettingRow(
                            Lang.s(R.string.onb_replay_title), Lang.s(R.string.onb_replay_desc), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            onClick = { open("onboarding") }
                        )
                        SettingRow(
                            Lang.s(R.string.donate_title), Lang.s(R.string.donate_desc), dark,
                            trailing = { Icon(Icons.Filled.Favorite, null, tint = Color(0xFFFF3B30)) },
                            divider = false,
                            onClick = { open("donate") }
                        )
                    }
                }
            }
            item {
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingRow(
                            Lang.s(R.string.sys_more), Lang.s(R.string.sys_more_desc), dark,
                            trailing = { Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark)) },
                            divider = false,
                            onClick = { group = "g_system" }
                        )
                    }
                }
            }
        }
    }

    // 缺权限时逐项引导：列表按实时授权状态过滤，从系统页返回后已授权项会自己消失
    if (islandPermMissing.isNotEmpty()) {
        val accStillMissing = "accessibility" in islandPermMissing && !accEnabled
        val notifStillMissing = "notification" in islandPermMissing && !badgeAccess
        DuoDialog(Lang.s(R.string.island_perm_title), dark, opaque = true,
            onDismiss = { islandPermMissing = emptyList() }) {
            Text(
                Lang.s(R.string.island_perm_desc),
                fontSize = 13.sp, color = glassSubTextColor(dark)
            )
            Spacer(Modifier.height(12.dp))
            if (accStillMissing) {
                MenuRow(Icons.Filled.Settings, Lang.s(R.string.island_perm_acc), dark = dark) {
                    ScreenOff.openServiceSettings(ctx)
                }
                // 480：无障碍开关灰着 / 弹「受限制的设置」时，给解除步骤入口
                MenuRow(Icons.Filled.Info, Lang.s(R.string.restricted_help), dark = dark) {
                    islandPermMissing = emptyList()
                    showRestrictedHelp = true
                }
            }
            if (notifStillMissing) {
                MenuRow(Icons.Filled.Notifications, Lang.s(R.string.island_perm_notif), dark = dark) {
                    DuoNotificationListener.openSettings(ctx)
                }
            }
            if (!accStillMissing && !notifStillMissing) {
                Text(
                    Lang.s(R.string.island_perm_done),
                    fontSize = 13.sp, color = glassSubTextColor(dark),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            MenuRow(Icons.Filled.Check, Lang.s(R.string.done), dark = dark) {
                islandPermMissing = emptyList()
            }
        }
    }

    // 480：无障碍受限解除说明（新手引导与缺权限弹窗共用）
    if (showRestrictedHelp) {
        RestrictedSettingsHelpDialog(dark) { showRestrictedHelp = false }
    }

        // 469：底部液态玻璃 tab 条常保显示（进二级子页样式不变）；子页里点任意 tab 回对应分类首页
        SettingsGlassTabBar(dark, tab) { t -> group = null; switchTab(t) }
    }

    if (askReset) {
        DuoDialog(Lang.s(R.string.reset_all_title), dark, opaque = true, onDismiss = { askReset = false }) {
            Text(
                Lang.s(R.string.reset_all_body),
                fontSize = 13.sp, color = glassTextColor(dark)
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { askReset = false }) {
                    Text(Lang.s(R.string.cancel), fontSize = 13.sp, color = glassSubTextColor(dark))
                }
                Spacer(Modifier.weight(1f))
                GlassPrimaryButton(Lang.s(R.string.reset_all_ok), dark, onClick = {
                    DuoState.resetSettings()
                    // 重置可能改到「是否隐藏系统状态栏」这类要重建 Activity 才生效的项
                    val act = ctx.asActivity()
                    askReset = false
                    nav.toast(Lang.s(R.string.reset_done))
                    if (act != null) act.recreate() else onClose()
                })
            }
        }
    }

    if (showLangPicker) {
        DuoDialog(Lang.s(R.string.language), dark, opaque = true, onDismiss = { showLangPicker = false }) {
            // 语言多了之后要能滚：矮屏上 11 个选项一屏放不下
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            Lang.CHOICES.forEach { tag ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            val act = ctx.asActivity()
                            if (act != null) {
                                Lang.markReopenSettings(ctx)
                                Lang.set(ctx, tag)
                                langChoice = tag
                                showLangPicker = false
                                act.recreate()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        Lang.displayName(tag),
                        fontSize = 15.sp,
                        color = glassTextColor(dark),
                        modifier = Modifier.weight(1f)
                    )
                    if (tag == langChoice) {
                        Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(20.dp))
                    }
                }
            }
            }
        }
    }

    if (showWpInterval) {
        DuoDialog(Lang.s(R.string.wp_interval), dark, level = 0.9f, opaque = true, onDismiss = { showWpInterval = false }) {
            listOf(15, 30, 60, 180, 360, 1440).forEach { min ->
                        val on = DuoState.wallpaperIntervalMin == min
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) glassBlue.copy(alpha = 0.18f) else Color.Transparent)
                                .clickable {
                                    DuoState.wallpaperIntervalMin = min
                                    DuoState.save()
                                    showWpInterval = false
                                }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(wpIntervalLabel(min), fontSize = 15.sp,
                                color = glassTextColor(dark), modifier = Modifier.weight(1f))
                            if (on) Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(20.dp))
                        }
            }
        }
    }

    if (pickIconPack) {
        DuoDialog(Lang.s(R.string.choose_icon_pack), dark, level = 0.9f, opaque = true, onDismiss = { pickIconPack = false }) {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (DuoState.iconPack.isBlank()) glassBlue.copy(alpha = 0.18f) else glassTextColor(dark).copy(alpha = 0.08f))
                                .clickable { DuoState.iconPack = ""; DuoState.save() }
                                .padding(vertical = 12.dp, horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Android, null, tint = glassTextColor(dark), modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(Lang.s(R.string.system_default), fontSize = 15.sp, color = glassTextColor(dark))
                        }
                        Spacer(Modifier.height(6.dp))
                        if (packs.isEmpty()) {
                            Text(Lang.s(R.string.no_icon_pack_installed), fontSize = 13.sp, color = glassSubTextColor(dark),
                                modifier = Modifier.padding(8.dp))
                        }
                        packs.forEach { p ->
                            val on = DuoState.iconPack == p.pkg
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (on) glassBlue.copy(alpha = 0.18f) else glassTextColor(dark).copy(alpha = 0.08f))
                                    .clickable { DuoState.iconPack = p.pkg; DuoState.save() }
                                    .padding(vertical = 12.dp, horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Palette, null, tint = glassTextColor(dark), modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.label, fontSize = 15.sp, color = glassTextColor(dark), maxLines = 1)
                                    Text(p.pkg, fontSize = 10.sp, color = glassSubTextColor(dark), maxLines = 1)
                                }
                                if (on) Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.height(6.dp))
                        }
            }
        }
    }

    // 更新服务器只给两个官方源，不让手填地址：地址写错只会让人以为「检查更新坏了」
    if (pickUpdateSource) {
        DuoDialog(Lang.s(R.string.update_server), dark, opaque = true, onDismiss = { pickUpdateSource = false }) {
            listOf(
                UpdateChecker.SOURCE_GITEE to R.string.update_srv_gitee,
                UpdateChecker.SOURCE_GITHUB to R.string.update_srv_github
            ).forEach { (id, labelRes) ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            if (DuoState.updateSource != id) {
                                DuoState.updateSource = id
                                // 换源后清掉上次结果，设置行上的「已是最新」别误导
                                DuoState.lastUpdateCheck = 0L
                                DuoState.lastSeenVersion = ""
                                DuoState.save()
                            }
                            pickUpdateSource = false
                        }
                        .padding(horizontal = 10.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        Lang.s(labelRes),
                        fontSize = 15.sp,
                        color = glassTextColor(dark),
                        modifier = Modifier.weight(1f)
                    )
                    if (DuoState.updateSource == id) {
                        Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                Lang.s(R.string.update_server_hint),
                fontSize = 11.sp, color = glassSubTextColor(dark)
            )
        }
    }

    if (pickUpdateInterval) {
        DuoDialog(Lang.s(R.string.update_interval), dark, opaque = true, onDismiss = { pickUpdateInterval = false }) {
            UpdateChecker.INTERVAL_CHOICES.forEach { hours ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            if (DuoState.updateIntervalHours != hours) {
                                DuoState.updateIntervalHours = hours
                                // 选更短的间隔后立刻生效：把上次检查时间往前推
                                DuoState.lastUpdateCheck = 0L
                                DuoState.save()
                            }
                            pickUpdateInterval = false
                        }
                        .padding(horizontal = 10.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        Lang.s(R.string.update_interval_value, hours),
                        fontSize = 15.sp,
                        color = glassTextColor(dark),
                        modifier = Modifier.weight(1f)
                    )
                    if (DuoState.updateIntervalHours == hours) {
                        Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }

    if (showUpdateResult) {
        UpdateResultDialog(
            dark = dark,
            localVersion = ver,
            info = updateInfo,
            error = updateError,
            dlState = dlState,
            onDismiss = { cancelDownload(); showUpdateResult = false },
            onRetry = { showUpdateResult = false; doCheck(silent = false) },
            onDownload = {
                updateInfo?.let { rel ->
                    dlState = ApkUpdater.State.Idle
                    startDownload(rel)
                }
            },
            onCancelDownload = { cancelDownload() }
        )
    }

    pendingImport?.let { info ->
        DuoDialog(
            Lang.s(R.string.backup_import_confirm_title), dark, opaque = true,
            onDismiss = { pendingImport = null }
        ) {
            Text(
                Lang.s(R.string.backup_import_from, info.exportedAt, info.versionName),
                fontSize = 13.sp, color = glassTextColor(dark)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                Lang.s(
                    R.string.backup_import_summary, info.homeCount, info.sidebarCount,
                    info.folderCount, info.hiddenCount, info.widgetCount
                ),
                fontSize = 12.sp, color = glassSubTextColor(dark)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                Lang.s(R.string.backup_import_warn),
                fontSize = 12.sp, color = glassTextColor(dark)
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pendingImport = null }) {
                    Text(Lang.s(R.string.cancel), fontSize = 13.sp, color = glassSubTextColor(dark))
                }
                Spacer(Modifier.weight(1f))
                GlassPrimaryButton(Lang.s(R.string.backup_import_confirm), dark, onClick = {
                    val ok = BackupManager.apply(ctx, info)
                    pendingImport = null
                    if (ok) {
                        nav.toast(Lang.s(R.string.backup_import_ok))
                        ctx.asActivity()?.let { act ->
                            // 重建后仍停留在设置页，方便核对恢复结果；语言变化也随之生效
                            Lang.markReopenSettings(ctx)
                            act.recreate()
                        }
                    } else {
                        nav.toast(Lang.s(R.string.backup_import_fail))
                    }
                })
            }
        }
    }

}

/** 把 Release 说明里的 markdown 标记去掉，只留能读的正文 */
private fun cleanReleaseNotes(src: String): String = src
    .lineSequence()
    .map { it.trim() }
    .filter {
        it.isNotBlank() && it != "---" && !it.startsWith(">") &&
                !it.startsWith("**Full Changelog")
    }
    .map { line ->
        line.removePrefix("## ").removePrefix("# ")
            .replace(Regex("^[-*]\\s+"), "· ")
            .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
    }
    .joinToString("\n")
    .replace(Regex("\n{3,}"), "\n\n")

/** 检查结果弹窗：新版本 / 已是最新 / 检查失败三种形态（桌面的更新提示条也复用这个弹窗） */
@Composable
internal fun UpdateResultDialog(
    dark: Boolean,
    localVersion: String,
    info: UpdateChecker.ReleaseInfo?,
    error: String?,
    dlState: ApkUpdater.State,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit
) {
    val ctx = LocalContext.current
    val hasNew = info != null && UpdateChecker.isNewer(info.version, localVersion)
    DuoDialog(
        title = when {
            error != null -> Lang.s(R.string.update_check_failed)
            hasNew -> Lang.s(R.string.update_new_version, info?.version ?: "")
            else -> Lang.s(R.string.update_up_to_date)
        },
        dark = dark,
        level = 0.95f,
        opaque = true,
        onDismiss = onDismiss
    ) {
        if (error != null) {
            Text(error, fontSize = 13.sp, color = glassTextColor(dark))
            Spacer(Modifier.height(6.dp))
            Text(Lang.s(R.string.update_error_hint), fontSize = 12.sp, color = glassSubTextColor(dark))
            Spacer(Modifier.height(14.dp))
            Row {
                Spacer(Modifier.weight(1f))
                GlassPrimaryButton(Lang.s(R.string.retry), dark, onRetry)
            }
        } else if (info != null && !hasNew) {
            // 486：恢复 484 里与控制中心无关的弹窗改进：补一行居中说明，卡片不扁且说清版本号是本机的
            Column(
                Modifier.fillMaxWidth().padding(vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    Icons.Filled.CheckCircle, null,
                    tint = glassBlue, modifier = Modifier.size(30.dp)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    Lang.s(R.string.update_up_to_date_body, localVersion),
                    fontSize = 13.sp, color = glassSubTextColor(dark)
                )
            }
        } else if (info != null) {
            val rel = info
            val st = dlState
            // 说明区整体可滚动：更新说明的长度不可控（Release 正文有多长都不一定），
            // 不同机型屏幕高度又差很多，写死像素高度在长说明时会把下面的按钮顶出弹窗。
            // 底部加一层渐隐：正文停在半行时不会看着像被裁断，也提示还能往下滑。
            val notesScroll = rememberScrollState()
            val canScroll by remember { derivedStateOf { notesScroll.canScrollForward } }
            val sheetBg = if (dark) Color(0xEE1B2030) else Color(0xF5FFFFFF)
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.48f).dp)
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(notesScroll)) {
                    Text(Lang.s(R.string.update_versions, localVersion, rel.version), fontSize = 13.sp, color = glassTextColor(dark))
                    if (rel.publishedAt.isNotBlank()) {
                        Text(Lang.s(R.string.update_published, rel.publishedAt), fontSize = 11.sp, color = glassSubTextColor(dark))
                    }
                    if (rel.apkName.isNotBlank()) {
                        Text(
                            Lang.s(R.string.update_apk, rel.apkName) +
                                    if (rel.sizeText.isNotBlank()) Lang.s(R.string.update_apk_size, rel.sizeText) else "",
                            fontSize = 11.sp, color = glassSubTextColor(dark)
                        )
                    }
                    val notes = remember(rel.notes) { cleanReleaseNotes(rel.notes) }
                    if (notes.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(notes, fontSize = 12.sp, lineHeight = 17.sp, color = glassTextColor(dark))
                    }
                }
                if (canScroll) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(14.dp)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, sheetBg)))
                    )
                }
            }

            // 下载进度 / 失败原因 / 安装提示固定在说明区下面：滚动说明时不会被带走
            Spacer(Modifier.height(12.dp))
            when (st) {
                is ApkUpdater.State.Downloading -> {
                    Text(
                        Lang.s(R.string.update_downloading),
                        fontSize = 12.sp, color = glassTextColor(dark)
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (st.total > 0) Lang.s(
                            R.string.update_download_progress,
                            "%.1f".format(st.downloaded / 1024f / 1024f),
                            "%.1f".format(st.total / 1024f / 1024f),
                            "${(st.fraction * 100).toInt()}%"
                        ) else Lang.s(
                            R.string.update_download_unknown,
                            "%.1f".format(st.downloaded / 1024f / 1024f)
                        ),
                        fontSize = 11.sp, color = glassSubTextColor(dark)
                    )
                }
                is ApkUpdater.State.Failed -> {
                    Text(st.reason, fontSize = 12.sp, color = Color(0xFFD65A5A))
                }
                else -> {
                    if (hasNew && rel.apkUrl.isNotBlank()) {
                        Text(
                            Lang.s(R.string.update_install_hint),
                            fontSize = 11.sp, color = glassSubTextColor(dark)
                        )
                    }
                }
            }

            val openPage = {
                val target = rel.pageUrl.ifBlank { rel.apkUrl }
                if (!UpdateChecker.openInBrowser(ctx, target)) {
                    UpdateChecker.copy(ctx, Lang.s(R.string.clip_page_link), target)
                }
                onDismiss()
            }

            Spacer(Modifier.height(6.dp))
            // 只保留「下载并安装」这一个动作：复制链接 / 打开下载页这类次要入口对本启动器
            // 的用户没有实际用处，去掉后界面也更干净。下载中才出现「取消」。
            if (st is ApkUpdater.State.Downloading) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancelDownload) {
                        Text(Lang.s(R.string.update_download_cancel), fontSize = 12.sp, color = glassSubTextColor(dark))
                    }
                }
            } else {
                val canDownload = hasNew && rel.apkUrl.isNotBlank()
                // 主按钮独占一行整宽：不再与其它按钮抢宽度，也就不会被压成两行
                GlassPrimaryButton(
                    if (!canDownload) Lang.s(R.string.open_download_page)
                    else if (st is ApkUpdater.State.Failed) Lang.s(R.string.retry)
                    else Lang.s(R.string.update_download_install),
                    dark,
                    if (canDownload) onDownload else openPage,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun SettingSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    dark: Boolean,
    onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row {
            Text(title, fontSize = 15.sp, color = glassTextColor(dark), modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 13.sp, color = glassSubTextColor(dark))
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = glassBlue,
                inactiveTrackColor = glassTextColor(dark).copy(alpha = 0.18f)
            ),
            modifier = Modifier.height(24.dp)
        )
    }
}

@Composable
private fun SubPageFrame(title: String, dark: Boolean, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height((DuoState.cutoutPadding.coerceAtLeast(56)).dp))
        SettingsTopBar(title, dark, onBack)
        content()
    }
}

/** 用户指南的一节：# 标题 + 若干条目 */
private class GuideSection(val title: String, val lines: List<String>)

/**
 * 解析 [R.string.guide_body]：行首 `# ` 起一节，`- ` 是一条要点，其余非空行按整段收。
 *
 * 正文按「每种语言一整段文本」维护，而不是每句一条 string：
 * 加语言、改措辞都只动一处，也不会把一百多条短句塞进 strings.xml。
 */
private fun parseGuide(raw: String): List<GuideSection> {
    val out = mutableListOf<GuideSection>()
    var title = ""
    var lines = mutableListOf<String>()
    fun flush() {
        if (title.isNotEmpty() || lines.isNotEmpty()) out.add(GuideSection(title, lines.toList()))
        lines = mutableListOf()
    }
    raw.split('\n').forEach { l ->
        val line = l.trim()
        when {
            line.isEmpty() -> {}
            line.startsWith("# ") -> {
                flush()
                title = line.removePrefix("# ").trim()
            }
            line.startsWith("- ") -> lines.add(line.removePrefix("- ").trim())
            else -> lines.add(line)
        }
    }
    flush()
    return out
}

/**
 * 用户指南：设置首页最下面的固定入口。
 *
 * 只放静态说明，不带任何开关和状态，所以独立成一页最省事；
 * 文案全部走 [R.string.guide_body]，跟随界面语言（默认跟随系统）。
 */
/** 434：赞助打赏全屏页（原弹窗内容多易截断，改为整页展示；二维码不放大，居中即可） */
@Composable
private fun DonateScreen(nav: Nav, dark: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    SubPageFrame(Lang.s(R.string.donate_title), dark, onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))
            Text(
                Lang.s(R.string.donate_way1),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = glassSubTextColor(dark),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                Lang.s(R.string.donate_way2),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = glassSubTextColor(dark),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)
            )
            Spacer(Modifier.height(22.dp))
            Image(
                painterResource(R.drawable.donate_qr), null,
                modifier = Modifier
                    .size(300.dp)
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit
            )
            Spacer(Modifier.height(26.dp))
            GlassPrimaryButton(Lang.s(R.string.donate_go_wechat), dark, onClick = {
                // 微信不收外部深链：存码到相册 + 拉起微信，走 扫一扫→相册 识别
                saveDonateQrToAlbum(ctx)
                val it = ctx.packageManager.getLaunchIntentForPackage("com.tencent.mm")
                if (it == null) nav.toast(Lang.s(R.string.donate_wechat_missing))
                else {
                    runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    nav.toast(Lang.s(R.string.donate_scan_hint))
                }
            })
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun GuideScreen(dark: Boolean, onBack: () -> Unit) {
    val sections = remember { parseGuide(Lang.s(R.string.guide_body)) }
    SubPageFrame(Lang.s(R.string.guide), dark, onBack) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    Lang.s(R.string.guide_intro),
                    fontSize = 12.sp,
                    color = glassSubTextColor(dark),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            items(sections) { s -> GuideSectionCard(s, dark) }
        }
    }
}

@Composable
private fun GuideSectionCard(s: GuideSection, dark: Boolean) {
    SettingsCard(
        Modifier.fillMaxWidth().wrapContentHeight(),
        radius = 22.dp, level = 0.9f, dark = dark
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                s.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                color = glassTextColor(dark)
            )
            // 条目用小圆点领起：用「·」字符会贴到基线、像掉下来的句号，
            // 这里画一个 4dp 实心圆，和首行文字视觉居中。
            s.lines.forEach { line ->
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(
                        Modifier
                            .padding(top = 7.dp)
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(glassSubTextColor(dark).copy(alpha = 0.7f))
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(
                        line, fontSize = 13.sp, lineHeight = 19.sp,
                        color = glassSubTextColor(dark), modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/** 侧边栏编辑：条目排序 + 添加应用 / 添加操作 */
@Composable
private fun SidebarEditorScreen(dark: Boolean, onBack: () -> Unit) {
    var pickApp by remember { mutableStateOf(false) }
    var pickAction by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val items = DuoState.sidebar.toList()
    val darkFlag = dark

    SubPageFrame(Lang.s(R.string.edit_sidebar), dark, onBack) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            GlassPrimaryButton(Lang.s(R.string.add_app), dark, { pickApp = true }, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            GlassPrimaryButton(Lang.s(R.string.add_action), dark, { pickAction = true }, Modifier.weight(1f))
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(items, key = { it.key + items.indexOf(it) }) { item ->
                val index = items.indexOf(item)
                val label = if (item.type == "app") DuoState.appOf(item.value)?.label ?: item.value
                else DuoActions.of(item.value).label
                SettingsCard(Modifier.fillMaxWidth().height(62.dp), radius = 18.dp, level = 0.85f, dark = darkFlag) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}", fontSize = 13.sp, color = glassSubTextColor(darkFlag), modifier = Modifier.width(24.dp))
                        Text(label, fontSize = 15.sp, color = glassTextColor(darkFlag), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            if (index > 0) {
                                val l = DuoState.sidebar.toMutableList()
                                java.util.Collections.swap(l, index, index - 1); DuoState.setSidebar(l)
                            }
                        }) { Icon(Icons.Filled.ArrowUpward, Lang.s(R.string.move_up), tint = glassSubTextColor(darkFlag), modifier = Modifier.size(18.dp)) }
                        IconButton(onClick = {
                            if (index < DuoState.sidebar.size - 1) {
                                val l = DuoState.sidebar.toMutableList()
                                java.util.Collections.swap(l, index, index + 1); DuoState.setSidebar(l)
                            }
                        }) { Icon(Icons.Filled.ArrowDownward, Lang.s(R.string.move_down), tint = glassSubTextColor(darkFlag), modifier = Modifier.size(18.dp)) }
                        IconButton(onClick = {
                            DuoState.setSidebar(DuoState.sidebar.filterNot { it.key == item.key })
                        }) { Icon(Icons.Filled.Delete, Lang.s(R.string.remove), tint = Color(0xFFFF3B30), modifier = Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }

    if (pickApp) {
        AppPickerDialog(
            title = Lang.s(R.string.add_app_to_sidebar), dark = dark, query = query, onQuery = { query = it },
            onDismiss = { pickApp = false; query = "" },
            onPick = { pkg ->
                DuoState.sidebar.add(SidebarItem("app", pkg)); DuoState.save(); pickApp = false; query = ""
            }
        )
    }
    if (pickAction) {
        DuoDialog(Lang.s(R.string.add_action_button), dark, onDismiss = { pickAction = false }) {
            DuoActions.ALL.forEach { a ->
                MenuRow(a.icon, a.label, dark = dark) {
                    DuoState.sidebar.add(SidebarItem("action", a.id)); DuoState.save(); pickAction = false
                }
            }
        }
    }
}

@Composable
private fun GdockCustomEditorScreen(dark: Boolean, onBack: () -> Unit) {
    var pickApp by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val items = DuoState.gdockCustom.toList()
    val darkFlag = dark

    SubPageFrame(Lang.s(R.string.gdock_content_custom), dark, onBack) {
        GlassPrimaryButton(Lang.s(R.string.add_app), dark, { pickApp = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(items, key = { _, pkg -> pkg }) { i, pkg ->
                val label = DuoState.appOf(pkg)?.label ?: pkg
                SettingsCard(Modifier.fillMaxWidth().height(62.dp), radius = 18.dp, level = 0.85f, dark = darkFlag) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", fontSize = 13.sp, color = glassSubTextColor(darkFlag), modifier = Modifier.width(24.dp))
                        Text(label, fontSize = 15.sp, color = glassTextColor(darkFlag), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            if (i > 0) {
                                val l = DuoState.gdockCustom.toMutableList()
                                java.util.Collections.swap(l, i, i - 1); DuoState.applyGdockCustom(l)
                            }
                        }) { Icon(Icons.Filled.ArrowUpward, Lang.s(R.string.move_up), tint = glassSubTextColor(darkFlag), modifier = Modifier.size(18.dp)) }
                        IconButton(onClick = {
                            if (i < DuoState.gdockCustom.size - 1) {
                                val l = DuoState.gdockCustom.toMutableList()
                                java.util.Collections.swap(l, i, i + 1); DuoState.applyGdockCustom(l)
                            }
                        }) { Icon(Icons.Filled.ArrowDownward, Lang.s(R.string.move_down), tint = glassSubTextColor(darkFlag), modifier = Modifier.size(18.dp)) }
                        IconButton(onClick = {
                            DuoState.applyGdockCustom(DuoState.gdockCustom.filterNot { it == pkg })
                        }) { Icon(Icons.Filled.Delete, Lang.s(R.string.remove), tint = Color(0xFFFF3B30), modifier = Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }

    if (pickApp) {
        AppPickerDialog(
            title = Lang.s(R.string.add_app), dark = dark, query = query, onQuery = { query = it },
            onDismiss = { pickApp = false; query = "" },
            onPick = { id ->
                if (!DuoState.gdockCustom.contains(id)) DuoState.applyGdockCustom(DuoState.gdockCustom + id)
                pickApp = false; query = ""
            }
        )
    }
}

@Composable
private fun AppPickerDialog(
    title: String,
    dark: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    val apps = DuoState.visibleApps().filter {
        query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true)
    }
    DuoDialog(title, dark, level = 0.9f, opaque = true, onDismiss = onDismiss) {
        SettingsCard(Modifier.fillMaxWidth().height(40.dp), radius = 12.dp, level = 0.8f, dark = dark) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(Lang.s(R.string.search_apps), fontSize = 13.sp, color = glassSubTextColor(dark))
                        BasicTextField(
                            query, onQuery, singleLine = true,
                            textStyle = TextStyle(fontSize = 13.sp, color = glassTextColor(dark)),
                            cursorBrush = SolidColor(glassBlue), modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    apps.forEach { app ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable { onPick(app.id) }
                                .padding(vertical = 9.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                painter = rememberDrawablePainter(rememberAppIcon(app)), contentDescription = null,
                                modifier = Modifier.size(32.dp).clip(squircle(24))
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, fontSize = 14.sp, color = glassTextColor(dark), maxLines = 1)
                                Text(app.packageName, fontSize = 10.sp, color = glassSubTextColor(dark), maxLines = 1)
                            }
                            Icon(Icons.Filled.Add, null, tint = glassSubTextColor(dark), modifier = Modifier.size(18.dp))
                        }
                    }
                }
        }
}

/** 待改名 / 待新建的输入框目标：id 为空表示新建 */
private data class CategoryNameEdit(val id: String?, val initial: String)

/**
 * 分类管理：
 * ① 分类本身——新建、改名、删除；
 * ② 逐应用指定分类。
 *
 * 内置分类删除是软删除（只不再显示，不碰应用），该分类下的应用会落到资源库的「其他」卡；
 * 自建分类删除后，原本手动归到它下面的应用会回到跟随智能分类。
 */
@Composable
private fun CategoryEditorScreen(dark: Boolean, onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<AppInfo?>(null) }
    var nameEdit by remember { mutableStateOf<CategoryNameEdit?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var dupWarning by remember { mutableStateOf(false) }
    val cats = DuoState.categoryList()
    val apps = DuoState.apps.filter { it.packageName != DuoState.selfPackage }
        .filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }

    SubPageFrame(Lang.s(R.string.manage_categories), dark, onBack) {
        // 分类和应用列表放进**同一个** LazyColumn：原来上半段固定 240dp 内部滚动、
        // 下半段再挂一个列表，两块互不相干，手机上下面那块被压得只剩一两行，翻不动。
        // 现在整页一条滚动，滑到底自然就是「为应用指定分类」那一段。
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "newCat") {
                GlassPrimaryButton(
                    Lang.s(R.string.new_category), dark,
                    { dupWarning = false; nameEdit = CategoryNameEdit(null, "") },
                    Modifier.fillMaxWidth()
                )
            }

            items(cats, key = { "cat_" + it.first }) { (id, name) ->
                SettingsCard(Modifier.fillMaxWidth().height(52.dp), radius = 14.dp, level = 0.8f, dark = dark) {
                    Row(
                        Modifier.fillMaxSize().padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            name, fontSize = 14.sp, color = glassTextColor(dark),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            Lang.s(R.string.app_count, DuoState.categoryAppCount(id)),
                            fontSize = 11.sp, color = glassSubTextColor(dark)
                        )
                        IconButton(
                            onClick = { dupWarning = false; nameEdit = CategoryNameEdit(id, name) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Filled.Edit, Lang.s(R.string.rename_category),
                                tint = glassSubTextColor(dark), modifier = Modifier.size(17.dp))
                        }
                        IconButton(onClick = { deleting = id }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Filled.Delete, Lang.s(R.string.delete_category),
                                tint = Color(0xFFFF3B30).copy(alpha = 0.9f), modifier = Modifier.size(17.dp))
                        }
                    }
                }
            }

            // 内置分类删掉后还能一键找回：它们只是不再显示，数据一直都在
            if (DuoState.hiddenCategories.isNotEmpty()) {
                item(key = "restore") {
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { DuoState.restoreBuiltinCategories() }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Restore, null, tint = glassBlue, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            Lang.s(R.string.restore_deleted_categories, DuoState.hiddenCategories.size),
                            fontSize = 12.sp, color = glassBlue
                        )
                    }
                }
            }

            item(key = "hint") {
                Text(
                    Lang.s(R.string.cat_assign_hint),
                    fontSize = 12.sp, color = glassSubTextColor(dark),
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp)
                )
            }

            item(key = "search") {
                SettingsCard(Modifier.fillMaxWidth().height(42.dp), radius = 14.dp, level = 0.85f, dark = dark) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(Lang.s(R.string.search_apps), fontSize = 13.sp, color = glassSubTextColor(dark))
                        BasicTextField(
                            query, { query = it }, singleLine = true,
                            textStyle = TextStyle(fontSize = 14.sp, color = glassTextColor(dark)),
                            cursorBrush = SolidColor(glassBlue), modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            items(apps, key = { it.id }) { app ->
                SettingsCard(Modifier.fillMaxWidth().height(58.dp), radius = 16.dp, level = 0.8f, dark = dark) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(rememberDrawablePainter(rememberAppIcon(app)), null, Modifier.size(34.dp).clip(squircle(24)))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, fontSize = 14.sp, color = glassTextColor(dark), maxLines = 1)
                            Text(
                                if (DuoState.categoryOverride.containsKey(app.id)) Lang.s(R.string.manual_category)
                                else if (DuoState.smartCategory) Lang.s(R.string.smart_category_switch) else Lang.s(R.string.uncategorized),
                                fontSize = 10.sp, color = glassSubTextColor(dark)
                            )
                        }
                        Text(categoryName(DuoState.categoryOf(app)), fontSize = 12.sp, color = glassBlue)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark), modifier = Modifier.size(18.dp)
                            .clickable { editing = app })
                    }
                }
            }
        }
    }

    // 新建 / 改名
    nameEdit?.let { target ->
        var name by remember(target) { mutableStateOf(target.initial) }
        DuoDialog(
            if (target.id == null) Lang.s(R.string.new_category) else Lang.s(R.string.rename_category),
            dark,
            onDismiss = { nameEdit = null; dupWarning = false }
        ) {
            BasicTextField(
                name, { name = it; dupWarning = false }, singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = glassTextColor(dark)),
                cursorBrush = SolidColor(glassBlue),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(glassTextColor(dark).copy(alpha = 0.12f)).padding(10.dp)
            )
            if (dupWarning) {
                Text(
                    Lang.s(R.string.cat_dup_name), fontSize = 11.sp, color = Color(0xFFFF3B30),
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            MenuRow(Icons.Filled.Check, Lang.s(R.string.save), dark = dark) {
                val n = name.trim()
                when {
                    n.isEmpty() -> Unit
                    DuoState.isDuplicateCategoryName(n, target.id) -> dupWarning = true
                    target.id == null -> { DuoState.addCategory(n); nameEdit = null }
                    else -> { DuoState.renameCategory(target.id, n); nameEdit = null }
                }
            }
            MenuRow(Icons.Filled.Close, Lang.s(R.string.cancel), dark = dark) {
                nameEdit = null; dupWarning = false
            }
        }
    }

    // 删除确认
    deleting?.let { id ->
        DuoDialog(
            Lang.s(R.string.delete_category), dark,
            onDismiss = { deleting = null }
        ) {
            Text(
                Lang.s(R.string.delete_category_confirm, DuoState.categoryDisplayName(id)),
                fontSize = 13.sp, color = glassSubTextColor(dark),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
            Spacer(Modifier.height(10.dp))
            MenuRow(Icons.Filled.Delete, Lang.s(R.string.delete_category), danger = true, dark = dark) {
                DuoState.deleteCategory(id)
                deleting = null
            }
            MenuRow(Icons.Filled.Close, Lang.s(R.string.cancel), dark = dark) { deleting = null }
        }
    }

    editing?.let { app ->
        DuoDialog(Lang.s(R.string.cat_of_app, app.label), dark, onDismiss = { editing = null }) {
            MenuRow(Icons.Filled.AutoAwesome, Lang.s(R.string.follow_smart_category), dark = dark) {
                DuoState.setCategory(app.id, null); editing = null
            }
            DuoState.categoryList().forEach { (id, name) ->
                MenuRow(Icons.Filled.Category, name, dark = dark) {
                    DuoState.setCategory(app.id, id); editing = null
                }
            }
        }
    }
}

/** 隐藏应用管理 */
@Composable
private fun HiddenEditorScreen(dark: Boolean, onBack: () -> Unit) {
    var pickApp by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    SubPageFrame(Lang.s(R.string.hide_app), dark, onBack) {
        GlassPrimaryButton(Lang.s(R.string.hide_one_app), dark, { pickApp = true },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Spacer(Modifier.height(12.dp))
        if (DuoState.hidden.isEmpty()) {
            Text(Lang.s(R.string.no_hidden_apps), fontSize = 13.sp, color = glassSubTextColor(dark),
                modifier = Modifier.padding(horizontal = 20.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(DuoState.hidden.toList(), key = { it }) { pkg ->
                val app = DuoState.appOf(pkg)
                SettingsCard(Modifier.fillMaxWidth().height(58.dp), radius = 16.dp, level = 0.8f, dark = dark) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (app != null) Image(rememberDrawablePainter(rememberAppIcon(app)), null, Modifier.size(32.dp).clip(squircle(24)))
                        Spacer(Modifier.width(12.dp))
                        Text(app?.label ?: pkg, fontSize = 14.sp, color = glassTextColor(dark), modifier = Modifier.weight(1f))
                        Text(Lang.s(R.string.unhide), fontSize = 12.sp, color = glassBlue,
                            modifier = Modifier.clickable { DuoState.unhideApp(pkg) })
                    }
                }
            }
        }
    }
    if (pickApp) {
        AppPickerDialog(Lang.s(R.string.hide_app), dark, query, { query = it }, { pickApp = false; query = "" }) { pkg ->
            DuoState.hideApp(pkg); pickApp = false; query = ""
        }
    }
}

/**
 * 桌面图标批量编辑：添加与清除共用一套 UI，只差候选项、文案和落盘动作。
 *
 * 刻意**不放搜索输入框** —— 设置浮层里挂输入框会重新引入第三方输入法会话残留
 * 的问题（搜索页 / 资源库那轮刚修好），这里靠「全选 / 反选 + 滚动列表」足够。
 *
 * 清除属于破坏性操作（虽然不卸载应用），比添加多一步确认弹窗。
 */
private enum class BatchMode { ADD, REMOVE }

@Composable
private fun BatchEditScreen(mode: BatchMode, nav: Nav, dark: Boolean, onBack: () -> Unit) {
    val adding = mode == BatchMode.ADD
    // 直接读 state list：应用列表异步加载完成、或主屏改动后会自动重组
    val candidates = if (adding) {
        DuoState.visibleApps()
            .filter { !DuoState.homeApps.contains(it.id) }
            .sortedBy { it.label.lowercase() }
    } else {
        DuoState.homeApps.mapNotNull { DuoState.appOf(it) }
            .filter { !DuoState.hidden.contains(it.id) }
            .sortedBy { it.label.lowercase() }
    }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var askConfirm by remember { mutableStateOf(false) }
    val allIds = candidates.map { it.id }.toSet()
    // 候选列表变了（例如应用被卸载）时，把已失效的勾选项自动过滤掉
    val active = selected.intersect(allIds)

    SubPageFrame(
        Lang.s(if (adding) R.string.batch_add_title else R.string.batch_remove_title),
        dark, onBack
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                Lang.s(R.string.batch_add_selected, active.size),
                fontSize = 13.sp, color = glassSubTextColor(dark),
                modifier = Modifier.weight(1f)
            )
            Text(
                Lang.s(R.string.batch_add_select_all), fontSize = 13.sp, color = glassBlue,
                modifier = Modifier.clickable { selected = allIds }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Text(
                Lang.s(R.string.batch_add_invert), fontSize = 13.sp, color = glassBlue,
                modifier = Modifier.clickable { selected = allIds - active }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
        if (!adding) {
            Text(
                Lang.s(R.string.batch_remove_note),
                fontSize = 11.sp, color = glassSubTextColor(dark),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
            )
        }
        if (candidates.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    Lang.s(if (adding) R.string.batch_add_empty else R.string.batch_remove_empty),
                    fontSize = 14.sp, color = glassSubTextColor(dark)
                )
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(candidates, key = { it.id }) { app ->
                    val checked = active.contains(app.id)
                    SettingsCard(
                        Modifier.fillMaxWidth().height(60.dp),
                        radius = 16.dp, level = 0.8f, dark = dark
                    ) {
                        Row(
                            Modifier.fillMaxSize()
                                .clickable {
                                    selected = if (checked) active - app.id
                                    else active + setOf(app.id)
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                rememberDrawablePainter(rememberAppIcon(app)), null,
                                Modifier.size(32.dp).clip(squircle(24))
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                app.label, fontSize = 14.sp, color = glassTextColor(dark),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { on ->
                                    selected = if (on) active + setOf(app.id) else active - app.id
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = glassBlue,
                                    uncheckedColor = glassSubTextColor(dark),
                                    checkmarkColor = Color.White
                                )
                            )
                        }
                    }
                }
            }
        }
        GlassPrimaryButton(
            Lang.s(
                if (adding) R.string.batch_add_confirm else R.string.batch_remove_confirm,
                active.size
            ),
            dark,
            {
                if (active.isEmpty()) return@GlassPrimaryButton
                if (adding) {
                    val n = active.size
                    DuoState.addHomeBatch(active)
                    nav.toast(Lang.s(R.string.batch_add_done, n))
                    onBack()
                } else {
                    askConfirm = true
                }
            },
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .alpha(if (active.isEmpty()) 0.5f else 1f)
        )
    }

    // 清除前确认一次：避免误触「全选 → 移除」把桌面清空
    if (askConfirm) {
        DuoDialog(
            Lang.s(R.string.batch_remove_dialog_title), dark, opaque = true,
            onDismiss = { askConfirm = false }
        ) {
            Text(
                Lang.s(R.string.batch_remove_dialog_body, active.size),
                fontSize = 13.sp, color = glassTextColor(dark)
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { askConfirm = false }) {
                    Text(Lang.s(R.string.cancel), fontSize = 13.sp, color = glassSubTextColor(dark))
                }
                Spacer(Modifier.weight(1f))
                GlassPrimaryButton(Lang.s(R.string.batch_remove_ok), dark, onClick = {
                    val n = active.size
                    DuoState.removeHomeBatch(active)
                    askConfirm = false
                    nav.toast(Lang.s(R.string.batch_remove_done, n))
                    onBack()
                })
            }
        }
    }
}

/** 角标可选颜色：iOS 系统色为主，够用且互不撞色 */
private val BADGE_COLORS = listOf(
    R.string.badge_red to DuoState.IOS_RED,
    R.string.badge_pink to 0xFFFF2D55.toInt(),
    R.string.badge_orange to 0xFFFF9500.toInt(),
    R.string.badge_green to 0xFF34C759.toInt(),
    R.string.badge_blue to 0xFF007AFF.toInt(),
    R.string.badge_purple to 0xFFAF52DE.toInt(),
    R.string.badge_graphite to 0xFF48484A.toInt(),
    R.string.badge_black to 0xFF1C1C1E.toInt()
)

/** 角标颜色选择：一排圆形色块，选中的显示白勾 */
@Composable
private fun BadgeColorRow(dark: Boolean, current: Int, onPick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.s(R.string.badge_color), fontSize = 15.sp, color = glassTextColor(dark), modifier = Modifier.weight(1f))
            Text(
                BADGE_COLORS.firstOrNull { it.second == current }?.first?.let { Lang.s(it) }
                    ?: Lang.s(R.string.color_custom),
                fontSize = 12.sp, color = glassSubTextColor(dark)
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            BADGE_COLORS.forEach { (nameRes, argb) ->
                val on = argb == current
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (on) 2.5.dp else 1.dp,
                            color = glassTextColor(dark).copy(alpha = if (on) 0.55f else 0.15f),
                            shape = CircleShape
                        )
                        .clickable { onPick(argb) },
                    contentAlignment = Alignment.Center
                ) {
                    if (on) Icon(Icons.Filled.Check, Lang.s(nameRes), tint = Color.White, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

/* ────────────────────────── 快捷键设置 ────────────────────────── */

/**
 * 键盘快捷键设置。
 *
 * 两块内容：
 *  ① 系统原生快捷键页 —— 字母键的短按 / 长按由系统管理，这里负责跳过去，
 *     返回时把系统页上的字母绑定读回来，按短按 / 长按分别展示。
 *  ② 桌面字母键快捷键 —— 启动器自己拦 KeyEvent，短按 / 长按各绑一个应用或系统动作，
 *     分身应用直接混在应用列表里可选，不需要「分身 N」中转。
 */
@Composable
private fun ShortcutSettingsScreen(nav: Nav, dark: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    DuoState.init(ctx)

    // 本机有没有 Agui 那套系统快捷键页（Titan 系列有，Q25 / 雷火 M1 这类复刻机没有）。
    // 没有就只显示启动器自己的能力，别摆一个点了没反应的入口。
    val hasSysShortcuts = remember { ShortcutManager.hasSystemSupport(ctx) }

    var refresh by remember { mutableStateOf(0) }
    /** 正在指派目标的字母键 + 触发方式；null 表示没开弹窗 */
    var editing by remember { mutableStateOf<Pair<Int, LetterKeys.Press>?>(null) }

    /**
     * 系统里「这个字母键」有没有占用，不分短按长按：字母 → (档位 → 目标名)。
     *
     * WindowManager 只要在某个字母键上配了任意一档，就会在 interceptKeyBeforeQueueing
     * 把这个键整个吞掉（日志 `ShortcutFuncCtrl ... consumed`），启动器的无障碍按键过滤器
     * 根本收不到，短按长按都不生效。所以判断「会不会被系统吃掉」必须看两档的合集。
     */
    val sysAll = DuoState.systemLetterShortcuts.entries
        .groupBy({ it.key.substringBefore('/') }, { it.key.substringAfter('/') to it.value })

    // 从系统快捷键页返回时刷新（用户可能刚在里面改了绑定）
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(bottom = 28.dp)
    ) {
        // 473：顶部补挖孔让位，与 SubPageFrame 系子页一致
        Spacer(Modifier.height((DuoState.cutoutPadding.coerceAtLeast(56)).dp))
        SettingsTopBar(Lang.s(R.string.shortcut_settings), dark, onBack)

        // ① 系统原生设置（只有带 Agui 系统快捷键的机型才有这一页）
        if (hasSysShortcuts) {
            Spacer(Modifier.height(6.dp))
            SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 22.dp, level = 0.9f, dark = dark) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        Lang.s(R.string.shortcut_native_title),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = glassTextColor(dark)
                    )
                    Text(
                        Lang.s(R.string.shortcut_native_desc),
                        fontSize = 12.sp, color = glassSubTextColor(dark),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (!ShortcutManager.openLetterShortcutPage(ctx)) {
                                nav.toast(Lang.s(R.string.shortcut_native_missing))
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(Lang.s(R.string.shortcut_native_open), fontSize = 14.sp) }
                }
            }
        }

        // ② 桌面字母键：短按 / 长按分开设置，目标可以是应用或系统动作
        SectionTitle(Lang.s(R.string.letter_keys_title), dark)
        var press by remember { mutableStateOf(LetterKeys.Press.LONG) }
        SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 22.dp, level = 0.9f, dark = dark) {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(
                    Lang.s(R.string.letter_keys_desc),
                    fontSize = 12.sp, color = glassSubTextColor(dark),
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(Modifier.height(10.dp))
                // iter24：非桌面短按 / 长按独立开关
                SettingToggle(
                    Lang.s(R.string.letter_offhome_short),
                    Lang.s(R.string.letter_offhome_short_desc),
                    DuoState.letterOffHomeShort, dark
                ) { DuoState.letterOffHomeShort = it; DuoState.save() }
                SettingToggle(
                    Lang.s(R.string.letter_offhome_long),
                    Lang.s(R.string.letter_offhome_long_desc),
                    DuoState.letterOffHomeLong, dark
                ) { DuoState.letterOffHomeLong = it; DuoState.save() }
                Spacer(Modifier.height(6.dp))
                // 短按 / 长按切换，和系统页一致
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(glassSubTextColor(dark).copy(alpha = 0.10f)),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(LetterKeys.Press.SHORT, LetterKeys.Press.LONG).forEach { p ->
                        val on = press == p
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                .background(if (on) glassBlue.copy(alpha = 0.28f) else Color.Transparent)
                                .clickable { press = p }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                Lang.s(if (p == LetterKeys.Press.SHORT)
                                    R.string.shortcut_short_press else R.string.shortcut_long_press),
                                fontSize = 13.sp,
                                color = if (on) glassBlue else glassSubTextColor(dark),
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                val map = remember(press, refresh) { LetterKeys.mapOf(press).toMap() }
                // 系统页里配置的字母键（当前短按 / 长按），直接画进对应的按键格子里。
                // 直接读 SnapshotStateMap：无障碍从系统页读回新数据后会自动重组。
                val sysPress = if (press == LetterKeys.Press.SHORT) "short" else "long"
                // 没有系统快捷键页的机型不做红框标记，格子只反映启动器自己的绑定
                val sysMap = if (!hasSysShortcuts) emptyMap() else
                    DuoState.systemLetterShortcuts.entries
                        .filter { it.key.endsWith("/$sysPress") }
                        .associate { it.key.substringBefore('/') to it.value }
                // 系统里「这个字母键」有没有占用（不分短按长按）：
                // WindowManager 只要在该键上配了任意一档，就会在 interceptKeyBeforeQueueing
                // 把整个按键吞掉，启动器的无障碍按键过滤器根本收不到，两档都无效。
                LetterKeyGrid(
                    dark = dark, nav = nav, map = map, sysMap = sysMap, sysAll = sysAll, press = press
                ) { editing = it to press }

                Spacer(Modifier.height(10.dp))
                when {
                    !hasSysShortcuts -> Text(
                        Lang.s(R.string.sys_letters_nosys),
                        fontSize = 11.sp, color = glassSubTextColor(dark),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                    )

                    sysMap.isEmpty() -> Text(
                        Lang.s(R.string.sys_letters_empty),
                        fontSize = 11.sp, color = glassSubTextColor(dark),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                    )

                    else -> Text(
                        Lang.s(R.string.sys_letters_in_grid),
                        fontSize = 11.sp, color = glassSubTextColor(dark),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                    )
                }
                // 只在真有「桌面绑了、系统也占了」的键时才多这一行，平时不啰嗦
                if (LetterKeys.CODES.any { code ->
                        map[code.toString()] != null && sysAll[LetterKeys.label(code)] != null
                    }
                ) {
                    Text(
                        Lang.s(R.string.letter_keys_sys_shadowed),
                        fontSize = 11.sp, color = Color(0xFFFFB454),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                    )
                }
                if (hasSysShortcuts) {
                    TextButton(
                        onClick = {
                            if (!ShortcutManager.openLetterShortcutPage(ctx)) {
                                nav.toast(Lang.s(R.string.shortcut_native_missing))
                            }
                        },
                        modifier = Modifier.padding(horizontal = 10.dp)
                    ) { Text(Lang.s(R.string.sys_letters_open), fontSize = 12.sp) }
                }

                if (!DuoLockService.isConnected()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            Lang.s(R.string.letter_keys_need_service),
                            fontSize = 11.sp, color = Color(0xFFFFB454), modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { ScreenOff.openServiceSettings(ctx) }) {
                            Text(Lang.s(R.string.letter_keys_open_service), fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            Lang.s(if (hasSysShortcuts) R.string.letter_keys_footer else R.string.letter_keys_footer_nosys),
            fontSize = 11.sp, color = glassSubTextColor(dark),
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    }

    editing?.let { (code, p) ->
        LetterKeyDialog(
            nav = nav, dark = dark, code = code, press = p, apps = DuoState.apps,
            sysBindings = sysAll[LetterKeys.label(code)].orEmpty().toMap(),
            onDismiss = { editing = null },
            onPicked = { refresh++; editing = null }
        )
    }
}

/**
 * A–Z 的字母键网格（数字行已去掉，见 [LetterKeys.CODES]）。
 *
 * 格子里的内容按来源区分：
 *  ① 启动器里设置的快捷键（应用 / 系统动作）—— **蓝框**，点一下改绑；
 *  ② 只在系统按键设置里配的 —— **红框**，点一下直接跳到系统按键页去改，
 *     长按仍可给这个键补一个启动器快捷键；
 *  ③ 都没设 —— 只显示字母。
 *
 * 系统里只要在这个键上配了任意一档（短按或长按），WindowManager 就会在
 * interceptKeyBeforeQueueing 把整个按键吞掉——启动器的无障碍按键过滤器收不到，
 * 两档都不会触发。这种「桌面也绑了、但被系统吃掉」的格子用**橙框 + 橙点**标出来，
 * 别让人以为设置坏了（2026-11-27 齐老师反馈短按 F 无效，就是这个原因）。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LetterKeyGrid(
    dark: Boolean,
    nav: Nav,
    map: Map<String, String>,
    sysMap: Map<String, String>,
    sysAll: Map<String, List<Pair<String, String>>>,
    press: LetterKeys.Press,
    onPick: (Int) -> Unit
) {
    val ctx = LocalContext.current
    val sysRed = Color(0xFFFF3B30)
    val sysOrange = Color(0xFFFFB454)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        LetterKeys.CODES.chunked(7).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { code ->
                    val target = map[code.toString()]
                    val label = LetterKeys.label(code)
                    val sysTitle = sysMap[label]
                    val sysOther = sysAll[label]
                    val shadowed = target != null && sysOther != null
                    val app = target?.let { t ->
                        ShortcutActions.idOf(t)?.let { null } ?: DuoState.appOf(t)
                    }
                    val action = target?.let { t -> ShortcutActions.idOf(t)?.let { ShortcutActions.find(it) } }
                    val sysApp = sysTitle?.let { title ->
                        DuoState.apps.firstOrNull { it.label.equals(title, ignoreCase = true) }
                    }
                    val systemOnly = target == null && sysTitle != null
                    val boxBorder = when {
                        shadowed -> 1.5.dp to sysOrange.copy(alpha = 0.85f)
                        target != null -> 1.dp to glassBlue.copy(alpha = 0.70f)
                        sysTitle != null -> 1.5.dp to sysRed.copy(alpha = 0.75f)
                        else -> 1.dp to Color.Transparent
                    }
                    Box(
                        Modifier.weight(1f).height(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    shadowed -> sysOrange.copy(alpha = 0.14f)
                                    target != null -> glassBlue.copy(alpha = 0.20f)
                                    sysTitle != null -> sysRed.copy(alpha = 0.12f)
                                    else -> glassSubTextColor(dark).copy(alpha = 0.10f)
                                }
                            )
                            .border(boxBorder.first, boxBorder.second, RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = {
                                    // 只有系统里配的键：直接进系统那张「键盘快捷方式」列表页，
                                    // 对齐短按/长按并定位到该字母（改绑定、删绑定都在这一页）
                                    if (systemOnly) {
                                        val ok = ShortcutManager.openKeyboardShortcuts(
                                            ctx, label.firstOrNull(), press == LetterKeys.Press.LONG
                                        )
                                        if (!ok) nav.toast(Lang.s(R.string.shortcut_native_missing))
                                    } else onPick(code)
                                },
                                onLongClick = { if (systemOnly) onPick(code) else Unit }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            app != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Image(
                                    rememberDrawablePainter(rememberAppIcon(app)), null,
                                    Modifier.size(22.dp).clip(squircle(20))
                                )
                                Text(
                                    label, fontSize = 9.sp,
                                    color = if (shadowed) sysOrange else glassSubTextColor(dark)
                                )
                            }

                            action != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Filled.PowerSettingsNew, null,
                                    tint = if (shadowed) sysOrange else glassBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    label, fontSize = 9.sp,
                                    color = if (shadowed) sysOrange else glassSubTextColor(dark)
                                )
                            }

                            sysApp != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Image(
                                    rememberDrawablePainter(rememberAppIcon(sysApp)), null,
                                    Modifier.size(20.dp).clip(squircle(20))
                                )
                                Text(label, fontSize = 9.sp, color = sysRed)
                            }

                            sysTitle != null -> Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 2.dp)
                            ) {
                                Text(label, fontSize = 11.sp, color = sysRed)
                                Text(
                                    sysTitle, fontSize = 7.sp, color = glassSubTextColor(dark),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }

                            else -> Text(label, fontSize = 14.sp, color = glassSubTextColor(dark))
                        }
                        // 橙点 = 桌面这条被系统吃掉了（不生效）；红点 = 系统里也配了同一档，桌面仍然生效
                        if (shadowed) {
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(5.dp)
                                    .clip(CircleShape).background(sysOrange)
                            )
                        } else if (target != null && sysTitle != null) {
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(4.dp)
                                    .clip(CircleShape).background(sysRed)
                            )
                        }
                    }
                }
                repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

/** 给某个字母键的短按 / 长按指定应用或系统动作 */
@Composable
private fun LetterKeyDialog(
    nav: Nav,
    dark: Boolean,
    code: Int,
    press: LetterKeys.Press,
    apps: List<AppInfo>,
    /** 这个字母键在系统按键设置里的占用情况（档位 → 目标名）；空 = 系统没占 */
    sysBindings: Map<String, String> = emptyMap(),
    onDismiss: () -> Unit,
    onPicked: () -> Unit
) {
    val ctx = LocalContext.current
    val label = LetterKeys.label(code)
    val current = LetterKeys.targetOf(code, press)
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val pressLabel = Lang.s(if (press == LetterKeys.Press.SHORT)
        R.string.shortcut_short_press else R.string.shortcut_long_press)

    DuoDialog(Lang.s(R.string.letter_keys_pick_title, label, pressLabel), dark, onDismiss) {
        // 整块内容统一滚动：带橙色提示的弹窗比平时高一大截，原来只给列表区限高，
        // 结果「去系统里清除」「取消」被挤出可点范围——点了只关弹窗、不跳转
        // （2026-11-27 齐老师反馈）。现在所有内容一起滚，任何一项都拿得到正常高度。
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = (screenH.dp * 0.64f).coerceAtLeast(200.dp))
                .verticalScroll(rememberScrollState())
        ) {
            // 系统里占了这个键：先说清楚，否则选完发现没反应，只会以为功能坏了
            if (sysBindings.isNotEmpty()) {
                val sysDesc = listOf("short", "long", "double").mapNotNull { k ->
                    sysBindings[k]?.let { title ->
                        Lang.s(
                            R.string.letter_key_sys_item,
                            Lang.s(
                                when (k) {
                                    "short" -> R.string.shortcut_short_press
                                    "long" -> R.string.shortcut_long_press
                                    else -> R.string.shortcut_double_press
                                }
                            ),
                            title
                        )
                    }
                }.joinToString("、")
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFFFB454).copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        Lang.s(R.string.letter_key_sys_block, sysDesc),
                        fontSize = 12.sp, color = Color(0xFFFFB454)
                    )
                    TextButton(
                        onClick = {
                            android.util.Log.d("DuoSysKeys", "sys-clear tap letter=$label long=${sysBindings.containsKey("long")}")
                            val ok = ShortcutManager.openKeyboardShortcuts(
                                ctx, label.firstOrNull(), sysBindings.containsKey("long")
                            )
                            android.util.Log.d("DuoSysKeys", "sys-clear open ok=$ok")
                            if (!ok) nav.toast(Lang.s(R.string.shortcut_native_missing))
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                    ) { Text(Lang.s(R.string.letter_key_sys_clear), fontSize = 13.sp) }
                }
            }
            if (current != null) {
                TextButton(onClick = {
                    LetterKeys.clear(code, press)
                    nav.toast(Lang.s(R.string.letter_keys_cleared, label))
                    onPicked()
                }) { Text(Lang.s(R.string.letter_key_clear), color = Color(0xFFFF6B6B), fontSize = 13.sp) }
                Spacer(Modifier.height(6.dp))
            }
            // 系统动作（无权限要求的一组）
            SectionTitle(Lang.s(R.string.letter_actions_title), dark)
            ShortcutActions.ALL.forEach { action ->
                val target = ShortcutActions.encode(action.id)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable {
                            LetterKeys.assign(code, press, target)
                            nav.toast(Lang.s(R.string.letter_keys_saved, label, Lang.s(action.labelRes)))
                            onPicked()
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(32.dp).clip(squircle(24))
                            .background(glassBlue.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.PowerSettingsNew, null, tint = glassBlue, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(Lang.s(action.labelRes), fontSize = 14.sp, color = glassTextColor(dark), maxLines = 1)
                        Text(Lang.s(action.descRes), fontSize = 10.sp, color = glassSubTextColor(dark), maxLines = 1)
                    }
                    if (current == target) {
                        Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(18.dp))
                    }
                }
            }
            // 应用（含分身）
            SectionTitle(Lang.s(R.string.letter_apps_title), dark)
            apps.forEach { app ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable {
                            LetterKeys.assign(code, press, app.id)
                            nav.toast(Lang.s(R.string.letter_keys_saved, label, app.label))
                            onPicked()
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        rememberDrawablePainter(rememberAppIcon(app)), null,
                        Modifier.size(32.dp).clip(squircle(24))
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, fontSize = 14.sp, color = glassTextColor(dark),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(app.packageName, fontSize = 10.sp, color = glassSubTextColor(dark),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (current == app.id) {
                        Icon(Icons.Filled.Check, null, tint = glassBlue, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text(Lang.s(R.string.cancel)) }
        }
    }
}


// 400：信号左侧图标选择器的单元格
@Composable
private fun MarkTile(label: String, icon: Painter?, selected: Boolean, dark: Boolean, isUpload: Boolean = false, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) glassBlue.copy(alpha = 0.30f) else glassTextColor(dark).copy(alpha = 0.08f))
            .border(1.dp, if (selected) glassBlue else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 2.dp)
    ) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            when {
                icon != null -> Image(
                    icon, contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    colorFilter = ColorFilter.tint(if (dark) Color.White else Color.Black, BlendMode.SrcIn)
                )
                isUpload -> Text("+", fontSize = 26.sp, color = if (dark) Color.White else Color.Black)
                else -> Text("✕", fontSize = 16.sp, color = if (dark) Color.White else Color.Black)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) Color.White else glassTextColor(dark)
        )
    }
}

// ── 489 iter3：状态栏 tab 拆四子项——模块环境/应用内/系统/桌面，各自独立探测模块状态 ──

private class ModEnvHolder(
    val installed: MutableState<Boolean>,
    val outdated: MutableState<Boolean>,
    val rootOk: MutableState<Boolean?>,
    val ctx: Context,
)

@Composable
private fun rememberModEnv(): ModEnvHolder {
    val ctx = LocalContext.current
    val installed = remember { mutableStateOf(false) }
    val outdated = remember { mutableStateOf(false) }
    val rootOk = remember { mutableStateOf<Boolean?>(null) }
    val modLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(modLifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                installed.value = com.duolauncher.util.DuoStatusModule.isInstalled(ctx)
                outdated.value = com.duolauncher.util.DuoStatusModule.isOutdated(ctx)
            }
        }
        modLifecycle.addObserver(obs)
        onDispose { modLifecycle.removeObserver(obs) }
    }
    val envHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(Unit) {
        Thread {
            val r = com.duolauncher.util.DuoStatusModule.rootAvailable()
            val inst = com.duolauncher.util.DuoStatusModule.isInstalled(ctx)
            val out = com.duolauncher.util.DuoStatusModule.isOutdated(ctx)
            envHandler.post {
                rootOk.value = r
                installed.value = inst
                outdated.value = out
            }
        }.start()
        onDispose { }
    }
    return ModEnvHolder(installed, outdated, rootOk, ctx)
}

@Composable
private fun ModuleMissingCard(dark: Boolean) {
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 6.dp)) {
            SettingRow(Lang.s(R.string.duo_module_env), Lang.s(R.string.mod_env_not_installed), dark, divider = false)
        }
    }
}
