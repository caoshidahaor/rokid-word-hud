package com.zrd.wordhud;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 内置本地播放器：扫描 /sdcard/Music，按“每轮每首只放一次”的洗牌队列播放。
 *
 * 这里不再用 MediaPlayer 的 setVolume（部分 ROM 的 offload 会忽略它），
 * 而是用 MediaExtractor + MediaCodec 解码成 PCM，再用 AudioTrack 播放，
 * 在 PCM 上乘 0.5，保证“系统音量 × 0.5”的软件增益一定生效。
 */
public class MusicPlayer {

    private static final String ROOT = "/sdcard/Music";
    private static final float PLAYER_VOLUME = 0.5f;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<File> all = new ArrayList<>();
    private final List<File> queue = new ArrayList<>();
    private final Object audioLock = new Object();

    private int index = 0;
    private File current;
    private File resumeFile;
    private int resumePos = 0;

    private volatile boolean playing = false;
    private volatile boolean paused = false;
    private volatile boolean stopRequested = false;
    private volatile int generation = 0;
    private volatile int durationMs = 0;
    private volatile long basePosMs = 0;
    private volatile int sampleRate = 44100;
    private volatile int channels = 2;
    private volatile int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

    private Thread worker;
    private AudioTrack track;
    private MediaCodec codec;
    private MediaExtractor extractor;

    public MusicPlayer(Context c) {
        this.ctx = c.getApplicationContext();
    }

    public boolean isPlaying() {
        try {
            return playing && !paused && track != null
                    && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING;
        } catch (Throwable t) {
            return false;
        }
    }

    public String title() {
        if (current == null) return "";
        String n = current.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    public long duration() {
        return durationMs;
    }

    public long position() {
        try {
            AudioTrack t = track;
            if (t == null) return basePosMs;
            long frames = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            return basePosMs + frames * 1000L / Math.max(1, sampleRate);
        } catch (Throwable e) {
            return basePosMs;
        }
    }

    /** 播放/暂停切换；空闲时开始下一首。 */
    public void toggle() {
        try {
            if (isPlaying()) {
                pause();
                return;
            }
            if (playing && paused) {
                paused = false;
                if (track != null) track.play();
                return;
            }
            if (playing) {
                // 正在启动/解码，避免重复起播
                return;
            }
            if (resumeFile != null) {
                File f = resumeFile;
                int p = resumePos;
                resumeFile = null;
                resumePos = 0;
                playFile(f, p);
                return;
            }
            playNext();
        } catch (Throwable t) {
            playNext();
        }
    }

    public void resumeIfPaused() {
        if (playing && paused) {
            paused = false;
            try {
                if (track != null) track.play();
            } catch (Throwable ignored) {
            }
        }
    }

    public void pauseAndRelease() {
        try {
            resumeFile = current;
            resumePos = (int) position();
        } catch (Throwable ignored) {
        }
        stopPlayback();
        playing = false;
    }

    public void pause() {
        paused = true;
        try {
            if (track != null) track.pause();
        } catch (Throwable ignored) {
        }
    }

    public void release() {
        stopPlayback();
        playing = false;
    }

    /** 内存紧张且未在播放时释放扫描列表，下次播放会重新扫描。 */
    public void trimMemory() {
        try {
            if (isPlaying()) return;
            all.clear();
            queue.clear();
            index = 0;
        } catch (Throwable ignored) {
        }
    }

    private void playNext() {
        resumeFile = null;
        resumePos = 0;
        if (all.isEmpty()) scan();
        if (index >= queue.size()) {
            scan();
            if (queue.isEmpty()) return;
            if (current != null && queue.size() > 1 && queue.get(0).equals(current)) {
                Collections.swap(queue, 0, 1);
            }
            index = 0;
        }
        if (queue.isEmpty()) return;
        playFile(queue.get(index++), 0);
    }

    private void playFile(File f, final int seekMs) {
        stopPlayback();
        final int gen = ++generation;
        current = f;
        basePosMs = Math.max(0, seekMs);
        durationMs = 0;
        playing = true;
        paused = false;
        stopRequested = false;
        android.util.Log.i("WordHUD-music", "play " + f.getName() + " seek=" + seekMs);
        worker = new Thread(new Runnable() {
            public void run() {
                decodeLoop(f, seekMs, gen);
            }
        }, "WordHUD-music");
        worker.start();
    }

    /**
     * 解码并播放一个文件。PCM 在写入 AudioTrack 前统一乘 PLAYER_VOLUME，
     * 不依赖 MediaPlayer/offload 是否支持单播放器音量。
     */
    private void decodeLoop(File f, int seekMs, int gen) {
        MediaExtractor ex = null;
        MediaCodec dec = null;
        boolean completed = false;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(f.getAbsolutePath());
            int audioTrack = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    fmt = mf;
                    break;
                }
            }
            if (audioTrack < 0 || fmt == null) throw new RuntimeException("no audio track");
            ex.selectTrack(audioTrack);

            sampleRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                durationMs = (int) (fmt.getLong(MediaFormat.KEY_DURATION) / 1000);
            }

            String mime = fmt.getString(MediaFormat.KEY_MIME);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();
            extractor = ex;
            codec = dec;

            if (seekMs > 0) {
                ex.seekTo(seekMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            boolean trackReady = false;

            while (!stopRequested && !outputDone && gen == generation) {
                if (paused) {
                    try { Thread.sleep(20); } catch (InterruptedException ignored) {}
                    continue;
                }
                if (!inputDone) {
                    int in = dec.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(in);
                        int sz = ex.readSampleData(ib, 0);
                        if (sz < 0) {
                            dec.queueInputBuffer(in, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = ex.getSampleTime();
                            dec.queueInputBuffer(in, 0, sz, pts, 0);
                            ex.advance();
                        }
                    }
                }

                int out = dec.dequeueOutputBuffer(info, 10000);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    setupTrack(of);
                    trackReady = true;
                } else if (out >= 0) {
                    if (!trackReady) {
                        setupTrack(dec.getOutputFormat());
                        trackReady = true;
                    }
                    if (info.size > 0) {
                        ByteBuffer ob = dec.getOutputBuffer(out);
                        writePcm(ob, info);
                    }
                    dec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            completed = !stopRequested;
        } catch (Throwable t) {
            android.util.Log.e("WordHUD-music", "decode error", t);
        } finally {
            if (dec != null) {
                try { dec.stop(); } catch (Throwable ignored) {}
                try { dec.release(); } catch (Throwable ignored) {}
            }
            if (ex != null) {
                try { ex.release(); } catch (Throwable ignored) {}
            }
            if (gen == generation) {
                synchronized (audioLock) { releaseTrackLocked(); }
                codec = null;
                extractor = null;
                playing = false;
                if (completed && !stopRequested && !paused) {
                    main.post(new Runnable() {
                        public void run() { playNext(); }
                    });
                }
            }
        }
    }

    private void setupTrack(MediaFormat of) {
        int sr = of.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                ? of.getInteger(MediaFormat.KEY_SAMPLE_RATE) : sampleRate;
        int ch = of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : channels;
        int pcm = MediaFormat.KEY_PCM_ENCODING != null && of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        if (pcm != AudioFormat.ENCODING_PCM_FLOAT) pcm = AudioFormat.ENCODING_PCM_16BIT;

        sampleRate = sr;
        channels = ch;
        pcmEncoding = pcm;
        int channelMask = ch == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        // 多声道文件在本机按立体声输出，避免 AudioTrack 配置失败。
        if (ch > 2) ch = 2;

        synchronized (audioLock) {
            releaseTrackLocked();
            int min = AudioTrack.getMinBufferSize(sr, channelMask, pcm);
            if (min <= 0) min = sr * ch * 2 / 5;
            int bufSize = Math.max(min * 2, sr * ch * 2 / 5);
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            AudioFormat af = new AudioFormat.Builder()
                    .setEncoding(pcm)
                    .setSampleRate(sr)
                    .setChannelMask(channelMask)
                    .build();
            track = new AudioTrack(attrs, af, bufSize, AudioTrack.MODE_STREAM, 0);
            track.play();
        }
    }

    private void writePcm(ByteBuffer ob, MediaCodec.BufferInfo info) {
        AudioTrack t;
        synchronized (audioLock) { t = track; }
        if (t == null) return;
        try {
            int pcm = pcmEncoding;
            if (pcm == AudioFormat.ENCODING_PCM_FLOAT) {
                FloatBuffer fb = ob.asFloatBuffer();
                int n = fb.remaining();
                float[] out = new float[n];
                for (int i = 0; i < n; i++) out[i] = fb.get() * PLAYER_VOLUME;
                t.write(out, 0, n, AudioTrack.WRITE_BLOCKING);
            } else {
                ShortBuffer sb = ob.asShortBuffer();
                int n = sb.remaining();
                short[] out = new short[n];
                for (int i = 0; i < n; i++) out[i] = (short) (sb.get() * PLAYER_VOLUME);
                t.write(out, 0, n, AudioTrack.WRITE_BLOCKING);
            }
        } catch (Throwable e) {
            android.util.Log.w("WordHUD-music", "write pcm failed: " + e);
        }
    }

    private void releaseTrackLocked() {
        if (track != null) {
            try { track.pause(); } catch (Throwable ignored) {}
            try { track.flush(); } catch (Throwable ignored) {}
            try { track.release(); } catch (Throwable ignored) {}
            track = null;
        }
    }

    private void stopPlayback() {
        generation++;
        stopRequested = true;
        paused = false;
        synchronized (audioLock) {
            releaseTrackLocked();
        }
        Thread w = worker;
        worker = null;
        if (w != null) {
            try { w.interrupt(); } catch (Throwable ignored) {}
        }
        codec = null;
        extractor = null;
    }

    private void scan() {
        all.clear();
        try {
            walk(new File(ROOT));
        } catch (Throwable ignored) {
        }
        try {
            walk(new File("/sdcard/Download"));
        } catch (Throwable ignored) {
        }
        android.util.Log.i("WordHUD-music", "scanned " + all.size() + " tracks");
        Collections.sort(all);
        queue.clear();
        queue.addAll(all);
        Collections.shuffle(queue);
        index = 0;
    }

    private void walk(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                if (f.getName().startsWith(".")) continue;
                walk(f);
            } else if (isAudio(f.getName())) {
                all.add(f);
            }
        }
    }

    private boolean isAudio(String n) {
        String s = n.toLowerCase();
        return s.endsWith(".mp3") || s.endsWith(".m4a") || s.endsWith(".aac")
                || s.endsWith(".flac") || s.endsWith(".wav") || s.endsWith(".ogg")
                || s.endsWith(".wma");
    }
}
