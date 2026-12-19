package com.example.voicetranslator;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 多服务商翻译引擎：按配置的优先级逐个尝试，失败自动降级。
 * 全部失败时回退到内置离线常用短语词典。
 */
public class TranslationEngine {
    private static final String TAG = "TranslationEngine";

    public interface Callback {
        void onSuccess(String translated, String engineName);
        void onError(String message);
    }

    public static class Result {
        boolean ok;
        String text;
        String engine;
        String error;

        static Result ok(String text, String engine) {
            Result r = new Result();
            r.ok = true;
            r.text = text;
            r.engine = engine;
            return r;
        }

        static Result fail(String error) {
            Result r = new Result();
            r.ok = false;
            r.error = error;
            return r;
        }
    }

    private final Settings settings;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private NllbTranslator nllb;

    public TranslationEngine(Settings settings) {
        this.settings = settings;
    }

    /** 注入内置离线翻译引擎（NLLB）。设置后优先使用它，完全离线。 */
    public void setNllb(NllbTranslator nllb) {
        this.nllb = nllb;
    }

    public void translate(final String text, final String fromLang, final String toLang,
                          final Callback callback) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                Result result = doTranslate(text, fromLang, toLang);
                final Result finalResult = result;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finalResult.ok) {
                            callback.onSuccess(finalResult.text, finalResult.engine);
                        } else {
                            callback.onError(finalResult.error);
                        }
                    }
                });
            }
        });
    }

    /** 同步翻译，供设置页测试使用 */
    public Result translateSync(String text, String fromLang, String toLang) {
        return doTranslate(text, fromLang, toLang);
    }

    private Result doTranslate(String text, String fromLang, String toLang) {
        String provider = settings.getProvider();
        String lastError = "翻译失败";

        // 内置离线翻译优先（完全不联网）
        if (nllb != null && nllb.isReady()) {
            String sl = Constants.LANG_EN.equals(fromLang)
                    ? NllbTokenizer.LANG_EN : NllbTokenizer.LANG_ZH;
            String tl = Constants.LANG_EN.equals(toLang)
                    ? NllbTokenizer.LANG_EN : NllbTokenizer.LANG_ZH;
            String out = nllb.translate(text, sl, tl);
            if (out != null && !out.isEmpty()) {
                return Result.ok(out, "离线 NLLB");
            }
        }

        if (Constants.PROVIDER_AUTO.equals(provider)) {
            // 自动模式：有密钥优先百度（国内稳定），然后 Google、有道、MyMemory
            if (!settings.getAppId().isEmpty() && !settings.getApiKey().isEmpty()) {
                Result r = tryBaidu(text, fromLang, toLang);
                if (r.ok) return r;
                lastError = r.error;
            }
            Result r = tryGoogle(text, fromLang, toLang);
            if (r.ok) return r;
            lastError = r.error;

            r = tryYoudao(text, fromLang, toLang);
            if (r.ok) return r;
            lastError = r.error;

            r = tryMymemory(text, fromLang, toLang);
            if (r.ok) return r;
            lastError = r.error;
        } else {
            Result r;
            if (Constants.PROVIDER_BAIDU.equals(provider)) {
                r = tryBaidu(text, fromLang, toLang);
            } else if (Constants.PROVIDER_GOOGLE.equals(provider)) {
                r = tryGoogle(text, fromLang, toLang);
            } else if (Constants.PROVIDER_YOUDAO.equals(provider)) {
                r = tryYoudao(text, fromLang, toLang);
            } else if (Constants.PROVIDER_MYMEMORY.equals(provider)) {
                r = tryMymemory(text, fromLang, toLang);
            } else if (Constants.PROVIDER_CUSTOM.equals(provider)) {
                r = tryCustom(text, fromLang, toLang);
            } else {
                r = Result.fail("未知翻译服务");
            }
            if (r.ok) return r;
            lastError = r.error;
        }

        // 最后尝试离线词典
        String offline = offlineTranslate(text, fromLang, toLang);
        if (offline != null) {
            return Result.ok(offline, "离线词典");
        }
        return Result.fail(lastError);
    }

    // ---------- 各翻译服务 ----------

    private Result tryGoogle(String text, String from, String to) {
        try {
            String sl = Constants.LANG_EN.equals(from) ? "en" : "zh-CN";
            String tl = Constants.LANG_EN.equals(to) ? "en" : "zh-CN";
            String url = "https://translate.googleapis.com/translate_a/single"
                    + "?client=gtx&sl=" + sl + "&tl=" + tl + "&dt=t&q=" + enc(text);
            String body = httpGet(url, null);
            JSONArray outer = new JSONArray(body);
            JSONArray sentence = outer.getJSONArray(0);
            JSONArray first = sentence.getJSONArray(0);
            String translated = first.getString(0);
            if (translated == null || translated.isEmpty()) return Result.fail("Google 返回空结果");
            return Result.ok(translated, "Google");
        } catch (Exception e) {
            Log.w(TAG, "google failed: " + e.getMessage());
            return Result.fail("Google 翻译失败");
        }
    }

    private Result tryMymemory(String text, String from, String to) {
        try {
            String sl = Constants.LANG_EN.equals(from) ? "en" : "zh-CN";
            String tl = Constants.LANG_EN.equals(to) ? "en" : "zh-CN";
            String url = "https://api.mymemory.translated.net/get?q=" + enc(text)
                    + "&langpair=" + sl + "%7C" + tl;
            String body = httpGet(url, null);
            JSONObject obj = new JSONObject(body);
            String translated = obj.getJSONObject("responseData").getString("translatedText");
            if (translated == null || translated.isEmpty()
                    || translated.toUpperCase().contains("MYMEMORY WARNING")) {
                return Result.fail("MyMemory 额度用尽");
            }
            return Result.ok(translated, "MyMemory");
        } catch (Exception e) {
            Log.w(TAG, "mymemory failed: " + e.getMessage());
            return Result.fail("MyMemory 翻译失败");
        }
    }

    private Result tryYoudao(String text, String from, String to) {
        try {
            String type;
            if (Constants.LANG_EN.equals(from)) {
                type = "EN2ZH_CN";
            } else {
                type = "ZH_CN2EN";
            }
            String url = "https://fanyi.youdao.com/translate?doctype=json&type=" + type
                    + "&i=" + enc(text);
            String body = httpGet(url, null);
            JSONObject obj = new JSONObject(body);
            int code = obj.optInt("errorCode", -1);
            if (code != 0) return Result.fail("有道翻译失败");
            JSONArray result = obj.getJSONArray("translateResult");
            String translated = result.getJSONArray(0).getJSONObject(0).getString("tgt");
            if (translated == null || translated.isEmpty()) return Result.fail("有道返回空结果");
            return Result.ok(translated, "有道");
        } catch (Exception e) {
            Log.w(TAG, "youdao failed: " + e.getMessage());
            return Result.fail("有道翻译失败");
        }
    }

    private Result tryBaidu(String text, String from, String to) {
        try {
            String appid = settings.getAppId();
            String key = settings.getApiKey();
            if (appid.isEmpty() || key.isEmpty()) return Result.fail("未配置百度密钥");
            String sl = Constants.LANG_EN.equals(from) ? "en" : "zh";
            String tl = Constants.LANG_EN.equals(to) ? "en" : "zh";
            String salt = String.valueOf(System.currentTimeMillis());
            String sign = md5(appid + text + salt + key);
            String url = "https://fanyi-api.baidu.com/api/trans/vip/translate"
                    + "?q=" + enc(text) + "&from=" + sl + "&to=" + tl
                    + "&appid=" + enc(appid) + "&salt=" + salt + "&sign=" + sign;
            String body = httpGet(url, null);
            JSONObject obj = new JSONObject(body);
            if (obj.has("error_code")) return Result.fail("百度翻译错误：" + obj.getString("error_code"));
            JSONArray arr = obj.getJSONArray("trans_result");
            String translated = arr.getJSONObject(0).getString("dst");
            if (translated == null || translated.isEmpty()) return Result.fail("百度返回空结果");
            return Result.ok(translated, "百度");
        } catch (Exception e) {
            Log.w(TAG, "baidu failed: " + e.getMessage());
            return Result.fail("百度翻译失败");
        }
    }

    private Result tryCustom(String text, String from, String to) {
        try {
            String template = settings.getCustomUrl();
            if (template.isEmpty()) return Result.fail("未配置自定义接口");
            String sl = Constants.LANG_EN.equals(from) ? "en" : "zh";
            String tl = Constants.LANG_EN.equals(to) ? "en" : "zh";
            String url = template.replace("{q}", enc(text))
                    .replace("{sl}", sl).replace("{tl}", tl);
            String body = httpGet(url, null);
            JSONObject obj = new JSONObject(body);
            String translated = null;
            if (obj.has("translatedText")) translated = obj.getString("translatedText");
            else if (obj.has("text")) translated = obj.getString("text");
            else if (obj.has("dst")) translated = obj.getString("dst");
            else if (obj.has("result")) translated = obj.getString("result");
            if (translated == null || translated.isEmpty()) return Result.fail("自定义接口返回格式不正确");
            return Result.ok(translated, "自定义接口");
        } catch (Exception e) {
            Log.w(TAG, "custom failed: " + e.getMessage());
            return Result.fail("自定义接口调用失败");
        }
    }

    // ---------- HTTP 工具 ----------

    private String httpGet(String urlString, Map<String, String> headers) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setDoInput(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) VoiceTranslator/1.0");
        conn.setRequestProperty("Accept", "application/json, text/plain, */*");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        conn.connect();
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new Exception("HTTP " + code);
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) sb.append(line);
        reader.close();
        conn.disconnect();
        return sb.toString();
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String md5(String s) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        byte[] bytes = digest.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    // ---------- 离线常用短语词典 ----------

    private static final Map<String, String> DICT = new HashMap<String, String>();
    static {
        // 英文 -> 中文
        DICT.put("hello", "你好");
        DICT.put("hi", "你好");
        DICT.put("good morning", "早上好");
        DICT.put("good evening", "晚上好");
        DICT.put("thank you", "谢谢");
        DICT.put("thanks", "谢谢");
        DICT.put("sorry", "对不起");
        DICT.put("yes", "是的");
        DICT.put("no", "不");
        DICT.put("please", "请");
        DICT.put("goodbye", "再见");
        DICT.put("bye", "再见");
        DICT.put("how are you", "你好吗？");
        DICT.put("i love you", "我爱你");
        DICT.put("what is your name", "你叫什么名字？");
        DICT.put("nice to meet you", "很高兴见到你");
        DICT.put("help", "救命");
        DICT.put("ok", "好的");
        DICT.put("okay", "好的");
        // 中文 -> 英文
        DICT.put("你好", "Hello");
        DICT.put("谢谢", "Thank you");
        DICT.put("对不起", "Sorry");
        DICT.put("再见", "Goodbye");
        DICT.put("是的", "Yes");
        DICT.put("不", "No");
        DICT.put("请", "Please");
        DICT.put("早上好", "Good morning");
        DICT.put("晚上好", "Good evening");
        DICT.put("我爱你", "I love you");
        DICT.put("你叫什么名字", "What is your name?");
        DICT.put("很高兴见到你", "Nice to meet you");
        DICT.put("救命", "Help");
        DICT.put("好的", "OK");
    }

    private String offlineTranslate(String text, String from, String to) {
        String key = text.trim().toLowerCase();
        return DICT.get(key);
    }
}
