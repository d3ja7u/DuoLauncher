package com.duolauncher.service

import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import android.view.KeyEvent

/**
 * 呼叫筛选服务：**把系统自带的来电界面挡住，只留灵动胶囊。**
 *
 * 原理：应用拿到「电话筛选」这个系统角色（ROLE_CALL_SCREENING）之后，
 * 来电时 Telecom 会先来问我们怎么处置，**在拿到答复之前它不画自己的来电界面**。
 * 所以只要在它超时之前给出答复（接听或拒接），系统那套来电界面就不会出现，
 * 屏幕上只剩我们自己的胶囊。
 *
 * 留了几秒窗口给用户在胶囊上点「接听 / 挂断」；
 * 用户没动的话会自动接听 —— 反正系统超时后也要显示它自己的界面，
 * 与其那样不如我们直接接管，通话状态由胶囊显示。
 */
class DuoCallScreeningService : CallScreeningService() {

    private val handler = Handler(Looper.getMainLooper())
    private var details: Call.Details? = null
    private var answered = false

    override fun onScreenCall(details: Call.Details) {
        this.details = details
        answered = false
        DuoCallController.onIncoming(this)
        // 超时兜底：用户没在胶囊上做选择，就自动接听
        // （系统那边等不到答复就会弹它自己的界面，那正是我们要挡的东西）
        handler.postDelayed({
            if (!answered) respond(accept = true)
        }, AUTO_ANSWER_MS)
    }

    /** 接听 */
    fun accept() = respond(accept = true)

    /** 拒接 / 挂断 */
    fun reject() = respond(accept = false)

    private fun respond(accept: Boolean) {
        if (answered) return
        answered = true
        val d = details
        details = null
        handler.removeCallbacksAndMessages(null)
        if (d == null) return
        val b = CallResponse.Builder()
        b.setSkipCallLog(true)
        // 跳过通话通知（Android 14 起才有这个选项）
        if (Build.VERSION.SDK_INT >= 34) b.setSkipNotification(true)
        if (!accept) b.setRejectCall(true)
        runCatching { respondToCall(d, b.build()) }
            .onFailure { Log.i("IslandDbg", "call respond failed: ${it.message}") }
        DuoCallController.onFinished(this)
    }

    companion object {
        /** 给用户看胶囊做选择的时间；系统自己等不到答复就会显示来电界面 */
        private const val AUTO_ANSWER_MS = 3_500L
    }
}

/**
 * 胶囊侧调用当前这次来电的入口。
 *
 * 系统只在应用拿到「电话筛选」角色时才会调起 [DuoCallScreeningService]；
 * 没拿到角色时这里一直是空，胶囊上的接听/挂断就走通知里原应用的动作。
 */
object DuoCallController {

    @Volatile private var pending: DuoCallScreeningService? = null

    /** 当前有没有正在等待用户接听的来电 */
    val hasIncoming: Boolean get() = pending != null

    internal fun onIncoming(s: DuoCallScreeningService) {
        pending = s
    }

    internal fun onFinished(s: DuoCallScreeningService) {
        if (pending === s) pending = null
    }

    /** 接听 */
    fun accept(): Boolean {
        val s = pending ?: return false
        s.accept()
        return true
    }

    /** 拒接（还没接听时） */
    fun reject(): Boolean {
        val s = pending ?: return false
        s.reject()
        return true
    }

    /**
     * 挂断已接通的电话。
     *
     * 走媒体键（KEYCODE_ENDCALL）：不需要任何电话类权限，系统会当成用户按了挂断键处理。
     * 通话界面自己的「挂断」按钮也是这条路。
     */
    fun hangUp(ctx: android.content.Context): Boolean {
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENDCALL)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENDCALL)
        return runCatching {
            am.dispatchMediaKeyEvent(down)
            am.dispatchMediaKeyEvent(up)
            true
        }.getOrDefault(false)
    }
}
