package com.duolauncher.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

@Composable
fun OnboardingScreen(wallpaper: Bitmap?, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(0) }
    // 从系统设置页返回后刷新各项状态（默认桌面 / 权限）
    val resumed = rememberWindowResumed()

    fun finishWizard() {
        DuoState.onboardingDone = true
        DuoState.save()
        onFinish()
    }

    Box(Modifier.fillMaxSize()) {
        GlassBackdrop(wallpaper, DuoState.glassLevel, dark = true)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))

        Column(Modifier.fillMaxSize()) {
            // 顶部：跳过（最后一步不显示，避免误触直接退出）
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                if (step < 3) {
                    TextButton(onClick = { finishWizard() }) {
                        Text(Lang.s(R.string.onb_skip), color = glassSubTextColor(true), fontSize = 13.sp)
                    }
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(8.dp))
                when (step) {
                    0 -> OnbWelcome()
                    1 -> OnbDefaultHome(resumed)
                    2 -> OnbPermissions(resumed)
                    else -> OnbGestures()
                }
            }

            // 底部：步骤点 + 主按钮
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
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
                                    if (i == step) Color(0xFF5B7CFF)
                                    else Color.White.copy(alpha = 0.3f)
                                )
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                GlassPrimaryButton(
                    text = Lang.s(if (step < 3) R.string.onb_next else R.string.onb_start),
                    dark = true,
                    onClick = { if (step < 3) step++ else finishWizard() },
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                )
                if (step > 0) {
                    TextButton(onClick = { step-- }) {
                        Text(Lang.s(R.string.onb_back), color = glassSubTextColor(true), fontSize = 13.sp)
                    }
                } else {
                    Spacer(Modifier.height(34.dp))
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun OnbStepTitle(text: String) {
    Text(
        text,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = glassTextColor(true),
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(8.dp))
}

// ── 第 1 步：欢迎 ──

@Composable
private fun OnbWelcome() {
    OnbStepTitle(Lang.s(R.string.onb_welcome_title))
    Text(
        Lang.s(R.string.onb_welcome_body),
        fontSize = 13.sp,
        color = glassSubTextColor(true),
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    GlassCard(Modifier.fillMaxWidth(), level = 0.5f, dark = true) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OnbBullet(Lang.s(R.string.onb_feat_statusbar_t), Lang.s(R.string.onb_feat_statusbar_d))
            OnbBullet(Lang.s(R.string.onb_feat_island_t), Lang.s(R.string.onb_feat_island_d))
            OnbBullet(Lang.s(R.string.onb_feat_keys_t), Lang.s(R.string.onb_feat_keys_d))
            OnbBullet(Lang.s(R.string.onb_feat_library_t), Lang.s(R.string.onb_feat_library_d), last = true)
        }
    }
}

@Composable
private fun OnbBullet(title: String, desc: String, last: Boolean = false) {
    Column {
        Text(title, fontSize = 14.sp, color = glassTextColor(true), fontWeight = FontWeight.Medium)
        Text(desc, fontSize = 12.sp, color = glassSubTextColor(true), modifier = Modifier.padding(top = 2.dp))
    }
}

// ── 第 2 步：设为默认桌面 ──

@Composable
private fun OnbDefaultHome(resumed: Boolean) {
    val ctx = LocalContext.current
    val isDefault by remember(resumed) { mutableStateOf(isDefaultHome(ctx)) }

    OnbStepTitle(Lang.s(R.string.onb_home_title))
    Text(
        Lang.s(R.string.onb_home_body),
        fontSize = 13.sp,
        color = glassSubTextColor(true),
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(20.dp))
    GlassCard(Modifier.fillMaxWidth(), level = 0.5f, dark = true) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(if (isDefault) Color(0xFF34C759) else Color(0xFF5B7CFF)),
                contentAlignment = Alignment.Center
            ) {
                if (isDefault) {
                    Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(28.dp))
                } else {
                    Icon(Icons.Filled.Home, null, tint = Color.White, modifier = Modifier.size(26.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                Lang.s(if (isDefault) R.string.onb_home_done else R.string.onb_home_todo),
                fontSize = 14.sp,
                color = glassTextColor(true),
                textAlign = TextAlign.Center
            )
            if (!isDefault) {
                Spacer(Modifier.height(12.dp))
                GlassPrimaryButton(
                    text = Lang.s(R.string.onb_home_set),
                    dark = true,
                    onClick = { com.duolauncher.data.AppRepository.setDefaultLauncher(ctx) },
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                )
                Text(
                    Lang.s(R.string.onb_home_hint),
                    fontSize = 11.sp,
                    color = glassSubTextColor(true),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

// ── 第 3 步：可选权限 ──

@Composable
private fun OnbPermissions(resumed: Boolean) {
    val ctx = LocalContext.current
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

    OnbStepTitle(Lang.s(R.string.onb_perm_title))
    Text(
        Lang.s(R.string.onb_perm_body),
        fontSize = 13.sp,
        color = glassSubTextColor(true),
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(16.dp))
    GlassCard(Modifier.fillMaxWidth(), level = 0.5f, dark = true) {
        Column {
            OnbPermRow(
                icon = Icons.Filled.Notifications, tint = Color(0xFFFF9F0A),
                title = Lang.s(R.string.onb_perm_notif_t),
                desc = Lang.s(R.string.onb_perm_notif_d),
                granted = notifGranted,
                onOpen = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            OnbPermRow(
                icon = Icons.Filled.Accessibility, tint = Color(0xFF30B0C7),
                title = Lang.s(R.string.onb_perm_access_t),
                desc = Lang.s(R.string.onb_perm_access_d),
                granted = accessGranted,
                onOpen = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            OnbPermRow(
                icon = Icons.Filled.PhoneAndroid, tint = Color(0xFF5B7CFF),
                title = Lang.s(R.string.onb_perm_phone_t),
                desc = Lang.s(R.string.onb_perm_phone_d),
                granted = phoneGranted,
                divider = false,
                onOpen = { phoneLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
            )
        }
    }
}

@Composable
private fun OnbPermRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    title: String,
    desc: String,
    granted: Boolean,
    divider: Boolean = true,
    onOpen: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(tint),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, color = glassTextColor(true))
                Text(
                    desc,
                    fontSize = 11.sp,
                    color = glassSubTextColor(true),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            if (granted) {
                Icon(Icons.Filled.Check, null, tint = Color(0xFF34C759), modifier = Modifier.size(20.dp))
            } else {
                TextButton(
                    onClick = onOpen,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(Lang.s(R.string.onb_perm_open), fontSize = 12.sp, color = Color(0xFF5B7CFF))
                }
            }
        }
        if (divider) {
            Box(
                Modifier.fillMaxWidth().padding(start = 56.dp).height(0.5.dp)
                    .background(Color.White.copy(alpha = 0.12f))
            )
        }
    }
}

// ── 第 4 步：手势速查 ──

@Composable
private fun OnbGestures() {
    OnbStepTitle(Lang.s(R.string.onb_gesture_title))
    Text(
        Lang.s(R.string.onb_gesture_body),
        fontSize = 13.sp,
        color = glassSubTextColor(true),
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(16.dp))
    GlassCard(Modifier.fillMaxWidth(), level = 0.5f, dark = true) {
        Column(Modifier.padding(vertical = 4.dp)) {
            OnbGestureRow(Lang.s(R.string.onb_g1_t), Lang.s(R.string.onb_g1_d))
            OnbGestureRow(Lang.s(R.string.onb_g2_t), Lang.s(R.string.onb_g2_d))
            OnbGestureRow(Lang.s(R.string.onb_g3_t), Lang.s(R.string.onb_g3_d))
            OnbGestureRow(Lang.s(R.string.onb_g4_t), Lang.s(R.string.onb_g4_d))
            OnbGestureRow(Lang.s(R.string.onb_g5_t), Lang.s(R.string.onb_g5_d), last = true)
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        Lang.s(R.string.onb_gesture_more),
        fontSize = 11.sp,
        color = glassSubTextColor(true),
        textAlign = TextAlign.Center
    )
}

@Composable
private fun OnbGestureRow(title: String, desc: String, last: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                tint = Color(0xFF5B7CFF), modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(title, fontSize = 13.sp, color = glassTextColor(true), fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Text(
                desc,
                fontSize = 12.sp,
                color = glassSubTextColor(true),
                modifier = Modifier.weight(1f)
            )
        }
        if (!last) {
            Box(
                Modifier.fillMaxWidth().padding(start = 38.dp).height(0.5.dp)
                    .background(Color.White.copy(alpha = 0.10f))
            )
        }
    }
}
