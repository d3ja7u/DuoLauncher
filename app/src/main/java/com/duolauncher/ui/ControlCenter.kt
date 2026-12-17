package com.duolauncher.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.service.DuoNotificationListener
import com.duolauncher.util.CcToggles
import com.duolauncher.util.Lang
import com.duolauncher.util.SystemPanel
import kotlinx.coroutines.delay

/** 磨砂组/媒体卡底色 */
private val frosted = Color(0x59A8BCDA)

/** 圆钮关闭态 / 滑条轨道 */
private val tileOff = Color(0x99AFC3DE)


/**
 * 484 控制中心：点桌面 duo 状态栏整条呼出。
 * 紧凑面板贴右上角，ColorOS 参考图观感：顶栏(+ / 蓝牙 / 电源) →
 * 磨砂连接卡(2x3 大圆钮) + 磨砂媒体卡 → 旋转锁/静音圆钮 + 勿扰 pill + 双竖滑条 →
 * 大圆钮排(手电/同步/深色/NFC) → 快捷排(翻译/计时/计算器/相机) → 电量/SSID/运营商 + 赞助/关闭。
 * 点暗幕或返回关闭；SSID 用启动缓存，不在打开期间读位置。
 */
@Composable
fun ControlCenterOverlay(dark: Boolean, onDismiss: () -> Unit, onDonate: () -> Unit = {}) {
    val ctx = LocalContext.current
    var wifi by remember { mutableStateOf(CcToggles.wifiOn(ctx)) }
    var bt by remember { mutableStateOf(CcToggles.btOn(ctx)) }
    var air by remember { mutableStateOf(CcToggles.airOn(ctx)) }
    var data by remember { mutableStateOf(CcToggles.dataOn(ctx)) }
    var rot by remember { mutableStateOf(CcToggles.rotOn(ctx)) }
    var dnd by remember { mutableStateOf(CcToggles.dndOn(ctx)) }
    var bright by remember { mutableStateOf(CcToggles.brightness(ctx) / 255f) }
    var vol by remember { mutableStateOf(CcToggles.volume(ctx) / maxOf(1, CcToggles.volumeMax(ctx)).toFloat()) }
    var carrier by remember { mutableStateOf(CcToggles.carrierName(ctx)) }
    var torch by remember { mutableStateOf(false) }
    var hotspot by remember { mutableStateOf(CcToggles.hotspotOn(ctx)) }
    var nfc by remember { mutableStateOf(CcToggles.nfcOn(ctx)) }
    var loc by remember { mutableStateOf(CcToggles.locOn(ctx)) }
    var mute by remember { mutableStateOf(CcToggles.muteOn(ctx)) }
    var sync by remember { mutableStateOf(CcToggles.syncOn(ctx)) }
    var darkMode by remember { mutableStateOf(CcToggles.darkOn(ctx)) }
    val st by rememberDuoStatus(DuoState.status24h)

    LaunchedEffect(Unit) {
        while (true) {
            delay(700)
            wifi = CcToggles.wifiOn(ctx)
            bt = CcToggles.btOn(ctx)
            air = CcToggles.airOn(ctx)
            data = CcToggles.dataOn(ctx)
            rot = CcToggles.rotOn(ctx)
            dnd = CcToggles.dndOn(ctx)
            bright = CcToggles.brightness(ctx) / 255f
            vol = CcToggles.volume(ctx) / maxOf(1, CcToggles.volumeMax(ctx)).toFloat()
            carrier = CcToggles.carrierName(ctx)
            hotspot = CcToggles.hotspotOn(ctx)
            nfc = CcToggles.nfcOn(ctx)
            loc = CcToggles.locOn(ctx)
            mute = CcToggles.muteOn(ctx)
            sync = CcToggles.syncOn(ctx)
            darkMode = CcToggles.darkOn(ctx)
        }
    }

    // Wi-Fi 名称需要位置权限：仅在缺权限时申请一次，授权后读一次缓存
    var askedLoc by remember { mutableStateOf(false) }
    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) DuoState.wifiSsid = CcToggles.wifiSsid(ctx)
    }
    LaunchedEffect(wifi) {
        if (wifi && DuoState.wifiSsid.isBlank() && !askedLoc &&
            ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedLoc = true
            locLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // 手电需要相机权限：缺权限时首次点手电申请一次
    var askedCam by remember { mutableStateOf(false) }
    val camLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) torch = CcToggles.setTorch(ctx, true)
    }

    Box(Modifier.fillMaxSize().zIndex(50f)) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.85f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() }
        )
        BackHandler { onDismiss() }

        Column(
            Modifier.align(Alignment.TopEnd).width(348.dp).padding(top = 12.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶栏：+ 打开系统快捷设置；蓝牙小图标；电源
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(tileOff).noRipple {
                        onDismiss(); SystemPanel.openQuickSettings(ctx)
                    },
                    contentAlignment = Alignment.Center
                ) { Icon(CcIcons.plus, Lang.s(R.string.cc_add), tint = Color.White, modifier = Modifier.size(16.dp)) }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.size(30.dp).noRipple { CcToggles.setBt(ctx, !bt); bt = !bt },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        CcIcons.bluetooth, Lang.s(R.string.cc_bt),
                        tint = Color.White.copy(alpha = if (bt) 0.95f else 0.4f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(tileOff).noRipple {
                        CcToggles.screenOff(ctx)
                    },
                    contentAlignment = Alignment.Center
                ) { Icon(CcIcons.power, Lang.s(R.string.cc_power), tint = Color.White, modifier = Modifier.size(16.dp)) }
            }

            // 连接磨砂卡(2x3) + 媒体磨砂卡
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    Modifier.clip(RoundedCornerShape(24.dp)).background(frosted).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CcTile(CcIcons.airplane, air, Lang.s(R.string.cc_airplane)) { on -> CcToggles.setAir(ctx, on) }
                        CcTile(CcIcons.wifi, wifi, Lang.s(R.string.cc_wifi)) { on -> CcToggles.setWifi(ctx, on) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CcTile(CcIcons.hotspot, hotspot, Lang.s(R.string.cc_hotspot)) { on -> hotspot = CcToggles.setHotspot(ctx, on) }
                        CcTile(CcIcons.bluetooth, bt, Lang.s(R.string.cc_bt)) { on -> CcToggles.setBt(ctx, on) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CcTile(CcIcons.cellular, data, Lang.s(R.string.cc_data)) { on -> CcToggles.setData(ctx, on) }
                        CcTile(CcIcons.location, loc, Lang.s(R.string.cc_loc)) { on -> loc = CcToggles.setLoc(ctx, on) }
                    }
                }
                CcMediaCard(Modifier.weight(1f).height(192.dp))
            }

            // 旋转锁/静音圆钮 + 勿扰 pill；右侧亮度/音量竖滑条
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CcTile(CcIcons.lockRotate, rot, Lang.s(R.string.cc_rotate)) { on -> CcToggles.setRot(ctx, on) }
                        CcTile(if (mute) CcIcons.bellSlash else CcIcons.bell, mute, Lang.s(R.string.cc_mute)) { on ->
                            mute = CcToggles.setMute(ctx, on)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp))
                            .background(frosted).noRipple { dnd = CcToggles.setDnd(ctx, !dnd) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier.size(32.dp).clip(CircleShape)
                                .background(if (dnd) glassBlue else tileOff),
                            contentAlignment = Alignment.Center
                        ) { Icon(CcIcons.dnd, Lang.s(R.string.cc_dnd), tint = Color.White, modifier = Modifier.size(16.dp)) }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            Lang.s(R.string.cc_dnd), fontSize = 12.sp, color = Color.White,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            CcIcons.chevronsUpDown, null, tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                }
                CcVSlider(CcIcons.sun, Color(0xFFF5C542), bright) { v ->
                    CcToggles.setBrightness(ctx, (v * 255).toInt()); bright = v
                }
                CcVSlider(if (mute || vol <= 0f) CcIcons.speakerSlash else CcIcons.speaker, glassBlue, vol) { v ->
                    CcToggles.setVolume(ctx, (v * CcToggles.volumeMax(ctx)).toInt()); vol = v
                }
            }

            // 大圆钮排：手电 / 同步 / 深色 / NFC
            Row(Modifier.fillMaxWidth()) {
                WBox {
                    CcTile(CcIcons.torch, torch, Lang.s(R.string.cc_torch)) { on ->
                        if (on && !askedCam &&
                            ctx.checkSelfPermission(Manifest.permission.CAMERA) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            askedCam = true
                            camLauncher.launch(Manifest.permission.CAMERA)
                        } else {
                            torch = CcToggles.setTorch(ctx, on)
                        }
                    }
                }
                WBox { CcTile(CcIcons.sync, sync, Lang.s(R.string.cc_sync)) { on -> sync = CcToggles.setSync(ctx, on) } }
                WBox {
                    CcTile(CcIcons.darkHalf, darkMode, Lang.s(R.string.cc_dark)) { on ->
                        darkMode = CcToggles.setDark(ctx, on)
                    }
                }
                WBox { CcTile(CcIcons.nfc, nfc, Lang.s(R.string.cc_nfc)) { on -> nfc = CcToggles.setNfc(ctx, on) } }
            }

            // 快捷排：翻译 / 计时 / 计算器 / 相机
            Row(Modifier.fillMaxWidth()) {
                WBox { CcTile(CcIcons.translate, false, Lang.s(R.string.cc_translate)) { _ -> CcToggles.openTranslate(ctx) } }
                WBox { CcTile(CcIcons.timer, false, Lang.s(R.string.cc_timer)) { _ -> CcToggles.openTimer(ctx) } }
                WBox { CcTile(CcIcons.calc, false, Lang.s(R.string.cc_calc)) { _ -> CcToggles.openCalc(ctx) } }
                WBox { CcTile(CcIcons.camera, false, Lang.s(R.string.cc_camera)) { _ -> CcToggles.openCamera(ctx) } }
            }

            // 信息行：电量 / Wi-Fi 名 / 运营商·制式 + 赞助 / 关闭
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${st.battery}%", fontSize = 10.sp,
                    color = Color.White.copy(alpha = 0.85f), fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (wifi && DuoState.wifiSsid.isNotBlank()) DuoState.wifiSsid else Lang.s(R.string.cc_wifi),
                    fontSize = 10.sp, color = Color.White.copy(alpha = 0.7f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Text(
                    buildString {
                        append(carrier.ifEmpty { Lang.s(R.string.cc_data) })
                        if (st.netLabel.isNotBlank()) append(" · ").append(st.netLabel)
                    },
                    fontSize = 10.sp, color = Color.White.copy(alpha = 0.7f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.size(30.dp).clip(CircleShape).background(glassBlue).noRipple { onDonate() },
                    contentAlignment = Alignment.Center
                ) { Icon(CcIcons.heartFill, Lang.s(R.string.cc_donate), tint = Color.White, modifier = Modifier.size(14.dp)) }
                Spacer(Modifier.width(10.dp))
                Icon(
                    CcIcons.home, Lang.s(R.string.cc_home), tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp).noRipple { onDismiss() }
                )
            }
        }
    }
}

/** 无 ripple 的点击 */
@Composable
private fun Modifier.noRipple(onClick: () -> Unit): Modifier = clickable(
    interactionSource = remember { MutableInteractionSource() },
    indication = null,
    onClick = onClick
)

/** Row 内等宽居中槽位 */
@Composable
private fun RowScope.WBox(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content() }
}

/** 大圆钮开关 */
@Composable
private fun CcTile(
    icon: ImageVector,
    on: Boolean,
    desc: String,
    onClick: (Boolean) -> Unit
) {
    Box(
        Modifier.size(52.dp).clip(CircleShape)
            .background(if (on) glassBlue else tileOff)
            .noRipple { onClick(!on) },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, desc, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** 竖向滑条：底部白色填充表示当前值，图标嵌在填充里 */
@Composable
private fun CcVSlider(
    icon: ImageVector,
    tint: Color,
    value: Float,
    onSet: (Float) -> Unit
) {
    Box(
        Modifier.width(42.dp).height(104.dp).clip(RoundedCornerShape(21.dp))
            .background(tileOff)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { off -> onSet((1f - off.y / size.height).coerceIn(0f, 1f)) },
                    onDrag = { ch, _ -> onSet((1f - ch.position.y / size.height).coerceIn(0f, 1f)) }
                )
            }
    ) {
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .fillMaxHeight(fraction = value.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(21.dp)).background(Color.White)
        )
        Icon(
            icon, null, tint = tint,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 7.dp).size(16.dp)
        )
    }
}

/** 媒体磨砂卡：封面 + 标题歌手 + 上一首/播放暂停/下一首 */
@Composable
private fun CcMediaCard(modifier: Modifier = Modifier) {
    val np = DuoState.nowPlaying
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(frosted).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val art = np?.art
            if (art != null) {
                Image(
                    bitmap = art.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) { Icon(CcIcons.musicNote, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(18.dp)) }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    np?.title ?: Lang.s(R.string.cc_not_playing),
                    fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    np?.artist.orEmpty(), fontSize = 10.sp,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            Icon(
                CcIcons.mediaPrev, Lang.s(R.string.cc_prev), tint = Color.White,
                modifier = Modifier.size(16.dp).noRipple { DuoNotificationListener.skipPrevious() }
            )
            Spacer(Modifier.width(16.dp))
            Icon(
                if (np?.playing == true) CcIcons.mediaPause else CcIcons.mediaPlay,
                Lang.s(R.string.cc_playpause), tint = Color.White,
                modifier = Modifier.size(20.dp).noRipple { DuoNotificationListener.togglePlayPause() }
            )
            Spacer(Modifier.width(16.dp))
            Icon(
                CcIcons.mediaNext, Lang.s(R.string.cc_next), tint = Color.White,
                modifier = Modifier.size(16.dp).noRipple { DuoNotificationListener.skipNext() }
            )
        }
    }
}
