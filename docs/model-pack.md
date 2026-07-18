# MovSub 离线模型包

MovSub 不把大模型塞进 APK。推荐使用一个同时覆盖日语和英语的外部 ZIP 模型包，首次使用时从首页导入；安装过程会校验文件大小和 SHA-256，失败不会覆盖上一版可用模型。旧的单语 Moonshine 包仍兼容手动模式。

## 模型包内容

一个完整模型包同时包含：

- sherpa-onnx QNN Moonshine ASR：`libencoder.so`、`libdecoder.so`、`tokens.txt`
- NLLB ONNX 翻译：`NLLB_encoder.onnx`、`NLLB_decoder.onnx`、`NLLB_cache_initializer.onnx`、`NLLB_embed_and_lm_head.onnx`
- NLLB SentencePiece：`sentencepiece_bpe.model`

自动模式使用 `sherpa-onnx-qnn-5-seconds-sense-voice-zh-en-ja-ko-yue-2024-07-17-int8-android-aarch64` 中的 `libmodel.so` 和 `tokens.txt`。应用只接受识别结果中的日语和英语，并根据 SenseVoice 返回的语种自动选择 NLLB 日译中或英译中。

针对 iQOO 15，优先使用名称带 `SM8850-binary` 的官方包，其中包含 `model.bin` 和 `tokens.txt`。构建脚本会自动识别该格式；预编译上下文启动更快，并且必须与 SM8850 和对应 QNN 运行时配套。通用 `libmodel.so` 格式仍然兼容，用于需要跨骁龙型号安装的情况。

当前 APK 只打包 SM8850 对应的 HTP V81 运行库，并在启动 QNN 前核验 Android 报告的 SoC。通用模型首次生成的 QNN context 写入应用 `codeCacheDir`，不会写入或破坏已校验的模型安装目录。

原有 `sherpa-onnx-qnn-moonshine-base-ja-5s-android-aarch64` 仍可作为手动日语模式使用。英语手动模式需要对应的英语 QNN Moonshine 模型。

## Windows 打包命令

在工程根目录执行：

```powershell
.\tools\New-MovSubModelPack.ps1 `
  -Language ja `
  -AsrDirectory "D:\models\moonshine-ja" `
  -TranslationDirectory "D:\models\nllb" `
  -OutputZip "D:\models\movsub-ja-offline.zip"
```

自动日英模型包：

```powershell
.\tools\New-MovSubModelPack.ps1 `
  -Language auto `
  -AsrDirectory "D:\models\sensevoice-qnn-5s" `
  -TranslationDirectory "D:\models\nllb" `
  -OutputZip "D:\models\movsub-auto-offline-v1.zip"
```

脚本只读取传入的模型目录，并在目标位置生成 ZIP。若目标文件已经存在，它会停止而不会覆盖。

当前 V1 的 SHA-256 用于完整性校验，不提供模型发布者身份认证。尤其是通用 SenseVoice 包包含会被 QNN 加载的 `libmodel.so`，只能导入本项目提供或用户自己从官方 sherpa-onnx 模型生成的 ZIP，不要导入第三方来源不明的模型包。后续公开分发渠道应为 manifest 增加固定公钥签名。

## App 导入

1. 打开 MovSub，推荐选择“日英自动”；手动日语或英语模式可以复用自动 SenseVoice 包。
2. 点击“导入离线模型包 (.zip)”。
3. 等待状态显示模型已就绪。
4. 授予悬浮窗权限后启动字幕，再确认 Android 的系统内音采集授权。

MediaProjection 的系统确认页由 Android 强制显示，App 无法也不应绕过。麦克风只作为手动二次确认后的回退方案。
