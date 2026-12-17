package com.duolauncher.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.util.Lang

/**
 * 408：首次启动向导（操作引导）。
 *
 * 四步：欢迎 → 设为默认桌面 → 可选权限 → 手势速查。每步都可跳过，
 * 完成或跳过后写 DuoState.onboardingDone=true，不再自动出现；
 * 设置页保留「再看一次」入口。
 *
 * 老用户（已有存档）在 DuoState.load 里按「有档即完成」处理，不会被向导打扰。
 *
 * 408 修订：整页改成与设置页一致的 iOS 设置风（实心底色 + 不透明圆角卡片 +
 * 圆形返回钮 + 图标色块行），不再单独走深色玻璃。
 */

/** 当前是否已是系统默认桌面 */
private fun isDefaultHome(ctx: Context): Boolean = runCatching {
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    ctx.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName == ctx.packageName
}.getOrDefault(false)

/** 通知使用权是否已授予本应用（与 DuoNotificationListener 的检测方式一致） */
private fun notifListenerGranted(ctx: Context): Boolean = runCatching {
    val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
    flat.split(':').any { it.contains(ctx.packageName) }
}.getOrDefault(false)

/** 一行「图标色块 + 标题 + 说明」条目 */
private class OnbEntry(
    val icon: ImageVector,
    val tint: Color,
    val titleRes: Int,
    val descRes: Int
)

@Composable
fun OnboardingScreen(dark: Boolean, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(0) }
    // 从系统设置页返回后刷新各项状态（默认桌面 / 权限）
    val resumed = rememberWindowResumed()

    fun finishWizard() {
        DuoState.onboardingDone = true
        DuoState.save()
        onFinish()
    }

    Column(
        Modifier
            .fillMaxSize()
            // iOS 设置风：整页实心底色，不透壁纸（与 SettingsScreen 根布局一致）
            .background(if (dark) Color.Black else Color(0xFFF2F2F7))
    ) {
        Spacer(Modifier.height((DuoState.cutoutPadding.coerceAtLeast(56)).dp))

        // 顶栏：圆形返回钮（上一步；第一步则退出向导）+ 本步标题 + 跳过
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(17.dp))
                    .background(if (dark) Color(0xFF2C2C2E) else Color(0xFFE3E3E8))
                    .clickable { if (step > 0) step-- else finishWizard() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.ChevronLeft, Lang.s(R.string.back),
                    tint = if (dark) Color.White else Color.Black,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                Lang.s(
                    when (step) {
                        0 -> R.string.onb_welcome_title
                        1 -> R.string.onb_home_title
                        2 -> R.string.onb_perm_title
                        else -> R.string.onb_gesture_title
                    }
                ),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (dark) Color.White else Color.Black,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // 最后一步不放跳过，避免误触直接退出
            if (step < 3) {
                TextButton(onClick = { finishWizard() }) {
                    Text(
                        Lang.s(R.string.onb_skip),
                        fontSize = 14.sp,
                        color = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D6E)
                    )
                }
            }
        }

        // 中间内容区
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            when (step) {
                0 -> OnbWelcome(dark)
                1 -> OnbDefaultHome(dark, resumed)
                2 -> OnbPermissions(dark, resumed)
                else -> OnbGestures(dark)
            }
            Spacer(Modifier.height(16.dp))
        }

        // 底部：步骤点 + 主按钮（与设置里 GlassPrimaryButton 同款）
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0..3) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .size(if (i == step) 7.dp else 5.dp)
                            .align(Alignment.CenterVertically)
                            .background(
                                if (i == step) glassBlue
                                else if (dark) Color.White.copy(alpha = 0.25f)
                                else Color.Black.copy(alpha = 0.15f)
                            )
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            GlassPrimaryButton(
                text = Lang.s(if (step < 3) R.string.onb_next else R.string.onb_start),
                dark = dark,
                onClick = { if (step < 3) step++ else finishWizard() },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            )
            Spacer(Modifier.height(18.dp))
        }
    }
}

/** 卡片上方的小字说明（SectionTitle 同款排版与灰度） */
@Composable
private fun OnbBody(text: String, dark: Boolean) {
    Text(
        text,
        fontSize = 13.sp,
        color = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D6E),
        modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 10.dp)
    )
}

/** 设置分组卡同款的图标色块：26dp 圆角 7dp */
@Composable
private fun OnbIcon(icon: ImageVector, tint: Color) {
    Box(
        Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(tint),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/** 卡片内细分隔线（与设置卡同款颜色和缩进） */
@Composable
private fun OnbDivider(dark: Boolean) {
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

/** 「图标色块 + 标题 + 说明」通用行，欢迎页特性与手势速查共用 */
@Composable
private fun OnbInfoRow(e: OnbEntry, dark: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OnbIcon(e.icon, e.tint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.s(e.titleRes), fontSize = 15.sp, color = glassTextColor(dark))
            Text(
                Lang.s(e.descRes),
                fontSize = 11.sp,
                color = glassSubTextColor(dark),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

/** 一组条目渲染成一张设置卡，条目间加细分隔线 */
@Composable
private fun OnbCard(entries: List<OnbEntry>, dark: Boolean) {
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 4.dp)) {
            entries.forEachIndexed { i, e ->
                OnbInfoRow(e, dark)
                if (i != entries.lastIndex) OnbDivider(dark)
            }
        }
    }
}

// ── 第 1 步：欢迎 ──

@Composable
private fun OnbWelcome(dark: Boolean) {
    OnbBody(Lang.s(R.string.onb_welcome_body), dark)
    OnbCard(
        listOf(
            OnbEntry(Icons.Filled.Smartphone, Color(0xFF30B0C7), R.string.onb_feat_statusbar_t, R.string.onb_feat_statusbar_d),
            OnbEntry(Icons.Filled.MusicNote, Color(0xFFFF9F0A), R.string.onb_feat_island_t, R.string.onb_feat_island_d),
            OnbEntry(Icons.Filled.Keyboard, Color(0xFF5B7CFF), R.string.onb_feat_keys_t, R.string.onb_feat_keys_d),
            OnbEntry(Icons.Filled.Apps, Color(0xFF34C759), R.string.onb_feat_library_t, R.string.onb_feat_library_d)
        ),
        dark
    )
}

// ── 第 2 步：设为默认桌面 ──

@Composable
private fun OnbDefaultHome(dark: Boolean, resumed: Boolean) {
    val ctx = LocalContext.current
    val isDefault by remember(resumed) { mutableStateOf(isDefaultHome(ctx)) }

    OnbBody(Lang.s(R.string.onb_home_body), dark)
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 4.dp)) {
            if (isDefault) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OnbIcon(Icons.Filled.Check, Color(0xFF34C759))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        Lang.s(R.string.onb_home_done),
                        fontSize = 15.sp,
                        color = glassTextColor(dark),
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { com.duolauncher.data.AppRepository.setDefaultLauncher(ctx) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OnbIcon(Icons.Filled.Home, glassBlue)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            Lang.s(R.string.onb_home_set),
                            fontSize = 15.sp,
                            color = glassTextColor(dark)
                        )
                        Text(
                            Lang.s(R.string.onb_home_todo),
                            fontSize = 11.sp,
                            color = glassSubTextColor(dark),
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Filled.ChevronRight, null, tint = glassSubTextColor(dark))
                }
            }
        }
    }
    Text(
        Lang.s(R.string.onb_home_hint),
        fontSize = 12.sp,
        color = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D6E),
        modifier = Modifier.padding(start = 8.dp, top = 10.dp)
    )
}

// ── 第 3 步：可选权限 ──

@Composable
private fun OnbPermissions(dark: Boolean, resumed: Boolean) {
    val ctx = LocalContext.current
    // 480：无障碍受限说明弹窗开关
    var showRestricted by remember { mutableStateOf(false) }
    var phoneGranted by remember(resumed) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val notifGranted by remember(resumed) { mutableStateOf(notifListenerGranted(ctx)) }
    val accessGranted by remember(resumed) {
        mutableStateOf(com.duolauncher.service.DuoLockService.isEnabled(ctx))
    }
    val phoneLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { phoneGranted = it }

    OnbBody(Lang.s(R.string.onb_perm_body), dark)
    SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
        Column(Modifier.padding(vertical = 4.dp)) {
            OnbPermRow(
                Icons.Filled.Notifications, Color(0xFFFF9F0A),
                R.string.onb_perm_notif_t, R.string.onb_perm_notif_d,
                notifGranted, dark
            ) {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            OnbDivider(dark)
            OnbPermRow(
                Icons.Filled.Accessibility, Color(0xFF30B0C7),
                R.string.onb_perm_access_t, R.string.onb_perm_access_d,
                accessGranted, dark
            ) {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            OnbDivider(dark)
            OnbPermRow(
                Icons.Filled.PhoneAndroid, Color(0xFF5B7CFF),
                R.string.onb_perm_phone_t, R.string.onb_perm_phone_d,
                phoneGranted, dark
            ) { phoneLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
        }
    }
    // 480：Android 13+ 侧载包开无障碍会弹「受限制的设置」，新手引导里给一条解除说明入口
    Text(
        Lang.s(R.string.restricted_help),
        fontSize = 12.sp,
        color = glassBlue,
        modifier = Modifier.padding(start = 8.dp, top = 10.dp).clickable { showRestricted = true }
    )
    if (showRestricted) {
        RestrictedSettingsHelpDialog(dark) { showRestricted = false }
    }
}

@Composable
private fun OnbPermRow(
    icon: ImageVector,
    tint: Color,
    titleRes: Int,
    descRes: Int,
    granted: Boolean,
    dark: Boolean,
    onOpen: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OnbIcon(icon, tint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Lang.s(titleRes), fontSize = 15.sp, color = glassTextColor(dark))
            Text(
                Lang.s(descRes),
                fontSize = 11.sp,
                color = glassSubTextColor(dark),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Spacer(Modifier.width(8.dp))
        if (granted) {
            Icon(Icons.Filled.Check, null, tint = Color(0xFF34C759), modifier = Modifier.size(20.dp))
        } else {
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(glassBlue)
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(Lang.s(R.string.onb_perm_open), fontSize = 12.sp, color = Color.White)
            }
        }
    }
}

// ── 第 4 步：手势速查 ──

@Composable
private fun OnbGestures(dark: Boolean) {
    OnbBody(Lang.s(R.string.onb_gesture_body), dark)
    OnbCard(
        listOf(
            OnbEntry(Icons.Filled.ArrowDownward, glassBlue, R.string.onb_g1_t, R.string.onb_g1_d),
            OnbEntry(Icons.Filled.TouchApp, Color(0xFF30B0C7), R.string.onb_g2_t, R.string.onb_g2_d),
            OnbEntry(Icons.Filled.Menu, Color(0xFFFF9F0A), R.string.onb_g3_t, R.string.onb_g3_d),
            OnbEntry(Icons.Filled.Search, Color(0xFF34C759), R.string.onb_g4_t, R.string.onb_g4_d),
            OnbEntry(Icons.Filled.ViewModule, Color(0xFFAF52DE), R.string.onb_g5_t, R.string.onb_g5_d)
        ),
        dark
    )
    Text(
        Lang.s(R.string.onb_gesture_more),
        fontSize = 12.sp,
        color = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D6E),
        modifier = Modifier.padding(start = 8.dp, top = 10.dp)
    )
}
