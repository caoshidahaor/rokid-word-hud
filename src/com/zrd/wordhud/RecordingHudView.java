package com.zrd.wordhud;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 录像 HUD 右框：线绘眼镜 + CAM/CPU/GPU 引出线 + MAX 温度条。
 * 与左框（RecInfoView）并排、同高、紧挨。
 */
public class RecordingHudView extends View {

    private static final int GREEN = 0xFF00FF66;
    private static final int GREEN_DIM = 0xAA8CFFB0;

    private long lastTempTime = 0;
    private float maxTemp = 0;
    private final Map<String, Float> temps = new HashMap<>();
    private Bitmap glasses;

    private final RectF img = new RectF(18, 28, 277, 126);

    private static final float SRC_W = 600f, SRC_H = 228f;
    private static final String[] KEYS = {"CAM", "CPU", "GPU", "BAT"};
    private static final float[][] POINTS = {
            {372, 24}, {430, 45}, {500, 55}, {560, 95}
    };
    private static final float[][] LABELS = {
            {18, 18}, {108, 18}, {198, 18}, {198, 120}
    };

    private final Paint bg = new Paint();
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint itemPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public RecordingHudView(Context c) {
        super(c);
        bg.setColor(Color.BLACK);
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(1.4f);
        frame.setColor(0x6600FF66);
        barBg.setColor(0x2A00FF66);
        barFill.setColor(GREEN);
        linePaint.setStyle(Paint.Style.STROKE);

        itemPaint.setTextSize(9f);
        itemPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));

        try {
            InputStream is = c.getAssets().open("glasses-line.png");
            glasses = BitmapFactory.decodeStream(is);
            is.close();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        canvas.drawRect(0, 0, w, h, bg);
        canvas.drawRoundRect(new RectF(2, 2, w - 2, h - 2), 10, 10, frame);

        refreshTemp();

        if (glasses != null) {
            canvas.drawBitmap(glasses, null, img, null);
        }

        for (int i = 0; i < KEYS.length; i++) {
            Float v = temps.get(KEYS[i]);
            if (v == null) continue;
            float px = img.left + POINTS[i][0] * img.width() / SRC_W;
            float py = img.top + POINTS[i][1] * img.height() / SRC_H;
            boolean hot = v >= maxTemp - 0.01f;
            linePaint.setColor(hot ? GREEN : 0xAA8CFFB0);
            linePaint.setStrokeWidth(hot ? 1.8f : 1.1f);
            float lx = LABELS[i][0], ly = LABELS[i][1];
            if (i < 3) {
                canvas.drawLine(lx + 14, ly + 3, px, py, linePaint);
            } else {
                canvas.drawLine(lx, ly - 2, px, py, linePaint);
            }
            canvas.drawCircle(px, py, hot ? 2.2f : 1.4f, linePaint);
            itemPaint.setColor(hot ? GREEN : GREEN_DIM);
            canvas.drawText(KEYS[i] + " " + String.format("%.1f", v), lx, ly, itemPaint);
        }

        float barL = 10, barR = w - 10, barY = h - 12, barH = 5;
        canvas.drawRoundRect(new RectF(barL, barY, barR, barY + barH), 2.5f, 2.5f, barBg);
        float ratio = (maxTemp - 30f) / 30f;
        if (ratio < 0) ratio = 0;
        if (ratio > 1) ratio = 1;
        if (ratio > 0.02f) {
            canvas.drawRoundRect(new RectF(barL, barY, barL + (barR - barL) * ratio, barY + barH), 2.5f, 2.5f, barFill);
        }

        postInvalidateDelayed(1000);
    }

    private void refreshTemp() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastTempTime < 1000) return;
        lastTempTime = now;
        Map<String, Float> g = new HashMap<>();
        File dir = new File("/sys/class/thermal");
        File[] zones = dir.listFiles();
        if (zones != null) {
            for (File z : zones) {
                if (!z.getName().startsWith("thermal_zone")) continue;
                try {
                    String type = read(z.getPath() + "/type").trim().toLowerCase();
                    String key = group(type);
                    if (key == null) continue;
                    float v = Float.parseFloat(read(z.getPath() + "/temp").trim()) / 1000f;
                    Float old = g.get(key);
                    if (old == null || v > old) g.put(key, v);
                } catch (Throwable ignored) {
                }
            }
        }
        maxTemp = 0;
        for (Float v : g.values()) {
            if (v > maxTemp) maxTemp = v;
        }
        for (Map.Entry<String, Float> e : g.entrySet()) temps.put(e.getKey(), e.getValue());
    }

    private String group(String t) {
        if (t.startsWith("cpu")) return "CPU";
        if (t.startsWith("gpuss")) return "GPU";
        if (t.startsWith("camera")) return "CAM";
        if (t.startsWith("battery")) return "BAT";
        return null;
    }

    private String read(String path) throws Exception {
        BufferedReader br = new BufferedReader(new FileReader(path));
        try {
            return br.readLine();
        } finally {
            br.close();
        }
    }
}
