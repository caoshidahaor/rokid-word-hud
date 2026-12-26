package com.zrd.wordhud;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 词表格式（UTF-8）：
 *   - 空行分隔每一条
 *   - 每条第 1 行 = 内容（单词 / 方程式 / 小贴士；可整行用 $...$ 包住走 LaTeX 渲染）
 *   - 第 2 行起 = 解释（音标、释义、备注，可多行）
 *   - # 开头的行是注释
 *   - 已会的词在内容行前加 "[已会] "，例如：
 *       [已会] present
 *       adj. 当前的，出席的
 *     读取时自动跳过这些条目，不再依赖 SharedPreferences 逐条匹配。
 */
public final class WordStore {

    private static final String TAG = "WordHUD-store";
    public static final String FILE_DOWNLOAD = "Download/wordhud.txt";
    public static final String FILE_ROOT = "wordhud.txt";
    private static final String PREFS = "wordhud";
    /** 旧版本遗留的已会集合；只在首次升级时用于迁移到词表文件。 */
    private static final String KEY_LEARNED = "learned_contents";
    /** 词表里的已会标记。 */
    public static final String LEARNED_MARK = "[已会] ";

    public static class Entry {
        public final String content;
        public final String explanation;

        public Entry(String content, String explanation) {
            this.content = content;
            this.explanation = explanation;
        }
    }

    public static File resolveFile() {
        File ext = Environment.getExternalStorageDirectory();
        File f = new File(ext, FILE_DOWNLOAD);
        if (f.exists()) return f;
        File f2 = new File(ext, FILE_ROOT);
        if (f2.exists()) return f2;
        return f;
    }

    /** 把一条内容标记为已会，直接写进词表文件。 */
    public static void markLearned(Context ctx, String content) {
        if (content == null || content.trim().length() == 0) return;
        File f = resolveFile();
        Set<String> one = new HashSet<String>();
        one.add(content.trim());
        if (!markEntriesInFile(f, one)) {
            // 写文件失败时保留旧的 SharedPreferences 兜底，避免“点了已会”丢状态。
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            Set<String> old = sp.getStringSet(KEY_LEARNED, null);
            Set<String> set = old == null ? new HashSet<String>() : new HashSet<String>(old);
            set.add(content.trim());
            sp.edit().putStringSet(KEY_LEARNED, set).apply();
            Log.w(TAG, "markLearned: file write failed, fallback to prefs");
        }
    }

    public static boolean isLearned(Context ctx, String content) {
        if (content == null) return false;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> set = sp.getStringSet(KEY_LEARNED, null);
        if (set != null && set.contains(content)) return true;

        File f = resolveFile();
        if (!f.exists()) return false;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            boolean inEntry = false;
            boolean learned = false;
            while ((line = br.readLine()) != null) {
                if (line.length() > 0 && line.charAt(0) == '\uFEFF') line = line.substring(1);
                String t = line.trim();
                if (t.length() == 0) { inEntry = false; learned = false; continue; }
                if (t.startsWith("#")) continue;
                if (!inEntry) {
                    learned = t.startsWith(LEARNED_MARK);
                    if (learned) t = t.substring(LEARNED_MARK.length()).trim();
                    if (t.equals(content.trim())) return learned;
                    inEntry = true;
                }
            }
            return false;
        } catch (Throwable e) {
            Log.e(TAG, "isLearned failed: " + f, e);
            return false;
        } finally {
            try { if (br != null) br.close(); } catch (Throwable ignored) {}
        }
    }

    public static List<Entry> load(Context ctx) {
        List<Entry> list = new ArrayList<Entry>();
        boolean fileHasEntries = false;
        File f = resolveFile();
        if (f.exists()) {
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder content = null;
                StringBuilder expl = new StringBuilder();
                boolean learned = false;
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.length() > 0 && line.charAt(0) == '\uFEFF') line = line.substring(1);
                    String t = line.trim();
                    if (t.startsWith("#")) continue;
                    if (t.length() == 0) {
                        if (content != null) {
                            fileHasEntries = true;
                            if (!learned) list.add(new Entry(content.toString().trim(), expl.toString().trim()));
                            content = null;
                            expl.setLength(0);
                            learned = false;
                        }
                        continue;
                    }
                    if (content == null) {
                        learned = t.startsWith(LEARNED_MARK);
                        if (learned) t = t.substring(LEARNED_MARK.length()).trim();
                        if (t.length() == 0) { learned = false; continue; }
                        content = new StringBuilder(t);
                    } else {
                        if (expl.length() > 0) expl.append('\n');
                        expl.append(t);
                    }
                }
                if (content != null) {
                    fileHasEntries = true;
                    if (!learned) list.add(new Entry(content.toString().trim(), expl.toString().trim()));
                }
            } catch (Throwable e) {
                Log.e(TAG, "read failed: " + f, e);
            } finally {
                try { if (br != null) br.close(); } catch (Throwable ignored) {}
            }
        }
        if (!fileHasEntries) {
            list.add(new Entry("serendipity", "意外发现珍奇事物的能力\n/ˌserənˈdɪpəti/"));
            list.add(new Entry("H₂SO₄ + 2NaOH → Na₂SO₄ + 2H₂O", "强酸强碱中和，放热"));
            list.add(new Entry("$\\mathrm{CaCO_3 \\rightarrow CaO + CO_2\\uparrow}$", "石灰石高温分解"));
            Log.w(TAG, "word file not found or empty, using builtin list");
        }

        // 兼容旧版本：把 SharedPreferences 里的已会词一次性写入词表，然后清掉旧集合。
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> learned = sp.getStringSet(KEY_LEARNED, null);
        if (learned != null && !learned.isEmpty() && f.exists()) {
            boolean migrated = markEntriesInFile(f, learned);
            // 不管是否已经写入文件，本次加载都要把旧集合中的词过滤掉。
            List<Entry> filtered = new ArrayList<Entry>();
            for (Entry e : list) {
                if (!learned.contains(e.content)) filtered.add(e);
            }
            list = filtered;
            if (migrated) {
                sp.edit().remove(KEY_LEARNED).apply();
                Log.i(TAG, "migrated " + learned.size() + " learned entries into " + f);
            } else {
                Log.w(TAG, "migrate failed, keep prefs filter");
            }
        }
        Log.i(TAG, "loaded " + list.size() + " entries from " + f);
        return list;
    }

    /**
     * 给匹配的内容行加 "[已会] "，保留注释、空行和解释行。
     * 返回 true 表示文件可用/已成功写入；没有匹配项也返回 true。
     */
    private static boolean markEntriesInFile(File f, Set<String> contents) {
        if (f == null || !f.exists() || contents == null || contents.isEmpty()) return false;
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        BufferedReader br = null;
        BufferedWriter bw = null;
        boolean changed = false;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8"));
            String line;
            boolean inEntry = false;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0) {
                    inEntry = false;
                    bw.write(line);
                    bw.newLine();
                    continue;
                }
                if (t.startsWith("#")) {
                    bw.write(line);
                    bw.newLine();
                    continue;
                }
                if (!inEntry) {
                    String raw = t;
                    boolean already = raw.startsWith(LEARNED_MARK);
                    String c = already ? raw.substring(LEARNED_MARK.length()).trim() : raw;
                    if (contents.contains(c)) {
                        if (!already) {
                            bw.write(LEARNED_MARK + t);
                            changed = true;
                        } else {
                            bw.write(line);
                        }
                    } else {
                        bw.write(line);
                    }
                    bw.newLine();
                    inEntry = true;
                } else {
                    bw.write(line);
                    bw.newLine();
                }
            }
            bw.flush();
            bw.close();
            bw = null;
            br.close();
            br = null;
            if (!changed) {
                tmp.delete();
                return true;
            }
            if (!tmp.renameTo(f)) {
                // FUSE 媒体存储上 rename 经常失败：退化为直接把临时文件内容覆盖写回原文件
                try {
                    java.io.FileInputStream fis = new java.io.FileInputStream(tmp);
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
                    fos.flush();
                    fos.close();
                    fis.close();
                    tmp.delete();
                    Log.i(TAG, "markEntriesInFile: rename failed, wrote directly");
                    return true;
                } catch (Throwable e2) {
                    tmp.delete();
                    Log.w(TAG, "markEntriesInFile: rename failed");
                    return false;
                }
            }
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "markEntriesInFile failed: " + f, e);
            return false;
        } finally {
            try { if (bw != null) bw.close(); } catch (Throwable ignored) {}
            try { if (br != null) br.close(); } catch (Throwable ignored) {}
            if (tmp.exists()) tmp.delete();
        }
    }
}
