package com.duolauncher.service

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioPlaybackConfiguration
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import com.duolauncher.R
import com.duolauncher.data.DuoState
import com.duolauncher.data.NowPlaying
import java.util.Collections

/**
 * 通知角标数据源。
 *
 * Android 没有 iOS 那种系统级「应用未读数」，桌面只能自己数通知栏：
 * 监听每条通知的发出 / 撤销，按包名聚合，再喂给 [DuoState.notifCounts]。
 *
 * 计数口径：
 * - 通知自带 number（微信/QQ 这类会写消息条数）就用它，否则按「1 条通知 = 1」计；
 * - 只统计真正的「未读消息」：前台服务、常驻、媒体播放控制、分组摘要、系统框架通知一律不计。
 *   否则音乐播放器那条 `NO_CLEAR|FOREGROUND_SERVICE|transport` 的播放控制条会被当成
 *   1 条未读，通知栏里看不到、进出应用也不会消失，形成清不掉的假角标；
 * - 打开应用即把该应用现有通知标记为已读，标记会持久化。监听服务重连、桌面 onResume
 *   触发的 [resync] 都不会把用户已经清掉的角标重新加回来；只有通知里 number 变大
 *   （真正来了新消息）或通知撤销后重新发出，才会再次计数。
 *
 * 需要用户在系统「通知使用权」里授权本应用，否则服务不会被系统绑定。
 * 未授权时 [instance] 为 null，角标自然全为 0，不会报错。
 */
class DuoNotificationListener : NotificationListenerService() {
    /** 通知里的「歌词」按钮（QQ 音乐这类只给通知动作的播放器用）：包名 + PendingIntent */
    private var lyricNotifyPkg: String? = null
    private var lyricNotifyIntent: PendingIntent? = null
    /** 已经翻过通知的播放器包名：每个包只主动查一次，避免每帧都走跨进程调用 */
    private var lyricNotifyCheckedPkg: String? = null

    /**
     * 通知里的「收藏」按钮。
     *
     * QQ 音乐的 MediaSession `custom actions=[]`、`rating type=0`，既没有自定义
     * action 也不接受 setRating —— 只走那两条路，点了就是「本地星星亮了、歌没真收藏」。
     * 它的收藏按钮只存在于播放控制通知里（实测顺序：收藏、上一首、暂停、下一首、显示桌面歌词）。
     */
    private var favNotifyPkg: String? = null
    private var favNotifyIntent: PendingIntent? = null
    private var favNotifyTitle: String? = null
    private var favNotifyCheckedPkg: String? = null
    /** 用户刚点过收藏：这几秒内允许用通知按钮标题回校本地状态（过期就不再改，防误清历史记录） */
    private var favPendingUntil: Long = 0


    /** key = 包名|通知id|tag，value = 该条通知贡献的数字 */
    private val entries = HashMap<String, Int>()

    /** 已读通知：key -> 标记已读时的计数。持久化，跨服务重连 / 进程重启有效 */
    private val readKeys = HashMap<String, Int>()

    /**
     * 用户句柄 → 用户序号。通知回调里每条通知都要算 key，而
     * `UserManager.getSerialNumberForUser` 是跨进程调用；收 20 条通知就查 20 次。
     * 同一用户的序号在进程生命周期内不会变，缓存起来即可。
     */
    private val userSerial = java.util.concurrent.ConcurrentHashMap<android.os.UserHandle, Long>()

    /** 专辑封面缓存：同一首歌平繁回调（播放/暂停/进度）时不再重复解码大图 */
    private var artKey: String = ""
    private var artCache: Bitmap? = null
    /** 上一次用的原图（未缩放）：通知重复 post 时是同一个实例，可直接判等复用 */
    /** 488：改弱引用——原图本来就被 MediaMetadata 持有，这里再强引用只为做「原图是否换了」的身份比较，白占几 MB */
    private var artRawRef = java.lang.ref.WeakReference<Bitmap>(null)
    private val artRaw: Bitmap? get() = artRawRef.get()
    /** 晚到封面的重试计数（按 artKey 归零，最多重试几次） */
    private var artRetryKey: String = ""
    private var artRetryCount: Int = 0
    /**
     * 连续多少次「活跃会话列表为空」。
     *
     * 部分 ROM（含 Titan 系列）在回到桌面的瞬间会把媒体通知收起，这时
     * getActiveSessions 会短暂返回空表；若一次就清空 nowPlaying，
     * 表现就是「一按 Home 胶囊就没了」。要连续空够几次才真正收起。
     */
    private var emptyMediaHits = 0
    /** 切歌后播放器的通知大图标常晚于元数据到达，延后再取一次封面 */
    private val artRefreshHandler = Handler(Looper.getMainLooper())
    private var artRefreshRunnable: Runnable? = null

    /**
     * 切歌后「追封面」的紧凑重试档（毫秒）。
     *
     * 播放器切歌时先给歌名，新封面（通知大图标）迟几百毫秒才到。原来只在收到媒体通知后
     * 固定等 400ms 再取一次，一次取不到就再等下一次通知 —— 实测从歌名变化到封面翻完
     * 要 860ms，肉眼就是「切歌慢半拍」。改成阶梯重试：拿到新图立刻停，
     * 拿不到就按 60/80/120/160/240/360 再试，整体压在 200ms 上下。
     */
    private val artLadderMs = longArrayOf(60L, 80L, 120L, 160L, 240L, 360L)
    private var artLadderIdx = 0
    /** 这一轮在追的封面 key，避免 handleMedia 递归时反复重开 */
    private var artLadderKey = ""
    /**
     * 开追时播放器给的原图（未缩放）。
     *
     * 不能用缩略图实例判断「新图到了」：切歌时播放器常把**上一首的大图标**再塞一次，
     * 我们重新缩放后就是一个新对象，看起来像拿到了新图，其实还是旧封面 ——
     * 于是追图提前收工，整首歌都顶着上一首的封面。只有原图换了才是真新图。
     */
    private var artLadderBase: Bitmap? = null
    private val artLadder = object : Runnable {
        override fun run() {
            val np = DuoState.nowPlaying
            if (np == null || np.artKey != artLadderKey) {
                artLadderIdx = 0
                return
            }
            if (artRaw != null && artRaw !== artLadderBase) {
                artLadderIdx = 0
                return
            }
            handleMedia(lastControllers, forceArt = true)
            if (artRaw != null && artRaw !== artLadderBase) {
                artLadderIdx = 0
                return
            }
            if (artLadderIdx < artLadderMs.size) {
                artRefreshHandler.postDelayed(this, artLadderMs[artLadderIdx++])
            } else {
                artLadderIdx = 0
            }
        }
    }

    /** 曲目换了：开始追新封面（同一首只追一轮） */
    private fun kickArtLadder(key: String) {
        if (key == artLadderKey && artLadderIdx > 0) return
        artLadderKey = key
        artLadderBase = artRaw
        artLadderIdx = 0
        artRefreshHandler.removeCallbacks(artLadder)
        artRefreshHandler.postDelayed(artLadder, artLadderMs[artLadderIdx++])
    }
    /**
     * 暂停后已经收起的会话。播放器（网易云 / YouTube Music 这类）退出界面后
     * 媒体会话还会常驻一段时间、状态是 PAUSED/STOPPED，如果只看「会话在不在」，
     * 灵动胶囊就会一直顶着一首没在播的歌。同一会话要重新开始播放才再次进岛。
     */
    private var pausedHiddenToken: Any? = null
    // 552：会话「内容最近变化」时间戳。选会话时优先最近更新的，
    // 避免大业健身这类常驻不发 state 的陈旧会话一直抢走胶囊（网易云在播却不显示）。
    private val sessionTouch = HashMap<Any, Long>()
    private val sessionMetaSeen = HashMap<Any, String>()
    /** 从「播放中」切到暂停时给几秒缓冲：切歌、短按暂停不闪一下 */
    private var pauseHideRunnable: Runnable? = null

    // ── 音乐胶囊：监听系统媒体会话 ──
    private var mediaSessionManager: MediaSessionManager? = null
    private var mediaRegistered = false
    private var lastControllers: List<MediaController> = emptyList()
    private var activeController: MediaController? = null
    private val mediaListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        lastControllers = list ?: emptyList()
        handleMedia(lastControllers)
    }
    private val controllerCb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = refreshCurrent()
        override fun onPlaybackStateChanged(state: PlaybackState?) = refreshCurrent()
    }

    override fun onCreate() {
        super.onCreate()
        DuoState.init(applicationContext)
        loadReadKeys()
    }

    override fun onListenerConnected() {
        instance = this
        resync()
        // 音乐胶囊：连上后开始监听系统媒体会话
        initMedia()
        refreshMedia()
        artRefreshHandler.removeCallbacks(mediaWatch)
        artRefreshHandler.postDelayed(mediaWatch, MEDIA_WATCH_MS)
        // 服务未绑定期间用户点开过的应用，连上之后补做「已读」
        val pending = pendingDismiss.toList()
        pendingDismiss.clear()
        pending.forEach { clearFor(it) }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        // 音乐胶囊：断开时清掉活跃会话监听，避免泄漏
        activeController?.unregisterCallback(controllerCb)
        activeController = null
        mediaSessionManager?.let {
            runCatching { it.removeOnActiveSessionsChangedListener(mediaListener) }
        }
        mediaRegistered = false
        artRefreshHandler.removeCallbacks(mediaWatch)
        cancelPauseHide()
        pausedHiddenToken = null
        DuoState.nowPlaying = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        // 音乐胶囊兜底：媒体播放类通知出现、但当前还没拿到活跃会话时，
        // 主动重拉一次（部分 ROM 的 onActiveSessionsChanged 收不到，仅靠回调会漏掉）
        if (n?.category == Notification.CATEGORY_TRANSPORT) {
            rememberLyricAction(sbn.packageName, n)
            rememberFavAction(sbn.packageName, n)
            val np = DuoState.nowPlaying
            if (np == null) {
                // 还没拿到会话：兜底重拉一次活跃会话（部分 ROM 收不到 onActiveSessionsChanged）
                refreshMedia()
            } else if (sbn.packageName == np.packageName && shouldRefreshArt(np)) {
                // 封面晚了才到：只重取封面，不再重拉活跃会话（那是跨进程调用）。
                // artIsStale 为假时（这首已经有封面了）完全不再排队 ——
                // 网易云播放中每秒刷一次通知，旧实现于是每秒 getActiveSessions + 缩图 + 整屏重组。
                artRefreshRunnable?.let { artRefreshHandler.removeCallbacks(it) }
                val forceRefresh = Runnable { handleMedia(lastControllers, forceArt = true) }
                artRefreshRunnable = forceRefresh
                artRefreshHandler.postDelayed(forceRefresh, 100L)
            }
        }
        val key = keyOf(sbn)
        if (!isCountable(sbn)) {
            // QQ 之类会为同一条消息额外发一条「只显示角标」的通知（channel 名带 badge，
            // importance 还是 HIGH，会再弹一次横幅）：直接替系统清掉，避免「收到两次、两个未读」。
            if (isBadgeChannel(sbn)) runCatching { cancelNotification(sbn.key) }
            // 普通通知变成常驻通知（例如开始播放音乐）：不再计入角标
            if (entries.remove(key) != null) publish()
            return
        }
        val count = countOf(sbn)
        val readAt = readKeys[key]
        if (readAt != null) {
            // 应用反复刷新同一条通知（切歌、进度更新、服务重连）不算新消息；
            // 只有 number 变大才认为来了新消息，重新显示角标。
            if (count <= readAt) return
            readKeys.remove(key)
            saveReadKeys()
        }
        if (entries[key] != count) {
            entries[key] = count
            publish()
        }
    }

    /**
     * 记下通知里那条「歌词」按钮。
     *
     * 网易云把歌词做成 MediaSession 的自定义 action，QQ 音乐没有，
     * 只在通知里放一条「显示 / 隐藏桌面歌词」（实测动作名：收藏、上一首、暂停、下一首、隐藏桌面歌词）。
     * 两种来源都能点，胶囊上那个按钮就不必按播放器区别对待。
     *
     * 只在通知里找、按包名对齐当前播放器：别的应用的通知里也可能出现「歌词」两个字。
     */
    private fun rememberLyricAction(pkg: String, n: Notification) {
        lyricNotifyCheckedPkg = pkg
        val act = n.actions?.firstOrNull {
            val t = it.title?.toString().orEmpty()
            t.contains("歌词") || t.contains("歌詞") || t.contains("lyric", true)
        }
        if (act == null) {
            if (pkg == lyricNotifyPkg) {
                lyricNotifyPkg = null
                lyricNotifyIntent = null
            }
            return
        }
        lyricNotifyPkg = pkg
        lyricNotifyIntent = act.actionIntent
    }

    /**
     * 记下通知里的「收藏」按钮（见 [favNotifyPkg] 的说明）。
     *
     * 顺带做一次状态回校：QQ 音乐收藏后会把按钮标题翻成「取消收藏」，
     * 只在用户刚点过（[favPendingUntil] 未过期）时才采信，避免把历史收藏记录误清掉。
     */
    private fun rememberFavAction(pkg: String, n: Notification) {
        favNotifyCheckedPkg = pkg
        val act = n.actions?.firstOrNull {
            val t = it.title?.toString().orEmpty()
            t.contains("收藏") || t.contains("喜欢") || t.contains("喜歡") ||
                t.contains("favorit", true) || t.contains("like", true)
        }
        if (act == null) {
            if (pkg == favNotifyPkg) {
                favNotifyPkg = null
                favNotifyIntent = null
                favNotifyTitle = null
            }
            return
        }
        favNotifyPkg = pkg
        favNotifyIntent = act.actionIntent
        val title = act.title?.toString().orEmpty()
        favNotifyTitle = title
        val now = SystemClock.elapsedRealtime()
        if (now < favPendingUntil) {
            val np = DuoState.nowPlaying
            if (np != null && np.packageName == pkg) {
                val favorited = title.contains("取消") || title.contains("已收藏") ||
                    title.contains("已喜欢") || title.startsWith("unfavorit", true) ||
                    title.startsWith("unlike", true)
                val key = favoriteKey(np)
                val before = DuoState.mediaFavorites[key] == true
                if (before != favorited) {
                    if (favorited) DuoState.mediaFavorites[key] = true
                    else DuoState.mediaFavorites.remove(key)
                    DuoState.save()
                }
                favPendingUntil = 0
            }
        }
    }

    private fun handleRemoved(sbn: StatusBarNotification) {
        val key = keyOf(sbn)
        val had = entries.remove(key) != null
        // 通知真的从通知栏消失了，已读标记也撤掉：下次再发就是一条新通知
        if (readKeys.remove(key) != null) saveReadKeys()
        if (had) publish()
    }

    // 不同系统版本 / ROM 回调的重载不一样，三个都兜住，且都不调 super 避免重复处理
    override fun onNotificationRemoved(sbn: StatusBarNotification) = handleRemoved(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification, ranking: RankingMap) = handleRemoved(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification, ranking: RankingMap, reason: Int) =
        handleRemoved(sbn)

    /** 和通知栏对齐一次（服务重连 / 桌面回到前台时调用），保留用户已读状态 */
    fun resync() {
        lastResyncAt = SystemClock.elapsedRealtime()
        entries.clear()
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val liveKeys = HashSet<String>(active.size)
        var readDirty = false
        active.forEach { sbn ->
            if (!isCountable(sbn)) {
                if (isBadgeChannel(sbn)) runCatching { cancelNotification(sbn.key) }
                return@forEach
            }
            val key = keyOf(sbn)
            val count = countOf(sbn)
            val readAt = readKeys[key]
            if (readAt != null) {
                if (count <= readAt) {
                    liveKeys.add(key)
                    return@forEach
                }
                readKeys.remove(key)
                readDirty = true
            }
            entries[key] = count
            liveKeys.add(key)
        }
        // 通知栏里已经不存在的已读记录无需保留（下次出现即视为新通知）
        if (readKeys.keys.retainAll(liveKeys)) readDirty = true
        if (readDirty) saveReadKeys()
        publish()
    }

    /** 清掉某个应用的全部角标（打开应用时调用） */
    fun clearFor(pkg: String) {
        val keys = entries.keys.filter { it.startsWith("$pkg|") }
        if (keys.isEmpty()) {
            DuoState.clearBadge(pkg)
            return
        }
        keys.forEach { k -> readKeys[k] = entries.remove(k) ?: 1 }
        saveReadKeys()
        publish()
    }

    /** 设置里「清除全部角标」：当前所有在计数的通知都标记为已读 */
    fun clearAll() {
        if (entries.isEmpty()) {
            DuoState.setNotifCounts(emptyMap())
            return
        }
        entries.forEach { (k, v) -> readKeys[k] = v }
        entries.clear()
        saveReadKeys()
        publish()
    }

    // ── 音乐胶囊：媒体会话处理 ──

    private fun initMedia() {
        if (mediaRegistered) return
        runCatching {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaSessionManager = msm
            msm.addOnActiveSessionsChangedListener(
                mediaListener,
                ComponentName(this, DuoNotificationListener::class.java),
                Handler(Looper.getMainLooper())
            )
            mediaRegistered = true
        }
    }

    /** 主动拉一次当前活跃会话（注册瞬间不一定会回调 onActiveSessionsChanged） */
    private fun refreshMedia(forceArt: Boolean = false) {
        val msm = mediaSessionManager ?: return
        runCatching {
            lastControllers = msm.getActiveSessions(
                ComponentName(this, DuoNotificationListener::class.java)
            )
            handleMedia(lastControllers, forceArt)
        }
    }

    private fun refreshCurrent() = handleMedia(lastControllers)

    /**
     * 只读查询：当前这个会话是不是又开始播了。
     *
     * **只读**，不碰 [DuoState.nowPlaying]，也不走 [handleMedia]。
     * 长按收起胶囊之后的快探测靠它判断「用户是不是恢复播放了」——
     * 走完整重算有副作用：暂停状态下 [handleMedia] 会按「暂停 8 秒收起」那条路
     * 把 nowPlaying 清空，压制就永远解不开了。
     *
     * 判据跟 [handleMedia] 里一致：能报 playbackState 的看 state，
     * 报不出来的（网易云这类）看系统里有没有音频真的在输出。
     */
    fun isResumedPlaying(): Boolean {
        val cur = activeController ?: return false
        val st = runCatching { cur.playbackState?.state }.getOrNull()
        return when (st) {
            PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_STOPPED,
            PlaybackState.STATE_NONE,
            PlaybackState.STATE_ERROR -> false
            null -> isMusicAudiblyPlaying()
            else -> true
        }
    }

    /**
     * 立刻重算一次媒体状态（外部调用）。
     *
     * 长按胶囊收起之后，网易云这类 App 恢复播放时**不发任何回调**，
     * 只能靠主动重算才发现「又开始播了」。这个入口就是给那用的。
     */
    fun refreshMediaNow() {
        val cur = activeController ?: return
        runCatching { handleMedia(listOf(cur)) }
    }

    /**
     * 这首还需不需要再取一次封面。
     *
     * - 还没有封面 / 缓存里放的是上一首：每首最多补 [ART_RETRY_LIMIT] 次；
     * - 已有封面：再补 [ART_RETRY_EXTRA] 次就够 —— 切歌瞬间播放器常先用上一首的大图标
     *   顶一下，晚到的高清封面得靠这几次补救。
     *
     * 总之每首都是「有限次」，不像旧实现那样播放器每刷一次通知就重取一次
     * （网易云播放中每秒刷通知 → 每秒 getActiveSessions + 缩图 + 整屏重组）。
     */
    private fun shouldRefreshArt(np: NowPlaying): Boolean {
        if (np.artKey != artRetryKey) { artRetryKey = np.artKey; artRetryCount = 0 }
        val stale = np.art == null || artKey != np.artKey
        val limit = if (stale) ART_RETRY_LIMIT else ART_RETRY_EXTRA
        if (artRetryCount >= limit) return false
        artRetryCount++
        return true
    }

    /** 仅在真正播放时展示胶囊；暂停 / 停止则清空。
     * 活跃判定放宽：除 STATE_PLAYING 外，BUFFERING / 快进快退 / 切歌等过渡态也算活跃；
     * 部分播放器（如网易云）在播放中上报的 state 不是标准的 PLAYING，或干脆为 null，
     * 这两种情况只要元数据里有曲名就当作正在播放，保证胶囊能稳定出现。 */
    private fun isActiveState(state: Int?): Boolean {
        if (state == null) return true
        return when (state) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_NEXT -> true
            else -> false
        }
    }

    /**
     * 胶囊的存活判定：**只要媒体会话还在就保留**，暂停不清空（长按可恢复播放）。
     * 会话从 activeSessions 里消失（播放器被杀 / 退出后台 / 系统回收）才清空。
     *
     * 选会话的优先级：正在播或处于过渡态 → 当前已选且仍有曲目 → 任意有曲目的会话。
     * `playing` 用来驱动胶囊的视觉状态（暂停时竖条变暗）。
     */
    private fun handleMedia(controllers: List<MediaController>, forceArt: Boolean = false) {
        fun hasMeta(c: MediaController) =
            c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.isNotBlank() == true

        fun isBusy(c: MediaController): Boolean {
            val s = c.playbackState?.state ?: return hasMeta(c)   // 报不出 state 的老播放器
            return isActiveState(s)
        }

        // 552：记录每个会话内容（歌名/艺人/播放态）最近一次变化时间
        val nowT = android.os.SystemClock.elapsedRealtime()
        controllers.forEach { c -> runCatching {
            val tk: Any = c.sessionToken ?: return@runCatching
            val key = c.metadata?.let {
                (it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "") + "|" +
                (it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            } + "|" + (c.playbackState?.state ?: -1)
            if (key != sessionMetaSeen[tk]) { sessionMetaSeen[tk] = key; sessionTouch[tk] = nowT }
        } }
        // 552：明确报「在播/过渡态」的会话优先；其次不报 state 但有曲目的（网易云类）；
        // 同级里选最近内容变化的，旧常驻会话不再压住真正在播的播放器。
        val explicit = controllers.filter { val st = it.playbackState?.state; st != null && isActiveState(st) }
        val implicit = controllers.filter { it.playbackState?.state == null && hasMeta(it) }
        val pool = (explicit + implicit).ifEmpty { controllers.filter { hasMeta(it) } }
        val chosen = pool.maxByOrNull { sessionTouch[it.sessionToken] ?: 0L }
            ?: controllers.firstOrNull { hasMeta(it) && it.sessionToken == activeController?.sessionToken }
            ?: controllers.firstOrNull { hasMeta(it) }

        if (chosen == null) {
            // 会话列表可能只是抖了一下：回桌面 / 锁屏 / 播放器短暂刷新时，
            // 系统给的活跃会话表会瞬时为空。旧会话还能报出「在播 / 有曲目」就继续用它，
            // 否则一次空表就把胶囊（和灵动岛）收掉，看起来就是「一按 Home 就消失」。
            val keep = activeController?.let { c ->
                runCatching {
                    val st = c.playbackState
                    if (st != null && (isActiveState(st.state) || hasMeta(c))) c else null
                }.getOrNull()
            }
            if (keep != null) {
                emptyMediaHits = 0
                // 用旧会话重新对齐一次元数据（歌名/封面/播放态），不改变会话对象
                handleMedia(listOf(keep), forceArt)
                return
            }
            // 连续空够 3 次才认定会话真的没了（含着上面的抖动兜底）
            if (++emptyMediaHits < 3) return
            emptyMediaHits = 0
            // 会话彻底消失（应用不在后台了）才收起胶囊
            activeController?.unregisterCallback(controllerCb)
            activeController = null
            DuoState.nowPlaying = null
            com.duolauncher.overlay.IslandTriggers.onNotificationStateChanged()
            return
        }
        emptyMediaHits = 0
        if (activeController == null || activeController?.sessionToken != chosen.sessionToken) {
            activeController?.unregisterCallback(controllerCb)
            activeController = chosen
            runCatching { chosen.registerCallback(controllerCb) }
        }
        val meta = chosen.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val pkg = chosen.packageName ?: ""
        val act: PendingIntent? = chosen.sessionActivity
        val state = chosen.playbackState?.state
        val playing = when (state) {
            PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_STOPPED,
            PlaybackState.STATE_NONE,
            PlaybackState.STATE_ERROR -> false
            // 网易云这类会话根本不报 playbackState（state=null），元数据却一直在。
            // 以前把「未知」当成「在播」，退出播放器后胶囊就一直顶着一首没在播的歌。
            // 这种情况改问系统：当前有没有音频真的在输出。
            null -> isMusicAudiblyPlaying()
            else -> true
        }
        // 会话还在、但根本没在播：不进岛。
        // 网易云 / YouTube Music 这类退出界面后媒体会话会常驻好一阵（状态 PAUSED / STOPPED），
        // 光看「会话在不在」就会一直顶着一首没在播的歌。从「播放中」刚暂停时给 8 秒缓冲
        // （切歌、短按暂停不闪），之后收起；同一会话要重新播放才再进岛。
        if (!playing) {
            val token = chosen.sessionToken
            if (pausedHiddenToken == token) {
                hideMusic()
                return
            }
            val showing = DuoState.nowPlaying?.packageName == pkg
            if (!showing) {
                pausedHiddenToken = token
                hideMusic()
                return
            }
            schedulePauseHide(token)
        } else {
            pausedHiddenToken = null
            cancelPauseHide()
        }
        // 封面身份必须包含专辑和封面 URI：同一首歌在不同专辑里封面不同；
        // 很多播放器先给歌名、封面 URI 晚一拍才到，旧逻辑只比歌名就把后到的封面挡掉了。
        val newArtKey = listOf(
            title, artist, album,
            meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI) ?: "",
            meta?.getString(MediaMetadata.METADATA_KEY_ART_URI) ?: ""
        ).joinToString("|")
        // 播放器常常每秒刷新好几次 playbackState / 通知（进度），歌与播放状态都没变、
        // 封面也还是同一张时，**任何情况下**都不要再新建 NowPlaying ——
        // 那会让整个主屏（胶囊 + 频谱 + 状态栏避让）每秒钟重组一次。
        // 旧实现只要 forceArt（等晚到封面）为真就无条件重建，网易云播放中每秒刷通知，
        // 于是每秒白掉一次整屏重组 + 一次 320px 缩图。
        val cur = DuoState.nowPlaying
        // 曲目换了：立刻开始阶梯追封面，别等播放器下一次发通知
        if (cur != null && cur.artKey != newArtKey) kickArtLadder(newArtKey)
        val metaSame = cur != null && cur.title == title && cur.artist == artist &&
            cur.packageName == pkg && cur.playing == playing &&
            cur.sessionActivity == act && cur.artKey == newArtKey
        if (metaSame && cur?.art != null && !forceArt) return
        val art: Bitmap? = artFor(meta, pkg, newArtKey, forceArt) ?: cur?.art
        if (metaSame && art === cur?.art) return
        DuoState.nowPlaying = NowPlaying(title, artist, art, pkg, act, playing, newArtKey)
        com.duolauncher.overlay.IslandTriggers.onNotificationStateChanged()
    }

    /**
     * 系统层面是否真有音乐在输出。
     *
     * 不能只看 `AudioManager.isMusicActive`：部分 ROM 把「已暂停」也算 active，
     * 网易云这类又根本不发 playbackState 回调。这里直接查系统的播放配置，
     * 只有 usage=MEDIA 且 playerState=STARTED 才算真的在播。
     */
    private fun isMusicAudiblyPlaying(): Boolean = runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.activePlaybackConfigurations.any { c ->
            c.audioAttributes.usage == AudioAttributes.USAGE_MEDIA && playerStarted(c)
        }
    }.getOrDefault(false)

    /**
     * `AudioPlaybackConfiguration.getPlayerState()` 在部分 SDK 里没进公开 API，
     * 直接反射拿；PLAYER_STATE_STARTED 的稳定值就是 2（IDLE=1 / PAUSED=3 / STOPPED=4）。
     *
     * 反射 Method 只找一次：每 3 秒的看门狗里反复 `getMethod` 是纯浪费
     * （getMethod 要遍历方法表并做字符串比较，还抛异常）。
     */
    private fun playerStarted(c: AudioPlaybackConfiguration): Boolean {
        val m = playerStateMethod ?: runCatching {
            c.javaClass.getMethod("getPlayerState").also { playerStateMethod = it }
        }.getOrNull() ?: return false
        return runCatching { (m.invoke(c) as Int) == 2 }.getOrDefault(false)
    }

    /** 缓存下来的 getPlayerState 反射句柄（找不到就一直是 null） */
    private var playerStateMethod: java.lang.reflect.Method? = null

    /**
     * 看门狗：有些播放器（网易云）报不出 playbackState、暂停时也不发任何回调，
     * 靠事件驱动永远发现不了「已经停了」。每隔几秒对一次系统音频状态，
     * 停了就交给 [handleMedia] 走「暂停 → 收起」那条路。
     *
     * 间隔从 3 秒放宽到 10 秒：这个看门狗只兜底「播放器完全不报状态」的情况，
     * 慢一点没关系（胶囊本来就是「停了才消失」，早半分钟晚半分钟无感），
     * 但跨进程查询音频配置的代价是实打实的。
     */
    private val mediaWatch = object : Runnable {
        override fun run() {
            val ctrl = activeController
            if (ctrl != null) {
                val st = runCatching { ctrl.playbackState?.state }.getOrNull()
                // 只处理「报不出状态」的会话；能报状态的靠系统回调就够了
                if (st == null) {
                    val sysPlaying = isMusicAudiblyPlaying()
                    // 系统里真的在响（恢复播放），或岛上正挂着音乐（需要收掉）时才重新判定
                    if (sysPlaying || DuoState.nowPlaying != null) handleMedia(listOf(ctrl))
                }
            }
            artRefreshHandler.postDelayed(this, MEDIA_WATCH_MS)
        }
    }

    /** 暂停缓冲到点，或已经被判定「没在播」时，把音乐内容从岛上收掉 */
    private fun hideMusic() {
        cancelPauseHide()
        if (DuoState.nowPlaying != null) {
            DuoState.nowPlaying = null
            com.duolauncher.overlay.IslandTriggers.onNotificationStateChanged()
        }
    }

    /** 从头播到暂停时给 8 秒缓冲，避免切歌 / 短按暂停闪一下 */
    private fun schedulePauseHide(token: Any) {
        if (pauseHideRunnable != null) return
        val r = Runnable {
            pauseHideRunnable = null
            val np = DuoState.nowPlaying
            if (np != null && !np.playing) {
                pausedHiddenToken = token
                hideMusic()
            }
        }
        pauseHideRunnable = r
        artRefreshHandler.postDelayed(r, PAUSE_HIDE_MS)
    }

    private fun cancelPauseHide() {
        pauseHideRunnable?.let { artRefreshHandler.removeCallbacks(it) }
        pauseHideRunnable = null
    }

    /**
     * 专辑封面：降采样到 320px 以内，按「歌名|歌手|专辑|封面URI」缓存。
     *
     * 取图顺序：① 会话里的 bitmap（ALBUM_ART / ART）；② 通知大图标（多数播放器都有）；
     * ③ content:// 的封面 URI。原来只走 ①，网易云等把封面放通知大图标 / URI 里时
     * 就一直空着；再加上「封面晚到被 early-return 挡住」，表现为切歌不换图。
     */
    private fun artFor(meta: MediaMetadata?, pkg: String, key: String, force: Boolean = false): Bitmap? {
        if (!force && key.isNotBlank() && key == artKey) return artCache
        // 通知大图标常比元数据晚到，优先用会话给出的封面 URI（明确指向当前曲目），
        // 再退回通知大图标，避免把上一首的图缓存成这一首的。
        val raw = runCatching {
            meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        }.getOrNull()
            ?: uriArt(
                meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                    ?: meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            )
            ?: notificationArt(pkg)
            ?: return null
        // 强制刷新时通知大图标可能还是同一张 Bitmap 实例（只是通知被重新 post 了一次）：
        // 直接复用缓存，别再缩一遍图、更别让上层因此重建 NowPlaying
        if (raw === artRaw && key == artKey) return artCache
        val out = downscale(raw)
        artKey = key
        artRawRef = java.lang.ref.WeakReference(raw)
        artCache = out
        return out
    }

    /** 媒体通知的大图标：系统里最稳定的封面来源，尤其网易云 / QQ 音乐 */
    private fun notificationArt(pkg: String): Bitmap? {
        if (pkg.isBlank()) return null
        return runCatching {
            activeNotifications.firstOrNull { sbn ->
                sbn.packageName == pkg &&
                    (sbn.notification.category == Notification.CATEGORY_TRANSPORT ||
                        sbn.notification.extras?.containsKey("android.media.metadata.TITLE") == true)
            }?.notification?.extras?.let { b ->
                @Suppress("DEPRECATION")
                b.get(Notification.EXTRA_LARGE_ICON) as? Bitmap
                    ?: (b.get(Notification.EXTRA_LARGE_ICON) as? android.graphics.drawable.Icon)
                        ?.loadDrawable(this)?.let { (it as? android.graphics.drawable.BitmapDrawable)?.bitmap }
            }
        }.getOrNull()
    }

    /** content:// 封面 URI：只在本地读，不发起网络请求 */
    private fun uriArt(uriString: String?): Bitmap? {
        if (uriString.isNullOrBlank()) return null
        return runCatching {
            val uri = Uri.parse(uriString)
            if (uri.scheme != "content") return@runCatching null
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    private fun downscale(raw: Bitmap): Bitmap {
        val maxEdge = maxOf(raw.width, raw.height)
        return if (maxEdge > 320) runCatching {
            val s = 320f / maxEdge
            Bitmap.createScaledBitmap(
                raw,
                (raw.width * s).toInt().coerceAtLeast(1),
                (raw.height * s).toInt().coerceAtLeast(1),
                true
            )
        }.getOrDefault(raw) else raw
    }

    private fun publish() {
        val agg = HashMap<String, Int>()
        entries.forEach { (k, v) ->
            val pkg = k.substringBefore('|')
            agg[pkg] = (agg[pkg] ?: 0) + v
        }
        DuoState.setNotifCounts(agg)
        // 灵动岛的通知计数 / 媒体状态都从这里刷新
        com.duolauncher.overlay.IslandTriggers.onNotificationStateChanged()
    }

    /** 是否算「未读消息」。常驻 / 前台服务 / 媒体控制类通知不产生角标 */
    private fun isCountable(sbn: StatusBarNotification): Boolean {
        val pkg = sbn.packageName ?: return false
        // 本应用与系统框架的常驻通知（USB、前台服务提示、静默分组）不算应用未读
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return false
        val n = sbn.notification ?: return false
        val sticky = FLAG_ONGOING or FLAG_NO_CLEAR or FLAG_GROUP_SUMMARY or FLAG_FOREGROUND_SERVICE
        if (n.flags and sticky != 0) return false
        // 「只为显示角标」而发的通知不计入未读（QQ 的 CHANNEL_ID_SHOW_BADGE 等）
        if (isBadgeChannel(sbn)) return false
        return when (n.category) {
            Notification.CATEGORY_TRANSPORT,   // 媒体播放控制
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_STATUS,
            Notification.CATEGORY_SYSTEM -> false
            else -> true
        }
    }

    /** 是否「只为显示角标」而发的通知：channel id 带 badge（QQ 的 CHANNEL_ID_SHOW_BADGE） */
    private fun isBadgeChannel(sbn: StatusBarNotification): Boolean {
        val id = runCatching { sbn.notification?.channelId }.getOrNull() ?: return false
        return id.contains("badge", ignoreCase = true)
    }

    /**
     * 通知所属应用对应的 AppInfo.id：主用户是纯包名，克隆空间是 `包名@用户序号`。
     * 两个微信包名相同，不区分用户的话角标会串在一起。
     */
    private fun appKeyOf(sbn: StatusBarNotification): String {
        val pkg = sbn.packageName ?: return ""
        val serial = runCatching {
            val uh = sbn.user ?: return@runCatching -1L
            if (uh == Process.myUserHandle()) return@runCatching -1L
            // 按 UserHandle 缓存：序列号在进程生命周期内不会变，而通知回调是每条都走一遍
            userSerial.getOrPut(uh) {
                val um = getSystemService(Context.USER_SERVICE) as? UserManager
                um?.getSerialNumberForUser(uh) ?: -1L
            }
        }.getOrDefault(-1L)
        return if (serial > 0) "$pkg@$serial" else pkg
    }

    private fun keyOf(sbn: StatusBarNotification) = "${appKeyOf(sbn)}|${sbn.id}|${sbn.tag ?: ""}"

    private fun countOf(sbn: StatusBarNotification): Int {
        val n: Notification = sbn.notification ?: return 1
        // 等价于 Notification.EXTRA_NUMBER（该类里没有公开常量，直接用字面量）
        val num = runCatching { n.extras?.getInt("android.number", 0) ?: 0 }.getOrDefault(0)
        return if (num > 0) num else 1
    }

    private fun loadReadKeys() {
        readKeys.clear()
        runCatching {
            getSharedPreferences(PREF_READ, MODE_PRIVATE)
                .getStringSet(KEY_READ, emptySet())
                .orEmpty()
                .forEach { s ->
                    val i = s.lastIndexOf('#')
                    if (i > 0) {
                        s.substring(i + 1).toIntOrNull()?.let { readKeys[s.substring(0, i)] = it }
                    }
                }
        }
    }

    private fun saveReadKeys() {
        runCatching {
            getSharedPreferences(PREF_READ, MODE_PRIVATE).edit()
                .putStringSet(KEY_READ, readKeys.map { "${it.key}#${it.value}" }.toSet())
                .apply()
        }
    }

    companion object {
        /** 从播放切到暂停后，音乐内容在岛上多留多久再收起 */
        private const val PAUSE_HIDE_MS = 8_000L
        /** 系统音频状态轮询间隔 */
        private const val MEDIA_WATCH_MS = 10_000L
        /** 还没有封面时，同一首最多补几次 */
        private const val ART_RETRY_LIMIT = 4
        /** 已有封面后，再补几次（等晚到的高清图） */
        private const val ART_RETRY_EXTRA = 2
        /** 点过收藏后，等多长时间用通知按钮的新标题回校本机收藏状态 */
        private const val FAV_SYNC_WINDOW_MS = 4_000L
        private const val PREF_READ = "duo_badge_read_v1"
        private const val KEY_READ = "readKeys"

        // 位值直接写，避开部分 API 里被 @hide 的 Notification 常量
        private const val FLAG_ONGOING = 0x8              // 1 << 3  FLAG_ONGOING_EVENT
        private const val FLAG_NO_CLEAR = 0x20            // 1 << 5
        private const val FLAG_GROUP_SUMMARY = 0x200      // 1 << 9
        private const val FLAG_FOREGROUND_SERVICE = 0x400000 // 1 << 22

        @Volatile
        var instance: DuoNotificationListener? = null
            private set

        /**
         * 立刻重算一次媒体状态（静态入口）。
         *
         * 长按胶囊收起之后，网易云这类 App 恢复播放时**不发任何回调**，
         * 只能靠主动重算才发现「又开始播了」。这个入口就是给那用的。
         */
        fun refreshNow() {
            instance?.refreshMediaNow()
        }

        /**
         * 只读查询：当前这个会话是不是又开始播了（静态入口）。
         *
         * **只读**，不碰 `DuoState.nowPlaying`，也不走完整的媒体重算。
         * 长按收起胶囊之后的快探测靠它判断「用户是不是恢复播放了」——
         * 走完整重算有副作用：暂停状态下会把 nowPlaying 清空，压制就永远解不开了。
         */
        fun isResumedPlaying(): Boolean = instance?.isResumedPlaying() == true

        /** 服务没连上时用户点开过的应用，等绑定后补清角标 */
        private val pendingDismiss = Collections.synchronizedSet(LinkedHashSet<String>())

        /** 最近一次全量对齐通知栏的时刻 */
        @Volatile private var lastResyncAt = 0L

        /** 是否已在系统里授予「通知使用权」 */
        fun hasAccess(ctx: Context): Boolean {
            val flat = runCatching {
                Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            }.getOrNull() ?: return false
            return flat.split(':').any {
                ComponentName.unflattenFromString(it)?.packageName == ctx.packageName
            }
        }

        /** 跳转系统「通知使用权」设置页 */
        fun openSettings(ctx: Context) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        /** 已授权但服务没被绑定（常见于刚授权 / 进程被回收）时，主动请求重连 */
        fun ensureBound(ctx: Context) {
            val cur = instance
            if (cur != null) {
                // 服务连上时 onListenerConnected 已对齐过，之后通知变化都由
                // onNotificationPosted / Removed 实时维护。频繁按 Home 回桌面没必要
                // 每次都跨进程遍历整条通知栏，短时间内的重复 resync 合并掉。
                if (SystemClock.elapsedRealtime() - lastResyncAt >= 2_000L) cur.resync()
                return
            }
            if (!hasAccess(ctx)) return
            runCatching {
                requestRebind(ComponentName(ctx, DuoNotificationListener::class.java))
            }
        }

        /**
         * 回到桌面时对齐一次媒体会话。
         *
         * 切换前后台是媒体通知 / 活跃会话最容易「闪一下」的时刻：
         * 这里主动重拉一遍，配合 [handleMedia] 里的抖动兜底，胶囊不会因为一次空表就消失。
         */
        fun refreshFromHome() {
            val cur = instance ?: return
            if (!cur.mediaRegistered) return
            runCatching { cur.refreshMedia() }
        }

        /** 打开应用后清角标：内部计数和对外状态一起清，否则下条通知会把旧数字带回来 */
        fun dismiss(pkg: String) {
            val cur = instance
            if (cur != null) cur.clearFor(pkg)
            else {
                DuoState.clearBadge(pkg)
                pendingDismiss.add(pkg)
            }
        }

        /** 设置里一键清除所有角标 */
        fun dismissAll() {
            val cur = instance
            if (cur != null) cur.clearAll()
            else DuoState.setNotifCounts(emptyMap())
        }

        /** 音乐胶囊：暂停 / 继续当前播放（暂停后胶囊仍保留，再长按恢复） */
        fun togglePlayPause() {
            val c = instance?.activeController ?: return
            val np = DuoState.nowPlaying
            val playing = np?.playing ?: (c.playbackState?.state == PlaybackState.STATE_PLAYING)
            runCatching {
                if (playing) c.transportControls.pause() else c.transportControls.play()
            }
            // 乐观更新：回调慢 / 不回调的播放器也能立刻看到状态翻转，胶囊不会闪没
            if (np != null) DuoState.nowPlaying = np.copy(playing = !playing)
        }

        /** 展开面板用：播放快照。返回 null 表示会话已不在 */
        fun snapshot(): com.duolauncher.data.PlaybackSnapshot? {
            val c = instance?.activeController ?: return null
            val st = c.playbackState ?: return null
            return com.duolauncher.data.PlaybackSnapshot(
                state = st.state,
                position = st.position,
                duration = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
                speed = st.playbackSpeed,
                // getLastUpdateTime() 是隐藏 API，这里以读取时刻为基准，误差 < 1 帧
                lastUpdate = android.os.SystemClock.elapsedRealtime()
            )
        }

        /** 进度是否可拖：播放器声明了 ACTION_SEEK_TO 且时长已知 */
        fun canSeek(): Boolean {
            val c = instance?.activeController ?: return false
            val st = c.playbackState ?: return false
            return st.actions and PlaybackState.ACTION_SEEK_TO != 0L
        }

        fun skipNext() {
            runCatching { instance?.activeController?.transportControls?.skipToNext() }
        }

        fun skipPrevious() {
            runCatching { instance?.activeController?.transportControls?.skipToPrevious() }
        }

        /**
         * 暂停当前播放（长按胶囊时用）。
         *
         * **只暂停**，什么都不多做：不停播、不撤通知、不杀进程。
         *
         * 之前长按走的是「彻底关闭那个 App」，但平台根本不给第三方这个能力——
         * 放歌 App 挂着媒体前台服务，`killBackgroundProcesses` 对它无效，
         * 撤通知也只是「请求」App 自己撤，网易云压根不理。
         * 折腾一圈下来 App 还活着，倒把胶囊弄没了。现在长按只做能做成的事：
         * 暂停 + 收起胶囊；用户想彻底关掉那个 App，自己从通知中心或多任务里关。
         *
         * @param pkg 正在播歌的 App 包名（只用于日志）
         */
        fun pausePlayback(pkg: String? = null) {
            val c = instance?.activeController
            if (c != null) {
                runCatching { c.transportControls.pause() }
            } else {
                // 没有控制器 = 这次暂停根本没发出去。
                // 这时**不要**改本地播放态：本地说「已暂停」而实际还在响，
                // 用户会觉得胶囊骗人。等真有控制器时再翻。
                android.util.Log.i("IslandDbg", "没有可用的播放控制，暂停未能生效 $pkg")
                return
            }
            // 本地状态先翻过来，胶囊不必等系统回调
            DuoState.nowPlaying?.let { DuoState.nowPlaying = it.copy(playing = false) }
        }

        fun seekTo(ms: Long) {
            runCatching { instance?.activeController?.transportControls?.seekTo(ms) }
        }

        /**
         * 在「正在显示的通知」里找一个动作按钮。
         *
         * 通话通知（com.android.dialer，channel=phone_ongoing_call）自带「挂断」动作，
         * 录音应用的通知也可能带「暂停 / 结束」。直接复用这些 PendingIntent 最省事：
         * 不用申请任何权限，动作由原应用自己执行，兼容性也比各家私有 Intent 好。
         *
         * @param pkg 限定通知来源包名；null 表示在所有通知里找
         * @param keywords 动作标题里要包含的关键词（不区分大小写）
         * @return 动作标题 + 执行回调；找不到返回 null
         */
        fun notificationAction(pkg: String?, vararg keywords: String): Pair<String, () -> Unit>? {
            val svc = instance ?: return null
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            for (sbn in list) {
                if (pkg != null && sbn.packageName != pkg) continue
                val acts = runCatching { sbn.notification?.actions }.getOrNull() ?: continue
                for (a in acts) {
                    val title = runCatching { a.title?.toString()?.trim() }.getOrNull().orEmpty()
                    if (title.isEmpty()) continue
                    if (keywords.none { title.contains(it, ignoreCase = true) }) continue
                    val pi = runCatching { a.actionIntent }.getOrNull() ?: continue
                    return title to { runCatching { pi.send() } }
                }
            }
            return null
        }

        /**
         * 请求把某个 App 的媒体通知从通知中心收走（调试用）。
         *
         * ⚠️ 这条路只能「**请求**」目标 App 自己取消（`cancelNotification` 发的是
         * `ACTION_NOTIFICATION_CANCELED`，App 理不理随它）。实测网易云压根不理，
         * 通知纹丝不动；`cancelNotifications(pkg[])` 走的是同一条路，同样无效；
         * `snooze` 要 App 自己设了 `setTimeoutAfter` 才用得上。
         * → 所以**不能指望靠它关掉进程**，它只是个「有的播放器会配合」的加分项。
         *
         * @return 发出请求的条数（不是实际撤掉的条数）
         */
        fun dismissMediaNotification(pkg: String): Int {
            val svc = instance ?: return 0
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            var n = 0
            for (sbn in list) {
                if (sbn.packageName != pkg) continue
                val notif = sbn.notification ?: continue
                if (notif.category != android.app.Notification.CATEGORY_TRANSPORT) continue
                val ok = runCatching { svc.cancelNotification(pkg, sbn.tag, sbn.id) }.isSuccess
                if (ok) n++
            }
            return n
        }

        /**
         * 某个 App 的媒体通知还在不在。
         *
         * 拿它当「这个 App 是不是还在后台活着」的判据：通知在，说明它还活着
         * （播放器在播放时一定会挂一条媒体通知，停了播放也不一定撤）。
         */
        fun hasMediaNotification(pkg: String): Boolean {
            val svc = instance ?: return false
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            return list.any { sbn ->
                sbn.packageName == pkg &&
                    sbn.notification?.category == android.app.Notification.CATEGORY_TRANSPORT
            }
        }

        /**
         * 取通知里的第 n 个操作按钮。
         *
         * 录音通知的按钮是纯图标、没有文字（只有 ⏸ 和 ■ 两个图形），
         * 按标题匹配不到，只能按顺序取：录音通知里第一个是暂停、第二个是停止。
         */
        fun notificationActionAt(pkg: String, index: Int): (() -> Unit)? {
            val svc = instance ?: return null
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            for (sbn in list) {
                if (sbn.packageName != pkg) continue
                val acts = runCatching { sbn.notification?.actions }.getOrNull() ?: continue
                val a = acts.getOrNull(index) ?: continue
                val pi = runCatching { a.actionIntent }.getOrNull() ?: continue
                return { runCatching { pi.send() } }
            }
            return null
        }

        /** 拿到某个包正在显示的「打开应用」通知动作（录音机界面入口等） */        fun notificationContentIntent(pkg: String): android.app.PendingIntent? {
            val svc = instance ?: return null
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            for (sbn in list) {
                if (sbn.packageName != pkg) continue
                val pi = runCatching { sbn.notification?.contentIntent }.getOrNull() ?: continue
                return pi
            }
            return null
        }

        /** 拿到某个包当前正在显示的那条通知（取通知自定义视图里的按钮用） */
        fun activeNotificationOf(pkg: String): StatusBarNotification? {
            val svc = instance ?: return null
            val list = runCatching { svc.activeNotifications }.getOrNull().orEmpty()
            return list.firstOrNull { it.packageName == pkg }
        }

        /** 收藏曲目的稳定 key（跨会话重连仍认得同一首） */
        fun favoriteKey(np: com.duolauncher.data.NowPlaying): String =
            "${np.packageName}|${np.title}|${np.artist}"

        /**
         * 收藏 / 取消收藏。
         * 媒体会话没有统一标准，按能力从强到弱试三条路：
         * 1. 播放器自带 like / 收藏 自定义 action（网易云两条都有）；
         * 2. setRating 心形评分 —— 只在播放器声明支持心形时才发（QQ 音乐是 RATING_NONE，
         *    发过去没人理，旧实现就卡在这里，表现为「点了没反应」）；
         * 3. 播放控制通知里的「收藏」按钮（QQ 音乐把收藏只放在通知里）。
         * 本机状态立即翻转，不依赖播放器回传。
         */
        fun toggleFavorite(ctx: Context): Boolean {
            val np = DuoState.nowPlaying ?: return false
            val key = favoriteKey(np)
            val cur = DuoState.mediaFavorites[key].orDefaultFalse()
            // 通知里的按钮标题比本地记录权威（本地可能是上次点亮的）。
            // 只有「取消收藏 / 已收藏」这种明确表示已在库里的标题才采信，
            // 一个笼统的「收藏」不代表真的没收藏，仍按本地状态翻转。
            val next = if (favNotifySaysFavorited() == true) false else !cur
            DuoState.mediaFavorites[key] = next
            DuoState.save()
            val c = instance?.activeController
            var sent = false
            if (c != null) {
                val actions = runCatching { c.playbackState?.customActions }.getOrNull().orEmpty()
                // 网易云同时给了 like（红心）和 收藏（加歌单），用户说的是「收藏」，优先后者
                val action = actions.firstOrNull { it.name.contains("收藏", true) }
                    ?: actions.firstOrNull {
                        it.name.toString().equals("like", ignoreCase = true) ||
                            it.name.toString().contains("favorite", ignoreCase = true)
                    }
                if (action != null) {
                    sent = runCatching {
                        c.transportControls.sendCustomAction(action, action.extras)
                        true
                    }.getOrDefault(false)
                }
                if (!sent && runCatching { c.ratingType }.getOrDefault(Rating.RATING_NONE) ==
                    Rating.RATING_HEART
                ) {
                    sent = runCatching {
                        c.transportControls.setRating(
                            Rating.newHeartRating(next)
                        )
                        true
                    }.getOrDefault(false)
                }
            }
            if (!sent) {
                val pi = notifyFavIntent()
                if (pi != null) {
                    // 先记下这次点击再发：通知回调可能紧跟其后到，晚设会漏掉回校
                    instance?.favPendingUntil = SystemClock.elapsedRealtime() + FAV_SYNC_WINDOW_MS
                    sent = runCatching { pi.send(); true }.getOrDefault(false)
                }
            }
            toast(ctx, if (next) R.string.np_favorited else R.string.np_unfavorited)
            return sent
        }

        /** 当前播放器的通知里有没有「收藏」按钮，且标题已经明确表示已在库里 */
        private fun favNotifySaysFavorited(): Boolean? {
            val inst = instance ?: return null
            val pkg = DuoState.nowPlaying?.packageName ?: return null
            ensureFavAction(inst, pkg)
            if (inst.favNotifyPkg != pkg) return null
            val t = inst.favNotifyTitle.orEmpty()
            if (t.isEmpty()) return null
            val fav = t.contains("取消") || t.contains("已收藏") || t.contains("已喜欢") ||
                t.startsWith("unfavorit", true) || t.startsWith("unlike", true)
            return fav
        }

        /** 当前播放器通知里的「收藏」按钮，包名对不上就不用 */
        private fun notifyFavIntent(): PendingIntent? {
            val inst = instance ?: return null
            val pkg = DuoState.nowPlaying?.packageName ?: return null
            ensureFavAction(inst, pkg)
            return if (inst.favNotifyPkg == pkg) inst.favNotifyIntent else null
        }

        /**
         * 每个包只主动回查一次通知：服务重连 / 覆盖安装后，已经在播的那条通知
         * 不会再回调一次，不补这一次就永远拿不到收藏按钮。
         */
        private fun ensureFavAction(inst: DuoNotificationListener, pkg: String) {
            if (inst.favNotifyCheckedPkg == pkg) return
            inst.favNotifyCheckedPkg = pkg
            val sbn = runCatching {
                inst.activeNotifications?.firstOrNull {
                    it.packageName == pkg && it.notification.category == Notification.CATEGORY_TRANSPORT
                }
            }.getOrNull()
            if (sbn != null) inst.rememberFavAction(pkg, sbn.notification)
        }

        /** 当前播放器是否提供歌词入口：MediaSession 自定义 action，或通知里的「歌词」按钮 */
        fun hasLyricAction(): Boolean = lyricAction() != null || notifyLyricIntent() != null

        /**
         * 打开播放器自带的歌词页。
         * 国内播放器普遍不把歌词文本放进 MediaMetadata，只能通过它暴露的
         * lyric / 歌词 自定义 action 跳到 App 内部歌词界面。
         */
        fun openLyrics(ctx: Context): Boolean {
            // 优先走 MediaSession 的自定义 action（网易云这条最稳），没有再退回通知里的按钮（QQ 音乐）
            val action = lyricAction()
            val c = instance?.activeController
            if (action != null && c != null) {
                val sent = runCatching {
                    c.transportControls.sendCustomAction(action, action.extras)
                    true
                }.getOrDefault(false)
                if (sent) return true
            }
            val pi = notifyLyricIntent()
            val sent = pi != null && runCatching { pi.send(); true }.getOrDefault(false)
            if (!sent) toast(ctx, R.string.np_lyric_unavailable)
            return sent
        }

        /** 当前播放器的通知里有「歌词」按钮时取出来，包名对不上就不用 */
        private fun notifyLyricIntent(): PendingIntent? {
            val inst = instance ?: return null
            val pkg = DuoState.nowPlaying?.packageName ?: return null
            if (inst.lyricNotifyCheckedPkg != pkg) {
                // 服务重连 / 覆盖安装后，已经在播的那条通知不会再发一次回调，
                // 这里主动翻一遍当前通知；每个包只翻一次，之后靠后面的通知回调更新。
                inst.lyricNotifyCheckedPkg = pkg
                val sbn = runCatching {
                    inst.activeNotifications?.firstOrNull {
                        it.packageName == pkg && it.notification.category == Notification.CATEGORY_TRANSPORT
                    }
                }.getOrNull()
                if (sbn != null) inst.rememberLyricAction(pkg, sbn.notification)
            }
            return if (inst.lyricNotifyPkg == pkg) inst.lyricNotifyIntent else null
        }

        private fun lyricAction(): PlaybackState.CustomAction? {
            val actions = instance?.activeController?.playbackState?.customActions ?: return null
            fun isLyric(a: PlaybackState.CustomAction): Boolean {
                val n = a.name?.toString().orEmpty()
                return n.equals("lyric", true) || n.contains("lyric", true) || n.contains("歌词")
            }
            return actions.firstOrNull(::isLyric)
        }

        /** 当前可用音频输出设备（只列系统外放 / 有线 / 蓝牙 / USB，不含虚拟路由） */
        fun outputDevices(ctx: Context): List<AudioDeviceInfo> {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyList()
            return runCatching {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { d ->
                    when (d.type) {
                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                        AudioDeviceInfo.TYPE_WIRED_HEADSET,
                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        AudioDeviceInfo.TYPE_BLE_HEADSET,
                        AudioDeviceInfo.TYPE_USB_HEADSET,
                        AudioDeviceInfo.TYPE_USB_DEVICE,
                        AudioDeviceInfo.TYPE_HDMI,
                        AudioDeviceInfo.TYPE_DOCK -> true
                        else -> false
                    }
                }.distinctBy { it.type }
            }.getOrDefault(emptyList())
        }

        /** 当前实际出声的是不是扬声器：扬声器用灰色默认输出图标，其它设备高亮。 */
        fun activeOutputIsSpeaker(ctx: Context): Boolean {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
            // audioDeviceInfo 是 API 31+（34 stub 里旧 getAudioDevice 已移除）；
            // 低版本降级为「接了外接输出就算非扬声器」，用已有的 outputDevices 判断
            if (android.os.Build.VERSION.SDK_INT < 31) {
                return outputDevices(ctx).all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            }
            return runCatching {
                val active = am.activePlaybackConfigurations
                    .mapNotNull { it.audioDeviceInfo }
                    .filter { !it.isSource }
                active.isEmpty() || active.all { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            }.getOrDefault(true)
        }

        /**
         * 切换输出到指定设备。
         * Android 12+ 的 MediaRouter2 只允许媒体会话持有者切系统路由，桌面启动器
         * 不是网易云的会话持有者，直接 selectRoute 会被系统拒；所以这里统一拉起
         * 媒体通知的输出切换器（stateful 的系统入口），由用户在系统面板里点选。
         */
        fun openOutputSwitcher(ctx: Context): Boolean =
            com.duolauncher.util.SystemPanel.openNotifications(ctx)

        private fun toast(ctx: Context, resId: Int) {
            runCatching {
                android.widget.Toast.makeText(ctx, resId, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        private fun Boolean?.orDefaultFalse(): Boolean = this == true

        /**
         * 音乐胶囊：点击打开对应播放器。
         * 顺序改为「先拉主界面、再回落 sessionActivity」——原来先发 PendingIntent，
         * 部分播放器的 PendingIntent 已失效却不会抛异常，runCatching 静默吞掉后直接 return，
         * 结果点了没反应。
         */
        fun openMediaApp(ctx: Context) {
            val np = DuoState.nowPlaying
            val pkg = np?.packageName
            if (!pkg.isNullOrBlank()) {
                val launched = runCatching {
                    val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
                    if (intent == null) {
                        false
                    } else {
                        intent.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        )
                        // 桌面本身常驻前台：先把自己收起，避免播放器被压在新任务下面
                        ctx.startActivity(intent)
                        true
                    }
                }.getOrDefault(false)
                if (launched) return
            }
            val act = np?.sessionActivity
            if (act != null) {
                val ok = runCatching { act.send(ctx, 0, null); true }.getOrDefault(false)
                if (ok) return
            }
            runCatching {
                android.widget.Toast.makeText(
                    ctx, R.string.open_media_failed, android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
