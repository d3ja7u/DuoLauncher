package com.duolauncher.util

import android.app.role.RoleManager
import android.content.Context
import android.os.Build

/**
 * 「电话筛选」系统角色的申请与查询。
 *
 * 拿到这个角色之后，来电时系统会先来问我们怎么处置，**在拿到答复之前它不画自己的来电界面**，
 * 屏幕上只剩灵动胶囊（配合 [com.duolauncher.service.DuoCallScreeningService]）。
 *
 * 这是系统角色，不是权限：用户在系统弹窗里确认一下就行，
 * 不需要给「电话」类权限，也不需要给通话记录访问权。
 */
object CallScreeningRole {

    /** 系统是否支持这个角色 */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private fun manager(ctx: Context): RoleManager? {
        if (!supported) return null
        return runCatching { ctx.getSystemService(RoleManager::class.java) }.getOrNull()
    }

    /** 当前是否已经拿到角色 */
    fun isGranted(ctx: Context): Boolean {
        val rm = manager(ctx) ?: return false
        return runCatching {
            rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
                rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }.getOrDefault(false)
    }

    /** 弹出系统的角色申请页 */
    fun request(ctx: Context): Boolean {
        val rm = manager(ctx) ?: return false
        val ok = runCatching {
            rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)
        }.getOrDefault(false)
        if (!ok) return false
        val intent = runCatching {
            rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        }.getOrNull() ?: return false
        return runCatching {
            ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
