package com.zrd.wordhud;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 桌面上开始导航时让贴片消失，并过滤触摸板的“单击”用于播放/暂停音乐。
 *
 * 关键：只处理 ENTER 短按；滑动（DPAD_LEFT/RIGHT）直接放行，
 * 所以首页滑动去菜单不受影响。
 */
public class WatcherService extends AccessibilityService {

    private static final String TAG = "WordHUD-watch";

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            CharSequence pkg = event.getPackageName();
            if (pkg == null || !"com.rokid.os.sprite.launcher".equals(pkg.toString())) return;
            if (!WordService.isShowing()) return;
            CharSequence clsCs = event.getClassName();
            String cls = clsCs == null ? "" : clsCs.toString();
            if (cls.contains("ViewPager") || cls.contains("RecyclerView")) {
                Log.i(TAG, "page change -> hide, cls=" + cls);
                WordService.onUserNavigation();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            WordService.noteUserInput();
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                    && WordService.handleBackSwipe()) {
                return true;
            }
            return false;
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                    && WordService.isShowing()) {
                WordService.onForwardSwipe();
                WordService.onUserNavigation();
            }
            // 前滑交给桌面，正常进入应用列表
            return false;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && WordService.isShowing()) {
                WordService.onUserNavigation();
            }
            return false;
        }
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                WordService.noteFilterEnterDown();
                // 不消费 DOWN，保证长按录制仍由系统处理
                return false;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                return WordService.handleFilterEnterUp();
            }
        }
        return false;
    }

    @Override
    public void onInterrupt() {
    }
}
