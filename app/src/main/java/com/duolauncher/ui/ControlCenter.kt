package com.duolauncher.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.NetworkWifi
import androidx.compose.material.icons.filled.NetworkWifi1Bar
import androidx.compose.material.icons.filled.NetworkWifi2Bar
import androidx.compose.material.icons.filled.NetworkWifi3Bar
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SignalWifi0Bar
import androidx.compose.material.icons.filled.SignalWifiOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.util.CcToggles
import com.duolauncher.util.Lang
import com.duolauncher.util.SystemPanel
import kotlinx.coroutines.delay

/**
 * 484：ColorOS 风控制中心。点桌面 duo 状态栏呼出。
 * 对齐用户参考图：整屏压暗、内容直接浮在暗幕上并贴右上角（无独立卡片、无关闭钮，
 * 点框外或返回键关闭）；连接四圆钮装进蓝色磨砂圆角方块组；亮度/音量是白色填充的
 * 竖胶囊滑条；右列是电量弧表 + Wi-Fi 信号与名称 + 运营商/制式竖排。
 * 开关实际能力在 [CcToggles]。
 */
@Composable
fun ControlCenterOverlay(dark: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    // 484：必须跟全局设置走同一个制式——StatusBus 的 12/24h 是全局的，传常量会把桌面栏的制式带偏
    val st by rememberDuoStatus(DuoState.status24h)

    var wifi by remember { mutableStateOf(CcToggles.wifiOn(ctx)) }
    var bt by remember { mutableStateOf(CcToggles.btOn(ctx)) }
    var air by remember { mutableStateOf(CcToggles.airOn(ctx)) }
    var data by remember { mutableStateOf(CcToggles.dataOn(ctx)) }
    var rot by remember { mutableStateOf(CcToggles.rotOn(ctx)) }
    var dnd by remember { mutableStateOf(CcToggles.dndOn(ctx)) }
    var bright by remember { mutableStateOf(CcToggles.brightness(ctx)) }
    var vol by remember { mutableStateOf(CcToggles.volume(ctx)) }
    var ssid by remember { mutableStateOf(CcToggles.wifiSsid(ctx)) }
    var carrier by remember { mutableStateOf(CcToggles.carrierName(ctx)) }
    var torch by remember { mutableStateOf(false) }
    var hotspot by remember { mutableStateOf(CcToggles.hotspotOn(ctx)) }
    var nfc by remember { mutableStateOf(CcToggles.nfcOn(ctx)) }
    var loc by remember { mutableStateOf(CcToggles.locOn(ctx)) }
    var mute by remember { mutableStateOf(CcToggles.muteOn(ctx)) }
    var sync by remember { mutableStateOf(CcToggles.syncOn(ctx)) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(700)
            wifi = CcToggles.wifiOn(ctx)
            bt = CcToggles.btOn(ctx)
            air = CcToggles.airOn(ctx)
            data = CcToggles.dataOn(ctx)
            rot = CcToggles.rotOn(ctx)
            dnd = CcToggles.dndOn(ctx)
            bright = CcToggles.brightness(ctx)
            vol = CcToggles.volume(ctx)
            ssid = CcToggles.wifiSsid(ctx)
            carrier = CcToggles.carrierName(ctx)
            hotspot = CcToggles.hotspotOn(ctx)
            nfc = CcToggles.nfcOn(ctx)
            loc = CcToggles.locOn(ctx)
            mute = CcToggles.muteOn(ctx)
            sync = CcToggles.syncOn(ctx)
        }
    }

    // Wi-Fi 名称（SSID）：系统要求位置权限才让读，首次打开读不到时申请一次
    var askedLoc by remember { mutableStateOf(false) }
    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(wifi, ssid) {
        if (wifi && ssid.isBlank() && !askedLoc &&
            ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedLoc = true
            locLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // 手电筒要相机权限：没给就先申请，批了再点亮
    var pendingTorch by remember { mutableStateOf<Boolean?>(null) }
    val torchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val want = pendingTorch
        pendingTorch = null
        if (granted && want == true) {
            torch = CcToggles.setTorch(ctx, true)
        }
    }

    // 贴右上角：顶部只留一点边（桌面栏已隐藏），不再用系统 inset 往下推
    val topPad = 16.dp

    Box(Modifier.fillMaxSize().zIndex(50f)) {
        // 暗幕：点空白处关闭（参考图没有关闭钮）
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
        BackHandler { onDismiss() }

        // 内容贴右上角，直接浮在暗幕上（不再套卡片）
        Column(
            Modifier
                .align(Alignment.TopEnd)
                .width(256.dp)
                .padding(top = topPad, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 第一排：连接圆角方块组 + 右列信息（电量弧表 / Wi-Fi / 运营商）
            Row(verticalAlignment = Alignment.Top) {
                Column(
                    Modifier
                        .width(150.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color(0x59A8BCDA))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CcTile(Icons.Filled.AirplanemodeActive, air, Lang.s(R.string.cc_airplane)) {
                            val t = !air; air = t; CcToggles.setAir(ctx, t)
                        }
                        CcTile(Icons.Filled.DataUsage, data, Lang.s(R.string.cc_data)) {
                            val t = !data; data = t; CcToggles.setData(ctx, t)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CcTile(Icons.Filled.Wifi, wifi, Lang.s(R.string.cc_wifi)) {
                            val t = !wifi; wifi = t; CcToggles.setWifi(ctx, t)
                        }
                        CcTile(Icons.Filled.Bluetooth, bt, Lang.s(R.string.cc_bt)) {
                            val t = !bt; bt = t; CcToggles.setBt(ctx, t)
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                // 右列：电量弧表、Wi-Fi 信号+名称、运营商+制式（竖排居中）
                Column(
                    Modifier.width(88.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CcBatteryGauge(st.battery)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val wifiLv = if (wifi) CcToggles.wifiLevel(ctx) else 0
                        val wifiIcon = when {
                            !wifi -> Icons.Filled.SignalWifiOff
                            wifiLv <= 0 -> Icons.Filled.SignalWifi0Bar
                            wifiLv == 1 -> Icons.Filled.NetworkWifi1Bar
                            wifiLv == 2 -> Icons.Filled.NetworkWifi2Bar
                            wifiLv == 3 -> Icons.Filled.NetworkWifi3Bar
                            else -> Icons.Filled.NetworkWifi
                        }
                        Icon(wifiIcon, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (wifi && ssid.isNotBlank()) ssid else Lang.s(R.string.cc_wifi),
                            fontSize = 10.sp, color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.NetworkCell, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.height(2.dp))
                        Text(
                            carrier.ifEmpty { Lang.s(R.string.cc_data) },
                            fontSize = 10.sp, color = Color.White.copy(alpha = 0.9f),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                        if (st.netLabel.isNotBlank()) {
                            Text(st.netLabel, fontSize = 10.sp, color = Color.White.copy(alpha = 0.9f))
                        }
                    }
                }
            }

            // 第二排：旋转/勿扰两圆钮 + 亮度/音量竖胶囊滑条
            Row(verticalAlignment = Alignment.CenterVertically) {
                CcTile(Icons.Filled.ScreenRotation, rot, Lang.s(R.string.cc_rotate)) {
                    val t = !rot; rot = t; CcToggles.setRot(ctx, t)
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.DoNotDisturbOn, dnd, Lang.s(R.string.cc_dnd)) {
                    dnd = CcToggles.setDnd(ctx, !dnd)
                }
                Spacer(Modifier.width(14.dp))
                CcVSlider(Icons.Filled.BrightnessHigh, bright / 255f, Lang.s(R.string.cc_brightness), Color(0xFFF5C542)) {
                    bright = (it * 255f).toInt()
                    CcToggles.setBrightness(ctx, bright)
                }
                Spacer(Modifier.width(10.dp))
                CcVSlider(
                    Icons.Filled.VolumeUp,
                    vol.toFloat() / CcToggles.volumeMax(ctx).coerceAtLeast(1),
                    Lang.s(R.string.cc_volume), glassBlue
                ) {
                    vol = (it * CcToggles.volumeMax(ctx)).toInt()
                    CcToggles.setVolume(ctx, vol)
                }
            }

            // 第三排（对齐系统控制中心补齐，靠右不靠左）：热点/NFC/位置/静音
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                CcTile(Icons.Filled.WifiTethering, hotspot, Lang.s(R.string.cc_hotspot)) {
                    hotspot = CcToggles.setHotspot(ctx, !hotspot)
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.Nfc, nfc, Lang.s(R.string.cc_nfc)) {
                    nfc = CcToggles.setNfc(ctx, !nfc)
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.LocationOn, loc, Lang.s(R.string.cc_loc)) {
                    loc = CcToggles.setLoc(ctx, !loc)
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.VolumeOff, mute, Lang.s(R.string.cc_mute)) {
                    mute = CcToggles.setMute(ctx, !mute)
                }
            }

            // 第四排（靠右）：手电 / 同步 / 系统面板
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                CcTile(Icons.Filled.FlashlightOn, torch, Lang.s(R.string.cc_torch)) { isOn ->
                    if (isOn) {
                        torch = CcToggles.setTorch(ctx, false)
                    } else if (ctx.checkSelfPermission(Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        torch = CcToggles.setTorch(ctx, true)
                    } else {
                        pendingTorch = true
                        torchLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.Sync, sync, Lang.s(R.string.cc_sync)) {
                    sync = CcToggles.setSync(ctx, !sync)
                }
                Spacer(Modifier.width(10.dp))
                CcTile(Icons.Filled.Tune, false, Lang.s(R.string.cc_sys)) {
                    onDismiss()
                    SystemPanel.openQuickSettings(ctx)
                }
            }
        }
    }
}

/** 圆钮：开=品牌蓝实心，关=浅蓝灰；图标恒白 */
@Composable
private fun CcTile(icon: ImageVector, on: Boolean, desc: String, onClick: (Boolean) -> Unit) {
    Box(
        Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(if (on) glassBlue else Color(0x99AFC3DE))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onClick(on) }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** 电量弧表（参考图样式）：开口向下的圆弧进度 + 中间横电池 + 下方百分比 */
@Composable
private fun CcBatteryGauge(pct: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 4.dp.toPx()
                val start = 120f
                val full = 300f
                drawArc(
                    Color.White.copy(alpha = 0.25f),
                    startAngle = start, sweepAngle = full,
                    useCenter = false, style = Stroke(w, cap = StrokeCap.Round)
                )
                drawArc(
                    Color.White,
                    startAngle = start, sweepAngle = full * pct.coerceIn(0, 100) / 100f,
                    useCenter = false, style = Stroke(w, cap = StrokeCap.Round)
                )
            }
            // 中间横电池小图标
            Canvas(Modifier.size(18.dp, 10.dp)) {
                val sw = 1.4.dp.toPx()
                val capW = 2.dp.toPx()
                val white = Color.White.copy(alpha = 0.9f)
                drawRoundRect(
                    white,
                    topLeft = Offset.Zero,
                    size = Size(size.width - capW - 1.dp.toPx(), size.height),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                    style = Stroke(sw)
                )
                val inset = sw + 1.dp.toPx()
                val innerW = size.width - capW - 1.dp.toPx() - inset * 2
                drawRoundRect(
                    Color.White,
                    topLeft = Offset(inset, inset),
                    size = Size(innerW * pct.coerceIn(0, 100) / 100f, size.height - inset * 2),
                    cornerRadius = CornerRadius(1.dp.toPx())
                )
                drawRoundRect(
                    white,
                    topLeft = Offset(size.width - capW, (size.height - 4.dp.toPx()) / 2),
                    size = Size(capW, 4.dp.toPx()),
                    cornerRadius = CornerRadius(1.dp.toPx())
                )
            }
        }
        Text(
            "$pct", fontSize = 12.sp, color = Color.White,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/** 竖胶囊滑条：白色自底填充（参考图样式），点按 / 拖动改值，图标在填充里 */
@Composable
private fun CcVSlider(
    icon: ImageVector,
    value: Float,
    desc: String,
    iconTint: Color,
    onValue: (Float) -> Unit
) {
    val shape = RoundedCornerShape(23.dp)
    Box(
        Modifier
            .width(46.dp)
            .height(150.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.18f))
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val y = change.position.y.coerceIn(0f, size.height.toFloat())
                    onValue(1f - y / size.height)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val y = pos.y.coerceIn(0f, size.height.toFloat())
                    onValue(1f - y / size.height)
                }
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(value.coerceIn(0.04f, 1f))
                .background(Color.White.copy(alpha = 0.92f), shape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, desc, tint = iconTint, modifier = Modifier.size(20.dp))
        }
    }
}
