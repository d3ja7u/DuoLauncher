package com.duolauncher.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 484：控制中心开关图标，iOS（SF Symbols）风格——细描边、圆头、几何简洁。
 * 全部手写在 24x24 viewport 里，颜色由 Icon 的 tint 统一控制。
 */
object CcIcons {

    private const val W = 1.8f
    private val CAP = StrokeCap.Round
    private val JOIN = StrokeJoin.Round

    private fun rad(d: Float) = Math.toRadians(d.toDouble()).toFloat()
    private fun px(cx: Float, cy: Float, r: Float, deg: Float) =
        cx + r * cos(rad(deg)) to cy + r * sin(rad(deg))

    /** 用三次贝塞尔分段逼近圆弧（每段 ≤90°） */
    private fun PathBuilder.arc(
        cx: Float, cy: Float, r: Float, startDeg: Float, sweepDeg: Float, move: Boolean = true
    ) {
        var a0 = startDeg
        var rest = sweepDeg
        if (move) {
            val (x, y) = px(cx, cy, r, a0)
            moveTo(x, y)
        }
        while (abs(rest) > 0.01f) {
            val seg = when {
                rest > 90f -> 90f
                rest < -90f -> -90f
                else -> rest
            }
            val a1 = a0 + seg
            val alpha = (4.0 / 3.0 * tan(Math.toRadians(seg.toDouble()) / 4)).toFloat()
            val (x0, y0) = px(cx, cy, r, a0)
            val (x3, y3) = px(cx, cy, r, a1)
            curveTo(
                x0 + alpha * r * -sin(rad(a0)), y0 + alpha * r * cos(rad(a0)),
                x3 - alpha * r * -sin(rad(a1)), y3 - alpha * r * cos(rad(a1)),
                x3, y3
            )
            a0 = a1
            rest -= seg
        }
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) =
        arc(cx, cy, r, 0f, 360f)

    /** 圆弧末端的实心箭头 */
    private fun PathBuilder.head(cx: Float, cy: Float, r: Float, deg: Float, len: Float = 2.4f) {
        val (x, y) = px(cx, cy, r, deg)
        val tx = -sin(rad(deg)); val ty = cos(rad(deg))
        val nx = cos(rad(deg)); val ny = sin(rad(deg))
        moveTo(x + tx * len, y + ty * len)
        lineTo(x + nx * len * 0.5f, y + ny * len * 0.5f)
        lineTo(x - nx * len * 0.5f, y - ny * len * 0.5f)
        close()
    }

    private fun PathBuilder.rrect(x0: Float, y0: Float, x1: Float, y1: Float, r: Float) {
        val k = 0.5523f * r
        moveTo(x0 + r, y0)
        lineTo(x1 - r, y0)
        curveTo(x1 - r + k, y0, x1, y0 + r - k, x1, y0 + r)
        lineTo(x1, y1 - r)
        curveTo(x1, y1 - r + k, x1 - r + k, y1, x1 - r, y1)
        lineTo(x0 + r, y1)
        curveTo(x0 + r - k, y1, x0, y1 - r + k, x0, y1 - r)
        lineTo(x0, y0 + r)
        curveTo(x0, y0 + r - k, x0 + r - k, y0, x0 + r, y0)
        close()
    }

    private fun builder() = ImageVector.Builder(
        defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f
    )

    private fun stroke(body: PathBuilder.() -> Unit): ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) { body() }
    }.build()

    private fun fill(body: PathBuilder.() -> Unit): ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) { body() }
    }.build()

    /** 飞行模式：实心飞机剪影 */
    val airplane: ImageVector = fill {
        moveTo(12f, 2.2f)
        lineTo(13.3f, 3.7f); lineTo(13.3f, 8.6f); lineTo(21.4f, 13.1f); lineTo(21.4f, 15f)
        lineTo(13.3f, 12.6f); lineTo(13.3f, 17.5f); lineTo(15.5f, 19.3f); lineTo(15.5f, 20.8f)
        lineTo(12f, 19.9f); lineTo(8.5f, 20.8f); lineTo(8.5f, 19.3f); lineTo(10.7f, 17.5f)
        lineTo(10.7f, 12.6f); lineTo(2.6f, 15f); lineTo(2.6f, 13.1f); lineTo(10.7f, 8.6f)
        lineTo(10.7f, 3.7f)
        close()
    }

    /** 移动数据：四根信号柱 */
    val cellular: ImageVector = fill {
        moveTo(3.9f, 20f); lineTo(3.9f, 15.7f); lineTo(6.3f, 15.7f); lineTo(6.3f, 20f); close()
        moveTo(8.7f, 20f); lineTo(8.7f, 12.7f); lineTo(11.1f, 12.7f); lineTo(11.1f, 20f); close()
        moveTo(13.5f, 20f); lineTo(13.5f, 9.7f); lineTo(15.9f, 9.7f); lineTo(15.9f, 20f); close()
        moveTo(18.3f, 20f); lineTo(18.3f, 6.7f); lineTo(20.7f, 6.7f); lineTo(20.7f, 20f); close()
    }

    /** Wi-Fi：三道弧 + 圆点 */
    val wifi: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            arc(12f, 18.6f, 4.7f, 225f, 90f)
            arc(12f, 18.6f, 8f, 225f, 90f)
            arc(12f, 18.6f, 11.3f, 225f, 90f)
        }
        path(fill = SolidColor(Color.Black)) { circle(12f, 18.6f, 1.9f) }
    }.build()

    /** 蓝牙：符文折线 */
    val bluetooth: ImageVector = stroke {
        moveTo(7.3f, 7.3f); lineTo(16.7f, 16.7f); lineTo(12f, 20.8f)
        lineTo(12f, 3.2f); lineTo(16.7f, 7.3f); lineTo(7.3f, 16.7f)
    }

    /** 自动旋转：竖屏 + 两侧环形箭头 */
    val rotate: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            rrect(9.2f, 6.4f, 14.8f, 17.6f, 1.8f)
            arc(12f, 12f, 9.4f, 196f, 58f)
            arc(12f, 12f, 9.4f, 16f, 58f)
        }
        path(fill = SolidColor(Color.Black)) {
            head(12f, 12f, 9.4f, 254f, 2.2f)
            head(12f, 12f, 9.4f, 74f, 2.2f)
        }
    }.build()

    /** 勿扰：月牙 */
    val dnd: ImageVector = fill {
        arc(12f, 12f, 8.8f, 315f, 270f)
        arc(12f, 8.6f, 6.83f, 204.35f, -228.7f, move = false)
        close()
    }

    /** 亮度：太阳（圆芯 + 八道光芒） */
    val sun: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) { circle(12f, 12f, 3.2f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            for (i in 0 until 8) {
                val a = i * 45f
                val (x0, y0) = px(12f, 12f, 5.6f, a)
                val (x1, y1) = px(12f, 12f, 7.9f, a)
                moveTo(x0, y0); lineTo(x1, y1)
            }
        }
    }.build()

    /** 音量：喇叭 + 两道声波 */
    val speaker: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(3.6f, 9.6f); lineTo(3.6f, 14.4f); lineTo(6.9f, 14.4f)
            lineTo(11.2f, 18.2f); lineTo(11.2f, 5.8f); lineTo(6.9f, 9.6f)
            close()
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            arc(12.6f, 12f, 3.5f, -45f, 90f)
            arc(12.6f, 12f, 6.1f, -45f, 90f)
        }
    }.build()

    /** 静音：喇叭 + 叉 */
    val speakerSlash: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(3.6f, 9.6f); lineTo(3.6f, 14.4f); lineTo(6.9f, 14.4f)
            lineTo(11.2f, 18.2f); lineTo(11.2f, 5.8f); lineTo(6.9f, 9.6f)
            close()
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W + 0.1f, strokeLineCap = CAP
        ) {
            moveTo(14f, 9f); lineTo(20f, 15f)
            moveTo(20f, 9f); lineTo(14f, 15f)
        }
    }.build()

    /** 手电筒 */
    val torch: ImageVector = fill {
        moveTo(9.4f, 2.6f); lineTo(14.6f, 2.6f); lineTo(14.6f, 5f); lineTo(13.4f, 6.8f)
        lineTo(13.4f, 8.2f); lineTo(10.6f, 8.2f); lineTo(10.6f, 6.8f); lineTo(9.4f, 5f)
        close()
        moveTo(10.6f, 9.6f); lineTo(13.4f, 9.6f); lineTo(13.4f, 18.6f)
        curveTo(13.4f, 20.3f, 12.8f, 21.2f, 12f, 21.2f)
        curveTo(11.2f, 21.2f, 10.6f, 20.3f, 10.6f, 18.6f)
        close()
    }

    /** 热点：中心点 + 两侧辐射弧 */
    val hotspot: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) { circle(12f, 12f, 1.9f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            arc(12f, 12f, 4.7f, 135f, 90f)
            arc(12f, 12f, 4.7f, -45f, 90f)
            arc(12f, 12f, 7.9f, 135f, 90f)
            arc(12f, 12f, 7.9f, -45f, 90f)
        }
    }.build()

    /** NFC：非接触支付波纹 */
    val nfc: ImageVector = stroke {
        arc(4.5f, 12f, 5f, -55f, 110f)
        arc(4.5f, 12f, 9f, -55f, 110f)
        arc(4.5f, 12f, 13f, -55f, 110f)
        arc(4.5f, 12f, 17f, -55f, 110f)
    }

    /** 定位：导航箭头 */
    val location: ImageVector = fill {
        moveTo(21.2f, 2.8f); lineTo(13.9f, 21.2f); lineTo(10.9f, 13.1f); lineTo(2.8f, 10.1f)
        close()
    }

    /** 同步：双环箭头 */
    val sync: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            arc(12f, 12f, 6.5f, 197f, 145f)
            arc(12f, 12f, 6.5f, 17f, 145f)
        }
        path(fill = SolidColor(Color.Black)) {
            head(12f, 12f, 6.5f, 342f)
            head(12f, 12f, 6.5f, 162f)
        }
    }.build()

    /** 深色模式：半实心圆 */
    val darkHalf: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) { circle(12f, 12f, 7.6f) }
        path(fill = SolidColor(Color.Black)) {
            arc(12f, 12f, 7.6f, -90f, 180f)
            close()
        }
    }.build()

    /** 投屏：AirPlay（屏幕 + 三角） */
    val airplay: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineJoin = JOIN
        ) { rrect(2.8f, 5.2f, 21.2f, 16.4f, 2.2f) }
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 21.4f); lineTo(7f, 14.6f); lineTo(17f, 14.6f)
            close()
        }
    }.build()

    /** 更多/系统：三横滑杆 */
    val sliders: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            moveTo(3.5f, 6.8f); lineTo(20.5f, 6.8f)
            moveTo(3.5f, 12f); lineTo(20.5f, 12f)
            moveTo(3.5f, 17.2f); lineTo(20.5f, 17.2f)
        }
        path(fill = SolidColor(Color.Black)) {
            circle(15.5f, 6.8f, 2.1f)
            circle(8.5f, 12f, 2.1f)
            circle(16.5f, 17.2f, 2.1f)
        }
    }.build()

    /** 铃铛（通知/铃声）：上半圆顶 + 喇叭裙边 + 下摆锤 */
    val bell: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            arc(12f, 9.6f, 5.9f, 180f, 180f)
            lineTo(17.9f, 13.1f)
            lineTo(19.5f, 16.1f)
            lineTo(4.5f, 16.1f)
            lineTo(6.1f, 13.1f)
            close()
            moveTo(12f, 3.7f); lineTo(12f, 3.8f)
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) { arc(12f, 16.4f, 2.1f, 0f, 180f) }
    }.build()

    /** 铃铛划线（静音） */
    val bellSlash: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            arc(12f, 9.6f, 5.9f, 180f, 180f)
            lineTo(17.9f, 13.1f)
            lineTo(19.5f, 16.1f)
            lineTo(4.5f, 16.1f)
            lineTo(6.1f, 13.1f)
            close()
            moveTo(9.9f, 16.4f); arc(12f, 16.4f, 2.1f, 180f, -180f, move = false)
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) { moveTo(4.6f, 4.2f); lineTo(19.4f, 19.8f) }
    }.build()

    /** 旋转锁：挂锁 + 环绕箭头（参考图方向锁定钮） */
    val lockRotate: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineJoin = JOIN
        ) { rrect(8.7f, 10.6f, 15.3f, 16.2f, 1.7f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) { arc(12f, 10.6f, 3.3f, 180f, 180f) }
        path(fill = SolidColor(Color.Black)) { circle(12f, 13.4f, 1.15f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.3f, strokeLineCap = CAP
        ) { arc(12f, 12.6f, 9.5f, 250f, 165f) }
        path(fill = SolidColor(Color.Black)) { head(12f, 12.6f, 9.5f, 55f, 3.2f) }
    }.build()

    /** 加号 */
    val plus: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W + 0.2f, strokeLineCap = CAP
        ) {
            moveTo(12f, 5.2f); lineTo(12f, 18.8f)
            moveTo(5.2f, 12f); lineTo(18.8f, 12f)
        }
    }.build()

    /** 电源：开口圆 + 竖线 */
    val power: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            arc(12f, 13f, 7.1f, 305f, 290f)
            moveTo(12f, 4.4f); lineTo(12f, 11.6f)
        }
    }.build()

    /** 主页：屋顶 + 墙 */
    val home: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            moveTo(4.4f, 11.2f); lineTo(12f, 4.8f); lineTo(19.6f, 11.2f)
            moveTo(6.4f, 9.8f); lineTo(6.4f, 18.8f); lineTo(17.6f, 18.8f); lineTo(17.6f, 9.8f)
        }
    }.build()

    /** 实心爱心 */
    val heartFill: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 20.2f)
            curveTo(5.2f, 15f, 3.4f, 10.6f, 6.2f, 7.7f)
            curveTo(8.5f, 5.3f, 11.2f, 6.3f, 12f, 8.4f)
            curveTo(12.8f, 6.3f, 15.5f, 5.3f, 17.8f, 7.7f)
            curveTo(20.6f, 10.6f, 18.8f, 15f, 12f, 20.2f)
            close()
        }
    }.build()

    /** 媒体：上一曲（竖条 + 左三角） */
    val mediaPrev: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(18.6f, 5.6f); lineTo(9.8f, 12f); lineTo(18.6f, 18.4f); close()
            moveTo(5.6f, 5.6f); lineTo(8.2f, 5.6f); lineTo(8.2f, 18.4f); lineTo(5.6f, 18.4f); close()
        }
    }.build()

    /** 媒体：下一曲 */
    val mediaNext: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(5.4f, 5.6f); lineTo(14.2f, 12f); lineTo(5.4f, 18.4f); close()
            moveTo(15.8f, 5.6f); lineTo(18.4f, 5.6f); lineTo(18.4f, 18.4f); lineTo(15.8f, 18.4f); close()
        }
    }.build()

    /** 媒体：暂停（双竖条） */
    val mediaPause: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7.6f, 5.4f); lineTo(10.4f, 5.4f); lineTo(10.4f, 18.6f); lineTo(7.6f, 18.6f); close()
            moveTo(13.6f, 5.4f); lineTo(16.4f, 5.4f); lineTo(16.4f, 18.6f); lineTo(13.6f, 18.6f); close()
        }
    }.build()

    /** 媒体：播放（右三角） */
    val mediaPlay: ImageVector = builder().apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(8.4f, 5.2f); lineTo(18.6f, 12f); lineTo(8.4f, 18.8f); close()
        }
    }.build()

    /** 音符（无媒体时占位） */
    val musicNote: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            moveTo(10.6f, 17.4f); lineTo(10.6f, 6.2f); lineTo(17.4f, 4.6f); lineTo(17.4f, 15.6f)
        }
        path(fill = SolidColor(Color.Black)) {
            circle(8.2f, 17.6f, 2.5f)
            circle(15f, 15.8f, 2.5f)
        }
    }.build()

    /** 秒表/计时器 */
    val timer: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) {
            circle(12f, 13.6f, 6.6f)
            moveTo(12f, 3.4f); lineTo(12f, 5.4f)
            moveTo(9.8f, 3.4f); lineTo(14.2f, 3.4f)
            moveTo(12f, 13.6f); lineTo(15f, 10.8f)
        }
    }.build()

    /** 翻译：前后两个对话泡 */
    val translate: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.2f, strokeLineJoin = JOIN
        ) { rrect(3.2f, 4.2f, 13.6f, 12.6f, 2.4f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.2f,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            moveTo(6.2f, 6.6f); lineTo(8.4f, 10.4f); lineTo(10.6f, 6.6f)
            moveTo(7.1f, 9.1f); lineTo(9.7f, 9.1f)
        }
        path(fill = SolidColor(Color.Black)) {
            rrect(10.4f, 11.4f, 20.8f, 19.8f, 2.4f)
        }
    }.build()

    /** 录屏：圆环 + 实心圆点 */
    val record: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineCap = CAP
        ) { circle(12f, 12f, 7.6f) }
        path(fill = SolidColor(Color.Black)) { circle(12f, 12f, 3.3f) }
    }.build()

    /** 钱包：卡包 + 卡口 */
    val wallet: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineJoin = JOIN
        ) { rrect(3.4f, 6.2f, 20.6f, 17.8f, 2.6f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.2f,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            moveTo(3.4f, 9.4f); lineTo(16.4f, 9.4f)
            moveTo(6.2f, 6.2f); lineTo(15.4f, 4.2f); lineTo(17.4f, 6.2f)
        }
        path(fill = SolidColor(Color.Black)) { circle(17.2f, 13.6f, 1.3f) }
    }.build()

    /** 计算器：机身 + 屏 + 四键 */
    val calc: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineJoin = JOIN
        ) { rrect(5.8f, 3.4f, 18.2f, 20.6f, 2.4f) }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.3f, strokeLineJoin = JOIN
        ) { rrect(8.4f, 6f, 15.6f, 9.4f, 1.2f) }
        path(fill = SolidColor(Color.Black)) {
            circle(9.8f, 12.8f, 1.15f)
            circle(14.2f, 12.8f, 1.15f)
            circle(9.8f, 16.8f, 1.15f)
            circle(14.2f, 16.8f, 1.15f)
        }
    }.build()

    /** 相机：机身 + 取景 bump + 镜头 */
    val camera: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W, strokeLineJoin = JOIN
        ) {
            rrect(3.2f, 7f, 20.8f, 18.6f, 2.8f)
            moveTo(8.4f, 7f); lineTo(9.6f, 4.8f); lineTo(14.4f, 4.8f); lineTo(15.6f, 7f)
        }
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.2f, strokeLineCap = CAP
        ) { circle(12f, 12.8f, 3.3f) }
    }.build()

    /** 上下小箭头（专注模式 pill） */
    val chevronsUpDown: ImageVector = builder().apply {
        path(
            stroke = SolidColor(Color.Black), strokeLineWidth = W - 0.2f,
            strokeLineCap = CAP, strokeLineJoin = JOIN
        ) {
            moveTo(8.6f, 9.4f); lineTo(12f, 6f); lineTo(15.4f, 9.4f)
            moveTo(8.6f, 14.6f); lineTo(12f, 18f); lineTo(15.4f, 14.6f)
        }
    }.build()
}
