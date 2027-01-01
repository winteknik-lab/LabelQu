package id.labelqu;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** Menjaga proses tetap hidup selama mencetak, walau layar mati atau pindah aplikasi. */
public class PrintService extends Service {
    private static final String CHANNEL = "cetak", STOP = "stop";
    private static final int RUNNING = 1, DONE = 2;
    private PowerManager.WakeLock wake;

    static void start(Context c) {
        Intent i = new Intent(c, PrintService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void progress(Context c, String text) {
        c.getSystemService(NotificationManager.class).notify(RUNNING, notification(c, text, true));
    }

    static void finish(Context c, String result) {
        try { c.startService(new Intent(c, PrintService.class).setAction(STOP)); }
        catch (IllegalStateException ignored) { c.stopService(new Intent(c, PrintService.class)); } // layanan sudah mati
        c.getSystemService(NotificationManager.class).notify(DONE, notification(c, result, false));
    }

    private static Notification notification(Context c, String text, boolean running) {
        if (Build.VERSION.SDK_INT >= 26)
            c.getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "Cetak", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return b.setSmallIcon(android.R.drawable.stat_sys_upload_done).setContentTitle("LabelQu")
                .setContentText(text).setContentIntent(open).setOngoing(running).setOnlyAlertOnce(true).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        Notification n = notification(this, "Mencetak...", true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(RUNNING, n);
        if (intent != null && STOP.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
        } else if (wake == null) {
            wake = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LabelQu:cetak");
            wake.acquire(60 * 60 * 1000L); // batas aman satu jam
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
