package com.example.voicetranslator;

public final class Constants {
    private Constants() {}

    // 语言内部标识
    public static final String LANG_EN = "en";
    public static final String LANG_ZH = "zh";

    // 模式
    public static final int MODE_AUTO = 2;       // 自动判断中英文并互译（默认）
    public static final int MODE_EN_TO_ZH = 0;
    public static final int MODE_ZH_TO_EN = 1;

    // 翻译服务
    public static final String PROVIDER_AUTO = "auto";
    public static final String PROVIDER_GOOGLE = "google";
    public static final String PROVIDER_MYMEMORY = "mymemory";
    public static final String PROVIDER_YOUDAO = "youdao";
    public static final String PROVIDER_BAIDU = "baidu";
    public static final String PROVIDER_CUSTOM = "custom";

    // SharedPreferences
    public static final String PREFS_NAME = "voice_translator_prefs";
    public static final String PREF_PROVIDER = "provider";
    public static final String PREF_APPID = "baidu_appid";
    public static final String PREF_APIKEY = "baidu_apikey";
    public static final String PREF_CUSTOM_URL = "custom_url";
    public static final String PREF_TTS_RATE = "tts_rate";
    public static final String PREF_TTS_PITCH = "tts_pitch";
    public static final String PREF_MODE = "mode";
    public static final String PREF_AUTOSPEAK = "autospeak";
    public static final String PREF_CONTINUOUS = "continuous";
}
