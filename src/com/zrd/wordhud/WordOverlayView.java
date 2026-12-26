package com.zrd.wordhud;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.BatteryManager;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.View.MeasureSpec;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import ru.noties.jlatexmath.JLatexMathDrawable;

/**
 * 屏幕下半部分的「贴片」：
 *   顶部：时钟 + 电量 + 日期
 *   中部（带半透明底）：单词 / 化学式 / 小贴士，亮绿色
 *   下部：释义 / 备注，暗绿色
 * 整个窗口黑底，用来盖住桌面上的「手机 App 已断开」那行字。
 */
public class WordOverlayView extends View {

    private static final String TAG = "WordHUD-view";
    private static final int GREEN = 0xFF00FF66;
    private static final int GREEN_DIM = 0xFF8CFFB0;
    /** LaTeX 公式的最小可读字号，再小宁可换行也不再缩小。 */
    private static final float MIN_LATEX = 26f;
    /** 公式拆分后单行起始字号。 */
    private static final float MAX_LATEX_LINE = 44f;

    public static final int BATT_SEGMENT = 0;  // 分段电池
    public static final int BATT_RING = 1;     // 环形进度
    public static final int BATT_BARS = 2;     // 柱状
    public static final int BATT_PILL = 3;     // 胶囊条

    private WordStore.Entry entry;
    private int battStyle = BATT_RING;
    private int demoLevel = -1;          // -1 = 读真实电量
    private boolean demoCharging = false;
    private boolean musicVisible = false;
    private String musicTitle = "";
    private long musicPos = 0;
    private long musicDur = 0;
    private boolean musicPlaying = false;
    private static final int MUSIC_H = 30;   // 音乐栏最大高度，实际按窗口高度取 26–30px
    private boolean barVisible = false;
    private float barProgress = 0f;
    private boolean barDone = false;

    private final Paint bg = new Paint();
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bracket = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint divider = new Paint();
    private final Paint battStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint battFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint battDim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint battArc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path bolt = new Path();
    private final Paint musicFrame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint musicTitlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint musicTimePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint musicRingBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint musicRingFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint barText = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final TextPaint clockPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint datePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint battText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint contentPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint explPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("M月d日 EEE", Locale.CHINA);
    private final TextPaint alsPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private SensorManager sensorManager;
    private Sensor alsSensor;
    private boolean sensorRegistered = false;
    private float alsLux = -1f;
    private final SensorEventListener alsListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.sensor.getType() == Sensor.TYPE_LIGHT && event.values.length > 0) {
                alsLux = event.values[0];
                invalidate();
            }
        }
        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    public WordOverlayView(Context c) {
        super(c);
        bg.setColor(Color.BLACK);

        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(1.5f);
        frame.setColor(0x4400FF66);

        panel.setColor(0x1E00FF66);
        panelBorder.setStyle(Paint.Style.STROKE);
        panelBorder.setStrokeWidth(1f);
        panelBorder.setColor(0x6600FF66);

        bracket.setStyle(Paint.Style.STROKE);
        bracket.setStrokeWidth(2f);
        bracket.setStrokeCap(Paint.Cap.SQUARE);
        bracket.setColor(0xCC00FF66);

        divider.setColor(0x5500FF66);

        battStroke.setStyle(Paint.Style.STROKE);
        battStroke.setStrokeWidth(1.6f);
        battStroke.setColor(GREEN);
        battFill.setStyle(Paint.Style.FILL);
        battFill.setColor(GREEN);
        battDim.setStyle(Paint.Style.FILL);
        battDim.setColor(0x3300FF66);
        battArc.setStyle(Paint.Style.STROKE);
        battArc.setStrokeWidth(3f);
        battArc.setStrokeCap(Paint.Cap.ROUND);

        clockPaint.setColor(GREEN);
        clockPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        clockPaint.setTextSize(34f);

        datePaint.setColor(GREEN_DIM);
        datePaint.setTextSize(17f);
        datePaint.setTextAlign(Paint.Align.RIGHT);

        battText.setColor(GREEN);
        battText.setTextSize(15f);
        battText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));

        contentPaint.setColor(GREEN);
        contentPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        contentPaint.setTextAlign(Paint.Align.LEFT);

        explPaint.setColor(GREEN_DIM);
        explPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        explPaint.setTextSize(20f);

        alsPaint.setColor(GREEN_DIM);
        alsPaint.setTextSize(11f);
        alsPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));
        sensorManager = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            alsSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
        }

        musicFrame.setStyle(Paint.Style.STROKE);
        musicFrame.setStrokeWidth(1.2f);
        musicFrame.setColor(0x6600FF66);
        musicTitlePaint.setColor(GREEN);
        musicTitlePaint.setTextSize(15f);
        musicTitlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        musicTimePaint.setColor(GREEN);
        musicTimePaint.setTextSize(15f);
        musicTimePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        musicTimePaint.setTextAlign(Paint.Align.RIGHT);
        musicRingBg.setStyle(Paint.Style.STROKE);
        musicRingBg.setStrokeWidth(2f);
        musicRingBg.setColor(0x3300FF66);
        musicRingFill.setStyle(Paint.Style.STROKE);
        musicRingFill.setStrokeWidth(2f);
        musicRingFill.setStrokeCap(Paint.Cap.ROUND);
        musicRingFill.setColor(GREEN);
        barTrack.setColor(0x66000000);
        barFill.setColor(GREEN);
        barText.setColor(GREEN);
        barText.setTextSize(14f);
        barText.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        barText.setTextAlign(Paint.Align.CENTER);
    }

    public void setEntry(WordStore.Entry e) {
        this.entry = e;
        requestLayout();
        invalidate();
    }

    public void setBattery(int style, int demoLevel, boolean demoCharging) {
        this.battStyle = style;
        this.demoLevel = demoLevel;
        this.demoCharging = demoCharging;
        invalidate();
    }

    public void setMusic(boolean visible, String title, long pos, boolean playing) {
        setMusic(visible, title, pos, 0, playing);
    }

    public void setMusic(boolean visible, String title, long pos, long duration, boolean playing) {
        this.musicVisible = visible;
        this.musicTitle = title == null ? "" : title;
        this.musicPos = pos;
        this.musicDur = duration;
        this.musicPlaying = playing;
        requestLayout();
        invalidate();
    }

    public void setLearnBar(float progress, boolean done) {
        barVisible = true;
        barProgress = Math.max(0f, Math.min(1f, progress));
        barDone = done;
        requestLayout();
        invalidate();
    }

    public void hideLearnBar() {
        barVisible = false;
        barProgress = 0f;
        barDone = false;
        requestLayout();
        invalidate();
    }

    /** 只刷新顶部音乐栏，避免整卡重绘 */
    public void updateMusicTime(long pos, long duration, boolean playing) {
        this.musicPos = pos;
        this.musicDur = duration;
        this.musicPlaying = playing;
        if (musicVisible) invalidate(0, 0, getWidth(), Math.max(MUSIC_H, musicBarH(getHeight())));
    }

    private int musicBarH(int viewH) {
        return (int) clamp(viewH * 0.08f, 26f, MUSIC_H);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        setMeasuredDimension(width, measureCardHeight(width, screenH));
    }

    /**
     * 词卡窗口按内容自适应高度，并靠底显示；不再是整屏黑底，避免挡住上方视线。
     * 高度只增不减到内容需要，最小 180px，最大不超过整屏。
     */
    /** 词卡高度比例：1.0 = 整屏（与 1 代 480×640 整屏观感一致，完整盖住系统 UI） */
    private static final float CARD_HEIGHT_RATIO = 0.54f;

    /**
     * 高度按内容算：刚好盖住系统 UI 并容下正文与解释，不整屏留白。
     */
    private int measureCardHeight(int width, int screenH) {
        float headerH = clamp(screenH * 0.145f, 46f, 58f);
        float availH = Math.max(120f, screenH - headerH - 30f);
        float needH = measureContentHeight(entry == null ? null : entry.content, width - 56f);
        float bandH = Math.max(Math.max(110f, availH * 0.34f),
                Math.min(needH + 44f, availH * 0.58f));

        float explH = 0f;
        if (entry != null && !TextUtils.isEmpty(entry.explanation)) {
            explPaint.setTextSize(18f);
            explH = clamp(measureTextHeight(entry.explanation, explPaint, (int) (width - 44f)), 58f, 120f);
        }
        float barH = barVisible ? 34f : 0f;
        float musicH = musicVisible ? musicBarH(screenH) : 0f;
        float total = headerH + 12f + bandH + (explH > 0 ? 14f + explH : 0f) + 14f + barH + musicH;
        return (int) Math.ceil(clamp(total, 240f, screenH));
    }

    private int measureCardHeightByContent(int width, int screenH) {
        float headerH = clamp(screenH * 0.145f, 46f, 58f);
        float contentH = 40f;
        if (entry != null && entry.content != null) {
            String c = entry.content.trim();
            boolean latex = c.startsWith("$") && c.endsWith("$") && c.length() > 2;
            if (latex) {
                String tex = c.substring(1, c.length() - 1).trim();
                float availW = width - 56f;
                try {
                    JLatexMathDrawable d = buildLatex(tex, MIN_LATEX);
                    if (d.getIntrinsicWidth() <= availW) {
                        contentH = Math.max(40f, d.getIntrinsicHeight());
                    } else {
                        List<String> lines = wrapLatex(tex, availW);
                        contentH = 0f;
                        for (String line : lines) {
                            int lh = buildLatex(line, MIN_LATEX).getIntrinsicHeight();
                            contentH += Math.max(24f, lh) + 3f;
                        }
                    }
                } catch (Throwable ignored) {
                    contentH = 64f;
                }
            } else {
                contentPaint.setTextSize(38f);
                contentH = Math.max(40f, measureTextHeight(c, contentPaint, (int) (width - 56f)));
            }
        }

        float explH = 0f;
        if (entry != null && !TextUtils.isEmpty(entry.explanation)) {
            explPaint.setTextSize(16f);
            explH = measureTextHeight(entry.explanation, explPaint, (int) (width - 44f));
            explH = clamp(explH, 62f, 104f);
        }

        float barH = barVisible ? 34f : 0f;
        float musicH = musicVisible ? musicBarH(screenH) : 0f;
        int total = (int) Math.ceil(headerH + 10f + contentH + 8f + explH + 8f + barH + musicH);
        return Math.min(Math.max(total, 180), screenH);
    }

    private float measureTextHeight(String text, TextPaint paint, int width) {
        if (TextUtils.isEmpty(text) || width <= 0) return 0f;
        StaticLayout sl = StaticLayout.Builder
                .obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build();
        return sl.getHeight();
    }

    /** 内容本身需要的高度（用于收紧正文面板，别让面板占满整块） */
    private float measureContentHeight(String content, float availW) {
        if (TextUtils.isEmpty(content)) return 40f;
        String c = content.trim();
        boolean latex = c.startsWith("$") && c.endsWith("$") && c.length() > 2;
        if (latex) {
            String tex = c.substring(1, c.length() - 1).trim();
            try {
                JLatexMathDrawable d = buildLatex(tex, MIN_LATEX);
                if (d.getIntrinsicWidth() <= availW) {
                    return Math.max(40f, d.getIntrinsicHeight());
                }
                float h = 0f;
                for (String line : wrapLatex(tex, availW)) {
                    h += Math.max(24f, buildLatex(line, MIN_LATEX).getIntrinsicHeight()) + 3f;
                }
                return h;
            } catch (Throwable ignored) {
                return 64f;
            }
        }
        contentPaint.setTextSize(38f);
        return Math.max(40f, measureTextHeight(c, contentPaint, (int) availW));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!sensorRegistered && sensorManager != null && alsSensor != null) {
            sensorRegistered = sensorManager.registerListener(
                    alsListener, alsSensor, SensorManager.SENSOR_DELAY_NORMAL);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (sensorRegistered && sensorManager != null) {
            try { sensorManager.unregisterListener(alsListener, alsSensor); } catch (Throwable ignored) {}
            sensorRegistered = false;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (musicVisible) {
            int mh = musicBarH(h);
            drawMusicBar(canvas, w, mh);
            canvas.save();
            canvas.translate(0, mh);
            drawCard(canvas, w, h - mh);
            canvas.restore();
        } else {
            drawCard(canvas, w, h);
        }
    }

    private void drawMusicBar(Canvas canvas, int w, int mh) {
        canvas.drawRect(0, 0, w, mh, bg);
        RectF r = new RectF(7, 3, w - 7, mh - 1);
        canvas.drawRoundRect(r, 10, 10, musicFrame);
        float cy = mh / 2f;
        // 圆环中心比文字光学中心略低，避免视觉上“环偏上”。
        float ringCy = cy + 1.5f;
        float radius = Math.min(9f, mh / 2f - 4f);
        RectF ring = new RectF(11, ringCy - radius, 11 + radius * 2, ringCy + radius);
        canvas.drawCircle(ring.centerX(), ring.centerY(), radius, musicRingBg);
        if (musicDur > 0) {
            float p = Math.max(0f, Math.min(1f, musicPos / (float) musicDur));
            canvas.drawArc(ring, -90f, 360f * p, false, musicRingFill);
        }
        String t = musicTitle;
        if (t.length() == 0) t = "正在载入…";
        CharSequence clipped = TextUtils.ellipsize(t, musicTitlePaint, w - 170, TextUtils.TruncateAt.END);
        canvas.drawText(clipped.toString(), 38,
                centerBaseline(musicTitlePaint, clipped.toString(), cy), musicTitlePaint);
        long sec = musicPos / 1000;
        String ts = String.format(Locale.CHINA, "%02d:%02d", sec / 60, sec % 60);
        canvas.drawText(ts, w - 16,
                centerBaseline(musicTimePaint, ts, cy), musicTimePaint);
        if (!musicPlaying) {
            // 暂停时保持显示，调用方会决定是否隐藏
        }
    }

    private void drawCard(Canvas canvas, int w, int h) {
        canvas.drawRect(0, 0, w, h, bg);
        refreshBattery();

        RectF outer = new RectF(7, 7, w - 7, h - 7);
        canvas.drawRoundRect(outer, 18, 18, frame);

        // 头部高度随屏幕高度伸缩：480×380 下约 55px，旧 640 屏也不会超过 58px。
        float headerH = clamp(h * 0.145f, 46f, 58f);
        // 字号绑 headerH（不随充能条/内容变化的稳定量），避免后滑时字突然变大。
        clockPaint.setTextSize(clamp(headerH * 0.62f, 26f, 34f));
        datePaint.setTextSize(clamp(headerH * 0.34f, 15f, 18f));
        long now = System.currentTimeMillis();
        // 整行共用一个光学中心；整体再下移 3px，修正顶部视觉偏高。
        float headerCenter = headerH * 0.5f + 3f;
        // 日期行再略低 1px，修正中文星期的视觉偏高。
        float dateCenter = headerCenter + 1f;
        canvas.drawText(timeFmt.format(now), 24, centerBaseline(clockPaint, timeFmt.format(now), headerCenter), clockPaint);
        canvas.drawText(dateFmt.format(now), w - 24, centerBaseline(datePaint, dateFmt.format(now), dateCenter), datePaint);
        drawBattery(canvas, w / 2f, headerCenter);
        if (battStyle == BATT_RING && charging()) postInvalidateDelayed(400);

        canvas.drawRect(24, headerH, w - 24, headerH + 1, divider);

        WordStore.Entry e = entry;
        if (e == null) return;

        // 比例参照 1 代（面板约占卡片高度一半），短词不撑满、长内容不挤掉解释区。
        float pad = 8f;
        float barBlock = barVisible ? 34f : 0f;
        float bottomLimit = h - pad - barBlock;
        float topLimit = headerH + 10;
        float availH = Math.max(120f, bottomLimit - topLimit);

        float needH = measureContentHeight(e.content, w - 56f);
        float minBand = Math.max(110f, availH * 0.34f);
        float maxBand = availH * 0.58f;
        float bandH = Math.max(minBand, Math.min(needH + 44f, maxBand));

        float gap = 14f;
        float explTop = bandH + gap;
        float explBottom = Math.min(availH, explTop + 130f);
        float blockH = Math.max(bandH, explBottom);
        float blockTop = topLimit + Math.max(0f, (availH - blockH) / 2f);

        RectF band = new RectF(16, blockTop, w - 16, blockTop + bandH);
        explTop = band.bottom + gap;
        explBottom = blockTop + explBottom;

        canvas.drawRoundRect(band, 14, 14, panel);
        canvas.drawRoundRect(band, 14, 14, panelBorder);
        drawBrackets(canvas, band);

        String content = e.content == null ? "" : e.content.trim();
        int start = 0, end = content.length();
        while (start < end && content.charAt(start) == '$') start++;
        while (end > start && content.charAt(end - 1) == '$') end--;
        boolean latexDone = false;
        if (start > 0 && end < content.length() && end > start) {
            latexDone = drawLatex(canvas, content.substring(start, end), band);
        }
        if (!latexDone) drawPlain(canvas, content, band);

        if (!TextUtils.isEmpty(e.explanation)) {
            RectF area = new RectF(22, explTop, w - 22, explBottom);
            drawExplanation(canvas, e.explanation, area);
        }
        if (barVisible) drawBar(canvas, w, h);
        String als = alsLux < 0 ? "light：-- lx" : String.format(Locale.CHINA, "light：%.0f lx", alsLux);
        canvas.drawText(als, 20, centerBaseline(alsPaint, als, h - 12), alsPaint);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * 让文本在 cy 处垂直居中时该用的基线。
     * 用实际字形的包围盒（getTextBounds）做光学居中，而不是 ascent/descent 的
     * 字体盒子中心——数字/中文的实际视觉重心和字体盒子并不重合，这是之前
     * 时间/日期/电量看起来偏高、没落在格子正中的原因。
     */
    private static float centerBaseline(Paint p, String s, float cy) {
        android.graphics.Rect r = new android.graphics.Rect();
        p.getTextBounds(s, 0, s.length(), r);
        return cy - (r.top + r.bottom) / 2f;
    }

    /**
     * 解释区自动适配：从 20sp 逐级缩到 13sp，并按可用高度放宽行数。
     * 旧版固定 3 行 + 固定 y，380 高度下长释义会被硬裁；这里只有在缩到最小
     * 字号仍放不下时才在最后一行省略，尽量把整段释义保留下来。
     */
    private void drawExplanation(Canvas canvas, String text, RectF area) {
        int width = (int) area.width();
        if (width <= 0 || area.height() <= 0) return;
        // 释义本身是公式（$...$）时按公式渲染，避免把 LaTeX 源码当文字铺开。
        String t = text == null ? "" : text.trim();
        if (t.length() > 2 && t.startsWith("$") && t.endsWith("$")) {
            if (drawLatex(canvas, t.substring(1, t.length() - 1).trim(), area)) return;
        }
        float size = 20f;
        final float minSize = 13f;
        StaticLayout sl = null;
        while (size >= minSize) {
            explPaint.setTextSize(size);
            int maxLines = Math.max(1, (int) (area.height() / (size * 1.28f)));
            sl = StaticLayout.Builder
                    .obtain(text, 0, text.length(), explPaint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(maxLines)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build();
            boolean clipped = sl.getLineCount() > 0
                    && sl.getEllipsisCount(sl.getLineCount() - 1) > 0;
            if ((sl.getHeight() <= area.height() && !clipped) || size <= minSize) break;
            size -= 1f;
        }
        if (sl == null) return;
        canvas.save();
        float ty = area.top + Math.max(0f, (area.height() - sl.getHeight()) / 2f);
        canvas.translate(area.left, ty);
        sl.draw(canvas);
        canvas.restore();
    }

    private void drawBar(Canvas canvas, int w, int h) {
        float cx = w / 2f;
        float bh = 14f;
        float top = h - 8f - 30f;
        float bw = Math.min(300f, w - 80f);
        float left = cx - bw / 2f;
        canvas.drawRoundRect(new RectF(left, top, left + bw, top + bh), bh / 2f, bh / 2f, barTrack);
        if (barProgress > 0.005f) {
            canvas.drawRoundRect(new RectF(left, top, left + bw * barProgress, top + bh), bh / 2f, bh / 2f, barFill);
        }
        String label = barDone ? "已掌握" : ("后滑标记 " + Math.round(barProgress * 3) + "/3");
        canvas.drawText(label, cx, top + bh + 14f, barText);
    }

    // ---------------- 电量显示 ----------------

    private long battCacheTime = 0;
    private int battCacheLevel = 100;
    private boolean battCacheCharging = false;

    private void refreshBattery() {
        long now = System.currentTimeMillis();
        if (now - battCacheTime < 5000) return;
        battCacheTime = now;
        if (demoLevel >= 0) {
            battCacheLevel = Math.max(0, Math.min(100, demoLevel));
            battCacheCharging = demoCharging;
            return;
        }
        try {
            Intent b = getContext().registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return;
            int l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int s = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (l >= 0 && s > 0) battCacheLevel = Math.max(0, Math.min(100, l * 100 / s));
            int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            battCacheCharging = st == BatteryManager.BATTERY_STATUS_CHARGING
                    || st == BatteryManager.BATTERY_STATUS_FULL;
        } catch (Throwable ignored) {
        }
    }

    private int level() {
        return battCacheLevel;
    }

    private boolean charging() {
        return battCacheCharging;
    }

    private void drawBattery(Canvas canvas, float cx, float cy) {
        int pct = level();
        boolean chg = charging();
        switch (battStyle) {
            case BATT_RING: drawRing(canvas, cx, cy, pct, chg); break;
            case BATT_BARS: drawBars(canvas, cx, cy, pct, chg); break;
            case BATT_PILL: drawPill(canvas, cx, cy, pct, chg); break;
            case BATT_SEGMENT:
            default: drawSegment(canvas, cx, cy, pct, chg); break;
        }
    }

    /** 0：分段电池（10 格） */
    private void drawSegment(Canvas canvas, float cx, float cy, int pct, boolean chg) {
        float bw = 58, bh = 22;
        float left = cx - 42, top = cy - bh / 2f;
        RectF body = new RectF(left, top, left + bw, top + bh);
        canvas.drawRoundRect(body, 4, 4, battStroke);
        RectF tip = new RectF(body.right + 2, cy - 5, body.right + 6, cy + 5);
        canvas.drawRoundRect(tip, 1.5f, 1.5f, battFill);

        int segs = 10;
        float innerW = bw - 6;
        float segW = innerW / segs - 1.4f;
        int lit = Math.round(pct / 100f * segs);
        for (int i = 0; i < segs; i++) {
            float x = body.left + 3 + i * (segW + 1.4f);
            RectF r = new RectF(x, body.top + 3, x + segW, body.bottom - 3);
            canvas.drawRect(r, i < lit ? battFill : battDim);
        }
        battText.setTextSize(15f);
        battText.setColor(GREEN);
        canvas.drawText(pct + "%", left + bw + 14, centerBaseline(battText, pct + "%", cy), battText);
        if (chg) drawBolt(canvas, left + bw + 14 + 34, cy);
    }

    /** 1：240° 环形仪表 */
    private void drawRing(Canvas canvas, float cx, float cy, int pct, boolean chg) {
        float r = 15f;
        // 240° 弧的缺口在正下方，可见弧的垂直重心比圆心高 0.25r；整体下移 0.25r
        // 让“圆环 + % 文字”的视觉中心落在 headerCenter 上，和时钟/日期对齐。
        cy += r * 0.25f;
        String s = pct + "%";
        battText.setTextSize(14f);
        battText.setColor(GREEN);
        battText.setTextAlign(Paint.Align.LEFT);
        float tw = battText.measureText(s);
        float gap = 10f;
        float totalW = 2 * r + gap + tw;
        float left = cx - totalW / 2f;
        float rcx = left + r;

        RectF oval = new RectF(rcx - r, cy - r, rcx + r, cy + r);
        battArc.setColor(0x2A00FF66);
        canvas.drawArc(oval, 150, 240, false, battArc);
        battArc.setColor(GREEN);
        canvas.drawArc(oval, 150, 240f * pct / 100f, false, battArc);

        // 闪电放在圆环正中间；未充电常亮，充电时慢闪
        float oldAlpha = battFill.getAlpha();
        if (chg) {
            long t = System.currentTimeMillis();
            float wave = (float) (0.5 + 0.5 * Math.sin(t / 1200.0 * Math.PI * 2));
            battFill.setAlpha((int) (70 + 185 * wave));
        } else {
            battFill.setAlpha(255);
        }
        drawBolt(canvas, rcx, cy, 0.70f);
        battFill.setAlpha((int) oldAlpha);

        canvas.drawText(s, left + 2 * r + gap, centerBaseline(battText, s, cy), battText);
    }

    /** 2：柱状信号 */
    private void drawBars(Canvas canvas, float cx, float cy, int pct, boolean chg) {
        int n = 5;
        float bw = 6, gap = 4, baseY = cy + 15;
        int lit = (int) Math.ceil(pct / 100f * n);
        float startX = cx - 58;
        for (int i = 0; i < n; i++) {
            float hgt = 8 + i * 4.5f;
            RectF r = new RectF(startX + i * (bw + gap), baseY - hgt,
                    startX + i * (bw + gap) + bw, baseY);
            canvas.drawRoundRect(r, 1.5f, 1.5f, i < lit ? battFill : battDim);
        }
        battText.setTextSize(15f);
        battText.setColor(GREEN);
        canvas.drawText(pct + "%", startX + n * (bw + gap) + 8, centerBaseline(battText, pct + "%", cy), battText);
        if (chg) drawBolt(canvas, startX + n * (bw + gap) + 46, cy);
    }

    /** 3：胶囊进度条 */
    private void drawPill(Canvas canvas, float cx, float cy, int pct, boolean chg) {
        float pw = 92, ph = 16;
        RectF pill = new RectF(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f);
        canvas.drawRoundRect(pill, ph / 2f, ph / 2f, battStroke);
        float fillW = Math.max(ph, (pw - 4) * pct / 100f);
        RectF fill = new RectF(pill.left + 2, pill.top + 2, pill.left + 2 + Math.min(fillW, pw - 4), pill.bottom - 2);
        canvas.drawRoundRect(fill, (ph - 4) / 2f, (ph - 4) / 2f, battFill);
        battText.setTextSize(12f);
        battText.setColor(pct >= 46 ? 0xFF000000 : GREEN);
        String s = pct + "%";
        float tw = battText.measureText(s);
        canvas.drawText(s, cx - tw / 2f, centerBaseline(battText, s, cy), battText);
        if (chg) drawBolt(canvas, pill.right + 12, cy);
    }

    private void drawBolt(Canvas canvas, float cx, float cy) {
        drawBolt(canvas, cx, cy, 1f);
    }

    private void drawBolt(Canvas canvas, float cx, float cy, float scale) {
        bolt.reset();
        bolt.moveTo(3, -11);
        bolt.lineTo(-6, 1);
        bolt.lineTo(-1, 1);
        bolt.lineTo(-3, 11);
        bolt.lineTo(6, -1);
        bolt.lineTo(1, -1);
        bolt.close();
        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(scale, scale);
        canvas.drawPath(bolt, battFill);
        canvas.restore();
    }

    // ---------------- 内容 / 释义 ----------------

    private void drawBrackets(Canvas canvas, RectF r) {
        float len = 14f;
        float inset = 5f;
        float l = r.left - inset, t = r.top - inset, rr = r.right + inset, b = r.bottom + inset;
        canvas.drawLine(l, t, l + len, t, bracket);
        canvas.drawLine(l, t, l, t + len, bracket);
        canvas.drawLine(rr - len, t, rr, t, bracket);
        canvas.drawLine(rr, t, rr, t + len, bracket);
        canvas.drawLine(l, b - len, l, b, bracket);
        canvas.drawLine(l, b, l + len, b, bracket);
        canvas.drawLine(rr, b - len, rr, b, bracket);
        canvas.drawLine(rr - len, b, rr, b, bracket);
    }

    private boolean drawLatex(Canvas canvas, String latex, RectF area) {
        try {
            float availW = area.width() - 28f;
            float availH = area.height() - 24f;
            if (availW <= 0f || availH <= 0f) return false;

            // 1) 优先尝试单行：从 60sp 往下降到最小可读字号，能放下一行就不拆。
            for (float size = 60f; size >= MIN_LATEX; size -= 2f) {
                JLatexMathDrawable d = buildLatex(latex, size);
                int iw = d.getIntrinsicWidth();
                int ih = d.getIntrinsicHeight();
                if (iw <= 0 || ih <= 0) return false;
                if (iw <= availW && ih <= availH) {
                    drawLatexCentered(canvas, d, area);
                    return true;
                }
                if (size - 2f < MIN_LATEX) break;
            }

            // 2) 单行放不下（即使 26sp 也超宽）时再拆行。
            List<String> lines = wrapLatex(latex, availW);
            if (lines.size() > 1) {
                drawLatexLines(canvas, lines, area, availW, availH);
                return true;
            }

            // 3) 无法拆分的兜底：按最小可读字号居中；若仍超宽则整体缩放，绝不横向出界。
            JLatexMathDrawable d = buildLatex(latex, MIN_LATEX);
            int iw = d.getIntrinsicWidth();
            float sc = iw > availW ? availW / (float) iw : 1f;
            canvas.save();
            canvas.translate(area.centerX(), area.centerY());
            canvas.scale(sc, sc);
            canvas.translate(-iw / 2f, -d.getIntrinsicHeight() / 2f);
            d.setBounds(0, 0, iw, d.getIntrinsicHeight());
            d.draw(canvas);
            canvas.restore();
            return true;
        } catch (Throwable ex) {
            Log.e(TAG, "latex failed: " + latex, ex);
            return false;
        }
    }

    private void drawLatexCentered(Canvas canvas, JLatexMathDrawable d, RectF area) {
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) return;
        canvas.save();
        canvas.translate(area.centerX() - iw / 2f, area.centerY() - ih / 2f);
        d.setBounds(0, 0, iw, ih);
        d.draw(canvas);
        canvas.restore();
    }

    /**
     * 多行公式：每行独立按宽度缩放到 [MIN_LATEX, MAX_LATEX_LINE]，不再让整块
     * 一起缩到看不清。wrapLatex 已经保证每行在 26sp 下都能放下，所以不会横向出格。
     */
    private void drawLatexLines(Canvas canvas, List<String> lines, RectF area,
                                float availW, float availH) {
        // 所有行统一字号：取各行在最大字号下宽度的最小值来定，避免“第一行大、后面小”。
        float widest = 0f;
        for (String line : lines) {
            JLatexMathDrawable d0 = buildLatex(line, MAX_LATEX_LINE);
            widest = Math.max(widest, d0.getIntrinsicWidth());
        }
        if (widest <= 0f) return;
        float uniform = widest <= availW ? MAX_LATEX_LINE : MAX_LATEX_LINE * availW / widest;
        uniform = clamp(uniform, 16f, MAX_LATEX_LINE);

        List<JLatexMathDrawable> ds = new ArrayList<>();
        float totalH = 0f;
        for (String line : lines) {
            JLatexMathDrawable ld = buildLatex(line, uniform);
            if (ld.getIntrinsicWidth() <= 0) continue;
            ds.add(ld);
            totalH += ld.getIntrinsicHeight();
        }
        if (ds.isEmpty()) return;
        totalH += 3f * (ds.size() - 1);

        // 高度仍放不下时整体等比缩小（宽度随之收窄，不会出界）。
        if (totalH > availH && totalH > 0f) {
            float k = availH / totalH;
            uniform = Math.max(12f, uniform * k);
            ds.clear();
            totalH = 0f;
            for (String line : lines) {
                JLatexMathDrawable ld = buildLatex(line, uniform);
                if (ld.getIntrinsicWidth() <= 0) continue;
                ds.add(ld);
                totalH += ld.getIntrinsicHeight();
            }
            if (ds.isEmpty()) return;
            totalH += 3f * (ds.size() - 1);
        }

        float y = area.centerY() - totalH / 2f;
        for (JLatexMathDrawable ld : ds) {
            int w = ld.getIntrinsicWidth();
            int h = ld.getIntrinsicHeight();
            canvas.save();
            canvas.translate(area.centerX() - w / 2f, y);
            ld.setBounds(0, 0, w, h);
            ld.draw(canvas);
            canvas.restore();
            y += h + 3f;
        }
    }

    private List<String> wrapLatex(String latex, float availW) {
        String s = latex.trim();
        String prefix = "", suffix = "";
        if (s.startsWith("\\mathrm{") && s.endsWith("}")) {
            prefix = "\\mathrm{";
            suffix = "}";
            s = s.substring(8, s.length() - 1);
        }
        List<String> parts = new ArrayList<>();
        if (s.contains("\\quad")) {
            // 多步反应链：先按 \quad 拆成各步，过宽的步骤再进一步拆。
            for (String chunk : s.split("\\\\quad")) {
                String line = cleanLatexLine(chunk);
                if (line.length() > 0) addLatexLine(line, availW, parts);
            }
        }
        if (parts.size() <= 1) {
            parts.clear();
            splitLatex(s, availW, parts, 0);
        }
        if (parts.isEmpty()) parts.add(s);
        List<String> clean = new ArrayList<>();
        for (String part : parts) {
            String line = cleanLatexLine(part);
            if (line.length() > 0) clean.add(line);
        }
        if (clean.isEmpty()) clean.add(s);
        if (prefix.length() > 0) {
            List<String> wrapped = new ArrayList<>();
            for (String part : clean) wrapped.add(prefix + part + suffix);
            return wrapped;
        }
        return clean;
    }

    /** 把单条 latex 片段按最小可读字号装进 availW；装不下就从中点拆成两行。 */
    private void addLatexLine(String s, float availW, List<String> out) {
        if (s.length() == 0) return;
        if (latexWidth(s) <= availW) {
            out.add(s);
            return;
        }
        splitLatex(s, availW, out, 0);
    }

    private String cleanLatexLine(String s) {
        String line = s.trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            if (line.startsWith("\\quad")) {
                line = line.substring(5).trim();
                changed = true;
            }
            if (line.startsWith(";")) {
                line = line.substring(1).trim();
                changed = true;
            }
            if (line.endsWith("\\quad")) {
                line = line.substring(0, line.length() - 5).trim();
                changed = true;
            }
            if (line.endsWith(";")) {
                line = line.substring(0, line.length() - 1).trim();
                changed = true;
            }
        }
        return line;
    }

    /** 最多拆到 2 行，避免“过多换行”。 */
    private void splitLatex(String s, float availW, List<String> out, int depth) {
        if (s.length() == 0) return;
        if (latexWidth(s) <= availW || depth >= 1) {
            out.add(s);
            return;
        }
        int idx = bestLatexBreak(s);
        if (idx <= 0 || idx >= s.length()) {
            out.add(s);
            return;
        }
        String a = s.substring(0, idx).trim();
        String b = s.substring(idx).trim();
        if (a.length() == 0 || b.length() == 0) {
            out.add(s);
            return;
        }
        splitLatex(a, availW, out, depth + 1);
        splitLatex(b, availW, out, depth + 1);
    }

    private float latexWidth(String s) {
        try {
            int w = buildLatex(s, MIN_LATEX).getIntrinsicWidth();
            return w > 0 ? w : Float.MAX_VALUE;
        } catch (Throwable ignored) {
            return Float.MAX_VALUE;
        }
    }

    /** 只在最外层找断点，优先关系符/箭头，其次加号；返回断点前的位置。 */
    private int bestLatexBreak(String s) {
        int depth = 0;
        int mid = s.length() / 2;
        int best = -1;
        int bestScore = Integer.MAX_VALUE;
        for (int i = 1; i < s.length() - 1; i++) {
            char c = s.charAt(i);
            if (c == '{') { depth++; continue; }
            if (c == '}') { if (depth > 0) depth--; continue; }
            if (depth != 0) continue;
            boolean arrow = s.startsWith("\\rightarrow", i)
                    || s.startsWith("\\xrightarrow", i)
                    || s.startsWith("\\xleftarrow", i)
                    || s.startsWith("\\rightleftarrows", i)
                    || s.startsWith("\\rightleftharpoons", i)
                    || s.startsWith("\\leftrightarrow", i)
                    || s.startsWith("\\leftrightharpoons", i)
                    || s.startsWith("\\stackrel", i);
            int weight = (arrow || c == '=') ? 0 : (c == '+' ? 1 : -1);
            if (weight < 0) continue;
            int score = weight * 10000 + Math.abs(i - mid);
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    private JLatexMathDrawable buildLatex(String latex, float size) {
        return JLatexMathDrawable.builder(latex)
                .textSize(size).color(GREEN).align(JLatexMathDrawable.ALIGN_CENTER)
                .padding(0).fitCanvas(false).build();
    }

    private void drawPlain(Canvas canvas, String text, RectF area) {
        if (TextUtils.isEmpty(text)) return;
        float maxW = area.width() - 40;
        float maxH = area.height() - 20;
        if (maxW <= 0 || maxH <= 0) return;
        // 字号按 band 高度自适应，不再一律 58；380 屏下略小但仍醒目。
        float size = Math.min(58f, Math.max(30f, area.height() * 0.34f));
        final float minSize = 18f;
        StaticLayout sl = null;
        while (size >= minSize) {
            contentPaint.setTextSize(size);
            int maxLines = Math.max(1, (int) (maxH / (size * 1.25f)));
            sl = StaticLayout.Builder
                    .obtain(text, 0, text.length(), contentPaint, (int) maxW)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(maxLines)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build();
            boolean clipped = sl.getLineCount() > 0
                    && sl.getEllipsisCount(sl.getLineCount() - 1) > 0;
            if ((sl.getHeight() <= maxH && !clipped) || size <= minSize) break;
            size -= 2f;
        }
        if (sl == null) return;
        canvas.save();
        float ty = area.top + Math.max(0, (area.height() - sl.getHeight()) / 2f);
        canvas.translate(area.left + 20, ty);
        sl.draw(canvas);
        canvas.restore();
    }
}
