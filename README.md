<p align="center">
  <img src="app/src/main/res/drawable-nodpi/hourchord_logo.png" width="88" height="88" alt="时弦标志">
</p>

<h1 align="center">时弦 Hourchord · 安卓版</h1>

<p align="center">按住说话安排提醒，随手记下开销和灵感，出门时带上自己的歌单。</p>

<p align="center">
  <a href="https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/download/v0.33.47-beta.1/Hourchord_0.33.47-beta.1_android.apk">下载测试版 APK</a> ·
  <a href="#preview">界面预览</a> ·
  <a href="#try">第一次使用</a> ·
  <a href="#privacy">权限与备份</a> ·
  <a href="https://github.com/xieyingpeng2006-beep/Hourchord-Desktop">Windows 与 macOS 版</a>
</p>

临时约好明天的会议，打开助手说一句「明天下午三点加一个项目评审，提前十分钟提醒」。手机在本机把语音转成文字，你可以核对日期和提醒时间，再确认写入。平时也能用时弦看今天的安排、记账、写日记、整理音乐。常用记录保存在手机上。

<a id="preview"></a>
## 界面预览

**示例场景 · 筹备一场夏日摄影展**

以下截图来自安卓公开测试版，在独立模拟器中运行。昵称、日程、待办和账目均为模拟数据。点击图片可查看原图。

| 今日首页 | 24 小时时间表 | 助手简报 |
| :---: | :---: | :---: |
| [![今日首页，鲸鱼娘与小满的早间简报](docs/screenshots/today.png)](docs/screenshots/today.png) | [![24 小时时间表，布展、校样和骑行的时间段](docs/screenshots/timeline.png)](docs/screenshots/timeline.png) | [![本机助手根据示例日程与待办生成今日简报](docs/screenshots/assistant.png)](docs/screenshots/assistant.png) |

上午 10 点半讨论布展，下午 2 点校对画册。打开时间表可以查看两件事之间的空档，点「今日简报」也能直接读到本机助手整理的安排。

| 月历 | 今日清单 | 月度预算 |
| :---: | :---: | :---: |
| [![月历，标出有安排的日期](docs/screenshots/calendar.png)](docs/screenshots/calendar.png) | [![今日清单，查看日程、时间和地点](docs/screenshots/todos.png)](docs/screenshots/todos.png) | [![资金页，查看预算余额和支出分类](docs/screenshots/finance.png)](docs/screenshots/finance.png) |

月历用圆点标出有安排的日期。切到清单查看时间、地点和待办，或在「资金」里查看本月的预算余额与支出分类。

## 下载与安装

| 当前版本 | 系统要求 | 安装包 |
| --- | --- | --- |
| [v0.33.47-beta.1 · 公开测试版](https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/tag/v0.33.47-beta.1) | Android 9 及以上，建议 64 位 ARM 设备 | [APK · 约 497 MB](https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/download/v0.33.47-beta.1/Hourchord_0.33.47-beta.1_android.apk) |

包内包含 SenseVoiceSmall 离线语音识别模型和角色动画，建议在 Wi-Fi 下下载。安装前可用[校验清单](https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/download/v0.33.47-beta.1/SHA256SUMS.txt)核对 SHA-256。

安装后桌面显示 **时弦 Beta**。测试版包名为 `com.hourchord.android.beta`，可与开发版并存，两者的数据互相独立。首次公开测试仍需更多机型验证，建议先用示例数据试用。

<a id="try"></a>
## 第一次使用

1. **先用文字试一条提醒。** 在助手里输入「今晚八点提醒我交水电费」。如果提示权限不足，到「助手权限」开启「新增和更新工作记录」。在确认卡核对时间和内容。
2. **再试离线语音。** 点击助手输入栏的声波图标，第一次使用时授权麦克风。按住说话，松手完成识别，上滑取消。想先核对转写内容，可以在语音设置里关闭「按住说话松手后直接发送」。
3. **检查提醒能否到达。** 允许系统通知，先创建一条几分钟后的测试提醒。若没有收到，检查系统通知和后台运行限制。

## 一天里可以怎么用

| 场景 | 功能 |
| --- | --- |
| 早上看安排 | 查看日历、待办和早间简报，检查今天有哪些空档。支持重复事项和提前提醒。 |
| 路上听音乐 | 播放本地曲库，导入 M3U 歌单，把本地曲目和网易云音乐、酷狗、QQ 音乐的歌曲放进综合歌单。在线曲目能否播放取决于平台和账号权限。 |
| 午饭后记账 | 手动记录一笔支出，按账户和分类查看统计。也可以选择 CSV 文件，预览后再导入账单。 |
| 临时有想法 | 写一篇文字日记，或用录音笔记保留原声。语音输入适合把口述变成文字，录音笔记适合之后回听。 |
| 晚上回顾 | 查看晚间简报、完成待办，查询当月收支。需要时可以设置每天或每周执行的提醒。 |

### 可以直接问助手

| 目的 | 示例 |
| --- | --- |
| 找一段时间 | 这周哪天下午有空，帮我约半小时 |
| 创建重复提醒 | 每天早上八点提醒我喝水 |
| 设定倒计时 | 倒计时半小时 |
| 核对账本 | 查看本月收支 |
| 查看播放状态 | 现在在听什么 |
| 检查已保存的记忆 | 你记得我什么 |

### 离线时能做什么

离线语音识别负责把声音转成文字。本机助手默认使用规则处理支持的指令，能否执行取决于助手授权、系统权限和设备能力。支持手动管理记忆，涉及写入时请核对确认卡。

当前测试版不内置或自动下载大语言模型，未开放离线自由对话、自动提取并写入长期记忆或跨设备结构化记忆同步。在线助手、联网搜索、天气和在线音乐需要网络，服务可用性取决于供应商与账号。

<a id="privacy"></a>
## 权限与备份

| 使用功能 | 请留意 |
| --- | --- |
| 离线语音与录音 | 需要麦克风权限。语音在本机转写，选择在线助手后发送的文字仍会交给所选服务。 |
| 日程与提醒 | Android 13 及以上版本发送提醒需要通知权限。读写系统日历另需日历权限。 |
| 设备与消息工具 | 联系人、短信、通话记录、位置和相机按需授权。通知访问可读取其他应用的通知内容，与允许时弦发送提醒是两项不同权限。 |
| 在线助手与记忆 | 检查哪些记录可以共享。设置中的「撤销全部记忆授权」可关闭共享并保留本机记忆。 |

**换机或卸载前**，在设置中选择「导出本机记录」，按需选择日程、任务、聊天和记忆等类别。恢复时选择「从 JSON 恢复」，先检查新增记录和冲突。重要录音与其他原始文件请单独保存。

[桌面版](https://github.com/xieyingpeng2006-beep/Hourchord-Desktop) 还支持 Markdown 任务计划和工作区文件处理。两端独立保存数据，当前没有自动跨端同步，备份格式也有区别。

[反馈问题](https://github.com/xieyingpeng2006-beep/Hourchord-Android/issues)时，请提供手机型号、Android 版本、应用版本和复现步骤。请使用虚构示例，避免上传真实账单、聊天、账号、验证码、密钥、完整日志或备份。

## 从源码构建

使用 JDK 17 或兼容的 Android Studio JBR、Android SDK 37、Python 3.9 及以上版本和随附的 Gradle Wrapper。设置 `ANDROID_HOME`，或在 Android Studio 中选择 SDK。

先下载上面的测试版 APK。脚本从中读取指定的 SenseVoiceSmall 模型，校验文件大小和 SHA-256，无需安装 APK。

```sh
python prepare_voice.py Hourchord_0.33.47-beta.1_android.apk
./gradlew :app:assembleDebug
```

Windows 可使用 `gradlew.bat :app:assembleDebug`。源码包含主应用、预构建原生库和语音 AAR。自建调试版签名与公开测试版不同，请使用独立设备或模拟器调试。发布密钥不随仓库分发。

## 许可与署名

自有代码和自有素材遵循 [PolyForm Noncommercial 1.0.0](LICENSE)。第三方代码、模型和素材分别适用其原有条款。鲸鱼娘角色原型「溟月」由上善无形创作，女仆形象由 ZipZipPipe 设计，相关角色素材按 CC BY-NC-SA 4.0 分发。

- [角色与动画来源](app/src/main/assets/whale/NOTICE.txt)
- [Lucide、Feather 与 Morphicons](app/src/main/assets/NOTICE-icons.txt)
- [SenseVoiceSmall、sherpa-onnx、ONNX Runtime 及 Silero VAD](app/src/main/assets/voice/NOTICE.txt)
- [llama.cpp 和 KleidiAI](app/src/main/assets/infer/NOTICE.txt)

ARM64 推理库基于 llama.cpp b12675，保留 ARMv8.0 和 ARMv8.6 两个 CPU 后端。公开版将库中诊断字符串的本机编译路径改为通用路径。平台名称和商标归各权利方所有。
