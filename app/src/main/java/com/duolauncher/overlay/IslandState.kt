package com.duolauncher.overlay

import android.app.PendingIntent
import android.graphics.Bitmap

/**
 * 灵动岛当前要显示的内容。
 *
 * 不用 Compose State：发布方既有无障碍服务也有通知监听服务，接收方只有覆盖层那个 View，
 * 用普通监听器就够，且不会把 Compose 的重组句柄带进常驻服务里。
 */
object IslandState {
    data class Content(
        /** 触发项 key，见 [IslandTriggers.ALL] */
        val key: String,
        val text: String,
        /** 副标题，可为空 */
        val detail: String = "",
        /** 点击岛要做的动作；null = 不响应点击 */
        val action: (() -> Unit)? = null,
        /** 展开面板里点击标题要跳转的应用包名 */
        val pkg: String? = null,
        /** 媒体会话的 Activity PendingIntent，优先于包名跳转 */
        val sessionIntent: PendingIntent? = null,
        /** 音乐封面；收起态圆形、展开态圆角方形 */
        val art: Bitmap? = null,
        /** 封面配色提取色，给频谱用 */
        val accent: Int? = null
    )

    @Volatile
    private var currentValue: Content? = null
    val current: Content? get() = currentValue

    private val listeners = mutableSetOf<(Content?) -> Unit>()

    fun publish(content: Content?) {
        // 常驻态每次刷新都会重新构造 idle，内容一样就别再走一遍绘制
        if (content == currentValue) return
        currentValue = content
        listeners.toList().forEach { runCatching { it(content) } }
    }

    fun clearIf(key: String) {
        if (currentValue?.key == key) publish(null)
    }

    fun addListener(listener: (Content?) -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
        runCatching { listener(currentValue) }
    }

    fun removeListener(listener: (Content?) -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }
}
