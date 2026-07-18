# QNN 运行库与模型导入反馈修复设计

日期：2026-07-18

## 问题证据

- iQOO 15 日志显示 FastRPC 无法打开 `libQnnHtpV81Skel.so`，QNN `deviceCreate` 返回 `14001`。
- `dumpsys package com.lzz.movsub` 显示 `extractNativeLibs=false`。
- 安装目录没有 `lib/arm64`，但代码把该不存在的 `nativeLibraryDir` 传给 `OfflineRecognizer.prependAdspLibraryPath()`。
- 模型导入在后台执行完整 ZIP 解压和 SHA-256 校验，首页只显示不确定的文字，完成后又立即被通用状态刷新覆盖。

## 已确认方案

1. 在 Android Gradle packaging 中启用 legacy JNI packaging，使 APK 安装后将 arm64 QNN/JNI 库提取为真实文件。FastRPC 继续使用 sherpa-onnx 官方接口把该真实目录加入 DSP 搜索路径。
2. 在进入任何 QNN 原生初始化前检查 Skel、Stub、HTP backend、QNN system 和 sherpa JNI 文件均存在；缺失时返回可读错误，不进入可能导致进程终止的原生路径。
3. 模型导入按 ZIP 已读取字节显示 0–100% 进度。导入期间禁用导入和启动按钮；只有解压、逐文件 SHA-256、原子激活全部成功后才显示绿色“模型导入成功 ✓”并启用启动按钮。
4. 版本升级为 `versionCode=2`、`versionName=1.1`，首页显示版本，避免新旧 APK 无法区分。

## 验收

- 构建产物的合并 Manifest 显示 `extractNativeLibs=true`。
- 覆盖安装后 `dumpsys package` 显示 `extractNativeLibs=true`，安装目录实际存在非空的 `libQnnHtpV81Skel.so`。
- 单元测试覆盖 QNN 运行库布局校验和导入百分比边界。
- 模型导入界面显示进度、明确成功或失败，不允许导入中启动。
- 点击启动实时字幕后不再出现“Skel not found / deviceCreate 14001”日志。

