package com.duolauncher.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Intent
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.duolauncher.data.AppRepository
import com.duolauncher.data.DuoState
import com.duolauncher.overlay.GlobalDockOverlay
import com.duolauncher.util.Lang
import com.duolauncher.util.LetterKeys
import com.duolauncher.util.ShortcutActions
import com.duolauncher.util.ShortcutManager
import com.duolauncher.util.SystemLetterShortcuts
import java.util.concurrent.TimeUnit

/** 534：可编辑输入缓存的有效窗口——这段时间内有过可编辑控件输入，字母键一律让位（不启动） */
private const val EDITABLE_FRESH_MS = 3000L

/**
 * 纯「锁屏」用途的无障碍服务。
 *
 * 只调用 [performGlobalAction] 的 GLOBAL_ACTION_LOCK_SCREEN，不读取窗口内容
 * （accessibility-service 里 canRetrieveWindowContent=false、不监听按键），
 * 因此系统权限页对它的描述是最小的一组。
 *
 * 之所以走无障碍而不是设备管理员：DPM.lockNow 需要用户把整个应用设为「设备管理员」，
 * 权限面过大（含擦除数据等），而 GLOBAL_ACTION_LOCK_SCREEN 只要求无障碍开关。
 */
class DuoLockService : AccessibilityService() {

    /** 正在按住的可绑定按键；-1 表示没有 */
    private var pressedCode = -1
    private var pressedAt = 0L

    /**
     * 只监听两个系统快捷键页所在的包（包过滤在系统侧完成），用来读字母键绑定。
     *
     * 不能只在启动器的「按键设置」页里临时开监听：用户在系统设置里改完字母键，
     * 再回到启动器时系统页早就关了，什么也读不到——2026-11-26 齐老师新配的长按 A
     * 就是这么丢的。改成常驻包过滤后，谁打开系统页都会被读到，平时没有任何唤醒。
     */
    private val captureHandler = Handler(Looper.getMainLooper())
    // ── 527：沉浸式全屏（看图 / 放视频）检测，命中时撤全局程序坞触控条 ──
    private val fsHandler = Handler(Looper.getMainLooper())
    private var fsCheckRunnable: Runnable? = null
    private var lastFsCheck = 0L
    /** 534：焦点窗铺满但系统栏未消失时的轮询复判计数（上限 8 次 ≈2s） */
    private var fsRetry = 0
    private var captureRunnable: Runnable? = null
    /** 跳转后「滚到该字母」的排队任务，多个窗口事件只留最后一个 */
    private var revealRunnable: Runnable? = null
    private var shortcutRunnable: Runnable? = null

    /** 列表页当前停在哪个 tab（"short"/"long"）：该页读不到选中态，只能记住我们点过哪个 */
    private var shortcutTabPress: String? = null
    /** 上次确认 tab 的时刻：只在这之后一小段时间内认它，避免上一轮跳转的档位残留到下一轮 */
    private var shortcutTabPressAt = 0L
    /** 上一次收到事件的包名，用来判断「是不是重新进了这一页」 */
    private var lastEventPkg: String? = null

    /**
     * 534：最近一次「焦点在可编辑控件 / 可编辑控件有输入」的时刻。
     * 微信等应用输入焦点链异常：rootInActiveWindow.findFocus(FOCUS_INPUT) 拿不到
     * 输入框，字母键会误判成「没在打字」直接触发启动。事件缓存兜底：
     * EDITABLE_FRESH_MS 内有过可编辑输入也让位。
     */
    @Volatile private var lastEditableInputAt = 0L
    // 535：最近前台包（无障碍事件记录），供包级让位判定
    @Volatile private var lastFgPkg: String? = null
    // 536：上一次字母键 DOWN 时刻（连击=打字节奏判定）
    @Volatile private var lastLetterDownAt = 0L
    // 535：输入重灾区应用包级让位——微信焦点链异常，三层兜底抓不稳，直接不让字母键触发快捷键
    // 545：按用户要求撤销哔哩让位（f 全屏键冲突）；名单回到微信/企微
    // 557：闲鱼输入也会触发快捷键（自定义输入框焦点/可编辑信号缺失）——加入让位名单
    private val ALWAYS_YIELD_PACKS = setOf("com.tencent.mm", "com.tencent.wework", "com.taobao.idlefish")

    /** 列表页兜底轮询是否在跑（避免每次事件都叠一条链） */
    private var kbPolling = false

    private fun dbg(): Boolean =
        (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /**
     * 实例在 onCreate 就登记，而不是等 onServiceConnected。
     *
     * 系统把服务「建好」到「回调 onServiceConnected」之间有一次 Binder 往返，
     * 界面恰好在这段时间里采样就看得到「已开启但未连接」——其实服务已经在跑了。
     * 提前登记可以消掉这段假空窗；[performGlobalAction] 要在连接完成后才有效，
     * 所以调用方仍以 [lockScreen] 的返回值为准。
     */
    override fun onCreate() {
        super.onCreate()
        instance = this
        // 覆盖层读的是 DuoState 里的开关/尺寸，而 DuoState 之前只由 Activity 和通知监听服务负责加载。
        // 服务先连上时这里还是默认值（灵动胶囊=关），ensure 就会直接跳过、窗口一直不挂，
        // 表现成「无障碍已连接但设置页一直显示未挂载」。自己加载一次，别赌别人先跑。
        com.duolauncher.data.DuoState.init(applicationContext)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // 覆盖安装后服务会稍晚才连上；连上就立刻装好包过滤监听
        applyCaptureConfig()
        // 灵动岛挂在这个无障碍服务上：TYPE_ACCESSIBILITY_OVERLAY 不需要额外悬浮窗授权，
        // 服务断开时覆盖层也会被系统一起收掉
        com.duolauncher.overlay.IslandOverlay.ensure(this)
        com.duolauncher.overlay.GlobalDockOverlay.ensure(this)
        com.duolauncher.overlay.IslandTriggers.start(this)
        // 进程刚起来时 DuoState 的存档可能还没落定，ensure 会看到默认的「关」而跳过挂窗。
        // 稍后再对齐一次，避免用户明明开着灵动岛、重启后却要进设置里拨一下开关才出现。
        // 用独立 Handler：captureHandler 会被 cancelChains() 一次性清掉所有延时任务，
        // 服务刚连上时系统可能紧接着走一次 unbind，那条对齐任务就没了。
        Handler(Looper.getMainLooper()).postDelayed({
            com.duolauncher.overlay.IslandOverlay.refresh()
            com.duolauncher.overlay.GlobalDockOverlay.refresh()
            com.duolauncher.overlay.IslandTriggers.recompute()
        }, 800L)
    }

    /**
     * 监听范围：按键过滤 + 两个系统快捷键页的窗口事件。
     *
     * 不设 packageNames：实测本机（ColorOS/MTK）包过滤会把按键事件一起挡掉，
     * 只放行包名单内窗口和自家窗口的按键——「任意应用内生效」就做不到了。
     * 窗口事件改在 [onAccessibilityEvent] 入口按包名早退，多出的唤醒只是一次廉价的字符串比较。
     */
    private fun applyCaptureConfig() {
        val info = AccessibilityServiceInfo().apply {
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 300L
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                // 列表页的「短按 / 长按」tab 是自绘的、读不到选中态，只能靠点击事件记下用户切了哪一档
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                // 534：输入框聚焦/文字变化事件——微信这类应用焦点链异常，findFocus 拿不到输入框，
                // 只能靠这两个事件缓存「最近正在可编辑控件里输入」，字母键判让位时兜底用
                AccessibilityEvent.TYPE_VIEW_FOCUSED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        }
        runCatching { serviceInfo = info }
    }

    /**
     * 字母键短按 / 长按 → 应用或系统动作（任意应用内生效）。
     *
     * 只处理已绑定的键、文本编辑状态下不接管；短按和长按各有独立目标。
     * 按下就拦（吞掉 DOWN），松手才执行动作。
     *
     * 529：非桌面下「关闭的档位」和「未绑定的一档」不再无声吞键——整个按键不需要
     * 判定时直接放行；已经吞下的用 [KeyGiveBack] 原样补还给前台应用（需 Root），
     * 哔哩哔哩 F 全屏这类应用自带快捷键因此恢复可用。
     *
     * **DOWN 必须一起吞掉**：只吞 UP 的话，InputDispatcher 收不到这个键的抬起，
     * 内部按键状态一直停在「按下」，于是继续按 repeat 间隔往**当前焦点窗口**发重复的
     * DOWN——快捷键一启动应用，焦点换了，重复的字母就全打进新开的 App 里。
     * 2026-11-27 用户反馈「用快捷键打开会自动一直输入」（微信里刷出一串 e / 呃）就是这个。
     * 没绑定的键照常放行，不影响打字。
     */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val code = event?.keyCode ?: return false
        if (!LetterKeys.isBindable(code)) return false
        // 启动器自家搜索页打字时不接管
        if (DuoState.textInputActive) return false
        // 529：补还给前台应用的按键会再次经过本过滤器，窗口内无条件放行，否则又被拦下成死循环
        if (KeyGiveBack.isInjected(code)) return false
        // iter24：非桌面且短按/长按两档开关都关 → 桌面外完全不拦键，字母照常输入
        val offHome = !DuoState.homeForeground
        if (offHome && !DuoState.letterOffHomeShort && !DuoState.letterOffHomeLong) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                // 按住不放时系统会补发 repeatCount > 0 的 DOWN：只吞掉、不重新计时，
                // 否则按住时间会被不断刷新，长按永远判成短按
                if (event.repeatCount > 0) return pressedCode == code
                val shortBound = LetterKeys.targetOf(code, LetterKeys.Press.SHORT) != null ||
                    systemTarget(code, LetterKeys.Press.SHORT) != null
                val longBound = LetterKeys.targetOf(code, LetterKeys.Press.LONG) != null ||
                    systemTarget(code, LetterKeys.Press.LONG) != null
                if (!shortBound && !longBound) {
                    return false   // 启动器和系统快捷键页都没绑这个字母，正常输入
                }
                // 529：非桌面按档位开关判断——短按关了、且这个字母也不需要长按判定时，
                // 整个按键放行给前台应用（哔哩哔哩 F 全屏等原生快捷键照常可用）。
                // 此前 DOWN 一律吞掉，导致关了开关的字母在应用内也失灵（用户 2026-12-19 反馈）
                if (offHome) {
                    val shortActive = DuoState.letterOffHomeShort && shortBound
                    val longActive = DuoState.letterOffHomeLong && longBound
                    if (!shortActive && !longActive) return false
                }
                // 536：微信/企微只在「确在打字」时让位（输入法窗口在 或 字母连击节奏），
                // 非输入状态保留字母快捷键（用户 12-20 反馈包级让位过头）
                val fgPkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
                    ?: lastFgPkg
                if (fgPkg != null && fgPkg in ALWAYS_YIELD_PACKS) {
                    val burst = SystemClock.uptimeMillis() - lastLetterDownAt < 900L
                    val ime = imeWindowVisible()
                    android.util.Log.d("DuoKey", "wechat chk burst=$burst ime=$ime cacheAge=${SystemClock.uptimeMillis() - lastEditableInputAt}")
                    // 544：哔哩等输入法窗检测可能失效——补可编辑焦点/近期输入信号
                    if (burst || ime || isEditableFocus()) return false
                }
                lastLetterDownAt = SystemClock.uptimeMillis()
                // 任意应用内：焦点在可编辑控件（输入框/搜索框等）时让位，不打断打字
                val editableNow = isEditableFocus()
                android.util.Log.d("DuoKey", "letter down code=$code editable=$editableNow cacheAge=${SystemClock.uptimeMillis() - lastEditableInputAt}")
                if (editableNow) return false
                pressedCode = code
                pressedAt = SystemClock.uptimeMillis()
                return true
            }

            KeyEvent.ACTION_UP -> {
                if (pressedCode != code) return false
                val held = SystemClock.uptimeMillis() - pressedAt
                pressedCode = -1
                val press = if (held >= LetterKeys.HOLD_MS) LetterKeys.Press.LONG
                else LetterKeys.Press.SHORT
                // iter24：非桌面下对应档位开关关了就不触发
                // 529：不再无声吞掉——有 Root 的设备把按键原样补还给前台应用，原生快捷键照常可用
                if (offHome && ((press == LetterKeys.Press.SHORT && !DuoState.letterOffHomeShort) ||
                                (press == LetterKeys.Press.LONG && !DuoState.letterOffHomeLong))) {
                    KeyGiveBack.giveBack(code, press == LetterKeys.Press.LONG)
                    return true
                }
                val target = LetterKeys.targetOf(code, press)
                val sysTitle = if (target == null) systemTarget(code, press) else null
                val ok = runCatching {
                    if (target != null) {
                        ShortcutActions.idOf(target)?.let { ShortcutActions.fire(applicationContext, it) }
                            ?: AppRepository.launch(applicationContext, target)
                    } else if (sysTitle != null) {
                        // 启动器没绑这一档：回退到系统快捷键页的镜像绑定（用户实际在用的那套）
                        fireSystemTitle(sysTitle)
                    } else {
                        // 另一档有绑、这一档没有：本次不触发动作，529 同样补还给前台应用
                        if (offHome) KeyGiveBack.giveBack(code, press == LetterKeys.Press.LONG)
                        true
                    }
                }.getOrDefault(false)
                if (ok) {
                    runCatching {
                        val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                        v.vibrate(VibrationEffect.createOneShot(18, 90))
                    }
                }
                return true
            }
        }
        return false
    }

    /** 系统页镜像中该字母指定档位的绑定；值是系统页上显示的应用名 / 系统功能名 */
    private fun systemTarget(code: Int, press: LetterKeys.Press): String? {
        val letter = LetterKeys.label(code)
        if (letter.isEmpty()) return null
        val key = SystemLetterShortcuts.key(letter, if (press == LetterKeys.Press.SHORT) "short" else "long")
        return DuoState.systemLetterShortcuts[key]?.takeIf { it.isNotBlank() }
    }

    /**
     * 执行系统页镜像绑定：标题先按同名应用解析，再按当前语言同名的系统动作解析。
     * 系统页存的是展示标题（第三方读不到它的包名数据），同名匹配是唯一可靠的桥。
     */
    private fun fireSystemTitle(title: String): Boolean {
        DuoState.apps.firstOrNull { it.label == title }?.let {
            return AppRepository.launch(applicationContext, it.id)
        }
        ShortcutActions.ALL.firstOrNull { Lang.s(it.labelRes) == title }?.let {
            return ShortcutActions.fire(applicationContext, it.id)
        }
        return false
    }

    /** 当前活动窗口的焦点是否落在可编辑控件上（任意应用的输入框/搜索框等） */
    private fun isEditableFocus(): Boolean = runCatching {
        val root = rootInActiveWindow
        if (root != null) {
            // 多数应用：系统焦点链能直接拿到聚焦的输入框
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                ?.let { return@runCatching true }
            // 534：微信这类焦点链异常、findFocus 拿不到输入框——扫窗口树找「聚焦+可编辑」
            if (scanFocusedEditable(root)) return@runCatching true
        }
        // 534：上面都不行（焦点事件延迟 / 焦点态丢失）——最近有过可编辑输入也让位
        val at = lastEditableInputAt
        at > 0 && SystemClock.uptimeMillis() - at < EDITABLE_FRESH_MS
    }.getOrDefault(false)

    /** 534：扫窗口树找「聚焦 + 可编辑」节点（上限 600 个节点，防深层级拖慢按键过滤） */
    private fun scanFocusedEditable(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 600) {
            val node = stack.removeLast()
            visited++
            // 557：isEditable 标志缺失时用 EditText 系类名兜底（闲鱼等自定义输入框）
            if (node.isFocused && (node.isEditable || isEditTextClass(node))) return true
            for (i in 0 until node.childCount) {
                runCatching { node.getChild(i)?.let { stack.addLast(it) } }
            }
        }
        return false
    }

    /** 557：类名是 EditText 系（自定义输入框常继承 EditText 但 isEditable 标志缺失） */
    private fun isEditTextClass(node: AccessibilityNodeInfo): Boolean = runCatching {
        node.className?.toString()?.contains("EditText") == true
    }.getOrDefault(false)

    /** 536：输入法窗口（软键盘）是否当前可见——微信等应用打字判定信号之一 */
    private fun imeWindowVisible(): Boolean = runCatching {
        windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }.getOrDefault(false)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        lastFgPkg = pkg
        // 525：切窗口事件喂全局程序坞的最近 MRU（下面的早退只影响快捷键页捕捉）
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            GlobalDockOverlay.noteForeground(pkg)
            // 527：触控条因竞态没挂上时，借窗口事件自愈重挂
            if (!GlobalDockOverlay.isAttached()) GlobalDockOverlay.ensure(this)
        }
        // 534：输入中缓存「可编辑控件聚焦/有输入」，给字母键让位判定兜底（微信焦点链异常）
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            runCatching {
                // 557：闲鱼等自定义输入框可能不发 isEditable——让位名单应用里
                // 只要有文本变化事件就记「最近正在输入」，给字母键让位兜底
                val srcEd = event.source?.isEditable == true
                val pkgTxt = pkg in ALWAYS_YIELD_PACKS && event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                if (srcEd || pkgTxt) lastEditableInputAt = SystemClock.uptimeMillis()
            }
        }
        // 527：沉浸式全屏（看图 / 放视频）检测，命中撤触控条
        maybeCheckFullscreen(event.eventType)
        if (pkg != ShortcutManager.SYSTEM_PACKAGE && pkg != ShortcutManager.KEYBOARD_PACKAGE) return
        // 从别的界面（桌面 / 系统设置）进来才算"重新打开这一页"，决定要不要把 tab 档位归零
        val cameFromOther = lastEventPkg != pkg
        lastEventPkg = pkg
        // 先跟随 tab 档位，再决定什么时候读：切 tab 的瞬间列表还是旧内容（ViewPager 切页动画），
        // 立刻读会把上一档的条目错记到新档上，所以要等切页结束
        val tabSwitched = pkg == ShortcutManager.KEYBOARD_PACKAGE && trackShortcutTab(event, cameFromOther)
        // 改动可能发生在任意一屏（键盘图页 / 键盘快捷方式列表页），做完往往立刻返回，
        // 所以不再等 500ms：先立即读一次，再补读几次，覆盖页面异步铺开和返回动画的空档
        captureRunnable?.let { captureHandler.removeCallbacks(it) }
        val runnable = Runnable { captureNow(0) }
        captureRunnable = runnable
        captureHandler.postDelayed(runnable, if (tabSwitched) 450L else 0L)
        // 从启动器的红框格跳过来时，把页面滚到刚点的那个字母（多次事件只排一次）
        if (pkg == ShortcutManager.SYSTEM_PACKAGE && ShortcutManager.hasPendingReveal()) {
            revealRunnable?.let { captureHandler.removeCallbacks(it) }
            val r = Runnable { revealPendingLetter(0) }
            revealRunnable = r
            captureHandler.postDelayed(r, 700)
        }
        // 跳到 com.agui.keyboard 的「键盘快捷方式」列表页：先对齐短按/长按 tab，再滚到该字母
        if (pkg == ShortcutManager.KEYBOARD_PACKAGE) {
            if (ShortcutManager.hasPendingShortcut()) {
                shortcutRunnable?.let { captureHandler.removeCallbacks(it) }
                val r = Runnable { revealShortcutList(0) }
                shortcutRunnable = r
                captureHandler.postDelayed(r, 550)
            }
        }
        // 546：系统页/列表页的删除都是原地刷新、常无窗口事件——停留期间常驻慢轮询（单链、离开即停）
        if ((pkg == ShortcutManager.KEYBOARD_PACKAGE || pkg == ShortcutManager.SYSTEM_PACKAGE) && !kbPolling) {
            kbPolling = true
            pollKeyboardPage(0)
        }
    }

    /**
     * 跟住「键盘快捷方式」列表页停在哪个 tab。
     *
     * 这一页的短按 / 长按 tab 是自绘的，无障碍读不到 selected，只能靠"用户点了哪个"：
     *  · 用户点 tab → 立刻记下（用户自己切档也必须认，否则整页条目会被归错）；
     *  · 重新进入这一页（从别的界面过来、且距上次确认已过 5 秒）→ 视为新一轮。
     *
     * **系统每次打开这一页都默认停在「长按」**（Titan 2 / Android 16 实测，不记忆上次的 tab），
     * 所以新一轮直接记为 long，而不是清成"未知"：清成未知会让从系统设置里改的绑定一条都读不到
     * （2026-11-28 齐老师反馈「系统快捷键调整后启动器里没有更新」就是这个）。
     */
    /** 节流检测：窗口切换再延时补查一次（窗口列表滞后于切换动画） */
    private fun maybeCheckFullscreen(evType: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        if (evType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && now - lastFsCheck < 700L) return
        lastFsCheck = now
        fsCheckRunnable?.let { fsHandler.removeCallbacks(it) }
        val r = Runnable { checkFullscreenHide() }
        fsCheckRunnable = r
        fsHandler.postDelayed(r, if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) 200L else 0L)
    }

    /**
     * 527：焦点窗口铺满整屏且窗口列表里状态栏 / 导航栏窗口消失
     *（= App 进入沉浸式全屏，典型场景看图、全屏播放视频）→ 撤触控条；
     * 桌面前景或系统栏窗口在列时恢复。
     */
    private fun checkFullscreenHide() {
        val res = runCatching {
            if (DuoState.homeForeground) return@runCatching (false to true)
            // 547：与音乐胶囊同判据——WindowInsets 直读状态栏是否真隐藏，不依赖窗口列表时序
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val wm = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
                val ins = wm.currentWindowMetrics.windowInsets
                val sb = ins.getInsets(android.view.WindowInsets.Type.statusBars()).top
                val full = ins.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
                return@runCatching ((full > 0 && sb == 0) to true)
            }
            val wins = windows
            val focused = wins.firstOrNull { it.isFocused } ?: return@runCatching (false to true)
            if (focused.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return@runCatching (false to true)
            val r = android.graphics.Rect()
            focused.getBoundsInScreen(r)
            val dm = resources.displayMetrics
            val coversAll = r.left <= 0 && r.top <= 0 &&
                r.right >= dm.widthPixels && r.bottom >= dm.heightPixels
            val sysBarGone = wins.none { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM }
            coversAll to sysBarGone
        }.getOrDefault(false to true)
        val hidden = res.first && res.second
        GlobalDockOverlay.setFullscreenHidden(hidden)
        fsCheckRunnable?.let { fsHandler.removeCallbacks(it) }
        when {
            // 隐藏态自纠：事件驱动会在切换动画/应用静默时漏判（退回非全屏应用后
            // 触控条不回来），隐藏期间每 1.5s 复判一次，条件不成立即恢复
            hidden -> {
                fsRetry = 0
                val r = Runnable { checkFullscreenHide() }
                fsCheckRunnable = r
                fsHandler.postDelayed(r, 1500L)
            }
            // 533：全屏过渡期两条件可能先后到位（系统栏先退或焦点窗先铺满）→
            // 只要还没判定隐藏就每 250ms 复判（最多约 2s），与胶囊同节奏即收
            fsRetry < 8 -> {
                fsRetry++
                val r = Runnable { checkFullscreenHide() }
                fsCheckRunnable = r
                fsHandler.postDelayed(r, 250L)
            }
            else -> {
                fsRetry = 0
                // 546：非桌面前景保持 1.5s 慢轮询——哔哩等首次进全屏不发任何窗口事件，事件驱动必漏
                if (!DuoState.homeForeground) {
                    val r = Runnable { checkFullscreenHide() }
                    fsCheckRunnable = r
                    fsHandler.postDelayed(r, 1500L)
                }
            }
        }
    }

    private fun trackShortcutTab(event: AccessibilityEvent, newSession: Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val text = buildString {
                    event.text.forEach { append(it).append(' ') }
                    event.contentDescription?.let { append(it) }
                }
                when {
                    text.contains("短按") || text.contains("Short", true) -> {
                        shortcutTabPress = "short"; shortcutTabPressAt = now
                        return true
                    }

                    text.contains("长按") || text.contains("Long", true) -> {
                        shortcutTabPress = "long"; shortcutTabPressAt = now
                        return true
                    }
                }
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // 刚进页面算新一轮；点条目选应用跳出去再回来（5 秒内）仍算同一次操作
                if (newSession && now - shortcutTabPressAt > 5_000L) {
                    shortcutTabPress = "long"
                    shortcutTabPressAt = now
                }
            }
        }
        return false
    }

    /**
     * 在「键盘快捷方式」列表页上定位：切到对应的短按 / 长按 tab，再滚到该字母。
     *
     * 这一页是原生 View（GridView + 一组 TextView），节点上 clickable 是真的，
     * 直接 performAction(ACTION_CLICK) 比模拟手势稳。
     */
    private fun revealShortcutList(attempt: Int) {
        if (!ShortcutManager.hasPendingShortcut()) return
        if (SystemClock.uptimeMillis() - ShortcutManager.pendingShortcutAt > ShortcutManager.SHORTCUT_TTL_MS) {
            ShortcutManager.clearPendingShortcut()
            return
        }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root == null || root.packageName?.toString() != ShortcutManager.KEYBOARD_PACKAGE) {
            if (attempt < 5) captureHandler.postDelayed({ revealShortcutList(attempt + 1) }, 400)
            return
        }

        // ① 对齐 tab：只做一次，做完把标记清掉表示"已对齐"
        val wantLong = ShortcutManager.pendingShortcutLong
        if (wantLong != null) {
            ShortcutManager.pendingShortcutLong = null
            val tab = findClickableText(root, if (wantLong) "长按" else "短按", 0)
            if (tab == null) {
                // 页面还没铺完，tab 都没出来，下一步再找条目时一并重试
                captureHandler.postDelayed({ revealShortcutList(attempt + 1) }, 300)
                return
            }
            shortcutTabPress = if (wantLong) "long" else "short"
            shortcutTabPressAt = SystemClock.uptimeMillis()
            tab.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            captureHandler.postDelayed({ revealShortcutList(attempt + 1) }, 450)
            return
        }

        // ② 滚到该字母
        val letter = ShortcutManager.pendingShortcutLetter
        if (letter != null) {
            val cell = findShortcutItem(root, letter, 0)
            if (cell != null) {
                // 贴到屏幕最底下时再往下带一点，否则那一行会被导航条压住看不清
                val r = Rect().also { cell.getBoundsInScreen(it) }
                val dm2 = resources.displayMetrics
                val h = dm2.heightPixels
                if (r.bottom > h - (h * 0.06f).toInt() && attempt < 3) {
                    // 这一页外层是 ScrollView、里面才是 GridView，ACTION_SCROLL_FORWARD
                    // 经常被外层吃掉，直接用手势上滑一小段最保险
                    swipe(dm2.widthPixels / 2f, h * 0.78f, h * 0.50f)
                    captureHandler.postDelayed({ revealShortcutList(attempt + 1) }, 500)
                    return
                }
            }
            if (cell == null) {
                if (attempt < 8 && scrollForward(root)) {
                    captureHandler.postDelayed({ revealShortcutList(attempt + 1) }, 320)
                } else {
                    ShortcutManager.clearPendingShortcut()
                }
                return
            }
        }
        ShortcutManager.clearPendingShortcut()
    }

    /** 找 text 完全等于 [text] 且可点击的节点（「短按」「长按」两个 tab） */
    private fun findClickableText(
        node: AccessibilityNodeInfo?,
        text: String,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 20) return null
        if (node.text?.toString()?.trim() == text && node.isClickable) return node
        for (i in 0 until node.childCount) {
            findClickableText(node.getChild(i), text, depth + 1)?.let { return it }
        }
        return null
    }

    /**
     * 在录音应用界面里点一个控件（暂停 / 停止）。
     *
     * 系统录音机的录音通知里没有操作按钮（实测本机 com.android.soundrecorder 就是这样），
     * 只能靠无障碍去点界面上的控件：先把录音机界面拉到前台，再按无障碍标签找控件点一下。
     * 各家录音机的标签不一样，所以先按文字 / 描述里的关键词找，找不到再按常见控件 id 兜底。
     *
     * @param pkg 录音应用包名，用来取它的通知入口
     * @param labels 关键词（中文「暂停」「停止」或英文）
     * @param idHints 兜底的控件 id（如 recordButton / fileListButton）
     */
    fun clickRecorderControl(
        pkg: String?,
        labels: List<String>,
        idHints: List<String> = emptyList()
    ): Boolean {
        // 路线一：把录音机界面拉到前台，点界面上的按钮。
        // 后台启动 Activity 系统会拦，失败也不影响后面的路线。
        if (pkg != null) {
            runCatching { DuoNotificationListener.notificationContentIntent(pkg)?.send() }
        }
        runCatching {
            startActivity(
                Intent(android.provider.MediaStore.Audio.Media.RECORD_SOUND_ACTION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }

        // 路线二（主用）：展开通知栏，点录音通知里的那两个图标按钮。
        // 录音通知自带 ⏸ 和 ■ 两个按钮，无障碍可以直接点它们，
        // 比拉起录音机界面轻得多，也不会把用户界面拽走。
        //
        // 注意：无障碍的 GLOBAL_ACTION_NOTIFICATIONS 拉下来的是「快捷设置」，
        // 通知列表还得再往下滑一次才展开（系统就是这么分两层的）。
        runCatching { performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
        captureHandler.postDelayed({
            val w = resources.displayMetrics.widthPixels.toFloat()
            val h = resources.displayMetrics.heightPixels.toFloat()
            swipe(w / 2f, 1f, h * 0.6f)
        }, 700)

        fun attempt(left: Int) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            val matches = ArrayList<AccessibilityNodeInfo>(4)
            collectByLabels(root, labels, 0, matches)
            if (matches.isEmpty() && idHints.isNotEmpty()) {
                collectByIds(root, idHints, 0, matches)
            }
            for (n in matches) {
                if (clickNode(n)) {
                    android.util.Log.i("IslandDbg", "recorderControl: hit labels=$labels pkg=${root?.packageName}")
                    captureHandler.postDelayed({
                        runCatching { performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                    }, 200)
                    return
                }
            }
            if (left > 0) {
                if (left == 8) {
                    val ids = ArrayList<String>(64)
                    collectIds(root, ids, 0)
                    android.util.Log.i(
                        "IslandDbg",
                        "recorderControl scan pkg=${root?.packageName} ids=" +
                            ids.filter { it.contains("btn", true) || it.contains("action", true) }
                                .joinToString(",").take(400)
                    )
                }
                captureHandler.postDelayed({ attempt(left - 1) }, 350)
            } else {
                android.util.Log.i("IslandDbg", "recorderControl: no node labels=$labels pkg=${root?.packageName}")
                captureHandler.postDelayed({
                    runCatching { performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                }, 200)
            }
        }
        captureHandler.postDelayed({ attempt(8) }, 700)
        return true
    }

    /** 收集 text / contentDescription 里含关键词的节点 */
    private fun collectByLabels(
        node: AccessibilityNodeInfo?,
        labels: List<String>,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null || depth > 40) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (labels.any { k -> k.isNotBlank() && (t.contains(k, true) || d.contains(k, true)) }) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectByLabels(node.getChild(i), labels, depth + 1, out)
        }
    }

    /** 收集所有节点的 resource-id（诊断用） */
    private fun collectIds(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 40) return
        node.viewIdResourceName?.let { if (it.isNotEmpty()) out.add(it) }
        for (i in 0 until node.childCount) collectIds(node.getChild(i), out, depth + 1)
    }

    /** 收集 resource-id 命中列表的节点 */
    private fun collectByIds(
        node: AccessibilityNodeInfo?,
        ids: List<String>,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null || depth > 40) return
        val rid = node.viewIdResourceName.orEmpty()
        if (rid.isNotEmpty() && ids.any { rid.endsWith(it, true) }) out.add(node)
        for (i in 0 until node.childCount) {
            collectByIds(node.getChild(i), ids, depth + 1, out)
        }
    }

    /** 点节点：自己不可点就往上找可点的祖先 */
    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
            return true
        }
        var p: AccessibilityNodeInfo? = runCatching { node.parent }.getOrNull()
        var depth = 0
        while (p != null && depth < 6) {
            val cur = p
            val clicked = runCatching {
                if (cur.isClickable) cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) else false
            }.getOrDefault(false)
            if (clicked) return true
            p = runCatching { cur.parent }.getOrNull()
            depth++
        }
        return false
    }

    /** 找列表条目：contentDescription 形如 `按键C, 启动秒表` / `按键A, 未设置` */
    private fun findShortcutItem(
        node: AccessibilityNodeInfo?,
        letter: Char,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 20) return null
        val desc = node.contentDescription?.toString()?.trim()
        if (desc != null && desc.startsWith("按键") && desc.length >= 3 &&
            desc[2].equals(letter, ignoreCase = true)
        ) return node
        for (i in 0 until node.childCount) {
            findShortcutItem(node.getChild(i), letter, depth + 1)?.let { return it }
        }
        return null
    }

    /** 让可滚动容器往下翻一屏；返回 false 表示滑到底/没有可滚容器 */
    private fun scrollForward(node: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
        if (node == null || depth > 20) return false
        if (node.isScrollable) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
        }
        for (i in 0 until node.childCount) {
            if (scrollForward(node.getChild(i), depth + 1)) return true
        }
        return false
    }

    /**
     * 把系统页滚到刚才点的那个字母。
     *
     * 系统页能记住上次的滚动位置，从启动器跳过来时可能停在下半部分（字母键盘已经滑出屏幕）。
     * 先找节点，找不到就往上翻一屏再找；找到后若不在屏幕中部，用手势把它滑到中部。
     */
    private fun revealPendingLetter(attempt: Int) {
        if (!ShortcutManager.hasPendingReveal()) return
        if (SystemClock.uptimeMillis() - ShortcutManager.pendingRevealAt > ShortcutManager.REVEAL_TTL_MS) {
            ShortcutManager.clearPendingReveal()
            return
        }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        // 系统页可能还在启动动画里，等一会儿再试
        if (root == null || root.packageName?.toString() != ShortcutManager.SYSTEM_PACKAGE) {
            if (attempt < 4) captureHandler.postDelayed({ revealPendingLetter(attempt + 1) }, 400)
            return
        }

        val letter = ShortcutManager.pendingRevealLetter
        // 没指定字母（从「打开系统快捷键设置」进来）就取键盘图上第一个字母格当锚点，
        // 效果是把上面那块设备示意图顶出屏幕、键盘图落到上部
        val node = if (letter != null) findLetterCell(root, letter, 0) else findFirstLetterCell(root, 0)
        if (node == null) {
            // 该字母所在的那一行还没铺出来，说明页面停在下半部分：往上翻一屏再试
            if (attempt < 3 && scrollBack(root)) {
                captureHandler.postDelayed({ revealPendingLetter(attempt + 1) }, 320)
            } else if (attempt >= 3) {
                ShortcutManager.clearPendingReveal()
            }
            return
        }

        val r = Rect().also { node.getBoundsInScreen(it) }
        val dm = resources.displayMetrics
        val mid = dm.heightPixels / 2f
        // 目标：锚点字母落在屏幕上部三分之一，上面那块设备示意图让出去，下面露出按键设置
        val aim = dm.heightPixels * if (letter != null) 0.36f else 0.30f
        val dy = r.centerY() - aim
        ShortcutManager.clearPendingReveal()
        if (letter != null && kotlin.math.abs(dy) < dm.heightPixels * 0.10f) return // 已经在那儿了
        val x = dm.widthPixels / 2f
        val target = (mid - dy).coerceIn(dm.heightPixels * 0.22f, dm.heightPixels * 0.78f)
        if (dbg()) android.util.Log.d("DuoReveal", "letter=$letter dy=$dy -> swipe $mid->$target")
        swipe(x, mid, target)
    }

    /** 键盘图上任意一个字母格（`Q，长按 xxx` / `A，未设置`），用来把键盘图整体带上来 */
    private fun findFirstLetterCell(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 20) return null
        val desc = node.contentDescription?.toString()?.trim()
        if (desc != null && desc.length >= 2 && (desc[1] == '，' || desc[1] == ',') &&
            desc[0] in 'A'..'Z'
        ) return node
        for (i in 0 until node.childCount) {
            findFirstLetterCell(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    /** 在系统页窗口里找 `K，长按 xxx` 这类字母格 */
    private fun findLetterCell(node: AccessibilityNodeInfo?, letter: Char, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 20) return null
        val desc = node.contentDescription?.toString()?.trim()
        if (desc != null && desc.length >= 2 &&
            desc[0].equals(letter, ignoreCase = true) && (desc[1] == '，' || desc[1] == ',')
        ) return node
        for (i in 0 until node.childCount) {
            findLetterCell(node.getChild(i), letter, depth + 1)?.let { return it }
        }
        return null
    }

    /** 让页面往上翻一屏；返回 false 表示已经到顶或者找不到可滚动容器 */
    private fun scrollBack(node: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
        if (node == null || depth > 20) return false
        if (node.isScrollable) {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            if (ok) return true
        }
        for (i in 0 until node.childCount) {
            if (scrollBack(node.getChild(i), depth + 1)) return true
        }
        return false
    }

    private fun swipe(x: Float, y0: Float, y1: Float) {
        runCatching {
            val path = Path().apply { moveTo(x, y0); lineTo(x, y1) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 550L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    /**
     * 系统快捷键页可能存在的所有窗口根节点。
     *
     * 活动窗口优先；用户已经按返回、活动窗口变成启动器时，系统页窗口还在 windows 列表里，
     * 一并扫掉才能读到刚删掉的绑定。
     */
    private fun systemRoots(): List<android.view.accessibility.AccessibilityNodeInfo?> {
        val roots = ArrayList<android.view.accessibility.AccessibilityNodeInfo?>(2)
        runCatching { rootInActiveWindow }.getOrNull()?.let { roots += it }
        runCatching {
            windows?.forEach { w ->
                val p = w?.root?.packageName?.toString() ?: return@forEach
                if (p == ShortcutManager.SYSTEM_PACKAGE || p == "com.agui.keyboard") roots += w.root
            }
        }
        return roots
    }

    /**
     * 读一次系统页上的字母键。
     *
     * 部分机型上键盘图是异步铺开的，第一次读可能只拿到一半，所以补读一次
     * （每次都会整体覆盖同一批字母，不会重复写；内容没变时不落盘）。
     *
     * 补读次数从 4 次减到 2 次：原来的链是 0 / 300 / 800 / 1300 / 1800 毫秒共 4 次读、
     * 跨度 2.4 秒，而读一次要遍历整棵无障碍树——键盘页每秒能刷好几个内容变化事件，
     * 每来一个事件就排一条 4 读的链，这些链还叠在一起，是常驻耗电的另一个大头。
     * 2 次读（0 / 300 毫秒）已经能覆盖「异步铺开」这一种情况。
     */
    private fun captureNow(attempt: Int) {
        val roots = systemRoots()
        // 列表页（com.agui.keyboard）读不到短按/长按的选中态，只能用"刚才点过哪个 tab"去归属。
        // 注意不能在窗口一消失就清掉：点条目选完应用那一瞬活动窗口可能已经不在这个包上，
        // 清早了返回列表页时就只剩旧值。这里改为「本次跳转 5 分钟内都算有效」。
        val kbPresent = roots.any { it?.packageName?.toString() == ShortcutManager.KEYBOARD_PACKAGE }
        // shortcutTabPress 为空 = 没点过 tab，档位只能推断（由 capture 内部按缓存判断）
        val n = SystemLetterShortcuts.capture(
            roots,
            if (kbPresent) kbHint() else null,
            shortcutTabPress != null
        )
        if (n > 0) {
            if (dbg()) android.util.Log.d("DuoSysKeys", "captured $n system letter shortcuts")
            DuoState.systemShortcutsUpdated = SystemClock.uptimeMillis()
        }
        if (attempt < 1) {
            captureHandler.postDelayed({ captureNow(attempt + 1) }, 300L + attempt * 500L)
        }
    }

    /**
     * 列表页的短按/长按提示：该页读不到选中态，只能用"确实点过哪个 tab"。
     *
     * 用户没点过 tab 时**按系统默认的「长按」算**（每次打开这一页都停在长按，实测不记忆）。
     * 只认 [shortcutTabPress]（由 tab 点击 / 跳转对齐时写入），**不用 pending 去猜档位**：
     * 2026-11-27 实测过猜错的后果——系统里全是长按绑定，缓存却整批记成短按，
     * 设置页的「已配置」全错位。
     */
    private fun kbHint(): String = shortcutTabPress ?: "long"

    /**
     * 「键盘快捷方式」列表页的兜底轮询。
     *
     * 新增绑定会走页面跳转（有窗口事件），但**删除/清空是原地刷新**，常常一个事件都不发，
     * 光靠事件会漏。停在那一页时每 700ms 读一次，离开就停。
     *
     * 次数从 18 次减到 8 次：18 次 × 700ms = 12.6 秒的轮询链，
     * 每一次都是一棵无障碍树的遍历；用户删除绑定后 5 秒内就会离开这一页，
     * 12.6 秒的窗口根本用不满。
     */
    private fun pollKeyboardPage(left: Int) {
        val pkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        // 546：系统快捷键页同样原地刷新删除，两页都纳入轮询
        if (pkg != ShortcutManager.KEYBOARD_PACKAGE && pkg != ShortcutManager.SYSTEM_PACKAGE) {  // 已经离开，停止
            kbPolling = false
            return
        }
        captureNow(9)   // 9 不再排补读链，只读一次
        // 546：固定 8 次改常驻慢轮询（800ms/次，硬上限 900 次防泄漏）
        if (left < 900) captureHandler.postDelayed({ pollKeyboardPage(left + 1) }, 800)
        else kbPolling = false
    }

    override fun onInterrupt() {
        // 被系统打断（例如另一个服务申请了按键过滤）：排队中的活一起停掉
        cancelChains()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        cancelChains()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        cancelChains()
        fsHandler.removeCallbacksAndMessages(null)
        com.duolauncher.overlay.IslandTriggers.stop()
        com.duolauncher.overlay.IslandOverlay.remove()
        com.duolauncher.overlay.GlobalDockOverlay.remove()
        super.onDestroy()
    }

    /**
     * 收掉排队中的抓取 / 滚动 / 轮询链。
     *
     * 这些链是「窗口事件 → 延时几步」自己接下去的：用户在系统页里关掉无障碍授权、
     * 或者系统把服务解绑时，链还可能在延时里等着，之后每一次都会重新读窗口内容。
     * 服务已经没了就没有读的意义，统一清掉，别让它变成无人回收的后台空转。
     */
    private fun cancelChains() {
        captureRunnable?.let { captureHandler.removeCallbacks(it) }
        revealRunnable?.let { captureHandler.removeCallbacks(it) }
        shortcutRunnable?.let { captureHandler.removeCallbacks(it) }
        captureRunnable = null
        revealRunnable = null
        shortcutRunnable = null
        captureHandler.removeCallbacksAndMessages(null)
        kbPolling = false
        pressedCode = -1
    }

    /**
     * 一次全局动作的结果。
     *
     * 必须区分「服务没连上」和「服务连上了、但系统没执行」：
     * 后者的现场是系统侧 `SystemActionPerformer` 的 PendingIntent 已失效
     * （logcat 里是 `PendingIntent$CanceledException`），所有无障碍全局动作一起失效，
     * 重启手机可以恢复。旧代码把这两种都当成「未连接」，把用户送去无障碍页，
     * 结果怎么重新开关都没用 —— 2026-11-25 齐老师遇到的「双击还是报错」就是它。
     */
    enum class Action { OK, NOT_CONNECTED, FAILED }

    companion object {
        @Volatile
        private var instance: DuoLockService? = null

        /**
         * 服务进程已连上（可直接调用全局操作）。
         *
         * 与「用户已在系统设置里开启」是两件事：应用被覆盖安装后进程被杀，系统会把本服务
         * 记进 Crashed services 且不再自动重连，此时设置里仍显示「已开启」，但这里是 null。
         */
        fun isConnected(): Boolean = instance != null

        /** 灵动岛补挂窗口时要拿到服务实例（只有服务进程能添加无障碍覆盖层） */
        fun current(): DuoLockService? = instance

        /** 灵动岛显示通知数量时，点一下拉下通知栏 */
        fun expandNotifications() {
            val s = instance ?: return
            runCatching { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
        }

        /** 旧名，等价于 [isConnected] */
        fun isRunning(): Boolean = isConnected()

        /**
         * 用户在系统设置里已开启本服务。
         *
         * 两路判据取 OR，因为不同 ROM 的实现不一致：
         *  ① AccessibilityManager 的「已启用服务列表」——系统真正认为生效的那份；
         *  ② Settings.Secure 的 enabled_accessibility_services 字符串——部分国产 ROM
         *     不回填 ① 的列表，只能读这个。
         * 只靠 ② 时，ROM 把状态存在自有数据库 / 字符串返回 null 就会误报「未开启」，
         * 用户看到的就是「明明开了，过一会儿又显示没开」。
         */
        fun isEnabled(ctx: Context): Boolean {
            val expected = ComponentName(ctx.applicationContext, DuoLockService::class.java)
            val flat = expected.flattenToString()
            val short = expected.flattenToShortString()
            val simple = DuoLockService::class.java.simpleName
            runCatching {
                val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
                val list = am.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                )
                if (list.any { info ->
                        info.id == flat || info.id == short ||
                            info.resolveInfo?.serviceInfo?.let {
                                it.packageName == ctx.packageName && it.name == DuoLockService::class.java.name
                            } == true
                    }) return true
            }
            val enabled = runCatching {
                Settings.Secure.getString(
                    ctx.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull() ?: return false
            return enabled.split(':', ';').any {
                val v = it.trim()
                v.equals(flat, true) || v.equals(short, true) ||
                    v.endsWith("/$simple") || v.endsWith(".$simple")
            }
        }

        /**
         * 执行一次全局动作，并把「没连上」和「系统没执行」分开。
         *
         * `performGlobalAction` 返回 false 有两种完全不同的原因，提示与后续引导也不同：
         * 服务实例为空 = 授权没了 / 进程刚被拉起；实例在但返回 false = 系统侧动作失效。
         */
        private fun runAction(action: Int): Action {
            val svc = instance ?: return Action.NOT_CONNECTED
            val ok = runCatching { svc.performGlobalAction(action) }.getOrDefault(false)
            return if (ok) Action.OK else Action.FAILED
        }

        /** 息屏；返回 false 表示服务尚未连上或系统未执行（用 [lockScreenAction] 区分） */
        fun lockScreen(): Boolean = lockScreenAction() == Action.OK

        fun lockScreenAction(): Action =
            runAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)

        /** 下拉通知栏 */
        fun openNotifications(): Boolean = openNotificationsAction() == Action.OK

        fun openNotificationsAction(): Action =
            runAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)

        /** 展开快捷开关 / 控制中心 */
        fun openQuickSettings(): Boolean = openQuickSettingsAction() == Action.OK

        fun openQuickSettingsAction(): Action =
            runAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
    }
}

/**
 * 529：Root 按键补还。
 *
 * 启动器吞下字母键又不触发动作时（档位开关关闭 / 这一档没绑定），这个键对前台应用
 * 等于凭空丢了——哔哩哔哩 F 全屏这类原生快捷键因此失灵（用户 2026-12-19 反馈）。
 * 有 Root 的设备用 `input keyevent` 把按键原样注回前台应用；无 Root 退回旧行为（吞掉）。
 *
 * 注入的按键会再次经过无障碍按键过滤器，所以补还后 [WINDOW_MS] 内同一字母无条件放行，
 * 否则会被 [DuoLockService.onKeyEvent] 再次拦下、反复补还成死循环。
 */
private object KeyGiveBack {
    private const val WINDOW_MS = 900L
    private val recent = HashMap<Int, Long>()
    private var rootChecked = false
    private var rootOk = false

    /** 该字母是否正处于补还放行窗口内（注入的 DOWN/UP 都要放过） */
    fun isInjected(code: Int): Boolean {
        val until = recent[code] ?: return false
        if (SystemClock.uptimeMillis() > until) {
            recent.remove(code)
            return false
        }
        return true
    }

    /** 把按键补还给前台应用；longPress 时模拟长按。异步执行，不阻塞按键回调 */
    fun giveBack(code: Int, longPress: Boolean) {
        if (!hasRoot()) return
        recent[code] = SystemClock.uptimeMillis() + WINDOW_MS
        Thread {
            runCatching {
                val cmd = if (longPress) "input keyevent --longpress $code" else "input keyevent $code"
                Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor()
            }
        }.start()
    }

    /** 懒检测一次 Root 可用性；su 不存在 / 未授权都按无 Root 处理（不再弹第二次） */
    private fun hasRoot(): Boolean {
        if (rootChecked) return rootOk
        rootChecked = true
        rootOk = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            if (!p.waitFor(1200, TimeUnit.MILLISECONDS)) {
                p.destroy()
                false
            } else p.exitValue() == 0
        }.getOrDefault(false)
        return rootOk
    }
}
