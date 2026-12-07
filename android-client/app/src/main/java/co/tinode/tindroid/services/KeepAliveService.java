package co.tinode.tindroid.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import co.tinode.tindroid.Cache;
import co.tinode.tindroid.ChatsActivity;
import co.tinode.tindroid.R;
import co.tinode.tindroid.TindroidApp;
import co.tinode.tindroid.db.BaseDb;
import co.tinode.tinodesdk.Tinode;
import co.tinode.tinodesdk.model.MsgServerData;

/**
 * Foreground keep-alive service maintaining the Tinode WebSocket connection in the background
 * and dispatching local notifications / ringtones without Google Firebase (FCM).
 */
public class KeepAliveService extends Service {
    private static final String TAG = "KeepAliveService";
    private static final String CHANNEL_ID = "keep_alive_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final long HEARTBEAT_INTERVAL_MS = 45_000L;

    private static volatile boolean sRunning = false;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private int mReconnectAttempts = 0;
    private Tinode.EventListener mEventListener;

    public static boolean isRunning() {
        return sRunning;
    }

    public static void start(Context context) {
        if (context == null || TextUtils.isEmpty(BaseDb.getInstance().getUid())) {
            return;
        }
        if (sRunning) {
            return;
        }
        Intent intent = new Intent(context.getApplicationContext(), KeepAliveService.class);
        try {
            ContextCompat.startForegroundService(context.getApplicationContext(), intent);
        } catch (Exception ex) {
            Log.w(TAG, "Unable to start KeepAliveService", ex);
        }
    }

    public static void stop(Context context) {
        sRunning = false;
        if (context == null) return;
        context.getApplicationContext().stopService(
                new Intent(context.getApplicationContext(), KeepAliveService.class));
    }

    private final Runnable mHeartbeatTask = new Runnable() {
        @Override
        public void run() {
            if (!sRunning) return;
            ensureConnected();
            mHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        promoteForeground();
        sRunning = true;
        attachTinodeListener();
        mHandler.postDelayed(mHeartbeatTask, HEARTBEAT_INTERVAL_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (TextUtils.isEmpty(BaseDb.getInstance().getUid())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        promoteForeground();
        sRunning = true;
        attachTinodeListener();
        ensureConnected();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        mHandler.removeCallbacksAndMessages(null);
        detachTinodeListener();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.keepalive_channel_name),
                NotificationManager.IMPORTANCE_MIN
        );
        ch.setDescription(getString(R.string.keepalive_channel_description));
        ch.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.createNotificationChannel(ch);
        }
    }

    private void promoteForeground() {
        Intent openIntent = new Intent(this, ChatsActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_icon_push)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.keepalive_running_status))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(pi)
                .build();

        int fgType = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            fgType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                fgType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL;
            }
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType);
    }

    private void attachTinodeListener() {
        if (mEventListener != null) return;
        final Tinode tinode = Cache.getTinode();
        mEventListener = new Tinode.EventListener() {
            @Override
            public void onConnect(int code, String reason, java.util.Map<String, Object> params) {
                mReconnectAttempts = 0;
            }

            @Override
            public void onDisconnect(boolean byServer, int code, String reason) {
                if (!sRunning || TextUtils.isEmpty(BaseDb.getInstance().getUid())) {
                    return;
                }
                long delayMs = Math.min(30_000L, 3_000L * (1L << Math.min(3, mReconnectAttempts)));
                mReconnectAttempts++;
                mHandler.postDelayed(() -> ensureConnected(), delayMs);
            }

            @Override
            public void onDataMessage(MsgServerData data) {
                if (data == null || Cache.getTinode().isMe(data.from)) {
                    return;
                }
                // 1v1 WebRTC call signaling is already handled by Cache.java + CallManager.
                if (!TextUtils.isEmpty(data.getStringHeader("webrtc"))) {
                    return;
                }
                String groupCallRoom = data.getStringHeader("livekit_room");
                boolean isViewingTopic = TindroidApp.isInForeground()
                        && TextUtils.equals(data.topic, Cache.getSelectedTopicName());
                if (!TextUtils.isEmpty(groupCallRoom)) {
                    if (!isViewingTopic) {
                        boolean audioOnly = data.getBooleanHeader("audio_only");
                        LocalNotifier.showGroupCallNotification(
                                KeepAliveService.this, data, groupCallRoom, audioOnly);
                    }
                    return;
                }
                if (!isViewingTopic) {
                    LocalNotifier.showMessageNotification(KeepAliveService.this, data);
                }
            }
        };
        tinode.addListener(mEventListener);
    }

    private void detachTinodeListener() {
        if (mEventListener != null) {
            try {
                Cache.getTinode().removeListener(mEventListener);
            } catch (Exception ignored) {
            }
            mEventListener = null;
        }
    }

    private void ensureConnected() {
        if (TextUtils.isEmpty(BaseDb.getInstance().getUid())) return;
        Tinode tinode = Cache.getTinode();
        if (!tinode.isConnected()) {
            new Thread(() -> {
                try {
                    tinode.reconnectNow(false, false, false);
                    Cache.attachMeTopic(null);
                } catch (Exception ex) {
                    Log.d(TAG, "KeepAlive reconnect attempt failed", ex);
                }
            }, "KeepAliveReconnect").start();
        }
    }
}
