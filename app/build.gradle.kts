plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI 上由工作流把仓库 Secrets 里的 keystore 还原到某个路径，再用 DUO_KEYSTORE 指向它；
// 这样 CI 打出的包与本地 ./gradlew assembleDebug 的包同签名，可以直接覆盖安装。
// 本地构建时这个环境变量为空，签名行为与原来完全一致。
val ciKeystore: File? = System.getenv("DUO_KEYSTORE")?.let { File(it) }?.takeIf { it.exists() }

android {
    namespace = "com.duolauncher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.duolauncher"
        // 2026-12-07：minSdk 曾 28 → 31（代码裸调 Transliterator(29)/overrideNetworkType(30)/
        // audioDeviceInfo(31)，低版本会崩）。当晚用户反馈仍有 Android 11 以下设备在用，
        // 31 → 28 恢复兼容：三处高版本 API 全部加版本守卫 + 回退（低版本降级为
        // 拼音首字母搜索失效 / 5G 细分标识没有 / 播放设备感知走旧接口），无崩溃风险。测试包 356。
        minSdk = 28
        targetSdk = 34
        // 版本号铁律（2026-11-30 齐老师明确）：
        //   正式版没发布前，versionName 一律沿用线上正式版，只递增 versionCode。
        //   原因一：统计上报的 app 字段取 versionName，用未发布的号会把看板版本分布弄乱；
        //   原因二：更新检查只比版本名，测试包顶着待发布的号，线上真发布时反而收不到更新提示。
        //   正式发布那天才把 versionName 改成新版本号，并让 versionCode 继续高于所有测试包。
        // 2026-12-01：v1.8.0 正式发布，versionCode 289（高于所有测试包）。
        // 2026-12-02：权限引导测试包 290；封面切换动画测试包 291；封面左右翻转测试包 292-296。
        // 2026-12-02：v1.8.1 正式发布，versionCode 315（高于所有已发出的测试包）。
        // 2026-12-07：权限恢复 + 胶囊配色解耦 + minSdk 31 测试包 316。
        // 2026-12-07：DuoState 改在 Application.onCreate 读盘（服务单独拉起进程时胶囊拿默认主题的回归）测试包 317。
        // 2026-12-07：胶囊透明度回到底色一层（View.alpha 会把展开卡内容一起 fade），悬浮窗挡系统强制深色 测试包 318。
        // 2026-12-07：恢复展开卡底色最低 86% 不透明的原设计下限（318 误改成跟滑块同步）测试包 319。
        // 2026-12-07：「侧边栏」更名「程序坞」（Dock），位置选项新增底部横向程序坞 测试包 320。
        // 2026-12-07：底部程序坞改为整条左右到边 + 图标按宽度自动收敛（320 的 340dp 居中卡会切图标）测试包 321。
        // 2026-12-07：程序坞默认观感校准为用户实机值（图标 1.0×、间距 0dp），默认位置仍是右侧 测试包 322。
        // 2026-12-07：左/右纵向通道间距加 15dp 下限（同设置值竖排显挤，实机 15dp 刚好），底部坞不受影响 测试包 323。
        // 2026-12-07：纵向通道间距改为「设置值 + 15dp 基线」（323 的 max 下限有 0-15 死区，滑杆动了没反应）测试包 324。
        // 2026-12-07：删「顶部额外留白」滑杆；侧栏高度上限 430dp 放开到整屏-24dp（应用多时继续往下显示）；
        //   中途的「靠底」对齐改动已回滚，靠下居中保持原语义 测试包 326。
        // 2026-12-07：底部坞图标尺寸与纵向统一（取消按屏宽收敛，同设置同大小，不够宽横滚）测试包 327。
        // 2026-12-07：程序坞默认图标比例 1.0→0.8（全屏幕居中时不与状态块重叠）测试包 328。
        // 2026-12-07：底部坞卡片宽度随内容收拢（应用少时不再两边大片留白）测试包 329。
        // 2026-12-07：参考 macOS Dock 增加「运行中小点」：本次打开过的应用图标下显示小点，设置可关 测试包 330。
        // 2026-12-07：小点改叠画不占位（图标不再被顶高），加大到 6dp 并靠下 测试包 331。
        // 2026-12-07：移除运行中小点功能（会话态感知不到应用退出，指示不准）测试包 332。
        // 2026-12-07：外观新增「玻璃图标」开关（磨砂玻璃片 + 单色白 glyph，iOS 透明图标风格）测试包 333。
        // 2026-12-07：玻璃图标改磨砂降饱和方案（alpha 提取在白底图标上是白块）；移除深色玻璃开关、固定深色 测试包 334。
        // 2026-12-07：玻璃 glyph 改亮度掩膜提取（中位数底色+极性判定+smoothstep），清晰度对齐 iOS；
        //   App 资源库大图标/文件夹簇/列表行接统一渲染入口 测试包 335。
        // 2026-12-07：玻璃 glyph 居中修复（fillMaxSize(0.78) 未 align 被贴到左上角）测试包 336。
        // 2026-12-07：glyph 更墨水屏：纯白不透明 + 掩膜阈值放宽（图标元素更完整）测试包 337。
        // 2026-12-07：主屏/拖拽预览/程序坞 AppIconCell 补传 dark（默认 false 让玻璃底走白色基，发白）测试包 338。
        // 2026-12-07：设置页改 iOS 不透明风（实心卡片/灰小节标题/圆钮顶栏）+ 分区调整（通知使用权归音乐胶囊、透明图标与图标包归外观）+ 玻璃图标改名透明图标效果 测试包 339。
        // 2026-12-07：外观组说明同步新分区（通知使用权已归音乐胶囊）测试包 340。
        // 2026-12-07：设置不透明卡片圆角 12dp→16dp，贴近 iOS 参考图弧度 测试包 341。
        // 2026-12-07：长按图标/长按桌面菜单改 iOS 上下文菜单风（窗口模糊+低透磨砂大圆角、无标题、宽行、删除红）测试包 342。
        // 2026-12-07：坞条目长按菜单同改 iOS 风；无跨窗口模糊时自糊壁纸做磨砂底 测试包 343。
        // 2026-12-07：菜单背景不再整屏模糊，仅轻微压暗；模糊收敛到菜单卡片内（壁纸对齐糊化）测试包 344。
        // 2026-12-07：卡片磨砂改为按卡片尺寸裁切糊化（修掉溢出亮块）；对话框窗口全屏+去系统 dim 测试包 345。
        // 2026-12-07：窗口全屏后菜单卡收回 62% 宽居中，恢复 iOS 窄卡比例 测试包 346。
        // 2026-12-07：菜单弹窗窗口同步主窗口的隐藏状态栏，修掉长按时系统状态栏重现 测试包 347。
        // 2026-12-07：去掉菜单背景那层加黑遮罩，壁纸完全原样，只留卡片磨砂 测试包 348。
        // 2026-12-07：长按菜单由独立 Dialog 窗口改为同窗口覆盖层，修掉首帧先偏右再跳中间的二次布局 测试包 349。
        // 2026-12-07：覆盖层加 zIndex(50)，修掉 HomePage 内菜单被后合成的壁纸层盖住 测试包 350。
        // 2026-12-07：两个菜单覆盖层移回根 Box 末尾（函数级多根节点会被 pager 排到资源库页旁边） 测试包 351。
        // 2026-12-07：修正 351 误插进 folderMenu lambda 的问题，覆盖层真正落进根 Box 末尾 测试包 352。
        // 2026-12-07：桌面/最近常用长按菜单精简：添加到程序坞、调整应用分类、隐藏应用仅资源库保留 测试包 354。
        // 2026-12-07：清掉 QQ 等「只显示角标」的重复通知（channel 带 badge），修一条消息收到两次/两个未读 测试包 355。
        // 2026-12-07：用户指定下一版本号为 1.8.2，versionName 自此进入 1.8.2 周期（测试包号继续从 356 递增）。
        // 2026-12-08：修复悬浮状态栏进程冷启动不挂载（DuoApp 启动补 sync）。测试包 361。
        // 2026-12-08：icon_blacklist 在 Unihertz/AGUI 触发空心手机占位图标 vendor bug，
        //   启动器在该厂商自动跳过写入（只清残留）；开关说明同步更新。测试包 367。
        // 2026-12-14：iOS 风格多任务后台（堆叠卡片）——上滑呼出、切回/清除/锁定、右上角状态栏+内存。测试包 455。
        // 2026-12-14：打赏二维码换成新版宣传图（含 DÉJÀ VU 赞赏码），描述文案改为「欢迎打赏，多少随意，没有也一样免费使用」。测试包 456。
        // 2026-12-15：状态栏设置分区标题标注「需要 Root / 免 Root」，应用内状态栏分区增加「目前仅在 Titan 2 Elite 测试可用」说明。测试包 462。
        // 2026-12-15：应用内状态栏测试说明扩展到 Titan 2（官方 Android 16 实测模块 424-427 通过）。测试包 463。
        // 2026-12-15：464 内置模块更新到 428（含官方 A16 系列修复 + iOS 无挖孔 logo 出屏修复）。
        // 2026-12-15：465 性能/功耗——内置包版本 memoize 免每次回桌面 2.5MB 落盘；充电改插拔广播+15min 兜底；删 notif 30s 轮询；删 StatusOverlayService 死代码。
        // 2026-12-16：466 新手引导功能卡片文案：「自绘状态栏」改「个性化状态栏」。
        // 2026-12-16：467 设置主页重构——分组收进底部四个分类 tab（外观/状态栏/交互/系统），底部换成液态玻璃 tab 条；
        //   搜索跨分类平铺、点结果跳对应 tab；记住上次选中的 tab。
        // 2026-12-16：468 设置 tab 细化——状态栏/系统 tab 内容直接平铺；系统 tab 只露高频项，
        //   其余收进子页；打赏进系统 tab 帮助卡，不再每页重复。
        // 2026-12-18：489 全局程序坞（免Root）；490 = iter15 新增越南语/土耳其语全量翻译；
        //   iter16 滑出面板贴边（仅桌面坞同侧时避让其内侧）；iter17 触控条防烧屏（每 10min/亮屏微移 ±8dp）。
        // 2026-12-18：491 = iter18 滑出面板恒贴屏幕边（同侧桌面坞也不再避让，展开时 scrim 会盖住）。
        // 2026-12-18：492 = iter19 仅桌面同侧有坞时恢复避让（scrim 透明盖不住桌面坞），应用内保持恒贴边。
        // 2026-12-18：493 = 启动器图标换锤子拟物风（皮革底+胡桃木双抽屉柜+黄铜拉手，整幅前景图）。
        // 2026-12-18：494 = 图标改冷调玻璃拟物（深炭底+烟灰玻璃双抽屉柜），与液态玻璃主题同族。
        // 2026-12-18：495 = 图标定稿 iOS 简约矢量：深炭底+白色开口环&三点（Duo 环形状态栏抽象），弃位图前景；496 撤 monochrome 防 ColorOS 主题图标灰 tint。
        // 2026-12-18：497 = 图标凸显桌面双标志：上三合一环形状态（开口环+点弧）+ 下侧边栏坞（竖胶囊+三应用点）。
        // 2026-12-18：498 = 环状态修正：开口朝下排信号点、环心补 WiFi 标志（对齐桌面三合一状态环真容）。
        // 2026-12-18：499 = 整组元素移右侧，R角正方形玻璃面板包裹（桌面右栏缩影），左侧留暗底。
        // 2026-12-18：500 = 环加大加粗显圈、环心WiFi缩小留白；侧边栏坞点改长条圈（竖胶囊描边）包裹。
        // 2026-12-18：501 = 参考图视觉重做：青绿渐变底+倾斜桌面平面(承载环状态)+白色侧边栏卡片(notch+坞点)，大色块扁平高对比。
        // 2026-12-18：502 = 单屏隐喻：白屏一块，屏内右栏=环状态在上+灰绿侧边栏条在下（不照搬参考图双屏）。
        // 2026-12-18：503 = 顶级美工重制+透明玻璃：径向光感底、垫层玻璃片、主玻璃屏(透白+边缘高光+斜面镜光)、亮色环状态与玻璃侧边栏条。
        // 2026-12-18：504 = 玻璃屏放大至安全圆极限(46x60 R14)，右栏随框右移；垫层片因安全圆挤不出偏移移除。
        // 2026-12-18：505 = 参考图2：整块图标=桌面本体（深蓝→暖琥珀玻璃渐变+冷暖光+镜光），右上环状态+右侧玻璃坞条五磨砂彩块。
        // 2026-12-18：506 = 用户选定参考图3：靛蓝→紫→冰青玻璃底+左上/右下边缘高光弧，环状态与玻璃坞条彩块沿用。
        // 2026-12-18：507 = 实机效果优化：底压暗、光晕收紧提亮、环/坞条/彩块加对比加投影、高光弧加粗。
        // 2026-12-18：508 = 用户新参考图4：蓝紫→青绿全屏底+左侧磨砂应用矩阵+右上三合一环+右玻璃坞条五彩块。
        // 2026-12-18：509 = 按参考图4真实比例放大：4x4大磨砂矩阵+右上大环带光晕+宽坞条大彩块（R角mask满幅）。
        // 2026-12-18：510 = 509越mask被裁，收回安全区：矩阵x20-60.5、环(68,26)、坞条x74-88/y38-92。
        // 2026-12-18：511 = 直接用用户选定成品图：内容预缩至66dp安全区+边缘延伸补边，背景层bitmap、前景透明占位。
        // 2026-12-18：512 = 实测可见窗口≈84dp(12-96)，成品图改按84dp预缩（511按66dp偏小）。
        // 2026-12-18：513 = 84dp过冲被裁，收敛到78dp(15-93)预缩。
        // 2026-12-18：514 = 边角仍被圆角mask裁，内容收到70dp（78dp窗内留角余量）。
        // 2026-12-18：515 = 6x画布(648/inner420)留大尺寸余量 + 轻度unsharp(radius2/percent55)补偿小尺寸锐度。
        // 2026-12-18：516 = 全局坞在设置全屏页不再避让桌面坞（设置页盖住桌面坞，面板恒贴边）。
        // 2026-12-19：v2.0 正式发布，versionName 切为 2.0（市场版本号），versionCode 继续递增。
        // 2026-12-19：533 = 更新弹窗说明去掉 16 行/700 字硬截断（说明区本就可滚动）；插拔电充电真值补延时复读+BATTERY_CHANGED 兜底。
        // 2026-12-19：按用户指示测试包/替换包不升版本：全屏收触控条修复（铺满即轮询复判、与胶囊同节奏即收）留在 533，验证通过后直接替换 2.0 release 附件。
        // 2026-12-20：2.0.1 热修发布（535-556）：状态栏/锁屏/日期全链路、胶囊会话选择、字母键默认、小组件、网格档位。
        versionCode = 534
        versionName = "2.0.1"
    }

    signingConfigs {
        if (ciKeystore != null) {
            create("ci") {
                storeFile = ciKeystore
                storePassword = System.getenv("DUO_KEYSTORE_PASS") ?: "android"
                keyAlias = System.getenv("DUO_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("DUO_KEY_PASS") ?: "android"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            if (ciKeystore != null) signingConfig = signingConfigs.getByName("ci")
        }
        release {
            // 商店 / F-Droid 类仓库分发的必须是 release 构建：
            //   1) debuggable=false（debug 包会被标 ApplicationDebuggable）
            //   2) 开启 R8 与资源缩减，把体积从 52 MB 降到 30 MB 以下（IzzyOnDroid 硬上限）
            //   3) 不打进仅 debug 变体才有的 compose-ui-tooling
            // 签名仍沿用原来的 debug.keystore，保证老用户可以直接覆盖安装。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig =
                if (ciKeystore != null) signingConfigs.getByName("ci")
                else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    // 不往 APK 签名块里写 Google 公钥签名的 DEPENDENCY_INFO_BLOCK，
    // F-Droid / IzzyOnDroid 的扫描器会把这个无法验证的 BLOB 标为问题。
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
