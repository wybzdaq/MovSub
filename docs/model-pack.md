# MovSub 离线模型包

MovSub 不把大模型塞进 APK。日语和英语各自使用一个外部 ZIP 模型包，首次使用时从首页导入；安装过程会校验文件大小和 SHA-256，失败不会覆盖上一版可用模型。

## 模型包内容

一个完整模型包同时包含：

- sherpa-onnx QNN Moonshine ASR：`libencoder.so`、`libdecoder.so`、`tokens.txt`
- NLLB ONNX 翻译：`NLLB_encoder.onnx`、`NLLB_decoder.onnx`、`NLLB_cache_initializer.onnx`、`NLLB_embed_and_lm_head.onnx`
- NLLB SentencePiece：`sentencepiece_bpe.model`

当前下载的 `sherpa-onnx-qnn-moonshine-base-ja-5s-android-aarch64` 只提供日语 ASR 部分；要得到可导入包，还需要准备上述 NLLB 文件。英语模式还需要对应的英语 QNN Moonshine ASR 文件。

## Windows 打包命令

在工程根目录执行：

```powershell
.\tools\New-MovSubModelPack.ps1 `
  -Language ja `
  -AsrDirectory "D:\models\moonshine-ja" `
  -TranslationDirectory "D:\models\nllb" `
  -OutputZip "D:\models\movsub-ja-offline.zip"
```

脚本只读取传入的模型目录，并在目标位置生成 ZIP。若目标文件已经存在，它会停止而不会覆盖。

## App 导入

1. 打开 MovSub，选择“日语 → 中文”或“英语 → 中文”。
2. 点击“导入离线模型包 (.zip)”。
3. 等待状态显示模型已就绪。
4. 授予悬浮窗权限后启动字幕，再确认 Android 的系统内音采集授权。

MediaProjection 的系统确认页由 Android 强制显示，App 无法也不应绕过。麦克风只作为手动二次确认后的回退方案。
