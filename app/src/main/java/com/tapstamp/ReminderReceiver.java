package com.tapstamp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import java.util.List;

/** Shows the "time for a feed" notification, refreshes the widget, re-arms after a reboot. */
public class ReminderReceiver extends BroadcastReceiver {

    // Channel ids are new on purpose, so the sound settings below apply on every phone.
    static final String CHANNEL = "feed_reminders_v3";
    private static final String CHANNEL_QUIET = "feed_reminders_quiet";

    @Override
    public void onReceive(Context context, Intent intent) {
        String act = intent.getAction();
        if (Vitamin.ACTION_ALARM.equals(act)) {
            Vitamin.onAlarm(context);
            return;
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act) || Intent.ACTION_TIME_CHANGED.equals(act)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
            // An app update or a clock change cancels alarms: set them again.
            Reminder.reschedule(context);
            Reminder.scheduleSync(context);
            Vitamin.schedule(context);
            StampWidget.refreshAll(context);
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Vitamin.schedule(context);
            Reminder.reschedule(context);
            Reminder.scheduleSync(context);
            SyncService.refresh(context);
            return;
        }
        if (Reminder.ACTION_SYNC.equals(intent.getAction())) {
            final PendingResult pending = goAsync();
            Reminder.scheduleSync(context);
            Sync.syncNow(context, new Runnable() {
                @Override
                public void run() {
                    pending.finish();
                }
            });
            return;
        }
        if (Reminder.ACTION_TICK.equals(intent.getAction())) {
            // Just refresh the "Next feed in ..." text and queue the next refresh.
            StampWidget.refreshAll(context);
            Reminder.scheduleTick(context);
            return;
        }
        // The feed is due: flip the widget to "Feed due now".
        StampWidget.refreshAll(context);
        if (!Reminder.enabled(context)) return;
        post(context);
    }

    /** Creates the sound and quiet channels (safe to call again). */
    static void ensureChannels(Context context) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.deleteNotificationChannel("feed_reminders");
        nm.deleteNotificationChannel("feed_reminders_v2");

        // Normal: the phone's standard notification sound. Quiet hours: vibration only.
        NotificationChannel normal = new NotificationChannel(
                CHANNEL, "Feed reminders", NotificationManager.IMPORTANCE_DEFAULT);
        normal.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
        nm.createNotificationChannel(normal);

        NotificationChannel quiet = new NotificationChannel(
                CHANNEL_QUIET, "Feed reminders (quiet hours)", NotificationManager.IMPORTANCE_DEFAULT);
        quiet.setSound(null, null);
        quiet.enableVibration(true);
        nm.createNotificationChannel(quiet);

    }

    private static android.media.Ringtone beep; // kept so it is not stopped early

    /** Shows the "time for a feed" notification (also used by the Test button). */
    static void post(Context context) {
        ensureChannels(context);
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        List<Long> taps = Store.all(context);
        String text = taps.isEmpty()
                ? "Tap to open Feed Log"
                : "Last feed was at " + Store.time(taps.get(taps.size() - 1));

        PendingIntent open = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // "Fed 90" / "Fed 120" log a feed right from the notification.
        Notification.Builder nb = new Notification.Builder(context,
                Reminder.isQuietNow(context) ? CHANNEL_QUIET : CHANNEL);
        for (int i = 0; i < Reminder.QUICK_ML.length; i++) {
            Intent fed = new Intent(context, StampWidget.class).setAction(StampWidget.ACTION_STAMP)
                    .putExtra(StampWidget.EXTRA_ML, Reminder.QUICK_ML[i]);
            PendingIntent fedPi = PendingIntent.getBroadcast(context, 200 + i, fed,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_notif),
                    "Fed " + Reminder.QUICK_ML[i] + " ml", fedPi).build());
        }
        Notification n = nb
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Time for a feed")
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        nm.notify(1, n);

        // Safety net: if the phone's own settings have muted this channel, play the standard
        // notification sound ourselves (only outside quiet hours, with the ringer on and no Do Not Disturb).
        if (!Reminder.isQuietNow(context)) {
            try {
                NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
                boolean muted = ch != null
                        && (ch.getSound() == null || ch.getImportance() < NotificationManager.IMPORTANCE_DEFAULT);
                android.media.AudioManager am =
                        (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (muted && am.getRingerMode() == android.media.AudioManager.RINGER_MODE_NORMAL
                        && nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    beep = RingtoneManager.getRingtone(context,
                            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
                    beep.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                    beep.play();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
