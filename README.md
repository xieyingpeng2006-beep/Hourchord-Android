# 时弦 Hourchord · Android

时弦将日程、待办、日记、记账、音乐与助手放在同一个工作台里。应用支持本地记录、JSON 备份与恢复、离线语音识别，以及按需配置的在线服务。

## 安装公开测试版

从 [v0.33.47-beta.1](https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/tag/v0.33.47-beta.1) 下载 APK，安装前用同一发布页的 SHA256SUMS.txt 核对文件。最低 Android 9，建议使用 64 位 ARM 设备。包内包含离线语音识别模型和动画，下载前请留意流量和可用空间。

测试版包名为 `com.hourchord.android.beta`，与开发版分开保存数据，可以并存。升级、卸载或恢复备份前请先导出并妥善保存重要记录。备份文件可能包含私人内容，请勿提交到公开仓库或问题报告。

## 数据与功能范围

- 相机、麦克风、日历、位置、通讯录、通话记录、短信及通知访问等权限按功能使用。请只开启需要的权限。授权通知访问后，应用可能读取其他应用的通知内容。
- 本机助手默认使用离线规则。请核对确认卡后再写入。此版本不随包分发大语言模型，不自动下载模型，未开放自动记忆写入、离线自由对话或跨设备结构化记忆同步。
- 使用联网助手、音乐、天气或其他在线功能时，相关请求会发送给所选服务。请检查授权范围及服务商条款。反馈问题请使用合成示例，避免上传账号、聊天内容、账单、验证码、密钥或完整日志。
- [Windows 与 macOS 桌面版](https://github.com/xieyingpeng2006-beep/Personal-Workbench) 单独维护。

## 从源码构建

使用 JDK 17 或兼容的 Android Studio JBR、Android SDK 37、Python 3.9 以上及随附的 Gradle Wrapper。设置 ANDROID_HOME，或在本地 Android Studio 中选择 SDK。下载上述测试版 APK，从中取出大体积的 SenseVoiceSmall 权重。脚本只读取固定条目并校验大小与 SHA-256，无需安装 APK。

    python prepare_voice.py Hourchord_0.33.47-beta.1_android.apk
    ./gradlew :app:assembleDebug

Windows 可使用 gradlew.bat。源码快照含主应用、编译所需的预构建原生库和语音 AAR。自建调试版签名与公开测试版不同，请使用独立设备或模拟器调试。发布密钥不随仓库分发。

## 许可

自有代码和自有素材遵循 [PolyForm Noncommercial 1.0.0](LICENSE)。第三方代码、模型和素材分别适用其原有条款。鲸鱼娘角色原型「溟月」由上善无形创作，女仆形象由 ZipZipPipe 设计，相关角色素材按 CC BY-NC-SA 4.0 分发。

- [角色与动画来源](app/src/main/assets/whale/NOTICE.txt)
- [Lucide、Feather 与 Morphicons](app/src/main/assets/NOTICE-icons.txt)
- [SenseVoiceSmall、sherpa-onnx、ONNX Runtime 及 Silero VAD](app/src/main/assets/voice/NOTICE.txt)
- [llama.cpp 和 KleidiAI](app/src/main/assets/infer/NOTICE.txt)

ARM64 推理库基于 llama.cpp b12675，保留 ARMv8.0 和 ARMv8.6 两个 CPU 后端。公开版将库中诊断字符串的本机编译路径改为通用路径。平台名称和商标归各权利方所有。
