package com.example.voicetranslator;

/**
 * 中英文离线判别：基于识别文本自身的字符构成。
 * 比 Whisper 的语言 token 更稳（base 模型在短句上语言 token 可能误判，
 * 但 transcribe 出的文本语言通常是对的）。
 */
public final class LanguageDetector {
    private LanguageDetector() {}

    /** 返回 Constants.LANG_EN 或 Constants.LANG_ZH；无法判断时用 fallback */
    public static String detect(String text, String fallback) {
        if (text == null || text.trim().isEmpty()) {
            return fallback == null ? Constants.LANG_EN : fallback;
        }
        int cjk = 0;
        int latin = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf')) {
                cjk++;
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin++;
            }
        }
        if (cjk > 0 && cjk >= latin) return Constants.LANG_ZH;
        if (latin > 0) return Constants.LANG_EN;
        if (fallback != null && (Constants.LANG_EN.equals(fallback) || Constants.LANG_ZH.equals(fallback))) {
            return fallback;
        }
        return Constants.LANG_EN;
    }

    /** 自动模式的反向目标语言 */
    public static String opposite(String lang) {
        return Constants.LANG_EN.equals(lang) ? Constants.LANG_ZH : Constants.LANG_EN;
    }
}
