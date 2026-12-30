# OriginLiveFix

OriginOS 7 实况通知白名单解锁 —— 最小 LSPosed 模块。

它做两件紧密相关的小事：让国产版 OriginOS 7 的 Android 16 实况通知（Live Updates / Promoted Ongoing）
白名单判定对第三方应用放行，使 **[Bugaoshan](https://github.com/The-Brotherhood-of-SCU/Bugaoshan)**
这类已经按原生规范发出实况通知、但不在 vivo 白名单里的应用，能够走原生通道上原子岛；
同时只在 `com.vivo.assistant` 中 Hook 白名单读取方法，把已安装的 Bugaoshan release/debug
包名补进「设置 → 原子通知 → 应用提醒」列表，让用户可以从系统页面进入「显示实时活动」开关。
若 release 与 debug 同时安装，列表会出现两条同名「不高山上」入口，这是预期现象。

> 不包含 UI、设置页、联网、普通通知上岛、媒体/歌词解锁等功能；无 `POST_PROMOTED_NOTIFICATIONS`
> 权限或未发出 promoted ongoing 通知的应用不会因此上岛。

## 原理

设备侧（`PD2436_A_17.2.13.20.W10`，Android 17）反编译确认：

- system_server 的 `NotificationManagerService.fixNotificationWithChannel()` / `isPromotable(record)`
  会额外要求 `VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList(pkg)`；
- SystemUI 插件的 `SuperXUtils.shouldLiveUpdateConvertToIsland()` 会要求
  `LiveUpdateWhitelistHelper.isInWhitelist(pkg)` 且 `isPromotedOngoing()`；
- 这两处白名单来自云端 `liveupdate-policy` / 内置的 6 个兜底包，Bugaoshan 不在其中。

模块 Hook：

| 进程 / 作用域 | 目标 |
|---|---|
| `system`（system_server） | `com.android.server.notification.VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList(String)` |
| `com.vivo.systemuiplugin`（主进程与 `:island`）、`com.android.systemui` | `com.vivo.systemuiplugin.common.whitelist.LiveUpdateWhitelistHelper.isInWhitelist(String)`，失败时回退 `VivoSuperXNotificationPolicy.isInLiveUpdateWhitelist(String)` |
| `com.vivo.systemuiplugin` / 设置进程 | `com.vivo.systemui.statusbar.notification.settings.utils.VIvoNotificationSettingUtils.isInLiveUpdateWhitelist(String)`（让「显示实时活动」开关可用） |
| `com.vivo.assistant` | `com.vivo.cardplugin.obfuscated.us2.a()`（`LiveUpdateWhitelistReader`）：只在返回的白名单集合中追加 Bugaoshan release/debug 包名，让「设置 → 原子通知 → 应用提醒」显示已安装的 Bugaoshan 入口；不修改系统设置、不注入其他应用 |
| SystemUI 插件 | 兜底：`SuperXUtils.shouldLiveUpdateConvertToIsland`、`SuperXTemplateUtils.isLiveNotification`（部分版本直接读白名单缓存） |
| SystemUI 插件 | `SuperXTemplateUtils.isPromotedCustomStyle(StatusBarNotification)`（见下） |

对除 `android` / `com.android.systemui` / `com.vivo.systemuiplugin` 等系统核心包之外的包返回 `true`。
若方法不存在或签名不符，模块会记录日志并跳过，不影响原系统行为。

### 为什么还要 Hook `isPromotedCustomStyle`

OriginOS 7 国内版的 `SuperXUtils.shouldLiveUpdateConvertToIsland()` 要求
`hasPromotableCharacteristics() && isPromotedCustomStyle() && 白名单 && isPromotedOngoing()`。
其中 `isPromotedCustomStyle()` 只接受 `ProgressStyle`、`MetricStyle` 或无样式，
**不接受 `BigTextStyle`**。Bugaoshan v2.6.0 用的是 `BigTextStyle`：
system_server 会正常给它打上 `PROMOTED_ONGOING`，但转换判定仍为 false，表现为“只有通知、不上岛”。

模块对“已被系统提升（`isPromotedOngoing()`）且具备 promotable 特性”的白名单应用补充放行
`isPromotedCustomStyle()`，让 `BigTextStyle` 的实况通知由系统 `OngoingStyleHandler` 渲染
（左侧小图标 + 右侧 `shortCriticalText`，点击打开原通知的 contentIntent）。
未提升的普通 `BigTextStyle` 通知不受影响。

完整的 OriginOS 7 实况通知字段与布局规范见 [docs/OriginOS7-notification-spec.md](docs/OriginOS7-notification-spec.md)。

## 要求

- vivo / iQOO 设备，OriginOS 7（Android 17）
- 已 root（KernelSU / Magisk 等）并安装 **LSPosed（支持 libxposed API 101+）**
- 目标应用已声明 `android.permission.POST_PROMOTED_NOTIFICATIONS`

## 安装

1. 下载 [Releases](https://github.com/XLaxy/OriginLiveFix/releases) 中的 APK（或自行构建）。
2. 仅安装到主用户 0（多用户/分身设备务必带 `--user 0`，不要省略）：
   ```sh
   adb install --user 0 -r OriginLiveFix.apk
   # 或：adb push OriginLiveFix.apk /data/local/tmp/ && adb shell su -c 'pm install -r --user 0 /data/local/tmp/OriginLiveFix.apk'
   ```
3. 打开 LSPosed → 模块 → 启用 **OriginLiveFix**，作用域勾选：
   - `system`（系统框架）
   - `com.android.systemui`（系统界面）
   - `com.vivo.systemuiplugin`（vivo 系统界面插件）
   - `com.android.settings`（设置，用于解锁「显示实时活动」开关）
   - `com.vivo.assistant`（让 Bugaoshan 出现在「原子通知 → 应用提醒」列表）
4. 重启手机或重启 SystemUI / 相关进程。

## 以 Bugaoshan 为例启用

1. 先确认模块已启用并生效（`adb logcat -s OriginLiveFix` 应能看到各进程的 `hook installed` 日志）。
2. 打开 Bugaoshan 的「显示实时活动」开关，二选一：
   - 系统设置 → 应用管理 → Bugaoshan → 通知管理 → 打开「显示实时活动」；
   - 或 root shell：
     ```sh
     appops set io.github.the_brotherhood_of_scu.bugaoshan POST_PROMOTED_NOTIFICATIONS allow
     ```
3. 打开 Bugaoshan → 关于 → 开发者调试 → `Notification & Live Activity`：
   - 「实时活动状态」应变为「支持 / 已开启」；
   - 点击「灵动岛探针」启动一条 30 分钟的示例课程实况。
4. 回到桌面或锁屏，观察原子岛上的课程实况胶囊。

> Bugaoshan v2.6.0 的 `AndroidLiveUpdatesManager` 已设置 `setOngoing(true)`、
> `android.requestPromotedOngoing=true`、`android.shortCriticalText`、`BigTextStyle`、
> `IMPORTANCE_LOW` 渠道（importance=2 > 1），在 Hook 白名单与放行 appop 后满足
> `Notification.hasPromotableCharacteristics()` 与 `isPromotable()` 的条件。

## 验证

```sh
# Hook 日志
adb logcat -d -s OriginLiveFix

# 查看 Bugaoshan 通知是否带上 FLAG_PROMOTED_ONGOING(0x40000)
adb shell dumpsys notification --noredact | grep -A30 bugaoshan | grep -iE "flags|promot"

# 查看 appop / 权限状态
adb shell appops get io.github.the_brotherhood_of_scu.bugaoshan POST_PROMOTED_NOTIFICATIONS

# 模块的 Hook 日志（LSPosed 日志）
adb shell su -c 'L=$(ls -t /data/adb/lspd/log/modules_*.log | head -1); grep OriginLiveFix $L | tail -30'
```

## 构建

需要 JDK 17+、Android SDK（`platforms;android-35` 及以上、`build-tools;35.0.0` 及以上）。
不依赖 Gradle：

```bash
# Git Bash / WSL / Linux 均可；Windows 需 Git Bash
ANDROID_HOME=/path/to/Android/Sdk ./build.sh
# 输出 build/OriginLiveFix.apk
```

## 限制与风险

- **仅解锁白名单**：不会把普通通知强行上岛；不修改 `NotificationManagerService` 的提升条件。
- 目标方法/类来自 vivo 私有实现，系统升级后可能改名或改签名；模块会失败即跳过，但需按新版本重新适配。
- 仅面向已 root 且装 LSPosed 的设备；不作为 KernelSU 独立模块分发。
- 实机验证环境：vivo X Fold5（V2436A，OriginOS 7，`PD2436_A_17.2.13.20.W10`，Android 17）。
  其他 OriginOS 7 机型/版本未验证。
- 如遇 SystemUI 异常：在 LSPosed 中停用本模块并重启 SystemUI / 手机。
- **多用户设备注意**：裸 `adb install` 可能按 USER_ALL 安装进 XSpace（用户 666）和应用分身（用户 999）。
  本模块只需主用户 0；升级/安装后请确认 `dumpsys package io.github.xlaxy.originlivefix` 中
  `User 666` / `User 999` 为 `installed=false`。本版本更新后如发现误装，可执行
  `pm uninstall --user 666 io.github.xlaxy.originlivefix`、`pm uninstall --user 999 io.github.xlaxy.originlivefix`。

## 许可

GPL-3.0。部分 Hook 目标定位与插件 ClassLoader 捕获思路参考 [LuZe0y/FucSuperX](https://github.com/LuZe0y/FucSuperX)（GPL-3.0）；`libs/libxposed-api-102.jar` 来自 libxposed（Apache-2.0）。详见 [NOTICE.md](NOTICE.md)。
