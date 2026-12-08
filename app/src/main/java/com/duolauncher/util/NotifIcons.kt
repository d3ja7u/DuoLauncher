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

    fun fetch(ctx: Context): List<Bitmap> = runCatching {
        val out = mutableListOf<Bitmap>()
        ctx.contentResolver.query(URI, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex("icon")
            if (i >= 0) {
                while (c.moveToNext() && out.size < 8) {
                    val b64 = c.getString(i) ?: continue
                    runCatching {
                        val bytes = Base64.decode(b64, Base64.NO_WRAP)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { out.add(it) }
                    }
                }
            }
        }
        out
    }.getOrDefault(emptyList())
}
