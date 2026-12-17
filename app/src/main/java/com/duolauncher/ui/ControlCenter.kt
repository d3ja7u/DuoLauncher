package com.duolauncher.ui

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.NetworkWifi
import androidx.compose.material.icons.filled.NetworkWifi1Bar
import androidx.compose.material.icons.filled.NetworkWifi2Bar
import androidx.compose.material.icons.filled.NetworkWifi3Bar
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SignalWifi0Bar
import androidx.compose.material.icons.filled.SignalWifiOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.util.CcToggles
import com.duolauncher.util.Lang
import com.duolauncher.util.SystemPanel
import kotlinx.coroutines.delay

/**
 * 484：苹果风控制中心。点桌面 duo 状态栏呼出。
 * 样式对齐用户参考图：整块面板锚在右上角、通透磨砂玻璃；连接四圆钮装进圆角方块组；
 * 亮度 / 音量是竖胶囊滑条；右侧一列电量环 + Wi-Fi 名称 + 运营商网络；下面一排圆钮。
 * 点框外或 × 关闭。开关实际能力在 [CcToggles]。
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
    val volMax = remember { CcToggles.volumeMax(ctx).coerceAtLeast(1) }
    var torch by remember { mutableStateOf(false) }

    // 打开期间轮询真实状态：异步开关 / 系统侧变化都能跟上
    LaunchedEffect(Unit) {
        while (true) {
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
            delay(700)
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
    val camLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        val want = pendingTorch
        pendingTorch = null
        if (ok && want != null && CcToggles.setTorch(ctx, want)) torch = want
    }
    fun clickTorch() {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            val next = !torch
            if (CcToggles.setTorch(ctx, next)) torch = next
        } else {
            pendingTorch = true
            camLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val groupBg = if (dark) Color(0x402C2C2E) else Color(0x59FFFFFF)
    val topPad = (DuoState.systemTopDp + 10).toInt().dp
    val subInk = if (dark) Color(0xD9FFFFFF) else Color(0xD9000000)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        // 面板锚右上角：与 iOS 从右上角拉出控制中心的位置感一致
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
            // 框外空白关闭：压暗一点突出玻璃面板（与 DuoDialog 同款无涟漪点击层）
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.30f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Box(
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { }
                )
            ) {
                // strong=false：轻色调层，让壁纸blur透出来，接近参考图的通透玻璃
                IosFrostCard(
                    dark = dark, strong = false,
                    modifier = Modifier
                        .padding(top = topPad, end = 14.dp)
                        .fillMaxWidth(0.8f)
                ) {
                    Column(
                        // 顶部留出关闭钮的一行，避免 × 压在滑条上
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 46.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // 上排：连接圆角方块组 + 竖胶囊滑条 + 右侧信息列
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(28.dp))
                                    .background(groupBg).padding(14.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        CcTile(Icons.Filled.AirplanemodeActive, air, Lang.s(R.string.cc_airplane)) {
                                            CcToggles.setAir(ctx, !air); air = !air
                                        }
                                        CcTile(Icons.Filled.DataUsage, data, Lang.s(R.string.cc_data)) {
                                            CcToggles.setData(ctx, !data); data = !data
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        CcTile(Icons.Filled.Wifi, wifi, Lang.s(R.string.cc_wifi)) {
                                            CcToggles.setWifi(ctx, !wifi)
                                        }
                                        CcTile(Icons.Filled.Bluetooth, bt, Lang.s(R.string.cc_bt)) {
                                            CcToggles.setBt(ctx, !bt)
                                        }
                                    }
                                }
                            }
                            Row(
                                Modifier.width(100.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                CcVSlider(
                                    Icons.Filled.BrightnessHigh,
                                    bright.coerceIn(0, 255) / 255f,
                                    Lang.s(R.string.cc_brightness)
                                ) {
                                    bright = (it * 255).toInt()
                                    CcToggles.setBrightness(ctx, bright)
                                }
                                CcVSlider(
                                    Icons.Filled.VolumeUp,
                                    vol.coerceIn(0, volMax) / volMax.toFloat(),
                                    Lang.s(R.string.cc_volume)
                                ) {
                                    vol = (it * volMax).toInt()
                                    CcToggles.setVolume(ctx, vol)
                                }
                            }
                            // 484：右侧信息列（对齐参考图）：竖电池 + 百分比/电池、
                            // Wi-Fi 信号扇 + 名称、移动信号条 + 运营商（制式单独换行）
                            Column(
                                Modifier.width(84.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // 电池：竖描边 + 自底绿色填充，右侧大号百分比，下方「电池」
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CcBatteryV(st.battery)
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "${st.battery}%", fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold, color = Color.White
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(Lang.s(R.string.cc_battery), fontSize = 10.sp, color = subInk)
                                }
                                // Wi-Fi：按信号强度选扇形图标，旁边显示网络名称
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val wifiLv = if (wifi) CcToggles.wifiLevel(ctx) else 0
                                    val wifiIcon = when {
                                        !wifi -> Icons.Filled.SignalWifiOff
                                        wifiLv <= 0 -> Icons.Filled.SignalWifi0Bar
                                        wifiLv == 1 -> Icons.Filled.NetworkWifi1Bar
                                        wifiLv == 2 -> Icons.Filled.NetworkWifi2Bar
                                        wifiLv == 3 -> Icons.Filled.NetworkWifi3Bar
                                        else -> Icons.Filled.NetworkWifi
                                    }
                                    Icon(wifiIcon, null, tint = Color.White.copy(alpha = 0.92f), modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (wifi && ssid.isNotBlank()) ssid else Lang.s(R.string.cc_wifi),
                                        fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                }
                                // 移动网络：信号条 + 运营商一行，5G 等制式单独换一行
                                Column(Modifier.fillMaxWidth()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.NetworkCell, null, tint = Color.White.copy(alpha = 0.92f), modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            carrier.ifEmpty { Lang.s(R.string.cc_data) },
                                            fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f),
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                    if (st.netLabel.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(st.netLabel, fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f))
                                    }
                                }
                            }
                        }
                        // 下排圆钮：手电筒 / 自动旋转 / 勿扰 / 系统控制中心
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            CcTile(Icons.Filled.FlashlightOn, torch, Lang.s(R.string.cc_torch), onClick = ::clickTorch)
                            CcTile(Icons.Filled.ScreenRotation, rot, Lang.s(R.string.cc_rotate)) {
                                CcToggles.setRot(ctx, !rot); rot = !rot
                            }
                            CcTile(Icons.Filled.DoNotDisturbOn, dnd, Lang.s(R.string.cc_dnd)) {
                                if (CcToggles.setDnd(ctx, !dnd)) dnd = !dnd
                                else CcToggles.openDndPolicy(ctx)
                            }
                            CcTile(Icons.Filled.Tune, false, Lang.s(R.string.cc_sys)) {
                                SystemPanel.openQuickSettings(ctx)
                                onDismiss()
                            }
                        }
                    }
                }
                // 关闭钮：与 DuoDialog 同款灰圆白 ×，贴面板右上角
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(top = topPad + 12.dp, end = 26.dp)
                        .size(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(if (dark) Color(0xFF48484A) else Color(0x66787880))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Close, Lang.s(R.string.close),
                        tint = Color.White, modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

/** 控制中心圆形磁贴：开启=品牌蓝，关闭=灰 */
@Composable
private fun CcTile(icon: ImageVector, on: Boolean, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.size(54.dp).clip(CircleShape)
            .background(
                if (on) glassBlue
                else Color(0xFF3A3A3C).copy(alpha = 0.55f)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** 484：竖电池（对齐参考图）：白色描边 + 顶部小帽，电量自底向上绿色填充 */
@Composable
private fun CcBatteryV(pct: Int) {
    Canvas(Modifier.width(14.dp).height(28.dp)) {
        val sw = 1.8.dp.toPx()
        val capW = 5.dp.toPx()
        val capH = 2.5.dp.toPx()
        val white = Color.White.copy(alpha = 0.85f)
        // 顶部电帽
        drawRoundRect(
            white,
            topLeft = Offset((size.width - capW) / 2, 0f),
            size = Size(capW, capH),
            cornerRadius = CornerRadius(1.dp.toPx())
        )
        // 电池身描边
        drawRoundRect(
            white,
            topLeft = Offset(0f, capH),
            size = Size(size.width, size.height - capH),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(sw)
        )
        // 自底向上的绿色电量填充
        val inset = sw + 1.dp.toPx()
        val innerH = size.height - capH - inset * 2
        val fillH = innerH * pct.coerceIn(0, 100) / 100f
        if (fillH > 0.5f) {
            drawRoundRect(
                Color(0xFF34C759),
                topLeft = Offset(inset, capH + inset + (innerH - fillH)),
                size = Size(size.width - inset * 2, fillH),
                cornerRadius = CornerRadius(2.dp.toPx())
            )
        }
    }
}

/** 竖胶囊滑条：从底部往上填充，点按 / 拖动改值 */
@Composable
private fun CcVSlider(icon: ImageVector, value: Float, desc: String, onValue: (Float) -> Unit) {
    val shape = RoundedCornerShape(23.dp)
    Box(
        Modifier
            .width(46.dp)
            .height(150.dp)
            .clip(shape)
            .background(Color(0xFF3A3A3C).copy(alpha = 0.55f))
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val y = change.position.y.coerceIn(0f, size.height.toFloat())
                    onValue(1f - y / size.height)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    val y = off.y.coerceIn(0f, size.height.toFloat())
                    onValue(1f - y / size.height)
                }
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        Box(
            Modifier.fillMaxWidth().fillMaxHeight(value.coerceIn(0.04f, 1f))
                .background(glassBlue.copy(alpha = 0.85f))
        )
        Icon(
            icon, desc, tint = Color.White,
            modifier = Modifier.size(18.dp)
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp)
        )
    }
}
