<p align="center">
  <img src="app/src/main/res/drawable-nodpi/hourchord_logo.png" width="88" height="88" alt="时弦标志">
</p>

<h1 align="center">时弦 Hourchord · 安卓版</h1>

<p align="center">按住说话安排提醒，随手记下开销和灵感，出门时带上自己的歌单。</p>

<p align="center">
  <a href="https://github.com/xieyingpeng2006-beep/Hourchord-Android/releases/download/v0.33.47-beta.1/Hourchord_0.33.47-beta.1_android.apk">下载测试版 APK</a> ·
  <a href="#preview">界面预览</a> ·
  <a href="#try">公测指南</a> ·
  <a href="#music">音乐中心</a> ·
  <a href="#models">模型中心</a> ·
  <a href="#privacy">权限与备份</a> ·
  <a href="https://github.com/xieyingpeng2006-beep/Hourchord-Desktop">Windows 与 macOS 版</a>
</p>

临时约好明天的会议，打开助手说一句「明天下午三点加一个项目评审，提前十分钟提醒」。手机在本机把语音转成文字，你可以核对日期和提醒时间，再确认写入。平时也能用时弦看今天的安排、记账、写日记、整理音乐。常用记录保存在手机上。

<a id="preview"></a>
## 界面预览

**示例场景 · 筹备一场夏日摄影展**

本节截图来自安卓公开测试版，在独立模拟器中运行。昵称、日程、待办和账目均为模拟数据。点击图片可查看原图。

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
## 公测指南 · 第一次使用

1. **先用文字试一条提醒。** 在助手里输入「今晚八点提醒我交水电费」。如果提示权限不足，到「助手权限」开启「新增和更新工作记录」。在确认卡核对时间和内容。
2. **再试离线语音。** 点击助手输入栏的声波图标，第一次使用时授权麦克风。按住说话，松手完成识别，上滑取消。想先核对转写内容，可以在语音设置里关闭「按住说话松手后直接发送」。
3. **测试锁屏提醒。** 按下方说明检查两项权限，再创建一条测试日程。

<a id="reminders"></a>
### 提醒没出现，还是来晚了？

先到 **我的 → 提醒设置** 打开「系统提醒」。两项权限分别控制通知能否显示、系统何时唤醒应用。

| 遇到的情况 | 检查哪项权限 | 如何设置 |
| --- | --- | --- |
| 应用里有提醒，通知栏里没看到 | **通知权限** | Android 13 及以上点「允许通知」。如果之前拒绝过，点「打开系统通知设置」，检查时弦的通知开关。较早版本也请检查系统通知设置。 |
| 能收到通知，但时间偏晚 | **准时提醒权限** | Android 12 及以上若出现「允许准时提醒」，点进去，在系统「闹钟和提醒」中授权。返回后检查是否显示「准时提醒已可用」。未授权时系统按近似时间调度。 |

**试一次锁屏提醒。** 新建一条 5 分钟后的测试日程，选择「开始时提醒」，确认保存后锁屏等待。即使已获准精确调度，系统省电和后台限制也可能影响送达。只为了接收时弦自己的提醒，无需开启读取其他应用通知的「通知访问」。

<a id="music"></a>
## 音乐中心 · 把摄影展歌单带在身边

> 音乐截图来自隔离演示版，使用开发版平台图标、原创插画、虚构曲目和静音测试音轨。公开测试 APK 使用通用音符、平台名称和配色。综合歌单保存的是曲目引用，在线曲目能否播放取决于平台和账号权限。

从「工作台 → 音乐」进入本地曲库，导入歌曲或文件夹。已有 M3U 歌单，可以在「我的歌单」中导入。点开《沿河慢慢走》，一边听，一边继续选曲。底部播放条可以展开成全屏播放器，再切换唱片和歌词两种视图。

| 普通播放 · 迷你控制条 | 全屏 · 唱片 | 全屏 · 歌词 |
| :---: | :---: | :---: |
| [![音乐列表里的正在播放标记、专辑封面和底部播放条](docs/screenshots/music-player.png)](docs/screenshots/music-player.png) | [![全屏唱片与封面配色、同步歌词和收藏控制](docs/screenshots/music-full.png)](docs/screenshots/music-full.png) | [![全屏歌词随播放进度逐行高亮](docs/screenshots/music-lyrics.png)](docs/screenshots/music-lyrics.png) |

**想从某一句重听？** 在全屏歌词页上下滑动，对齐中间的时间线，再从那一句开始播放。回到列表后，底部播放条仍能控制上一首、暂停和下一首。

| 混合歌单与音源图标 | 综合收藏与四色爱心 | 播放队列与调序 |
| :---: | :---: | :---: |
| [![综合歌单列表用不同插画封面、曲目数量和图标显示来源](docs/screenshots/music-playlists.png)](docs/screenshots/music-playlists.png) | [![综合收藏，按来源显示红、蓝、绿与酒红色爱心](docs/screenshots/music-favorites.png)](docs/screenshots/music-favorites.png) | [![播放队列可拖动排序和存为歌单](docs/screenshots/music-queue.png)](docs/screenshots/music-queue.png) |

打开「我的歌单 → 综合 → 综合收藏」，同一张歌单里可以同时看到本地和三个在线音源。看来源标识或实心爱心就能区分曲目来自哪里。**酒红代表本地，亮红代表网易云音乐，蓝色代表酷狗，绿色代表 QQ 音乐**。整理开场顺序时可以批量选曲、拖动调序。

<a id="models"></a>
## 模型中心 · 选择联网服务，查看使用量

从 **我的 → 模型管理** 打开官方渠道。选择服务商后，可以管理型号、调整支持的思考强度，再用自己的 API Key 验证模型并保存。回到助手输入栏选择「服务端」使用在线对话。截图中的密钥栏为空，型号来自应用内目录，用量为模拟记录。

| 联网服务商 | 型号与思考强度 | 近 30 天用量 |
| :---: | :---: | :---: |
| [![模型管理提供多个联网服务商和默认型号](docs/screenshots/model-online.png)](docs/screenshots/model-online.png) | [![在线模型配置，选择型号、思考强度和验证模型，密钥栏为空](docs/screenshots/model-settings.png)](docs/screenshots/model-settings.png) | [![近 30 天用量汇总与每日输入和输出 Token 柱形图](docs/screenshots/usage.png)](docs/screenshots/usage.png) |

「用量中心」可以按日期、服务商和模型筛选记录。图中选了近 30 天，能分别看到输入、输出和调用次数。可导出 CSV，对照服务商账单检查。接口未返回的用量不会计入图表。

**离线怎么用？** 切回「本机助手」即可使用支持的本机指令。安装包自带 SenseVoiceSmall 语音识别模型，断网时也能把口述转成文字。当前安卓公测版没有提供本地大语言模型的下载或自由对话入口。需要本地 GGUF 对话，可查看 [Windows 本地模型](https://github.com/xieyingpeng2006-beep/Hourchord-Desktop#local-models)。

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

本机助手默认使用规则处理支持的指令，能否执行取决于助手授权、系统权限和设备能力。支持手动管理记忆，涉及写入时请核对确认卡。

当前测试版未开放自动提取并写入长期记忆或跨设备结构化记忆同步。在线助手、联网搜索、天气和在线音乐需要网络，服务可用性取决于供应商与账号。

<a id="privacy"></a>
## 权限与备份

| 使用功能 | 请留意 |
| --- | --- |
| 离线语音与录音 | 需要麦克风权限。语音在本机转写，选择在线助手后发送的文字仍会交给所选服务。 |
| 日程与提醒 | [通知权限与准时提醒权限](#reminders) 分别控制通知显示和触发时间。读写系统日历另需日历权限。 |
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
