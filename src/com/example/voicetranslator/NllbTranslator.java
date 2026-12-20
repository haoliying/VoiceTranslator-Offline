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
            // 采用「全量重算」解码：每步把完整 decoder 序列喂入，use_cache_branch=false、past 全空。
            // 该 merged decoder 的 KV-cache 分支索引/维度极易出错，实测全量重算才与
            // HuggingFace 官方 generate 结果一致。短句下输入序列很短，性能可接受。
            // 首步 decoder 输入必须为 [EOS, 目标语言token] 两个 token（不是单个 EOS），
            // 这样模型才会从第 0 步就走目标语言的正确分布（如 hello->您好）。
            int tgtLangId = tokenizer.tokenToId(tgtLang);
            int[] decSeq = new int[MAX_TOKENS + 2];
            int decLen = 2;
            decSeq[0] = EOS_ID;
            decSeq[1] = tgtLangId;
            int[] outIds = new int[MAX_TOKENS];
            int outLen = 0;

            // 预建不变的张量：encoder mask / hidden states / use_cache=false / 空 past
            OnnxTensor encMaskT = OnnxTensor.createTensor(env, LongBuffer.wrap(ones), new long[]{1, seqLen});
            OnnxTensor hsT = OnnxTensor.createTensor(env, FloatBuffer.wrap(hidden), new long[]{1, seqLen, HIDDEN});
            ByteBuffer ub = ByteBuffer.allocate(1);
            ub.put((byte) 0); // use_cache_branch = false
            ub.flip();
            OnnxTensor useCacheT = OnnxTensor.createTensor(env, ub, new long[]{1}, OnnxJavaType.BOOL);
            // 空 KV：形状 [1,16,0,64]
            Map<String, OnnxTensor> emptyPast = new HashMap<>();
            float[] zero = new float[0];
            for (int l = 0; l < NUM_LAYERS; l++) {
                for (int kv = 0; kv < 2; kv++) {
                    String kn = kv == 0 ? ".key" : ".value";
                    emptyPast.put("past_key_values." + l + ".decoder" + kn,
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(zero), new long[]{1, NUM_HEADS, 0, HEAD_DIM}));
                    emptyPast.put("past_key_values." + l + ".encoder" + kn,
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(zero), new long[]{1, NUM_HEADS, 0, HEAD_DIM}));
                }
            }

            try {
                for (int step = 0; step < MAX_TOKENS; step++) {
                    Map<String, OnnxTensor> feed = new HashMap<>();
                    long[] decArr = new long[decLen];
                    for (int i = 0; i < decLen; i++) decArr[i] = decSeq[i];
                    OnnxTensor decIds = OnnxTensor.createTensor(env, LongBuffer.wrap(decArr), new long[]{1, decLen});
                    feed.put("input_ids", decIds);
                    feed.put("encoder_attention_mask", encMaskT);
                    feed.put("encoder_hidden_states", hsT);
                    feed.put("use_cache_branch", useCacheT);
                    feed.putAll(emptyPast);

                    int nextTok;
                    try (OrtSession.Result res = decoder.run(feed)) {
                        FloatBuffer lb = ((OnnxTensor) res.get(0)).getFloatBuffer();
                        float[] logits = new float[lb.remaining()];
                        lb.get(logits);
                        // logits 形状 [1, decLen, vocab]，取最后一个位置的分布
                        int vocab = logits.length / decLen;
                        int base = (decLen - 1) * vocab;
                        int best = 0;
                        float max = logits[base];
                        for (int i = 1; i < vocab; i++) {
                            if (logits[base + i] > max) { max = logits[base + i]; best = i; }
                        }
                        nextTok = best;
                    } finally {
                        // 只关闭每步新建的 decIds；其余为循环外共享张量，不能在此关闭
                        decIds.close();
                    }

                    if (nextTok == EOS_ID) break;
                    outIds[outLen++] = nextTok;
                    decSeq[decLen++] = nextTok; // 追加到 decoder 序列，下一步全量重算
                }
            } finally {
                encMaskT.close();
                hsT.close();
                useCacheT.close();
                OnnxValue.close(emptyPast);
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
