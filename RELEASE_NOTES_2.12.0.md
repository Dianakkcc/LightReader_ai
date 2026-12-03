# 轻读 LightReader 2.12.0

- 设置 → 数据 → 离线同步。两台 Android 设备可在同一 Wi-Fi、手机热点或系统蓝牙配对后，用一次性连接码加密同步。
- 双向同步书籍与漫画原文件、书架文件夹、阅读进度和书签。按文件 SHA-256 匹配已有书籍，按更新时间合并阅读位置，删除操作留在发起设备。
- 此次 GitHub 发布也包含 [更新记录](https://github.com/Dianakkcc/LightReader_ai/blob/v2.12.0/CHANGELOG.md) 中 2.10.0 至 2.11.3 的改动，包括书架文件夹、翻页与章末手势改进，以及 GB18030／GBK 文本识别修复。

## 安装与校验

- Android 8.0 及以上。正式 APK 的包名为 `com.lightreader`，`versionCode` 为 `41`，可覆盖升级使用同一证书的 2.9.0 及后续正式版。
- 旧调试签名安装请先读 [迁移说明](https://github.com/Dianakkcc/LightReader_ai/blob/v2.12.0/docs/MIGRATION.md)，导出轻读数据并保留原书后再换装。
- APK SHA-256 为 `4ca1f6479a5c1788deb60c41e35427ba4c60f4bd511e595ab87d93f0676f700b`。附件提供完整校验清单和公开签名证书。

## 验证范围

已通过 45 项针对性测试，覆盖双向同步、同名文件、进度与书签合并、错误连接码以及同步中断后的重试。Wi-Fi、热点和蓝牙的 Android 双机操作仍待真机验证。
