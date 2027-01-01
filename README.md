# 实时语音翻译（全离线版）

一个**完全离线**运行的 Android 实时语音翻译 App：采集语音 → 识别 → 翻译 → 语音播报，全程不联网、不依赖手机系统自带的语音服务。

- **自动互译（默认）**：自动判断你说的是英文还是中文，然后翻成另一种语言并播报
- **英文语音 → 中文文字 → 中文语音播出**（可手动切换）
- **中文语音 → 英文文字 → 英文语音播出**（可手动切换）

所有模型（ASR / 翻译 / TTS）均打包进 APK，首次启动解压到应用内部目录，之后完全离线工作。

## 技术架构

| 环节 | 方案 | 说明 |
|------|------|------|
| 语音识别 ASR | sherpa-onnx + Whisper base int8 | 内置；自动模式用 `language=""` + `setOption("language_candidates","en,zh")` 限定中英二选一，再以识别文本字符构成判定语种（比语言 token 更稳）；手动模式显式指定源语言，中→英可用 `task=translate` |
| 机器翻译 MT | NLLB-200 distilled 600M int8 (ONNX) | 内置离线翻译，中英双向；纯 Java BPE 分词；decoder 用 [EOS,目标语言] 首步 + 全量重算解码，与 HuggingFace 官方结果一致 |
| 语音合成 TTS | Kokoro int8 multi-lang | 内置，中英文音色，AudioTrack 播放 PCM |
| 运行时 | ORT Java 1.28.0 + sherpa-onnx Android AAR 2.0.4 | native so 随 APK 提供 arm64-v8a / armeabi-v7a；ORT native 库统一用 1.28.2 |

> **符号版本注意**：sherpa-onnx 2.0.4 的 JNI 引用 `OrtGetApiBase@VERS_1.28.2`，必须搭配导出该版本的 `libonnxruntime.so`（随 sherpa AAR 提供）。仓库内 `assets/ortlibs/*/libonnxruntime4j_jni.so` 的版本引用已等长改写为 1.28.2，保证与 ORT Java 1.28.0 的 C API 调用兼容。切勿把 `libonnxruntime.so` 换成只有 1.28.0 节点的版本，否则会报 `cannot locate symbol "OrtGetApiBase"`。

无 Gradle、无 AndroidX，纯手工用 Android SDK build-tools 编译打包。

## 目录结构

```
VoiceTranslator-Offline/
├── AndroidManifest.xml          # 应用清单
├── src/com/example/voicetranslator/   # Java 源码
│   ├── MainActivity.java        # 主界面与流程编排
│   ├── OfflineEngine.java       # ASR + TTS 引擎（sherpa-onnx）
│   ├── NllbTranslator.java      # NLLB 离线翻译（ORT）
│   ├── NllbTokenizer.java       # 纯 Java BPE 分词
│   ├── ModelExtractor.java      # assets 模型解压到 filesDir
│   ├── TranslationEngine.java   # 翻译调度（离线优先）
│   ├── AudioHelper.java         # AudioRecord 采集 / AudioTrack 播放
│   ├── Settings*.java           # 设置页
│   └── Constants.java
├── res/                         # 布局、drawable、values、xml
├── jniLibs/                     # native so（ORT + sherpa-onnx）
├── assets/model/                # 模型资产（部分大文件见 Release）
│   ├── asr/                     # Whisper base int8
│   ├── nllb/                    # NLLB-200 600M int8
│   ├── tts/                     # Kokoro int8 + espeak-ng-data
│   └── tokenizer/               # vocab.bin / merges.bin
├── tools/build_apk.sh           # 手动构建脚本
└── README.md
```

## 大文件模型（不在本仓库）

GitHub 对单文件有 100MB 限制，以下 5 个模型文件未包含在仓库中，请从本仓库的 **Releases** 页面下载 `VoiceTranslatorApp-source.zip`（含完整模型），解压后把 `assets/model/` 覆盖到项目对应目录即可完整构建：

| 文件 | 大小 | 所属 |
|------|------|------|
| `assets/model/asr/base-decoder.int8.onnx` | 125 MB | ASR |
| `assets/model/nllb/decoder_model_merged_quantized.onnx` | 196 MB | 翻译 |
| `assets/model/nllb/vocabulary.data` | 251 MB | 翻译 |
| `assets/model/nllb/encoder_model_quantized.onnx` | 146 MB | 翻译 |
| `assets/model/tts/model.int8.onnx` | 109 MB | TTS |

> 想直接安装？Releases 里也有编译好的 `VoiceTranslator-Offline.apk`（约 718MB）。

## 构建方法

需要 Linux + Android SDK（build-tools 34.0.0、platform android-34）+ JDK 8+。手工构建不依赖 Gradle：

1. 从 Releases 下载 `VoiceTranslatorApp-source.zip`，解压得到完整 `assets/model/`；
2. 准备依赖 jar（sherpa-onnx AAR 的 `classes.jar`、ORT Java 的 `classes.jar`、kotlin-stdlib、annotations），放到一个 `eng/` 目录，结构见 `tools/build_apk.sh` 顶部变量；
3. 按你的 SDK 路径修改 `tools/build_apk.sh` 顶部的 `SDK` / `PROJ` / `ENG` / `OUT` 变量；
4. 执行 `bash tools/build_apk.sh`。

脚本关键步骤：aapt2 编译资源 → javac 编译 → d8 转 dex → 以 aapt2 生成的 base.apk 为基础**追加** dex/lib/assets（切勿全量重打包，否则 `resources.arsc` 被重新压缩会导致“无效安装包”）→ zipalign → apksigner v1/v2/v3 签名。

## 安装说明

- 支持 Android 5.0（API 21）及以上，arm64-v8a / armeabi-v7a；
- 安装包约 971MB（模型以 Stored 不压缩方式打入，满足 sherpa-onnx 的 `AAsset_getBuffer` 要求），首次启动需解压模型到内部目录，请预留充足存储并耐心等待；
- 使用调试签名（debug.jks），仅供学习交流；
- 需要麦克风权限；翻译与合成全程离线，无需联网。

## 许可

仅用于个人学习与技术研究。模型权重版权归各自上游项目（OpenAI Whisper、Meta NLLB、Kokoro、sherpa-onnx、ONNX Runtime）所有，使用时请遵守其许可协议。
