# 离线实时双语字幕 App V1 设计

## 目标与验收

第一版面向 iQOO 15（Snapdragon 8 Elite Gen 5 / SM8850），捕获其他 App 允许录制的系统媒体音频，离线识别日语并翻译成中文，以全局悬浮双行字幕显示。首版连续运行验收时长为 30 分钟；原文目标延迟不高于 1.5 秒，稳定译文目标延迟不高于 3 秒。

系统内音被目标 App 禁止捕获时，应用检测持续静音并提示用户；只有用户明确点击后才切换麦克风。Android 无法在进程死亡后无感恢复 MediaProjection 授权，前台服务会尽量保活，但令牌失效后必须重新授权。

## 产品行为

- 启动页完成悬浮窗、通知、录音与 MediaProjection 权限检查，导入外部模型包，选择日语或英语，并开始字幕会话。
- V1 模型包只要求日语；英语作为兼容接口和下一阶段模型包，不做自动语种检测。
- 运行中可从控制胶囊切换语种。切换时暂停音频消费，卸载旧 ASR，加载新模型，清空滚动窗后恢复；缺少对应模型时保持原语种并提示。
- 默认字幕为底部轻量条：浅灰原文、加粗白色中文译文。字幕窗口不可触摸；独立控制胶囊可拖动、点击展开暂停、音源、语种、字号、透明度和停止操作。
- 原文允许快速增量更新；只有稳定短句进入翻译队列。新稳定句可取消尚未开始的旧翻译，已展示的译文在新译文成功前保留，避免闪空。
- 不保存字幕历史，不导出文件，不调用云端 API，不集成当前 `autosub/` Python 项目。

## 架构与数据流

当前工程作为基线，保留已存在的 `MediaProjection`/`AudioPlaybackCapture` 权限与采集逻辑，拆分原先过大的 `FloatingSubtitleService`。

1. `SubtitleSessionService` 持有前台通知、MediaProjection、短时 WakeLock、会话控制器和两个悬浮窗口。
2. `AudioCaptureSource` 输出统一的 16 kHz、单声道、16-bit PCM；系统内音失败时发布可恢复错误，不自动启用麦克风。
3. `RollingAudioWindow` 维护 5 秒 QNN 固定窗口并以 500 ms 步进生成识别快照；VAD/能量门限跳过静音窗口。
4. `SpeechRecognizer` 是可替换接口。V1 使用 sherpa-onnx 1.13.4 QNN Moonshine 日语 `libencoder.so`、`libdecoder.so` 和 `tokens.txt`，在单独 ASR worker 上运行。
5. `TranscriptStabilizer` 比较连续快照的公共前缀，发布 partial 与 stable 文本，抑制重复句和回滚抖动。
6. `TranslationEngine` 是可替换接口。V1 移植 RTranslator 的 NLLB-Distilled-600M 分图、INT8、KV-cache ONNX Runtime 实现，限定日/英到简体中文。
7. `SubtitleStateStore` 是 UI 的唯一数据源；主线程只渲染状态，不执行音频或推理工作。

线程边界固定为 Audio thread、单线程 ASR executor、单线程可取消 Translation executor 和 Android main thread。队列均有界，过期 partial 直接丢弃，避免视频长时间播放导致内存增长。

## 模型包与依赖

APK 不内置大模型。首次启动通过 Storage Access Framework 导入 ZIP，解压到应用私有目录的临时文件夹，通过清单和 SHA-256 校验后原子替换为活动模型包。

模型包清单 `manifest.json` 使用 schema 1，包含 `packId`、`language`、`version`、ASR 文件、翻译文件和每个文件的 SHA-256。日语 V1 必须包含 Moonshine QNN 三个模型文件，以及 RTranslator NLLB encoder、decoder、cache initializer、embedding/LM head 和 SentencePiece tokenizer。安装失败不得破坏上一个可用模型包。

运行时只打包 arm64-v8a。移除 ML Kit 翻译和 whisper.cpp/JNI，加入 sherpa-onnx/QNN JNI、ONNX Runtime Android、ONNX Runtime Extensions 与 SentencePiece 原生 tokenizer。模型许可证和来源写入模型包 `NOTICE.md`；NLLB 仅用于本项目的个人非商业版本。

## 生命周期与错误处理

- 服务启动后立即调用 `startForeground()`，服务类型为 `mediaProjection|microphone`；只有用户选择麦克风后才创建麦克风 AudioRecord。
- MediaProjection 回调停止、AudioRecord 初始化失败、模型校验失败、QNN 初始化失败和翻译超时均转为可见状态，并允许回到启动页重试。
- 暂停时停止消费 PCM，但保留已加载模型；停止会话时释放 AudioRecord、MediaProjection、ASR/NLLB session、executor、WakeLock 和两个 WindowManager view。
- QNN 不可用时 V1 明确报错，不静默回退 whisper.cpp。模型包、芯片与运行库版本会显示在诊断页，便于 ADB 验证。

## 测试与验收

- JVM 单测覆盖模型清单校验、ZIP 路径穿越防护、原子安装、滚动窗、字幕稳定器、翻译去重/取消、会话状态转换和语种切换失败回滚。
- Android 仪器测试覆盖两个窗口的 flags、拖动同步、设置持久化、前台通知动作和权限拒绝路径。
- 构建验证使用 `gradlew.bat testDebugUnitTest assembleDebug lintDebug`。
- iQOO 15 实机验收：导入模型包；播放允许捕获的日语视频 30 分钟；确认原文/译文延迟目标、无崩溃、内存无持续线性增长；验证暂停恢复、拖动、字号/透明度、内音静音提示、用户确认后的麦克风回退、屏幕旋转和停止后资源释放。

## 参考边界

- sherpa-onnx 提供 ASR/QNN/VAD，不提供 M2M-100 或 NLLB 机器翻译运行时。
- Android AudioPlaybackCapture 只能捕获目标 App 明确允许捕获且 usage 合规的音频。
- `RTranslator/` 只复用 NLLB 推理思路和必要代码，不引入蓝牙、对话、TTS、Room 或旧 Activity 架构。
- `autosub/` 是 Python + Google Web API 的离线文件字幕工具误匹配，不进入 Android V1。
