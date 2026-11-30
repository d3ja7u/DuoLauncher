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
    ) {
        /**
         * 只比「画出来长什么样」，不比 [action]。
         *
         * data class 自动生成的 equals 会拿 lambda 比引用，而每次 recompute 都新建
         * 一个 lambda —— 于是两个看起来一模一样的按钮永远「不相等」，按钮列表每次
         * 都被当成换了一批，覆盖层跟着白白重绘。
         */
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Btn) return false
            return label == other.label && danger == other.danger && icon == other.icon
        }

        override fun hashCode(): Int = (label.hashCode() * 31 + danger.hashCode()) * 31 + icon
    }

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
    ) {
        /**
         * 只比「画出来会不会不一样」，**不比 [action] / [sessionIntent]**。
         *
         * data class 自动生成的 equals 会把 lambda 拿来比引用，而 recompute 每跑一次
         * 就新建一个 lambda（`{ DuoNotificationListener.togglePlayPause() }`）——
         * 于是「内容其实没变」被判成「变了」，覆盖层每次都被叫醒重画一遍。
         * 音乐在播的时候，recompute 一秒要被触发好几次，这条判断就是常驻耗电的大头。
         *
         * [art] 用引用比较：封面 Bitmap 换了就是换了，没换就是同一张。
         */
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Content) return false
            if (key != other.key) return false
            if (text != other.text) return false
            if (detail != other.detail) return false
            if (pkg != other.pkg) return false
            if (accent != other.accent) return false
            if (art !== other.art) return false
            if (sessionIntent !== other.sessionIntent) return false
            if (buttons != other.buttons) return false
            return alt == other.alt
        }

        override fun hashCode(): Int {
            var h = key.hashCode()
            h = h * 31 + text.hashCode()
            h = h * 31 + detail.hashCode()
            h = h * 31 + (pkg?.hashCode() ?: 0)
            h = h * 31 + (accent ?: 0)
            h = h * 31 + (art?.hashCode() ?: 0)
            h = h * 31 + buttons.hashCode()
            h = h * 31 + (alt?.hashCode() ?: 0)
            return h
        }
    }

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
