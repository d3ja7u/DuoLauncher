package com.duolauncher.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.annotation.StringRes
import com.duolauncher.R
import java.util.Locale

/**
 * 应用内语言。
 *
 * - 不指定时完全交给系统：values/ 是英文兜底，其它语言在 values-xx/ 里，由资源系统按设备语言匹配；
 *   系统语言没有对应资源时按 Android 规则回退到 values/，也就是英文。
 * - 在设置里手动指定后，用 createConfigurationContext 给 Application / Activity 套一层 Locale，
 *   再 recreate() 重建界面。比 AppCompatDelegate 少一个依赖。
 * - [s] 是普通函数，在 Composable、onClick lambda、Service、工具类中都能直接取到当前语言的文案。
 */
object Lang {

    const val SYSTEM = "system"
    const val ZH = "zh"
    const val TW = "zh-rTW"
    const val EN = "en"
    const val JA = "ja"
    const val KO = "ko"
    const val FR = "fr"
    const val DE = "de"
    const val ES = "es"
    const val ID = "id"
    const val RU = "ru"
    const val PT = "pt"
    const val IT = "it"
    const val VI = "vi"
    const val TR = "tr"

    /**
     * 与设置页语言列表的顺序一致。
     *
     * 与 values-xx 目录一一对应；未收录的语言由资源系统回退到 values/（英文）。
     */
    val CHOICES = listOf(SYSTEM, ZH, TW, EN, JA, KO, ES, ID, VI, TR)

    private const val PREF = "duo_prefs_v1"
    private const val KEY = "appLang"
    private const val KEY_REOPEN = "langReopenSettings"

    @Volatile
    private var ctx: Context? = null

    private fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 当前设置值：system / zh / en / ja */
    fun get(c: Context): String = runCatching {
        prefs(c).getString(KEY, SYSTEM) ?: SYSTEM
    }.getOrDefault(SYSTEM).let { if (it in CHOICES) it else SYSTEM }

    /** 切换语言会 recreate()，标记一下让重建后仍停留在设置页 */
    fun markReopenSettings(c: Context) =
        prefs(c).edit().putBoolean(KEY_REOPEN, true).apply()

    fun consumeReopenSettings(c: Context): Boolean {
        val p = prefs(c)
        val v = p.getBoolean(KEY_REOPEN, false)
        if (v) p.edit().remove(KEY_REOPEN).apply()
        return v
    }

    /** 保存选择并立刻刷新取文案用的 Context */
    fun set(c: Context, tag: String) {
        prefs(c).edit().putString(KEY, tag).apply()
        init(c)
    }

    /** Application.onCreate / Activity.attachBaseContext 时调用 */
    fun init(c: Context) {
        // 用传入 Context 的配置（Activity 上可能带 Android 13+ 的 per-app locale）包一层
        // Application Context：既能取到正确语言，又不会持有 Activity 造成泄漏。
        val app = c.applicationContext ?: c
        val localized = runCatching {
            app.createConfigurationContext(Configuration(c.resources.configuration))
        }.getOrDefault(app)
        ctx = wrap(localized)
    }

    /**
     * 给 Context 套上手动选择的语言。SYSTEM 时原样返回，让系统资源规则生效。
     * 用 createConfigurationContext 而不是改 Resources.updateConfiguration，避免污染全局配置。
     */
    fun wrap(base: Context): Context {
        val tag = get(base)
        // 跟随系统：直接放行。values/ 是英文，系统语言没有对应资源时自动回退英文
        if (tag == SYSTEM) return base
        return runCatching {
            val locale = localeOf(tag) ?: return base
            val cfg = Configuration(base.resources.configuration)
            cfg.setLocale(locale)
            cfg.setLayoutDirection(locale)
            base.createConfigurationContext(cfg)
        }.getOrDefault(base)
    }

    /**
     * 语言选项的显示名：**固定用该语言自己的文字**，不跟着当前界面语言翻译。
     *
     * 中文界面下显示的是「English / 日本語 / 한국어 / Español / Bahasa Indonesia」，
     * 而不是翻译过来的「英语 / 日语 / 韩语 / 西班牙语 / 印度尼西亚语」——
     * 用户看语言列表是要认自己的母语，翻译成当前语言反而认不出来。
     * 这也是 Android 系统「语言」设置里的做法。
     *
     * 名字后面不带地区（不写「English (United States)」），那是系统偏好设置里的写法，
     * 应用内选语言只需要语言本身。
     */
    private val DISPLAY_NAMES = mapOf(
        ZH to "简体中文",
        TW to "繁體中文",
        EN to "English",
        JA to "日本語",
        KO to "한국어",
        FR to "Français",
        DE to "Deutsch",
        ES to "Español",
        RU to "Русский",
        PT to "Português",
        IT to "Italiano",
        ID to "Bahasa Indonesia",
        VI to "Tiếng Việt",
        TR to "Türkçe",
    )

    /**
     * 语言选项在界面上的文字。
     *
     * @param tag 语言标记；[SYSTEM] 表示「跟随系统」，那一条要跟着界面语言走
     *            （它是一句说明，不是某个语言的名字），所以单独处理。
     */
    fun displayName(tag: String): String =
        if (tag == SYSTEM) s(R.string.language_system) else (DISPLAY_NAMES[tag] ?: tag)

    /** tag → Locale；未收录的语言返回 null（交给系统） */
    fun localeOf(tag: String): Locale? = when (tag) {
        ZH -> Locale.SIMPLIFIED_CHINESE
        // 繁体：必须带地区 TW，否则系统会当成简体（zh-Hant 反而匹配不到 values-zh-rTW）
        TW -> Locale.TAIWAN
        EN -> Locale.ENGLISH
        JA -> Locale.JAPANESE
        KO -> Locale.KOREAN
        FR -> Locale.FRENCH
        DE -> Locale.GERMAN
        ES -> Locale("es", "ES")
        ID -> Locale("id", "ID")
            VI -> Locale("vi", "VN")
            TR -> Locale("tr", "TR")
        RU -> Locale("ru", "RU")
        PT -> Locale("pt", "BR")
        IT -> Locale.ITALIAN
        else -> null
    }

    /** 最终生效的语言：跟随系统时按当前资源 locale 推断 */
    val tag: String
        get() {
            val chosen = ctx?.let { get(it) } ?: SYSTEM
            if (chosen != SYSTEM) return chosen
            val loc = ctx?.resources?.configuration?.locales?.get(0)
            return when (loc?.language) {
                // 系统是中文时，要按地区分简体 / 繁体（TW / HK / MO）
                "zh" -> if (isTraditionalChinese(loc)) TW else ZH
                "ja" -> JA
                "ko" -> KO
                "fr" -> FR
                "de" -> DE
                "es" -> ES
                "id" -> ID
                "ru" -> RU
                "pt" -> PT
                "it" -> IT
                else -> EN
            }
        }

    /** 中文地区是不是繁体：台湾 / 香港 / 澳门 */
    private fun isTraditionalChinese(loc: Locale): Boolean = when (loc.country) {
        "TW", "HK", "MO" -> true
        else -> false
    }

    fun locale(): Locale = localeOf(tag) ?: Locale.ENGLISH

    /** 小组件里的长日期格式，按语言换写法 */
    fun datePattern(): String = when (tag) {
        ZH -> "M月d日  EEEE"
        TW -> "M月d日 EEEE"
        JA -> "M月d日 EEEE"
        KO -> "M월 d일 EEEE"
        // 西班牙语习惯「d de MMMM」，de 前后要有空格
        ES -> "EEEE, d 'de' MMMM"
        ID -> "EEEE, d MMMM"
        else -> "EEEE, MMM d"
    }

    @SuppressLint("StringFormatInvalid")
    fun s(@StringRes id: Int): String =
        ctx?.getString(id) ?: ""

    @SuppressLint("StringFormatInvalid")
    fun s(@StringRes id: Int, vararg args: Any): String =
        ctx?.getString(id, *args) ?: ""
}
