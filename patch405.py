#!/usr/bin/env python3
# 405: 菜单优化 —— 模块环境状态头 + 桌面组分卡 + 改名/说明澄清
import sys

BASE = '/Users/d3ja7u/Movies/DuoLauncher/repo/'

def load(p):
    with open(BASE + p, encoding='utf-8') as f:
        return f.read()

def save(p, s):
    with open(BASE + p, 'w', encoding='utf-8') as f:
        f.write(s)

def rep(s, old, new, path, n=1):
    if s.count(old) != n:
        sys.exit(f'MISMATCH x{s.count(old)} (want {n}) in {path}:\n{old[:120]!r}')
    return s.replace(old, new, n)

# ---------- 1. strings zh ----------
p = 'app/src/main/res/values-zh/strings.xml'
z = load(p)
z = rep(z, '<string name="status_style">状态栏样式</string>',
           '<string name="status_style">桌面状态栏样式</string>', p)
z = rep(z, '<string name="status_style_desc">Duo 状态（三合一徽标）或 iOS 原始状态整行状态栏</string>',
           '<string name="status_style_desc">桌面自绘状态栏的样式：Duo 状态（三合一徽标）或 iOS 原始整行</string>', p)
z = rep(z, '<string name="status_mark_desc">在蜂窝信号左侧显示一个 Logo，内置多款图标，支持自定义图片</string>',
           '<string name="status_mark_desc">在蜂窝信号左侧显示一个 Logo，桌面与应用内状态栏同时生效（应用内需模块），内置多款图标，支持自定义图片</string>\n'
           '    <string name="desk_sec_layout">布局与样式</string>\n'
           '    <string name="desk_sec_content">内容与Logo</string>\n'
           '    <string name="desk_sec_tweak">微调</string>\n'
           '    <string name="desk_sec_diag">权限与状态</string>\n'
           '    <string name="duo_module_env">模块环境</string>\n'
           '    <string name="mod_env_not_installed">未安装 · 需要 Root + LSPosed（KernelSU）</string>\n'
           '    <string name="mod_env_no_root">已安装 · 未检测到 Root，模块无法生效</string>\n'
           '    <string name="mod_env_ready">已安装 · Root 正常</string>', p)
save(p, z)
print('zh strings ok')

# ---------- 2. strings en ----------
p = 'app/src/main/res/values/strings.xml'
e = load(p)
e = rep(e, '<string name="status_style">Status bar style</string>',
           '<string name="status_style">Desktop status bar style</string>', p)
e = rep(e, '<string name="status_style_desc">Duo status (arc badge) or iOS original full-width bar</string>',
           '<string name="status_style_desc">Style of the home-screen-drawn bar: Duo status (arc badge) or iOS original row</string>', p)
e = rep(e, '<string name="status_mark_desc">Show a logo left of the cellular signal (built-in icons or a custom image)</string>',
           '<string name="status_mark_desc">Show a logo left of the cellular signal on both desktop and in-app bars (in-app requires module); built-in icons or custom image</string>\n'
           '    <string name="desk_sec_layout">Layout &amp; Style</string>\n'
           '    <string name="desk_sec_content">Content &amp; Logo</string>\n'
           '    <string name="desk_sec_tweak">Fine-tuning</string>\n'
           '    <string name="desk_sec_diag">Permissions &amp; Status</string>\n'
           '    <string name="duo_module_env">Module Environment</string>\n'
           '    <string name="mod_env_not_installed">Not installed · Requires Root + LSPosed (KernelSU)</string>\n'
           '    <string name="mod_env_no_root">Installed · Root not detected, module inactive</string>\n'
           '    <string name="mod_env_ready">Installed · Root OK</string>', p)
save(p, e)
print('en strings ok')

# ---------- 3. DuoStatusModule.rootAvailable public ----------
p = 'app/src/main/java/com/duolauncher/util/DuoStatusModule.kt'
m = load(p)
m = rep(m, 'private fun rootAvailable(): Boolean', 'fun rootAvailable(): Boolean', p)
save(p, m)
print('module ok')

# ---------- 4. SettingsScreen ----------
p = 'app/src/main/java/com/duolauncher/ui/SettingsScreen.kt'
s = load(p)

# E2: 模块组状态头 + 组合时一次性探测
s = rep(s, '''                        SettingRow(Lang.s(R.string.duo_module),''',
'''                        // 405：模块环境状态头（Root/LSPosed 依赖明示）+ 组合时一次性探测
                        val moduleRootOk = remember { mutableStateOf<Boolean?>(null) }
                        val envHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
                        DisposableEffect(Unit) {
                            Thread {
                                val r = com.duolauncher.util.DuoStatusModule.rootAvailable()
                                val inst = com.duolauncher.util.DuoStatusModule.isInstalled(modCtx)
                                val out = com.duolauncher.util.DuoStatusModule.isOutdated(modCtx)
                                envHandler.post {
                                    moduleRootOk.value = r
                                    moduleInstalled.value = inst
                                    moduleOutdated.value = out
                                }
                            }.start()
                            onDispose { }
                        }
                        SettingRow(Lang.s(R.string.duo_module_env),
                            when {
                                !moduleInstalled.value -> Lang.s(R.string.mod_env_not_installed)
                                moduleRootOk.value == false -> Lang.s(R.string.mod_env_no_root)
                                else -> Lang.s(R.string.mod_env_ready) + " · v" +
                                    com.duolauncher.util.DuoStatusModule.installedVersionCode(modCtx)
                            }, dark)
                        SettingRow(Lang.s(R.string.duo_module),''', p)

# E3: 桌面组头 -> 实时预览卡 + 布局与样式子卡
s = rep(s, '''                // 379：桌面状态栏一组，与应用内（模块）设置分开
                SectionTitle(Lang.s(R.string.sec_desk_bar), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {''',
'''                // 379：桌面状态栏一组，与应用内（模块）设置分开；405：拆为实时预览 + 四个子卡
                SectionTitle(Lang.s(R.string.sec_desk_bar), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        val st = rememberDuoStatus(DuoState.status24h).value
                        val simInfo = if (st.simLevels.size >= 2)
                            " · " + Lang.s(R.string.status_dual_sim, st.simLevels[0], st.simLevels[1]) else ""
                        val netInfo = if (st.wifi) "" else " · " + st.netLabel
                        SettingRow(
                            Lang.s(R.string.live_status),
                            "${st.time} · " + when {
                                st.wifi -> Lang.s(R.string.status_wifi, st.level)
                                st.cellular -> Lang.s(R.string.status_cellular, st.level)
                                else -> Lang.s(R.string.status_no_network)
                            } + simInfo + netInfo + Lang.s(R.string.status_battery, st.battery) + if (st.charging) " " + Lang.s(R.string.charging) else "",
                            dark,
                            divider = false
                        )
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_layout), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {''', p)

# E5a: 通知镜像暂移走（稍后放到 Logo 之后）；Logo 注释更新
s = rep(s, '''                        // 383：桌面栏镜像系统通知提醒图标（需要模块；iOS 风格在时间左侧，Duo 风格在时间上方）
                        SettingToggle(Lang.s(R.string.desk_notifs), Lang.s(R.string.desk_notifs_desc),
                            DuoState.deskNotifs, dark) { DuoState.deskNotifs = it; DuoState.save() }
                        // 400：信号左侧图标（Iconify 内置 33 款 + 自定义图片）''',
'''                        // 400：状态栏 Logo（405：桌面与应用内同时生效；应用内需模块）''', p)

# E4: 位置行移入布局卡（时间行之前）+ 布局卡收尾 + 内容与Logo 子卡开始
s = rep(s, '''                        SettingToggle(Lang.s(R.string.status_show_time), Lang.s(R.string.status_show_time_desc),
                            DuoState.showStatusTime, dark) { DuoState.showStatusTime = it; DuoState.save() }''',
'''                        SettingRow(Lang.s(R.string.sidebar_position), if (DuoState.statusRight) Lang.s(R.string.status_pos_right) else Lang.s(R.string.status_pos_left), dark,
                            trailing = {
                                Row {
                                    listOf(true to Lang.s(R.string.right_short), false to Lang.s(R.string.left_short)).forEach { (v, label) ->
                                        val on = DuoState.statusRight == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { DuoState.statusRight = v; DuoState.save() }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        SettingToggle(Lang.s(R.string.status_show_time), Lang.s(R.string.status_show_time_desc),
                            DuoState.showStatusTime, dark, divider = false) { DuoState.showStatusTime = it; DuoState.save() }
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_content), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {''', p)

# E5b: Logo 之后补回通知镜像；24h/电量收尾内容与Logo卡；微调 + 权限与状态子卡
s = rep(s, '''                        SettingRow(Lang.s(R.string.sidebar_position), if (DuoState.statusRight) Lang.s(R.string.status_pos_right) else Lang.s(R.string.status_pos_left), dark,
                            trailing = {
                                Row {
                                    listOf(true to Lang.s(R.string.right_short), false to Lang.s(R.string.left_short)).forEach { (v, label) ->
                                        val on = DuoState.statusRight == v
                                        Text(
                                            label,
                                            fontSize = 13.sp,
                                            color = if (on) Color.White else glassTextColor(dark),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (on) glassBlue else glassTextColor(dark).copy(alpha = 0.10f))
                                                .clickable { DuoState.statusRight = v; DuoState.save() }
                                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                    }
                                }
                            })
                        SettingToggle(Lang.s(R.string.status_24h), Lang.s(R.string.status_24h_desc), DuoState.status24h, dark) {
                            DuoState.status24h = it; DuoState.save()
                        }
                        SettingToggle(
                            Lang.s(R.string.status_battery_number),
                            Lang.s(R.string.status_battery_number_desc),
                            DuoState.showBatteryNumber, dark
                        ) { DuoState.showBatteryNumber = it; DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.status_top_padding), "${DuoState.statusTop} dp", DuoState.statusTop.toFloat(),
                            8f..140f, dark) { DuoState.statusTop = it.toInt(); DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.status_scale), "${"%.1f".format(DuoState.statusScale)}×", DuoState.statusScale,
                            0.7f..1.6f, dark) { DuoState.statusScale = it; DuoState.save() }''',
'''                        // 383：桌面栏镜像系统通知提醒图标（405：放到 Logo 之后；镜像走通知使用权，不依赖模块）
                        SettingToggle(Lang.s(R.string.desk_notifs), Lang.s(R.string.desk_notifs_desc),
                            DuoState.deskNotifs, dark) { DuoState.deskNotifs = it; DuoState.save() }
                        SettingToggle(Lang.s(R.string.status_24h), Lang.s(R.string.status_24h_desc), DuoState.status24h, dark) {
                            DuoState.status24h = it; DuoState.save()
                        }
                        SettingToggle(
                            Lang.s(R.string.status_battery_number),
                            Lang.s(R.string.status_battery_number_desc),
                            DuoState.showBatteryNumber, dark,
                            divider = false
                        ) { DuoState.showBatteryNumber = it; DuoState.save() }
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_tweak), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingSliderRow(Lang.s(R.string.status_top_padding), "${DuoState.statusTop} dp", DuoState.statusTop.toFloat(),
                            8f..140f, dark) { DuoState.statusTop = it.toInt(); DuoState.save() }
                        SettingSliderRow(Lang.s(R.string.status_scale), "${"%.1f".format(DuoState.statusScale)}×", DuoState.statusScale,
                            0.7f..1.6f, dark) { DuoState.statusScale = it; DuoState.save() }
                    }
                }
                SectionTitle(Lang.s(R.string.desk_sec_diag), dark)
                SettingsCard(Modifier.fillMaxWidth().wrapContentHeight(), radius = 24.dp, level = 0.9f, dark = dark) {
                    Column(Modifier.padding(vertical = 6.dp)) {''', p)

# E6: 权限卡收尾（电话权限为最后一行），删除尾部旧实时状态行
s = rep(s, '''                        // 双卡信号依赖“电话”权限，首次激活拒绝过的用户可在此重新打开
                        val openPhonePerm = { openPhonePermissionSettings(ctx) }
                        SettingRow(
                            Lang.s(R.string.status_phone_permission),
                            Lang.s(R.string.status_phone_permission_desc),
                            dark,
                            trailing = {
                                Text(
                                    if (phoneGranted) Lang.s(R.string.status_phone_granted)
                                    else Lang.s(R.string.status_phone_open),
                                    fontSize = 13.sp,
                                    color = if (phoneGranted) glassTextColor(dark) else Color.White,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (phoneGranted) glassTextColor(dark).copy(alpha = 0.10f)
                                            else glassBlue
                                        )
                                        .clickable(enabled = !phoneGranted) { openPhonePerm() }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            },
                            onClick = if (phoneGranted) null else openPhonePerm
                        )
                        val st = rememberDuoStatus(DuoState.status24h).value
                        val simInfo = if (st.simLevels.size >= 2)
                            " · " + Lang.s(R.string.status_dual_sim, st.simLevels[0], st.simLevels[1]) else ""
                        // 非 WiFi 时把探测到的制式也带上，方便确认 5GA / 5GUW 等
                        val netInfo = if (st.wifi) "" else " · " + st.netLabel
                        SettingRow(
                            Lang.s(R.string.live_status),
                            "${st.time} · " + when {
                                st.wifi -> Lang.s(R.string.status_wifi, st.level)
                                st.cellular -> Lang.s(R.string.status_cellular, st.level)
                                else -> Lang.s(R.string.status_no_network)
                            } + simInfo + netInfo + Lang.s(R.string.status_battery, st.battery) + if (st.charging) " " + Lang.s(R.string.charging) else "",
                            dark,
                            divider = false
                        )
                    }
                }''',
'''                        // 双卡信号依赖“电话”权限，首次激活拒绝过的用户可在此重新打开
                        val openPhonePerm = { openPhonePermissionSettings(ctx) }
                        SettingRow(
                            Lang.s(R.string.status_phone_permission),
                            Lang.s(R.string.status_phone_permission_desc),
                            dark,
                            trailing = {
                                Text(
                                    if (phoneGranted) Lang.s(R.string.status_phone_granted)
                                    else Lang.s(R.string.status_phone_open),
                                    fontSize = 13.sp,
                                    color = if (phoneGranted) glassTextColor(dark) else Color.White,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (phoneGranted) glassTextColor(dark).copy(alpha = 0.10f)
                                            else glassBlue
                                        )
                                        .clickable(enabled = !phoneGranted) { openPhonePerm() }
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            },
                            onClick = if (phoneGranted) null else openPhonePerm,
                            divider = false
                        )
                    }
                }''', p)

save(p, s)
print('settings ok')
print('ALL DONE')
