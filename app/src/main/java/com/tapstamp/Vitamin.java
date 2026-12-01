package com.tapstamp;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.widget.Toast;

import java.util.Calendar;

/**
 * Vitamin reminder at exactly 9:30 AM and 8:00 PM. It is "active" for one hour after each time
 * (or until you tap Given). While active, the widget blinks between the feed time and a
 * vitamin panel and a notification shows. Outside those hours nothing vitamin-related shows.
 * Whether it is active is always worked out from the clock, so a late alarm cannot break it.
 */
final class Vitamin {
    static final String ACTION_ALARM = "com.tapstamp.ACTION_VITAMIN";
    static final String ACTION_DONE = "com.tapstamp.ACTION_VITAMIN_DONE";
    static final int NOTIF_ID = 6;

    private static final int[][] SLOTS = {{9, 30}, {20, 0}}; // hour, minute
    private static final long WINDOW_MS = 60 * 60000L;       // how long the alert stays
    private static final long TEST_MS = 2 * 60000L;
    private static final String PREFS = "tapstamp_vitamin";
    private static final String CHANNEL = "vitamin_v1";

    private Vitamin() {}

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return p(c).getBoolean("on", true);
    }

    static void setEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("on", on).apply();
        if (!on) cancelNotice(c);
        schedule(c);
        StampWidget.refreshAll(c);
    }

    private static long slotTime(int dayOffset, int idx) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_MONTH, dayOffset);
        cal.set(Calendar.HOUR_OF_DAY, SLOTS[idx][0]);
        cal.set(Calendar.MINUTE, SLOTS[idx][1]);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long endOf(Context c, long start) {
        return start + (start == p(c).getLong("test", 0) ? TEST_MS : WINDOW_MS);
    }

    /** Start time of the vitamin slot that is on right now and not yet given, or -1. */
    static long active(Context c) {
        long now = System.currentTimeMillis();
        SharedPreferences sp = p(c);
        long done = sp.getLong("done", 0);
        long test = sp.getLong("test", 0);
        if (test > 0 && now >= test && now < test + TEST_MS && done != test) return test;
        if (!enabled(c)) return -1;
        for (int i = 0; i < SLOTS.length; i++) {
            long s = slotTime(0, i);
            if (now >= s && now < s + WINDOW_MS && done != s) return s;
        }
        return -1;
    }

    /** The next moment something changes: a slot starting or an active alert ending. 0 = none. */
    private static long nextBoundary(Context c) {
        long now = System.currentTimeMillis();
        long best = 0;
        long test = p(c).getLong("test", 0);
        if (test > 0 && test + TEST_MS > now) best = test + TEST_MS;
        if (!enabled(c)) return best;
        for (int d = 0; d <= 1; d++) {
            for (int i = 0; i < SLOTS.length; i++) {
                long s = slotTime(d, i);
                long[] cands = {s, s + WINDOW_MS};
                for (long t : cands) {
                    if (t > now && (best == 0 || t < best)) best = t;
                }
            }
        }
        return best;
    }

    private static long nextSlotStart(Context c) {
        long now = System.currentTimeMillis();
        long best = 0;
        for (int d = 0; d <= 1; d++) {
            for (int i = 0; i < SLOTS.length; i++) {
                long s = slotTime(d, i);
                if (s > now && (best == 0 || s < best)) best = s;
            }
        }
        return best;
    }

    /** One line for the home screen. */
    static String statusLine(Context c) {
        if (!enabled(c)) return "Vitamin reminder: Off";
        if (active(c) != -1) return "Vitamin time now";
        String given = "";
        long g = p(c).getLong("given", 0);
        if (g >= Store.startOfDay(System.currentTimeMillis())) given = "  ·  last given " + Store.time(g);
        return "Vitamin: next " + Store.time(nextSlotStart(c)) + given;
    }

    private static PendingIntent alarmPending(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION_ALARM);
        return PendingIntent.getBroadcast(c, 103, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sets one exact alarm for the next change. Safe to call as often as you like. */
    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = alarmPending(c);
        am.cancel(pi);
        long t = nextBoundary(c);
        if (t == 0) return;
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
        }
    }

    /** Runs when the alarm fires: update the widget, show the notice once, set the next alarm. */
    static void onAlarm(Context c) {
        StampWidget.refreshAll(c);
        long a = active(c);
        SharedPreferences sp = p(c);
        if (a != -1 && sp.getLong("notified", 0) != a) {
            sp.edit().putLong("notified", a).apply();
            post(c, a);
        }
        schedule(c);
    }

    /** "Given" button (widget panel, notification or app). */
    static void markDone(Context c) {
        long a = active(c);
        if (a == -1) return;
        p(c).edit().putLong("done", a).putLong("given", System.currentTimeMillis()).apply();
        cancelNotice(c);
        Toast.makeText(c, "Vitamin given  " + Store.time(System.currentTimeMillis()),
                Toast.LENGTH_SHORT).show();
        StampWidget.refreshAll(c);
        schedule(c);
    }

    /** Shows the alert right now for two minutes, so you can see how it looks. */
    static void startTest(Context c) {
        p(c).edit().putLong("test", System.currentTimeMillis()).putLong("notified", 0).apply();
        onAlarm(c);
    }

    static void cancelNotice(Context c) {
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    private static void post(Context c, long slot) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Vitamin reminder",
                NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 400, 200, 400});
        nm.createNotificationChannel(ch);

        boolean test = slot == p(c).getLong("test", 0);
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent done = PendingIntent.getBroadcast(c, 400,
                new Intent(c, StampWidget.class).setAction(ACTION_DONE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(test ? "Vitamin time (test)" : "Vitamin time")
                .setContentText(test ? "This is how the alert looks" : "Scheduled for " + Store.time(slot))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(WINDOW_MS)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(c, R.drawable.ic_notif), "Given", done).build())
                .build();
        nm.notify(NOTIF_ID, n);
    }
}
