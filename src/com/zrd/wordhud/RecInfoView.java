package com.zrd.wordhud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 录像 HUD 左框（与右框并排）：
 *   REC + 录制时长
 *   文件大小 + CPU 占用 + GPU 占用
 */
public class RecInfoView extends View {

    private static final int GREEN = 0xFF00FF66;

    private long startElapsed;
    private long lastCpuTotal = -1, lastCpuIdle = -1;
    private long lastGpuBusy = -1, lastGpuTotal = -1;
    private float cpuPct = 0, gpuPct = 0;
    private float sizeMb = 0;
    private long lastCalc = 0;

    private final Paint bg = new Paint();
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint recPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public RecInfoView(Context c) {
        super(c);
        bg.setColor(Color.BLACK);
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(1.4f);
        frame.setColor(0x6600FF66);
        dot.setColor(GREEN);
        recPaint.setColor(0xFF8CFFB0);
        recPaint.setTextSize(11f);
        recPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        timePaint.setColor(GREEN);
        timePaint.setTextSize(24f);
        timePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        labelPaint.setColor(0xFF8CFFB0);
        labelPaint.setTextSize(9f);
        labelPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        valuePaint.setColor(GREEN);
        valuePaint.setTextSize(13f);
        valuePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        valuePaint.setTextAlign(Paint.Align.RIGHT);
    }

    public void setStart(long elapsedRealtime) {
        this.startElapsed = elapsedRealtime;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        canvas.drawRect(0, 0, w, h, bg);
        canvas.drawRoundRect(new RectF(2, 2, w - 2, h - 2), 10, 10, frame);

        long elapsed = Math.max(0, SystemClock.elapsedRealtime() - startElapsed);
        long sec = elapsed / 1000;
        String t = String.format("%02d:%02d", sec / 60, sec % 60);

        boolean on = (SystemClock.elapsedRealtime() / 500) % 2 == 0;
        dot.setAlpha(on ? 255 : 50);
        canvas.drawCircle(14, 20, 3.5f, dot);
        canvas.drawText("REC", 22, 24, recPaint);
        canvas.drawText(t, 12, 60, timePaint);

        if (SystemClock.elapsedRealtime() - lastCalc > 900) {
            lastCalc = SystemClock.elapsedRealtime();
            calcCpu();
            calcGpu();
            calcSize(elapsed);
        }

        String size = sizeMb >= 1024 ? String.format("%.2fGB", sizeMb / 1024f) : String.format("%.1fMB", sizeMb);
        int y = 88;
        canvas.drawText("SIZE", 12, y, labelPaint);
        canvas.drawText(size, w - 12, y + 1, valuePaint);
        y += 24;
        canvas.drawText("CPU", 12, y, labelPaint);
        canvas.drawText(Math.round(cpuPct) + "%", w - 12, y + 1, valuePaint);
        y += 24;
        canvas.drawText("GPU", 12, y, labelPaint);
        canvas.drawText(Math.round(gpuPct) + "%", w - 12, y + 1, valuePaint);

        postInvalidateDelayed(500);
    }

    private void calcCpu() {
        try {
            BufferedReader br = new BufferedReader(new FileReader("/proc/stat"));
            String line = br.readLine();
            br.close();
            String[] p = line.trim().split("\\s+");
            long total = 0, idle = 0;
            for (int i = 1; i < p.length && i <= 8; i++) {
                long v = Long.parseLong(p[i]);
                total += v;
                if (i == 4 || i == 5) idle += v;
            }
            if (lastCpuTotal > 0) {
                long dt = total - lastCpuTotal;
                long di = idle - lastCpuIdle;
                if (dt > 0) cpuPct = Math.max(0, Math.min(100, 100f * (dt - di) / dt));
            }
            lastCpuTotal = total;
            lastCpuIdle = idle;
        } catch (Throwable ignored) {
        }
    }

    private void calcGpu() {
        try {
            BufferedReader br = new BufferedReader(new FileReader("/sys/class/kgsl/kgsl-3d0/gpubusy"));
            String line = br.readLine();
            br.close();
            String[] p = line.trim().split("\\s+");
            long busy = Long.parseLong(p[0]);
            long total = Long.parseLong(p[1]);
            if (lastGpuBusy >= 0) {
                long db = busy - lastGpuBusy;
                long dt = total - lastGpuTotal;
                if (dt > 0) gpuPct = Math.max(0, Math.min(100, 100f * db / dt));
                else gpuPct = 0;
            }
            lastGpuBusy = busy;
            lastGpuTotal = total;
        } catch (Throwable ignored) {
        }
    }

    private void calcSize(long elapsedMs) {
        File dir = new File("/sdcard/Movies/Camera");
        File[] files = dir.listFiles();
        File newest = null;
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (!n.startsWith("vid-")) continue;
                if (!n.endsWith(".tmp") && !n.endsWith(".mp4")) continue;
                if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
            }
        }
        if (newest != null && newest.length() > 0) {
            sizeMb = newest.length() / 1048576f;
        } else {
            sizeMb = elapsedMs / 1000f * 3.2f;
        }
    }
}
