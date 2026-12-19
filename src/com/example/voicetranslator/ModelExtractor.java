package com.example.voicetranslator;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把 assets 里的大模型解压到 app 内部目录，供 ONNX Runtime 从文件路径加载。
 * 只在首次启动或版本变化时解压，用标记文件判断。
 */
public class ModelExtractor {
    private static final String TAG = "ModelExtractor";
    private static final String MARKER = "nllb_v1_ready";

    /** 返回模型根目录 filesDir/model；boolean 表示是否首次解压完成 */
    public static File ensureExtracted(Context ctx) {
        File root = new File(ctx.getFilesDir(), "model");
        File marker = new File(root, MARKER);
        // 检查关键文件是否齐全
        File enc = new File(root, "nllb/encoder_model_quantized.onnx");
        File voc = new File(root, "tokenizer/vocab.bin");
        if (marker.exists() && enc.exists() && enc.length() > 0 && voc.exists()) {
            Log.i(TAG, "模型已解压，跳过");
            return root;
        }
        Log.i(TAG, "首次解压模型到 " + root);
        root.mkdirs();
        try {
            copyAssets(ctx.getAssets(), "model", root);
            // 解压 ORT JNI 库到 filesDir/ortlib（用于 System.load 绝对路径）
            File ortlib = new File(ctx.getFilesDir(), "ortlib");
            ortlib.mkdirs();
            String abi = android.os.Build.CPU_ABI;
            AssetManager am = ctx.getAssets();
            String[] libs = am.list("ortlibs/" + abi);
            if (libs == null || libs.length == 0) {
                // 回退 arm64
                abi = "arm64-v8a";
                libs = am.list("ortlibs/" + abi);
            }
            if (libs != null) {
                for (String lib : libs) {
                    if (!lib.endsWith(".so")) continue;
                    InputStream in = am.open("ortlibs/" + abi + "/" + lib);
                    OutputStream out = new FileOutputStream(new File(ortlib, lib));
                    copyStream(in, out);
                    out.close(); in.close();
                }
            }
            new File(root, MARKER).createNewFile();
            Log.i(TAG, "模型解压完成");
        } catch (Exception e) {
            Log.e(TAG, "解压失败: " + e.getMessage(), e);
        }
        return root;
    }

    /** JNI 库绝对路径（供 ORT Java 加载，避免与 sherpa 的 libonnxruntime.so 冲突） */
    public static File ortJniLib(Context ctx) {
        return new File(ctx.getFilesDir(), "ortlib/libonnxruntime4j_jni.so");
    }

    private static void copyAssets(AssetManager am, String srcRel, File dstDir) throws Exception {
        String[] items = am.list(srcRel);
        if (items == null) return;
        for (String item : items) {
            String rel = srcRel + "/" + item;
            // 用 try-open 判断是文件还是目录
            InputStream test;
            try {
                test = am.open(rel);
                // 是文件
                test.close();
                File dst = new File(dstDir, item);
                dst.getParentFile().mkdirs();
                InputStream in = am.open(rel);
                OutputStream out = new FileOutputStream(dst);
                copyStream(in, out);
                out.close(); in.close();
                Log.d(TAG, "copy " + rel + " -> " + dst.length());
            } catch (java.io.FileNotFoundException e) {
                // 是目录
                File sub = new File(dstDir, item);
                sub.mkdirs();
                copyAssets(am, rel, sub);
            }
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
