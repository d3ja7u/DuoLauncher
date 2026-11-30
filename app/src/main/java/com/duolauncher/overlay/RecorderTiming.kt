package com.duolauncher.overlay

/**
 * 录音时长的计时器。
 *
 * **起点从通知的发布时间（postTime）拿。** 录音应用是「开始录的时候才发这条常驻通知」，
 * 之后不再刷新（实测录了 30 多秒，通知的 when 一直不变），所以这个时间就是本次录音的真实起点。
 * 这样即使启动器中途重启 / 重装，接管一段已经录了半小时的录音，也不会从零开始算，
 * 胶囊上的时长就跟录音机应用里显示的一致了。
 *
 * **暂停期间时长不该涨。** 靠通知里「暂停 / 继续」两个按钮的可见状态判断：
 * 在录 → 暂停时把正在跑的这一段结算掉；暂停 → 恢复时另开一段。
 * 累计的是「真正在录的时间」，跟录音机应用那个计时器口径相同。
 */
object RecorderTiming {

    /** 已结算的各段之和（毫秒） */
    private var accumMs = 0L

    /** 当前正在录的这一段的起点（墙钟），0 表示当前不在录 */
    private var segStart = 0L

    /** 当前是否在录 */
    private var recording = false

    /** 是否已经初始化过（第一帧只用来定锚点） */
    var inited = false
        private set

    /** 最近一次看到的通知发布时间 */
    @Volatile var postTime = 0L
        private set

    fun reset() {
        accumMs = 0L
        segStart = 0L
        recording = false
        inited = false
        postTime = 0L
    }

    /**
     * 每秒更新一次。
     *
     * @param recordingNow 现在是否在录（由通知里「暂停 / 继续」按钮的可见状态判断）
     * @param post 通知的发布时间（墙钟毫秒）——录音起点
     * @param now 当前墙钟
     */
    fun update(recordingNow: Boolean, post: Long, now: Long) {
        postTime = post
        if (!inited) {
            inited = true
            recording = recordingNow
            accumMs = 0L
            // 起点用通知发布时间；不可信（为 0 或比现在还晚）就用现在
            segStart = if (recordingNow) {
                if (post in 1..now) post else now
            } else 0L
            android.util.Log.i(
                "IslandDbg",
                "recorder timing init: recording=$recordingNow post=$post segStart=$segStart"
            )
            return
        }
        if (recordingNow == recording) return
        recording = recordingNow
        if (!recordingNow) {
            if (segStart > 0L) {
                accumMs += (now - segStart).coerceAtLeast(0L)
                segStart = 0L
            }
            android.util.Log.i("IslandDbg", "recorder paused: accum=$accumMs")
        } else {
            segStart = now
            android.util.Log.i("IslandDbg", "recorder resumed: accum=$accumMs")
        }
    }

    /** 当前已录时长（毫秒） */
    fun durationMs(now: Long): Long {
        if (!recording || segStart <= 0L) return accumMs
        return accumMs + (now - segStart).coerceAtLeast(0L)
    }
}
