# Changelog

## 1.0.3

- 新增 `com.vivo.assistant` 最小作用域 Hook：`LiveUpdateWhitelistReader.a()` 返回的白名单集合
  追加上 Bugaoshan release/debug 包名，使已安装的 Bugaoshan 出现在「设置 → 原子通知 → 应用提醒」
  列表中，点击后进入系统自带的「显示实时活动」开关页。
- 不修改系统全局 `Settings.Secure.liveupdate_whitelist_pkgs`，不遍历或注入其它应用；
  未安装的包由页面自身的 installed 过滤忽略。
- 版本更新（versionCode 4）；作用域新增 `com.vivo.assistant`，其余原有 Hook 保持不变。

## 1.0.2

- 版本更新（versionCode 3），仅安装到主用户 0；文档补充多用户设备的安全安装与核对方式。
- 继承 1.0.1 的完整 Hook：`isPromotedCustomStyle` 放行（兼容 `BigTextStyle` 实况通知）、
  `LiveUpdateWhitelistHelper` / `VivoSuperXNotificationPolicy` / `VivoNotificationManagerServiceImpl` /
  `VIvoNotificationSettingUtils` 白名单 Hook，以及 `shouldLiveUpdateConvertToIsland` / `isLiveNotification` 兜底。
- 新增 `docs/OriginOS7-notification-spec.md`：OriginOS 7 国内版实况通知字段、样式矩阵、渲染与验证规范。

## 1.0.1

- 新增 `SuperXTemplateUtils.isPromotedCustomStyle(StatusBarNotification)` Hook：
  对已提升（`PROMOTED_ONGOING`）且具备 promotable 特性的通知放行，解决 `BigTextStyle` 通知
  只有通知、不上原子岛的问题。
- 白名单/样式/转换 Hook 日志写入 LSPosed 模块日志，便于分进程核对。

## 1.0.0

- 首个本地版本：Hook system_server 与 SystemUIPlugin 的实况通知白名单判定，解锁 OriginOS 7
  国产版 Android 16 实况通知（Live Updates / 原子岛）白名单。
