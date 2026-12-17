package com.duolauncher.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64

/**
 * 383：桌面状态栏镜像系统通知提醒图标。
 * 数据链：SystemUI（模块 hook）抓图标 → 广播 → 模块进程 NotifCache →
 * Provider notifs 路径（base64 PNG）→ 本对象解码为 Bitmap 列表。
 */
object NotifIcons {

    /** 模块进程缓存更新后的触发广播（无 payload，收到即重新拉取） */
    const val ACTION_CHANGED = "com.duolauncher.duostatus.NOTIFS_CHANGED"
    private val URI: Uri = Uri.parse("content://com.duolauncher.duostatus.settings/notifs")

    /** 388：只拉 base64 串（一次 binder + 游标遍历），解码交给 decode() */
    fun fetchRaw(ctx: Context): List<String> = runCatching {
        val out = mutableListOf<String>()
        ctx.contentResolver.query(URI, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex("icon")
            if (i >= 0) {
                while (c.moveToNext() && out.size < 8) {
                    c.getString(i)?.let { out.add(it) }
                }
            }
        }
        out
    }.getOrDefault(emptyList())

    /** 388：base64 → Bitmap；调用方确认 raw 变化后才解码 */
    fun decode(raw: List<String>): List<Bitmap> = raw.mapNotNull { b64 ->
        runCatching {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
            // 488：状态栏镜像图标显示尺寸很小，解码直接限到 96px 内
            val max = maxOf(b.width, b.height)
            if (max <= 96) b else Bitmap.createScaledBitmap(
                b, (b.width * 96f / max).toInt().coerceAtLeast(1),
                (b.height * 96f / max).toInt().coerceAtLeast(1), true
            )
        }.getOrNull()
    }

    fun fetch(ctx: Context): List<Bitmap> = decode(fetchRaw(ctx))
}
