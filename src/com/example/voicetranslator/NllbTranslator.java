package com.example.voicetranslator;

import android.util.Log;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * NLLB-200 distilled 600M 离线翻译引擎（英↔中），基于 ONNX Runtime。
 * 模型已解压到内部目录 modelDir。
 * decoder 为 merged 结构，用 use_cache_branch 区分首步/后续步。
 * 12 层、16 注意力头、每头 64 维、encoder hidden 1024。
 */
public class NllbTranslator {
    private static final String TAG = "NllbTranslator";

    private static final int NUM_LAYERS = 12;
    private static final int NUM_HEADS = 16;
    private static final int HEAD_DIM = 64;
    private static final int HIDDEN = 1024;
    private static final int EOS_ID = 2;
    private static final int MAX_TOKENS = 64;

    private final OrtEnvironment env;
    private OrtSession encoder;
    private OrtSession decoder;
    private final NllbTokenizer tokenizer;
    private final String modelDir;

    public NllbTranslator(String modelDir, NllbTokenizer tokenizer) {
        this.modelDir = modelDir;
        this.tokenizer = tokenizer;
        this.env = OrtEnvironment.getEnvironment();
    }

    public void init() throws Exception {
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        opts.setIntraOpNumThreads(2);
        opts.setInterOpNumThreads(1);
        encoder = env.createSession(new File(modelDir, "encoder_model_quantized.onnx").getAbsolutePath(), opts);
        decoder = env.createSession(new File(modelDir, "decoder_model_merged_quantized.onnx").getAbsolutePath(), opts);
        Log.i(TAG, "NLLB 初始化成功");
    }

    public boolean isReady() { return encoder != null && decoder != null; }

    /** srcLang/tgtLang 用 NllbTokenizer.LANG_EN / LANG_ZH */
    public String translate(String text, String srcLang, String tgtLang) {
        if (!isReady()) return null;
        try {
            // 编码（词表 encode 已含源语言标签与 EOS）
            int[] inputIds = tokenizer.encode(text, srcLang);
            int seqLen = inputIds.length;
            long[] idsArr = new long[seqLen];
            for (int i = 0; i < seqLen; i++) idsArr[i] = inputIds[i];
            long[] ones = new long[seqLen];
            for (int i = 0; i < seqLen; i++) ones[i] = 1;

            // ---------- encoder ----------
            float[] hidden;
            OnnxTensor encIds = OnnxTensor.createTensor(env, LongBuffer.wrap(idsArr), new long[]{1, seqLen});
            OnnxTensor encMask = OnnxTensor.createTensor(env, LongBuffer.wrap(ones), new long[]{1, seqLen});
            Map<String, OnnxTensor> encFeed = new HashMap<>();
            encFeed.put("input_ids", encIds);
            encFeed.put("attention_mask", encMask);
            try (OrtSession.Result encRes = encoder.run(encFeed)) {
                FloatBuffer fb = ((OnnxTensor) encRes.get(0)).getFloatBuffer();
                hidden = new float[fb.remaining()];
                fb.get(hidden);
            } finally {
                encIds.close();
                encMask.close();
            }

            // ---------- decoder 自回归 ----------
            // past[l][kv][0]=decoder K/V(递推), [1]=encoder K/V(仅首步保存)
            float[][][][] past = new float[NUM_LAYERS][2][2][];
            int pastDecLen = 0;
            int curTok = EOS_ID;               // 首步输入 EOS
            int tgtLangId = tokenizer.tokenToId(tgtLang);
            boolean firstStep = true;
            int[] outIds = new int[MAX_TOKENS];
            int outLen = 0;

            for (int step = 0; step < MAX_TOKENS; step++) {
                Map<String, OnnxTensor> feed = new HashMap<>();
                OnnxTensor decIds = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{curTok}), new long[]{1, 1});
                OnnxTensor encMaskT = OnnxTensor.createTensor(env, LongBuffer.wrap(ones), new long[]{1, seqLen});
                OnnxTensor hsT = OnnxTensor.createTensor(env, FloatBuffer.wrap(hidden), new long[]{1, seqLen, HIDDEN});
                ByteBuffer ub = ByteBuffer.allocate(1);
                ub.put((byte) (step > 0 ? 1 : 0));
                ub.flip();
                OnnxTensor useCacheT = OnnxTensor.createTensor(env, ub, new long[]{1}, OnnxJavaType.BOOL);
                feed.put("input_ids", decIds);
                feed.put("encoder_attention_mask", encMaskT);
                feed.put("encoder_hidden_states", hsT);
                feed.put("use_cache_branch", useCacheT);

                for (int l = 0; l < NUM_LAYERS; l++) {
                    for (int kv = 0; kv < 2; kv++) {
                        String kn = kv == 0 ? ".key" : ".value";
                        float[] d = past[l][kv][0];
                        if (d == null) d = new float[0];
                        feed.put("past_key_values." + l + ".decoder" + kn,
                                OnnxTensor.createTensor(env, FloatBuffer.wrap(d),
                                        new long[]{1, NUM_HEADS, pastDecLen, HEAD_DIM}));
                        float[] e = past[l][kv][1];
                        if (e == null) e = new float[0];
                        int elen = e.length / (NUM_HEADS * HEAD_DIM);
                        feed.put("past_key_values." + l + ".encoder" + kn,
                                OnnxTensor.createTensor(env, FloatBuffer.wrap(e),
                                        new long[]{1, NUM_HEADS, elen, HEAD_DIM}));
                    }
                }

                int nextTok;
                try (OrtSession.Result res = decoder.run(feed)) {
                    FloatBuffer lb = ((OnnxTensor) res.get(0)).getFloatBuffer();
                    float[] logits = new float[lb.remaining()];
                    lb.get(logits);
                    int best = 0;
                    float max = logits[0];
                    for (int i = 1; i < logits.length; i++) {
                        if (logits[i] > max) { max = logits[i]; best = i; }
                    }
                    nextTok = best;

                    // 更新 decoder K/V（每步递推）；encoder K/V 仅首步保存
                    for (int l = 0; l < NUM_LAYERS; l++) {
                        for (int kv = 0; kv < 2; kv++) {
                            FloatBuffer pb = ((OnnxTensor) res.get(1 + l * 4 + kv)).getFloatBuffer();
                            float[] pv = new float[pb.remaining()];
                            pb.get(pv);
                            past[l][kv][0] = pv;
                            if (step == 0) {
                                FloatBuffer eb = ((OnnxTensor) res.get(3 + l * 4 + kv)).getFloatBuffer();
                                float[] ev = new float[eb.remaining()];
                                eb.get(ev);
                                past[l][kv][1] = ev;
                            }
                        }
                    }
                    pastDecLen++;
                } finally {
                    decIds.close();
                    encMaskT.close();
                    hsT.close();
                    useCacheT.close();
                    OnnxValue.close(feed);
                }

                if (firstStep) {
                    // 强制目标语言 token 作为第一个生成 token
                    nextTok = tgtLangId;
                    firstStep = false;
                } else {
                    if (nextTok == EOS_ID) break;
                    outIds[outLen++] = nextTok;
                }
                curTok = nextTok;
            }

            int[] resultIds = new int[outLen];
            System.arraycopy(outIds, 0, resultIds, 0, outLen);
            String out = tokenizer.decode(resultIds);
            Log.i(TAG, "翻译: " + text + " -> " + out);
            return out;
        } catch (Throwable e) {
            Log.e(TAG, "翻译失败: " + e.getMessage(), e);
            return null;
        }
    }

    public void close() {
        try { if (encoder != null) encoder.close(); } catch (Exception ignored) {}
        try { if (decoder != null) decoder.close(); } catch (Exception ignored) {}
        encoder = null;
        decoder = null;
    }
}
