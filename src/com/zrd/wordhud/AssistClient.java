package com.zrd.wordhud;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import org.json.JSONObject;

/**
 * 注册成 Rokid AssistServer 的客户端，直接接收与系统桌面同源的
 * cmd_bluetooth_gatt_status（手机 App 连接状态）。
 *
 * 协议（从系统启动器反编译得到）：
 *   IAssistServer.registerClient = transact(1): writeString(clientId) + writeStrongBinder(IAssistClient)
 *   IAssistServer.unRegisterClient = transact(2): writeString(clientId)
 *   IAssistClient.onRegisterResult = 1
 *   IAssistClient.onMessageReceive  = 2，返回 int
 *   AssistMessage 的 Parcel 顺序：long messageId, String packageName, String infoType, long time, String message
 */
public class AssistClient {

    private static final String TAG = "WordHUD-assist";
    private static final String SERVER_PKG = "com.rokid.os.sprite.assistserver";
    private static final String SERVER_CLS = "com.rokid.os.sprite.assist.MasterAssistService";
    private static final String SERVER_DESC = "com.rokid.os.sprite.assist.server.IAssistServer";
    private static final String CLIENT_DESC = "com.rokid.os.sprite.assist.client.IAssistClient";

    public interface Listener {
        void onRegistered();
        void onConnectionStatus(boolean connected);
        void onThirdAppRunning(boolean running);
        void onRecording(boolean recording);
        void onVideoRecord(String status, long startVideoTime);
        void onServerGone();
    }

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private IBinder server;
    private boolean bound;
    private boolean stopped = false;

    private final IBinder clientBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            switch (code) {
                case 1: { // onRegisterResult(RegisterResult)
                    if (data != null) data.enforceInterface(CLIENT_DESC);
                    if (reply != null) reply.writeNoException();
                    Log.i(TAG, "onRegisterResult");
                    main.post(new Runnable() { public void run() { listener.onRegistered(); } });
                    return true;
                }
                case 2: { // onMessageReceive(AssistMessage)
                    if (data == null) return true;
                    data.enforceInterface(CLIENT_DESC);
                    long id = data.readLong();
                    String pkg = data.readString();
                    String infoType = data.readString();
                    long time = data.readLong();
                    String message = data.readString();
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeInt(1);
                    }
                    Log.d(TAG, "msg id=" + id + " pkg=" + pkg + " type=" + infoType + " body=" + message);
                    handle(infoType, message);
                    return true;
                }
                case 3: { // onDataReceive(String, String, byte[])
                    if (data == null) return true;
                    data.enforceInterface(CLIENT_DESC);
                    data.readString();
                    data.readString();
                    data.createByteArray();
                    if (reply != null) reply.writeNoException();
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            server = service;
            bound = true;
            Parcel d = Parcel.obtain();
            Parcel r = Parcel.obtain();
            try {
                d.writeInterfaceToken(SERVER_DESC);
                d.writeString(app.getPackageName());
                d.writeStrongBinder(clientBinder);
                service.transact(1, d, r, 0);
                r.readException();
                Log.i(TAG, "registerClient sent as " + app.getPackageName());
            } catch (Throwable t) {
                Log.e(TAG, "registerClient failed", t);
            } finally {
                d.recycle();
                r.recycle();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            server = null;
            Log.w(TAG, "assist server disconnected");
            main.post(new Runnable() { public void run() { listener.onServerGone(); } });
            scheduleRetry();
        }
    };

    public AssistClient(Context ctx, Listener l) {
        this.app = ctx.getApplicationContext();
        this.listener = l;
    }

    public void start() {
        stopped = false;
        if (bound) return;
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(SERVER_PKG, SERVER_CLS));
            boolean ok = app.bindService(i, conn, Context.BIND_AUTO_CREATE);
            Log.i(TAG, "bindService -> " + ok);
            if (!ok) scheduleRetry();
        } catch (Throwable t) {
            Log.e(TAG, "bindService failed", t);
            scheduleRetry();
        }
    }

    private void scheduleRetry() {
        if (stopped) return;
        main.postDelayed(new Runnable() {
            public void run() {
                if (!stopped && !bound) start();
            }
        }, 3000);
    }

    public void stop() {
        stopped = true;
        if (bound && server != null) {
            Parcel d = Parcel.obtain();
            Parcel r = Parcel.obtain();
            try {
                d.writeInterfaceToken(SERVER_DESC);
                d.writeString(app.getPackageName());
                server.transact(2, d, r, 0);
                r.readException();
            } catch (Throwable ignored) {
            } finally {
                d.recycle();
                r.recycle();
            }
        }
        try {
            if (bound) app.unbindService(conn);
        } catch (Throwable ignored) {
        }
        bound = false;
        server = null;
    }

    private void handle(String infoType, String message) {
        if (message == null) return;
        try {
            JSONObject o = new JSONObject(message);
            // 外层 infoType 统一是 cmd_handle_msg_result，真正的类型在 JSON 的 "type" 字段
            String type = o.optString("type", "");
            JSONObject data = o.optJSONObject("data");
            if ("cmd_notify_scene_status".equals(type) && data != null) {
                final boolean third = data.optBoolean("thirdAppRunning", false);
                final boolean rec = data.optBoolean("videoRecordRunning", false)
                        || data.optBoolean("intervalRecordRunning", false)
                        || data.optBoolean("mixRecordRunning", false);
                Log.i(TAG, "thirdAppRunning = " + third + ", recording = " + rec);
                main.post(new Runnable() {
                    public void run() {
                        listener.onThirdAppRunning(third);
                        listener.onRecording(rec);
                    }
                });
                return;
            }
            if ("result_video_record".equals(type) && data != null) {
                final String status = data.optString("status", "");
                final long st = data.optLong("startVideoTime", 0);
                Log.i(TAG, "video record status=" + status + " start=" + st);
                main.post(new Runnable() { public void run() { listener.onVideoRecord(status, st); } });
                return;
            }
            if (!"cmd_bluetooth_gatt_status".equals(type) && !"cmd_bluetooth_gatt_status".equals(infoType)) return;
            if (data == null) return;
            final boolean status = data.optBoolean("status", false);
            Log.i(TAG, "phone app connected = " + status);
            main.post(new Runnable() { public void run() { listener.onConnectionStatus(status); } });
        } catch (Throwable t) {
            Log.e(TAG, "parse status failed: " + message, t);
        }
    }
}
