# OriginOS 7 实况通知规范（Android 17 / 国内版）

本文件记录 `PD2436_A_17.2.13.20.W10` 上的实测与反编译结论，用于指导第三方应用（如 Bugaoshan）
编写能走原生通道上原子岛的实况通知，以及在必须兼容旧样式时理解 `OriginLiveFix` 的 Hook 行为。

> 结论先行：在 OriginOS 7 国内版上，**原生实况通知要被系统提升并转换成原子岛，应用侧应使用
> `Notification.ProgressStyle` 或 `Notification.MetricStyle`**（或让通知不带样式）。
> `BigTextStyle` 虽然满足 `hasPromotableCharacteristics()`，能被系统标记为 `PROMOTED_ONGOING`，
> 但不会通过 `isPromotedCustomStyle()`，默认只能显示为普通通知；需借助 `OriginLiveFix` 才能上岛。

## 1. 三道判定

### 1.1 应用侧 / 用户侧前置

- Manifest 声明 `android.permission.POST_PROMOTED_NOTIFICATIONS`。
- 用户开启该应用的「显示实时活动」开关（或 root/Shizuku 执行
  `appops set --uid <pkg> POST_PROMOTED_NOTIFICATIONS allow`）。
- 通知渠道重要性 `> IMPORTANCE_MIN`（即 `IMPORTANCE_LOW(2)` 及以上），且不是 bundle channel。

### 1.2 `Notification.hasPromotableCharacteristics()`（system_server 判定）

必须同时满足：

```
isRequestPromotedOngoing()   // extras: android.requestPromotedOngoing=true
&& isOngoingEvent()           // flags 含 FLAG_ONGOING_EVENT，setOngoing(true)
&& hasTitle()                 // 有 android.title
&& hasPromotableStyle()       // 样式为 null / BigTextStyle / MetricStyle / ProgressStyle（CallStyle 仅 VOS）
&& !isGroupSummary()
&& !containsCustomViews()
&& !isColorizedRequested()
```

满足后，system_server 还要求 `VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList(pkg)` 与
`POST_PROMOTED_NOTIFICATIONS` 权限通过，才会给通知打上 `FLAG_PROMOTED_ONGOING (0x40000)`。
国产版白名单来自云端 `liveupdate-policy`，兜底仅 6 个包（Maps、Wallet、Ctrip English、Zomato、Grofers、LINE）。
`OriginLiveFix` Hook 后相当于把白名单对所有非核心第三方包放开。

### 1.3 原子岛转换（SystemUI 插件）

`SuperXUtils.shouldLiveUpdateConvertToIsland(sbn)` 国内版分支：

```
hasPromotableCharacteristics()
&& isPromotedCustomStyle(sbn)          // 仅 null / ProgressStyle / MetricStyle
&& LiveUpdateWhitelistHelper.isInWhitelist(pkg)
&& isPromotedOngoing()
```

`SuperXTemplateUtils.isLiveNotification(sbn)` 同条件（国内版再 && 白名单）。

样式矩阵：

| 通知样式 | `hasPromotableStyle` | `isPromotedCustomStyle` | 国内版默认上岛 |
|---|---|---|---|
| `BigTextStyle` | ✓ | ✗ | ✗（仅 `PROMOTED_ONGOING` 普通通知） |
| `ProgressStyle` | ✓ | ✓ | ✓（白名单 + 权限满足时） |
| `MetricStyle` | ✓ | ✓ | ✓（白名单 + 权限满足时） |
| 无样式（null） | ✓ | ✓ | ✓（白名单 + 权限满足时） |

`OriginLiveFix` 1.0.1 额外对“已提升且具备 promotable 特性”的通知放行
`isPromotedCustomStyle()`，从而兼容 `BigTextStyle` 的现有实现。

## 2. 推荐的通知写法（无模块也能上岛）

使用 Android 16 的 `ProgressStyle`（或 `MetricStyle`），保留 `shortCriticalText` 作为胶囊右翼：

```java
Notification.ProgressStyle style = new Notification.ProgressStyle()
    .addProgressSegment(new Notification.ProgressStyle.Segment(1))
    .addProgressPoint(new Notification.ProgressStyle.Point(0))
    .addProgressPoint(new Notification.ProgressStyle.Point(1000))
    .setProgressIndeterminate(false)
    .setProgress(progress)          // 0..100，按 Android 16 ProgressStyle 语义
    .setStyledByProgress(true);

Notification n = new Notification.Builder(context, CHANNEL_ID)
    .setSmallIcon(R.drawable.ic_notification)
    .setContentTitle(courseName)
    .setContentText(location)
    .setStyle(style)                // 关键：不要用 BigTextStyle
    .setOngoing(true)
    .setRequestPromotedOngoing(true)
    .setShortCriticalText("15:18 下课")
    .setCategory(Notification.CATEGORY_EVENT)
    .setVisibility(Notification.VISIBILITY_PUBLIC)
    .setShowWhen(false)             // 防止 showWhen=true 时系统用 when 生成 timer 覆盖 shortCriticalText
    .setContentIntent(contentPi)
    .setDeleteIntent(deletePi)
    .build();
```

- `ProgressStyle`/`MetricStyle` 的坐标、Segment、Point 语义请以 Android 16 API 文档与真机验证为准；
  上面只展示可编译的结构与关键调用。
- 若只需要一个静态胶囊（不需要进度/计时），可改用无样式通知，但内容只会有 title/text。
- `notification.live.*`（`notification.live.operation` 等）是荣耀/OPPO 的协议字段，OriginOS 不读取；
  保留无害，但不要依赖它们。

## 3. 原子岛渲染规则（插件 `OngoingStyleHandler`）

当 `BigTextStyle` 通知经 `OriginLiveFix` 放行后，`StyleHandlerFactory` 会选到 `OngoingStyleHandler`：

- 左翼：通知的 `smallIcon`，`leftTemplate=101`；
- 右翼：`getRightIslandContent()`：
  1. 若 `android.showWhen=true` 且 `when - now >= 120000ms`，显示 `when` 的倒计时 timer（`LiveUpdateRightIslandParser`）；
  2. 否则若 `android.shortCriticalText` 非空，显示它；
  3. 否则显示 `android.title`，再否则应用名；
- 点击：使用通知的 `contentIntent`；没有则尝试应用启动 Intent；
- 超时：由 `AbstractNotificationHandler.setCommonProperties()` 设置（Ongoing 默认 `Preference.DEFAULT_ORDER`），
  通知移除时由 `SuperXOnGoingNotificationPolicy.onSuperXNotificationRemoved` 撤岛。

**Bugaoshan 现有实现的注意点**：它先 `setShowWhen(false)`，随后又 `setWhen(startAtMillis)`，
实测 dumpsys 中 `android.showWhen=true`。如果传入的 `startAtMillis` 是未来 >2 分钟的时间，
原子岛右翼会变成 `when` 的倒计时而不显示 `shortCriticalText`；建议把 `setShowWhen(false)` 放在
`setWhen(...)` 之后，或不再调用 `setWhen(...)`。

## 4. 与 iOS 实况布局的映射

Bugaoshan iOS 侧 `CourseLiveActivity.swift`：

- 紧凑态：左书本图标，右倒计时（固定宽度防止撑长灵动岛）；
- 展开/锁屏：第一行课程名 + 倒计时，第二行地点 + 下课时刻，底行下一节课。

OriginOS 原生（`ProgressStyle` 或 `BigTextStyle` 经模块放行）：

- 左图标 = `smallIcon`（书本/通知图标）；
- 右翼 = `shortCriticalText`，使用 `HH:mm 下课` 或 `还有 N 分`；
- 标题 = 课程名；
- 正文 = 地点（无地点用「进行中」）；
- 大文本 = `地点 | HH:mm 下课` +「下一节：课程 · 地点」；
- 计时/倒计时优先用 `ProgressStyle` 的 progress/point（或 `showWhen` + `when` 的 timer），不要依赖 iOS 的自动 timer。

## 5. 验证清单

```sh
adb shell appops get <pkg> POST_PROMOTED_NOTIFICATIONS
adb shell dumpsys notification --noredact | grep -A5 "NotificationRecord.*<pkg>"
#   → flags 中应包含 ONGOING_EVENT|PROMOTED_ONGOING
adb logcat -d -s OriginLiveFix:I | tail -40
```

若 `PROMOTED_ONGOING` 已存在但原子岛不显示：

1. 检查通知样式是否为 `BigTextStyle`（`isPromotedCustomStyle` 拒绝）；
2. 检查 `SuperX`/实况通知总开关（`superx_notification_selector`、`superx_statusbar_notification`）是否开启；
3. 查看 `OriginLiveFix` 的 `style hook installed` / `plugin-helper` 日志是否在对应进程出现。
