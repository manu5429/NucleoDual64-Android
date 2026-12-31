package com.dsemu.drastic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** Mantiene vivo el proceso al minimizar con un juego abierto o una conexion. Instancia 1; la 2 usa KeepAlive2. */
public class KeepAlive extends Service {
    private static final String CHANNEL = "conexion";
    private static boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock lock;
    private String shown;
    private android.graphics.Bitmap art;

    private final Runnable check = new Runnable() {
        public void run() {
            if (!Multiplayer.keepAliveNeeded()) {
                stopSelf();
                return;
            }
            refresh();
            handler.postDelayed(this, 5000L);
        }
    };

    /** Se llama con una pantalla visible: Android no deja iniciar el servicio desde segundo plano. */
    static void sync(Context c) {
        try {
            if (running || Build.VERSION.SDK_INT < 26 || !Multiplayer.keepAliveNeeded()) {
                return;
            }
            Class<?> service = Multiplayer.isSecond() ? KeepAlive2.class : KeepAlive.class;
            c.startForegroundService(new Intent(c, service));
            running = true;
        } catch (Throwable ignored) {
        }
    }

    private Notification build(String text) {
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle("DraStic+")
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (art != null) {
            b.setLargeIcon(art);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open != null && !Multiplayer.isSecond()) {
            b.setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE));
        }
        return b.build();
    }

    /** Actualiza el texto y solo mantiene despierto el procesador si hay conexion. */
    private void refresh() {
        String text = Multiplayer.keepAliveText();
        android.graphics.Bitmap image = Multiplayer.keepAliveArt();
        if (!text.equals(shown) || image != art) {
            art = image;
            shown = text;
            startForeground(Multiplayer.isSecond() ? 4202 : 4201, build(text));
        }
        if (Multiplayer.connectionActive()) {
            if (lock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "drastic:conexion");
                lock.setReferenceCounted(false);
            }
            if (!lock.isHeld()) {
                lock.acquire(60L * 60L * 1000L);
            }
        } else if (lock != null && lock.isHeld()) {
            lock.release();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "DraStic+", NotificationManager.IMPORTANCE_LOW));
            shown = null;
            refresh();
            handler.removeCallbacks(check);
            handler.postDelayed(check, 5000L);
        } catch (Throwable t) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Pokewalker.stop(getApplicationContext());
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(check);
        if (lock != null && lock.isHeld()) {
            lock.release();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
