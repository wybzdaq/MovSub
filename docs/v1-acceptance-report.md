# V1 验收报告

日期：2026-07-18  
目标设备：iQOO 15 / Qualcomm SM8850 / arm64-v8a

## 已有证据

| 需求 | 证据 | 状态 |
|---|---|---|
| 系统内音采集 | `PlaybackCaptureSource` 使用 MediaProjection + AudioPlaybackCapture；Lint 校验权限路径 | 已完成代码与静态验证 |
| 日英自动识别 | QNN SenseVoice 自动模式、语种映射测试、SM8850 `model.bin` 完整包 | 已完成宿主侧验证 |
| 日/英译中文 | NLLB 动态源语种路由、语言代码与缓存隔离测试 | 已完成宿主侧验证 |
| 双行全局字幕 | 字幕窗口带 `FLAG_NOT_TOUCHABLE`，控制胶囊使用独立可触摸窗口 | 已完成代码与构建验证 |
| 后台运行 | 前台服务、常驻通知、MediaProjection 回调和资源释放 | 已完成代码与构建验证 |
| 完全离线 | Manifest 无 INTERNET 权限；模型由本地 ZIP 导入；无云端翻译 API | 已完成静态验证 |
| 包体积控制 | ASR/NLLB 权重不进入 APK，APK 仅保留 arm64 / SM8850 运行库 | 已完成产物验证 |
| 安全模型导入 | ZIP 路径防穿越、文件大小和 SHA-256、原子激活、失败回滚测试 | 已通过 |
| 启动与缓存隔离 | 安装时完整哈希，运行时快速可信校验；QNN context 位于独立代码缓存目录 | 已通过代码与测试验证 |
| QNN 缓存恢复 | 通用模型生成 context 失败时只清理对应缓存并自动重试一次；预编译模型不可删除 | 已通过测试验证 |
| 设备兼容性 | APK 固定 SM8850 / HTP V81，启动 QNN 前核验 SoC 并提供可见错误 | 已通过代码与测试验证 |
| 真机识别与翻译 | 需要连接 iQOO 15 后执行 | 未验证 |
| 连续运行 30 分钟 | 需要连接 iQOO 15 后执行 | 未验证 |

## 自动模型包

- 文件：`models-local/movsub-auto-sm8850-offline-v1.zip`
- ASR：官方 SM8850 预编译 5 秒 QNN SenseVoice
- 翻译：NLLB encoder / decoder / cache initializer / embedding + LM head / SentencePiece
- 语言：SenseVoice 自动检测，产品仅接受 `ja` 和 `en`
- 目标：简体中文 `zho_Hans`

模型包的最终字节数、SHA-256 和 APK SHA-256 在每次最终构建后重新记录，不使用旧构建结果推断。

## 2026-07-18 最终宿主验证

- 命令：`.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- 结果：`BUILD SUCCESSFUL`，56 个任务实际执行；单元测试、Lint、CMake/JNI 和 APK 打包均通过。
- 单元测试：45 项，44 通过，0 失败，1 项条件跳过；跳过项是需要显式大模型路径的真实模型包测试。
- 真实 SM8850 模型包测试：另行提供 `MOVSUB_REAL_MODEL_PACK` 后执行，1 项、0 失败、0 跳过；完成安装、全部文件哈希验证、激活和重新打开。
- APK：139,439,592 字节；SHA-256 `63DD1250C69D86BA37B56CA3F89F7060FFCC6A58F457B7A7FFC5C578F4D5F62B`。
- SM8850 自动模型包：1,253,841,796 字节；SHA-256 `D2E245C17A4FC22C4B46979AE2422C60E1017146D359641499D126146994A321`。
- ADB：执行 `adb devices -l` 时没有已连接设备，因此没有声称真机项目已经通过。

## 待真机矩阵

- 系统内音权限成功、取消和 MediaProjection 被系统撤销；
- 日语视频、英语视频及同一播放列表内语种切换；
- 原文首次出现延迟、稳定译文延迟、NPU 初始化时间；
- DRM / 禁止捕获应用的错误提示和两次确认麦克风回退；
- 字幕不拦截播放器触摸、控制胶囊拖动、横竖屏；
- 暂停、恢复、停止后的 AudioRecord、窗口、模型和通知释放；
- 连续播放 30 分钟的内存、温度、电量和进程存活情况。
