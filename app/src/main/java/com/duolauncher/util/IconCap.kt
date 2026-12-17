package com.duolauncher.util

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/**
 * 487：图标位图降采样上限。
 * 图标包/系统图标的 Drawable 里可能藏着远大于显示尺寸的位图（图标包常见 512px+），
 * 上百个应用的图标 Drawable 长期驻留会把 native heap 顶到上百 MB。
 * 统一在入库前把 BitmapDrawable 缩到 maxPx 以内；矢量/Adaptive 图标原样放行。
 */
object IconCap {

    fun cap(d: Drawable, maxPx: Int = 256): Drawable {
        if (d !is BitmapDrawable) return d
        val b = d.bitmap ?: return d
        if (b.isRecycled) return d
        val w = b.width
        val h = b.height
        if (w <= maxPx && h <= maxPx) return d
        val scale = maxPx.toFloat() / maxOf(w, h)
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        return runCatching {
            val scaled = Bitmap.createScaledBitmap(b, nw, nh, true)
            if (scaled !== b) b.recycle()
            BitmapDrawable(null as Resources?, scaled)
        }.getOrDefault(d)
    }
}
