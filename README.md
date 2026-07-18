# MovSub Helper

MovSub Helper 是面向 Android / iQOO 15（Snapdragon SM8850）的完全离线实时双语字幕应用。

第一版支持：

- 通过 Android `MediaProjection` / `AudioPlaybackCapture` 捕获其他应用允许捕获的系统播放音频；
- 使用 sherpa-onnx QNN SenseVoice 在高通 NPU 上自动识别日语或英语；
- 使用本地 NLLB ONNX 模型翻译为简体中文；
- 显示不拦截播放器触摸的双行字幕条，以及可独立拖动的控制胶囊；
- 导入经过路径、大小和 SHA-256 校验的外置离线模型包，APK 本身不携带大模型。

## 使用

1. 安装 `app/build/outputs/apk/debug/app-debug.apk`。
2. 导入本项目生成并提供的 `models-local/movsub-auto-sm8850-offline-v1.zip`；导入期间会显示读取百分比，完成全部 SHA-256 校验和激活后会显示绿色“模型导入成功 ✓”。不要导入来源不明的模型包。
3. 授予通知、录音和悬浮窗权限。
4. 选择“日英自动”，点击“启动实时字幕”，完成 Android 系统提供的屏幕/音频捕获授权。
5. 返回视频应用播放内容；字幕层不会拦截播放器触摸。

自动模型包也可供“日语 → 中文”和“英语 → 中文”手动锁定模式复用。首次导入会对全部模型执行 SHA-256 校验；后续启动只检查应用私有目录内的清单、文件存在性和大小，不会在主线程重复扫描 1.25 GB 内容。QNN 运行时缓存位于应用代码缓存目录，不会修改已安装模型包。

系统 MediaProjection 授权不能被普通 Android 应用静默跳过。某些视频应用或受 DRM 保护内容会禁止自身音频被捕获，此时可在控制胶囊上连续确认两次切换到麦克风。

当前 APK 只携带 SM8850 / HTP V81 运行库；在其他 SoC 上会显示明确的不兼容错误。

V1.1 开启 Android legacy JNI packaging，安装时会把 QNN/HTP 原生库解包到真实文件目录，供 FastRPC/DSP 加载。此版本优先保证 iQOO 15 私用场景可靠运行，不以安装占用为优化目标。

模型 ZIP 的 SHA-256 校验用于检测传输损坏并保证文件与包内清单一致，不等同于发布者签名。通用 SenseVoice 包中的 `libmodel.so` 属于可加载原生代码，因此只应导入本项目提供或自己从官方 sherpa-onnx 模型生成的包。

## 构建

```powershell
.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

完整实现、V1.1 故障修复和验收边界见 [docs/v1-implementation-summary.md](docs/v1-implementation-summary.md)。模型包格式与生成方式见 [docs/model-pack.md](docs/model-pack.md)，当前验收状态见 [docs/v1-acceptance-report.md](docs/v1-acceptance-report.md)。
