package com.horus.externalsessionprobe;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.audiofx.AudioEffect;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/**
 * Controlled external Android audio test app for HORUS M2.5 Phase B.
 * Creates an independent AudioTrack with a safe low-level -36 dBFS 997 Hz test tone,
 * announces standard ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION / CLOSE_AUDIO_EFFECT_CONTROL_SESSION
 * with its real OS-assigned audioSessionId, holds for 5 seconds, and releases cleanly.
 */
public class ProbeActivity extends Activity {
    private static final String TAG = "HorusExtProbe";
    private volatile boolean stopRequested = false;
    private Thread worker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("HORUS Controlled External Audio Session Probe\nPlaying safe -36 dBFS 997 Hz tone...");
        tv.setPadding(48, 96, 48, 48);
        setContentView(tv);

        int durationSec = getIntent().getIntExtra("duration_sec", 6);
        worker = new Thread(() -> runSession(Math.max(2, Math.min(durationSec, 15))), "HorusExtProbeAudio");
        worker.start();
    }

    private void runSession(int durationSec) {
        int sr = 48000;
        int minBytes = AudioTrack.getMinBufferSize(
            sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build())
            .setBufferSizeInBytes(Math.max(minBytes, sr / 5 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build();

        int sid = track.getAudioSessionId();
        Log.i(TAG, "TRACK_CREATED pkg=" + getPackageName() + " sid=" + sid + " sr=" + sr + " level=-36dBFS");

        // Broadcast standard Android OPEN_AUDIO_EFFECT_CONTROL_SESSION
        Intent openIntent = new Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        openIntent.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid);
        openIntent.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, getPackageName());
        openIntent.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
        sendBroadcast(openIntent);
        Log.i(TAG, "BROADCAST_OPEN_SENT pkg=" + getPackageName() + " sid=" + sid);

        // Safe low-level -36 dBFS (0.01585 full-scale) 997 Hz stereo sine with smooth fade
        double amp = Math.pow(10.0, -36.0 / 20.0) * 32767.0;
        int chunkFrames = 2400; // 50 ms chunks
        short[] pcm = new short[chunkFrames * 2];
        int totalChunks = durationSec * 20;
        long sampleIdx = 0;

        try {
            track.play();
            Log.i(TAG, "PLAYBACK_STARTED sid=" + sid + " durationSec=" + durationSec);
            for (int c = 0; c < totalChunks && !stopRequested; c++) {
                for (int i = 0; i < chunkFrames; i++) {
                    short v = (short) Math.round(Math.sin(2.0 * Math.PI * 997.0 * sampleIdx / sr) * amp);
                    pcm[i * 2] = v;
                    pcm[i * 2 + 1] = v;
                    sampleIdx++;
                }
                track.write(pcm, 0, pcm.length);
            }
        } finally {
            try { track.stop(); } catch (Throwable ignored) {}
            Intent closeIntent = new Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            closeIntent.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid);
            closeIntent.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, getPackageName());
            sendBroadcast(closeIntent);
            Log.i(TAG, "BROADCAST_CLOSE_SENT pkg=" + getPackageName() + " sid=" + sid);
            try { track.release(); } catch (Throwable ignored) {}
            Log.i(TAG, "TRACK_RELEASED sid=" + sid);
            runOnUiThread(this::finish);
        }
    }

    @Override
    protected void onDestroy() {
        stopRequested = true;
        super.onDestroy();
    }
}
