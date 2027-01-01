package com.example.voicetranslator;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 主界面：全程内置离线引擎。
 * 采集语音(AudioRecord) → 离线识别(sherpa Whisper) → 翻译(网络/离线词典) → 离线合成(Kokoro) → 播放(AudioTrack)。
 * 中英双向互译，完全不依赖手机系统语音识别/TTS。
 */
public class MainActivity extends Activity {

    private static final String TAG = "MainActivity";
    private static final int REQ_PERMISSION = 1001;

    private TextView tvStatus, tvHeard, tvTranslated, tvEngine, tvMicHint, tvHistory;
    private View statusDot;
    private ImageButton btnMic, btnSettings;
    private Button btnModeAuto, btnModeEnZh, btnModeZhEn;
    private CheckBox cbAutospeak, cbContinuous;

    private Settings settings;
    private TranslationEngine translator;
    private OfflineEngine offline;
    private NllbTranslator offlineTranslator;
    private AudioHelper audio;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private int mode = Constants.MODE_AUTO;
    private volatile boolean recording = false;
    private boolean processing = false;
    private boolean engineReady = false;
    private String history = "";
    // 当前这条结果的翻译方向（自动模式下由识别出的语种动态决定，供 TTS 选音色）
    private String activeSrcLang = Constants.LANG_EN;
    private String activeTargetLang = Constants.LANG_ZH;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        settings = new Settings(this);
        translator = new TranslationEngine(settings);
        audio = new AudioHelper();
        mode = settings.getMode();

        bindViews();
        initListeners();
        applyModeUI();

        cbAutospeak.setChecked(settings.isAutoSpeak());
        cbContinuous.setChecked(settings.isContinuous());
        tvMicHint.setText("点击麦克风说话 · 点此手动输入");
        tvMicHint.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTextInputDialog(); }
        });

        updateHistory("正在加载内置离线引擎，请稍候…");
        setStatus("正在加载内置离线引擎…", R.color.text_sub);

        executor.execute(new Runnable() {
            @Override public void run() {
                // 1) 加载 ORT JNI 库（供 NLLB 翻译用）
                try {
                    System.load(ModelExtractor.ortJniLib(MainActivity.this).getAbsolutePath());
                } catch (Throwable e) {
                    android.util.Log.e(TAG, "ORT JNI 加载失败: " + e.getMessage(), e);
                }
                // 2) 解压模型到内部目录
                final java.io.File modelRoot = ModelExtractor.ensureExtracted(MainActivity.this);
                // 3) 初始化 sherpa 离线 ASR/TTS
                OfflineEngine eng = new OfflineEngine(getAssets());
                try {
                    eng.init();
                } catch (Throwable e) {
                    android.util.Log.e(TAG, "离线引擎初始化异常: " + e.getMessage(), e);
                }
                offline = eng;
                // 4) 初始化 NLLB 离线翻译
                try {
                    NllbTokenizer tok = new NllbTokenizer();
                    tok.load(new java.io.FileInputStream(new java.io.File(modelRoot, "tokenizer/vocab.bin")),
                            new java.io.FileInputStream(new java.io.File(modelRoot, "tokenizer/merges.bin")));
                    java.io.File nllbDir = new java.io.File(modelRoot, "nllb");
                    NllbTranslator nllb = new NllbTranslator(nllbDir.getAbsolutePath(), tok);
                    nllb.init();
                    translator.setNllb(nllb);
                    offlineTranslator = nllb;
                    android.util.Log.i(TAG, "NLLB 离线翻译就绪");
                } catch (Throwable e) {
                    android.util.Log.e(TAG, "NLLB 初始化失败: " + e.getMessage(), e);
                }
                final boolean ok = eng.isAsrReady() && eng.isTtsReady();
                final String report = eng.getInitReport();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        engineReady = ok;
                        if (ok) {
                            setStatus("离线引擎就绪（识别·翻译·合成全在本机）", R.color.success);
                            updateHistory("内置引擎已就绪 · 全程无需联网");
                        } else {
                            setStatus("离线引擎加载失败", R.color.listening);
                            tvEngine.setText(report);
                            Toast.makeText(MainActivity.this, "离线模型加载失败：" + report, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMISSION);
        }
    }

    private void bindViews() {
        tvStatus = findViewById(R.id.tvStatus);
        tvHeard = findViewById(R.id.tvHeard);
        tvTranslated = findViewById(R.id.tvTranslated);
        tvEngine = findViewById(R.id.tvEngine);
        tvMicHint = findViewById(R.id.tvMicHint);
        tvHistory = findViewById(R.id.tvHistory);
        statusDot = findViewById(R.id.statusDot);
        btnMic = findViewById(R.id.btnMic);
        btnSettings = findViewById(R.id.btnSettings);
        btnModeAuto = findViewById(R.id.btnModeAuto);
        btnModeEnZh = findViewById(R.id.btnModeEnZh);
        btnModeZhEn = findViewById(R.id.btnModeZhEn);
        cbAutospeak = findViewById(R.id.cbAutospeak);
        cbContinuous = findViewById(R.id.cbContinuous);
    }

    private void initListeners() {
        btnMic.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onMicClick(); }
        });
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, SettingsActivity.class)); }
        });
        btnModeAuto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Constants.MODE_AUTO); }
        });
        btnModeEnZh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Constants.MODE_EN_TO_ZH); }
        });
        btnModeZhEn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setMode(Constants.MODE_ZH_TO_EN); }
        });
        cbAutospeak.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean c) { settings.setAutoSpeak(c); }
        });
        cbContinuous.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean c) { settings.setContinuous(c); }
        });
    }

    private void setMode(int newMode) {
        if (mode == newMode) return;
        mode = newMode;
        settings.setMode(mode);
        applyModeUI();
    }

    private void applyModeUI() {
        Button[] buttons = new Button[]{btnModeAuto, btnModeEnZh, btnModeZhEn};
        int[] modes = new int[]{Constants.MODE_AUTO, Constants.MODE_EN_TO_ZH, Constants.MODE_ZH_TO_EN};
        for (int i = 0; i < buttons.length; i++) {
            boolean selected = mode == modes[i];
            buttons[i].setBackgroundResource(selected ? R.drawable.bg_mode_selected : R.drawable.bg_mode_unselected);
            buttons[i].setTextColor(selected ? 0xFFFFFFFF : getResources().getColor(R.color.text_sub));
        }
        String label = mode == Constants.MODE_AUTO ? "自动互译（自动判断中英文）"
                : (mode == Constants.MODE_EN_TO_ZH ? "英文 → 中文" : "中文 → 英文");
        setStatus("已切换到「" + label + "」", R.color.primary);
        if (mode == Constants.MODE_AUTO) {
            activeSrcLang = Constants.LANG_EN;
            activeTargetLang = Constants.LANG_ZH;
        } else {
            activeSrcLang = mode == Constants.MODE_EN_TO_ZH ? Constants.LANG_EN : Constants.LANG_ZH;
            activeTargetLang = LanguageDetector.opposite(activeSrcLang);
        }
        if (tvMicHint != null && !recording && engineReady) {
            tvMicHint.setText("点击麦克风说话 · 点此手动输入");
        }
    }

    private void onMicClick() {
        if (processing) return;
        if (!engineReady || offline == null || !offline.isAsrReady()) {
            Toast.makeText(this, "离线引擎尚未就绪", Toast.LENGTH_SHORT).show();
            return;
        }
        if (recording) {
            recording = false;
            audio.stopRecord();
            btnMic.setBackgroundResource(R.drawable.bg_mic_idle);
            setStatus("正在识别语音…", R.color.primary);
        } else {
            startRecord();
        }
    }

    private void startRecord() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERMISSION);
            return;
        }
        try {
            audio.startRecord();
            recording = true;
            btnMic.setBackgroundResource(R.drawable.bg_mic_listening);
            setStatus("正在聆听… 说完再点一次麦克风", R.color.listening);
            tvMicHint.setText("正在录音，说完点击麦克风结束");

            executor.execute(new Runnable() {
                @Override public void run() {
                    final float[] samples = audio.recordUntilStop(new AudioHelper.LevelListener() {
                        @Override public void onLevel(final float rms) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    float scale = 1f + Math.min(rms * 10f, 1f) * 0.15f;
                                    btnMic.setScaleX(scale);
                                    btnMic.setScaleY(scale);
                                }
                            });
                        }
                    });
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            btnMic.setScaleX(1f);
                            btnMic.setScaleY(1f);
                        }
                    });
                    if (samples == null || samples.length < 1600) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                setStatus("录音太短，请重试", R.color.listening);
                                processing = false;
                            }
                        });
                        return;
                    }
                    final int curMode = mode;
                    if (curMode == Constants.MODE_AUTO) {
                        // 自动模式：一次识别同时得到原文和语种，再翻成另一种语言
                        final OfflineEngine.AutoResult auto = offline.recognizeAuto(samples);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (auto == null || TextUtils.isEmpty(auto.text)) {
                                    setStatus("未识别到语音，请重试", R.color.listening);
                                    processing = false;
                                } else {
                                    activeSrcLang = auto.lang;
                                    activeTargetLang = LanguageDetector.opposite(auto.lang);
                                    String tag = Constants.LANG_EN.equals(auto.lang) ? "[英文] " : "[中文] ";
                                    tvHeard.setText(tag + auto.text);
                                    updateHistory(tag + auto.text);
                                    processText(auto.text, activeSrcLang, activeTargetLang);
                                }
                            }
                        });
                    } else {
                        final boolean zhToEn = curMode == Constants.MODE_ZH_TO_EN;
                        // ZH→EN: Whisper translate 直接把中文语音转成英文文本
                        // EN→ZH: 按英文 transcribe 出原文，再交给 NLLB 翻译
                        final String text = zhToEn
                                ? offline.recognizeToEnglish(samples)
                                : offline.recognize(samples, Constants.LANG_EN);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (TextUtils.isEmpty(text)) {
                                    setStatus("未识别到语音，请重试", R.color.listening);
                                    processing = false;
                                } else if (zhToEn) {
                                    // 已经是英文译文，直接显示并播报
                                    tvHeard.setText("中文语音 → 英文");
                                    activeSrcLang = Constants.LANG_ZH;
                                    activeTargetLang = Constants.LANG_EN;
                                    onTranslatedResult(text, "Whisper 直译");
                                } else {
                                    tvHeard.setText(text);
                                    activeSrcLang = Constants.LANG_EN;
                                    activeTargetLang = Constants.LANG_ZH;
                                    processText(text, activeSrcLang, activeTargetLang);
                                }
                            }
                        });
                    }
                }
            });
        } catch (Throwable e) {
            Log.e(TAG, "录音启动失败", e);
            Toast.makeText(this, "麦克风启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            recording = false;
        }
    }

    private void showTextInputDialog() {
        final EditText input = new EditText(this);
        input.setHint(mode == Constants.MODE_AUTO ? "输入英文或中文，自动互译"
                : (mode == Constants.MODE_EN_TO_ZH ? "请输入英文" : "请输入中文"));
        input.setPadding(32, 24, 32, 24);
        new AlertDialog.Builder(this)
                .setTitle("手动输入文字")
                .setMessage("也可直接输入文字，体验翻译与离线播报")
                .setView(input)
                .setPositiveButton("翻译并播报", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String text = input.getText().toString().trim();
                        if (!TextUtils.isEmpty(text)) {
                            tvHeard.setText(text);
                            processText(text);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "麦克风权限已开启", Toast.LENGTH_SHORT).show();
            } else {
                setStatus("麦克风权限被拒绝，请在系统设置中开启", R.color.listening);
                tvMicHint.setText("点此手动输入文字");
            }
        }
    }

    /** 单参数入口：自动模式下按文本字符自动判语种；手动模式按当前模式 */
    private void processText(final String text) {
        if (TextUtils.isEmpty(text)) return;
        String src = mode == Constants.MODE_AUTO
                ? LanguageDetector.detect(text, null)
                : (mode == Constants.MODE_EN_TO_ZH ? Constants.LANG_EN : Constants.LANG_ZH);
        processText(text, src, LanguageDetector.opposite(src));
    }

    private void processText(final String text, final String srcLang, final String tgtLang) {
        if (TextUtils.isEmpty(text)) return;
        activeSrcLang = srcLang;
        activeTargetLang = tgtLang;
        processing = true;
        setStatus(Constants.LANG_EN.equals(srcLang) ? "识别为英文，正在翻译成中文…" : "识别为中文，正在翻译成英文…",
                R.color.primary);
        tvEngine.setText("");

        translator.translate(text, srcLang, tgtLang, new TranslationEngine.Callback() {
            @Override public void onSuccess(final String translated, final String engineName) {
                onTranslatedResult(translated, engineName);
            }
            @Override public void onError(final String message) {
                tvTranslated.setText(message);
                tvEngine.setText("");
                setStatus("翻译失败", R.color.listening);
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                processing = false;
                scheduleContinuous();
            }
        });
    }

    /** 显示译文并离线播报（两种翻译路径共用） */
    private void onTranslatedResult(String translated, String engineName) {
        tvTranslated.setText(translated);
        tvEngine.setText("via " + engineName + " · 离线合成");
        updateHistory("→ " + translated);
        speakOffline(translated);
    }

    private void speakOffline(final String text) {
        if (!settings.isAutoSpeak()) {
            setStatus("翻译完成（自动播报已关闭）", R.color.success);
            processing = false;
            scheduleContinuous();
            return;
        }
        if (offline == null || !offline.isTtsReady()) {
            setStatus("译文已显示（离线合成未就绪）", R.color.success);
            processing = false;
            scheduleContinuous();
            return;
        }
        setStatus("正在离线合成并播报…", R.color.success);
        // 音色按目标语言选择（自动模式下方向是动态判定的）
        final int sid = Constants.LANG_ZH.equals(activeTargetLang)
                ? OfflineEngine.SID_ZH_FEMALE : OfflineEngine.SID_EN_FEMALE;
        final float speed = settings.getTtsRate();

        executor.execute(new Runnable() {
            @Override public void run() {
                final OfflineEngine.AudioResult result = offline.synthesize(text, sid, speed);
                if (result != null) AudioHelper.playPcm(result.pcm, result.sampleRate);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        setStatus(result != null ? "播报完成" : "合成失败，已显示文字", R.color.success);
                        processing = false;
                        scheduleContinuous();
                    }
                });
            }
        });
    }

    private void scheduleContinuous() {
        if (settings.isContinuous()) {
            btnMic.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!processing && !recording && engineReady) startRecord();
                }
            }, 1000);
        }
    }

    private void setStatus(String text, int colorRes) {
        tvStatus.setText(text);
        try { statusDot.setBackgroundColor(getResources().getColor(colorRes)); }
        catch (Exception e) { statusDot.setBackgroundColor(0xFF5B6EE1); }
    }

    private void updateHistory(String line) {
        history = line + "\n\n" + history;
        String[] parts = history.split("\n\n");
        if (parts.length > 5) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5; i++) sb.append(parts[i]).append("\n\n");
            history = sb.toString();
        }
        tvHistory.setText(history.trim());
    }

    @Override protected void onResume() {
        super.onResume();
        mode = settings.getMode();
        applyModeUI();
        cbAutospeak.setChecked(settings.isAutoSpeak());
        cbContinuous.setChecked(settings.isContinuous());
    }

    @Override protected void onDestroy() {
        recording = false;
        audio.stopRecord();
        if (offline != null) offline.release();
        if (offlineTranslator != null) { try { offlineTranslator.close(); } catch (Throwable ignored) {} }
        executor.shutdownNow();
        super.onDestroy();
    }
}
