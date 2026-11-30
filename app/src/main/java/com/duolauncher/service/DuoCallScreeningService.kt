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
        DuoCallController.attachContext(this)
        DuoCallController.onIncoming(this)
        // 系统只等我们 3 秒，逾时就当「允许」放行，系统自己的来电界面照样会画出来。
        // 所以这里立刻答复「允许」，然后自己把电话接掉 —— 接掉之后系统就没界面可画了，
        // 屏幕上只剩我们自己的胶囊。
        respond(accept = true)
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
        if (accept) {
            // 允许之后马上自己接听：系统就不会再画它的来电界面了。
            // 接听失败（没给「电话」权限）也不要紧，系统会照常显示来电界面，不会漏接。
            handler.postDelayed({ DuoCallController.acceptRinging(null) }, 200L)
        }
        DuoCallController.onFinished(this)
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

    /** 服务的上下文，用来调系统电话 API */
    @Volatile private var ctx: android.content.Context? = null

    /** 当前有没有正在等待用户接听的来电 */
    val hasIncoming: Boolean get() = pending != null

    internal fun attachContext(c: android.content.Context) {
        ctx = c.applicationContext
    }

    internal fun onIncoming(s: DuoCallScreeningService) {
        pending = s
    }

    internal fun onFinished(s: DuoCallScreeningService) {
        if (pending === s) pending = null
    }

    /**
     * 自己把响铃中的电话接掉。
     *
     * 这是「屏蔽系统来电界面」的关键：光「允许」来电，系统照样会画它自己的界面；
     * 只有自己接掉，它才没有界面可画。需要系统的「电话」权限（ANSWER_PHONE_CALLS），
     * 没给权限就接不了 —— 那种情况下系统会照常弹界面，不会漏接电话。
     */
    fun acceptRinging(c: android.content.Context?): Boolean {
        val cc = c ?: ctx ?: return false
        return runCatching {
            val tm = cc.getSystemService(android.content.Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (tm == null) return false
            tm.acceptRingingCall()
            true
        }.getOrDefault(false)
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
