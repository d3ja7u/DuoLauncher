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

    /**
     * 展开卡里的操作按钮。
     *
     * 通话卡放「挂断」，录音卡放「暂停 / 结束」——参照 LiquidIsland 的做法：
     * 胶囊不只是显示状态，还要能直接操作，不然还得切回原应用去点。
     */
    data class Btn(
        val label: String,
        val action: () -> Unit,
        /** 危险操作（挂断 / 结束录音）用强调色 */
        val danger: Boolean = false,
        /**
         * 图标样式：0 = 文字按钮，1 = 暂停（双竖条），2 = 停止（红圈内方块），
         * 3 = 继续（三角）。
         *
         * 参照 iOS 语音备忘录：暂停是两条竖线，停止是红圈里一个方块，
         * 比「暂停」「结束」两个中文按钮更像系统原生控件。
         */
        val icon: Int = 0
    )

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
        val accent: Int? = null,
        /** 展开卡里的操作按钮（挂断 / 暂停 / 结束） */
        val buttons: List<Btn> = emptyList(),
        /**
         * 同时存在的第二个活动（音乐 + 通话这类）。
         *
         * 有值时胶囊会分成左右两段，右段是这个活动；点右段把它切到主位。
         * 只有活动类（通话 / 音乐 / 录音 / 录屏）才会并存，通知之类的瞬时事件不参与。
         */
        val alt: Content? = null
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
