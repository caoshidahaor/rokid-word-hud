package com.zrd.wordhud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public class WordService extends Service implements AssistClient.Listener {

    private static final String TAG = "WordHUD";
    private static final String CHANNEL = "wordhud";

    static volatile String statusText = "启动中";
    static volatile boolean running = false;
    static volatile WordService INSTANCE = null;

    public static boolean isShowing() {
        WordService s = INSTANCE;
        return s != null && s.overlayShown;
    }

    private WindowManager wm;
    private WordOverlayView overlay;
    private boolean overlayShown = false;
    private boolean shownForThisWake = false;
    private boolean preview = false;
    private long previewUntil = 0;

    private List<WordStore.Entry> words;
    private final List<WordStore.Entry> wordBag = new ArrayList<>();
    private int wordBagIndex = 0;
    private WordStore.Entry lastPicked;
    private long fileMtime = -1;
    private String phoneState = "未知";
    private Boolean phoneConnected = null;
    private WordStore.Entry currentEntry;
    private int backCount = 0;
    private long lastBackAt = 0;
    private boolean homeActive = false;
    private boolean showingNext = false;
    private volatile boolean thirdAppRunning = false;
    private volatile boolean recording = false;
    private RecordingHudView recHud = null;
    private RecInfoView recInfo = null;
    private long recStartElapsed = 0;
    private boolean debugRec = false;
    private boolean suppressUntilScreenOn = false;
    private Runnable pendingRecordOff = null;
    private static final long RECORD_OFF_DEBOUNCE_MS = 1200;
    private static final String PREF_REC_START = "rec_start_elapsed";
    private int battStyle = WordOverlayView.BATT_RING;
    private int demoLevel = -1;
    private boolean demoCharging = false;
    private MusicPlayer music;
    private boolean musicVisible = false;
    private boolean tickRunning = false;
    private boolean musicTickRunning = false;
    private String lastMusicTitle = "";
    private static long filterEnterDownAt = 0;
    private static long lastUserInput = SystemClock.uptimeMillis();
    private static long screenWakeAt = 0;
    private static boolean wakeKey = false;

    public static void noteUserInput() {
        lastUserInput = SystemClock.uptimeMillis();
    }

    public static void noteFilterEnterDown() {
        filterEnterDownAt = SystemClock.uptimeMillis();
        // WatcherService 可能先于 WordService 启动，或被系统回收后仍收到按键；
        // 必须先判空，否则按一下镜腿键就 NPE。
        WordService s = INSTANCE;
        if (s == null) return;
        if (!s.screenOn || SystemClock.uptimeMillis() - screenWakeAt < 700) {
            wakeKey = true;
        }
    }

    public static boolean handleFilterEnterUp() {
        if (wakeKey) {
            wakeKey = false;
            return false;
        }
        long d = SystemClock.uptimeMillis() - filterEnterDownAt;
        WordService s = INSTANCE;
        if (d < 450 && s != null && s.overlayShown) {
            s.toggleMusic();
            return true;
        }
        return false;
    }

    private PowerManager pm;
    private boolean screenOn;
    private AssistClient assist;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(a)) {
                screenOn = true;
                screenWakeAt = SystemClock.uptimeMillis();
                shownForThisWake = false;
                suppressUntilScreenOn = false;
                reloadIfChanged();
                updateStatus();
                if (recording) showRecordingHud();
                startTick();
                h.postDelayed(new Runnable() {
                    public void run() { maybeShow(false); }
                }, 400);
            } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenOn = false;
                // 息屏继续播放，只隐藏贴片；息屏策略交回系统
                homeActive = false;
                backCount = 0;
                h.removeCallbacks(resetBack);
                musicVisible = false;
                hideOverlay();
                hideRecordingHud();
                stopTick();
                stopMusicTick();
                updateStatus();
            }
        }
    };

    private final Runnable musicTick = new Runnable() {
        public void run() {
            try {
                if (overlay != null && music != null && music.title().length() > 0) {
                    musicVisible = true;
                    boolean playing = music.isPlaying();
                    if (!playing && music.position() == 0 && music.title().length() == 0) {
                        musicVisible = false;
                        setMusicWindow(false);
                        overlay.setMusic(false, "", 0, false);
                    } else {
                        String title = music.title();
                        if (!title.equals(lastMusicTitle)) {
                            lastMusicTitle = title;
                            overlay.setMusic(true, title, music.position(), music.duration(), playing);
                        } else {
                            overlay.updateMusicTime(music.position(), music.duration(), playing);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (musicTickRunning) h.postDelayed(this, 1000);
        }
    };

    private final Runnable resetBack = new Runnable() {
        public void run() {
            backCount = 0;
            if (overlay != null && overlayShown) overlay.hideLearnBar();
        }
    };

    public static boolean handleBackSwipe() {
        WordService s = INSTANCE;
        if (s == null || !s.overlayShown || !s.homeActive || s.currentEntry == null) return false;
        long now = SystemClock.uptimeMillis();
        if (now - s.lastBackAt > 2500) s.backCount = 0;
        s.lastBackAt = now;
        s.backCount++;
        s.h.removeCallbacks(s.resetBack);
        s.h.postDelayed(s.resetBack, 2500);
        if (s.backCount >= 3) {
            s.markCurrentLearned();
            return true;
        }
        if (s.overlay != null) s.overlay.setLearnBar(s.backCount / 3f, false);
        return true;
    }

    public static void onForwardSwipe() {
        WordService s = INSTANCE;
        if (s == null) return;
        s.homeActive = false;
        s.backCount = 0;
        s.h.removeCallbacks(s.resetBack);
        if (s.overlay != null) s.overlay.hideLearnBar();
    }

    private void markCurrentLearned() {
        homeActive = false;
        backCount = 0;
        h.removeCallbacks(resetBack);
        if (overlay != null) overlay.setLearnBar(1f, true);
        if (currentEntry != null) {
            WordStore.markLearned(this, currentEntry.content);
            if (words != null) words.remove(currentEntry);
            wordBag.clear();
            wordBagIndex = 0;
            lastPicked = null;
        }
        h.postDelayed(new Runnable() {
            public void run() {
                if (!overlayShown) return;
                WordStore.Entry next = pickRandom();
                if (next != null) {
                    showOverlay(next);
                    shownForThisWake = true;
                } else {
                    hideOverlay();
                }
            }
        }, 700);
    }

    private void startTick() {
        if (tickRunning) return;
        tickRunning = true;
        h.postDelayed(tick, 300);
    }

    private void stopTick() {
        tickRunning = false;
        h.removeCallbacks(tick);
    }

    private void startMusicTick() {
        h.removeCallbacks(musicTick);
        musicTickRunning = true;
        h.postDelayed(musicTick, 300);
    }

    private void stopMusicTick() {
        musicTickRunning = false;
        h.removeCallbacks(musicTick);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                if (screenOn) {
                    if (overlayShown) {
                        if (System.currentTimeMillis() < previewUntil) {
                            // 预览中，保持
                        } else if (!Boolean.FALSE.equals(phoneConnected)) {
                            hideOverlay();
                        } else if (thirdAppRunning) {
                            Log.i(TAG, "hide: third app foreground");
                            hideOverlay();
                        }
                        if (overlayShown && overlay != null) overlay.invalidate();
                    } else if (!shownForThisWake) {
                        maybeShow(false);
                    }
                } else if (overlayShown) {
                    hideOverlay();
                }
            } catch (Throwable t) {
                Log.e(TAG, "tick error", t);
            }
            if (tickRunning) h.postDelayed(this, 2500);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        INSTANCE = this;
        pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        screenOn = pm.isInteractive();
        battStyle = getSharedPreferences("wordhud", MODE_PRIVATE).getInt("battery_style", WordOverlayView.BATT_RING);
        recStartElapsed = getSharedPreferences("wordhud", MODE_PRIVATE).getLong(PREF_REC_START, 0);
        music = new MusicPlayer(this);
        words = WordStore.load(this);
        fileMtime = fileTime();
        startForegroundNotice();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenRx, f);

        assist = new AssistClient(this, this);
        assist.start();

        h.postDelayed(tick, 800);
        h.postDelayed(musicTick, 500);
        // 重启后如果从未连过手机，AssistServer 不会主动发 status=false，超时按“已断开”处理
        h.postDelayed(new Runnable() {
            public void run() {
                if (phoneConnected == null) {
                    phoneConnected = false;
                    phoneState = "已断开(默认)";
                    shownForThisWake = false;
                    maybeShow(false);
                    updateStatus();
                    Log.i(TAG, "no status from assist after timeout, assume disconnected");
                }
            }
        }, 4500);
        updateStatus();
        Log.i(TAG, "service created, screenOn=" + screenOn);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("rec_preview", false)) {
            debugRec = true;
            recording = true;
            recStartElapsed = SystemClock.elapsedRealtime();
            showRecordingHud();
        }
        if (intent != null) {
            int st = intent.getIntExtra("battery_style", -1);
            if (st >= 0) {
                battStyle = st;
                getSharedPreferences("wordhud", MODE_PRIVATE).edit().putInt("battery_style", st).apply();
            }
            demoLevel = intent.getIntExtra("demo_level", -1);
            demoCharging = intent.getBooleanExtra("demo_charging", false);
            if (intent.getBooleanExtra("preview", false)) {
                previewOnce();
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            // 词卡不可见时释放可重建的缓存，降低 4K 录像时的内存压力。
            if (overlay == null) {
                wordBag.clear();
                wordBagIndex = 0;
                words = null;
            }
            if (music != null) music.trimMemory();
            Log.i(TAG, "onTrimMemory level=" + level + " words=" + (words == null ? "released" : "kept"));
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (INSTANCE == this) INSTANCE = null;
        try { unregisterReceiver(screenRx); } catch (Throwable ignored) {}
        if (assist != null) assist.stop();
        if (music != null) music.release();
        hideOverlay();
        hideRecordingHud();
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /** 供 MainActivity 单击触发：无视连接状态强显 8 秒，方便验证 */
    public static void requestPreview(Context ctx) {
        Intent i = new Intent(ctx, WordService.class);
        i.putExtra("preview", true);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    private void previewOnce() {
        if (recording) {
            // 录像时不要弹单词卡/预览，避免挡视线；只保留计时+温度 HUD
            showRecordingHud();
            Log.i(TAG, "preview skipped: recording");
            return;
        }
        preview = true;
        previewUntil = System.currentTimeMillis() + 8000;
        shownForThisWake = false;
        if (words == null || words.isEmpty()) words = WordStore.load(this);
        showOverlay(pickRandom());
        Log.i(TAG, "preview requested");
    }

    private long fileTime() {
        File f = WordStore.resolveFile();
        return f.exists() ? f.lastModified() : -1;
    }

    private void reloadIfChanged() {
        long t = fileTime();
        if (t != fileMtime) {
            fileMtime = t;
            words = WordStore.load(this);
            wordBag.clear();
            wordBagIndex = 0;
            lastPicked = null;
            Log.i(TAG, "reloaded words: " + (words == null ? 0 : words.size()));
        }
    }

    private WordStore.Entry pickRandom() {
        if (words == null) ensureWords();
        if (words == null || words.isEmpty()) return null;
        if (wordBag.size() != words.size() || wordBagIndex >= wordBag.size()) {
            wordBag.clear();
            wordBag.addAll(words);
            Collections.shuffle(wordBag, rnd);
            if (lastPicked != null && wordBag.size() > 1 && wordBag.get(0).equals(lastPicked)) {
                Collections.swap(wordBag, 0, 1);
            }
            wordBagIndex = 0;
        }
        WordStore.Entry e = wordBag.get(wordBagIndex++);
        lastPicked = e;
        return e;
    }

    private void maybeShow(boolean force) {
        if (!screenOn || overlayShown) return;
        if (!force && preview && System.currentTimeMillis() > previewUntil) preview = false;
        if (!force && !preview) {
            if (recording) return;
            if (!Boolean.FALSE.equals(phoneConnected)) return;
            if (suppressUntilScreenOn) return;
            if (thirdAppRunning) return;
        }
        if (words == null) ensureWords();
        WordStore.Entry e = pickRandom();
        if (e == null) return;
        showOverlay(e);
        shownForThisWake = true;
    }

    private void ensureWords() {
        if (words == null) {
            words = WordStore.load(this);
            wordBag.clear();
            wordBagIndex = 0;
            lastPicked = null;
        }
    }

    private void showOverlay(WordStore.Entry e) {
        if (e == null) return;
        if (overlay == null) {
            overlay = new WordOverlayView(this);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            // 宽度两代都是 480；高度按内容自适应，窗口 gravity 靠底，黑底只盖住词卡，
            // 上方桌面保持可见，不再整屏遮挡。
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.format = PixelFormat.TRANSLUCENT;
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            lp.gravity = Gravity.BOTTOM | Gravity.LEFT;
            lp.x = 0;
            lp.y = 0;
            try {
                wm.addView(overlay, lp);
            } catch (Throwable t) {
                Log.e(TAG, "addView failed (overlay permission?)", t);
                statusText = "悬浮窗失败：请授权悬浮窗";
                overlay = null;
                return;
            }
        }
        currentEntry = e;
        homeActive = true;
        backCount = 0;
        h.removeCallbacks(resetBack);
        overlay.hideLearnBar();
        overlay.setEntry(e);
        if (music != null && music.isPlaying()) {
            musicVisible = true;
            setMusicWindow(true);
            lastMusicTitle = music.title();
            overlay.setMusic(true, music.title(), music.position(), music.duration(), true);
            stopMusicTick();
            startMusicTick();
        } else {
            musicVisible = false;
            setMusicWindow(false);
        }
        overlay.setBattery(battStyle, demoLevel, demoCharging);
        overlay.invalidate();
        overlay.postInvalidateDelayed(80);
        overlayShown = true;
        updateStatus();
        Log.i(TAG, "overlay shown: " + e.content);
    }

    private void hideOverlay() {
        if (overlay != null) {
            try { wm.removeView(overlay); } catch (Throwable ignored) {}
            overlay = null;
        }
        overlayShown = false;
        preview = false;
        homeActive = false;
        backCount = 0;
        h.removeCallbacks(resetBack);
        updateStatus();
    }

    private void setMusicWindow(boolean on) {
        if (overlay == null) return;
        try {
            // 音乐栏已画在同一个靠底悬浮窗内部，窗口高度随内容自适应。
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) overlay.getLayoutParams();
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wm.updateViewLayout(overlay, lp);
        } catch (Throwable ignored) {
        }
    }

    private void toggleMusic() {
        Log.i(TAG, "toggleMusic playing=" + (music != null && music.isPlaying()) + " title=" + (music == null ? "" : music.title()));
        if (music == null) music = new MusicPlayer(this);
        if (music.isPlaying()) {
            music.pauseAndRelease();
            musicVisible = false;
            stopMusicTick();
            if (overlay != null) {
                overlay.setMusic(false, "", 0, false);
                setMusicWindow(false);
            }
            return;
        }
        music.toggle();
        musicVisible = true;
        lastMusicTitle = "";
        if (overlay != null) {
            overlay.setMusic(true, music.title(), music.position(), music.duration(), false);
            setMusicWindow(true);
        }
        startMusicTick();
    }

    private void startForegroundNotice() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "单词屏保", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("单词屏保")
                .setContentText("常驻后台中")
                .setOngoing(true);
        startForeground(1, b.build());
    }

    /** WatcherService 调用：用户开始导航（前滑进菜单/返回/点击）时立即撤掉贴片 */
    public static void onUserNavigation() {
        WordService s = INSTANCE;
        if (s != null) s.handleUserNavigation();
    }

    private void handleUserNavigation() {
        suppressUntilScreenOn = true;
        if (overlayShown || preview) {
            hideOverlay();
            Log.i(TAG, "navigation -> hide until next screen on");
        }
    }

    private void updateStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("词表: ").append(words == null ? 0 : words.size()).append(" 条");
        sb.append("\n手机 App: ").append(phoneState);
        sb.append("\n屏幕: ").append(screenOn ? "亮" : "灭");
        sb.append("\n其他应用: ").append(thirdAppRunning ? "前台" : "否");
        sb.append("\n悬浮窗: ").append(overlayShown ? "显示中" : "未显示");
        statusText = sb.toString();
    }

    // ---- AssistClient.Listener ----

    @Override
    public void onRegistered() {
        phoneState = "已注册监听";
        updateStatus();
    }

    @Override
    public void onConnectionStatus(boolean connected) {
        phoneConnected = connected;
        phoneState = connected ? "已连接" : "已断开";
        if (connected) {
            if (System.currentTimeMillis() >= previewUntil) {
                preview = false;
                hideOverlay();
            }
        } else if (screenOn) {
            shownForThisWake = false;
            maybeShow(false);
        }
        updateStatus();
    }

    @Override
    public void onThirdAppRunning(boolean running) {
        thirdAppRunning = running;
        // 第三应用一进前台就立刻撤掉词卡，不等下一轮 tick，避免挡住相机/相册取景。
        if (running && (overlayShown || preview)) {
            hideOverlay();
            Log.i(TAG, "third app running -> hide overlay");
        }
        updateStatus();
    }

    @Override
    public void onRecording(boolean rec) {
        if (debugRec) return;
        if (rec) {
            cancelPendingRecordingOff();
            if (!recording) {
                recording = true;
                if (recStartElapsed <= 0) recStartElapsed = SystemClock.elapsedRealtime();
                saveRecStart();
            }
            trimForRecording();
            hideOverlay();
            // 即使 recording 已经是 true，也补一次 HUD：防止进程重启/添加失败后 UI 永久缺失。
            showRecordingHud();
        } else if (recording) {
            // scene status 偶尔会闪 false，先等 1.2 秒；期间收到 true 就撤销。
            scheduleRecordingOff();
        }
        updateStatus();
    }

    /**
     * 录制开始主动瘦身：释放可重建的词表/词卡缓存和音乐扫描队列。
     * 不是“占内存防杀”，而是降低录制期间的 PSS，减少被 LMK 选中的概率。
     */
    private void trimForRecording() {
        wordBag.clear();
        wordBagIndex = 0;
        lastPicked = null;
        words = null;
        if (music != null) music.trimMemory();
        Log.i(TAG, "recording trim: release words/music caches");
    }

    @Override
    public void onVideoRecord(String status, long startVideoTime) {
        Log.i(TAG, "onVideoRecord status=" + status + " start=" + startVideoTime);
        if (debugRec) return;
        if ("start".equalsIgnoreCase(status)) {
            cancelPendingRecordingOff();
            recording = true;
            long st = startVideoTime > 0 ? startVideoTime : recStartElapsed;
            if (st <= 0) st = SystemClock.elapsedRealtime();
            recStartElapsed = st;
            saveRecStart();
            trimForRecording();
            hideOverlay();
            showRecordingHud();
        } else if (isRecordStopStatus(status)) {
            cancelPendingRecordingOff();
            recording = false;
            clearRecStart();
            hideRecordingHud();
            suppressUntilScreenOn = true;
        } else {
            // pause/resume/未知中间态：不要当成停止，否则 HUD 会闪没、计时重置
            Log.i(TAG, "ignore intermediate video status: " + status);
        }
        updateStatus();
    }

    private boolean isRecordStopStatus(String s) {
        if (s == null) return false;
        String t = s.toLowerCase();
        // 系统录像结束时发的是 SUCCESS / COMPLETE / END / ERROR，不只是 stop。
        return t.contains("stop") || t.contains("finish") || t.contains("end")
                || t.contains("complete") || t.contains("cancel")
                || t.contains("success") || t.contains("error") || t.contains("fail");
    }

    private void scheduleRecordingOff() {
        if (pendingRecordOff != null) return;
        pendingRecordOff = new Runnable() {
            public void run() {
                pendingRecordOff = null;
                if (!recording) return;
                recording = false;
                clearRecStart();
                hideRecordingHud();
                suppressUntilScreenOn = true;
                updateStatus();
            }
        };
        h.postDelayed(pendingRecordOff, RECORD_OFF_DEBOUNCE_MS);
    }

    private void cancelPendingRecordingOff() {
        if (pendingRecordOff != null) {
            h.removeCallbacks(pendingRecordOff);
            pendingRecordOff = null;
        }
    }

    private void saveRecStart() {
        getSharedPreferences("wordhud", MODE_PRIVATE).edit()
                .putLong(PREF_REC_START, recStartElapsed).apply();
    }

    private void clearRecStart() {
        recStartElapsed = 0;
        getSharedPreferences("wordhud", MODE_PRIVATE).edit()
                .remove(PREF_REC_START).apply();
    }

    private void showRecordingHud() {
        long st = recStartElapsed > 0 ? recStartElapsed : SystemClock.elapsedRealtime();
        if (recHud != null) {
            if (recInfo != null) recInfo.setStart(st);
            return;
        }
        recHud = new RecordingHudView(this);
        recInfo = new RecInfoView(this);
        recInfo.setStart(st);
        try {
            // 旧版把两个框固定在 y=390，480×380 新屏会整个落到屏幕外。
            // 这里按实际屏幕宽高居中、贴底摆放，左右两框仍保持原有 170/295 尺寸。
            int sw = getResources().getDisplayMetrics().widthPixels;
            int sh = getResources().getDisplayMetrics().heightPixels;
            int h1 = 170, h2 = 295, hh = 150, gap = 2;
            int totalW = h1 + gap + h2;
            int x0 = Math.max(4, (sw - totalW) / 2);
            int y0 = Math.max(4, sh - hh - 8);
            wm.addView(recInfo, hudParams(h1, hh, x0, y0));
            wm.addView(recHud, hudParams(h2, hh, x0 + h1 + gap, y0));
        } catch (Throwable t) {
            Log.e(TAG, "add recording hud failed", t);
            hideRecordingHud();
        }
    }

    private WindowManager.LayoutParams hudParams(int width, int height, int x, int y) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp.width = width;
        lp.height = height;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = x;
        lp.y = y;
        return lp;
    }

    private void hideRecordingHud() {
        if (recHud != null) {
            try { wm.removeView(recHud); } catch (Throwable ignored) {}
            recHud = null;
        }
        if (recInfo != null) {
            try { wm.removeView(recInfo); } catch (Throwable ignored) {}
            recInfo = null;
        }
    }

    @Override
    public void onServerGone() {
        phoneState = "服务断开";
        updateStatus();
    }
}


