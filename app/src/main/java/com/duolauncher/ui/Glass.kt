package com.duolauncher.ui

import android.annotation.SuppressLint
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.duolauncher.data.AppInfo
import com.duolauncher.data.DuoState
import com.duolauncher.data.IconPacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 取当前系统壁纸作为毛玻璃的模糊底图（动态壁纸时返回 null，自动降级为纯色玻璃） */
@Composable
@SuppressLint("MissingPermission") // 同上：读到就用，读不到 runCatching 降级为纯色底，不申请存储权限
fun rememberWallpaperBitmap(): Bitmap? {
    val ctx = LocalContext.current
    // 壁纸自动切换后 version 递增，强制重新取一次系统壁纸，避免毛玻璃底图还是旧图
    val version = DuoState.wallpaperVersion
    // 解码系统壁纸 + 缩放是一次几 MB 的位图操作，旧实现放在组合里同步做，
    // 冷启动第一帧要等它做完（实测 20–40ms）。这里挪到 IO 线程，先出界面再补图，
    // GlassBackdrop 对 null 已有降级路径（只铺色调层），不会闪白屏。
    return produceState<Bitmap?>(initialValue = null, ctx, version) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val d = WallpaperManager.getInstance(ctx).drawable ?: return@runCatching null
                // 毛玻璃底图最终只缩到 140px 宽显示，720x1440(约 4MB) 纯属浪费；
                // 每次换壁纸都会重建一张，降到 360x720 后常驻内存减少约 3/4。
                val w = (d.intrinsicWidth.takeIf { it > 0 } ?: 360).coerceAtMost(360)
                val h = (d.intrinsicHeight.takeIf { it > 0 } ?: 720).coerceAtMost(720)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                d.setBounds(0, 0, w, h)
                d.draw(c)
                b
            }.getOrNull()
        }
    }.value
}

@Composable
fun rememberDrawablePainter(drawable: Drawable): Painter = remember(drawable) {
    object : Painter() {
        override val intrinsicSize: Size
            get() = Size(
                drawable.intrinsicWidth.coerceAtLeast(1).toFloat(),
                drawable.intrinsicHeight.coerceAtLeast(1).toFloat()
            )

        override fun DrawScope.onDraw() {
            drawIntoCanvas { canvas ->
                drawable.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
                drawable.draw(canvas.nativeCanvas)
            }
        }
    }
}

/**
 * 应用图标的统一入口：优先用手动指定的图标，其次用图标包自动匹配，最后退回系统图标。
 * 任何地方要画应用图标都走这里，切换图标包 / 单独换图标后全都会同步刷新。
 */
/**
 * iOS 透明玻璃图标用的单色白 glyph。
 * Android 图标没有独立 glyph 层，这里用亮度掩膜反推：亮度中位数当「底色」，
 * 比较两侧展幅决定极性（glyph 比底色亮 / 比底色暗），smoothstep 收边，
 * 得到干净的白色轮廓叠在玻璃片上（比降饱和磨砂清晰得多）。
 */
@Composable
fun rememberGlassGlyph(app: AppInfo): ImageBitmap? {
    val src = rememberAppIcon(app)
    return remember(src) {
        runCatching {
            val w = src.intrinsicWidth.takeIf { it > 0 } ?: 144
            val h = src.intrinsicHeight.takeIf { it > 0 } ?: 144
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            src.setBounds(0, 0, w, h)
            src.draw(cv)
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val lums = IntArray(w * h)
            val hist = IntArray(256)
            var opaque = 0
            for (i in px.indices) {
                val a = (px[i] ushr 24) and 0xFF
                if (a < 8) { lums[i] = -1; continue }
                val r = (px[i] shr 16) and 0xFF
                val g = (px[i] shr 8) and 0xFF
                val b = px[i] and 0xFF
                val l = (r * 77 + g * 150 + b * 29) shr 8
                lums[i] = l; hist[l]++; opaque++
            }
            if (opaque == 0) return@runCatching null
            var acc = 0; var med = 255
            for (l in 0..255) { acc += hist[l]; if (acc >= opaque / 2) { med = l; break } }
            var mn = 255; var mx = 0
            for (l in 0..255) if (hist[l] > 0) { if (l < mn) mn = l; if (l > mx) mx = l }
            val lightGlyph = (mx - med) >= (med - mn)
            val t0: Float; val span: Float
            // 337：阈值放宽（0.25→0.12、展幅 0.55→0.38），低对比的图标元素也能进掩膜，更接近墨水屏的完整轮廓
            if (lightGlyph) { t0 = med + (mx - med) * 0.12f; span = maxOf(18f, (mx - med) * 0.38f) }
            else { t0 = med - (med - mn) * 0.12f; span = maxOf(18f, (med - mn) * 0.38f) }
            for (i in px.indices) {
                val l = lums[i]
                if (l < 0) { px[i] = 0; continue }
                val d = if (lightGlyph) (l - t0) else (t0 - l)
                var k = (d / span).coerceIn(0f, 1f)
                k = k * k * (3f - 2f * k)
                px[i] = ((k * 255).toInt() shl 24) or 0x00FFFFFF   // 337：纯白不透明，墨水屏式高对比
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            bmp.asImageBitmap()
        }.getOrNull()
    }
}

@Composable
fun rememberAppIcon(app: AppInfo): Drawable {
    val ctx = LocalContext.current
    val pack = DuoState.iconPack
    val ov = DuoState.iconOverride[app.id]
    return remember(pack, ov, app.id, app.activityClass, app.icon) {
        runCatching { IconPacks.resolveIcon(ctx, pack, app) }.getOrNull() ?: app.icon
    }
}

/** 把壁纸缩到很小再放大显示，天然得到柔和虚化（不依赖 RenderEffect 模糊半径上限，全机型稳定） */
@Composable
fun rememberBlurredWallpaper(src: Bitmap?): Bitmap? {
    return remember(src) {
        src?.let { b ->
            val w = 140
            val h = ((b.height * w.toFloat() / b.width).toInt()).coerceAtLeast(1)
            runCatching { Bitmap.createScaledBitmap(b, w, h, true) }.getOrNull()
        }
    }
}

/** 全屏毛玻璃背景：先缩再放得到虚化壁纸 + 一层极淡的玻璃色调，呈现 iOS 磨砂质感 */
@Composable
fun GlassBackdrop(
    wallpaper: Bitmap?,
    level: Float,
    dark: Boolean,
    modifier: Modifier = Modifier,
    extraDim: Float = 0f
) {
    Box(modifier.fillMaxSize()) {
        val small = rememberBlurredWallpaper(wallpaper)
        if (small != null) {
            Image(
                bitmap = small.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        // 极淡色调层：轻微统一明暗、增强磨砂感；浅色不冲成白板，深色略压保证可读
        val baseAlpha = if (dark) (0.22f + 0.12f * level) else (0.10f + 0.08f * level)
        val tint = if (dark) Color(0xFF0E111A) else Color(0xFFEEF2FB)
        Box(
            Modifier
                .fillMaxSize()
                .background(tint.copy(alpha = (baseAlpha + extraDim).coerceIn(0f, 0.95f)))
        )
    }
}

/** 玻璃面板（卡片 / 胶囊 / 对话框）。
 *  [fill] 底色强度倍率：传小值（如 0.3）即得到「细边框 + 半透明」的轮廓底，而非实心白板 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 28.dp,
    level: Float = 0.55f,
    dark: Boolean = false,
    fill: Float = 1f,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(radius)
    val base = if (dark) Color(0xFF1B2030) else Color.White
    Box(
        modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        base.copy(alpha = (0.30f + 0.18f * level) * fill),
                        base.copy(alpha = (0.16f + 0.16f * level) * fill)
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = if (dark) 0.18f else 0.48f), shape)
    ) {
        // 顶部高光，模拟 iOS 玻璃边缘。
        // 必须用 matchParentSize()（不参与父 Box 尺寸计算）而不是 fillMaxSize()：
        // 后者会把自己的最大高度当成需求，导致没写固定高度的玻璃卡（如侧边栏）
        // 被拉到父容器的可用高度，底下一大片空白玻璃。
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = if (dark) 0.10f else 0.22f), Color.Transparent),
                        endY = 140f
                    )
                )
        )
        content()
    }
}

val onGlassLight = Color(0xFF1A1D26)
val onGlassDark = Color(0xFFF3F6FF)

@Composable
fun glassTextColor(dark: Boolean): Color = if (dark) onGlassDark else onGlassLight

@Composable
fun glassSubTextColor(dark: Boolean): Color =
    if (dark) Color(0xFFB9C1D6) else Color(0xFF4B5262)

fun squircle(percent: Int = 24): RoundedCornerShape = RoundedCornerShape(percent)
