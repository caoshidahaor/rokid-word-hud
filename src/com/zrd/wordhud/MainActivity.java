package com.zrd.wordhud;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.TextView;

/**
 * 只负责拉起后台服务并退出，不显示任何状态信息。
 */
public class MainActivity extends Activity {

    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 全黑，无信息
        TextView tv = new TextView(this);
        tv.setBackgroundColor(Color.BLACK);
        tv.setGravity(Gravity.CENTER);
        setContentView(tv);

        Intent i = new Intent(this, WordService.class);
        i.putExtra("preview", true);
        Intent src = getIntent();
        if (src != null) {
            if (src.hasExtra("battery_style")) i.putExtra("battery_style", src.getIntExtra("battery_style", 0));
            if (src.hasExtra("demo_level")) i.putExtra("demo_level", src.getIntExtra("demo_level", -1));
            if (src.hasExtra("demo_charging")) i.putExtra("demo_charging", src.getBooleanExtra("demo_charging", false));
            if (src.hasExtra("rec_preview")) i.putExtra("rec_preview", src.getBooleanExtra("rec_preview", false));
        }
        startForegroundService(i);

        h.postDelayed(new Runnable() {
            public void run() { finish(); }
        }, 300);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                || event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                || event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
            finish();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
