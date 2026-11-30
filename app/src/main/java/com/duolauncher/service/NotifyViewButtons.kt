package com.duolauncher.service

import android.content.Context
import android.service.notification.StatusBarNotification
import android.view.View
import android.widget.FrameLayout

/**
 * 操作通知自定义视图（RemoteViews）里的按钮。
 *
 * 不少录音机用的是**自定义布局**的常驻通知，通知里没有标准的 [android.app.Notification.Action]，
 * 按钮是在 RemoteViews 上 setOnClickPendingIntent 绑上去的（纯图标、没有文字，按标题匹配不到）。
 *
 * 怎么点它：**不用反射去抠 RemoteViews 的内部字段**。Android 15 起那些字段被 hidden API
 * 拦掉（实测读出来全是 null：连视图 id 都取不到）。这里走公开 API ——
 * 把 RemoteViews 膨胀一份到本地，系统在膨胀时会给按钮挂上 OnClickListener，
 * 对它 `performClick()` 就等于点了通知里那个按钮，绑定的 PendingIntent 由原应用自己执行
 * （等于它启自己的服务，不受我们后台启服务限制）。
 *
 * 附带好处：**被隐藏的按钮照样能点**。本机 ROM 的录音机录音时只显示录音红点，
 * 「暂停」按钮是 GONE 的，但它的 PendingIntent 还在，照样能发出去。
 */
object NotifyViewButtons {

    /** 某个按钮的状态：通知里有没有、现在显不显示 */
    data class ButtonState(val exists: Boolean, val visible: Boolean)

    /**
     * 一次性把通知的自定义视图膨胀开，取出各组按钮的存在与可见状态。
     *
     * @param groups 组名 → 该组可能的视图资源名（按顺序取第一个存在的）
     */
    fun probe(
        context: Context,
        sbn: StatusBarNotification,
        groups: Map<String, List<String>>
    ): Map<String, ButtonState> {
        val out = HashMap<String, ButtonState>(groups.size)
        val root = inflate(context, sbn) ?: return out
        val pkg = sbn.packageName ?: return out
        val res = runCatching {
            context.packageManager.getResourcesForApplication(pkg)
        }.getOrNull() ?: return out
        for ((key, names) in groups) {
            var id = 0
            for (n in names) {
                val got = runCatching { res.getIdentifier(n, "id", pkg) }.getOrDefault(0)
                if (got != 0) {
                    id = got
                    break
                }
            }
            val v: View? = if (id != 0) root.findViewById(id) else null
            out[key] = ButtonState(v != null, v != null && v.visibility == View.VISIBLE)
        }
        return out
    }

    /**
     * 点通知自定义视图里的按钮（隐藏的按钮照样能点）。
     *
     * @return false 表示这个通知里没有可点的同名按钮
     */
    fun click(context: Context, sbn: StatusBarNotification, idNames: List<String>): Boolean {
        val root = inflate(context, sbn) ?: return false
        val pkg = sbn.packageName ?: return false
        val res = runCatching {
            context.packageManager.getResourcesForApplication(pkg)
        }.getOrNull() ?: return false
        for (name in idNames) {
            val id = runCatching { res.getIdentifier(name, "id", pkg) }.getOrDefault(0)
            if (id == 0) continue
            val v: View? = root.findViewById(id)
            if (v == null) continue
            val ok = runCatching { v.performClick(); true }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** 膨胀通知的自定义视图；大内容视图没有就用普通视图 */
    private fun inflate(context: Context, sbn: StatusBarNotification): View? {
        val n = runCatching { sbn.notification }.getOrNull() ?: return null
        val views = listOfNotNull(n.bigContentView, n.contentView)
        for (rv in views) {
            val root = runCatching {
                rv.apply(context, FrameLayout(context))
            }.getOrNull() ?: continue
            if (root != null) return root
        }
        return null
    }
}
