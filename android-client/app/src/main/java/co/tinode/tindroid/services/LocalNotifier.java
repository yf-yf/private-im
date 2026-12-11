package co.tinode.tindroid.services;

import android.Manifest;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.RingtoneManager;
import android.os.Build;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import co.tinode.tindroid.Cache;
import co.tinode.tindroid.Const;
import co.tinode.tindroid.GroupCallActivity;
import co.tinode.tindroid.MessageActivity;
import co.tinode.tindroid.R;
import co.tinode.tindroid.UiUtils;
import co.tinode.tindroid.media.VxCard;
import co.tinode.tinodesdk.ComTopic;
import co.tinode.tinodesdk.Tinode;
import co.tinode.tinodesdk.Topic;
import co.tinode.tinodesdk.User;
import co.tinode.tinodesdk.model.Drafty;
import co.tinode.tinodesdk.model.MsgServerData;

/**
 * Local notification helper replacing Firebase Cloud Messaging for GMS-free devices.
 */
public final class LocalNotifier {
    private static final int MAX_MESSAGE_LENGTH = 90;
    private static final int AVATAR_SIZE = 128;

    private LocalNotifier() {}

    public static void showMessageNotification(@NonNull Context context, @NonNull MsgServerData data) {
        if (!hasNotificationPermission(context)) {
            return;
        }
        if (data.content == null) {
            return;
        }

        final Tinode tinode = Cache.getTinode();
        Topic<?, ?, ?, ?> rawTopic = tinode.getTopic(data.topic);
        ComTopic<VxCard> topic = (rawTopic instanceof ComTopic) ? (ComTopic<VxCard>) rawTopic : null;
        if (topic != null && topic.isMuted()) {
            return;
        }

        String senderName = resolveSenderName(tinode, data.from);
        String title = senderName;
        if (topic != null && topic.isGrpType()) {
            VxCard groupCard = topic.getPub();
            String groupName = groupCard != null && !TextUtils.isEmpty(groupCard.fn)
                    ? groupCard.fn
                    : context.getString(R.string.app_name);
            title = groupName + " · " + senderName;
        }

        String body = data.content.toPlainText();
        if (body != null && body.length() > MAX_MESSAGE_LENGTH) {
            body = body.substring(0, MAX_MESSAGE_LENGTH) + "…";
        }
        if (TextUtils.isEmpty(body)) {
            body = context.getString(R.string.new_message);
        }

        Bitmap avatar = resolveAvatar(context, tinode, topic, data.from);

        Intent intent = new Intent(context, MessageActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.putExtra(Const.INTENT_EXTRA_TOPIC, data.topic);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        PendingIntent pi = PendingIntent.getActivity(
                context,
                data.topic.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, Const.NEWMSG_NOTIFICATION_CHAN_ID)
                .setSmallIcon(R.drawable.ic_icon_push)
                .setColor(ContextCompat.getColor(context, R.color.colorAccent))
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(pi);

        if (avatar != null) {
            builder.setLargeIcon(avatar);
        }

        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.notify(data.topic, 0, builder.build());
        }
    }

    public static void showGroupCallNotification(@NonNull Context context,
                                                 @NonNull MsgServerData data,
                                                 @NonNull String roomId,
                                                 boolean audioOnly) {
        if (!hasNotificationPermission(context)) {
            return;
        }
        final Tinode tinode = Cache.getTinode();
        Topic<?, ?, ?, ?> rawTopic = tinode.getTopic(data.topic);
        ComTopic<VxCard> topic = (rawTopic instanceof ComTopic) ? (ComTopic<VxCard>) rawTopic : null;
        String senderName = resolveSenderName(tinode, data.from);
        String groupName = context.getString(R.string.group_call_title);
        if (topic != null && topic.getPub() != null && !TextUtils.isEmpty(topic.getPub().fn)) {
            groupName = topic.getPub().fn;
        }

        String body = context.getString(
                audioOnly ? R.string.group_call_incoming_audio : R.string.group_call_incoming_video,
                senderName
        );

        Intent joinIntent = new Intent(context, GroupCallActivity.class);
        joinIntent.putExtra(GroupCallActivity.EXTRA_TOPIC_NAME, data.topic);
        joinIntent.putExtra(GroupCallActivity.EXTRA_ROOM_ID, roomId);
        joinIntent.putExtra(GroupCallActivity.EXTRA_AUDIO_ONLY, audioOnly);
        joinIntent.putExtra(GroupCallActivity.EXTRA_TITLE, groupName);
        joinIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        PendingIntent fullScreenPi = PendingIntent.getActivity(
                context,
                ("gcall:" + roomId).hashCode(),
                joinIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, Const.CALL_NOTIFICATION_CHAN_ID)
                .setSmallIcon(audioOnly ? R.drawable.ic_call : R.drawable.ic_videocam)
                .setColor(ContextCompat.getColor(context, R.color.colorAccent))
                .setContentTitle(groupName)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setVibrate(new long[]{0, 800, 400, 800})
                .setAutoCancel(true)
                .setFullScreenIntent(fullScreenPi, true)
                .setContentIntent(fullScreenPi);

        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.notify("group_call_" + data.topic, 1, builder.build());
        }
    }

    private static boolean hasNotificationPermission(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private static String resolveSenderName(@NonNull Tinode tinode, String uid) {
        if (TextUtils.isEmpty(uid)) return "";
        User<VxCard> user = tinode.getUser(uid);
        if (user != null && user.pub != null && !TextUtils.isEmpty(user.pub.fn)) {
            return user.pub.fn;
        }
        return uid;
    }

    private static Bitmap resolveAvatar(@NonNull Context context, Tinode tinode,
                                        ComTopic<VxCard> topic, String senderUid) {
        VxCard card = null;
        if (topic != null && topic.isGrpType()) {
            card = topic.getPub();
        } else if (!TextUtils.isEmpty(senderUid)) {
            User<VxCard> user = tinode.getUser(senderUid);
            if (user != null) card = user.pub;
        }
        if (card != null && card.getBitmap() != null) {
            return UiUtils.avatarBitmap(context, card,
                    topic != null ? topic.getTopicType() : null,
                    senderUid, AVATAR_SIZE);
        }
        return null;
    }
}
