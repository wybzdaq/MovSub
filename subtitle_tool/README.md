# MovSub Gen

Windows 本地离线字幕生成工具。输入日语或英语视频，自动生成与视频同名的双语字幕：

- `电影.srt`：播放器通常优先自动加载，原文在上、简体中文在下；
- `电影.ass`：相同内容，附带适合 1080p 的字幕样式；
- `电影.movsub.json`：识别语言、耗时、失败句号和模型信息；
- `.movsub-cache/`：音频、ASR、翻译分阶段缓存，中断后可续跑。

所有识别和翻译都在本机完成，不上传视频。默认针对 RTX 4060 Ti 16 GB：SenseVoice INT8 做英/日语识别，Qwen3 8B Q4 做中文翻译，`llama.cpp` CUDA 后端负责推理。

## 当前机器的默认路径

工具已按下面的路径配置；路径也可通过命令参数或环境变量覆盖。

| 组件 | 默认路径 |
| --- | --- |
| Qwen3 8B GGUF | `D:\Code\Aitools\Qwen3-8B-Q4_K_M.gguf` |
| llama.cpp 根目录 | `D:\Code\Ai\github\llama.cpp` |
| CUDA llama-cli | `D:\Code\Ai\github\llama.cpp\build-prebuilt-cuda\llama-cli.exe` |
| SenseVoice INT8 | `..\models-local\sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17` |

SenseVoice 是额外的小型 ASR 模型（约 239 MB），不是另一个大语言模型。Qwen3 8B 是唯一用于翻译的本地大模型。

## 安装

在 PowerShell 中执行：

```powershell
cd D:\Code\AndroidWork\Movsubhelper\subtitle_tool
.\setup.cmd
.\.venv\Scripts\movsub-gen.exe --json doctor
```

如果还没有 SenseVoice 文件，单独执行：

```powershell
.\download-asr-model.cmd
```

该脚本只下载 `model.int8.onnx` 和 `tokens.txt`，并校验主模型 SHA-256。LLM 不由安装脚本下载；请把 Qwen GGUF 放在上表路径，或生成时传 `--model`。

`doctor` 中 `llama_runtime` 若报 `0xC0000005`，通常是 Windows 系统的 `MSVCP140.dll` 太旧。安装最新版 Microsoft Visual C++ x64 Redistributable，或把 Visual Studio 当前 x64 CRT DLL 放到 `llama-cli.exe` 同目录，再运行 `doctor`。

## 使用

先查看媒体信息：

```powershell
.\.venv\Scripts\movsub-gen.exe inspect "D:\Videos\movie.mkv"
```

生成单个日语视频字幕：

```powershell
.\.venv\Scripts\movsub-gen.exe generate "D:\Videos\movie.mkv" --language ja
```

自动判断英/日语并递归处理目录：

```powershell
.\.venv\Scripts\movsub-gen.exe generate "D:\Videos" --recursive --language auto
```

重新生成最终文件但复用有效的中间缓存：

```powershell
.\.venv\Scripts\movsub-gen.exe generate "D:\Videos\movie.mkv" --force
```

常用覆盖参数：

```powershell
movsub-gen generate VIDEO `
  --model "D:\Models\Qwen3-8B-Q4_K_M.gguf" `
  --llama-cli "D:\llama.cpp\llama-cli.exe" `
  --asr-model "D:\Models\sensevoice" `
  --batch-size 24 `
  --gpu-layers 99
```

CPU 回退使用 `--gpu-layers 0`，并把 `--llama-cli` 指向 CPU 构建。默认一次翻译 24 条；批次协议失败时会递归二分重试，单句仍失败才写入 `[翻译失败]`，具体序号记录在 `.movsub.json`。

## 命令与退出码

- `doctor`：检查 ffmpeg、ASR、GGUF、llama 可执行文件，并真实运行一次版本探针；
- `inspect`：输出时长及音轨信息；
- `generate`：处理单个视频或目录，始终同时生成 SRT 和 ASS；
- `--json` 必须放在子命令之前，适合脚本调用；
- 退出码 `0` 成功，`1` 执行错误，`2` 环境未就绪。

支持 `.mp4 .mkv .mov .avi .webm .m4v .ts .mts`。字幕以 UTF-8 BOM 写入，兼容常见 Windows 本地播放器。

## 开发验证

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m compileall -q src
```
