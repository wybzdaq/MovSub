# MovSub Helper V1 实现总结

更新日期：2026-07-18
目标设备：iQOO 15 / Snapdragon SM8850（第五代骁龙 8 至尊版）/ arm64-v8a

## 1. 产品范围

MovSub Helper 是一个完全离线的 Android 实时双语字幕应用。它从其他应用捕获允许录制的系统播放音频，在本机识别日语或英语，再翻译成简体中文，并以全局悬浮字幕显示。

当前版本按个人设备场景定向适配 SM8850 / HTP V81，不以跨 SoC 通用性或最小安装体积为目标。

## 2. 已实现功能

### 音频与后台运行

- 使用 `MediaProjection` 和 `AudioPlaybackCapture` 捕获其他应用的系统播放音频；
- 统一转换为识别引擎需要的 PCM 音频；
- 使用前台服务和常驻通知维持字幕任务；
- 处理 MediaProjection 停止回调及音频、窗口、模型资源释放；
- 对禁止系统内音捕获的场景保留双重确认后的麦克风回退入口。

Android 的屏幕/音频捕获授权属于系统安全弹窗，普通应用不能默认授权或静默绕过。受 DRM 保护或主动禁止捕获的应用也可能不提供系统音频。

### 离线识别与翻译

- 使用 sherpa-onnx QNN SenseVoice 模型在高通 HTP/NPU 上识别；
- 支持日语、英语自动语种检测，也支持手动锁定日语或英语；
- 仅接受识别结果中的 `ja` 和 `en`，并据此路由翻译；
- 使用本地 NLLB ONNX 模型执行日文/英文到简体中文翻译；
- 翻译缓存按源语言隔离，避免不同语言的同文本错误复用；
- QNN context 生成失败时，只清理对应运行时缓存并自动重试一次，不修改已导入模型。

### 悬浮字幕界面

- 底部轻量双行字幕条：上行原文，下行中文译文；
- 字幕层使用不可触摸窗口，不拦截播放器的点击、滑动和手势；
- 控制胶囊使用独立窗口，可单独拖动；
- 提供启动、暂停/恢复、停止、隐藏等运行控制；
- 主界面显示模型状态、运行状态和目标平台信息。

### 模型导入

- 大模型不塞入 APK，由用户选择本地 ZIP 导入；
- 防止 ZIP 路径穿越，并校验清单、文件大小和 SHA-256；
- 校验成功后采用原子方式激活，失败不会破坏上一套可用模型；
- 导入时显示 0–100% 读取进度或已读取 MB；
- 完成后明确显示绿色“模型导入成功 ✓”，同时弹出成功提示；
- 导入失败显示红色错误状态；
- 导入过程中禁用重复导入和字幕启动按钮；
- 后续启动只做快速完整性检查，不在主线程重复计算约 1.25 GB 文件的哈希。

## 3. 运行数据流

```text
视频应用系统音频
  -> MediaProjection / AudioPlaybackCapture
  -> PCM 音频
  -> sherpa-onnx QNN SenseVoice（日英自动识别）
  -> 原文字幕
  -> 本地 NLLB（日/英 -> 简体中文）
  -> 中文译文字幕
  -> WindowManager 双行悬浮字幕
```

## 4. V1.1 QNN 闪退问题与修复

### 已确认的故障

真机日志显示 FastRPC 无法打开 `libQnnHtpV81Skel.so`，随后 sherpa-onnx 的 QNN `deviceCreate` 返回 `14001`。当时安装包为 `extractNativeLibs=false`，应用传给 QNN 的原生库目录中没有实际解包的 `lib/arm64` 文件，因此 DSP 无法动态加载 HTP V81 Skel。

这不是模型下载或模型 ZIP 导入造成的卡点。

### 已实施的修复

- `packaging.jniLibs.useLegacyPackaging=true`，使安装时真正解包 JNI/QNN 库；
- 版本升级为 `versionCode 2`、`versionName 1.1`；
- 启动 QNN 前检查以下原生库均存在且非空：
  - `libQnnHtp.so`
  - `libQnnHtpPrepare.so`
  - `libQnnHtpV81Skel.so`
  - `libQnnHtpV81Stub.so`
  - `libQnnSystem.so`
  - `libsherpa-onnx-jni.so`
- Moonshine 与 SenseVoice 两条引擎路径都执行同一检查；
- 如果运行库布局不完整，应用给出可见错误，不再把不存在的路径交给 QNN 后直接崩溃。

在用户要求停止真机操作前，已确认安装后的 `extractNativeLibs=true`，且实际 `lib/arm64/libQnnHtpV81Skel.so` 已解包。此后未再进行启动识别、字幕效果或稳定性真机测试，因此本文不把这些项目写成已通过。

## 5. 当前产物

### APK

- 路径：`app/build/outputs/apk/debug/app-debug.apk`
- 版本：1.1（versionCode 2）
- 大小：67,976,852 字节
- SHA-256：`C8F8BAF5DC660D2E25DEF35B3D047B2DC6582D654416916078E4CF4FA2361E01`
- 平台：arm64-v8a / SM8850 / HTP V81

### 离线模型包

- 路径：`models-local/movsub-auto-sm8850-offline-v1.zip`
- 大小：1,253,841,796 字节
- SHA-256：`D2E245C17A4FC22C4B46979AE2422C60E1017146D359641499D126146994A321`
- 内容：SM8850 QNN SenseVoice 自动语种模型、NLLB 翻译模型、分词器和模型清单

本轮修复没有重新下载或替换模型包。

## 6. 本地验证结果

执行过的完整构建命令：

```powershell
.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

结果：

- `BUILD SUCCESSFUL`；
- 56 个 Gradle 任务实际执行；
- 52 项单元测试，0 失败、0 错误、1 项条件跳过；
- Android Lint 通过；
- JNI/CMake 与 APK 打包通过；
- 合并后的 Manifest 为 `versionName=1.1`、`versionCode=2`、`extractNativeLibs=true`；
- 新增 QNN 原生库布局检查和模型导入进度的单元测试。

## 7. 尚未代替用户完成的真机验收

以下项目仍应由用户自行在 iQOO 15 上确认：

- 修复后点击“启动实时字幕”能否完成 QNN 初始化；
- 日语、英语及自动语种切换的实际识别效果与延迟；
- 中文翻译的准确度与延迟；
- 系统内音授权、DRM 限制和麦克风回退；
- 字幕不拦截播放器触摸、控制胶囊拖动和横竖屏表现；
- 暂停、恢复、停止后的资源释放；
- 连续运行 30 分钟时的温度、内存、耗电和进程存活。

按用户要求，后续真机安装和测试不属于本次开发操作范围。
