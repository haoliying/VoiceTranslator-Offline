package com.example.voicetranslator;

import android.content.res.AssetManager;
import android.util.Log;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;

/**
 * 内置离线引擎：sherpa-onnx Whisper base（ASR）+ Kokoro（TTS）。
 * ASR 支持 transcribe（按指定语言识别原文）与 translate（直接译成英文）两种任务。
 */
public class OfflineEngine {
    private static final String TAG = "OfflineEngine";

    private final AssetManager assets;
    private OfflineRecognizer recognizerEn;     // 英文 transcribe
    private OfflineRecognizer recognizerZh;     // 中文 transcribe
    private OfflineRecognizer translatorAsr;    // 中文 translate -> 英文
    private OfflineRecognizer recognizerAuto;   // 自动语种 transcribe（候选 en,zh）
    private OfflineTts tts;

    // 初始化诊断：记录每个组件的失败原因，便于在界面上定位问题
    private final StringBuilder initLog = new StringBuilder();

    public static final int SID_ZH_FEMALE = 47;
    public static final int SID_EN_FEMALE = 3;

    public OfflineEngine(AssetManager assets) {
        this.assets = assets;
    }

    public void init() {
        initLog.setLength(0);
        try { recognizerAuto = buildRecognizer("", "transcribe"); Log.i(TAG, "ASR-auto 就绪"); }
        catch (Throwable e) { String m = "ASR-auto 失败: " + e; Log.e(TAG, m, e); initLog.append(m).append("\n"); }
        try { recognizerEn = buildRecognizer("en", "transcribe"); Log.i(TAG, "ASR-en 就绪"); }
        catch (Throwable e) { String m = "ASR-en 失败: " + e; Log.e(TAG, m, e); initLog.append(m).append("\n"); }
        try { recognizerZh = buildRecognizer("zh", "transcribe"); Log.i(TAG, "ASR-zh 就绪"); }
        catch (Throwable e) { String m = "ASR-zh 失败: " + e; Log.e(TAG, m, e); initLog.append(m).append("\n"); }
        try { translatorAsr = buildRecognizer("zh", "translate"); Log.i(TAG, "ASR-translate 就绪"); }
        catch (Throwable e) { String m = "ASR-translate 失败: " + e; Log.e(TAG, m, e); initLog.append(m).append("\n"); }
        initTts();
    }

    /** 返回初始化诊断信息（成功组件与失败原因），供界面显示 */
    public String getInitReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("自动识别: ").append(recognizerAuto != null ? "OK" : "失败");
        sb.append(" | ASR(英): ").append(recognizerEn != null ? "OK" : "失败");
        sb.append(" | ASR(中): ").append(recognizerZh != null ? "OK" : "失败");
        sb.append(" | 中译英: ").append(translatorAsr != null ? "OK" : "失败");
        sb.append(" | TTS: ").append(tts != null ? "OK" : "失败");
        if (initLog.length() > 0) sb.append("\n").append(initLog);
        return sb.toString();
    }

    private OfflineRecognizer buildRecognizer(String language, String task) {
        OfflineWhisperModelConfig whisper = new OfflineWhisperModelConfig();
        whisper.setEncoder("model/asr/base-encoder.int8.onnx");
        whisper.setDecoder("model/asr/base-decoder.int8.onnx");
        whisper.setLanguage(language);
        whisper.setTask(task);

        OfflineModelConfig modelConfig = new OfflineModelConfig();
        modelConfig.setWhisper(whisper);
        modelConfig.setTokens("model/asr/base-tokens.txt");
        modelConfig.setNumThreads(2);
        modelConfig.setDebug(false);

        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        config.setFeatConfig(new FeatureConfig());
        config.setModelConfig(modelConfig);
        config.setDecodingMethod("greedy_search");
        return new OfflineRecognizer(assets, config);
    }

    private void initTts() {
        try {
            OfflineTtsKokoroModelConfig kokoro = new OfflineTtsKokoroModelConfig();
            kokoro.setModel("model/tts/model.int8.onnx");
            kokoro.setVoices("model/tts/voices.bin");
            kokoro.setTokens("model/tts/tokens.txt");
            kokoro.setDataDir("model/tts/espeak-ng-data");
            kokoro.setLexicon("model/tts/lexicon-us-en.txt,model/tts/lexicon-zh.txt");
            OfflineTtsModelConfig modelConfig = new OfflineTtsModelConfig();
            modelConfig.setKokoro(kokoro);
            modelConfig.setNumThreads(2);
            modelConfig.setDebug(false);
            OfflineTtsConfig config = new OfflineTtsConfig();
            config.setModel(modelConfig);
            config.setRuleFsts("model/tts/date-zh.fst,model/tts/number-zh.fst,model/tts/phone-zh.fst");
            tts = new OfflineTts(assets, config);
            Log.i(TAG, "TTS 就绪，说话人数=" + tts.numSpeakers());
        } catch (Throwable e) {
            String m = "TTS 失败: " + e;
            Log.e(TAG, m, e);
            initLog.append(m).append("\n");
        }
    }

    public boolean isAsrReady() {
        return recognizerAuto != null || recognizerEn != null || recognizerZh != null;
    }
    public boolean isTtsReady() { return tts != null; }

    /** 自动判断语种并转录：返回原文文本 + 检测出的语言(en/zh) */
    public AutoResult recognizeAuto(float[] samples) {
        if (recognizerAuto == null) return null;
        OfflineRecognizerResult result = runAsrResult(recognizerAuto, samples, true);
        if (result == null) return null;
        String text = result.getText();
        if (text == null || text.trim().isEmpty()) return null;
        // 以识别文本字符为主判据，Whisper 的语言 token 仅作兜底：
        // base 模型短句的语言 token 偶尔误判，但转录出的文本语言通常是对的。
        String lang = LanguageDetector.detect(text, result.getLang());
        return new AutoResult(text, lang);
    }

    /** 按语言转录：lang="en" 或 "zh" */
    public String recognize(float[] samples, String lang) {
        OfflineRecognizer rec = "zh".equals(lang) ? recognizerZh : recognizerEn;
        OfflineRecognizerResult result = runAsrResult(rec, samples, false);
        return result == null ? null : result.getText();
    }

    /** 中文语音直接译成英文文本（Whisper translate） */
    public String recognizeToEnglish(float[] samples) {
        OfflineRecognizerResult result = runAsrResult(translatorAsr, samples, false);
        return result == null ? null : result.getText();
    }

    private OfflineRecognizerResult runAsrResult(OfflineRecognizer rec, float[] samples, boolean autoLang) {
        if (rec == null) return null;
        try {
            OfflineStream stream = rec.createStream();
            if (autoLang) {
                // 把语言候选限定为中英二选一，避免 base 模型把英文短句误判成其它语种
                stream.setOption("language_candidates", "en,zh");
            }
            // 第二个参数是采样率(Hz)，不是样本数！采样率错误会触发内部重采样，
            // 把正常语速压快数倍导致识别乱码。录音固定为 16kHz。
            stream.acceptWaveform(samples, 16000);
            rec.decode(stream);
            OfflineRecognizerResult result = rec.getResult(stream);
            stream.release();
            return result;
        } catch (Throwable e) {
            Log.e(TAG, "识别失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static class AutoResult {
        public final String text;
        public final String lang;   // Constants.LANG_EN 或 Constants.LANG_ZH
        AutoResult(String text, String lang) { this.text = text; this.lang = lang; }
    }

    public AudioResult synthesize(String text, int speakerId, float speed) {
        if (tts == null) return null;
        try {
            int sid = speakerId;
            if (sid < 0 || sid >= tts.numSpeakers()) sid = 0;
            GeneratedAudio audio = tts.generate(text, sid, speed);
            float[] floats = audio.getSamples();
            int sr = audio.getSampleRate();
            byte[] pcm = new byte[floats.length * 2];
            for (int i = 0; i < floats.length; i++) {
                float s = floats[i];
                if (s > 1f) s = 1f;
                if (s < -1f) s = -1f;
                short v = (short) (s * 32767);
                pcm[i * 2] = (byte) (v & 0xff);
                pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
            }
            return new AudioResult(pcm, sr);
        } catch (Throwable e) {
            Log.e(TAG, "合成失败: " + e.getMessage(), e);
            return null;
        }
    }

    public static class AudioResult {
        public final byte[] pcm;
        public final int sampleRate;
        AudioResult(byte[] pcm, int sampleRate) { this.pcm = pcm; this.sampleRate = sampleRate; }
    }

    public void release() {
        if (recognizerAuto != null) { try { recognizerAuto.release(); } catch (Throwable ignored) {} recognizerAuto = null; }
        if (recognizerEn != null) { try { recognizerEn.release(); } catch (Throwable ignored) {} recognizerEn = null; }
        if (recognizerZh != null) { try { recognizerZh.release(); } catch (Throwable ignored) {} recognizerZh = null; }
        if (translatorAsr != null) { try { translatorAsr.release(); } catch (Throwable ignored) {} translatorAsr = null; }
        if (tts != null) { try { tts.release(); } catch (Throwable ignored) {} tts = null; }
    }
}
