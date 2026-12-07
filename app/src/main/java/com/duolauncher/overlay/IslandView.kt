package com.duolauncher.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.duolauncher.data.DuoState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 灵动岛的绘制层。
 *
 * 为什么不用 ViewGroup 拼：胶囊与展开卡之间要做形状渐变（胶囊 → 全宽卡片），
 * 用 LinearLayout 拼出来的东西没法在中间态插值，圆角、封面内边距、频谱宽度
 * 都得靠一层层 margin 去凑，改一版歪一版。
 *
 * 这里的做法参照 LiquidIsland：**所有东西画在一张 Canvas 上**，尺寸即内容尺寸
 * （窗口按内容收缩），坐标全部自己算，想插值哪一项就插值哪一项。
 */
class IslandView(c: Context) : View(c) {

    // ───────────────────────── 数据 ─────────────────────────

    var content: IslandState.Content? = null
        set(v) {
            val old = field
            field = v
            if (old?.text != v?.text || old?.key != v?.key) marqueeStart = SystemClock.uptimeMillis()
            // 切歌：等新封面到了并且稳定下来再翻，胶囊与展开卡共用。
            //
            // 播放器切歌时先给歌名，封面分两批到：第一批常是上一首的图（cur?.art 兜底），
            // 第二批才偶尔仍是旧图、再晚一点才是真封面。只要先翻，翻出来就不是最终封面，
            // 随后必然硬切。于是：歌名变 → 记下旧图并停住（阶段1）；
            // 收到新图候选后连续稳定一段时间没再变 → 才从旧图一次翻到它（阶段2）。
            val oldArt = old?.art
            val newArt = v?.art
            val songChanged = old != null && v != null && old.key == "music" && v.key == "music" &&
                (old.text != v.text || old.detail != v.detail)
            val now = SystemClock.uptimeMillis()
            // 连着切歌时以「当前画面上那张」为起点，不拿已经过期的旧内容
            val fromArt = if (flipPhase != 0) flipFromArt else oldArt
            if (songChanged) {
                flipFromArt = fromArt
                flipPendingAt = now
                flipStart = now
                flipCandidateArt = if (fromArt != null && newArt != null && !sameArt(fromArt, newArt)) newArt else null
                flipCandidateAt = now
                flipPhase = if (fromArt != null) 1 else 0
            } else if (flipPhase == 1 && v != null && v.key == "music" &&
                newArt != null && fromArt != null && !sameArt(fromArt, newArt)
            ) {
                // 又换了一张：重置稳定计时，避免拿临时图去翻
                val candidate = flipCandidateArt
                if (candidate == null || !sameArt(candidate, newArt)) {
                    flipCandidateArt = newArt
                    flipCandidateAt = now
                }
            }
            if (v == null || old == null || v.key != "music") {
                flipPhase = 0
                flipFromArt = null
                flipCandidateArt = null
            }
            // 换内容 = 换封面：旧的缩略图引用要丢掉。
            // 但切歌瞬间把「上一首已缩好的图」转给过渡缓存，省掉一帧重新缩放。
            if (flipFromArt === preparedArtKey) {
                preparedFlipKey = preparedArtKey
                preparedFlip = preparedArt
            }
            preparedArtKey = null
            preparedArt = null
            invalidate()
        }

    /**
     * 展开态卡片显示的内容。
     *
     * null = 显示胶囊主内容；点胶囊右段（第二活动）时把它设成右段那一项，
     * 于是点录音就直接弹出录音卡片（带暂停 / 结束），不用先交换主次。
     */
    var cardContent: IslandState.Content? = null
        set(v) {
            field = v
            invalidate()
        }

    var playing: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    var posMs: Long = 0L
    var durMs: Long = 0L

    /**
     * 当前曲目是否已收藏。
     *
     * 已收藏画实心金色五角星，没收藏画描边——跟旧音乐面板的星形一致。
     */
    var favorited: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /**
     * 播放器是否提供歌词入口。
     *
     * 网易云把歌词做成 lyric 自定义 action，只有它存在时「词」字按钮才有意义；
     * 不支持时按钮整个不画（槽位留着，五个键的间距不变）。
     */
    var lyricSupported: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /** 0 = 胶囊，1 = 展开卡。窗口在展开时由控制器撑到全宽 */
    var expand: Float = 0f
        get() = mirrorExpand?.expand ?: field
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    /**
     * 触摸层指向绘制层：展开进度直接读它，不自己存一份。
     *
     * 以前两层各记各的 `expand`，动画被打断（切内容、开关重挂）时两份值会对不上——
     * 绘制层已经是收起的样子，触摸层却还记着「展开中」，于是点胶囊被当成
     * 「点卡片」，按什么都不发生（表现就是胶囊点不开，只能开关重挂才恢复）。
     * 镜像一份就没有这种分叉了。
     */
    var mirrorExpand: IslandView? = null

    /**
     * 触摸层指向绘制层：按压状态直接写过去。
     *
     * 触摸层是透明的（只接手势不画东西），按下的反馈得由绘制层画出来。
     * 按下就缩小一点：手指落下去的那一瞬间胶囊就有反应，
     * 用户不会觉得「点了没反应」。
     */
    var mirrorPress: IslandView? = null

    /**
     * 手指正按在胶囊上（只有绘制层用得上）。
     *
     * 名字不叫 `pressed`：View 自带 `setPressed(boolean)`，
     * 属性名撞上它编译不过。
     */
    var pillPressed: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    // ───────────────────────── 回调 ─────────────────────────

    var onTapPill: (() -> Unit)? = null
    /** 点了胶囊右段（第二活动）：把主次换过来 */
    var onTapAlt: (() -> Unit)? = null
    var onCollapse: (() -> Unit)? = null
    var onOpenApp: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onPrev: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    /** 收藏 / 取消收藏当前曲目 */
    var onFavorite: (() -> Unit)? = null
    /** 打开播放器自带的歌词页 */
    var onLyric: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    /** 在胶囊上左右滑动：true = 右滑（下一曲），false = 左滑（上一曲） */
    var onSwipe: ((Boolean) -> Unit)? = null
    /** 长按胶囊：暂停播放并收起胶囊（恢复播放后胶囊会再次显示） */
    var onLongPress: (() -> Unit)? = null
    /** 用户碰了胶囊一下（用来按当前播放态重新对表「暂停 5 秒后收起」的计时） */
    var onInteract: (() -> Unit)? = null

    // ───────────────────────── 画笔与缓存 ─────────────────────────

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rectA = RectF()
    private val rectB = RectF()
    // onDraw 里插值用的起止矩形与圆角数组：预分配复用，避免每帧分配触发 GC
    private val rectFrom = RectF()
    private val rectTo = RectF()
    private val radiiArr = FloatArray(8)
    private val tmpRect = Rect()

    private var marqueeStart = SystemClock.uptimeMillis()
    private var preparedArtKey: Bitmap? = null
    private var preparedArt: Bitmap? = null
    /** 翻转期上一首的缩略图单独缓存，跟新图轮流 prepared 也不会互相挤掉 */
    private var preparedFlipKey: Bitmap? = null
    private var preparedFlip: Bitmap? = null

    /**
     * 切歌封面翻牌：两步状态机，见 [drawArtRound]。
     * [flipFromArt] 只留「切换前画面上那张」Bitmap 引用（不是副本），不提前翻走。
     * [flipCandidateArt] 是收到的新封面候选：播放器常先塞一张临时图，
     * 要等它稳定 [FLIP_SETTLE_MS] 没再变，才认定是真封面。
     * [flipStart] 是翻牌动画起点，[flipPendingAt] 是开始等封面的时刻（超时兜底）。
     * 只有阶段2需要逐帧补帧；只在绘制层持有，触摸层不需要知道。
     */
    /** 切歌翻转状态：0=无 1=等新封面稳定（仍画旧图） 2=正在从旧图翻到新图 */
    private var flipPhase = 0
    private var flipFromArt: Bitmap? = null
    private var flipCandidateArt: Bitmap? = null
    private var flipCandidateAt = 0L
    private var flipStart = 0L
    private var flipPendingAt = 0L

    /**
     * 封面「看起来」是不是同一张。
     *
     * 不能用像素全等：网易云切歌时会先塞一张旧封面的另一个副本（尺寸/压缩不同），
     * `sameAs` 判成变了，于是拿旧图先翻一遍，真封面到了再硬切。
     * 这里比 8×8 缩略图的平均颜色差，临时图跟旧图看起来一样就不算候选，
     * 真封面一出现就能立刻翻，不用靠长时间稳定等待。
     */
    private val artSigCache = object : LinkedHashMap<Bitmap, IntArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Bitmap, IntArray>?): Boolean = size > 16
    }

    private fun artSig(bmp: Bitmap): IntArray {
        artSigCache[bmp]?.let { return it }
        val side = minOf(bmp.width, bmp.height)
        val square = if (bmp.width == bmp.height) bmp else Bitmap.createBitmap(
            bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side
        )
        val small = Bitmap.createScaledBitmap(square, 8, 8, true)
        val px = IntArray(64)
        small.getPixels(px, 0, 8, 0, 0, 8, 8)
        val sig = IntArray(64) { px[it] and 0x00FFFFFF }
        artSigCache[bmp] = sig
        return sig
    }

    private fun sameArt(a: Bitmap?, b: Bitmap?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a.sameAs(b)) return true
        val sa = artSig(a)
        val sb = artSig(b)
        var diff = 0
        for (i in 0 until 64) {
            diff += abs(((sa[i] shr 16) and 0xFF) - ((sb[i] shr 16) and 0xFF))
            diff += abs(((sa[i] shr 8) and 0xFF) - ((sb[i] shr 8) and 0xFF))
            diff += abs((sa[i] and 0xFF) - (sb[i] and 0xFF))
        }
        return diff / 192f <= ART_SIM_THRESHOLD
    }

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity

    private fun d(v: Float) = v * density
    private fun sp(v: Float) = v * scaled

    /**
     * 状态栏高度（px）。
     *
     * 缓存起来：这个值每帧都要用（卡片顶部要让开状态栏），
     * 而 `getIdentifier` 是资源表查找、`getDimensionPixelSize` 也要解析，
     * 每帧做一遍纯属浪费。
     */
    private var cachedStatusBarPx = -1f

    private fun statusBarPx(): Float {
        if (cachedStatusBarPx >= 0f) return cachedStatusBarPx
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val px = if (id > 0) resources.getDimensionPixelSize(id) else (24 * density).roundToInt()
        cachedStatusBarPx = px.toFloat()
        return cachedStatusBarPx
    }

    private fun screenW(): Float = resources.displayMetrics.widthPixels.toFloat()

    // ───────────────────────── 配色 ─────────────────────────

    private fun baseRgb(): Triple<Int, Int, Int> = when (DuoState.islandTheme) {
        2 -> Triple(238, 238, 242)
        1 -> Triple(58, 58, 64)
        else -> Triple(8, 8, 10)
    }

    private fun pillBg(): Int {
        // 透明度只乘在底色上（原设计）：封面、文字、频谱保持不透明，
        // 展开卡在半透明底色上依然读得清。整块 View.alpha 会把内容一起 fade 掉，弃用。
        // 黑/白的纯度由 baseRgb 的纯色保证，系统「强制深色」对悬浮窗的反色
        // 由 IslandOverlay 里的 setForceDarkAllowed(false) 挡掉。
        val (r, g, b) = baseRgb()
        val a = (DuoState.islandAlpha * 255f).roundToInt().coerceIn(38, 255)
        return Color.argb(a, r, g, b)
    }

    /** 展开卡的不透明度单独抬一档（最低 86%），否则胶囊调透之后卡片糊成一片看不清 */
    private fun cardBg(): Int {
        val (r, g, b) = baseRgb()
        val a = ((0.86f + 0.14f * DuoState.islandAlpha).coerceIn(0.86f, 1f) * 255f).roundToInt()
        return Color.argb(a, r, g, b)
    }

    /**
     * 音乐卡的底色：封面主色竖向渐变（上浓下暗）。
     *
     * 纯 accent 当底色会看瞎白字（尤其封面是亮橙、亮黄时），所以上面只掺 86%、
     * 下面掺 34% 再压黑，文字对比度始终够。
     */
    private fun accentShader(r: RectF, k: Float): Shader {
        val a = accentColor()
        // 主色先按亮度归一：浅色封面（奶油、米白）压狠一点，深色封面保持原样，
        // 这样白字的对比度始终跟新设计一致。音乐 App 的播放页也是这个思路——
        // 底色是封面主导色压暗一层，不是把封面最亮的颜色直接铺满整块。
        val lum = (0.299f * Color.red(a) + 0.587f * Color.green(a) + 0.114f * Color.blue(a)) / 255f
        val f = if (lum > 0.02f) (CARD_TOP_LUM / lum).coerceIn(0.2f, 1f) else 1f
        // 压暗之后补一点饱和度：App 的底色来自「模糊后的封面」，比纯平均色更「有色」
        val base = saturate(scaleRgb(a, f), 1.22f)
        // 上下只留一点点落差：以前 0.86→0.34 差太大，看着比 App 深很多
        val top = withAlpha(base, 0.96f * k)
        val bot = withAlpha(scaleRgb(base, 0.74f), 0.98f * k)
        return LinearGradient(r.left, r.top, r.left, r.bottom, top, bot, Shader.TileMode.CLAMP)
    }

    /** 整体乘一个系数（保持色相/饱和度比例），用于把主色压到目标亮度 */
    private fun scaleRgb(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c) * f).roundToInt().coerceIn(0, 255),
        (Color.green(c) * f).roundToInt().coerceIn(0, 255),
        (Color.blue(c) * f).roundToInt().coerceIn(0, 255)
    )

    /** 绕自身灰度值拉饱和度，保持亮度不变 */
    private fun saturate(c: Int, f: Float): Int {
        val r = Color.red(c).toFloat()
        val g = Color.green(c).toFloat()
        val b = Color.blue(c).toFloat()
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        return Color.rgb(
            (y + (r - y) * f).roundToInt().coerceIn(0, 255),
            (y + (g - y) * f).roundToInt().coerceIn(0, 255),
            (y + (b - y) * f).roundToInt().coerceIn(0, 255)
        )
    }

    private fun fgColor(): Int = if (DuoState.islandTheme == 2) Color.rgb(26, 26, 30) else Color.WHITE

    /**
     * 频谱颜色：跟随封面主色，而不是固定的白/深色。
     *
     * 但音乐卡底色本来就是「主色压暗」，频谱直接套主色会糊进底色里看不见。
     * 所以这里只借主色的**色相**，明度按原来的文字色重设：
     * 深色底推到满亮度、浅色底（浅色胶囊）压到一半，对比关系和以前一致，色系却跟封面走。
     * 黑白封面（主色没有色相）仍然退回纯白/深色，不然会出现一根灰条。
     *
     * @param onLight 画在浅色底上（浅色胶囊），需要压暗
     */
    private fun spectrumColor(onLight: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accentColor(), hsv)
        if (hsv[1] < 0.12f || hsv[2] < 0.10f) return fgColor()
        // 太灰的主色在深底上不够「有色」，抬一点饱和度下限
        hsv[1] = hsv[1].coerceIn(if (onLight) 0.55f else 0.42f, 0.95f)
        hsv[2] = if (onLight) 0.52f else 1f
        return Color.HSVToColor(hsv)
    }
    private fun subColor(): Int =
        if (DuoState.islandTheme == 2) Color.rgb(110, 110, 118) else Color.rgb(168, 168, 176)

    private fun accentColor(): Int = content?.accent
        ?: if (DuoState.islandTheme == 2) Color.rgb(230, 30, 90) else Color.rgb(255, 55, 100)

    private fun trackColor(): Int =
        if (DuoState.islandTheme == 2) Color.argb(38, 0, 0, 0) else Color.argb(54, 255, 255, 255)

    private fun borderColor(): Int =
        if (DuoState.islandTheme == 2) Color.argb(46, 0, 0, 0) else Color.argb(34, 255, 255, 255)

    // ───────────────────────── 尺寸 ─────────────────────────

    /** 第二活动占的那一段宽度（图标 + 计时） */
    private fun altW(): Float = d(ALT_W_DP)

    /**
     * 主段宽度（不含第二活动段、也不含给挖孔让出来的位置）。
     */
    private fun mainW(): Float {
        val base = d(DuoState.islandWidthDp)
        val c = content ?: return base
        val h = d(DuoState.islandHeightDp)
        // 音乐胶囊只有「封面 + 频谱」时按内容收紧（跟参考图一样是紧凑的一小条）；
        // 只有当用户开了标题、且宽度真的放得下歌名时才用设置的宽度
        val fit = h + d(33f)
        val wantTitle = DuoState.islandShowTitle && c.text.isNotBlank()
        return when {
            c.key != "music" -> base
            wantTitle && base - fit >= d(36f) -> base
            else -> fit.coerceAtMost(base)
        }
    }

    /**
     * 胶囊宽度：主段 + （有第二个活动时的）右段 + 两段之间的空隙。
     *
     * 以前这里还给「挖孔让位」留过一刀，把胶囊劈成左右两半——
     * 挖孔在哪儿因机型而异（手上这台在左上角，胶囊在顶部正中，两者压根不挨着），
     * 硬劈只会把胶囊弄成「封面一块 + 频谱一块」的碎片。这个特性已经整个去掉，
     * 胶囊永远是一整颗。
     */
    private fun pillW(): Float {
        val main = mainW()
        if (content?.alt == null) return main
        return main + altW() + gapDp()
    }

    /** 两段胶囊之间的空隙 */
    private fun gapDp(): Float = d(4f)
    private fun pillH(): Float = d(DuoState.islandHeightDp)

    /**
     * 胶囊在窗口内的 x 偏移。
     *
     * **按视图自身的宽度算，不看「窗口是不是全宽」这类外部标志**：收起动画结束、
     * 窗口从全宽缩回胶囊宽度时，`updateViewLayout` 生效比视图重绘晚一帧，
     * 那时候标志已经翻了但窗口还是全宽，胶囊就会先画到窗口最左边（屏幕上看着
     * 就是「回桌面时胶囊往左跳一下」）。用宽度算则中间态天然正确：
     * 窗口全宽时居中对齐，窗口收到胶囊宽时偏移正好为 0。
     */
    private fun pillX(): Float {
        val avail = if (width > 0) width.toFloat() else screenW()
        return ((avail - pillW()) / 2f).coerceAtLeast(0f)
    }
    private fun pillY(): Float = d(DuoState.islandTopDp.coerceIn(0f, 120f))

    /**
     * 窗口内画胶囊时的纵向原点。
     *
     * 收起态窗口高度**就等于**胶囊高度，窗口本身已经被控制器放到 `topDp` 的位置了，
     * 这里再平移一次 topDp 就会把胶囊底部推出窗口、被裁成一条平底。
     * 只有窗口被撑高（展开动画期间）时，画布才是屏幕坐标，才需要补上 topDp。
     * 同样按视图自身高度判断，避免窗口尺寸切换那一帧算错。
     */
    private fun pillInWindowY(): Float {
        val avail = if (height > 0) height.toFloat() else pillH()
        return if (avail > pillH() + 0.5f) pillY() else 0f
    }

    /**
     * 屏幕圆角半径（px）：弹窗的圆角要和屏幕边缘一致，否则「卡片一圈小圆角」很违和。
     * API 31 起直接问系统要 RoundedCorner；老系统或取不到时给 28dp 兜底。
     */
    private fun screenCornerPx(): Float {
        if (cachedCornerPx > 0f) return cachedCornerPx
        var r = 0f
        runCatching {
            // getRoundedCorner 是 API 31+；低版本直接走 28dp 兜底半径
            if (android.os.Build.VERSION.SDK_INT < 31) return@runCatching
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            if (display != null) {
                // 四个角都要看：有的机型只报其中两个，取最大那个
                for (i in 0..3) {
                    val c = display.getRoundedCorner(i) ?: continue
                    if (c.radius > r) r = c.radius.toFloat()
                }
            }
        }
        if (r <= 0f) r = d(28f)
        cachedCornerPx = r
        return r
    }

    /**
     * 弹窗圆角：设置里 0 = 跟随屏幕；否则用设置值（再夹到不超多半个卡片高）。
     *
     * 「跟随屏幕」时取 `屏幕圆角 - 左右留白`：卡片是往里缩的，半径也减掉那段留白，
     * 弧线才跟屏幕边缘平行（同一个圆心），否则看着比屏幕还圆。
     */
    private fun cardCorner(cardH: Float): Float {
        val set = DuoState.islandCardRadiusDp
        val ix = d(DuoState.islandSidePadDp.coerceIn(0f, 40f))
        val want = if (set > 0.5f) d(set) else (screenCornerPx() - ix).coerceAtLeast(d(16f))
        return want.coerceIn(d(8f), minOf(d(52f), cardH / 2f))
    }

    /**
     * 挖孔占掉的左侧/右侧宽度（px）。内容从这里起步，封面和歌名就不会压到前摄。
     * 取不到挖孔信息时返回 0，靠「弹窗左右留白」兜底。
     */
    private fun cutoutEdge(): Pair<Float, Float> {
        if (cachedCutL >= 0f) return cachedCutL to cachedCutR
        var l = 0f
        var r = 0f
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            // currentWindowMetrics 是 API 30+；低版本用旧版 defaultDisplay.cutout（API 28）
            var cutout: android.view.DisplayCutout? = null
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                cutout = wm.currentWindowMetrics.windowInsets.displayCutout
            } else if (android.os.Build.VERSION.SDK_INT >= 29) {
                // Display.getCutout 是 API 29；28 上拿不到挖孔，靠弹窗左右留白兜底
                @Suppress("DEPRECATION") cutout = wm.defaultDisplay?.cutout
            }
            val w = screenW()
            cutout?.boundingRects?.forEach { rect ->
                if (rect.width() <= 0 || rect.height() <= 0) return@forEach
                // 只认贴着左右边缘、且在上半屏的挖孔
                if (rect.top > resources.displayMetrics.heightPixels / 3) return@forEach
                if (rect.left <= 2) l = max(l, rect.right.toFloat())
                if (rect.right >= w - 2) r = max(r, w - rect.left.toFloat())
            }
        }
        cachedCutL = l
        cachedCutR = r
        return l to r
    }

    private var cachedCornerPx = 0f
    private var cachedCutL = -1f
    private var cachedCutR = -1f

    class Card(
        val h: Float,
        val pad: Float,
        val header: RectF,
        val icon: RectF,
        val source: RectF,
        val close: RectF,
        val cover: RectF,
        val title: RectF,
        val artist: RectF,
        val spectrum: RectF,
        val times: RectF,
        val progress: RectF,
        val prev: RectF,
        val play: RectF,
        val next: RectF,
        /** 收藏（五角星）按钮 */
        val fav: RectF,
        /** 歌词（「词」字）按钮 */
        val lyric: RectF,
        val music: Boolean,
        /** 操作按钮（挂断 / 暂停 / 结束）：区域与文案一一对应 */
        val btnRects: List<RectF> = emptyList(),
        val btnLabels: List<String> = emptyList(),
        val btnDanger: List<Boolean> = emptyList(),
        val btnIcons: List<Int> = emptyList()
    )

    /**
     * 卡片宽度：**上限 [CARD_MAX_W_DP]**，居中放。
     *
     * 手机上这个上限基本等于「屏幕宽 - 两遍留白」，看着还是铺满的一整块；
     * 到了平板/横屏那种很宽的屏上，卡片就固定在中间一块，不会被拉成一整条。
     */
    private fun cardW(): Float = minOf(screenW() - 2 * d(DuoState.islandSidePadDp.coerceIn(0f, 40f)), d(CARD_MAX_W_DP))

    /** 卡片左边缘（屏幕坐标），右侧对称 */
    private fun cardL(): Float = (screenW() - cardW()) / 2f

    /**
     * 卡片布局的缓存。
     *
     * 卡片的几何跟「帧」完全无关（进度条的端点已经挪到绘制时再算），
     * 只跟内容、设置、屏幕尺寸有关。以前每帧都重算一遍：新建十几个 RectF、
     * 量两次文字宽度。现在只在这些真变了的时候重建。
     */
    private var cachedCard: Card? = null
    private var cachedCardSig = 0L

    /** 卡片布局的「指纹」：变了就要重建 */
    private fun cardSig(): Long {
        var h = 17L
        h = h * 31 + screenW().toLong()
        h = h * 31 + DuoState.islandSidePadDp.toBits().toLong()
        h = h * 31 + (content?.key?.hashCode()?.toLong() ?: 0L)
        h = h * 31 + (cardContent?.key?.hashCode()?.toLong() ?: 0L)
        h = h * 31 + (content?.buttons?.size ?: 0).toLong()
        return h
    }

    fun card(): Card {
        val sig = cardSig()
        val c = cachedCard
        if (c != null && sig == cachedCardSig) return c
        val built = buildCard()
        cachedCard = built
        cachedCardSig = sig
        return built
    }

    private fun buildCard(): Card {
        val w = screenW()
        val cc = cardContent ?: content
        val music = cc?.key == "music"
        // 悬浮圆角卡：左右按「弹窗留白」、离顶 6dp，四角全圆
        val insetX = d(DuoState.islandSidePadDp.coerceIn(0f, 40f))
        val insetTop = d(6f)
        // 左前摄机型上封面/歌名整体往右挪，不然压在摄像头上；封顶 52dp，孔特别大时
        // 也不至于把内容挤到屏幕中间。
        val (cutL, cutR) = cutoutEdge()
        val cardL = cardL()
        val cardR = cardL + cardW()
        val basePad = cardL + d(16f)
        // 内容还要让开挖孔：只有卡片真的压到孔上时才生效（平板没有挖孔，也就不会缩进）
        val left = max(basePad, minOf(cutL + d(6f), d(52f))).coerceAtMost(cardR - d(40f))
        val right = minOf(cardR - d(16f), w - max(insetX + d(16f), minOf(cutR + d(6f), d(52f)))).coerceAtLeast(left + d(40f))
        val pad = cardL
        // 卡片从天而降时盖住系统状态栏，内容必须让开时间/电量/信号，否则会压在图标上
        val top = maxOf(insetTop + d(12f), statusBarPx() + d(2f))

        if (!music) {
            val hasDetail = !cc?.detail.isNullOrBlank()
            val title = RectF(left, top, right, top + d(22f))
            val detail = RectF(left, top + d(24f), right, top + d(44f))
            val textBottom = if (hasDetail) top + d(46f) else top + d(26f)

            // 操作按钮（挂断 / 暂停 / 结束）：文字下面一排，从左边开始排
            val btns = cc?.buttons.orEmpty()
            if (btns.isNotEmpty()) {
                val btnTop = textBottom + d(12f)
                val btnH = d(38f)
                textPaint.typeface = Typeface.DEFAULT_BOLD
                textPaint.textSize = sp(12.5f)
                val gap = d(12f)
                // 图标按钮是固定直径的圆；文字按钮按文案宽度
                val widths = btns.map { b ->
                    if (b.icon != 0) d(38f) else max(d(56f), textPaint.measureText(b.label) + d(26f))
                }
                val totalW = widths.sum() + gap * (btns.size - 1)
                // 靠右排：控件都在卡片右侧，和 iOS 语音备忘录一致
                var x = max(left, right - totalW)
                val btnRects = ArrayList<RectF>(btns.size)
                btns.forEachIndexed { i, _ ->
                    btnRects.add(RectF(x, btnTop, x + widths[i], btnTop + btnH))
                    x += widths[i] + gap
                }
                return Card(
                    h = btnTop + btnH + d(16f), pad = pad,
                    header = RectF(), icon = RectF(), source = RectF(), close = RectF(),
                    cover = RectF(), title = title, artist = detail,
                    spectrum = RectF(), times = RectF(), progress = RectF(),
                    prev = RectF(), play = RectF(), next = RectF(),
                    fav = RectF(), lyric = RectF(),
                    music = false,
                    btnRects = btnRects,
                    btnLabels = btns.map { it.label },
                    btnDanger = btns.map { it.danger },
                    btnIcons = btns.map { it.icon }
                )
            }

            // 只有一行字时不要按两行留高，否则卡片下半截是空的
            val totalH = if (hasDetail) top + d(46f) + d(18f) else top + d(26f) + d(16f)
            return Card(
                h = totalH, pad = pad,
                header = RectF(), icon = RectF(), source = RectF(), close = RectF(),
                cover = RectF(), title = title, artist = detail,
                spectrum = RectF(), times = RectF(), progress = RectF(),
                prev = RectF(), play = RectF(), next = RectF(),
                fav = RectF(), lyric = RectF(),
                music = false
            )
        }

        val coverSize = d(58f)
        val cover = RectF(left, top, left + coverSize, top + coverSize)
        val textLeft = cover.right + d(13f)
        val specW = d(36f)
        val specH = d(26f)
        // 频谱不要贴到卡片右边：留一段呼吸位，整组往左靠一点
        val specRight = right - d(14f)
        val textRight = (specRight - specW - d(10f)).coerceAtLeast(textLeft + d(18f))
        val title = RectF(textLeft, top + d(7f), textRight, top + d(33f))
        val artist = RectF(textLeft, top + d(33f), textRight, top + d(51f))
        val spectrum = RectF(specRight - specW, cover.centerY() - specH / 2f, specRight, cover.centerY() + specH / 2f)

        // 时间与进度条同一行：左右两端是时间，中间的条随两侧文字宽度伸缩。
        // 条的长度跟当前播放位置有关（每秒都在变），所以留到绘制时再算，
        // 不掺进卡片布局里——布局才能被缓存住。
        val timesTop = cover.bottom + d(12f)
        val times = RectF(left, timesTop, right, timesTop + d(14f))
        val progress = RectF()

        // 控制行：五个键均匀分布 —— 收藏 / 上一首 / 播放暂停 / 下一首 / 歌词。
        // 跟旧音乐胶囊一致：五个槽位平分整行宽度，播放键落在正中间。
        val ctrlTop = times.bottom + d(12f)
        val ctrlH = d(36f)
        val rowL = left
        val rowR = right
        val slot = (rowR - rowL) / 5f
        fun slotCenter(i: Int): Float = rowL + slot * (i + 0.5f)

        // 收藏：五角星，尺寸跟旧面板一样 24dp
        val favCx = slotCenter(0)
        val fav = RectF(favCx - d(12f), ctrlTop + d(6f), favCx + d(12f), ctrlTop + d(30f))
        // 上一首 / 下一首：图形比播放键小一号
        val prevCx = slotCenter(1)
        val nextCx = slotCenter(3)
        val prev = RectF(prevCx - d(10f), ctrlTop + d(10f), prevCx + d(10f), ctrlTop + d(26f))
        val next = RectF(nextCx - d(10f), ctrlTop + d(10f), nextCx + d(10f), ctrlTop + d(26f))
        // 播放暂停：正中间
        val playCx = slotCenter(2)
        val play = RectF(playCx - d(18f), ctrlTop, playCx + d(18f), ctrlTop + ctrlH)
        // 歌词：「词」字，尺寸跟旧面板一样 26dp 见方
        val lyricCx = slotCenter(4)
        val lyric = RectF(lyricCx - d(13f), ctrlTop + d(5f), lyricCx + d(13f), ctrlTop + d(31f))

        val totalH = ctrlTop + ctrlH + d(18f)
        return Card(
            totalH, pad, RectF(), RectF(), RectF(), RectF(),
            cover, title, artist, spectrum, times, progress,
            prev, play, next, fav, lyric, music = true
        )
    }

    fun cardHeightPx(): Int = card().h.roundToInt()
    fun pillHeightPx(): Int = pillH().roundToInt()
    fun pillWidthPx(): Int = pillW().roundToInt()

    // ───────────────────────── 绘制 ─────────────────────────

    /** 触摸层用：只接手势、不画任何东西 */
    var render: Boolean = true

    /**
     * 上一帧画过东西的范围。
     *
     * 绘制层是整屏宽 × 240dp 的一张大 View，本身没有背景色，系统不会替我们
     * 擦掉上一帧的像素。以前每帧都 `drawColor(CLEAR)` 把整屏清一遍——
     * 那是 1080×700 级别的清屏，音乐在播时每帧都做一次，纯浪费。
     *
     * 现在只清「上一帧画过的 ∪ 这一帧要画的」这一小块，其余像素根本不用碰。
     */
    private var dirtyRect: RectF? = null
    private var dirtyNext = RectF()
    private var dirtyBox = RectF()

    /** 清掉上一帧留下的痕迹，并记下这一帧要画的范围 */
    private fun clearDirty(canvas: Canvas, r: RectF) {
        val box = dirtyBox
        val d = dirtyRect
        if (d == null) box.set(r) else {
            box.set(d)
            box.union(r)
        }
        dirtyNext.set(r)
        dirtyRect = RectF(dirtyNext)
        if (box.isEmpty) return
        runCatching {
            canvas.save()
            canvas.clipRect(box)
            canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            canvas.restore()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!render) return
        val c = content
        if (c == null) {
            // 内容没了：把上一帧留下的东西擦干净
            val box = dirtyRect
            if (box != null) {
                runCatching {
                    canvas.save()
                    canvas.clipRect(box)
                    canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                    canvas.restore()
                }
                dirtyRect = null
            }
            return
        }

        val t = expand
        if (t <= 0.001f) {
            val px = pillX()
            val py = pillInWindowY()
            val r = rectB
            r.set(px, py, px + pillW(), py + pillH())
            clearDirty(canvas, r)
            canvas.save()
            canvas.translate(px, py)
            // 手指按下去时胶囊缩一点：落指那一瞬就有反馈，
            // 不用等到「单击延后展开」那 200 多毫秒过去才知道点到了。
            if (pillPressed) {
                val w0 = pillW()
                val h0 = pillH()
                canvas.scale(PRESS_SCALE, PRESS_SCALE, w0 / 2f, h0 / 2f)
            }
            drawPill(canvas, c, 1f)
            canvas.restore()
            animating()
            return
        }

        val card = card()
        val px = pillX()
        val py = pillY()
        val from = rectFrom.apply { set(px, py, px + pillW(), py + pillH()) }
        // 展开后是一块悬浮圆角卡（居中、宽度有上限、离顶 6dp），不是整屏贴边的板子
        val to = rectTo.apply { set(cardL(), d(6f), cardL() + cardW(), card.h) }
        val cur = rectA
        cur.set(
            lerp(from.left, to.left, t), lerp(from.top, to.top, t),
            lerp(from.right, to.right, t), lerp(from.bottom, to.bottom, t)
        )

        // 圆角：胶囊四角全圆 → 卡片圆角跟屏幕边缘一致（设置里可调），看着才是一整块
        val pr = d(DuoState.islandRadiusDp).coerceAtMost(pillH() / 2f)
        val cr = cardCorner(card.h)
        val radii = radiiArr
        val rc = lerp(pr, cr, t)
        for (i in radii.indices) radii[i] = rc

        path.reset()
        path.addRoundRect(cur, radii, Path.Direction.CW)

        // 脏区：胶囊（缩小着画的那几帧）和卡片形状都要算进去
        //
        // 顺序有讲究：**必须先清、再画**。
        // 以前是先把卡片背景画出来，再调 clearDirty 擦「上一帧 ∪ 这一帧」的区域，
        // 结果刚画好的背景被自己擦掉了 —— 卡片底色变全透明，底下的桌面/设置页直接透上来。
        // clearDirty 只动像素，所以放到绘制之前调用就对了。
        val dirty = rectB
        dirty.set(cur)
        dirty.union(from)
        clearDirty(canvas, dirty)

        fill.shader = null
        fill.color = blend(pillBg(), cardBg(), t)
        fill.style = Paint.Style.FILL
        canvas.drawPath(path, fill)

        // 音乐卡：叠一层封面主色的竖向渐变，占上浓下暗，白字始终能看清
        if (isMusic() && t > 0.45f) {
            val k = ((t - 0.45f) / 0.55f).coerceIn(0f, 1f)
            fill.shader = accentShader(cur, k)
            canvas.drawPath(path, fill)
            fill.shader = null
        }

        if (t < 0.55f) {
            canvas.save()
            canvas.translate(px, pillInWindowY())
            canvas.scale(1f - t * 0.06f, 1f - t * 0.06f, pillW() / 2f, pillH() / 2f)
            drawPill(canvas, c, 1f - t / 0.55f)
            canvas.restore()
        }
        if (t > 0.45f) {
            val a = ((t - 0.45f) / 0.55f).coerceIn(0f, 1f)
            drawCard(canvas, c, card, a)
        }
        animating()
    }

    /**
     * 还需要下一帧：形状在变、频谱在跳、或歌名在滚。
     *
     * 频谱和歌名滚动都用 **30 帧**（33 毫秒）而不是 60 帧：
     * 两者都是慢速变化，看不出区别，但绘制量直接减半——
     * 音乐在播的时候胶囊是一直在动的，这一项就是常驻耗电的大头。
     * 展开/收起的形状插值仍然按 60 帧走，那 240 毫秒里要顺。
     *
     * **息屏时完全停**：屏幕黑着的时候没人看得见频谱在跳，
     * 但每一帧都在唤醒 CPU 把整块覆盖层重画一遍——
     * 这是「音乐一直放着、屏幕灭着」时最贵的一笔开销。
     */
    private fun animating() {
        // 息屏：不再排下一帧（屏幕亮回来时由 IslandOverlay 叫醒）
        if (!IslandOverlay.screenOn) return
        if (expand > 0.001f && expand < 0.999f) {
            postInvalidateOnAnimation()
            return
        }
        // 切歌翻牌：只有真正开始翻（阶段2）才逐帧补帧。
        // 阶段1 只是「旧图继续显示、等新封面」，内容到了会自己 invalidate，
        // 这里低频看一眼超时即可，不跟着 60fps 空转。
        if (flipPhase == 2) {
            postInvalidateOnAnimation()
            return
        }
        if (flipPhase == 1) {
            val r = if (expand > 0.45f) card().cover else pillDirtyRect()
            postInvalidateDelayed(
                FLIP_PENDING_POLL_MS,
                r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()
            )
            return
        }
        if (isMusic() && playing) {
            // 只重画胶囊那一小块：绘制层是整屏宽的大 View，
            // 每帧把整块都重录一遍纯属浪费（频谱只占胶囊右端那一小块）。
            val r = pillDirtyRect()
            postInvalidateDelayed(
                IDLE_FRAME_MS,
                r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()
            )
            return
        }
        if (expand > 0.5f && marqueeNeeded(marqueeRect)) postInvalidateDelayed(IDLE_FRAME_MS)
    }

    private var marqueeRect = RectF()

    /**
     * 收起态胶囊占据的范围（视图坐标）。
     *
     * 频谱只在胶囊右端那一小块动，但绘制层是整屏宽的大 View，
     * 每次 invalidate 都会让这整块区域重新光栅化。
     * 只把胶囊这一小块标脏，绘制量能降一个数量级。
     */
    private fun pillDirtyRect(): RectF {
        val r = rectA
        val px = pillX()
        val py = pillInWindowY()
        r.set(px, py, px + pillW(), py + pillH())
        return r
    }

    private fun isMusic() = content?.key == "music"

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun blend(c1: Int, c2: Int, t: Float): Int = Color.argb(
        lerp(Color.alpha(c1).toFloat(), Color.alpha(c2).toFloat(), t).roundToInt(),
        lerp(Color.red(c1).toFloat(), Color.red(c2).toFloat(), t).roundToInt(),
        lerp(Color.green(c1).toFloat(), Color.green(c2).toFloat(), t).roundToInt(),
        lerp(Color.blue(c1).toFloat(), Color.blue(c2).toFloat(), t).roundToInt()
    )

    /** 收起态胶囊。调用前画布已平移到胶囊左上角 */
    private fun drawPill(canvas: Canvas, c: IslandState.Content, alpha: Float) {
        val w = pillW()
        val h = pillH()
        val r = d(DuoState.islandRadiusDp).coerceAtMost(h / 2f)
        val bg = pillBg()
        fill.style = Paint.Style.FILL
        val segs: List<RectF>
        if (c.alt != null) {
            // 两个活动 = 两颗挨着的独立胶囊，中间留空隙，不是连成一条
            val g = gapDp()
            val mainSeg = w - altW() - g
            fill.color = bg
            canvas.drawRoundRect(0f, 0f, mainSeg, h, r, r, fill)
            canvas.drawRoundRect(mainSeg + g, 0f, w, h, r, r, fill)
            segs = listOf(RectF(0f, 0f, mainSeg, h))
        } else {
            fill.color = bg
            canvas.drawRoundRect(0f, 0f, w, h, r, r, fill)
            segs = listOf(RectF(0f, 0f, w, h))
        }

        // 内容区：多活动时主内容占左边一段，右段留给第二活动
        val alt = c.alt
        val multi = alt != null
        val mainSeg = if (multi) w - altW() - gapDp() else w
        val segRight = segs.last().right

        if (!isMusic()) {
            // 状态胶囊：图标 + 文字
            val fg = fgColor()
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textSize = sp(12.5f)
            textPaint.color = withAlpha(fg, alpha)
            val glyph = glyphOf(c.key)
            val label = if (c.detail.isBlank()) c.text else "${c.text}  ·  ${c.detail}"

            var x = d(10f)
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(glyph, x, h / 2f + textPaint.textSize * 0.36f, textPaint)
            x += textPaint.measureText(glyph) + d(7f)
            val avail = segRight - x - d(10f)
            if (avail > d(12f)) {
                marqueeRect.set(x, 0f, x + avail, h)
                drawText(canvas, label, textPaint, x, x + avail, h / 2f + textPaint.textSize * 0.36f, true)
            }
            // 主内容不是音乐时也要画右段（音乐在右段），所以这里不能直接 return
            drawAltSegmentIfAny(canvas, c, w, h, mainSeg, alpha)
            return
        }

        // 音乐胶囊：左侧圆角方形封面（几乎顶满胶囊高度），右侧频谱；标题可选
        val cover = d(3f)
        val size = h - cover * 2f
        val left = segs[0]
        val artRect = RectF(left.left + cover, cover, left.left + cover + size, cover + size)
        drawArtRound(canvas, c, artRect, (size * 0.3f).coerceIn(d(5f), d(12f)))

        val barsW = d(22f)
        val barsH = h * 0.56f
        var textLeft = artRect.right + d(9f)
        val textRight = segRight - barsW - d(14f)
        if (DuoState.islandShowTitle && c.text.isNotBlank() && textRight - textLeft > d(20f)) {
            textPaint.typeface = Typeface.DEFAULT
            textPaint.textSize = sp(12.5f)
            textPaint.color = withAlpha(fgColor(), alpha)
            textPaint.textAlign = Paint.Align.LEFT
            marqueeRect.set(textLeft, 0f, textRight, h)
            drawText(canvas, c.text, textPaint, textLeft, textRight, h / 2f + textPaint.textSize * 0.36f, true)
        }
        drawSpectrum(canvas, segRight - barsW - d(8f), (h - barsH) / 2f, barsW, barsH, alpha,
            onLight = DuoState.islandTheme == 2)

        // 右段：第二活动（图标 + 计时），中间一条细分隔线
        drawAltSegmentIfAny(canvas, c, w, h, mainSeg, alpha)
    }

    /**
     * 右段：并存活动的第二段（音乐 + 通话这类）。
     *
     * 主内容和第二活动谁在左谁在右由 [IslandTriggers.swapActivities] 决定，
     * 点右段就把第二活动提到主位。这里只负责把第二段画出来。
     */
    private fun drawAltSegmentIfAny(
        canvas: Canvas, c: IslandState.Content, w: Float, h: Float, mainW: Float, alpha: Float
    ) {
        val alt = c.alt ?: return
        // 右段是独立的一颗胶囊：内容在自己的圆角块里居中
        val altLeft = mainW + gapDp()
        drawAltSegment(canvas, alt, RectF(altLeft, 0f, w, h), alpha)
    }

    /**
     * 胶囊右段的第二活动：图标 + 计时（音乐只给一个音符图标）。
     * 不放歌名/封面——那会把胶囊撑得跟整卡一样宽，失去「同时看两件事」的意义。
     */
    private fun drawAltSegment(canvas: Canvas, c: IslandState.Content, r: RectF, alpha: Float) {
        val glyph = glyphOf(c.key)
        val text = if (c.key == "music") "" else c.detail
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = sp(12f)
        textPaint.color = withAlpha(fgColor(), alpha)
        val cy = r.centerY() + textPaint.textSize * 0.36f
        if (text.isBlank()) {
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(glyph, r.centerX(), cy, textPaint)
            return
        }
        textPaint.textAlign = Paint.Align.LEFT
        val gw = textPaint.measureText(glyph)
        val tw = textPaint.measureText(text)
        var x = r.centerX() - (gw + tw + d(4f)) / 2f
        canvas.drawText(glyph, x, cy, textPaint)
        x += gw + d(4f)
        canvas.drawText(text, x, cy, textPaint)
    }

    private fun withAlpha(color: Int, a: Float): Int =
        Color.argb((Color.alpha(color) * a).roundToInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun glyphOf(key: String): String = when (key) {
        "music" -> "♪"
        "call" -> "📞"
        "recorder" -> "🎙"
        "screenrecord" -> "⏺"
        "battery" -> "🔋"
        "ringer" -> "🔔"
        "hotspot" -> "📶"
        "dnd" -> "🌙"
        "wifi" -> "📡"
        "notification" -> "💬"
        "charger" -> "⚡"
        "headset" -> "🎧"
        "bluetooth" -> "🔵"
        "vpn" -> "🛡"
        else -> "•"
    }

    /** 圆形封面；没有封面时画一个 accent 圆底 + 播放/暂停符号 */
    private fun drawArtCircle(canvas: Canvas, c: IslandState.Content, cx: Float, cy: Float, radius: Float, alpha: Float) {
        val art = c.art
        bitmapPaint.alpha = (alpha * 255).roundToInt()
        canvas.save()
        path.reset()
        path.addCircle(cx, cy, radius, Path.Direction.CW)
        canvas.clipPath(path)
        if (art != null) {
            val bmp = prepared(art) ?: art
            val side = minOf(bmp.width, bmp.height).toFloat()
            val src = Rect(
                ((bmp.width - side) / 2).toInt(), ((bmp.height - side) / 2).toInt(),
                ((bmp.width + side) / 2).toInt(), ((bmp.height + side) / 2).toInt()
            )
            bitmapPaint.alpha = (alpha * 255).roundToInt()
            canvas.drawBitmap(bmp, src, RectF(cx - radius, cy - radius, cx + radius, cy + radius), bitmapPaint)
        } else {
            fill.color = withAlpha(accentColor(), alpha)
            fill.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, radius, fill)
            textPaint.textSize = sp(11f)
            textPaint.color = Color.WHITE
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(if (playing) "❚❚" else "▶", cx, cy + textPaint.textSize * 0.36f, textPaint)
        }
        canvas.restore()
    }

    /**
     * 圆角方形封面（胶囊 + 展开卡共用）。
     *
     * 切歌等新封面：阶段1 旧图原地不动，不翻；候选封面连续稳定一段时间没再变，
     * 才进阶段2，绕竖直中轴翻一次——前半程旧图压窄变暗，后半程新图从侧面展开。
     * 临时图 / 晚到高清图都不会造成「翻完还是旧图，再硬切一次」。
     * 两张图都在同一个圆角 clip 里画，翻转过程不会出现方角漏出。
     */
    private fun drawArtRound(canvas: Canvas, c: IslandState.Content, r: RectF, radius: Float) {
        val art = c.art
        canvas.save()
        path.reset()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.clipPath(path)

        val from = flipFromArt
        val now = SystemClock.uptimeMillis()
        if (flipPhase == 1 && from != null) {
            val candidate = flipCandidateArt
            if (candidate != null && now - flipCandidateAt >= FLIP_SETTLE_MS) {
                // 封面稳定了：现在才翻
                flipPhase = 2
                flipStart = now
            } else if (now - flipPendingAt > FLIP_WAIT_MAX_MS) {
                // 播放器迟迟没给新封面。真等到过（art 已经能看出来变了）就补翻一下，
                // 不能让它硬切；确实没变化则回到普通绘制。
                if (art != null && !sameArt(from, art)) {
                    flipCandidateArt = art
                    flipPhase = 2
                    flipStart = now
                } else {
                    flipPhase = 0
                    flipFromArt = null
                    flipCandidateArt = null
                    drawPlainArt(canvas, art, r)
                    canvas.restore()
                    return
                }
            } else {
                // 等封面 / 等它稳定：旧图继续显示，画面不翻
                drawArtCover(canvas, from, r, 255f, 1f)
                canvas.restore()
                return
            }
        }
        if (flipPhase == 2 && from != null) {
            // 角度 0→π：前半程画旧图（1→0），后半程画新图（0→1）
            val p = ((now - flipStart).toFloat() / (FLIP_HALF_MS * 2L)).coerceIn(0f, 1f)
            if (p < 0.5f) {
                val sx = cos(p * PI).toFloat()
                drawFlipSide(canvas, from, r, sx, 1f - sx, true)
            } else {
                val sx = (-cos(p * PI)).toFloat()
                drawFlipSide(canvas, art ?: from, r, sx, 1f - sx, false)
            }
            if (p >= 1f) {
                flipPhase = 0
                flipFromArt = null
                flipCandidateArt = null
            }
        } else {
            drawPlainArt(canvas, art, r)
        }
        canvas.restore()
    }

    /** 没有切歌任务时的普通封面；没图就画 accent 底 + 音符 */
    private fun drawPlainArt(canvas: Canvas, art: Bitmap?, r: RectF) {
        if (art != null) {
            drawArtCover(canvas, art, r, 255f, 1f)
        } else {
            fill.color = withAlpha(accentColor(), 0.9f)
            fill.style = Paint.Style.FILL
            canvas.drawRect(r, fill)
            textPaint.textSize = sp(18f)
            textPaint.color = Color.WHITE
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("♪", r.centerX(), r.centerY() + textPaint.textSize * 0.36f, textPaint)
        }
    }

    /**
     * 翻牌的一面：以封面竖直中轴为 pivot 做水平压缩，再叠一层暗色模拟背面阴影。
     * clip 是 [drawArtRound] 里在 scale 之前设好的，所以边框不会跟着变形。
     */
    private fun drawFlipSide(
        canvas: Canvas, src: Bitmap, r: RectF, sx: Float, dark: Float, fading: Boolean
    ) {
        // scale 不能为 0，否则矩阵不可逆会 warn 且这一帧不画；留一点极窄宽度即可
        canvas.save()
        canvas.scale(max(sx, 0.02f), 1f, r.centerX(), r.centerY())
        drawArtCover(canvas, src, r, 255f, 1f, fading)
        canvas.restore()
        if (dark > 0.02f) {
            // 暗色覆盖整个封面框（clip 已限制为圆角），越接近侧面越暗
            fill.color = Color.argb((dark * 150f).toInt().coerceIn(0, 150), 0, 0, 0)
            fill.style = Paint.Style.FILL
            canvas.drawRect(r, fill)
        }
    }

    /** 把一张封面按 center-crop 画进 [r]，可指定透明度和缩放 */
    private fun drawArtCover(
        canvas: Canvas, src: Bitmap, r: RectF, alpha: Float, scale: Float, fading: Boolean = false
    ) {
        val bmp = prepared(src, fading) ?: src
        val base = max(r.width() / bmp.width, r.height() / bmp.height) * scale
        val dw = bmp.width * base
        val dh = bmp.height * base
        bitmapPaint.alpha = alpha.roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(
            bmp, null,
            RectF(r.centerX() - dw / 2f, r.centerY() - dh / 2f, r.centerX() + dw / 2f, r.centerY() + dh / 2f),
            bitmapPaint
        )
    }

    /** 小图缩放一次就够，避免每帧对大图做双线性采样 */
    private fun prepared(src: Bitmap, fading: Boolean = false): Bitmap? {
        val key = if (fading) preparedFlipKey else preparedArtKey
        val cached = if (fading) preparedFlip else preparedArt
        if (key === src && cached != null) return cached
        val side = minOf(src.width, src.height)
        val scaledBmp = if (side <= 512) {
            src
        } else {
            // 中间图（裁剪出来的那块）只是喂给 createScaledBitmap 的原料，
            // 用完就不再引用，交给 GC 回收（**不要手动 recycle**）：
            // 渲染线程可能还拿着上一帧的显示列表在画它，回收掉会直接崩
            // （Canvas: trying to use a recycled bitmap）。
            // API 26 以后位图像素已经在 native heap，GC 会管内存。
            val cropped = runCatching {
                Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            }.getOrNull()
            cropped?.let {
                runCatching { Bitmap.createScaledBitmap(it, 512, 512, true) }.getOrNull()
            } ?: src
        }
        if (fading) {
            preparedFlipKey = src
            preparedFlip = scaledBmp
        } else {
            preparedArtKey = src
            preparedArt = scaledBmp
        }
        return scaledBmp
    }

    // ───────────────────────── 展开卡 ─────────────────────────

    private fun drawCard(canvas: Canvas, raw: IslandState.Content, card: Card, alpha: Float) {
        val c = cardContent ?: raw
        val fg = withAlpha(fgColor(), alpha)
        val sub = withAlpha(subColor(), alpha)

        if (!card.music) {
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.textSize = sp(16.5f)
            textPaint.color = fg
            marqueeRect.set(card.title.left, card.title.top, card.title.right, card.title.bottom)
            drawText(
                canvas, c.text, textPaint, card.title.left, card.title.right,
                baselineIn(card.title, textPaint), true
            )
            if (c.detail.isNotBlank()) {
                textPaint.typeface = Typeface.DEFAULT
                textPaint.textSize = sp(12.5f)
                textPaint.color = sub
                canvas.drawText(c.detail, card.artist.left, baselineIn(card.artist, textPaint), textPaint)
            }
            drawButtons(canvas, card, alpha)
            return
        }

        // 封面：圆角方形，圆角随尺寸走
        drawArtRound(canvas, c, card.cover, card.cover.width() * 0.27f)

        // 歌名 / 歌手
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textSize = sp(16f)
        textPaint.color = fg
        marqueeRect.set(card.title.left, card.title.top, card.title.right, card.title.bottom)
        drawText(
            canvas, c.text, textPaint, card.title.left, card.title.right,
            baselineIn(card.title, textPaint), true
        )

        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = sp(12f)
        textPaint.color = sub
        if (c.detail.isNotBlank()) {
            canvas.drawText(c.detail, card.artist.left, baselineIn(card.artist, textPaint), textPaint)
        }

        // 频谱：右上，与封面竖直居中，两端带小圆点
        drawSpectrum(canvas, card.spectrum.left, card.spectrum.top, card.spectrum.width(), card.spectrum.height(), alpha)

        // 时间：与进度条同一行，左右两端
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = sp(10.5f)
        textPaint.color = sub
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(clock(posMs), card.times.left, baselineIn(card.times, textPaint), textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(clock(durMs), card.times.right, baselineIn(card.times, textPaint), textPaint)

        // 进度条：两端圆头。条的长度跟着当前播放位置走，每帧算一次
        val lw = textPaint.measureText(clock(posMs))
        val rw = textPaint.measureText(clock(durMs))
        val barLeft = card.times.left + lw + d(9f)
        val barRight = (card.times.right - rw - d(9f)).coerceAtLeast(barLeft + d(24f))
        val barMid = card.times.centerY()
        val progress = RectF(barLeft, barMid - d(1.5f), barRight, barMid + d(1.5f))
        val pr = progress.height() / 2f
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = trackColor()
        canvas.drawRoundRect(progress, pr, pr, fill)
        val frac = if (durMs > 0) (posMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f
        if (frac > 0f) {
            fill.color = withAlpha(fgColor(), alpha * 0.92f)
            canvas.drawRoundRect(
                progress.left, progress.top,
                progress.left + (progress.width() * frac).coerceAtLeast(pr * 2f),
                progress.bottom, pr, pr, fill
            )
        }

        // 控制：上一首 / 播放暂停 / 下一首
        val iconColor = withAlpha(fgColor(), alpha * 0.94f)
        skipIcon(canvas, card.prev, false, iconColor)
        skipIcon(canvas, card.next, true, iconColor)
        playButton(canvas, card.play, alpha)

        // 最左：收藏五角星（已收藏金色实心，没收藏描边）
        drawStar(canvas, card.fav, favorited, alpha)

        // 最右：歌词按钮（播放器不支持歌词时不画）
        if (lyricSupported) {
            drawLyricIcon(canvas, card.lyric, fgColor(), alpha * 0.94f)
        }
    }

    /**
     * 歌词按钮图标：圆角对话气泡 + 两个引号，纯手绘矢量。
     *
     * 以前这里按语言画「词 / 詞 / 자 / Lyrics」，26dp 的小方块里拉丁语系的整词
     * 只能缩到看不清，换个语言还得跟着改；图标与语言无关，八种语言一个样子。
     * 坐标按 24×24 的画布给，整体缩放到按钮大小；描边宽度跟着一起缩，小尺寸也不会糊成一团。
     */
    private fun drawLyricIcon(canvas: Canvas, r: RectF, color: Int, alpha: Float) {
        val side = min(r.width(), r.height())
        if (side <= 0f) return
        val k = side / 24f
        val ox = r.centerX() - side / 2f
        val oy = r.centerY() - side / 2f
        fun x(v: Float) = ox + v * k
        fun y(v: Float) = oy + v * k

        // 气泡：圆角矩形，左下角带一条向下伸的小尾巴
        path.reset()
        path.moveTo(x(6.2f), y(3.4f))
        path.lineTo(x(17.4f), y(3.4f))
        path.quadTo(x(20.4f), y(3.4f), x(20.4f), y(6.4f))
        path.lineTo(x(20.4f), y(13.6f))
        path.quadTo(x(20.4f), y(16.6f), x(17.4f), y(16.6f))
        path.lineTo(x(10.4f), y(16.6f))
        path.lineTo(x(6.2f), y(20.8f))
        path.lineTo(x(6.2f), y(16.6f))
        path.quadTo(x(3.6f), y(16.6f), x(3.6f), y(13.6f))
        path.lineTo(x(3.6f), y(6.4f))
        path.quadTo(x(3.6f), y(3.4f), x(6.2f), y(3.4f))
        path.close()
        stroke.color = withAlpha(color, alpha)
        stroke.strokeWidth = 1.7f * k
        stroke.strokeJoin = Paint.Join.ROUND
        stroke.strokeCap = Paint.Cap.ROUND
        canvas.drawPath(path, stroke)

        // 引号：一个小圆点 + 往左下甩的尾巴，两个并排
        path.reset()
        for (cx in floatArrayOf(9.4f, 14.3f)) {
            path.addCircle(x(cx), y(8.9f), 1.65f * k, Path.Direction.CW)
            path.moveTo(x(cx - 1.55f), y(9.1f))
            path.lineTo(x(cx + 1.55f), y(9.1f))
            path.lineTo(x(cx - 1.05f), y(12.6f))
            path.close()
        }
        fill.style = Paint.Style.FILL
        fill.color = withAlpha(color, alpha)
        canvas.drawPath(path, fill)
    }

    /**
     * 五角星：收藏按钮。
     *
     * 已收藏是实心金色（#FFD34E，跟旧面板一致），没收藏只画一圈描边。
     * 路径自己算，不依赖字体里有没有这个符号。
     */
    private fun drawStar(canvas: Canvas, r: RectF, filled: Boolean, alpha: Float) {
        if (r.width() <= 0f || r.height() <= 0f) return
        val cx = r.centerX()
        val cy = r.centerY()
        val outer = r.width() / 2f
        val inner = outer * 0.42f
        path.reset()
        for (i in 0 until 10) {
            // 五个尖角朝外，五个凹角朝内
            val rad = if (i % 2 == 0) outer else inner
            val ang = Math.toRadians((-90 + i * 36).toDouble())
            val x = cx + (rad * kotlin.math.cos(ang)).toFloat()
            val y = cy + (rad * kotlin.math.sin(ang)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (filled) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = Color.argb(
                (255 * alpha).toInt().coerceIn(0, 255), 0xFF, 0xD3, 0x4E
            )
            canvas.drawPath(path, fill)
        } else {
            stroke.shader = null
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = d(1.8f)
            stroke.strokeJoin = Paint.Join.ROUND
            stroke.color = withAlpha(fgColor(), alpha * 0.80f)
            canvas.drawPath(path, stroke)
        }
    }

    /** 让文字在 rect 里竖直居中 */
    private fun baselineIn(r: RectF, p: TextPaint): Float {
        val fm = p.fontMetrics
        return r.centerY() - (fm.ascent + fm.descent) / 2f
    }

    /**
     * 操作按钮（挂断 / 暂停 / 结束）。
     *
     * 危险操作用红色实心块，普通操作是半透明描边块——一眼能分清哪个会立刻生效。
     */
    private fun drawButtons(canvas: Canvas, card: Card, alpha: Float) {
        if (card.btnRects.isEmpty()) return
        val dangerRed = Color.rgb(232, 62, 62)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textSize = sp(12.5f)
        card.btnRects.forEachIndexed { i, r ->
            val danger = card.btnDanger.getOrElse(i) { false }
            val icon = card.btnIcons.getOrElse(i) { 0 }
            if (icon != 0) {
                drawIconButton(canvas, r, icon, alpha)
                return@forEachIndexed
            }
            fill.shader = null
            fill.style = Paint.Style.FILL
            if (danger) {
                fill.color = withAlpha(dangerRed, alpha)
            } else {
                fill.color = withAlpha(fgColor(), 0.14f * alpha)
            }
            val rad = r.height() / 2f
            canvas.drawRoundRect(r, rad, rad, fill)
            if (!danger) {
                stroke.shader = null
                stroke.style = Paint.Style.STROKE
                stroke.strokeWidth = d(1f)
                stroke.color = withAlpha(fgColor(), 0.28f * alpha)
                canvas.drawRoundRect(r, rad, rad, stroke)
            }
            textPaint.color = if (danger) Color.WHITE else withAlpha(fgColor(), 0.95f * alpha)
            canvas.drawText(
                card.btnLabels.getOrElse(i) { "" },
                r.centerX(), baselineIn(r, textPaint), textPaint
            )
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    /**
     * iOS 风格的图标按钮。
     *
     * 暂停：两条竖线（iOS 语音备忘录的暂停键）。
     * 继续：一个三角（▶）。
     * 停止 / 挂断：红圈里一个方块（iOS 录音的停止键）。
     */
    private fun drawIconButton(canvas: Canvas, r: RectF, icon: Int, alpha: Float) {
        val cx = r.centerX()
        val cy = r.centerY()
        val rad = r.height() / 2f
        fill.shader = null
        fill.style = Paint.Style.FILL
        if (icon == 2) {
            // 红底圆 + 白色方块
            fill.color = withAlpha(Color.rgb(232, 62, 62), alpha)
            canvas.drawCircle(cx, cy, rad, fill)
            val s = rad * 0.66f
            fill.color = withAlpha(Color.WHITE, alpha)
            canvas.drawRoundRect(
                RectF(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f),
                s * 0.22f, s * 0.22f, fill
            )
        } else if (icon == 3) {
            // 继续：实心三角 ▶
            val h = rad * 1.05f
            val w = h * 0.92f
            fill.color = withAlpha(fgColor(), 0.92f * alpha)
            path.reset()
            path.moveTo(cx - w / 2f, cy - h / 2f)
            path.lineTo(cx + w / 2f, cy)
            path.lineTo(cx - w / 2f, cy + h / 2f)
            path.close()
            canvas.drawPath(path, fill)
        } else {
            // 暂停：两条竖条
            val barW = rad * 0.30f
            val barH = rad * 1.05f
            val gap = barW * 1.25f
            fill.color = withAlpha(fgColor(), 0.92f * alpha)
            canvas.drawRoundRect(
                RectF(cx - gap / 2f - barW, cy - barH / 2f, cx - gap / 2f, cy + barH / 2f),
                barW / 2f, barW / 2f, fill
            )
            canvas.drawRoundRect(
                RectF(cx + gap / 2f, cy - barH / 2f, cx + gap / 2f + barW, cy + barH / 2f),
                barW / 2f, barW / 2f, fill
            )
        }
    }

    /** ⏮ / ⏭：一根竖条 + 一个三角，用 Path 画，不靠字体里有没有这些符号 */
    private fun skipIcon(canvas: Canvas, r: RectF, forward: Boolean, color: Int) {
        if (r.width() <= 0f || r.height() <= 0f) return
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = color
        val barW = d(2.6f)
        val gap = d(2.2f)
        val triW = (r.width() - barW - gap).coerceAtLeast(d(4f))
        path.reset()
        if (forward) {
            path.moveTo(r.left, r.top)
            path.lineTo(r.left, r.bottom)
            path.lineTo(r.left + triW, r.centerY())
            path.close()
            canvas.drawPath(path, fill)
            canvas.drawRoundRect(RectF(r.right - barW, r.top, r.right, r.bottom), barW / 2f, barW / 2f, fill)
        } else {
            path.moveTo(r.right, r.top)
            path.lineTo(r.right, r.bottom)
            path.lineTo(r.right - triW, r.centerY())
            path.close()
            canvas.drawPath(path, fill)
            canvas.drawRoundRect(RectF(r.left, r.top, r.left + barW, r.bottom), barW / 2f, barW / 2f, fill)
        }
    }

    /** 中间那颗播放键：跟参考图一致，白图标直接压在卡片上，不垫白圆 */
    private fun playButton(canvas: Canvas, r: RectF, alpha: Float) {
        if (r.height() <= 0f) return
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = withAlpha(fgColor(), alpha * 0.96f)
        if (playing) {
            val barW = d(4.2f)
            val gapW = d(4.6f)
            val bh = d(19f)
            val left = r.centerX() - gapW / 2f - barW
            val top = r.centerY() - bh / 2f
            canvas.drawRoundRect(RectF(left, top, left + barW, top + bh), barW / 2.4f, barW / 2.4f, fill)
            canvas.drawRoundRect(
                RectF(left + barW + gapW, top, left + barW * 2 + gapW, top + bh),
                barW / 2.4f, barW / 2.4f, fill
            )
        } else {
            val s = d(9f)
            path.reset()
            path.moveTo(r.centerX() - s * 0.6f, r.centerY() - s)
            path.lineTo(r.centerX() - s * 0.6f, r.centerY() + s)
            path.lineTo(r.centerX() + s * 0.95f, r.centerY())
            path.close()
            canvas.drawPath(path, fill)
        }
    }

    // ───────────────────────── 文字 / 频谱 ─────────────────────────

    private fun marqueeNeeded(r: RectF): Boolean {
        val c = content ?: return false
        if (r.width() <= 0f) return false
        textPaint.textSize = sp(16f)
        return textPaint.measureText(c.text) > r.width()
    }

    /** 单行文字；超长就滚动（先停 1.2 秒再走），否则就地截断 */
    private fun drawText(canvas: Canvas, text: String, paint: TextPaint, left: Float, right: Float, baseline: Float, scroll: Boolean) {
        if (text.isEmpty() || right - left <= 0f) return
        val tw = paint.measureText(text)
        canvas.save()
        canvas.clipRect(left, baseline - paint.textSize * 1.4f, right, baseline + paint.textSize * 0.6f)
        if (tw <= right - left) {
            canvas.drawText(text, left, baseline, paint)
        } else if (!scroll) {
            val ell = TextUtils.ellipsize(text, paint, right - left, TextUtils.TruncateAt.END)
            canvas.drawText(ell, 0, ell.length, left, baseline, paint)
        } else {
            val hold = 1.4f
            val speed = d(30f)
            val cycle = tw + d(36f)
            val t = (SystemClock.uptimeMillis() - marqueeStart) / 1000f
            val off = if (t < hold) 0f else ((t - hold) * speed) % cycle
            canvas.drawText(text, left - off, baseline, paint)
            canvas.drawText(text, left - off + cycle, baseline, paint)
        }
        canvas.restore()
    }

    /**
     * 分:秒。
     *
     * 不用 `String.format` —— 展开的卡片每帧都要画两处时间，
     * format 要走一遍 Formatter（解析格式串、装箱、locale 处理），
     * 在 60fps 下就是实打实的开销。手写拼接，出来的东西一模一样。
     */
    private fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val mm = s / 60
        val ss = s % 60
        return if (ss < 10) "$mm:0$ss" else "$mm:$ss"
    }

    /**
     * 参考视频里的「声波条」：五根等宽圆头竖条，竖直居中、各自起伏。
     *
     * 两端的条会缩到一个小圆点那么短（视频里最典型的一帧就是「点 · 条 · 条 · 条 · 点」），
     * 所以不再单独画点，统一按「高度可以低到接近零」处理。
     *
     * 高度用两条不同速度的正弦叠加（每根独立相位）算出，不做逐帧累加：
     * 帧率变化不会失步，暂停时给一组固定高度，不会一直抖。
     */
    private fun drawSpectrum(
        canvas: Canvas, left: Float, top: Float, w: Float, h: Float, alpha: Float,
        onLight: Boolean = false
    ) {
        if (w <= 0f || h <= 0f) return
        val n = 5
        val gapRatio = 0.85f
        // 总宽 = barW*n + gap*(n-1)，其中 gap = barW*gapRatio，反解出 barW
        val barW = w / (n + gapRatio * (n - 1))
        if (barW < d(1.2f)) return
        val gap = barW * gapRatio
        val total = barW * n + gap * (n - 1)
        var x = left + (w - total) / 2f
        val now = SystemClock.uptimeMillis() / 1000f
        val idle = floatArrayOf(0.55f, 1f, 0.38f, 0.82f, 0.46f)
        fill.shader = null
        fill.style = Paint.Style.FILL
        // 条子跟封面色系走；暂停时压暗一点，和播放态拉开
        fill.color = withAlpha(spectrumColor(onLight), alpha * if (playing) 0.98f else 0.76f)
        for (i in 0 until n) {
            val level = if (playing) {
                val s1 = sin(now * (3.1f + i * 0.47f) + i * 1.7f) * 0.5f + 0.5f
                val s2 = sin(now * (5.3f + i * 0.61f) + i * 2.4f) * 0.5f + 0.5f
                0.08f + 0.92f * (s1 * 0.55f + s2 * 0.45f)
            } else {
                idle[i]
            }
            // 最矮也留一个圆点的高度（= 宽度），再矮就成了一个点
            val bh = (h * level).coerceIn(barW, h)
            val cy = top + h / 2f
            canvas.drawRoundRect(
                RectF(x, cy - bh / 2f, x + barW, cy + bh / 2f),
                barW / 2f, barW / 2f, fill
            )
            x += barW + gap
        }
    }

    // ───────────────────────── 触摸 ─────────────────────────

    private var downX = 0f
    private var downY = 0f
    private var draggingSeek = false

    /**
     * 这串触摸是不是「在展开卡上按下」开始的。
     *
     * 点歌名开应用、点空白处收起时，按下的瞬间就把卡片收掉了（`expand` 归 0），
     * 如果后面还按当前状态判断，这串手势的 ACTION_UP 会被当成「点胶囊」，
     * 卡片刚收又弹回来——表现就是「打开 APP 后弹窗还在」。
     * 所以手势的归属在 DOWN 时定下来，整串触摸都按它走。
     */
    private var gestureInCard = false

    /**
     * 这次按压有没有已经触发过控件。
     *
     * 控件动作在 ACTION_DOWN 就发出去（不等 UP），这样点一下立刻有反应。
     * 但如果按下那一刻几何还不对（展开动画刚结束、窗口尺寸还没跟上），
     * 会在 ACTION_UP 时用当时的布局再判一次——这时已经判过一次就不能再判，
     * 否则同一个按钮会被触发两次。
     */
    private var ctrlFired = false

    /**
     * 这次按压已经被别的分支吃掉了（收起 / 开应用 / 拖进度条）。
     *
     * 这种情况下不能再在 ACTION_UP 补判控件：卡片已经收起或者应用已经打开了，
     * 补判等于凭空按一下播放键。
     */
    private var gestureConsumed = false

    // ── 胶囊手势（收起态）──

    /** 这一串触摸是不是横向滑动 */
    private var swiping = false

    /** 长按已经触发（触发后这次抬起不再算点击） */
    private var longPressed = false

    /** 这一次单击的位置（真正执行「点胶囊」时用它判断点的是不是右段） */
    private var tapX = 0f

    /** 长按判定：按下后这么久还没抬手就算长按 */
    private val longPressRunnable = Runnable {
        if (swiping) return@Runnable
        longPressed = true
        onLongPress?.invoke()
    }

    /**
     * 胶囊上的单击：直接展开卡片。
     *
     * 以前这里要**等满双击窗口**才展开（双击 = 暂停），
     * 手指抬起来以后还要再等将近 0.3 秒，卡片才冒出来——
     * 加上展开动画，点一下到看见卡片要 0.5 秒出头，手感上就是「点了没反应」。
     *
     * 双击手势已经去掉，这里立刻就展开：抬手 → 卡片开始动，中间不再有等待。
     */
    private fun handlePillTap(event: MotionEvent) {
        tapX = event.x
        performPillTap()
    }

    /** 真正的「点胶囊」：右段切到第二活动，其余位置展开卡片 */
    private fun performPillTap() {
        val hasAlt = content?.alt != null
        if (hasAlt && tapX > pillW() - altW() - gapDp()) onTapAlt?.invoke()
        else onTapPill?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        // 卡片外面（桌面、状态栏那一带）点一下也收回胶囊
        if (action == MotionEvent.ACTION_OUTSIDE) {
            if (expand >= 0.5f) onCollapse?.invoke()
            gestureInCard = false
            return true
        }
        if (action == MotionEvent.ACTION_DOWN) {
            // 只要已经开始展开（哪怕动画才走了几帧），就按「在卡片上」处理手势。
            //
            // 以前这里判的是 `expand >= 0.5f`（动画过半才算展开）。展开动画有 240 毫秒，
            // 用户看见卡片冒出来就伸手点播放键，往往正好落在这半程里——那一下会被
            // 当成「点胶囊」，播放键自然就没反应。现在从动画第一帧起就按卡片处理，
            // 位置对不上由 ACTION_UP 的补判兜底。
            gestureInCard = expand > 0.02f
            ctrlFired = false
            gestureConsumed = false
        }
        if (!gestureInCard) {
            // 收起态：胶囊上的一套手势（点开、左右滑动切歌、长按暂停收起）
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    swiping = false
                    longPressed = false
                    onInteract?.invoke()
                    // 按下就有反馈（胶囊缩一下）：单击要等双击窗口过去才展开，
                    // 不给点按反馈的话用户会觉得「点了没反应」。
                    mirrorPress?.pillPressed = true
                    if (DuoState.islandGestureLongPress) {
                        removeCallbacks(longPressRunnable)
                        postDelayed(longPressRunnable, LONG_PRESS_MS)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    // 手指移动过头就不算长按了（用户是想拖，不是在按）
                    if (abs(dx) > d(LONG_PRESS_SLOP_DP) || abs(dy) > d(LONG_PRESS_SLOP_DP)) {
                        removeCallbacks(longPressRunnable)
                    }
                    if (!swiping && DuoState.islandGestureSwipe &&
                        abs(dx) > d(SWIPE_THRESHOLD_DP) && abs(dx) > abs(dy) * 1.2f
                    ) {
                        swiping = true
                        // 已经在滑了，别再判长按
                        removeCallbacks(longPressRunnable)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPressRunnable)
                    mirrorPress?.pillPressed = false
                    if (longPressed) {
                        // 长按已经触发，这次抬起不再当点击
                    } else if (swiping) {
                        // 左滑 = 上一曲，右滑 = 下一曲
                        onSwipe?.invoke(event.x - downX > 0f)
                    } else {
                        handlePillTap(event)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    mirrorPress?.pillPressed = false
                }
            }
            return true
        }
        val card = card()
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                draggingSeek = false
                android.util.Log.i(
                    "IslandDbg",
                    "touch DOWN x=${event.x} y=${event.y} expand=$expand " +
                        "play=${card.play.toShortString()} prev=${card.prev.toShortString()} " +
                        "next=${card.next.toShortString()} fav=${card.fav.toShortString()} " +
                        "lyric=${card.lyric.toShortString()} " +
                        "prog=${card.progress.toShortString()} btn=${card.btnRects.size}"
                )
                // 展开的是第二活动时，按钮在它那份内容上（cardContent），不在主内容上。
                val cardBtns = (cardContent ?: content)?.buttons.orEmpty()
                card.btnRects.forEachIndexed { i, r ->
                    if (r.contains(event.x, event.y)) {
                        android.util.Log.i("IslandDbg", "btn hit i=$i x=${event.x} y=${event.y}")
                        ctrlFired = true
                        gestureConsumed = true
                        cardBtns.getOrNull(i)?.action?.invoke()
                        return true
                    }
                }
                if (card.music) {
                    // 收藏：五角星
                    if (hitCtrl(card.fav, event.x, event.y)) {
                        ctrlFired = true
                        gestureConsumed = true
                        onFavorite?.invoke()
                        return true
                    }
                    // 歌词：「词」字（不支持时按钮不画，也不该被点到）
                    if (lyricSupported && hitCtrl(card.lyric, event.x, event.y)) {
                        ctrlFired = true
                        gestureConsumed = true
                        onLyric?.invoke()
                        return true
                    }
                    if (hitCtrl(card.play, event.x, event.y)) {
                        ctrlFired = true
                        gestureConsumed = true
                        onPlayPause?.invoke()
                        return true
                    }
                    if (hitCtrl(card.prev, event.x, event.y)) {
                        ctrlFired = true
                        gestureConsumed = true
                        onPrev?.invoke()
                        return true
                    }
                    if (hitCtrl(card.next, event.x, event.y)) {
                        ctrlFired = true
                        gestureConsumed = true
                        onNext?.invoke()
                        return true
                    }
                    // 进度条：拖动可以改进度。放在控件之后判，免得抢走播放键。
                    if (abs(event.y - card.progress.centerY()) < d(16f)) {
                        draggingSeek = true
                        gestureConsumed = true
                        onSeek?.invoke((event.x / screenW()).coerceIn(0f, 1f))
                        return true
                    }
                }
                // 歌名 / 歌手 / 封面：打开对应的应用
                if (card.title.contains(event.x, event.y) ||
                    (card.music && (card.cover.contains(event.x, event.y) || card.artist.contains(event.x, event.y)))
                ) {
                    gestureConsumed = true
                    onOpenApp?.invoke()
                    return true
                }
                // 卡片上的其余空白（顶部图标那一带、左右留白、控件之间）：点一下收回胶囊
                gestureConsumed = true
                onCollapse?.invoke()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingSeek) {
                    onSeek?.invoke((event.x / screenW()).coerceIn(0f, 1f))
                    return true
                }
                // 这里**必须**返回 true：一旦返回 false，View 就被认为不再关心这串手势，
                // 后面的 ACTION_UP 根本收不到（控件已经在 DOWN 时触发，但事件流断在这里
                // 会让「点一下」看起来像没反应）。
                return true
            }
            MotionEvent.ACTION_UP -> {
                // 补判：按下那一刻如果展开动画还没结束，控件位置算出来可能对不上，
                // 抬起时布局已经稳了，再判一次能救回不少「点了没反应」。
                if (!ctrlFired && !gestureConsumed && card.music) {
                    val card2 = card()
                    if (hitCtrl(card2.fav, event.x, event.y)) {
                        ctrlFired = true
                        onFavorite?.invoke()
                    } else if (lyricSupported && hitCtrl(card2.lyric, event.x, event.y)) {
                        ctrlFired = true
                        onLyric?.invoke()
                    } else if (hitCtrl(card2.play, event.x, event.y)) {
                        ctrlFired = true
                        onPlayPause?.invoke()
                    } else if (hitCtrl(card2.prev, event.x, event.y)) {
                        ctrlFired = true
                        onPrev?.invoke()
                    } else if (hitCtrl(card2.next, event.x, event.y)) {
                        ctrlFired = true
                        onNext?.invoke()
                    }
                }
                gestureInCard = false
                draggingSeek = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                gestureInCard = false
                draggingSeek = false
                return true
            }
        }
        return true
    }

    /**
     * 控件命中判定：按图形本身的矩形，再往外放一点。
     *
     * 播放键的三角形偏左、重心不在正中，用户多半点图形正中偏右的位置，
     * 死守矩形会漏掉；上一首 / 下一首的图形只有一根竖条加一个小三角，
     * 更难点。外扩 8dp 不改变视觉，只是让手指更容易点中。
     */
    private fun hitCtrl(r: RectF, x: Float, y: Float): Boolean {
        if (r.width() <= 0f || r.height() <= 0f) return false
        val pad = d(8f)
        return x >= r.left - pad && x <= r.right + pad &&
            y >= r.top - pad && y <= r.bottom + pad
    }

    companion object {
        /** 卡片最大宽度（dp）：手机上等于屏宽留白后的宽度，平板上就是中间一块 */
        private const val CARD_MAX_W_DP = 520f

        /** 第二活动那一段的宽度（dp）：放得下「图标 + 5:00」这种计时 */
        private const val ALT_W_DP = 62f

        /** 音乐卡底色的目标亮度（0..1）：压到这个亮度，白字对比度稳定 */
        private const val CARD_TOP_LUM = 0.24f

        /** 手指按在胶囊上时缩小的比例：给一个即时的按压反馈 */
        private const val PRESS_SCALE = 0.94f

        /** 长按判定时长（毫秒） */
        private const val LONG_PRESS_MS = 500L

        /** 长按判定：手指移动超过这个距离（dp）就不算长按 */
        private const val LONG_PRESS_SLOP_DP = 12f

        /** 左右滑动切歌的触发距离（dp） */
        private const val SWIPE_THRESHOLD_DP = 48f

        /** 切歌封面翻牌：旧图翻走 / 新图翻入各半程的时长 */
        private const val FLIP_HALF_MS = 120L
        /** 8×8 缩略图平均通道差（0–255）：低于它就算「看起来还是旧封面」 */
        private const val ART_SIM_THRESHOLD = 18f
        /**
         * 新封面候选稳定这么久才翻。相似度已经滤掉临时图，这里只防住最后一抖，
         * 不能再拉长，否则切歌手感明显拖拽。
         */
        private const val FLIP_SETTLE_MS = 70L
        /** 等晚到封面的最长时间：超时后封面确实变了就补翻，没变就回到普通绘制 */
        private const val FLIP_WAIT_MAX_MS = 2500L
        /** 等封面期间的低频检查间隔（不是逐帧动画） */
        private const val FLIP_PENDING_POLL_MS = 60L

        /**
         * 频谱 / 歌名滚动的刷新间隔（毫秒）。
         *
         * 30 帧对这两种慢速变化足够了，看不出差别，但绘制量只有 60 帧的一半。
         */
        private const val IDLE_FRAME_MS = 33L

        /** 演示用封面：没歌可放的时候也能看外观（设置页「预览」） */
        fun demoArt(size: Int = 320): Bitmap {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(Color.rgb(255, 92, 138), Color.rgb(120, 60, 220), Color.rgb(30, 30, 60)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            cv.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
            p.shader = null
            p.color = Color.argb(60, 255, 255, 255)
            cv.drawCircle(size * 0.72f, size * 0.28f, size * 0.22f, p)
            return bmp
        }
    }
}
