package com.example.voicetranslator;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.util.Log;

/**
 * 音频采集与播放：AudioRecord 采集 16kHz 单声道 PCM 供离线 ASR，
 * AudioTrack 播放离线 TTS 生成的 PCM。
 */
public class AudioHelper {
    private static final String TAG = "AudioHelper";
    public static final int SAMPLE_RATE = 16000;

    private AudioRecord recorder;
    private int minBufSize;

    public interface LevelListener {
        void onLevel(float rms);
    }

    public synchronized void startRecord() {
        stopRecord();
        minBufSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minBufSize <= 0) minBufSize = SAMPLE_RATE * 2;
        recorder = new AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufSize * 4);
        recorder.startRecording();
    }

    /**
     * 采集语音直到 stopRecord() 被调用。同时回调音量用于 UI 波形反馈。
     * 返回 16kHz float PCM。
     */
    public float[] recordUntilStop(LevelListener listener) {
        if (recorder == null) return new float[0];
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[Math.max(minBufSize, 3200)];
        while (isRecording()) {
            int n = recorder.read(buf, 0, buf.length);
            if (n > 0) {
                baos.write(buf, 0, n);
                if (listener != null) {
                    double sum = 0;
                    for (int i = 0; i < n; i += 2) {
                        short s = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                        sum += (double) s * s;
                    }
                    int cnt = Math.max(1, n / 2);
                    float rms = (float) Math.sqrt(sum / cnt) / 32768f;
                    listener.onLevel(rms);
                }
            }
        }
        byte[] pcm = baos.toByteArray();
        float[] floats = new float[pcm.length / 2];
        for (int i = 0; i < floats.length; i++) {
            short s = (short) ((pcm[i * 2] & 0xff) | (pcm[i * 2 + 1] << 8));
            floats[i] = s / 32768f;
        }
        return floats;
    }

    public synchronized void stopRecord() {
        if (recorder != null) {
            try { recorder.stop(); } catch (Throwable ignored) {}
            recorder.release();
            recorder = null;
        }
    }

    public synchronized boolean isRecording() {
        return recorder != null && recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING;
    }

    /** 同步播放离线 TTS 生成的 PCM，播放完成才返回 */
    public static void playPcm(byte[] pcm, int sampleRate) {
        if (pcm == null || pcm.length == 0) return;
        int bufSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack(
                android.media.AudioManager.STREAM_MUSIC,
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(bufSize, pcm.length),
                AudioTrack.MODE_STATIC);
        track.write(pcm, 0, pcm.length);
        track.play();
        // 等待播放完成
        int durationMs = pcm.length * 1000 / (sampleRate * 2);
        try { Thread.sleep(durationMs + 120); } catch (InterruptedException ignored) {}
        track.stop();
        track.release();
        Log.d(TAG, "播放完成, 时长=" + durationMs + "ms");
    }
}
