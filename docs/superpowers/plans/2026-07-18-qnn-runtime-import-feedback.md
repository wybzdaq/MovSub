# QNN Runtime and Model Import Feedback Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让 iQOO 15 能从真实文件路径加载 HTP V81 Skel，并让 1.25 GB 模型导入过程和最终结果清晰可见。

**Architecture:** Gradle legacy JNI packaging 负责安装时解包；纯 Kotlin `QnnRuntimeLayout` 在进入原生层前验证文件布局。`ProgressInputStream` 在模型 ZIP 输入边界统计字节，`MainActivity` 只消费节流后的进度事件并维护导入 UI 状态。

**Tech Stack:** Kotlin, Android Gradle Plugin, Android SDK 36, sherpa-onnx QNN, JUnit 4, ADB

## Global Constraints

- 目标设备固定为 iQOO 15 / SM8850 / arm64-v8a / HTP V81。
- 不下载或替换任何 ASR、翻译模型。
- 保留现有模型包和应用数据，使用覆盖安装验证。
- 所有原生初始化失败必须转成可见状态；不得静默回退云端。

---

### Task 1: QNN extracted runtime guard

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/speech/QnnRuntimeLayout.kt`
- Create: `app/src/test/java/com/lzz/movsub/speech/QnnRuntimeLayoutTest.kt`
- Modify: `app/src/main/java/com/lzz/movsub/speech/SherpaQnnSenseVoiceEngine.kt`
- Modify: `app/src/main/java/com/lzz/movsub/speech/SherpaQnnMoonshineEngine.kt`

**Interfaces:**
- Produces: `QnnRuntimeLayout.requireExtracted(nativeLibraryDir: File): File`
- Consumes: Android `ApplicationInfo.nativeLibraryDir`

- [ ] Write tests proving all required non-empty runtime files are accepted and a missing Skel returns a message naming `libQnnHtpV81Skel.so`.
- [ ] Run `./gradlew.bat :app:testDebugUnitTest --tests "com.lzz.movsub.speech.QnnRuntimeLayoutTest"` and confirm RED because the layout guard does not exist.
- [ ] Implement the guard and call it before `prependAdspLibraryPath` in both QNN engines.
- [ ] Run the focused test and confirm PASS.

### Task 2: Determinate model import progress

**Files:**
- Create: `app/src/main/java/com/lzz/movsub/model/ModelImportProgress.kt`
- Create: `app/src/test/java/com/lzz/movsub/model/ModelImportProgressTest.kt`
- Modify: `app/src/main/java/com/lzz/movsub/model/ModelPackManager.kt`
- Modify: `app/src/main/java/com/lzz/movsub/MainActivity.kt`

**Interfaces:**
- Produces: `ModelImportProgress(bytesRead: Long, totalBytes: Long)` and `ModelPackManager.import(uri, onProgress)`.
- Consumes: `AssetFileDescriptor.length` and the existing `ModelPackInstaller.install(InputStream)`.

- [ ] Write tests for 0%, bounded intermediate percent, 100%, unknown length and throttled stream callbacks.
- [ ] Run the focused test and confirm RED because progress types do not exist.
- [ ] Implement a counting input stream that reports at most one event per percentage point and always reports completion.
- [ ] Add a horizontal progress bar, persistent success/failure text, button disabling and success toast to `MainActivity`.
- [ ] Run focused and existing model installer tests and confirm PASS.

### Task 3: Packaging, version and host verification

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `README.md`

- [ ] Set `versionCode=2`, `versionName="1.1"`, and `packaging.jniLibs.useLegacyPackaging=true`.
- [ ] Show `v1.1` on the home screen and document import progress behavior.
- [ ] Run `./gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` and require success.
- [ ] Inspect the merged Manifest and require `extractNativeLibs=true`.

### Task 4: iQOO 15 runtime verification

**Files:**
- Verify: `app/build/outputs/apk/debug/app-debug.apk`

- [ ] Install with `adb install -r` so the imported model and permissions remain intact.
- [ ] Verify `dumpsys package` reports `versionName=1.1` and `extractNativeLibs=true`.
- [ ] Verify the installed `lib/arm64/libQnnHtpV81Skel.so` exists and is non-empty.
- [ ] Launch the app, import/reuse the model, start subtitles, and inspect logs for QNN initialization without error `14001`.

