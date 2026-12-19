package com.example.voicetranslator;

import android.content.Context;
import android.content.SharedPreferences;

public class Settings {
    private final SharedPreferences prefs;

    public Settings(Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getProvider() {
        return prefs.getString(Constants.PREF_PROVIDER, Constants.PROVIDER_AUTO);
    }

    public void setProvider(String provider) {
        prefs.edit().putString(Constants.PREF_PROVIDER, provider).apply();
    }

    public String getAppId() {
        return prefs.getString(Constants.PREF_APPID, "");
    }

    public void setAppId(String appId) {
        prefs.edit().putString(Constants.PREF_APPID, appId).apply();
    }

    public String getApiKey() {
        return prefs.getString(Constants.PREF_APIKEY, "");
    }

    public void setApiKey(String apiKey) {
        prefs.edit().putString(Constants.PREF_APIKEY, apiKey).apply();
    }

    public String getCustomUrl() {
        return prefs.getString(Constants.PREF_CUSTOM_URL, "");
    }

    public void setCustomUrl(String url) {
        prefs.edit().putString(Constants.PREF_CUSTOM_URL, url).apply();
    }

    public float getTtsRate() {
        // 存储为 0..20 的整数，转换为 0.5..1.5 的倍率
        int v = prefs.getInt(Constants.PREF_TTS_RATE, 10);
        return 0.5f + v * 0.05f;
    }

    public void setTtsRate(int v) {
        prefs.edit().putInt(Constants.PREF_TTS_RATE, v).apply();
    }

    public int getTtsRateProgress() {
        return prefs.getInt(Constants.PREF_TTS_RATE, 10);
    }

    public float getTtsPitch() {
        int v = prefs.getInt(Constants.PREF_TTS_PITCH, 10);
        return 0.5f + v * 0.05f;
    }

    public void setTtsPitch(int v) {
        prefs.edit().putInt(Constants.PREF_TTS_PITCH, v).apply();
    }

    public int getTtsPitchProgress() {
        return prefs.getInt(Constants.PREF_TTS_PITCH, 10);
    }

    public int getMode() {
        return prefs.getInt(Constants.PREF_MODE, Constants.MODE_EN_TO_ZH);
    }

    public void setMode(int mode) {
        prefs.edit().putInt(Constants.PREF_MODE, mode).apply();
    }

    public boolean isAutoSpeak() {
        return prefs.getBoolean(Constants.PREF_AUTOSPEAK, true);
    }

    public void setAutoSpeak(boolean value) {
        prefs.edit().putBoolean(Constants.PREF_AUTOSPEAK, value).apply();
    }

    public boolean isContinuous() {
        return prefs.getBoolean(Constants.PREF_CONTINUOUS, false);
    }

    public void setContinuous(boolean value) {
        prefs.edit().putBoolean(Constants.PREF_CONTINUOUS, value).apply();
    }

    public void reset() {
        prefs.edit().clear().apply();
    }
}
