# V1 验收报告

日期：2026-07-18

目标设备：iQOO 15 / Qualcomm SM8850 / arm64-v8a

当前应用版本：1.1（versionCode 2）

## 验收状态

| 需求 | 当前证据 | 状态 |
|---|---|---|
| 系统内音采集 | `MediaProjection` + `AudioPlaybackCapture` 实现，权限与资源释放路径通过构建/Lint | 代码完成，待真机功能确认 |
| 日英自动识别 | QNN SenseVoice 自动模式、语言映射和 SM8850 模型包 | 宿主侧验证完成，待真机识别确认 |
| 日/英译中文 | 本地 NLLB、动态源语言路由、语言隔离缓存 | 宿主侧验证完成，待真机效果确认 |
| 双行全局字幕 | 不可触摸字幕窗口 + 独立可拖动控制胶囊 | 代码完成，待真机交互确认 |
| 后台运行 | 前台服务、常驻通知、MediaProjection 回调和资源释放 | 代码完成，待真机稳定性确认 |
| 完全离线 | 无 `INTERNET` 权限；本地模型 ZIP；无云端翻译 API | 静态验证完成 |
| 模型安全导入 | 路径防穿越、大小/SHA-256、原子激活、失败回滚 | 单元测试通过 |
| 导入反馈 | 百分比/MB 进度、绿色成功状态、失败状态、Toast、操作防重入 | 单元测试与构建通过，待真机界面确认 |
| QNN 原生库解包 | legacy JNI packaging；Manifest 为 `extractNativeLibs=true`；启动前校验 6 个运行库 | 构建验证完成；解包曾在真机确认 |
| QNN 实际启动 | V1.1 修复后初始化识别引擎 | 未继续真机测试，不声称通过 |
| 连续运行 30 分钟 | 温度、内存、耗电、进程存活 | 未验证 |

## V1.1 故障修复记录

V1.0 真机日志表明 `libQnnHtpV81Skel.so` 未被 FastRPC/DSP 找到，QNN `deviceCreate` 返回 `14001`。根因是 APK 未开启原生库解包，传入 QNN 的目录中没有真实的 HTP V81 库文件，而不是模型包下载问题。

V1.1 已完成：

- 开启 `packaging.jniLibs.useLegacyPackaging=true`；
- 启动前验证 QNN、HTP V81 和 sherpa-onnx JNI 库均为真实非空文件；
- SenseVoice 和 Moonshine 引擎统一使用该保护；
- 导入模型时增加连续进度和明确的成功/失败反馈。

## 自动模型包

- 文件：`models-local/movsub-auto-sm8850-offline-v1.zip`
- 大小：1,253,841,796 字节
- SHA-256：`D2E245C17A4FC22C4B46979AE2422C60E1017146D359641499D126146994A321`
- ASR：SM8850 预编译 QNN SenseVoice，日英自动检测
- 翻译：NLLB encoder / decoder / cache initializer / embedding + LM head / SentencePiece
- 目标语言：简体中文 `zho_Hans`

模型包在本次 QNN 解包修复中没有重新下载或替换。

## 2026-07-18 本地构建验证

- 命令：`.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- 结果：`BUILD SUCCESSFUL`，56 个任务实际执行；
- 测试：52 项，0 失败，0 错误，1 项需要显式真实模型路径而条件跳过；
- Lint、CMake/JNI 和 APK 打包通过；
- Manifest：`versionName=1.1`、`versionCode=2`、`extractNativeLibs=true`；
- APK：67,976,852 字节；SHA-256 `C8F8BAF5DC660D2E25DEF35B3D047B2DC6582D654416916078E4CF4FA2361E01`。

## 真机验收边界

在用户明确要求停止安装和测试后，不再进行任何设备操作。修复后的 QNN 启动、实时识别、翻译、悬浮交互和长时间运行仍由用户自行验证，不能仅凭本地构建结果标记为真机通过。

更完整的实现说明见 [v1-implementation-summary.md](v1-implementation-summary.md)。
