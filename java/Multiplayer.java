package com.dsemu.drastic;

import java.util.Collections;
import java.net.SocketException;
import java.net.Inet4Address;
import java.io.IOException;
import java.io.FileWriter;
import java.io.FileReader;
import java.io.BufferedReader;
import android.app.Activity;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.app.Application;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.Resources;
import android.content.res.Configuration;
import android.content.Intent;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.widget.TableLayout;
import android.util.TypedValue;
import android.util.Base64;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.PorterDuff;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Enumeration;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** Local-network (LAN) multiplayer screen for the 64-bit engine. */
public final class Multiplayer implements View.OnClickListener {
    public static native int nativeStart(int mode, String name, String owner, int maximum);
    public static native int nativeAppBuild();
    public static native int nativePeerBuild();
    public static native int nativeRejectedCount();
    public static native int nativeRejectedBuild();
    public static native int nativeStop();
    public static native int nativeLeave();
    public static native void nativeNote(String text);
    /** true: aborts a join that is still waiting (nativeStart returns -4); false: re-arms it. */
    public static native void nativeCancelConnect(boolean on);

    /** Cierra la sala dejando en el log quien la cierra (linea de este archivo). */
    private static int leaveWhy(String why) {
        try {
            nativeNote("nativeLeave desde Multiplayer.java " + why + " second=" + isSecond());
        } catch (Throwable ignored) {
        }
        return nativeLeave();
    }
    public static native int nativeKick(int id);
    public static native int nativePause(int paused);
    public static native boolean nativeEnabled();
    /** true once the game has started talking to Nintendo WFC (Wiimmfi, AltWFC, Kaeru...). */
    public static native boolean nativeWfcOnline();
    /** true while the game is being kept offline because it has cheats switched on. */
    public static native boolean nativeWfcRefused();

    private static boolean wfcOnline() {
        try {
            return nativeWfcOnline();
        } catch (Throwable t) {
            return (wfc32(-1) & 1) != 0;
        }
    }
    // ---- 32 bits: el motor original no tiene esos nativos; el estado lo lleva libwfcdiag + netd ----
    private static native int nativeWfc32(int cheats);
    private static long wfc32CheckAt;
    private static long wfc32ListAt;
    private static boolean wfc32WasOnline;
    private static boolean wfc32HadFocus;

    private static int wfc32(int cheats) {
        try {
            return nativeWfc32(cheats);
        } catch (Throwable t) {
            return 0; // 64 bits, o la biblioteca aun no esta cargada
        }
    }

    /** Informa a netd si hay trucos activos y, estando en linea, apaga el interruptor de trucos. */
    private static void watchWfc32(Activity a) {
        long now = System.currentTimeMillis();
        int state = wfc32(-1);
        boolean online = (state & 1) != 0;
        boolean focus = a.hasWindowFocus();
        // al conectarse o al volver de un menu se revisa enseguida; los trucos se apagan cada medio segundo
        boolean changed = (online && !wfc32WasOnline) || (focus && !wfc32HadFocus);
        wfc32WasOnline = online;
        wfc32HadFocus = focus;
        if ((state & 4) == 0 || now - wfc32CheckAt < (changed ? 0L : 500L)) {
            return; // solo cuando el juego ya se conecto al punto de acceso
        }
        wfc32CheckAt = now;
        try {
            Class<?> jni = Class.forName("com.dsemu.drastic.DraSticJNI");
            if ((state & 1) != 0) {
                jni.getMethod("updateCheats", boolean.class).invoke(null, false);
                // El autoguardado por tiempo lo hace el motor y no pasa por saveStateApp: sin esto quedaba un
                // estado a mitad de la partida online y "Continuar" la reanudaba. Vuelve al abrir el juego.
                jni.getMethod("setAutosaveInterval", int.class).invoke(null, 0);
            }
            // repasar la lista truco por truco es lo que mas cuesta: en linea, solo cada 2 s
            if (changed || !online || now - wfc32ListAt >= 2000L) {
                wfc32ListAt = now;
                wfc32(anyCheat(jni, "getCheatCount", "getCheatEnabled")
                        || anyCheat(jni, "getCustomCheatCount", "getCustomCheatEnabled") ? 1 : 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static WifiManager.MulticastLock lan32Lock;

    /** 32 bits, modo local: sin este bloqueo algunos telefonos descartan los anuncios de sala. */
    private static void lanLock32(Context c) {
        if (lan32Lock != null || c == null) {
            return;
        }
        try {
            nativeWfc32(-1); // lanza si no esta libwfcdiag (64 bits o WFC apagado)
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiManager.MulticastLock lock = wm.createMulticastLock("drastic-lan32");
            lock.setReferenceCounted(false);
            lock.acquire();
            lan32Lock = lock;
        } catch (Throwable ignored) {
        }
    }

    private static boolean anyCheat(Class<?> jni, String count, String enabled) throws Exception {
        int n = (Integer) jni.getMethod(count).invoke(null);
        java.lang.reflect.Method on = jni.getMethod(enabled, int.class);
        for (int i = 0; i < n; i++) {
            if ((Boolean) on.invoke(null, i)) {
                return true;
            }
        }
        return false;
    }
    public static native String nativeSnapshot();
    private static native void nativeSetMac32(byte[] mac);
    public static native String nativeLocalAddress();
    public static native String nativeVpnAddress();
    /** Consejo para Wi-Fi local (no se usa en ZeroTier). */
    private static final String ANCLAJE_TIP = "Consejo: para jugar con menos retraso, usa anclaje a red (punto de acceso): "
            + "un tel\u00E9fono comparte su Wi-Fi y el otro se conecta a esa red, sin router de por medio.";

    private static final int VIA_VPN = 16; // added to the mode: use the ZeroTier/VPN interface
    public static native String nativeDiagnostic();
    public static native int nativeFrames();
    public static native void nativeSelfLink(boolean on);
    /** true: the room is only the link between the 2 instances of this phone, so custom cheats may run. */
    public static native void nativeCheatsOk(boolean on);
    public static native boolean nativeIsSelfLink();
    public static native void nativeMuteAudio(boolean on);
    /** true: the next game is started through the DS firmware (BIOS + firmware boot) with its cartridge inserted. */
    public static native void nativeFirmwareBoot(boolean on);
    /** true when the game ended because the console switched itself off. */
    public static native boolean nativePoweredOff();

    /** Carpeta fija (Android/data/.../files/firmware) donde el nucleo lee y escribe BIOS y firmware. */
    public static native void nativeSetFirmwareDir(String dir);
    /** true (once) when the core refused the firmware boot because BIOS/firmware could not be read. */
    public static native boolean nativeFirmwareFellBack();
    /** MAC the console has right now ("AA:BB:CC:DD:EE:FF"), or null when there is no game. */
    public static native String nativeConsoleMac();

    private static final int BUTTON_ID = 0x4d500001;
    private static final int MODE_HOST = 1;
    private static final int MODE_JOIN = 2;
    private static final int MAX_PLAYERS = 8;
    private static final int DISCOVERY_PORT = 17063;
    private static final long SCAN_MILLIS = 12000L;
    private static Button lastButton;
    private static volatile boolean announcing;

    private final Activity activity;

    private Multiplayer(Activity activity) {
        this.activity = activity;
    }

    /** Opens the multiplayer menu (used by Settings > Multijugador/wifi). */
    public static void open(Activity a) {
        hookCrashLog(a);
        try {
            new Multiplayer(a).onClick(null);
        } catch (Throwable ignored) {
        }
    }

    /** Adds the "Multijugador" button on top of the given activity (safe to call repeatedly). */
    public static void attach(final Activity a) {
        hookCrashLog(a);
        try {
            if (a == null || a.isFinishing() || a.findViewById(BUTTON_ID) != null) {
                return;
            }
            float d = a.getResources().getDisplayMetrics().density;
            Button b = new Button(a);
            b.setId(BUTTON_ID);
            b.setText(tr("Multijugador"));
            b.setTextSize(12f);
            b.setAlpha(0.9f);
            b.setOnClickListener(new Multiplayer(a));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.RIGHT);
            lp.topMargin = (int) (56 * d);
            lp.rightMargin = (int) (8 * d);
            a.addContentView(b, lp);
            lastButton = b;
            refreshLabel();
        } catch (Throwable ignored) {
        }
    }

    private static void refreshLabel() {
        try {
            Button b = lastButton;
            if (b != null) {
                b.setText(nativeEnabled() ? tr("Multijugador \u25CF") : tr("Multijugador"));
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onClick(View v) {
        if (!engineAvailable()) {
            wfcSync32(activity);
        }
        menu();
    }

    // ---- 32 bits: el motor original no aplica los DNS elegidos; lo hace la app, igual que firmware.c en 64 bits ----
    private static synchronized byte[] wfcSync32(Context c) {
        if (engineAvailable()) {
            return null;
        }
        try {
            byte[] dns = readSysBytes(c, WFC_DNS_FILE, 24);
            byte[] empty = readSysBytes(c, WFC_EMPTY_FILE, 3);
            if (dns == null) {
                dns = new byte[24];
            }
            if (empty == null) {
                empty = new byte[3];
            }
            // netd usa el primer DNS elegido; va en la carpeta propia de la app (la unica que siempre se puede escribir)
            try {
                File cfg = new File(c.getExternalFilesDir(null), "wfc_dns.txt");
                String ip = null;
                for (int i = 0; i < 3 && ip == null; i++) {
                    if (slotSet(dns, i)) {
                        ip = ipText(dns, i * 8);
                    }
                }
                if (ip == null) {
                    cfg.delete();
                } else {
                    cfg.getParentFile().mkdirs();
                    FileOutputStream out = new FileOutputStream(cfg);
                    out.write(("wfc_dns=" + ip + "\n").getBytes("UTF-8"));
                    out.close();
                }
            } catch (Throwable ignored) {
                // si falla, el firmware se actualiza igual
            }
            byte[] fw = readSysBytes(c, Fw32.gameFw(), GAME_FW_SIZE);
            if (fw == null) {
                return null; // el juego aun no ha creado su firmware
            }
            byte[] before = fw.clone();
            renameForeignAp(fw);
            byte[] wipe = readSysBytes(c, WFC_WIPE_FILE, 8);
            byte[] done = readSysBytes(c, "nds_wfc_wipe.done", 4);
            boolean wiping = wipe != null && (done == null
                    || !java.util.Arrays.equals(done, java.util.Arrays.copyOf(wipe, 4)));
            for (int i = 0; wiping && i < 3; i++) {
                int o = 0x3FA00 + i * 0x100;
                if ((wipe[4] & (1 << i)) != 0 && gameSlotSet(fw, i)) {
                    java.util.Arrays.fill(fw, o + 0xC8, o + 0xD0, (byte) 0);
                    slotCrc(fw, o);
                }
            }
            byte[] first = new byte[0x100];
            int src = -1;
            for (int i = 0; i < 3 && src < 0; i++) {
                if (gameSlotSet(fw, i)) {
                    src = i;
                }
            }
            if (src >= 0) {
                System.arraycopy(fw, 0x3FA00 + src * 0x100, first, 0, 0x100);
            } else {
                System.arraycopy("Drastic".getBytes("UTF-8"), 0, first, 0x40, 7);
                slotCrc(first, 0);
            }
            for (int i = 0; i < 3; i++) {
                int o = 0x3FA00 + i * 0x100;
                if (empty[i] != 0) {
                    if (!gameSlotSet(fw, i)) {
                        System.arraycopy(first, 0, fw, o, 0x100);
                    }
                    java.util.Arrays.fill(fw, o + 0x80, o + 0xD4, (byte) 0);
                    fw[o + 0xE6] = 0;
                    java.util.Arrays.fill(fw, o + 0x40, o + 0x60, (byte) 0);
                    System.arraycopy("Drastic".getBytes("UTF-8"), 0, fw, o + 0x40, 7);
                    slotCrc(fw, o);
                } else if (slotSet(dns, i)) {
                    if (!gameSlotSet(fw, i)) {
                        byte[] id = java.util.Arrays.copyOfRange(fw, o + 0xF0, o + 0xFE);
                        boolean hasId = false;
                        for (byte b : id) {
                            hasId |= b != 0 && b != (byte) 0xFF;
                        }
                        System.arraycopy(first, 0, fw, o, 0x100);
                        if (src < 0 && hasId) {
                            System.arraycopy(id, 0, fw, o + 0xF0, id.length);
                        }
                        if (fw[o + 0xE8] != 0) {
                            fw[o + 0xE8] = 8;
                        }
                    }
                    System.arraycopy(dns, i * 8, fw, o + 0xC8, 8);
                    slotCrc(fw, o);
                }
            }
            if (!java.util.Arrays.equals(before, fw)) {
                if (readSysBytes(c, "nds_firmware_modified.bak", GAME_FW_SIZE) == null
                        && !writeSysBytes(c, "nds_firmware_modified.bak", before)) {
                    return null; // sin copia de seguridad no se toca el firmware
                }
                if (!writeSysBytes(c, Fw32.gameFw(), fw)) {
                    return null;
                }
            }
            if (wiping) {
                writeSysBytes(c, "nds_wfc_wipe.done", java.util.Arrays.copyOf(wipe, 4));
            }
            return fw;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---- 32 bits: el motor ya tiene el firmware en memoria; se le cambian las conexiones al abrir, al reiniciar
    //      y una vez si el juego las borra (igual que firmware.c en 64 bits) ----
    private static native int nativeFwPatch32(byte[] firmware);
    private static volatile boolean fwPending = true;
    private static volatile boolean fwRestored;
    private static volatile int fwTries;
    private static volatile int fwGen;          // sube con cada apertura o reinicio
    private static volatile boolean fwBusy;     // hay una revision en curso en otro hilo
    private static long fwCheckAt;

    private static void fwApply32(Context c) {
        int gen = fwGen;
        byte[] fw = wfcSync32(c);
        // maximo 5 busquedas por apertura o reinicio, para no frenar el juego si no se encuentra
        if (fw != null && (nativeFwPatch32(fw) > 0 || ++fwTries >= 5) && gen == fwGen) {
            fwPending = false;
        }
    }

    private static void fwWatch32(final Context c) {
        long now = System.currentTimeMillis();
        if (engineAvailable() || now - fwCheckAt < 2000L || fwBusy || (!fwPending && fwRestored)) {
            return;
        }
        fwCheckAt = now;
        fwBusy = true;
        // lee y escribe archivos: fuera del hilo que recibe los toques
        new Thread(new Runnable() {
            public void run() {
                try {
                    fwCheck32(c);
                } finally {
                    fwBusy = false;
                }
            }
        }, "DraSticFirmware").start();
    }

    private static void fwCheck32(Context c) {
        try {
            if (fwPending) {
                fwApply32(c);
                return;
            }
            byte[] dns = readSysBytes(c, WFC_DNS_FILE, 24);
            byte[] fw = fwRestored || dns == null ? null : readSysBytes(c, GAME_FW_MODIFIED, GAME_FW_SIZE);
            for (int i = 0; fw != null && i < 3; i++) {
                if (slotSet(dns, i) && !gameSlotSet(fw, i)) {
                    fwRestored = true;
                    fwPending = true;
                    fwTries = 0;
                    fwApply32(c);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static native void nativeGameStarted32();
    private static native void nativeGameStopped32();

    /** 32 bits (apply_patches32.py): como en 64 bits, con una sala activa o WFC en linea la partida no se pausa. */
    public static void pause32(int paused) {
        if (paused != 0 && (wfcOnline() || (roomsAvailable() && nativeEnabled()))) {
            return;
        }
        try {
            Class.forName("com.dsemu.drastic.DraSticJNI").getMethod("pauseSystem", int.class).invoke(null, paused);
        } catch (Throwable ignored) {
        }
    }

    public static void quit32() {
        try {
            Class.forName("com.dsemu.drastic.DraSticJNI").getMethod("quitSystem").invoke(null);
        } catch (Throwable ignored) {
        }
        try {
            nativeGameStopped32();
        } catch (Throwable ignored) {
        }
    }

    /** "Cargar nuevo juego" en 32 bits (GameMenu llama a insertGame, no a startGame; lo engancha
     *  apply_patches32.py). Sin este aviso el servicio wifi seguia usando la memoria del juego anterior. */
    public static boolean insertGame32(String path, int a, boolean b, long c) {
        try {
            nativeGameStarted32();                 // descartar el servicio y la memoria del juego anterior
        } catch (Throwable ignored) {
        }
        boolean ok = false;
        try {
            ok = (Boolean) Class.forName("com.dsemu.drastic.DraSticJNI")
                    .getMethod("insertGame", String.class, int.class, boolean.class, long.class)
                    .invoke(null, path, a, b, c);
        } catch (Throwable ignored) {
        }
        try {
            cheatGame32 = gameBaseName(path);
            cheatReady32 = System.currentTimeMillis() + 5000L;
            nativeGameStarted32();                 // otra vez: la memoria nueva ya esta creada
        } catch (Throwable ignored) {
        }
        return ok;
    }

    /** "Reiniciar juego" en 32 bits (lo engancha apply_patches32.py). */
    public static void reset32() {
        fwGen++;
        fwPending = true;
        fwRestored = false;
        fwTries = 0;
        fwCheckAt = 0L;
        try {
            Context c = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            fwApply32(c);
        } catch (Throwable ignored) {
        }
        try {
            Class.forName("com.dsemu.drastic.DraSticJNI").getMethod("resetDS").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    /** CRC16 de un bloque de conexion Wi-Fi (bytes 0..0xFD, guardado en 0xFE). */
    /** Firmware hecho con melonDS: la conexion se llama "melonAP" y el punto de acceso de la app es "Drastic"
     *  (igual que firmware_rename_foreign_ap en 64 bits). */
    private static void renameForeignAp(byte[] fw) {
        byte[] from = java.util.Arrays.copyOf(new byte[] { 'm', 'e', 'l', 'o', 'n', 'A', 'P' }, 32);
        byte[] to = java.util.Arrays.copyOf(new byte[] { 'D', 'r', 'a', 's', 't', 'i', 'c' }, 32);
        for (int i = 0; i < 3; i++) {
            int o = 0x3FA00 + i * 0x100;
            if (java.util.Arrays.equals(java.util.Arrays.copyOfRange(fw, o + 0x40, o + 0x60), from)) {
                System.arraycopy(to, 0, fw, o + 0x40, 32);
                slotCrc(fw, o);
            }
        }
    }

    private static void slotCrc(byte[] d, int o) {
        int crc = 0;
        for (int i = 0; i < 0xFE; i++) {
            crc ^= d[o + i] & 255;
            for (int k = 0; k < 8; k++) {
                crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xA001 : crc >>> 1;
            }
        }
        d[o + 0xFE] = (byte) crc;
        d[o + 0xFF] = (byte) (crc >>> 8);
    }

    // ======================= estilo (sigue el modo claro/oscuro de la app) =======================

    private static boolean dark(Context c) {
        try {
            return (Boolean) Class.forName("com.dsemu.drastic.ThemedActivity")
                    .getMethod("isDark", Context.class).invoke(null, c);
        } catch (Throwable t) {
            return (c.getResources().getConfiguration().uiMode & 0x30) == 0x20;
        }
    }

    /** Lo llama DraSticActivity al terminar de dibujar la pantalla del logo (apply_patches.py). */
    public static void mainReady(final Activity a) {
        fixMainBackground(a);
        try {
            View decor = a.getWindow().getDecorView();
            Runnable again = new Runnable() {
                public void run() {
                    fixMainBackground(a);
                }
            };
            decor.post(again);
            decor.postDelayed(again, 500L); // la app puede volver a acomodar la pantalla despues
        } catch (Throwable ignored) {
        }
    }

    /** Pantalla principal: pone el fondo del tema de la app (a veces quedaba el oscuro en modo claro). */
    private static void fixMainBackground(Activity a) {
        try {
            if (!a.getClass().getSimpleName().startsWith("DraSticActivity")) {
                return;
            }
            java.lang.reflect.Field custom = a.getClass().getDeclaredField("A"); // fondo propio del usuario
            custom.setAccessible(true);
            java.lang.reflect.Field tv = a.getClass().getDeclaredField("w");
            tv.setAccessible(true);
            java.lang.reflect.Field root = a.getClass().getDeclaredField("j");
            root.setAccessible(true);
            View main = (View) root.get(a);
            if (main == null || custom.get(a) != null || tv.getBoolean(a)) {
                return;
            }
            android.content.res.Configuration cfg =
                    new android.content.res.Configuration(a.getResources().getConfiguration());
            cfg.uiMode = (cfg.uiMode & ~0x30) | (dark(a) ? 0x20 : 0x10);
            android.content.res.Resources res = a.createConfigurationContext(cfg).getResources();
            int id = res.getIdentifier(cfg.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                    ? "menubg_port" : "menubg", "drawable", a.getPackageName());
            if (id != 0) {
                main.setBackground(res.getDrawable(id, null));
            }
        } catch (Throwable ignored) {
        }
    }

    private static int surface(Context c) { return dark(c) ? 0xFF1A1E29 : 0xFFFFFFFF; }
    private static int card(Context c) { return dark(c) ? 0xFF252A3A : 0xFFF0F2FA; }
    static int ink(Context c) { return dark(c) ? 0xFFEEF0F7 : 0xFF1B2233; }
    private static int muted(Context c) { return dark(c) ? 0xFFA3AABD : 0xFF5E667A; }
    private static int accent(Context c) { return dark(c) ? 0xFF7C9CFF : 0xFF4F6BED; }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable round(Context c, int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radius));
        return g;
    }

    static AlertDialog.Builder builder(Context c) {
        return new AlertDialog.Builder(c, dark(c) ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert);
    }

    static AlertDialog styled(AlertDialog d) {
        d.show();
        try {
            Context c = d.getContext();
            d.getWindow().setBackgroundDrawable(new InsetDrawable(round(c, surface(c), 24), dp(c, 16)));
            for (int id : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                    AlertDialog.BUTTON_NEUTRAL }) {
                if (d.getButton(id) != null) {
                    d.getButton(id).setTextColor(accent(c));
                }
            }
        } catch (Throwable ignored) {
        }
        return d;
    }

    private static TextView label(Context c, String text, int sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return t;
    }

    private void row(LinearLayout box, final AlertDialog[] d, String title, String sub, int color,
            final Runnable action) {
        row(box, d, title, sub, color, action, null);
    }

    /** Same row, with an optional blue status line inside the same card (e.g. "Sala activa"). */
    private void row(LinearLayout box, final AlertDialog[] d, String title, String sub, int color,
            final Runnable action, String badge) {
        LinearLayout r = new LinearLayout(activity);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
        r.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(0x337C9CFF),
                round(activity, card(activity), 16), null));
        r.addView(label(activity, title, 16, color, true));
        r.addView(label(activity, sub, 13, muted(activity), false));
        if (badge != null && badge.length() > 0) {
            TextView bt = label(activity, badge, 14, accent(activity), true);
            bt.setPadding(0, dp(activity, 6), 0, 0);
            r.addView(bt);
        }
        r.setClickable(true);
        r.setFocusable(true);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d[0].dismiss();
                action.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(activity, 8);
        box.addView(r, lp);
    }

    /** A menu row that cannot be used right now: dimmed, not clickable, with the reason as subtitle. */
    private void rowOff(LinearLayout box, String title, String reason) {
        LinearLayout r = new LinearLayout(activity);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
        r.setBackgroundDrawable(round(activity, card(activity), 16));
        r.addView(label(activity, title, 16, ink(activity), true));
        r.addView(label(activity, reason, 13, muted(activity), false));
        r.setEnabled(false);
        r.setClickable(false);
        r.setAlpha(0.45f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(activity, 8);
        box.addView(r, lp);
    }

    // ---- boton "Atras": cada pantalla abierta desde un submenu vuelve a el ----
    private Runnable backTo;

    private void goBack() {
        Runnable b = backTo;
        if (b != null) {
            b.run();
        }
    }

    /** Adds the "Atras" button (neutral) when the dialog was opened from a submenu. */
    private AlertDialog.Builder withBack(AlertDialog.Builder b) {
        if (backTo != null) {
            b.setNeutralButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) { goBack(); }
            });
            b.setOnCancelListener(new DialogInterface.OnCancelListener() {
                public void onCancel(DialogInterface dialog) { goBack(); }
            });
        }
        return b;
    }

    /** The device back button / gesture (which cancels the dialog) runs this instead of just closing. */
    private AlertDialog.Builder backOnCancel(AlertDialog.Builder b, final Runnable back) {
        b.setOnCancelListener(new DialogInterface.OnCancelListener() {
            public void onCancel(DialogInterface dialog) { back.run(); }
        });
        return b;
    }

    private final Runnable toMenu = new Runnable() {
        public void run() { menu(); }
    };
    private final Runnable toDns = new Runnable() {
        public void run() { wfcDnsDialog(); }
    };
    private final Runnable toGameDns = new Runnable() {
        public void run() { wfcGameDnsDialog(); }
    };

    private void messageBack(String title, String text) {
        try {
            styled(withBack(builder(activity).setTitle(title).setMessage(text))
                    .setPositiveButton("OK", null).create());
        } catch (Throwable ignored) {
        }
    }

    private final Runnable toLocal = new Runnable() {
        public void run() { menuLocal(); }
    };
    private final Runnable toInternet = new Runnable() {
        public void run() { menuInternet(); }
    };

    /** A row of a submenu: remembers which submenu to come back to. */
    private void rowIn(LinearLayout box, AlertDialog[] d, String title, String sub, int color,
            final Runnable back, final Runnable action) {
        row(box, d, title, sub, color, new Runnable() {
            public void run() {
                backTo = back;
                action.run();
            }
        });
    }

    private void menu() {
        backTo = null;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 4));
        box.addView(label(activity, tr("Multijugador"), 22, ink(activity), true));
        box.addView(label(activity, tr("Elige c\u00F3mo quieres jugar"), 14, muted(activity), false));
        final AlertDialog[] d = new AlertDialog[1];
        int c = ink(activity);
        if (roomsAvailable()) {
            row(box, d, tr("Local"), tr("Crear sala, buscar salas, IP, ZeroTier y estado"), c, new Runnable() {
                public void run() { menuLocal(); }
            }, roomStatusText());
        }
        row(box, d, tr("Multijugador por Internet"), tr("Conexi\u00F3n WFC, DNS y prueba"), c, new Runnable() {
            public void run() { menuInternet(); }
        });
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        d[0] = styled(builder(activity).setView(scroll).setNegativeButton(tr("Cerrar"), null).create());
    }

    /** Submenu "Local": same Wi-Fi network. */
    /** "Sala activa..." line shown in the Multijugador menu and in Local; null when there is no room. */
    private String roomStatusText() {
        if (!roomsAvailable() || !nativeEnabled()) {
            return null;
        }
        int shown = playerCount();
        String where = !bothActive(activity) ? ""
                : (shown <= 2 ? tr(" (mismo dispositivo)") : tr(" (2 de ellos en este dispositivo)"));
        int others = Math.max(0, shown - 1);
        return others == 0 ? tr("\u25CF Sala activa, esperando jugadores")
                : tr("\u25CF Sala activa, ") + others + tr(" conectado(s)") + where;
    }

    private void menuLocal() {
        backTo = null;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 4));
        box.addView(label(activity, tr("Local"), 22, ink(activity), true));
        box.addView(label(activity, tr("Juega en la misma red Wi-Fi"), 14, muted(activity), false));
        box.addView(label(activity, tr("Versi\u00F3n de la app: ") + appBuild() + tr(" (los dos jugadores deben tener la misma)"),
                13, muted(activity), false));
        final AlertDialog[] d = new AlertDialog[1];
        int c = ink(activity);
        final boolean both = bothActive(activity);
        final boolean on = nativeEnabled();
        if (on) {
            // estado de la sala: tarjeta azul arriba de "Crear sala", en el mismo bloque que las demas filas
            LinearLayout st = new LinearLayout(activity);
            st.setOrientation(LinearLayout.VERTICAL);
            st.setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12));
            st.setBackgroundDrawable(round(activity, card(activity), 16));
            st.addView(label(activity, roomStatusText(), 16, accent(activity), true));
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
            stLp.topMargin = dp(activity, 8);
            box.addView(st, stLp);
        }
        if (both) {
            rowOff(box, tr("Crear sala"), tr("No disponible con las 2 instancias activas"));
        } else {
            rowIn(box, d, tr("Crear sala"), tr("T\u00FA eres el anfitri\u00F3n"), c, toLocal, new Runnable() {
                public void run() { host(); }
            });
        }
        if (both) {
            rowOff(box, tr("Buscar salas"), tr("No disponible con las 2 instancias activas"));
        } else {
            rowIn(box, d, tr("Buscar salas"), tr("Encuentra una sala y \u00FAnete"), c, toLocal, new Runnable() {
                public void run() { scan(); }
            });
        }
        if (both) {
            rowOff(box, tr("Unirme con IP"), tr("No disponible con las 2 instancias activas"));
        } else {
            rowIn(box, d, tr("Unirme con IP"), tr("Escribe la direcci\u00F3n del anfitri\u00F3n"), c, toLocal, new Runnable() {
                public void run() { join(); }
            });
        }
        if (both) {
            rowOff(box, tr("Jugar por ZeroTier"), tr("No disponible con las 2 instancias activas"));
        } else {
            rowIn(box, d, tr("Jugar por ZeroTier"), tr("Con jugadores de tu red ZeroTier"), c, toLocal, new Runnable() {
                public void run() { zeroTier(); }
            });
        }
        if (!is32()) {
            if (nativeEnabled() || bothActive(activity)) {
                rowIn(box, d, tr("Infrarrojo con otro teléfono"), tr("Wi-Fi local o ZeroTier (experimental)"), c, toLocal,
                        new Runnable() {
                    public void run() { irPeer(); }
                });
            } else {
                rowOff(box, tr("Infrarrojo con otro teléfono"), tr("Primero entra a una sala o usa las 2 instancias"));
            }
        }
        final boolean noticeOff = roomNoticeHidden(activity);
        row(box, d, noticeOff ? tr("Avisos de Salas Cercanas: NO") : tr("Avisos de Salas Cercanas: S\u00CD"),
                tr("Avisa cuando alguien crea una sala en tu red"), c, new Runnable() {
            public void run() {
                setRoomNoticeHidden(activity, !noticeOff);
                Toast.makeText(activity, noticeOff ? tr("Avisos de Salas Cercanas: S\u00CD")
                        : tr("Avisos de Salas Cercanas: NO"), Toast.LENGTH_SHORT).show();
                menuLocal();
            }
        });
        rowIn(box, d, tr("Estado"), tr("Jugadores, tu IP y diagn\u00F3stico"), c, toLocal, new Runnable() {
            public void run() { status(); }
        });
        if (on && roomMode() == MODE_HOST && !wfcOnline() && !(bothActive(activity) && playerCount() <= 2)) {
            row(box, d, hostCheatsOn ? tr("Trucos en la sala: PERMITIDOS") : tr("Trucos en la sala: bloqueados"),
                    tr("Solo Wi-Fi local, para todos los jugadores"), c, new Runnable() {
                public void run() { toggleRoomCheats(); }
            });
        }
        if (on) {
            if (both) {
                // with the 2 instances linked, stopping would break the link between them
                rowOff(box, tr("Detener multijugador"), tr("No disponible con las 2 instancias activas"));
            } else {
                row(box, d, tr("Detener multijugador"), tr("Sales de la sala actual"),
                        dark(activity) ? 0xFFFF8A80 : 0xFFC62828, new Runnable() {
                    public void run() { stop(); }
                });
            }
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        d[0] = styled(backOnCancel(builder(activity).setView(scroll), toMenu)
                .setNegativeButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) { menu(); }
                })
                .setNeutralButton(tr("Cerrar"), null).create());
    }

    /** Submenu "Multijugador por Internet": WFC connection. */
    private void menuInternet() {
        backTo = null;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 4));
        box.addView(label(activity, tr("Multijugador por Internet"), 22, ink(activity), true));
        box.addView(label(activity, tr("Juega online con servidores WFC"), 14, muted(activity), false));
        final AlertDialog[] d = new AlertDialog[1];
        int c = ink(activity);
        rowIn(box, d, wfcTestOn() ? tr("Conexi\u00F3n WFC: Activado") : tr("Conexi\u00F3n WFC: Desactivado"),
                tr("Juega online: Wiimmfi, AltWFC, Kaeru"), c, toInternet, new Runnable() {
            public void run() { wfcDialog(); }
        });
        rowIn(box, d, tr("Personalizar DNS"), wfcTestOn() ? tr("Elige servidores, personalizados o ninguno")
                : tr("\u26A0 WFC desactivado, no tendr\u00E1s conexi\u00F3n"), c, toInternet, new Runnable() {
            public void run() { wfcDnsDialog(); }
        });
        rowIn(box, d, tr("Probar DNS WFC"), tr("Comprueba si el DNS responde ahora mismo"), c, toInternet, new Runnable() {
            public void run() { wfcTest(); }
        });
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        d[0] = styled(backOnCancel(builder(activity).setView(scroll), toMenu)
                .setNegativeButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) { menu(); }
                })
                .setNeutralButton(tr("Cerrar"), null).create());
    }

    // ======================= firmware del DS (menu del sistema / Descarga DS), solo para pruebas =======================

    private static final int FIRMWARE_BUTTON_ID = 0x4d500004;
    private static final int FIRMWARE_PICK = 0x4d46;
    private static final int FIRMWARE_MENU_ID = 0x4d460001;
    private static final String[] FW_FILES = { "nds_bios_arm7.bin", "nds_bios_arm9.bin", "nds_firmware.bin" };
    private static final long[] FW_SIZES = { 16384L, 4096L, 262144L };
    private static final String[][] FW_ALIASES = {
            { "nds_bios_arm7.bin", "bios7.bin", "biosnds7.bin", "biosnds7.rom", "bios7.rom" },
            { "nds_bios_arm9.bin", "bios9.bin", "biosnds9.bin", "biosnds9.rom", "bios9.rom" },
            { "nds_firmware.bin", "firmware.bin", "firmware.rom", "nds_firmware.rom" } };

    private static final String FW_NOTICE =
            "Los BIOS y el firmware se guardan en una carpeta propia de la app: "
            + "Android/data/com.dsemu.drastic/files/firmware/\n"
            + "Al elegir una carpeta se COPIAN ah\u00ED (tus archivos originales no se tocan), as\u00ED no se pierden ni se "
            + "desajustan si mueves la carpeta de datos de DraStic. Puedes borrarlos cuando quieras con \"Quitar BIOS\".";

    /** Files the core keeps in the fixed folder: the three the user provides and the DS-menu copy it creates. */
    private static final String[] FW_BOOT_FILES = { "nds_firmware_boot.bin", "nds_firmware_boot.sync" };

    /** Android/data/<app>/files/firmware, created when missing; null if the app has no external files folder. */
    private static File fwDir(Context c) {
        try {
            File base = c.getExternalFilesDir(null);
            if (base == null) {
                return null;
            }
            File d = new File(base, "firmware");
            if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) {
                return null;
            }
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Tells the core where the fixed folder is (before any game or dialog uses BIOS / firmware). */
    private static void applyFirmwareDir(Context c) {
        try {
            File d = fwDir(c);
            nativeSetFirmwareDir(d != null ? d.getAbsolutePath() : null);
        } catch (Throwable ignored) {
        }
    }

    private static long fwFileSize(Context c, String name) {
        File d = fwDir(c);
        if (d == null) {
            return -1L;
        }
        File f = new File(d, name);
        return f.isFile() ? f.length() : -1L;
    }

    /** True when the three files exist, complete, in the old "system" folder of the DraStic data (before the fixed folder). */
    private static boolean legacyComplete(Context c) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return false;
        }
        for (int i = 0; i < FW_FILES.length; i++) {
            if (fwSize(sys, c, FW_FILES[i]) != FW_SIZES[i]) {
                return false;
            }
        }
        return true;
    }

    private static void deleteQuiet(File f) {
        try {
            if (f != null && f.exists()) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Copies one file of the old "system" folder to the fixed one (through a temp file). */
    private static boolean copyLegacyFile(Context c, Object sys, File fixed, String name) {
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        File tmp = new File(fixed, name + ".tmp");
        try {
            Object f = fsCall(sys, "u", name);
            if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                return false;
            }
            in = (java.io.InputStream) fsCall(f, "h", c);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            out.close();
            out = null;
            File dst = new File(fixed, name);
            deleteQuiet(dst);
            return tmp.renameTo(dst);
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
            deleteQuiet(tmp);
        }
    }

    /** Copies BIOS + firmware (and the DS-menu copy) from the old "system" folder to the fixed one. */
    private static String copyLegacyToFixed(Context c) {
        File fixed = fwDir(c);
        Object sys = fsSystemDir();
        if (fixed == null || sys == null) {
            return tr("No encuentro la carpeta de destino o la carpeta del sistema de DraStic. No se copi\u00F3 nada.");
        }
        applyFirmwareDir(c);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < FW_FILES.length; i++) {
            boolean ok = copyLegacyFile(c, sys, fixed, FW_FILES[i]) && fwFileSize(c, FW_FILES[i]) == FW_SIZES[i];
            sb.append(ok ? "\u2714 " : "\u2718 ").append(FW_FILES[i]).append(ok ? " copiado" : tr(" no se pudo copiar")).append('\n');
            if (!ok) {
                deleteQuiet(new File(fixed, FW_FILES[i]));
            }
        }
        for (int i = 0; i < FW_BOOT_FILES.length; i++) {
            copyLegacyFile(c, sys, fixed, FW_BOOT_FILES[i]);
        }
        logFirmwareFiles(c);
        return sb.toString() + tr("\nQuedaron en Android/data/com.dsemu.drastic/files/firmware/");
    }

    // ---- aviso unico para copiar solos los BIOS / firmware que ya estaban en "system" ----

    private static final String FW_AUTO_KEY = "auto_asked";

    /** True once: files complete in "system", none in the fixed folder, and the person was never asked. */
    /** 32 bits: el motor original no arranca desde el firmware; sus opciones quedan a la vista pero apagadas. */
    private static void firmwareNotYet(Context c) {
        Toast.makeText(c, tr("No disponible por el momento"), Toast.LENGTH_LONG).show();
    }

    private static boolean autoCopyDue(Context c) {
        if (is32()) {
            return false;
        }
        try {
            if (c.getSharedPreferences("mp_fw", Context.MODE_PRIVATE).getBoolean(FW_AUTO_KEY, false)) {
                return false;
            }
            if (fwDir(c) == null) {
                return false;
            }
            for (int i = 0; i < FW_FILES.length; i++) {
                if (fwFileSize(c, FW_FILES[i]) >= 0) {
                    return false; // ya hay algo en la carpeta fija: la persona ya eligio o copio
                }
            }
            return legacyComplete(c);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markAutoAsked(Context c) {
        try {
            c.getSharedPreferences("mp_fw", Context.MODE_PRIVATE).edit().putBoolean(FW_AUTO_KEY, true).commit();
        } catch (Throwable ignored) {
        }
    }

    /** Asks (only once) to copy the BIOS / firmware of "system" to the fixed folder; "after" runs when it is answered. */
    private static void autoCopyPrompt(final Activity a, final Runnable after) {
        try {
            markAutoAsked(a); // se pregunta una sola vez; si dice "Ahora no" queda el boton manual
            styled(builder(a).setTitle(tr("Copiar BIOS y firmware"))
                    .setMessage(tr("Se copiar\u00E1n tus BIOS y firmware a Android/data/com.dsemu.drastic/files/firmware/ "
                            + "para que no se pierdan ni se desajusten si mueves la carpeta de datos de DraStic.\n\n"
                            + "Tus archivos no se borran. Puedes quitar las copias cuando quieras con \"Quitar BIOS\" "
                            + "(en Firmware y BIOS)."))
                    .setPositiveButton(tr("Copiar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            Toast.makeText(a, tr("Copiando BIOS y firmware..."), Toast.LENGTH_SHORT).show();
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    final String report = copyLegacyToFixed(a);
                                    ui.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (firmwareReady(a)) {
                                                Toast.makeText(a, tr("BIOS y firmware copiados"), Toast.LENGTH_LONG).show();
                                            } else {
                                                info(a, tr("Firmware del DS"), report);
                                            }
                                            if (after != null) {
                                                after.run();
                                            }
                                        }
                                    });
                                }
                            }, "fw-autocopy").start();
                        }
                    })
                    .setNegativeButton(tr("Ahora no"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (after != null) {
                                after.run();
                            }
                        }
                    }).create());
        } catch (Throwable t) {
            if (after != null) {
                after.run();
            }
        }
    }

    private static String crcHex(java.io.InputStream in) throws java.io.IOException {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            crc.update(buf, 0, n);
        }
        return String.format(java.util.Locale.ROOT, "%08x", crc.getValue());
    }

    /** One line per file in the native log: where it is, its size and CRC32 (to compare a moved folder with a good one). */
    private static void logFirmwareFiles(Context c) {
        try {
            File d = fwDir(c);
            nativeNote("firmware: carpeta fija=" + (d != null ? d.getAbsolutePath() : "(no disponible)"));
            for (int i = 0; i < FW_FILES.length; i++) {
                String line = "firmware: " + FW_FILES[i] + " fija=";
                File f = d != null ? new File(d, FW_FILES[i]) : null;
                if (f != null && f.isFile()) {
                    java.io.InputStream in = new FileInputStream(f);
                    try {
                        line += f.length() + " bytes crc=" + crcHex(in);
                    } finally {
                        in.close();
                    }
                } else {
                    line += "falta";
                }
                Object sys = fsSystemDir();
                line += " | system=";
                try {
                    Object sf = sys == null ? null : fsCall(sys, "u", FW_FILES[i]);
                    if (sf != null && ((Boolean) fsCall(sf, "c", c)).booleanValue()) {
                        java.io.InputStream in = (java.io.InputStream) fsCall(sf, "h", c);
                        try {
                            long total = 0;
                            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                crc.update(buf, 0, n);
                                total += n;
                            }
                            line += total + " bytes crc=" + String.format(java.util.Locale.ROOT, "%08x", crc.getValue());
                        } finally {
                            in.close();
                        }
                    } else {
                        line += "falta";
                    }
                } catch (Throwable t) {
                    line += tr("no se pudo leer");
                }
                nativeNote(line);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * "Arrancar juego desde firmware" (menu of 3 dots in "Nueva partida"). Lives in this process only: closing a game
     * restarts the process, so it goes back to NO by itself.
     */
    private static volatile boolean firmwareGame;
    private static boolean firmwareLoaded;

    private static String fwPrefKey() {
        return isSecond() ? "use_2" : "use_1";
    }

    private static void loadFirmwareFlag() {
        if (firmwareLoaded) {
            return;
        }
        firmwareLoaded = true;
        try {
            Context c = appRef != null ? appRef : current;
            if (c != null) {
                firmwareGame = fwPrefs(c).getBoolean(fwPrefKey(), false);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setFirmwareFlag(Context c, boolean on) {
        sync32(c, on);
        firmwareLoaded = true;
        firmwareGame = on;
        try {
            fwPrefs(c).edit().putBoolean(fwPrefKey(), on).commit();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Called by DraSticEmuActivity right before DraSticJNI.startGame (patched). Tells the engine whether this game
     * must boot through the DS firmware (BIOS + firmware, cartridge inserted) and returns the path unchanged.
     */
    public static String firmwarePath(String path) {
        noteGame(path);

        try {
            // La MAC se decide ANTES de abrir el juego (el core la lee al montar el firmware); luego queda bloqueada
            if (isSecond()) {
                ensureMac2(appRef != null ? appRef : current);
            } else {
                ensureMac(appRef != null ? appRef : current);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (is32()) {
                cheatGame32 = gameBaseName(path);
                cheatReady32 = System.currentTimeMillis() + 5000L;
                Context mc = appRef != null ? appRef : current;
                byte[] mac = mc == null ? null : (isSecond() ? mac2Now(mc) : mac1Base(mc));
                try {
                    nativeSetMac32(macUsable(mac) ? mac : null);
                } catch (Throwable ignored) {
                }
                refresh32(mc);
                Fw32.prepare();
                nativeGameStarted32();
            }
        } catch (Throwable ignored) {
        }
        gameStarted = true;
        if (!isSecond()) {
            rememberFirstGame(appRef != null ? appRef : current, path);
        }
        try {
            Context fc = appRef != null ? appRef : current;
            if (fc != null) {
                applyFirmwareDir(fc);
                logFirmwareFiles(fc);
            }
        } catch (Throwable ignored) {
        }
        try {
            loadFirmwareFlag();
            if (firmwareGame) {
                // La carpeta de DraStic pudo moverse o borrarse: sin los archivos el motor arrancaba con un firmware
                // en blanco y el juego saltaba a una direccion invalida. Se arranca normal y se avisa.
                final Context c = appRef != null ? appRef : current;
                if (c != null && !firmwareReady(c)) {
                    setFirmwareFlag(c, false);
                    final String status = firmwareStatus(c);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            firmwareMissingDialog(status);
                        }
                    });
                }
            }
            nativeFirmwareBoot(firmwareGame);
            if (firmwareGame) {
                watchFirmwareFallback(0);
            }
            final Context pc = appRef != null ? appRef : current;
            if (pc != null) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        if (autoCopyDue(pc)) {
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    Activity a = current;
                                    if (a != null && autoCopyDue(a)) {
                                        autoCopyPrompt(a, null);
                                    }
                                }
                            }, 4000L);
                        }
                    }
                }, "fw-autocheck").start();
            }
        } catch (Throwable ignored) {
        }
        return path;
    }

    /** The core checks the files itself when the game starts; if it had to boot normally, tell the person. */
    private static void watchFirmwareFallback(final int attempt) {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (nativeFirmwareFellBack()) {
                        final Context c = appRef != null ? appRef : current;
                        if (c != null) {
                            setFirmwareFlag(c, false);
                            firmwareMissingDialog(firmwareStatus(c));
                        }
                    } else if (attempt < 8) {
                        watchFirmwareFallback(attempt + 1);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 1000L);
    }

    /** Aviso de que faltan el BIOS/firmware, con la opcion de elegir otra carpeta donde esten. */
    private static void firmwareMissingDialog(String status) {
        try {
            final Activity a = current;
            if (a == null) {
                return;
            }
            styled(builder(a).setTitle(tr("Firmware no encontrado"))
                    .setMessage(tr("\"Usar Firmware y Bios\" estaba en S\u00CD, pero no se encontraron los archivos completos "
                            + "en la carpeta fija de la app. Este juego se abri\u00F3 sin firmware y la opci\u00F3n pas\u00F3 a NO.\n\n")
                            + status + "\n" + tr(FW_NOTICE)
                            + tr("\n\nDespu\u00E9s vuelve a activar \"Usar Firmware y Bios\"."))
                    .setPositiveButton(tr("Elegir carpeta"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            pickFirmwareFolder(a);
                        }
                    })
                    .setNegativeButton(tr("Cerrar"), null)
                    .setNeutralButton(legacyComplete(a) ? tr("Copiar de system") : null, legacyComplete(a)
                            ? new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    info(a, tr("Firmware del DS"), copyLegacyToFixed(a));
                                }
                            } : null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- 32 bits: motor con arranque por BIOS/firmware ----

    /** Nombre del motor que carga DraSticJNI (lo engancha apply_patches32.py). */
    public static String engine32() {
        engineBios32 = mark32(new File("/data/data/com.dsemu.drastic/files")).exists();
        if (!engineBios32.booleanValue()) {
            // instancia 2: copia del motor con su propia cache (solo la trae el APK de motor_ci.py)
            return isSecond() && hasLib32("libi2_libdrastic_compat.so") ? "i2_libdrastic_compat" : "drastic_compat";
        }
        // cada instancia carga su copia: asi cada una tiene su propia marca de apagado
        return isSecond() ? "bios2_libdrastic_compat" : "bios_libdrastic_compat";
    }

    private static boolean hasLib32(String name) {
        try {
            Context c = (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            return new File(c.getApplicationInfo().nativeLibraryDir, name).exists();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Motor que cargo ESTE proceso (null si aun no cargo ninguno). */
    private static Boolean engineBios32;

    static boolean biosLoaded32() {
        return Boolean.TRUE.equals(engineBios32);
    }

    /** Marca "usar el motor de firmware", una por instancia. */
    private static File mark32(File dir) {
        return new File(dir, isSecond() ? "bios32_2.on" : "bios32.on");
    }

    /** 32 bits: un motor cargado no se puede cambiar; si toca el otro, se reinicia esta instancia sola. */
    private static boolean applyEngine32(Activity a) {
        try {
            if (!is32() || a == null || engineBios32 == null
                    || mark32(a.getFilesDir()).exists() == engineBios32.booleanValue()) {
                return false;
            }
            Toast.makeText(a, tr("Reiniciando para aplicar el cambio..."), Toast.LENGTH_LONG).show();
            writeOpenListMark(a); // al volver se abre la lista de juegos
            Class.forName("com.dsemu.drastic.ThemedActivity").getMethod("restartApp", Activity.class).invoke(null, a);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 32 bits, pantalla principal: la marca del motor debe coincidir con el SI/NO de esta instancia. */
    private static boolean checkEngine32(Activity a) {
        if (!is32()) {
            return false;
        }
        try {
            boolean on = fwPrefs(a).getBoolean(fwPrefKey(), false);
            if (on != mark32(a.getFilesDir()).exists()) {
                sync32(a, on);
            }
        } catch (Throwable ignored) {
        }
        return applyEngine32(a);
    }

    /** En 32 bits las 2 instancias (2 procesos) comparten este archivo: 4 = MODE_MULTI_PROCESS, lo relee. */
    private static android.content.SharedPreferences fwPrefs(Context c) {
        return c.getSharedPreferences("mp_fw", is32() ? 4 : Context.MODE_PRIVATE);
    }

    /** Activar: copia BIOS y firmware a system (donde los lee el motor) y deja la marca; desactivar: la quita. */
    private static void sync32(Context c, boolean on) {
        try {
            if (!is32()) {
                return;
            }
            File mark = mark32(c.getFilesDir());
            mark.delete();
            if (!on) {
                return;
            }
            File d = fwDir(c);
            boolean ok = put32(c, d, "nds_bios_arm7.bin", "nds_bios_arm7.bin", 0x4000)
                    && put32(c, d, "nds_bios_arm9.bin", "nds_bios_arm9.bin", 0x1000)
                    && put32(c, d, "nds_firmware.bin", "nds_firmware.bin", 0x40000);
            if (ok) {
                mark.createNewFile();
            }
            if (!ok) {
                Toast.makeText(c, "No se pudieron copiar los archivos a la carpeta system", Toast.LENGTH_LONG).show();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 32 bits: el motor lee de "system"; si los archivos de la carpeta fija cambiaron, se copian antes del juego. */
    private static void refresh32(Context c) {
        if (c == null || !biosLoaded32()) {
            return;
        }
        String[] names = { "nds_bios_arm7.bin", "nds_bios_arm9.bin", "nds_firmware.bin" };
        int[] sizes = { 0x4000, 0x1000, 0x40000 };
        for (int i = 0; i < names.length; i++) {
            try {
                File d = fwDir(c);
                File f = d == null ? null : new File(d, names[i]);
                if (f == null || f.length() != sizes[i]) {
                    continue;
                }
                byte[] want = new byte[sizes[i]];
                java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(f));
                try {
                    in.readFully(want);
                } finally {
                    in.close();
                }
                if (sizes[i] == 0x40000) {
                    manual32(want); // se compara con lo que put32 escribe
                }
                if (!java.util.Arrays.equals(want, readSysBytes(c, names[i], sizes[i]))
                        && put32(c, d, names[i], names[i], sizes[i]) && sizes[i] == 0x40000) {
                    dropBootCopy(c); // firmware nuevo: la copia de arranque ya no vale
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean put32(Context c, File dir, String from, String to, int len) throws Exception {
        byte[] data = new byte[len];
        java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(new File(dir, from)));
        in.readFully(data);
        in.close();
        if (len == 0x40000 && manual32(data) > 0) {
            Toast.makeText(c, "Inicio automatico del firmware: cambiado a manual", Toast.LENGTH_LONG).show();
        }
        byte[] old = readSysBytes(c, to, len);
        if (old != null && readSysBytes(c, to + ".bak", len) == null && !writeSysBytes(c, to + ".bak", old)) {
            return false;
        }
        return writeSysBytes(c, to, data);
    }

    /** Quita el "arranque automatico" de los datos de usuario, para que se vea el menu de la DS. */
    private static int manual32(byte[] f) {
        int base = ((f[0x20] & 0xff) | ((f[0x21] & 0xff) << 8)) << 3;
        if (base + 0x200 > f.length) {
            return -1;
        }
        int changed = 0;
        for (int b = 0; b < 2; b++) {
            int o = base + b * 0x100;
            if ((f[o + 0x64] & 0x40) == 0) {
                continue;
            }
            changed++;
            f[o + 0x64] &= (byte) ~0x40;
            int crc = 0xffff;
            for (int i = 0; i < 0x70; i++) {
                crc ^= f[o + i] & 0xff;
                for (int k = 0; k < 8; k++) {
                    crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xa001 : crc >>> 1;
                }
            }
            f[o + 0x72] = (byte) crc;
            f[o + 0x73] = (byte) (crc >>> 8);
        }
        return changed;
    }

    // ---- the app's own file layer (reflection): the same "system" folder where the core looks for the BIOS ----

    private static Object fsCall(Object o, String name, Object... args) throws Exception {
        for (java.lang.reflect.Method m : o.getClass().getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (!m.getName().equals(name) || p.length != args.length) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < p.length; i++) {
                if (!p[i].isInstance(args[i])) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                m.setAccessible(true);
                return m.invoke(o, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static Object fsSystemDir() {
        return fsChild("system");
    }

    /** A subfolder of the DraStic data folder (the same one that holds system/, config/, ...). */
    private static Object fsChild(String name) {
        String[] names = { "com.dsemu.drastic.filesystem.dB", "com.dsemu.drastic.filesystem.d" };
        for (int i = 0; i < names.length; i++) {
            try {
                Object root = Class.forName(names[i]).getMethod("i").invoke(null);
                Object sub = root == null ? null : fsCall(root, "u", name);
                if (sub != null) {
                    return sub;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Size of a file in the system folder, or -1 when it does not exist. */
    private static long fwSize(Object sys, Context c, String name) {
        try {
            Object f = fsCall(sys, "u", name);
            if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                return -1L;
            }
            // count the real bytes: the app's cached size can stay at 0 right after a file is written
            java.io.InputStream in = null;
            try {
                in = (java.io.InputStream) fsCall(f, "h", c);
                byte[] buf = new byte[16384];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0 && total <= 4000000L) {
                    total += n;
                }
                return total;
            } catch (Throwable t) {
                return ((Long) fsCall(f, "k", c)).longValue();
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static boolean firmwareReady(Context c) {
        for (int i = 0; i < FW_FILES.length; i++) {
            if (fwFileSize(c, FW_FILES[i]) != FW_SIZES[i]) {
                return false;
            }
        }
        return true;
    }

    private static String firmwareStatus(Context c) {
        StringBuilder sb = new StringBuilder();
        Object sys = fsSystemDir();
        for (int i = 0; i < FW_FILES.length; i++) {
            long s = fwFileSize(c, FW_FILES[i]);
            boolean ok = s == FW_SIZES[i];
            sb.append(ok ? "\u2714 " : "\u2718 ").append(FW_FILES[i]);
            if (ok) {
                sb.append(" (").append(s).append(tr(" bytes)"));
            } else if (s < 0) {
                sb.append(tr(" \u2014 falta"));
                if (sys != null && fwSize(sys, c, FW_FILES[i]) == FW_SIZES[i]) {
                    sb.append(tr(" (est\u00E1 en la carpeta del sistema de DraStic: se puede copiar)"));
                }
            } else {
                sb.append(tr(" \u2014 mide ")).append(s).append(tr(", debe medir ")).append(FW_SIZES[i]);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void info(Activity a, String title, String text) {
        try {
            styled(builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).create());
        } catch (Throwable ignored) {
        }
    }


    private static void firmwareDialog(final Activity a) {
        try {
            applyFirmwareDir(a);
            if (autoCopyDue(a)) {
                autoCopyPrompt(a, new Runnable() {
                    @Override
                    public void run() {
                        firmwareDialogMain(a);
                    }
                });
                return;
            }
        } catch (Throwable ignored) {
        }
        firmwareDialogMain(a);
    }

    private static void firmwareDialogMain(final Activity a) {
        try {
            String last = null;
            try {
                last = a.getSharedPreferences("mp_fw", Context.MODE_PRIVATE).getString("folder", null);
            } catch (Throwable ignored) {
            }
            styled(builder(a).setTitle(tr("Firmware y BIOS (DS)"))
                    .setMessage(tr("Para arrancar un juego desde el firmware (men\u00FA del DS, Descarga DS) hacen falta "
                            + "estos archivos:\n\n")
                            + firmwareStatus(a)
                            + tr("\nElige la carpeta donde los tienes y se copian solos (si est\u00E1n en una subcarpeta tambi\u00E9n "
                            + "los encuentra). Acepta esos nombres o bios7.bin, bios9.bin y firmware.bin.\n\n") + tr(FW_NOTICE)
                            + (last != null ? tr("\n\n\u00DAltima carpeta elegida: ") + last : "")
                            + tr("\n\nDespu\u00E9s, en Nueva partida > 3 puntos > \"Usar Firmware y Bios\", elige S\u00CD."))
                    .setPositiveButton(tr("Elegir carpeta"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            pickFirmwareFolder(a);
                        }
                    })
                    .setNeutralButton(tr("Quitar BIOS"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            confirmRemoveFirmware(a);
                        }
                    })
                    .setNegativeButton(!firmwareReady(a) && legacyComplete(a) ? tr("Copiar de system") : tr("Cerrar"),
                            !firmwareReady(a) && legacyComplete(a) ? new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    info(a, tr("Firmware del DS"), copyLegacyToFixed(a));
                                }
                            } : null).create());
        } catch (Throwable ignored) {
        }
    }

    /** Shows on screen the "cartfw" lines (and the last frame/screen ticks) of drastic_log.txt of this instance. */
    private static void showFirmwareLog(Activity a) {
        String text;
        try {
            File dir = a.getExternalFilesDir(null);
            File f = dir == null ? null : new File(dir, isSecond() ? "drastic_log_2.txt" : "drastic_log.txt");
            if (dir != null) {
                /* after a crash the app restarts and the new log is nearly empty: show the saved previous one */
                File prev = new File(dir, isSecond() ? "drastic_log_2_prev.txt" : "drastic_log_prev.txt");
                if (prev.exists() && (f == null || !f.exists() || f.length() < 2000)) f = prev;
            }
            if (f == null || !f.exists()) {
                text = tr("Todav\u00EDa no hay log. Abre un juego con \"Usar Firmware y Bios: S\u00CD\", espera unos 20 segundos "
                        + "y vuelve aqu\u00ED.\n\nBuscado en: ") + (f == null ? tr("(sin carpeta)") : f.getAbsolutePath());
            } else {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new FileInputStream(f), "UTF-8"));
                ArrayList<String> cart = new ArrayList<String>();
                ArrayList<String> tick = new ArrayList<String>();
                ArrayList<String> cpu = new ArrayList<String>();
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("cartfw cpu")) {
                        cpu.add(line);
                    } else if (line.contains("cartfw")) {
                        cart.add(line);
                    } else if (line.contains("tick ") || line.contains("screens:") || line.contains("startGame")) {
                        tick.add(line);
                    }
                }
                r.close();
                StringBuilder sb = new StringBuilder();
                sb.append(tr("Archivo: ")).append(f.getName()).append(" (").append(f.length()).append(" bytes)\n\n");
                sb.append(tr("Comandos al cartucho (")).append(cart.size()).append("):\n");
                if (cart.isEmpty()) {
                    sb.append(tr("(ninguno: el firmware nunca habl\u00F3 con el cartucho, o no se activ\u00F3 el modo)\n"));
                }
                for (String l : cart) {
                    int i = l.indexOf("cartfw");
                    sb.append(i >= 0 ? l.substring(i + 6).replaceFirst("^[:\\s]+", "") : l).append('\n');
                }
                sb.append(tr("\nEstado de la CPU (\u00FAltimos):\n"));
                for (int i = Math.max(0, cpu.size() - 3); i < cpu.size(); i++) {
                    String l = cpu.get(i);
                    int k = l.indexOf("cartfw cpu");
                    sb.append(k >= 0 ? l.substring(k + 7) : l).append('\n');
                }
                sb.append(tr("\n\u00DAltimos estados:\n"));
                for (int i = Math.max(0, tick.size() - 6); i < tick.size(); i++) {
                    sb.append(tick.get(i).trim()).append('\n');
                }
                text = sb.toString();
            }
        } catch (Throwable t) {
            text = tr("No se pudo leer el log: ") + t;
        }
        showLogText(a, text);
    }

    private static void showLogText(final Activity a, final String text) {
        try {
            ScrollView sv = new ScrollView(a);
            TextView tv = new TextView(a);
            tv.setText(text);
            tv.setTextSize(11);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            int p = (int) (16 * a.getResources().getDisplayMetrics().density);
            tv.setPadding(p, p, p, p);
            sv.addView(tv);
            styled(builder(a).setTitle(tr("Log del firmware")).setView(sv)
                    .setPositiveButton(tr("Cerrar"), null)
                    .setNeutralButton(tr("Copiar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            try {
                                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                        a.getSystemService(Context.CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("log", text));
                                Toast.makeText(a, tr("Copiado"), Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {
                            }
                        }
                    }).create());
        } catch (Throwable ignored) {
        }
    }

    private static void pickFirmwareFolder(Activity a) {
        try {
            a.getFragmentManager().beginTransaction().add(new PickFragment(), "mp_fw_pick").commitAllowingStateLoss();
        } catch (Throwable t) {
            Toast.makeText(a, tr("No se pudo abrir el selector de carpetas"), Toast.LENGTH_LONG).show();
        }
    }

    /** Invisible fragment: opens the system folder picker and receives its result (the screen itself is not ours). */
    public static final class PickFragment extends android.app.Fragment {
        @Override
        public void onCreate(Bundle state) {
            super.onCreate(state);
            if (state != null) {
                drop();
                return;
            }
            try {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(i, FIRMWARE_PICK);
            } catch (Throwable t) {
                Activity a = getActivity();
                if (a != null) {
                    Toast.makeText(a, tr("No se pudo abrir el selector de carpetas"), Toast.LENGTH_LONG).show();
                }
                drop();
            }
        }

        @Override
        public void onActivityResult(int req, int res, Intent data) {
            Activity a = getActivity();
            drop();
            if (req == FIRMWARE_PICK && res == Activity.RESULT_OK && data != null && data.getData() != null
                    && a != null) {
                importFirmware(a, data.getData());
            }
        }

        private void drop() {
            try {
                getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class Entry {
        final String id;
        final String name;
        final long size;

        Entry(String id, String name, long size) {
            this.id = id;
            this.name = name;
            this.size = size;
        }
    }

    private static void scanFolder(Context c, Uri tree, String parentId, int depth, ArrayList<Entry> out) {
        android.database.Cursor cur = null;
        ArrayList<String> dirs = new ArrayList<String>();
        try {
            Uri kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
            cur = c.getContentResolver().query(kids, new String[] {
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    android.provider.DocumentsContract.Document.COLUMN_SIZE,
                    android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE }, null, null, null);
            while (cur != null && cur.moveToNext()) {
                String id = cur.getString(0);
                String name = cur.getString(1);
                long size = cur.isNull(2) ? -1L : cur.getLong(2);
                if (android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(cur.getString(3))) {
                    dirs.add(id);
                } else if (name != null) {
                    out.add(new Entry(id, name, size));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                cur.close();
            }
        }
        if (depth < 2) {
            for (int i = 0; i < dirs.size(); i++) {
                scanFolder(c, tree, dirs.get(i), depth + 1, out);
            }
        }
    }

    private static boolean nameIn(String[] list, String lower) {
        for (int i = 0; i < list.length; i++) {
            if (list[i].equals(lower)) {
                return true;
            }
        }
        return false;
    }

    private static void importFirmware(final Activity a, final Uri tree) {
        Toast.makeText(a, tr("Copiando firmware..."), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String report = copyFirmware(a, tree);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        String extra = "";
                        try {
                            loadFirmwareFlag();
                            if (firmwareReady(a) && !firmwareGame) {
                                extra = tr("\n\nPara usarlo, activa \"Usar Firmware y Bios: S\u00CD\" en los 3 puntos de Nueva partida.");
                            }
                        } catch (Throwable ignored) {
                        }
                        info(a, tr("Firmware del DS"), report + extra);
                    }
                });
            }
        }).start();
    }

    /** Looks for the three files in the chosen folder (and 2 levels of subfolders) and copies them to "system". */
    private static String copyFirmware(Context c, Uri tree) {
        try {
            File fixed = fwDir(c);
            if (fixed == null) {
                return tr("No pude crear la carpeta Android/data/com.dsemu.drastic/files/firmware. No se copi\u00F3 nada.");
            }
            applyFirmwareDir(c);
            ArrayList<Entry> found = new ArrayList<Entry>();
            scanFolder(c, tree, android.provider.DocumentsContract.getTreeDocumentId(tree), 0, found);
            try {
                c.getSharedPreferences("mp_fw", Context.MODE_PRIVATE).edit()
                        .putString("folder", String.valueOf(tree.getLastPathSegment())).commit();
            } catch (Throwable ignored) {
            }
            StringBuilder sb = new StringBuilder();
            boolean all = true;
            for (int i = 0; i < FW_FILES.length; i++) {
                Entry best = null;
                Entry wrong = null;
                for (int k = 0; k < found.size() && best == null; k++) {
                    Entry e = found.get(k);
                    if (nameIn(FW_ALIASES[i], e.name.toLowerCase(java.util.Locale.ROOT))) {
                        if (e.size == FW_SIZES[i]) {
                            best = e;
                        } else if (wrong == null) {
                            wrong = e;
                        }
                    }
                }
                for (int k = 0; k < found.size() && best == null; k++) {
                    // odd names: same size, a typical extension and the 7 / 9 in the name (the firmware needs only size)
                    Entry e = found.get(k);
                    String n = e.name.toLowerCase(java.util.Locale.ROOT);
                    boolean ext = n.endsWith(".bin") || n.endsWith(".rom") || n.endsWith(".bios");
                    boolean hint = i == 2 || n.contains(i == 0 ? "7" : "9");
                    if (e.size == FW_SIZES[i] && ext && hint) {
                        best = e;
                    }
                }
                if (best == null) {
                    all = false;
                    sb.append("\u2718 ").append(FW_FILES[i]).append(wrong != null
                            ? tr(" \u2014 encontr\u00E9 ") + wrong.name + tr(" pero mide ") + wrong.size + tr(" y debe medir ") + FW_SIZES[i]
                            : tr(" \u2014 no est\u00E1 en esa carpeta")).append('\n');
                    continue;
                }
                java.io.InputStream in = null;
                java.io.OutputStream out = null;
                File tmpFile = null;
                try {
                    in = c.getContentResolver().openInputStream(
                            android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, best.id));
                    tmpFile = new File(fixed, FW_FILES[i] + ".tmp");
                    out = new FileOutputStream(tmpFile);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                    out.close();
                    out = null;
                    File dstFile = new File(fixed, FW_FILES[i]);
                    deleteQuiet(dstFile);
                    if (!tmpFile.renameTo(dstFile)) {
                        throw new java.io.IOException(tr("no se pudo guardar el archivo"));
                    }
                    if ("nds_firmware.bin".equals(FW_FILES[i])) {
                        dropBootCopy(c); // firmware nuevo: la copia guardada del men\u00FA del DS ya no vale
                    }
                } catch (Throwable t) {
                    sb.append("\u2718 ").append(FW_FILES[i]).append(tr(" \u2014 error al copiar: ")).append(t).append('\n');
                    all = false;
                    continue;
                } finally {
                    try {
                        if (in != null) {
                            in.close();
                        }
                        if (out != null) {
                            out.close();
                        }
                    } catch (Throwable ignored) {
                    }
                    deleteQuiet(tmpFile);
                }
                boolean ok = fwFileSize(c, FW_FILES[i]) == FW_SIZES[i];
                all &= ok;
                sb.append(ok ? "\u2714 " : "\u2718 ").append(FW_FILES[i])
                        .append(best.name.equalsIgnoreCase(FW_FILES[i]) ? "" : tr(" (de ") + best.name + ")")
                        .append(ok ? "" : tr(" \u2014 la copia no qued\u00F3 completa (") + fwFileSize(c, FW_FILES[i]) + tr(" bytes)"))
                        .append('\n');
            }
            logFirmwareFiles(c);
            return tr("Copiado a Android/data/com.dsemu.drastic/files/firmware/\n\n") + sb.toString() + (all
                    ? tr("\nListo. Ahora, en Nueva partida > 3 puntos > \"Usar Firmware y Bios\", elige S\u00CD.")
                    : tr("\nFalta algo. Elige otra carpeta o revisa los nombres y tama\u00F1os "
                            + "(16384, 4096 y 262144 bytes)."));
        } catch (Throwable t) {
            return tr("No se pudo copiar el firmware: ") + t;
        }
    }

    // ---- "Usar Firmware y Bios: SI / NO" en "Mas opciones" (3 puntos de Nueva partida; parche en CoverAll) ----

    /** Text of the extra item in the "Mas opciones" list. */
    public static String firmwareMenuText() {
        loadFirmwareFlag();
        return tr("Usar Firmware y Bios: ") + (firmwareGame ? tr("S\u00CD") : tr("NO"));
    }

    /** Click on that item: SI / NO / Cancelar. */
    public static void firmwareMenuClick(final Activity a) {
        try {
            loadFirmwareFlag();
            styled(builder(a).setTitle(tr("Usar Firmware y Bios"))
                    .setMessage((is32() ? tr("Al cambiarlo, la app se reinicia sola. Si tienes un juego abierto, "
                            + "guarda antes.\n\n") : "") + tr("Ahora: ") + (firmwareGame ? tr("S\u00CD") : tr("NO")) + tr("\n\n"
                            + "S\u00CD: los juegos arrancan pasando por el firmware del DS (men\u00FA del sistema, "
                            + "Descarga DS), con su cartucho puesto. Es una prueba.\n"
                            + "NO: arranque normal.\n\n"
                            + "Necesita nds_bios_arm7.bin, nds_bios_arm9.bin y nds_firmware.bin; se eligen con el bot\u00F3n "
                            + "Firmware y BIOS en Configurar opciones. Se aplica al abrir el siguiente juego."))
                    .setPositiveButton(tr("S\u00CD"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (firmwareReady(a)) {
                                setFirmwareFlag(a, true);
                                Toast.makeText(a, tr("Usar Firmware y Bios: S\u00CD"), Toast.LENGTH_SHORT).show();
                                applyEngine32(a);
                            } else {
                                setFirmwareFlag(a, false);
                                styled(builder(a).setTitle(tr("Faltan archivos"))
                                        .setMessage(tr("No est\u00E1n completos el BIOS y el firmware:\n\n") + firmwareStatus(a)
                                                + tr("\nElige la carpeta donde los tienes.\n\n") + tr(FW_NOTICE))
                                        .setPositiveButton(tr("Elegir carpeta"), new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface d2, int w2) {
                                                pickFirmwareFolder(a);
                                            }
                                        })
                                        .setNegativeButton(tr("Cerrar"), null).create());
                            }
                        }
                    })
                    .setNegativeButton(tr("NO"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            setFirmwareFlag(a, false);
                            Toast.makeText(a, tr("Usar Firmware y Bios: NO"), Toast.LENGTH_SHORT).show();
                            applyEngine32(a);
                        }
                    })
                    .setNeutralButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- MAC propia de la consola (WFC / Wi-Fi local): boton "MAC aleatoria" en Firmware y BIOS ----

    private static final String MAC_FILE = "nds_mac_user.bin";

    private static String macText(byte[] m) {
        return String.format(java.util.Locale.ROOT, "%02X:%02X:%02X:%02X:%02X:%02X",
                m[0] & 255, m[1] & 255, m[2] & 255, m[3] & 255, m[4] & 255, m[5] & 255);
    }

    /** The MAC saved by the user in system/nds_mac_user.bin, or null when there is none. */
    private static byte[] readUserMac(Context c) {
        return readMacFile(c, MAC_FILE);
    }

    private static boolean writeUserMac(Context c, byte[] mac) {
        return writeMacFile(c, MAC_FILE, mac);
    }

    private static boolean removeUserMac(Context c) {
        return removeMacFile(c, MAC_FILE);
    }

    private static byte[] readMacFile(Context c, String name) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return null;
        }
        java.io.InputStream in = null;
        try {
            Object f = fsCall(sys, "u", name);
            if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                return null;
            }
            in = (java.io.InputStream) fsCall(f, "h", c);
            byte[] b = new byte[6];
            int got = 0;
            int n;
            while (got < 6 && (n = in.read(b, got, 6 - got)) > 0) {
                got += n;
            }
            return got == 6 ? b : null;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean writeMacFile(Context c, String name, byte[] mac) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return false;
        }
        java.io.OutputStream out = null;
        try {
            if (!((Boolean) fsCall(sys, "c", c)).booleanValue()) {
                fsCall(sys, "s", c);
            }
            Object dst = fsCall(sys, "u", name);
            if (((Boolean) fsCall(dst, "c", c)).booleanValue()) {
                fsCall(dst, "n", c);
            }
            fsCall(dst, "r", c);
            out = (java.io.OutputStream) fsCall(dst, "f", c);
            out.write(mac, 0, 6);
            out.flush();
            out.close();
            out = null;
            return java.util.Arrays.equals(readMacFile(c, name), mac);
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean removeMacFile(Context c, String name) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return false;
        }
        try {
            Object f = fsCall(sys, "u", name);
            if (((Boolean) fsCall(f, "c", c)).booleanValue()) {
                fsCall(f, "n", c);
            }
            return readMacFile(c, name) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Random MAC with Nintendo's prefix 00:09:BF (unicast), like a real DS. */
    private static byte[] randomMac() {
        byte[] r = new byte[3];
        new java.security.SecureRandom().nextBytes(r);
        return new byte[] { 0x00, 0x09, (byte) 0xBF, r[0], r[1], r[2] };
    }

    // ---- fila "MAC" de Configurar opciones (debajo de WIFI / Multiplayer) ----
    // Dos modos: MAC GENERADA (por defecto: system/nds_mac_user.bin) o MAC DEL FIRMWARE (sin ese archivo).
    // Solo se cambia con el juego cerrado: el core la lee al abrir el juego y vale para WFC, Wi-Fi local y las 2 instancias.

    private static final int MAC_ROW_ID = 0x4d500009;
    private static final int MAC_TAG = 0x4d50000b;
    private static final String MAC_PREFS = "mp_mac";
    /** True once a game was started in this process (closing a game restarts the process, so it resets by itself). */
    private static volatile boolean gameStarted;

    private static final String ICON_MAC =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAQHElEQVR42u1dabAdRRX+eua+JckLCSaEVYzIJggoIEppEXGpUgSS"
            + "ALIo+kNQqUIs1HL5hUu5/fCHhSAi4kJZLlQpJShiFWKURUBkCSYUASSAAiVgAgl57913Z9of8zX33PO6Z/ou772bl9tVU3ebnu45"
            + "5/RZvnN6LjBogzZogzZogzZoc9LMHI+tx7c82ulrRD/bwbgGQB7Zd960pMPf5rLvvFkBTmL3APAavs8ANABsAlCP6LsUwGv5OaUE"
            + "bwKwTZwT6rsQwEHs5wj/BIDnSvrOO8n/MG84I/EaPO4HcDAJoSXSEey9AP4t+lq+Pg7g7epcOa4BcCyAhzmW659zLufO5UqYzdW2"
            + "BMCzJNwEgEkeO/jdLwJEdNJ+L88b52qp870F8NcAEd3n3/G8HaLvBL97BsDi2dYMyRwwYA8AuwGYEpLpJD4HcADPyz3qYxGAFfwt"
            + "9fRdAaDG95KI7lp7q76OBhmJv3w+M0ASIxdjG0XIqYj+SeBe8gri6b5GeUJ5P3kjM91sF8zr9PcswsDvMgwIMaRWcY6dAcb2pT8+"
            + "WzYhRFQbGbz16n7trrICbICoRhlM02HsYjpcHWYu6NGPKihpE77oRIptv8AySZ8RX6umThgQc7+drq6et9oM6fYErSCZvPmkgrC5"
            + "6q89FFvBAOPpH0vgRBx6bhYzANr1mgEpXb0s4CKCUW9aIb0hV3LSw0CrCJhVzK+svRzhyqYVY3TkifTSo0kArALwNgCHANhdSeRi"
            + "AG+BH4pOAGwH8HexemTgNkY8Zygg3TsA3MNgLhPXTClsx6IA43I1ZxeI3YEC0EvFnLcSo1oH4E7B6DnxmqrsyEcEVlN2TJUcWUXf"
            + "hji33mbfrGLsqnnfBWBtLwXY9ID4OTGaqwCcw+/rvNmkA3fPVqiApGTe7fS1nutkFd7ZMN9fBeAiqsSuImjTJfMMgAUoUMZ3oEAW"
            + "E4SzXVUejOnB92XXtl3cs2TuCIBbAKxGE8W1s80Alwi5FsAZnMhwwPD6JMp0QADfvG0ks2PG9fUzHubVaUuuBXBWrw1zLPEB4KOY"
            + "jq873TwZoVN3lmNC2Zu6kPxzIz2snq0A12cRgAcArKRhTIQUDfH9kwC2eKQoUVKZeyQ8Ed+nHlViPdfRsYBV8UMo2rZqjvLzMhR5"
            + "BCf5iZhzDUUm7kgUSaFZAQMdMdYK6XCSMcml+DTV0mK0Yu4+/CcmKjWBPqbkWlVjhM7XQvAqAGcD+A/vbVLcr8umndLNKug0eLuc"
            + "UjCuXMJtAN6E+deOodqR9zpOGlwxg8hCUDLXqRXg8rKX8ffhgISaNqSzTNI7OdDh9Zxz8WM089FyBazrVKUnFXiOPlLx21I1qHu9"
            + "WenvmCOEalrP524OdHg9F4n/OUCvJcL9TkqOKCwoiQSdbOD9JKpzsztjyynxPqFLEJdPnnZeLTDQnigqF6CsvhFezliASUPYtZqr"
            + "1ngDvUFJK8mgrXROgivAcedrAC6k3kuUqyfds0S5n7tCMx6JzlBU+N1XoTnqAH4A4As+yCQRll6CVo2SQwNZziCtmU2XbJaaE9Sz"
            + "PK637/DRqMG+qyR9aoqzK3nSJH+zbUhDpxDDzrwabIlN1AmlOjGk/SSdagE0MOkCADMVAU8McNVuH33+TBVY2RImmIhgMtHXqAU6"
            + "6AoyGzFgKOK1FRMPSZZtUxLbhQASYfd0GWSqvrceuNqWIK4hLyoHMOpjgOv0uICYq1zJLLAq9CSXMWbIBHaSIZyztfSw9uR5KYpi"
            + "3pcDfSznu5cY/8lIdzCE1jaEns7E/Y1U2IkQSivxsU2S5jUl8fcD+ByAi0X0ZzwAmqHrlQQ47V7fCOAmYkIZCbUOwPvFTUqAzAI4"
            + "DMDvURTaZpSY9QDeidb6f3f+/hxjf15zGMDVAD4Z8M/ddwcDOA9FmnKpuO52FJmvKwE8pu4xL5H+F4WhdTTLxecGgO8DuA3VuWss"
            + "QlHFvJyvKyhhe/H9vgAeEQZbekGniet8UJzTEBD1BR5Pyb2/TnkaziM7UHlsTnguFuc3xPtXe6J99341gJcqot+tnL+Mbc5WUIS7"
            + "n02kyXJxrODrMr5f3C7aWdU2RDDgTAHY1cW5T3NiRuhcADiRBNfnb0OzbF1XVd/KPhMKp79QMco5Fq+ntGaU9h08JjjuOD/nHPtI"
            + "oUrOUcLhGLC+U9omAd0eAqXcTdQibIP2pmTwtjeAzwis3y3TL6M1pWnEeFqSLYBDUVRYWIXFOJ9dqg2nYj7PKH+Ckr2Ah6G6G+X3"
            + "4xz3IqFy6gEVlKjxQ/TLugHjNCOSCDc0DRjABnX0/mhuFToJwAm8yTTCiIJ9hhRhUl7/rYQHcmFMhwEcLxhWQ1HFcQJtwSoAd6M1"
            + "OXOcUEFJiXvqo4+mXxQa6oxHpo5cvNZLDFJWwhQrGLAbpdFS6r5agY7myhgaFXUnInhskGir1X3uhiLBIg3516nGHkSxxekSIQCG"
            + "unu45H4gpNtHN0k/E4OGWurJJeqmM8GcYRRJaZ/v2/D4yjp2SKlDzwPwFQDvAnA0/FVzvhLHBr2lN/M6Q3RVb0ORiXNCcBqAb4nP"
            + "OaZXX4+jWbjVoJv8PB2RHMBmzqssEFvElVX3SLtbFVtQbBAsBeMMEyof8yREco8a8dX+VEXKVkjMKICfEALJSwI9Xz53Lf3y7WTA"
            + "etqQ03lfUwCO4nFvhWHMhJBtouF1aPAzHqbJnHRGj+sOlFduZACuAfAJKQiJmESOYpvnBWjdOtpAs9AqE96BjbD0IbjailVwEqVZ"
            + "FuUOBWySW2EpCS3bXwBspHtcE7bkDDW3NBC3yPYMpfVhuquJJ9rX0MdUBVhpUVSRnCjs0jTp3UcQPynhpg+r8THAtxoeVTfk8qvu"
            + "86QIgKSkpeJmj6Fk18msBoMxAPiDGvtUEcHaQGDms42OWZ1WjuijwbH3kvNLPJi1KeG46WJCDoq4nAYvVVLvJPs6ADegddejJtwa"
            + "NHdUDlPq/8vY4m88362Cw+iqlhHbp9d9Vd4mkug+AE/eZ3Dw1GPRZYWyPGybELQj4GYmfUxg5XwDrVtVdU53iGrLvc/ozt5HFXS5"
            + "WMHOcVjtWQG2BFZwDBzC9Nx02f1JNS3plAtmjvgY4C78T568kJI1wlffkbS5Gty5YwB+TakdFipvCMBvATyEZsLfKoQSlOYjhMfh"
            + "vLJlDP13F0RzfU4RNkfPuaFosR/d0vWcy/cC9kLvS3D08tFshDQ1pPEr19Jg3EbiH5+ma2VV0JULhPIA+PO/VTse3ZjfBPAjoXrq"
            + "dEm1J6Rh7rVKPUnDKu1FQ6jVA+my3udJQjnXd4jXXElnxNm605lG3OZxL6Ude0JpDKOSWpMALkWxfyHRDJDBza94JPCX8uXC7TsE"
            + "reV6MerIEebnAD4L4HB+vpoEkiG/tk8JkVTJoB3EdlK0lj8uE3bCEfJOFROAxL6F1wHn4/CrBSR8SGW71fcYimK0LOBKSxiixaWv"
            + "eSQ19WDlmYeIeYXUV62GSQCfos5+AcCXhE/uW1kvES44WDCoRrf5eqHOnHT9TNgKS3f0EuYKlgvmfJHXfIFMO0W6iQzKXg64rL4A"
            + "1Jbc/7Qq6loJmGZKsk9lGx3yklSiVfHALULipFH15VdzEtGQcAuJql7PYEy3X3K1gMDbSkrpNWSkM9RDAD7kMaYNBoo3lQRixpNu"
            + "NCWCFwXGGYGthI40UupHPYmJmtLXuWdpDgtiOGxnXxI0F33/ROLXPIjtzVQfkqkXMClyN5p1TVO8xkt8dQXGYzTC31XYEALuZhJB"
            + "MxPDAFsCKDn4YVIRLrRaHqVuHaUnMEHvB8pYacY9KBhRo+u6gzo5ofTXAfwU058Z5675LL2qlGO7CHsKwMm0cymvOUboYYyfR7k6"
            + "T6JqSkqiZghPTtLId0wraqgFEuXH0Z0LPRxvlK5i2Y7zhODYEcyq5cwyPeLJKWv19x0UdZijvM5mwgOruBKgwK0ssArPpwQ7fb+R"
            + "83uO2a0jCVvvLvpuQbHv4a4ADuZTyUtoO6bUapGR/FYAt4fUlFu6oyIlWHXoHYcuI7ZWBXVoE6yriiN6da2Yij6d/vwA/IVZWSTN"
            + "buTqfcWGynRdxsTEGgG/Vk3ORHhB+rzYmh3ZL+/wWrqYQB9JhRrOK1KKEtmd8mgSfe77CL3f4DwiHZQsR+u2IN/jAnyvpsT16rRI"
            + "Ko/8rgr6zirGyLuYkwnY08TjITrXfWkZGJchXHBVtuRtREywMzdbIQC+iB0BWnor43QioRGhXzuFanfGZgIqSK8OW4EAjIa8INfx"
            + "Hur/sYhJZZiDh9z1aUtQvT9shEy4pwyMe4zQ7cUCjKsp9eSM11FQdY67gApqBFbHOLGxqQAdDOGMyxjcBXfUtKNSQoVZJyv4eD40"
            + "p25PRXeFWSgLxCQYZ1H+/OWkJLFxEFoT1vNFxWQosmu+e47ZE+ctzioD40JL0V3kRY+/7/CWKwkdDM0DleTAvzEAH1f3akX0bFG+"
            + "Wa9ndHBMuxStdZ/y+RDXEdqdL20ZiiyejoJdHeq3SwS67fA+Rh9mxGXWoZkokctxBMBTAH4D4F9qHGn4a5j+nIZQ1GuV12Y8AJxW"
            + "D7mYs0xTSuhYZvmMgKndnA6gXdsPzaIFGaEPo0jq3I5ZfGqKC+FvRWu5tn4i+Xw69BNT3JMB/liCLM/ICpCr4GgUFWGpkCLbAe4T"
            + "6wZ287Al08YY+vxUGdIGV+MkCuR4A+I3a/eEAZIJ56DI72aUkFoAGzIRxPCdE9p9aNokcNV5MQ9+csmhBVwFZ9Hedax60i6lMkWz"
            + "fOM9KCqJrQCeQs9rKEt3QvXNPQimjwkmcL5VwWbVPfmukQubNYwi2XMmiq1Us/60rBATD0KRhx1H/FMT5VO2XE1lN09NbKD9pybK"
            + "a1TN+0UAP0Rz+1PXwabpIROcFBwK4N3UjXsLuMLpxzEUWTLj8YASunYPwJ/cX4gii+XbRO7qSjfwGg46qaFZO3Q4pu8AlWptI1rr"
            + "f2q81lMoMmQ3osjOoR8kP+QZVbXXoblpT0qf85zKSskXoUhNSghEQgIbKsb+h+rrVmBGwu/bBizR06CqFy1XjNA62HkJaYU+9kHh"
            + "RsQBVY+3r6G5b0FDKlnAoEubZjweTaJiBvQjAyQj8hID18D0zRi+80JuYh6hUkMP2rYR6tdWMK7namMuVFUZ8WYyyWMqGGL6hRgz"
            + "2UJPV48pAc9Q/Uc8Vf+iFArskl2FAbZLCU56MLaZSbSy3xlQgz8PETOnKk+rKi9b6wei94MNMD2Yk+2AiH2XpZurFZAE9HFMoZUp"
            + "wW1qESsoD+BTc/KfwrPJAHdzz6GZLcuUe5qgyB9oaXUE3w7gf2jdx2ZF1PsCmhsyfGrtecUEmQvYwrn1hWqaaYafT2JqrOUhwgU+"
            + "Y+s+ryGhdd+noR6I54lej0exlUj33Y4un4I+11hQu2NaFBsm3EOWXHR8P8JPxpJ99yGkIXeyPITyP2WWfwZ9GFofqrGZjJn3f+gc"
            + "6+n0Y995swLKvKFYQ9hNX59662X2btAGbdAGbdAGbdB2hvZ/0rT2cq2AjxsAAAAASUVORK5CYII=";

    // ---- instancia 2: su propia fila MAC (como la instancia 1 / generada propia / firmware) ----
    private static final String MAC2_USER = "nds_mac_user2.bin";
    private static final String MAC2_FW = "nds_mac_fw2.bin";
    private static final String MAC2_PREFS = "mp_mac2";

    /** "inst1" (default), "gen" or "fw". Only instance 2 reads and writes it. */
    private static String macMode2(Context c) {
        try {
            String m = c.getSharedPreferences(MAC2_PREFS, Context.MODE_PRIVATE).getString("mode", "inst1");
            return "gen".equals(m) || "fw".equals(m) ? m : "inst1";
        } catch (Throwable t) {
            return "inst1";
        }
    }

    private static void setMacMode2(Context c, String mode) {
        try {
            c.getSharedPreferences(MAC2_PREFS, Context.MODE_PRIVATE).edit().putString("mode", mode).commit();
        } catch (Throwable ignored) {
        }
    }

    /** The MAC instance 1 has (or will have): its generated one when the file exists, else the firmware's. */
    private static byte[] mac1Base(Context c) {
        byte[] m = readUserMac(c);
        return macUsable(m) ? m : firmwareMac(c);
    }

    private static byte[] flipLast(byte[] m) {
        if (m == null) {
            return null;
        }
        byte[] r = m.clone();
        r[5] ^= 1;
        return r;
    }

    /** Makes the MAC files of instance 2 match the chosen mode before its game opens. */
    private static void ensureMac2(Context c) {
        try {
            if (c == null || gameStarted) {
                return;
            }
            String mode = macMode2(c);
            if ("gen".equals(mode)) {
                removeMacFile(c, MAC2_FW);
                if (!macUsable(readMacFile(c, MAC2_USER))) {
                    writeMacFile(c, MAC2_USER, randomMac());
                }
            } else if ("fw".equals(mode)) {
                removeMacFile(c, MAC2_USER);
                if (readMacFile(c, MAC2_FW) == null) {
                    writeMacFile(c, MAC2_FW, new byte[] { 1, 1, 1, 1, 1, 1 });
                }
            } else {
                removeMacFile(c, MAC2_USER);
                removeMacFile(c, MAC2_FW);
            }
        } catch (Throwable ignored) {
        }
    }

    /** The MAC instance 2 has (or will have), or null when it is not known yet. */
    private static byte[] mac2Now(Context c) {
        String mode = macMode2(c);
        byte[] one = mac1Base(c);
        byte[] m;
        if ("gen".equals(mode)) {
            m = readMacFile(c, MAC2_USER);
        } else if ("fw".equals(mode)) {
            m = firmwareMac(c);
        } else {
            return flipLast(one);
        }
        if (!macUsable(m)) {
            return null;
        }
        return one != null && java.util.Arrays.equals(m, one) ? flipLast(m) : m;
    }

    private static boolean macIsGen(Context c) {
        try {
            return !"fw".equals(c.getSharedPreferences(MAC_PREFS, Context.MODE_PRIVATE).getString("mode", "gen"));
        } catch (Throwable t) {
            return true;
        }
    }

    private static void setMacMode(Context c, boolean gen) {
        try {
            c.getSharedPreferences(MAC_PREFS, Context.MODE_PRIVATE).edit().putString("mode", gen ? "gen" : "fw").commit();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Makes the MAC file match the chosen mode before a game opens. Never touches files in a game.
     * Generated (default): the file exists, and is created if missing.
     * Firmware: the file must NOT exist (the core uses it whenever it is there, e.g. one copied from another phone).
     */
    private static void ensureMac(Context c) {
        try {
            if (c == null || gameStarted) {
                return;
            }
            if (!macIsGen(c)) {
                if (readUserMac(c) != null) {
                    removeUserMac(c);
                }
                return;
            }
            if (!macUsable(readUserMac(c))) {
                writeUserMac(c, randomMac());
            }
        } catch (Throwable ignored) {
        }
    }

    /** Valid unicast MAC that is not zero nor the filler 00:01:02:03:04:05 (the same rule the core uses). */
    private static boolean macUsable(byte[] m) {
        if (m == null || m.length < 6 || (m[0] & 1) != 0) {
            return false;
        }
        boolean zero = true;
        for (int i = 0; i < 6; i++) {
            if (m[i] != 0) {
                zero = false;
            }
        }
        boolean filler = m[0] == 0 && m[1] == 1 && m[2] == 2 && m[3] == 3 && m[4] == 4 && m[5] == 5;
        return !zero && !filler;
    }

    /** Bytes [skip, skip+len) of a file of the system folder, or null. */
    private static byte[] readSystemBytes(Context c, String name, int skip, int len) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return null;
        }
        java.io.InputStream in = null;
        try {
            Object f = fsCall(sys, "u", name);
            if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                return null;
            }
            in = (java.io.InputStream) fsCall(f, "h", c);
            long left = skip;
            while (left > 0) {
                long n = in.skip(left);
                if (n <= 0) {
                    if (in.read() < 0) {
                        return null;
                    }
                    n = 1;
                }
                left -= n;
            }
            byte[] b = new byte[len];
            int got = 0;
            int n;
            while (got < len && (n = in.read(b, got, len - got)) > 0) {
                got += n;
            }
            return got == len ? b : null;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** MAC stored in the real firmware (offset 0x36), or null when it is missing or just the filler. */
    private static byte[] firmwareMac(Context c) {
        if (is32()) {
            byte[] fixed = Fw32.fixedMac(c);
            if (fixed != null) {
                return fixed;
            }
        }
        byte[] m = readSystemBytes(c, "nds_firmware.bin", 0x36, 6);
        if (macUsable(m)) {
            return m;
        }
        m = readSystemBytes(c, "nds_mac.bin", 0, 6); // the stable one the core makes when the firmware has the filler
        return macUsable(m) ? m : null;
    }

    /** The MAC the console has (or will have) right now, or null when it is not known yet. */
    private static String macNow(Context c) {
        if (gameStarted) {
            try {
                String m = nativeConsoleMac();
                if (m != null && m.length() > 0) {
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        if (isSecond()) {
            byte[] m2 = mac2Now(c);
            return macUsable(m2) ? macText(m2) : null;
        }
        byte[] m = macIsGen(c) ? readUserMac(c) : firmwareMac(c);
        return macUsable(m) ? macText(m) : null;
    }

    private static CharSequence macRowLabel(Context c) {
        String mac = macNow(c);
        boolean gen = macIsGen(c);
        String sub = mac != null ? mac : (gen ? tr("Se generar\u00E1 al abrir el juego") : tr("Se leer\u00E1 del firmware al abrir el juego"));
        String kind = gen ? tr("Generada") : tr("Firmware");
        if (isSecond()) {
            String md = macMode2(c);
            kind = "gen".equals(md) ? tr("Generada propia") : "fw".equals(md) ? tr("Firmware") : tr("Como la instancia 1");
            if (mac == null) {
                sub = tr("Se definir\u00E1 al abrir el juego");
            }
        }
        sub += "  \u00B7  " + kind + (gameStarted ? tr("  \u00B7  Bloqueada (juego abierto)") : "");
        SpannableStringBuilder b = new SpannableStringBuilder("MAC\n" + sub);
        b.setSpan(new RelativeSizeSpan(0.72f), 4, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(muted(c)), 4, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    /** Called from the 120 ms loop: keeps the row's text and its enabled look up to date (text at most every 1.5 s). */
    private static void refreshMacRow(Activity a) {
        View v = a.findViewById(MAC_ROW_ID);
        if (!(v instanceof TextView)) {
            return;
        }
        TextView t = (TextView) v;
        t.setAlpha(gameStarted ? 0.45f : 1f);
        long now = System.currentTimeMillis();
        Object last = t.getTag(MAC_TAG);
        if (last instanceof Long && now - ((Long) last).longValue() < 1500L) {
            return;
        }
        t.setTag(MAC_TAG, Long.valueOf(now));
        CharSequence want = macRowLabel(a);
        if (!want.toString().contentEquals(t.getText().toString())) {
            t.setText(want);
        }
    }

    private static void macRowNow(Activity a) {
        try {
            View v = a.findViewById(MAC_ROW_ID);
            if (v != null) {
                v.setTag(MAC_TAG, Long.valueOf(0L));
            }
            refreshMacRow(a);
        } catch (Throwable ignored) {
        }
    }

    private static void macBlockedToast(Context c) {
        Toast.makeText(c, tr("La MAC no se puede cambiar con un juego abierto. Cierra el juego para cambiarla."),
                Toast.LENGTH_LONG).show();
    }

    private static void macChoice(final Activity a, LinearLayout box, final AlertDialog[] d, String title, String sub,
            boolean active, final Runnable action) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12));
        r.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(0x337C9CFF), round(a, card(a), 16), null));
        r.addView(label(a, (active ? "\u2713 " : "") + title, 16, active ? accent(a) : ink(a), true));
        r.addView(label(a, sub, 13, muted(a), false));
        r.setClickable(true);
        r.setFocusable(true);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d[0].dismiss();
                action.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(a, 8);
        box.addView(r, lp);
    }

    private static void macDialog2(final Activity a) {
        try {
            if (gameStarted) {
                macBlockedToast(a);
                return;
            }
            final String mode = macMode2(a);
            byte[] own = readMacFile(a, MAC2_USER);
            byte[] fw = firmwareMac(a);
            byte[] one = flipLast(mac1Base(a));
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(a, 20), dp(a, 20), dp(a, 20), dp(a, 4));
            box.addView(label(a, tr("MAC de la instancia 2"), 22, ink(a), true));
            String now = macNow(a);
            box.addView(label(a, tr("Ahora: ") + (now != null ? now : tr("se definir\u00E1 al abrir el juego")), 14, accent(a), false));
            TextView note = label(a, tr("Nunca coincide con la de la instancia 1: si fueran iguales, se cambia el \u00FAltimo bit. "
                    + "Se aplica al abrir el siguiente juego y no se puede cambiar con un juego abierto."), 12, muted(a), false);
            note.setPadding(0, dp(a, 6), 0, 0);
            box.addView(note);
            final AlertDialog[] d = new AlertDialog[1];
            macChoice(a, box, d, tr("Como la instancia 1"),
                    one != null ? macText(one) + tr(" (la de la instancia 1 con el \u00FAltimo bit invertido)")
                            : tr("La de la instancia 1 con el \u00FAltimo bit invertido"),
                    "inst1".equals(mode), new Runnable() {
                        public void run() {
                            setMacMode2(a, "inst1");
                            ensureMac2(a);
                            macRowNow(a);
                            Toast.makeText(a, tr("Se usar\u00E1 la MAC de la instancia 1 (con el \u00FAltimo bit invertido)"), Toast.LENGTH_LONG).show();
                        }
                    });
            macChoice(a, box, d, tr("MAC generada propia"),
                    macUsable(own) ? macText(own) : tr("Se crea una al elegirla"),
                    "gen".equals(mode), new Runnable() {
                        public void run() {
                            setMacMode2(a, "gen");
                            ensureMac2(a);
                            macRowNow(a);
                            byte[] m = readMacFile(a, MAC2_USER);
                            Toast.makeText(a, m != null ? tr("MAC generada: ") + macText(m) : tr("No se pudo guardar la MAC"),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
            macChoice(a, box, d, tr("Generar una MAC nueva"), tr("Cambia la MAC propia de la instancia 2 por otra aleatoria"),
                    false, new Runnable() {
                        public void run() {
                            byte[] mac = randomMac();
                            if (writeMacFile(a, MAC2_USER, mac)) {
                                setMacMode2(a, "gen");
                                ensureMac2(a);
                                macRowNow(a);
                                Toast.makeText(a, tr("Nueva MAC: ") + macText(mac), Toast.LENGTH_LONG).show();
                            } else {
                                info(a, tr("MAC de la instancia 2"), tr("No se pudo guardar la MAC en la carpeta del sistema de DraStic."));
                            }
                        }
                    });
            macChoice(a, box, d, tr("MAC del firmware"),
                    fw != null ? macText(fw) + tr(" (si la instancia 1 usa la misma, se invierte el \u00FAltimo bit)")
                            : tr("La que traiga el firmware; si trae la de relleno, el motor genera una fija"),
                    "fw".equals(mode), new Runnable() {
                        public void run() {
                            setMacMode2(a, "fw");
                            ensureMac2(a);
                            macRowNow(a);
                            Toast.makeText(a, tr("Se usar\u00E1 la MAC del firmware"), Toast.LENGTH_LONG).show();
                        }
                    });
            ScrollView scroll = new ScrollView(a);
            scroll.addView(box);
            d[0] = styled(builder(a).setView(scroll).setNegativeButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static void macDialog(final Activity a) {
        try {
            if (gameStarted) {
                macBlockedToast(a);
                return;
            }
            boolean gen = macIsGen(a);
            byte[] user = readUserMac(a);
            byte[] fw = firmwareMac(a);
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(a, 20), dp(a, 20), dp(a, 20), dp(a, 4));
            box.addView(label(a, tr("MAC de la consola"), 22, ink(a), true));
            String now = macNow(a);
            box.addView(label(a, tr("Ahora: ") + (now != null ? now : tr("se definir\u00E1 al abrir el juego")), 14, accent(a), false));
            TextView note = label(a, tr("Identifica tu consola en WFC, en el Wi-Fi local y entre las 2 instancias (la 2da usa la "
                    + "misma con el \u00FAltimo bit invertido). Se aplica al abrir el siguiente juego y no se puede cambiar "
                    + "con un juego abierto."), 12, muted(a), false);
            note.setPadding(0, dp(a, 6), 0, 0);
            box.addView(note);
            final AlertDialog[] d = new AlertDialog[1];
            macChoice(a, box, d, tr("MAC generada"),
                    macUsable(user) ? macText(user) + tr(" (la de este dispositivo)") : tr("Se crea una al elegirla (valor por defecto)"),
                    gen, new Runnable() {
                        public void run() {
                            setMacMode(a, true);
                            if (!macUsable(readUserMac(a))) {
                                writeUserMac(a, randomMac());
                            }
                            macRowNow(a);
                            byte[] m = readUserMac(a);
                            Toast.makeText(a, m != null ? tr("MAC generada: ") + macText(m) : tr("No se pudo guardar la MAC"),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
            macChoice(a, box, d, tr("Generar una MAC nueva"), tr("Cambia la MAC generada por otra aleatoria (prefijo 00:09:BF)"),
                    false, new Runnable() {
                        public void run() {
                            byte[] mac = randomMac();
                            if (writeUserMac(a, mac)) {
                                setMacMode(a, true);
                                macRowNow(a);
                                Toast.makeText(a, tr("Nueva MAC: ") + macText(mac), Toast.LENGTH_LONG).show();
                            } else {
                                info(a, tr("MAC de la consola"), tr("No se pudo guardar la MAC en la carpeta del sistema de DraStic."));
                            }
                        }
                    });
            macChoice(a, box, d, tr("MAC del firmware"),
                    fw != null ? macText(fw) + tr(" (si dos dispositivos usan el mismo firmware real, tendr\u00E1n la misma MAC)")
                            : tr("La que traiga el firmware; si trae la de relleno, el motor genera una fija"),
                    !gen, new Runnable() {
                        public void run() {
                            if (removeUserMac(a)) {
                                setMacMode(a, false);
                                macRowNow(a);
                                Toast.makeText(a, tr("Se usar\u00E1 la MAC del firmware"), Toast.LENGTH_LONG).show();
                            } else {
                                info(a, tr("MAC de la consola"), tr("No se pudo quitar la MAC generada."));
                            }
                        }
                    });
            ScrollView scroll = new ScrollView(a);
            scroll.addView(box);
            d[0] = styled(builder(a).setView(scroll).setNegativeButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- quitar los BIOS / firmware copiados ----

    private static void confirmRemoveFirmware(final Activity a) {
        try {
            styled(builder(a).setTitle(tr("Quitar BIOS y firmware"))
                    .setMessage(tr("Se borran de la carpeta fija de la app (Android/data/com.dsemu.drastic/files/firmware/) "
                            + "y tambi\u00E9n las copias antiguas de la carpeta system de DraStic:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\n"
                            + "nds_firmware.bin\ny la copia guardada del men\u00FA del DS (nds_firmware_boot.bin y .sync)\n\n"
                            + "La app dejar\u00E1 de usarlos y \"Usar Firmware y Bios\" pasa a NO. "
                            + "Tus archivos originales (los que elegiste) no se tocan. Si DraStic necesita sus BIOS para jugar normal, "
                            + "te los pedir\u00E1 otra vez."))
                    .setPositiveButton(tr("Quitar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            info(a, tr("Quitar BIOS y firmware"), removeFirmware(a));
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    /** Deletes the DS-menu copy (settings changed inside the firmware) so the next boot starts from the real firmware. */
    private static void dropBootCopy(Context c) {
        File d = fwDir(c);
        Object sys = fsSystemDir();
        for (int i = 0; i < FW_BOOT_FILES.length; i++) {
            if (d != null) {
                deleteQuiet(new File(d, FW_BOOT_FILES[i]));
            }
            try {
                Object f = sys == null ? null : fsCall(sys, "u", FW_BOOT_FILES[i]);
                if (f != null && ((Boolean) fsCall(f, "c", c)).booleanValue()) {
                    fsCall(f, "n", c);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String removeFirmware(Context c) {
        setFirmwareFlag(c, false);
        markAutoAsked(c); // quitar BIOS es una decision explicita: no volver a ofrecer la copia solos
        dropBootCopy(c);
        File d = fwDir(c);
        Object sys = fsSystemDir();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < FW_FILES.length; i++) {
            if (d != null) {
                deleteQuiet(new File(d, FW_FILES[i]));
                deleteQuiet(new File(d, FW_FILES[i] + ".tmp"));
            }
            try {
                Object f = sys == null ? null : fsCall(sys, "u", FW_FILES[i]);
                if (f != null && ((Boolean) fsCall(f, "c", c)).booleanValue()) {
                    fsCall(f, "n", c);
                }
            } catch (Throwable ignored) {
            }
            boolean gone = fwFileSize(c, FW_FILES[i]) < 0 && (sys == null || fwSize(sys, c, FW_FILES[i]) < 0);
            sb.append(gone ? "\u2714 " : "\u2718 ").append(FW_FILES[i]).append(gone ? " quitado" : tr(" no se pudo borrar"))
                    .append('\n');
        }
        return sb.toString() + tr("\nUsar Firmware y Bios: NO");
    }

    // ======================= prueba WFC (punto de acceso virtual) =======================

    /** The core looks for this file when a game is loaded; the app creates it itself. */
    private File wfcFlag() {
        File dir = activity.getExternalFilesDir(null);
        return dir == null ? null : new File(dir, "wfc_infra.txt");
    }

    private boolean wfcTestOn() {
        File f = wfcFlag();
        return f != null && f.exists();
    }

    /** WFC dialog: only ACTIVADA / Desactivada (the "Personalizar DNS" row sits right below it in the menu). */
    private void wfcDialog() {
        final boolean on = wfcTestOn();
        final String[] items = { tr("Activado"), tr("Desactivado") };
        try {
            styled(withBack(builder(activity))
                    .setTitle(on ? tr("Conexi\u00F3n WFC") : tr("Conexi\u00F3n WFC\n\u26A0 WFC desactivado, no tendr\u00E1s conexi\u00F3n"))
                    .setSingleChoiceItems(items, on ? 0 : 1, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            dialog.dismiss();
                            if ((which == 0) != wfcTestOn()) {
                                toggleWfcTest();
                            }
                        }
                    })
                    .setNegativeButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- DNS preconfigurado por cada una de las 3 conexiones Wi-Fi del juego (system/nds_wfc_dns3.bin, 24 bytes) ----
    // El core lo aplica al firmware al abrir el juego: las 3 conexiones quedan con ese DNS (ver firmware.c).

    private static final String WFC_DNS_FILE = "nds_wfc_dns3.bin";
    private static final String[] WFC_NAMES = { "StarMe DNS", "Kaeru WFC", "Wiimmfi (WiiLink)", "WiiLink WFC", "AltWFC" };
    private static final String[][] WFC_DNS = {
        { "192.241.166.108", "0.0.0.0" },
        { "178.62.43.212", "1.1.1.1" },
        { "167.235.229.36", "0.0.0.0" },
        { "5.161.56.11", "0.0.0.0" },
        { "172.104.88.237", "1.1.1.1" },
    };

    private static byte[] ipBytes(String ip) {
        String[] p = ip.trim().split("\\.");
        if (p.length != 4) {
            return null;
        }
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!p[i].matches("[0-9]{1,3}")) {
                return null;
            }
            int v = Integer.parseInt(p[i]);
            if (v > 255) {
                return null;
            }
            b[i] = (byte) v;
        }
        return b;
    }

    private static String ipText(byte[] d, int off) {
        return (d[off] & 255) + "." + (d[off + 1] & 255) + "." + (d[off + 2] & 255) + "." + (d[off + 3] & 255);
    }

    private static byte[] readSysBytes(Context c, String name, int len) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return null;
        }
        java.io.InputStream in = null;
        try {
            Object f = fsCall(sys, "u", name);
            if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                return null;
            }
            in = (java.io.InputStream) fsCall(f, "h", c);
            byte[] b = new byte[len];
            int got = 0;
            int n;
            while (got < len && (n = in.read(b, got, len - got)) > 0) {
                got += n;
            }
            return got == len ? b : null;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean writeSysBytes(Context c, String name, byte[] data) {
        Object sys = fsSystemDir();
        if (sys == null) {
            return false;
        }
        java.io.OutputStream out = null;
        try {
            if (!((Boolean) fsCall(sys, "c", c)).booleanValue()) {
                fsCall(sys, "s", c);
            }
            Object dst = fsCall(sys, "u", name);
            if (((Boolean) fsCall(dst, "c", c)).booleanValue()) {
                fsCall(dst, "n", c);
            }
            fsCall(dst, "r", c);
            out = (java.io.OutputStream) fsCall(dst, "f", c);
            out.write(data, 0, data.length);
            out.flush();
            out.close();
            out = null;
            return java.util.Arrays.equals(readSysBytes(c, name, data.length), data);
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // 3 bloques de 8 bytes (DNS1 + DNS2), uno por conexi\u00F3n del juego; bloque en ceros = no tocar esa conexi\u00F3n.
    private byte[] wfcDnsAll() {
        byte[] d = readSysBytes(activity, WFC_DNS_FILE, 24);
        return d != null ? d : new byte[24];
    }

    private static final String WFC_EMPTY_FILE = "nds_wfc_empty.bin"; // 3 bytes, one per connection: 1 = leave it empty (only "Drastic")

    private byte[] wfcEmptyAll() {
        byte[] d = readSysBytes(activity, WFC_EMPTY_FILE, 3);
        return d != null ? d : new byte[3];
    }

    private boolean slotEmpty(int slot) {
        return wfcEmptyAll()[slot] != 0;
    }

    private boolean storeWfcEmpty(byte[] em) {
        boolean ok = (em[0] | em[1] | em[2]) != 0 ? writeSysBytes(activity, WFC_EMPTY_FILE, em) : removeMacFile(activity, WFC_EMPTY_FILE);
        wfcSync32(activity);
        return ok;
    }

    private static boolean slotSet(byte[] all, int slot) {
        int o = slot * 8;
        return (all[o] | all[o + 1] | all[o + 2] | all[o + 3]) != 0;
    }

    private static byte[] slotPair(byte[] all, int slot) {
        byte[] r = new byte[8];
        System.arraycopy(all, slot * 8, r, 0, 8);
        return r;
    }

    /** Preset name, "Personalizado", or null when that connection has no DNS chosen. */
    private static String slotName(byte[] all, int slot) {
        if (!slotSet(all, slot)) {
            return null;
        }
        byte[] p = slotPair(all, slot);
        for (int i = 0; i < WFC_NAMES.length; i++) {
            if (java.util.Arrays.equals(p, dnsPair(WFC_DNS[i][0], WFC_DNS[i][1]))) {
                return WFC_NAMES[i];
            }
        }
        return "Personalizado";
    }

    private static final String WFC_NAMES_FILE = "nds_wfc_names.bin"; // 3 x 64 bytes: [len][UTF-8], one per connection

    /** Names the user gave to the custom DNS of each connection (null = no name). */
    private String[] wfcCustomNames() {
        String[] r = new String[3];
        byte[] d = readSysBytes(activity, WFC_NAMES_FILE, 192);
        if (d == null) {
            return r;
        }
        for (int i = 0; i < 3; i++) {
            int len = d[i * 64] & 255;
            if (len > 0 && len <= 63) {
                try {
                    r[i] = new String(d, i * 64 + 1, len, "UTF-8");
                } catch (Throwable ignored) {
                }
            }
        }
        return r;
    }

    /** Saves the names of the connections that hold a custom DNS; the rest are forgotten. */
    private boolean storeWfcCustomNames(byte[] all, String[] names) {
        byte[] d = new byte[192];
        boolean any = false;
        for (int i = 0; i < 3; i++) {
            String nm = names[i] == null ? "" : names[i].trim();
            if (nm.length() > 0 && slotSet(all, i) && "Personalizado".equals(slotName(all, i))) {
                try {
                    byte[] b = nm.getBytes("UTF-8");
                    int len = Math.min(b.length, 63);
                    System.arraycopy(b, 0, d, i * 64 + 1, len);
                    d[i * 64] = (byte) len;
                    any = true;
                } catch (Throwable ignored) {
                }
            }
        }
        return any ? writeSysBytes(activity, WFC_NAMES_FILE, d) : removeMacFile(activity, WFC_NAMES_FILE);
    }

    /** Preset name, the name the user gave to a custom DNS, "Personalizado", or null when the connection has no DNS. */
    private String slotLabel(byte[] all, int slot) {
        String n = slotName(all, slot);
        if (n != null && "Personalizado".equals(n)) {
            String cn = wfcCustomNames()[slot];
            return cn != null ? cn : tr("Personalizado");
        }
        return n;
    }

    private String slotText(byte[] all, int slot) {
        if (slotEmpty(slot)) {
            return tr("Vac\u00EDo (sin datos)");
        }
        String n = slotLabel(all, slot);
        if (n == null) {
            return tr("Ninguno (usa la conexi\u00F3n dentro del juego)");
        }
        return n + tr(" (DNS 1: ") + ipText(all, slot * 8) + tr(", DNS 2: ") + ipText(all, slot * 8 + 4) + ")";
    }

    private String wfcDnsSummary() {
        byte[] all = wfcDnsAll();
        return tr("Conexi\u00F3n 1: ") + slotText(all, 0) + tr("\nConexi\u00F3n 2: ") + slotText(all, 1)
                + tr("\nConexi\u00F3n 3: ") + slotText(all, 2);
    }

    private static byte[] dnsPair(String a, String b) {
        byte[] x = ipBytes(a);
        byte[] y = ipBytes(b);
        if (x == null || y == null) {
            return null;
        }
        byte[] r = new byte[8];
        System.arraycopy(x, 0, r, 0, 4);
        System.arraycopy(y, 0, r, 4, 4);
        return r;
    }

    private static int slotOf(byte[] all, byte[] pair) {
        for (int i = 0; i < 3; i++) {
            if (slotSet(all, i) && java.util.Arrays.equals(slotPair(all, i), pair)) {
                return i;
            }
        }
        return -1;
    }

    private static int freeSlot(byte[] all) {
        for (int i = 0; i < 3; i++) {
            if (!slotSet(all, i)) {
                return i;
            }
        }
        return -1;
    }

    private static int usedSlots(byte[] all) {
        int n = 0;
        for (int i = 0; i < 3; i++) {
            if (slotSet(all, i)) {
                n++;
            }
        }
        return n;
    }

    private boolean storeWfcDns(byte[] all) {
        boolean ok = storeWfcDnsFile(all);
        wfcSync32(activity);
        return ok;
    }

    private boolean storeWfcDnsFile(byte[] all) {
        return usedSlots(all) > 0 ? writeSysBytes(activity, WFC_DNS_FILE, all) : removeMacFile(activity, WFC_DNS_FILE);
    }

    /** Result message; "Elegir otro" goes back to the server list so up to 3 can be picked one after another. */
    private void wfcDnsInfo(String text) {
        wfcDnsInfo(text, true);
    }

    private void wfcDnsInfo(String text, boolean restartNote) {
        try {
            styled(builder(activity).setTitle(tr("Servidor DNS")).setMessage(text
                    + (restartNote ? tr("\n\nCierra el emulador o reinicia el juego por completo para que se aplique.") : ""))
                    .setPositiveButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) { wfcDnsDialog(); }
                    })
                    .setOnCancelListener(new DialogInterface.OnCancelListener() {
                        public void onCancel(DialogInterface dialog) { wfcDnsDialog(); }
                    })
                    .setNegativeButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private void wfcDnsFull() {
        wfcDnsInfo(tr("Las 3 conexiones est\u00E1n ocupadas:\n") + wfcDnsSummary()
                + tr("\n\nPara elegir otro, toca un servidor ya elegido (libera su conexi\u00F3n) o usa \"Quitar una conexi\u00F3n\"."));
    }

    /** Puts a server in the first free slot (max 3). toggle: tapping an already chosen preset frees its slot. */
    private void wfcDnsAdd(byte[] pair, String label, boolean toggle) {
        byte[] all = wfcDnsAll();
        int have = slotOf(all, pair);
        if (have >= 0) {
            if (!toggle) {
                wfcDnsInfo(label + tr(" ya est\u00E1 en la Conexi\u00F3n ") + (have + 1) + ".\n\n" + wfcDnsSummary());
                return;
            }
            System.arraycopy(new byte[8], 0, all, have * 8, 8);
            if (!storeWfcDns(all)) {
                messageBack(tr("Servidor DNS"), tr("No se pudo guardar. Revisa que la carpeta de datos de DraStic est\u00E9 accesible."));
                return;
            }
            wfcDnsInfo(tr("Conexi\u00F3n ") + (have + 1) + tr(" liberada (") + label + ").\n\n" + wfcDnsSummary());
            return;
        }
        int f = freeSlot(all);
        if (f < 0) {
            wfcDnsFull();
            return;
        }
        System.arraycopy(pair, 0, all, f * 8, 8);
        if (!storeWfcDns(all)) {
            messageBack(tr("Servidor DNS"), tr("No se pudo guardar. Revisa que la carpeta de datos de DraStic est\u00E9 accesible."));
            return;
        }
        StringBuilder sb = new StringBuilder(tr("Conexi\u00F3n ") + (f + 1) + tr(" asignada a ") + label + ".");
        for (int i = 0; i < 3; i++) {
            if (i != f && slotSet(all, i)) {
                sb.append(tr("\nLa Conexi\u00F3n ")).append(i + 1).append(tr(" ya estaba ocupada por ")).append(slotLabel(all, i)).append(".");
            }
        }
        wfcDnsInfo(sb.toString() + "\n\n" + wfcDnsSummary());
    }

    private static final String WFC_WIPE_FILE = "nds_wfc_wipe.bin";
    private static final String GAME_FW_BOOT = "nds_firmware_boot.bin";
    private static final String GAME_FW_MODIFIED = "nds_firmware_modified.bin";
    private static final int GAME_FW_SIZE = 262144;

    /** The game's own firmware image (where its 3 Wi-Fi connections live), or null when it was never created. */
    private byte[] gameFirmware() {
        byte[] b = engineAvailable() ? readSysBytes(activity, GAME_FW_BOOT, GAME_FW_SIZE) : null;
        return b != null ? b : readSysBytes(activity, GAME_FW_MODIFIED, GAME_FW_SIZE);
    }

    private static boolean gameSlotSet(byte[] fw, int slot) {
        int o = 0x3FA00 + slot * 0x100;
        return fw[o + 0x40] != 0 && (fw[o + 0xE7] & 255) != 0xFF;
    }

    private static boolean gameSlotHasDns(byte[] fw, int slot) {
        int o = 0x3FA00 + slot * 0x100 + 0xC8;
        for (int i = 0; i < 8; i++) {
            if (fw[o + i] != 0) {
                return true;
            }
        }
        return false;
    }

    private static String gameSlotText(byte[] fw, int slot) {
        if (fw == null) {
            return tr("no se pudo leer (abre el juego una vez)");
        }
        if (!gameSlotSet(fw, slot)) {
            return tr("sin configurar");
        }
        int o = 0x3FA00 + slot * 0x100;
        if (!gameSlotHasDns(fw, slot)) {
            return tr("sin DNS (0.0.0.0)");
        }
        return tr("DNS 1: ") + ipText(fw, o + 0xC8) + tr(", DNS 2: ") + ipText(fw, o + 0xCC);
    }

    /** What the app has chosen and what the game itself has saved, each line tagged. */
    private void wfcDnsView() {
        byte[] all = wfcDnsAll();
        byte[] fw = gameFirmware();
        StringBuilder sb = new StringBuilder(tr("DNS elegidos en la app:\n"));
        for (int i = 0; i < 3; i++) {
            sb.append(tr("Conexi\u00F3n ")).append(i + 1).append(": ").append(slotText(all, i)).append("\n");
        }
        sb.append(tr("\nDNS dentro del juego:\n"));
        for (int i = 0; i < 3; i++) {
            sb.append(tr("Conexi\u00F3n ")).append(i + 1).append(": ").append(gameSlotText(fw, i))
                    .append(tr(" (dentro del juego)\n"));
        }
        sb.append(tr("\nLo de \"dentro del juego\" es lo que el juego tiene guardado en su configuraci\u00F3n Wi-Fi."));
        wfcDnsInfo(sb.toString(), false);
    }

    /** Erases the DNS stored inside the game for the chosen connections (mask bit 0..2) and the app's choice for them. */
    /** Makes the core erase DNS 1/2 inside the game for the connections of the mask (bit 0..2) once, on the next open or restart. */
    private boolean wfcWriteWipeToken(int mask) {
        boolean ok = wfcWriteWipeTokenFile(mask);
        wfcSync32(activity);
        return ok;
    }

    private boolean wfcWriteWipeTokenFile(int mask) {
        long t = System.nanoTime() ^ System.currentTimeMillis();
        byte[] token = new byte[8];
        token[0] = (byte) t;
        token[1] = (byte) (t >> 8);
        token[2] = (byte) (t >> 16);
        token[3] = (byte) (t >> 24);
        if (token[0] == 0 && token[1] == 0 && token[2] == 0 && token[3] == 0) {
            token[0] = 1;
        }
        token[4] = (byte) mask;
        return writeSysBytes(activity, WFC_WIPE_FILE, token);
    }

    private void wfcGameWipe(final int mask) {
        byte[] all = wfcDnsAll();
        byte[] em = wfcEmptyAll();
        for (int i = 0; i < 3; i++) {
            if ((mask & (1 << i)) != 0) {
                java.util.Arrays.fill(all, i * 8, i * 8 + 8, (byte) 0);
                em[i] = 0;
            }
        }
        storeWfcEmpty(em);
        if (!storeWfcDns(all) || !wfcWriteWipeToken(mask)) {
            messageBack(tr("Servidor DNS"), tr("No se pudo guardar. Revisa que la carpeta de datos de DraStic est\u00E9 accesible."));
            return;
        }
        wfcDnsInfo(tr("Listo: el DNS de esa conexi\u00F3n dentro del juego se borrar\u00E1 al abrir o reiniciar el juego, y tambi\u00E9n se quit\u00F3 de la lista de la app.\n\n"
                + "Cierra el emulador o reinicia el juego por completo."));
    }

    private void wfcGameWipeConfirm(final int mask, String what) {
        try {
            styled(backOnCancel(builder(activity), toGameDns).setTitle(tr("Borrar DNS del juego"))
                    .setMessage(tr("Se borrar\u00E1 el DNS 1 y el DNS 2 de ") + what + tr(" dentro del juego (quedan en 0.0.0.0) "
                            + "y tambi\u00E9n se quitar\u00E1n de los servidores elegidos aqu\u00ED.\n\n"
                            + "Se aplica al abrir o reiniciar el juego: cierra el emulador o reinicia el juego por completo."))
                    .setPositiveButton(tr("Borrar"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) { wfcGameWipe(mask); }
                    })
                    .setNegativeButton(tr("Cancelar"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) { wfcGameDnsDialog(); }
                    }).create());
        } catch (Throwable ignored) {
        }
    }

    /** Lists the game's 3 connections with the DNS saved inside; tap one to erase just that one. */
    private void wfcGameDnsDialog() {
        final byte[] fw = gameFirmware();
        final String[] items = new String[4];
        for (int i = 0; i < 3; i++) {
            items[i] = tr("Conexi\u00F3n ") + (i + 1) + tr(" (dentro del juego): ") + gameSlotText(fw, i);
        }
        items[3] = tr("Borrar las 3 conexiones");
        try {
            styled(backOnCancel(builder(activity), toDns).setTitle(tr("Borrar DNS dentro del juego"))
                    .setItems(items, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            if (which == 3) {
                                wfcGameWipeConfirm(7, tr("las 3 conexiones"));
                            } else if (fw == null || !gameSlotSet(fw, which) || !gameSlotHasDns(fw, which)) {
                                wfcDnsInfo(tr("La Conexi\u00F3n ") + (which + 1) + tr(" no tiene ning\u00FAn DNS guardado dentro del juego."));
                            } else {
                                wfcGameWipeConfirm(1 << which, tr("la Conexi\u00F3n ") + (which + 1));
                            }
                        }
                    })
                    .setNegativeButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) { wfcDnsDialog(); }
                    }).create());
        } catch (Throwable ignored) {
        }
    }

    private static void styleSpinnerText(View v, int color) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            t.setTextColor(color);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
    }

    private void dnsToolRow(LinearLayout box, final AlertDialog[] d, String text, final Runnable action) {
        TextView t = label(activity, text, 15, accent(activity), true);
        t.setPadding(dp(activity, 4), dp(activity, 12), dp(activity, 4), dp(activity, 12));
        t.setClickable(true);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                d[0].dismiss();
                action.run();
            }
        });
        box.addView(t);
    }

    /** Slot 1, 2 and 3, each with its own selector: Ninguno (default), the 5 servers or Personalizado. */
    private void wfcDnsDialog() {
        final byte[] all = wfcDnsAll();
        final int n = WFC_NAMES.length;
        // 0 = Vacio (solo Drastic), 1 = Ninguno, 2..n+1 = servidores de la lista, n+2 = Personalizado
        final String[] opts = new String[n + 3];
        opts[0] = tr("Vac\u00EDo (sin datos)");
        opts[1] = tr("Ninguno (usa la conexi\u00F3n dentro del juego)");
        for (int i = 0; i < n; i++) {
            opts[i + 2] = WFC_NAMES[i] + "  (" + WFC_DNS[i][0] + ")";
        }
        opts[n + 2] = tr("Personalizado...");
        final byte[] emptyNow = wfcEmptyAll();
        final int inkc = ink(activity);
        final android.widget.Spinner[] sp = new android.widget.Spinner[3];
        final EditText[] one = new EditText[3];
        final EditText[] two = new EditText[3];
        final EditText[] nameEt = new EditText[3];
        final String[] savedNames = wfcCustomNames();
        final android.text.InputFilter ipChars = new android.text.InputFilter() {
            public CharSequence filter(CharSequence src, int st, int en, Spanned dst, int ds, int de) {
                StringBuilder o = new StringBuilder();
                for (int k = st; k < en; k++) {
                    char ch = src.charAt(k);
                    if ((ch >= '0' && ch <= '9') || ch == '.') {
                        o.append(ch);
                    }
                }
                return o.length() == en - st ? null : o.toString();
            }
        };
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, dp(activity, 4));
        box.addView(label(activity, tr("Elige un DNS para cada conexi\u00F3n. \"Ninguno\" deja el que ya tienes dentro del juego; si ya hab\u00EDas elegido uno aqu\u00ED, se borra al reiniciar."),
                13, muted(activity), false));
        box.addView(label(activity, tr("\"Vac\u00EDo\" deja la conexi\u00F3n solo con el nombre Drastic y todo lo dem\u00E1s en blanco. La X de cada conexi\u00F3n la pone en Vac\u00EDo."),
                13, muted(activity), false));
        box.addView(label(activity, tr("Si tienes problemas de conexi\u00F3n, usa una VPN."), 13, muted(activity), false));
        if (!wfcTestOn()) {
            box.addView(label(activity, tr("\u26A0 WFC desactivado, no tendr\u00E1s conexi\u00F3n"), 13,
                    dark(activity) ? 0xFFFF8A80 : 0xFFC62828, true));
        }
        for (int i = 0; i < 3; i++) {
            LinearLayout line = new LinearLayout(activity);
            line.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lpl = new LinearLayout.LayoutParams(-1, -2);
            lpl.topMargin = dp(activity, 14);
            box.addView(line, lpl);
            LinearLayout head = new LinearLayout(activity);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(android.view.Gravity.CENTER_VERTICAL);
            head.addView(label(activity, tr("Conexi\u00F3n ") + (i + 1), 15, inkc, true),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            final int slotIdx = i;
            TextView clear = new TextView(activity);
            clear.setText("\u2715");
            clear.setTextSize(18);
            clear.setTextColor(inkc);
            clear.setGravity(android.view.Gravity.CENTER);
            clear.setContentDescription(tr("Dejar esta conexi\u00F3n vac\u00EDa"));
            clear.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    sp[slotIdx].setSelection(0);
                }
            });
            head.addView(clear, new LinearLayout.LayoutParams(dp(activity, 44), dp(activity, 40)));
            line.addView(head, new LinearLayout.LayoutParams(-1, -2));
            sp[i] = new android.widget.Spinner(activity);
            android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(activity,
                    android.R.layout.simple_spinner_item, opts) {
                public View getView(int pos, View cv, ViewGroup parent) {
                    View v = super.getView(pos, cv, parent);
                    styleSpinnerText(v, inkc);
                    return v;
                }

                public View getDropDownView(int pos, View cv, ViewGroup parent) {
                    View v = super.getDropDownView(pos, cv, parent);
                    styleSpinnerText(v, inkc);
                    v.setAlpha(isEnabled(pos) ? 1f : 0.35f);
                    return v;
                }

                public boolean areAllItemsEnabled() {
                    return false;
                }

                /** A server of the list already chosen in another connection can't be picked again here. */
                public boolean isEnabled(int pos) {
                    if (pos < 2 || pos > n + 1) {
                        return true;
                    }
                    for (int k = 0; k < 3; k++) {
                        if (k != slotIdx && sp[k] != null && sp[k].getSelectedItemPosition() == pos) {
                            return false;
                        }
                    }
                    return true;
                }
            };
            ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            sp[i].setAdapter(ad);
            line.addView(sp[i], new LinearLayout.LayoutParams(-1, -2));

            final LinearLayout col = new LinearLayout(activity);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, 0, 0, 0);
            nameEt[i] = new EditText(activity);
            nameEt[i].setHint(tr("Nombre (opcional)"));
            nameEt[i].setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            nameEt[i].setSingleLine(true);
            nameEt[i].setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(20) });
            one[i] = new EditText(activity);
            one[i].setHint(tr("DNS 1 (primario)"));
            one[i].setInputType(InputType.TYPE_CLASS_PHONE);
            one[i].setFilters(new android.text.InputFilter[] { ipChars, new android.text.InputFilter.LengthFilter(15) });
            two[i] = new EditText(activity);
            two[i].setHint(tr("DNS 2 (vac\u00EDo = 0.0.0.0)"));
            two[i].setInputType(InputType.TYPE_CLASS_PHONE);
            two[i].setFilters(new android.text.InputFilter[] { ipChars, new android.text.InputFilter.LengthFilter(15) });
            col.addView(nameEt[i]);
            col.addView(one[i]);
            col.addView(two[i]);
            box.addView(col);

            String nm = slotName(all, i);
            int sel = 1;
            if (emptyNow[i] != 0) {
                sel = 0;
            } else if (nm != null) {
                sel = n + 2;
                for (int j = 0; j < n; j++) {
                    if (WFC_NAMES[j].equals(nm)) {
                        sel = j + 2;
                    }
                }
            }
            if (sel == n + 2) {
                one[i].setText(ipText(all, i * 8));
                two[i].setText(ipText(all, i * 8 + 4));
                if (savedNames[i] != null) {
                    nameEt[i].setText(savedNames[i]);
                }
            }
            sp[i].setSelection(sel);
            col.setVisibility(sel == n + 2 ? View.VISIBLE : View.GONE);
            sp[i].setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                public void onItemSelected(android.widget.AdapterView<?> parent, View v, int pos, long id) {
                    col.setVisibility(pos == n + 2 ? View.VISIBLE : View.GONE);
                }

                public void onNothingSelected(android.widget.AdapterView<?> parent) {
                }
            });
        }
        final AlertDialog[] d = new AlertDialog[1];
        View gap = new View(activity);
        box.addView(gap, new LinearLayout.LayoutParams(-1, dp(activity, 8)));
        dnsToolRow(box, d, tr("Ver DNS elegidos y los de dentro del juego"), new Runnable() {
            public void run() { wfcDnsView(); }
        });
        dnsToolRow(box, d, tr("Borrar DNS dentro del juego..."), new Runnable() {
            public void run() { wfcGameDnsDialog(); }
        });
        ScrollView sv = new ScrollView(activity);
        sv.addView(box);
        try {
            d[0] = styled(withBack(builder(activity)).setTitle(tr("Servidor DNS")).setView(sv)
                    .setPositiveButton(tr("Guardar"), null)
                    .setNegativeButton(tr("Cerrar"), null).create());
            d[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    byte[] now = new byte[24];
                    byte[] emptyMask = new byte[3];
                    String[] names = new String[3];
                    for (int i = 0; i < 3; i++) {
                        int pos = sp[i].getSelectedItemPosition();
                        if (pos == 0) {
                            emptyMask[i] = 1;
                            continue;
                        }
                        if (pos == 1) {
                            continue;
                        }
                        byte[] pair;
                        if (pos <= n + 1) {
                            pair = dnsPair(WFC_DNS[pos - 2][0], WFC_DNS[pos - 2][1]);
                        } else {
                            String a = one[i].getText().toString().trim();
                            String b2 = two[i].getText().toString().trim();
                            byte[] ip1 = ipBytes(a);
                            byte[] ip2 = ipBytes(b2.length() == 0 ? "0.0.0.0" : b2);
                            if (ip1 == null || (ip1[0] | ip1[1] | ip1[2] | ip1[3]) == 0) {
                                Toast.makeText(activity, tr("Conexi\u00F3n ") + (i + 1)
                                        + tr(": DNS 1 no es v\u00E1lido. Cada n\u00FAmero va de 0 a 255 (ej. 178.62.43.212) o elige Ninguno."),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            if (ip2 == null) {
                                Toast.makeText(activity, tr("Conexi\u00F3n ") + (i + 1)
                                        + tr(": DNS 2 no es v\u00E1lido. Cada n\u00FAmero va de 0 a 255 (ej. 1.1.1.1) o d\u00E9jalo vac\u00EDo."),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            pair = dnsPair(a, b2.length() == 0 ? "0.0.0.0" : b2);
                            names[i] = nameEt[i].getText().toString();
                        }
                        System.arraycopy(pair, 0, now, i * 8, 8);
                    }
                    for (int i = 0; i < 3; i++) {
                        for (int j = i + 1; j < 3; j++) {
                            if (slotSet(now, i) && slotSet(now, j)
                                    && java.util.Arrays.equals(slotPair(now, i), slotPair(now, j))) {
                                Toast.makeText(activity, tr("La Conexi\u00F3n ") + (i + 1) + tr(" y la Conexi\u00F3n ") + (j + 1)
                                        + tr(" tienen el mismo DNS. Cada conexi\u00F3n debe ser distinta."),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                        }
                    }
                    if (!storeWfcDns(now)) {
                        Toast.makeText(activity, tr("No se pudo guardar. Revisa la carpeta de datos de DraStic."),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    // De un DNS elegido a "Ninguno": el DNS que la app puso dentro del juego se borra al reiniciar
                    // (si no, se quedaba el anterior). "Vacio" ya lo borra por si solo.
                    int wipeMask = 0;
                    for (int i = 0; i < 3; i++) {
                        if (sp[i].getSelectedItemPosition() == 1 && slotSet(all, i)) {
                            wipeMask |= 1 << i;
                        }
                    }
                    if (wipeMask != 0 && !wfcWriteWipeToken(wipeMask)) {
                        Toast.makeText(activity, tr("No se pudo guardar. Revisa la carpeta de datos de DraStic."),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (!storeWfcEmpty(emptyMask)) {
                        Toast.makeText(activity, tr("No se pudo guardar. Revisa la carpeta de datos de DraStic."),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    storeWfcCustomNames(now, names);
                    d[0].dismiss();
                    wfcDnsInfo(tr("Guardado.\n\n") + wfcDnsSummary());
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void wfcDnsRemoveDialog() {
        final byte[] all = wfcDnsAll();
        final String[] items = new String[3];
        for (int i = 0; i < 3; i++) {
            items[i] = tr("Conexi\u00F3n ") + (i + 1) + ": " + slotText(all, i);
        }
        try {
            styled(backOnCancel(builder(activity), toDns).setTitle(tr("Quitar una conexi\u00F3n"))
                    .setItems(items, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            if (!slotSet(all, which)) {
                                wfcDnsInfo(tr("La Conexi\u00F3n ") + (which + 1) + tr(" ya estaba libre.\n\n") + wfcDnsSummary());
                                return;
                            }
                            byte[] now = wfcDnsAll();
                            System.arraycopy(new byte[8], 0, now, which * 8, 8);
                            if (!storeWfcDns(now)) {
                                messageBack(tr("Servidor DNS"), tr("No se pudo guardar."));
                            } else {
                                wfcDnsInfo(tr("Conexi\u00F3n ") + (which + 1) + tr(" liberada.\n\n") + wfcDnsSummary());
                            }
                        }
                    })
                    .setNegativeButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) { wfcDnsDialog(); }
                    }).create());
        } catch (Throwable ignored) {
        }
    }

    /** A slot can be written by hand when it is free or already holds a custom DNS (never one taken by a list server). */
    private static boolean customEditable(byte[] all, int slot) {
        return !slotSet(all, slot) || "Personalizado".equals(slotName(all, slot));
    }

    /** Three rows (Slot 1, 2, 3): DNS 1 + DNS 2 each. Slots used by list servers are shown but locked, so nothing collides. */
    private void wfcCustomDnsDialog() {
        final byte[] all = wfcDnsAll();
        final EditText[] one = new EditText[3];
        final EditText[] two = new EditText[3];
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);
        for (int i = 0; i < 3; i++) {
            TextView head = new TextView(activity);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            head.setTypeface(Typeface.DEFAULT_BOLD);
            head.setPadding(0, dp(activity, 10), 0, 0);
            if (customEditable(all, i)) {
                head.setText(tr("Conexi\u00F3n ") + (i + 1));
                box.addView(head);
                one[i] = new EditText(activity);
                one[i].setHint(tr("DNS 1 (primario)"));
                one[i].setInputType(InputType.TYPE_CLASS_PHONE);
                two[i] = new EditText(activity);
                two[i].setHint(tr("DNS 2 (secundario, vac\u00EDo = 0.0.0.0)"));
                two[i].setInputType(InputType.TYPE_CLASS_PHONE);
                if (slotSet(all, i)) {
                    one[i].setText(ipText(all, i * 8));
                    two[i].setText(ipText(all, i * 8 + 4));
                }
                box.addView(one[i]);
                box.addView(two[i]);
            } else {
                head.setText(tr("Conexi\u00F3n ") + (i + 1) + tr(": ocupada por ") + slotLabel(all, i) + tr(" (se cambia desde la lista)"));
                box.addView(head);
            }
        }
        ScrollView sv = new ScrollView(activity);
        sv.addView(box);
        try {
            styled(backOnCancel(builder(activity), toDns).setTitle(tr("DNS personalizado (hasta 3)")).setView(sv)
                    .setPositiveButton(tr("Guardar"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            byte[] now = wfcDnsAll();
                            for (int i = 0; i < 3; i++) {
                                if (one[i] == null) {
                                    continue;
                                }
                                String a = one[i].getText().toString().trim();
                                String b = two[i].getText().toString().trim();
                                if (a.length() == 0 && b.length() == 0) {
                                    System.arraycopy(new byte[8], 0, now, i * 8, 8);
                                    continue;
                                }
                                byte[] pair = dnsPair(a, b.length() == 0 ? "0.0.0.0" : b);
                                if (pair == null || (pair[0] | pair[1] | pair[2] | pair[3]) == 0) {
                                    message(tr("DNS personalizado"), tr("Conexi\u00F3n ") + (i + 1)
                                            + tr(": escribe direcciones v\u00E1lidas, por ejemplo 178.62.43.212."));
                                    return;
                                }
                                System.arraycopy(pair, 0, now, i * 8, 8);
                            }
                            for (int i = 0; i < 3; i++) {
                                for (int j = i + 1; j < 3; j++) {
                                    if (slotSet(now, i) && slotSet(now, j)
                                            && java.util.Arrays.equals(slotPair(now, i), slotPair(now, j))) {
                                        message(tr("DNS personalizado"), tr("El DNS ") + ipText(now, i * 8) + tr(" est\u00E1 repetido en la Conexi\u00F3n ")
                                                + (i + 1) + tr(" y la Conexi\u00F3n ") + (j + 1) + tr(". Cada conexi\u00F3n debe tener un DNS distinto."));
                                        return;
                                    }
                                }
                            }
                            if (!storeWfcDns(now)) {
                                messageBack(tr("Servidor DNS"), tr("No se pudo guardar. Revisa que la carpeta de datos de DraStic est\u00E9 accesible."));
                                return;
                            }
                            wfcDnsInfo(tr("DNS personalizado guardado.\n\n") + wfcDnsSummary());
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- prueba de conexi\u00F3n WFC: estado en vivo + consulta real al DNS elegido ----

    /** Asks the DNS server for nas.nintendowifi.net. Returns the A record (text) or an "error: ..." text. */
    private static String dnsLookup(String server) {
        DatagramSocket sock = null;
        try {
            String host = "nas.nintendowifi.net";
            java.io.ByteArrayOutputStream q = new java.io.ByteArrayOutputStream();
            q.write(0x4D); q.write(0x31);          // id
            q.write(0x01); q.write(0x00);          // recursion desired
            q.write(0); q.write(1); q.write(0); q.write(0); q.write(0); q.write(0); q.write(0); q.write(0);
            for (String part : host.split("\\.")) {
                q.write(part.length());
                q.write(part.getBytes("US-ASCII"));
            }
            q.write(0);
            q.write(0); q.write(1); q.write(0); q.write(1);   // type A, class IN
            byte[] out = q.toByteArray();
            sock = new DatagramSocket();
            sock.setSoTimeout(3000);
            sock.send(new DatagramPacket(out, out.length, InetAddress.getByName(server), 53));
            byte[] in = new byte[512];
            DatagramPacket r = new DatagramPacket(in, in.length);
            sock.receive(r);
            int len = r.getLength();
            if (len < 12 || in[0] != 0x4D || in[1] != 0x31) {
                return tr("error: respuesta no v\u00E1lida");
            }
            int rcode = in[3] & 15;
            int an = ((in[6] & 255) << 8) | (in[7] & 255);
            if (rcode != 0 || an == 0) {
                return tr("error: el servidor no conoce ese nombre");
            }
            int pos = 12;
            while (pos < len && in[pos] != 0) {        // skip question name
                pos += (in[pos] & 255) + 1;
            }
            pos += 5;                                   // zero + type + class
            for (int i = 0; i < an && pos + 12 <= len; i++) {
                if ((in[pos] & 0xC0) == 0xC0) {
                    pos += 2;
                } else {
                    while (pos < len && in[pos] != 0) {
                        pos += (in[pos] & 255) + 1;
                    }
                    pos++;
                }
                int type = ((in[pos] & 255) << 8) | (in[pos + 1] & 255);
                int rdlen = ((in[pos + 8] & 255) << 8) | (in[pos + 9] & 255);
                pos += 10;
                if (type == 1 && rdlen == 4 && pos + 4 <= len) {
                    return ipText(in, pos);
                }
                pos += rdlen;
            }
            return tr("error: sin direcci\u00F3n en la respuesta");
        } catch (java.net.SocketTimeoutException t) {
            return tr("error: el servidor no responde (3 s)");
        } catch (java.net.SocketException t) {
            return tr("error: el tel\u00E9fono no puede llegar a internet");
        } catch (Throwable t) {
            return "error: " + t.getClass().getSimpleName();
        } finally {
            if (sock != null) {
                sock.close();
            }
        }
    }

    private void wfcTest() {
        final boolean flag = wfcTestOn();
        final byte[] all = wfcDnsAll();
        final boolean online = wfcOnline();
        boolean refused = false;
        try {
            refused = nativeWfcRefused();
        } catch (Throwable ignored) {
            refused = (wfc32(-1) & 2) != 0; // 32 bits
        }
        final boolean refusedNow = refused;
        Toast.makeText(activity, tr("Probando DNS WFC..."), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                sb.append(flag ? tr("\u2713 Conexi\u00F3n WFC activada\n") : tr("\u2717 Conexi\u00F3n WFC desactivada (act\u00EDvala y reinicia)\n"));
                boolean anySet = false;
                for (int i = 0; i < 3; i++) {
                    if (slotEmpty(i)) {
                        sb.append(tr("\u2022 Conexi\u00F3n ")).append(i + 1).append(": ").append(tr("Vac\u00EDo (sin datos)")).append("\n");
                        continue;
                    }
                    if (!slotSet(all, i)) {
                        sb.append(tr("\u2022 Conexi\u00F3n ")).append(i + 1).append(tr(": libre\n"));
                        continue;
                    }
                    anySet = true;
                    String head = tr("Conexi\u00F3n ") + (i + 1) + ": " + slotLabel(all, i);
                    String lookup = dnsLookup(ipText(all, i * 8));
                    sb.append(lookup.startsWith("error") ? "\u2717 " : "\u2713 ").append(head).append("\n");
                }
                if (!anySet) {
                    sb.append(tr("\u2717 No hay ning\u00FAn DNS elegido en Servidor DNS\n"));
                }
                if (refusedNow) {
                    sb.append(tr("\u2717 El juego se mantiene sin conexi\u00F3n porque tiene trucos activados\n"));
                } else if (online) {
                    sb.append(tr("\u2713 El juego est\u00E1 conectado a WFC ahora mismo"));
                } else {
                    sb.append(tr("\u2022 El juego a\u00FAn no se ha conectado a WFC (abre el juego y usa su Conexi\u00F3n Wi-Fi Nintendo, o no est\u00E1 abierto)"));
                }
                activity.runOnUiThread(new Runnable() {
                    public void run() { messageBack(tr("Probar DNS WFC"), sb.toString()); }
                });
            }
        }).start();
    }

    private void toggleWfcTest() {
        String text;
        try {
            File f = wfcFlag();
            if (f == null) {
                text = tr("No se pudo acceder a la carpeta de la app.");
            } else if (f.exists()) {
                text = f.delete() ? tr("Conexi\u00F3n WFC desactivada.\n\nCierra el juego o el emulador y vuelve a abrirlo para que surta efecto.")
                        : tr("No se pudo desactivar.");
            } else {
                new FileOutputStream(f).close();
                text = tr("Conexi\u00F3n WFC activada.\n\nCierra el juego o el emulador y vuelve a abrirlo para que surta efecto. "
                        + "Entra al juego sin crear ninguna sala. Mientras est\u00E9 activada no funcionan los estados guardados.\n\n"
                        + "Tambi\u00E9n se desactivar\u00E1n los trucos y el modo r\u00E1pido.");
            }
        } catch (Throwable e) {
            text = tr("Error: ") + e;
        }
        messageBack(tr("Conexi\u00F3n WFC"), text);
    }

    // ======================= chat en todas las pantallas =======================

    /** DraStic creates its speed counter with the unformatted text "000.0%%/000.0%%" and only replaces it on the
     * first update, which may never come (counter hidden, or the other instance has focus). Start it empty. */
    private static void clearFpsPlaceholder(View v) {
        if (v instanceof TextView) {
            if ("000.0%%/000.0%%".equals(String.valueOf(((TextView) v).getText()))) {
                ((TextView) v).setText("");
            }
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                clearFpsPlaceholder(group.getChildAt(i));
            }
        }
    }

    private static Activity current;
    private static boolean installed;
    private static Application appRef;

    /** Called from DraSticApplication.onCreate: keeps the chat icon on whatever screen is visible. */
    public static void init(Application app) {
        Pokewalker.listen(app);
        if (installed) {
            return;
        }
        installed = true;
        appRef = app;
        crashLogInit(app);
        lifeInit(app);
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityResumed(Activity a) {
                lifeLog("act resumed " + actDesc(a) + " " + memInfo());
                current = a;
                blockCustomCheats(a);
                clearFpsPlaceholder(a.getWindow().getDecorView());
            }
            public void onActivityPaused(Activity a) {
                lifeLog("act paused " + actDesc(a));
                if (current == a) {
                    current = null;
                }
            }
            public void onActivityCreated(Activity a, Bundle b) {
                if (isGameScreen(a)) {
                    openGames++;
                }
                lifeLog("act created " + actDesc(a) + (b != null ? " conEstadoGuardado" : "") + " " + memInfo());
            }
            public void onActivityStarted(Activity a) { lifeLog("act started " + actDesc(a)); }
            public void onActivityStopped(Activity a) { lifeLog("act stopped " + actDesc(a)); }
            public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            public void onActivityDestroyed(Activity a) {
                if (isGameScreen(a) && openGames > 0) {
                    openGames--;
                }
                lifeLog("act destroyed " + actDesc(a));
            }
        });
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                if (current != null) {
                    lockFastForward(current);
                    addOptionRows(current);
                }
                ui.postDelayed(this, 120L);
            }
        });
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                if (current != null) {
                    lockUserButton(current);
                    lockStateRows(current);
                    guardStartGame(current);
                    lockFpsOverlay(current);
                    alignLoadState(current);
                    lockSysDir(current);
                    darkHeaderIcon(current);
                    addLicenseRow(current);
                    refreshMainMenu(current);
                    autoUpdateCheck(current);
                    lockContinue(current); // main screen: no "Continuar" while both instances are active
                    if (isSecond()) {
                        applySecondProfile(current);
                        tuneSaveMenu(current);
                        tuneSecondAudio(current);
                    }
                }
                ui.postDelayed(this, 300L);
            }
        });
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                if (current != null) {
                    if (isSecond() && !verifySecondLaunch(current)) {
                        ui.postDelayed(this, 1000L);
                        return;
                    }
                    watchRoom(current);
                    KeepAlive.sync(current);
                    chat(current);
                    announceNewRooms(current);
                    restoreRoom(current);
                    autoJoinFromLink(current);
                    updateSwitchButton(current);
                }
                startWifiLogWatch();
                samplePerf();
                ui.postDelayed(this, 1000L);
            }
        });
    }

    // ======================= registro de ciclo de vida (diagnostico de cierres) =======================

    private static String lifeFileName = "drastic_life_java.txt";
    private static volatile File lifeMirror;
    private static final StringBuilder lifePending = new StringBuilder();
    private static boolean lifeFlusher;

    private static String actDesc(Activity a) {
        try {
            return a.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(a))
                    + (a.isFinishing() ? " finishing" : "") + (a.isChangingConfigurations() ? " cambioConfig" : "");
        } catch (Throwable e) {
            return "?";
        }
    }

    /** System memory + Java heap, to tell a "killed for memory" case from a real crash. */
    private static String memInfo() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) appRef.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            Runtime rt = Runtime.getRuntime();
            return "memLibre=" + (mi.availMem >> 20) + "MB umbral=" + (mi.threshold >> 20) + "MB bajaMemoria=" + mi.lowMemory
                    + " heapJava=" + ((rt.totalMemory() - rt.freeMemory()) >> 20) + "/" + (rt.maxMemory() >> 20) + "MB";
        } catch (Throwable e) {
            return "mem=?";
        }
    }

    private static String exitReasonName(int r) {
        switch (r) {
            case 0: return "DESCONOCIDO";
            case 1: return "SALIDA_PROPIA";
            case 2: return "SENAL (kill)";
            case 3: return "POCA_MEMORIA (el sistema cerro la app)";
            case 4: return "CRASH_JAVA";
            case 5: return "CRASH_NATIVO";
            case 6: return "ANR (app no responde)";
            case 7: return "FALLO_INICIO";
            case 8: return "CAMBIO_PERMISOS";
            case 9: return "EXCESO_RECURSOS";
            case 10: return "PEDIDO_USUARIO";
            case 11: return "USUARIO_DETUVO";
            case 12: return "DEPENDENCIA_MURIO";
            case 13: return "OTRO";
            case 14: return "CONGELADO";
            case 15: return "CAMBIO_PAQUETE";
            case 16: return "PAQUETE_ACTUALIZADO";
            default: return "MOTIVO_" + r;
        }
    }

    /** Writes into the log why Android ended the previous process of this app (API 30+), once per exit. */
    private static void lifeLogPreviousExits(Application app) {
        if (!LOGS_ON) {
            return;
        }
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            java.util.List<android.app.ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(null, 0, 8);
            SharedPreferences sp = app.getSharedPreferences("drastic_life", Context.MODE_PRIVATE);
            String key = "lastExit_" + (isSecond() ? "b" : "main");
            long last = sp.getLong(key, 0L);
            long newest = last;
            for (int i = list.size() - 1; i >= 0; i--) {          // oldest first
                android.app.ApplicationExitInfo e = list.get(i);
                if (e.getTimestamp() <= last) {
                    continue;
                }
                lifeLog("EXIT PREVIO: pid=" + e.getPid() + " proceso=" + e.getProcessName()
                        + " motivo=" + exitReasonName(e.getReason()) + " estado=" + e.getStatus()
                        + " importancia=" + e.getImportance() + " rss=" + e.getRss() + "KB hora=" + e.getTimestamp()
                        + " desc=" + e.getDescription());
                if (e.getTimestamp() > newest) {
                    newest = e.getTimestamp();
                }
            }
            if (newest > last) {
                sp.edit().putLong(key, newest).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- por que se cerro un proceso: en DraStic/wfc_cierres.txt, solo con DraStic/wfc_logs.txt ----
    private static synchronized void crashWrite(Context c, String text) {
        File[] files = { new File("/storage/emulated/0/DraStic/wfc_cierres.txt"),
                c.getExternalFilesDir(null) == null ? null : new File(c.getExternalFilesDir(null), "wfc_cierres.txt") };
        for (File f : files) {
            if (f == null) {
                continue;
            }
            try {
                FileOutputStream o = new FileOutputStream(f, f.length() < 300 * 1024);
                o.write(text.getBytes("UTF-8"));
                o.close();
                return;
            } catch (Throwable ignored) {
                // sin permiso en esa carpeta: se prueba la siguiente
            }
        }
    }

    private static String crashStamp() {
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
    }

    private static void crashLogInit(final Application app) {
        if (!LOGS_ON) {   // sin DraStic/wfc_logs.txt no se crea wfc_cierres.txt
            return;
        }
        try {
            final String who = (isSecond() ? "instancia 2" : "instancia 1") + " pid=" + android.os.Process.myPid();
            final Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                public void uncaughtException(Thread t, Throwable e) {
                    try {
                        crashWrite(app, crashStamp() + " ERROR JAVA " + who + " hilo=" + t.getName() + "\n"
                                + android.util.Log.getStackTraceString(e) + "\n");
                    } catch (Throwable ignored) {
                    }
                    if (before != null) {
                        before.uncaughtException(t, e);
                    }
                }
            });
            new Thread(new Runnable() {
                public void run() {
                    // unos segundos despues: el permiso de archivos ya esta concedido
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException ignored) {
                    }
                    crashWrite(app, crashStamp() + " arranca " + who + " Android sdk=" + Build.VERSION.SDK_INT + " registro=2\n");
                    crashPreviousExits(app);
                }
            }, "DraSticCierres").start();
            watchJavaHeap(app, who);
        } catch (Throwable ignored) {
        }
    }

    /** Cuando la memoria de Java da un salto, anota que estaban haciendo los hilos (maximo 15 veces). */
    private static void watchJavaHeap(final Context app, final String who) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                long mark = 100;
                int left = 15;
                while (left > 0) {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        Runtime r = Runtime.getRuntime();
                        long used = (r.totalMemory() - r.freeMemory()) >> 20;
                        if (used < mark) {
                            // despues de una limpieza se vuelve a vigilar desde abajo
                            mark = Math.max(100, Math.min(mark, used + 80));
                            continue;
                        }
                        mark = used + 80;
                        left--;
                        StringBuilder sb = new StringBuilder();
                        sb.append("JAVA ").append(crashStamp()).append(' ').append(who)
                                .append(" usada=").append(used).append("MB maximo=").append(r.maxMemory() >> 20).append("MB\n");
                        for (java.util.Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                            Thread th = e.getKey();
                            StackTraceElement[] st = e.getValue();
                            if (th == Thread.currentThread() || th.getState() != Thread.State.RUNNABLE || st.length == 0
                                    || "nativePollOnce".equals(st[0].getMethodName())) {
                                continue;
                            }
                            sb.append("  hilo ").append(th.getName()).append('\n');
                            for (int i = 0; i < st.length && i < 14; i++) {
                                sb.append("    ").append(st[i]).append('\n');
                            }
                        }
                        crashWrite(app, sb.toString());
                    } catch (Throwable ignored) {
                        // sin memoria para anotar: se intenta en la siguiente vuelta
                    }
                }
            }
        }, "DraSticMemoria");
        t.setDaemon(true);
        t.start();
    }

    /** Android 11+: el sistema guarda por que termino cada proceso (se usa reflexion). */
    private static void crashPreviousExits(Context c) {
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            Object am = c.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<?> list = (java.util.List<?>) am.getClass()
                    .getMethod("getHistoricalProcessExitReasons", String.class, int.class, int.class)
                    .invoke(am, null, 0, 16);
            SharedPreferences sp = c.getSharedPreferences(isSecond() ? "crash_b" : "crash_main", Context.MODE_PRIVATE);
            long last = sp.getLong("last", 0L);
            long newest = last;
            for (int i = list.size() - 1; i >= 0; i--) {          // primero los mas antiguos
                Object e = list.get(i);
                long when = (Long) exitValue(e, "getTimestamp");
                saveFullTrace(e);   // tambien de cierres ya anotados, si Android aun la conserva
                writeCrashSummary(c, sp, e);
                if (when <= last) {
                    continue;
                }
                newest = Math.max(newest, when);
                StringBuilder sb = new StringBuilder();
                sb.append("CIERRE ").append(new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                                .format(new java.util.Date(when)))
                        .append(" pid=").append(exitValue(e, "getPid"))
                        .append(" proceso=").append(exitValue(e, "getProcessName"))
                        .append(" motivo=").append(exitValue(e, "getReason"))
                        .append(" estado=").append(exitValue(e, "getStatus"))
                        .append(" memoria=").append(exitValue(e, "getRss")).append("KB")
                        .append(" detalle=").append(exitValue(e, "getDescription")).append('\n');
                crashTrace(e, sb);
                crashWrite(c, sb.toString());
            }
            sp.edit().putLong("last", newest).apply();
        } catch (Throwable t) {
            crashWrite(c, "no se pudo leer los cierres anteriores: " + t + "\n");
        }
    }

    private static Object exitValue(Object info, String getter) throws Exception {
        return Class.forName("android.app.ApplicationExitInfo").getMethod(getter).invoke(info);
    }

    /** Fallo nativo: lo importante, dentro de wfc_cierres.txt (una vez por cierre). */
    private static void writeCrashSummary(Context c, SharedPreferences sp, Object info) {
        try {
            if ((Integer) exitValue(info, "getReason") != 5) {
                return;
            }
            String key = "res_" + exitValue(info, "getTimestamp");
            if (sp.getBoolean(key, false)) {
                return;
            }
            java.io.InputStream in = (java.io.InputStream) exitValue(info, "getTraceInputStream");
            if (in == null) {
                return;
            }
            try {
                crashWrite(c, "RESUMEN pid=" + exitValue(info, "getPid") + "\n" + Tombstone.summary(in));
            } finally {
                in.close();
            }
            sp.edit().putBoolean(key, true).apply();
        } catch (Throwable t) {
            crashWrite(c, "RESUMEN fallido: " + t + "\n");
        }
    }

    /** Fallo nativo: copia sin recortar en DraStic/cierre_PID.pb (senal, direccion, hilo que fallo y mapa de memoria). */
    private static void saveFullTrace(Object info) {
        try {
            if ((Integer) exitValue(info, "getReason") != 5) {   // 5 = REASON_CRASH_NATIVE
                return;
            }
            File out = new File("/storage/emulated/0/DraStic/cierre_" + exitValue(info, "getPid") + ".pb");
            if (out.length() > 0) {
                return;
            }
            java.io.InputStream in = (java.io.InputStream) exitValue(info, "getTraceInputStream");
            if (in == null) {
                return;
            }
            try {
                FileOutputStream o = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[16384];
                    int n, total = 0;
                    while ((n = in.read(buf)) > 0 && total < 4 * 1024 * 1024) {
                        o.write(buf, 0, n);
                        total += n;
                    }
                } finally {
                    o.close();
                }
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Traza de un fallo nativo o bloqueo: se guardan solo los trozos de texto (funciones, librerias, senal). */
    private static void crashTrace(Object info, StringBuilder sb) {
        try {
            java.io.InputStream in = (java.io.InputStream) exitValue(info, "getTraceInputStream");
            if (in == null) {
                return;
            }
            StringBuilder word = new StringBuilder();
            int total = 0;
            int kept = 0;
            int b;
            java.io.BufferedInputStream bin = new java.io.BufferedInputStream(in);
            while (total++ < 400000 && kept < 6000 && (b = bin.read()) >= 0) {
                if (b >= 32 && b < 127) {
                    word.append((char) b);
                    continue;
                }
                if (word.length() >= 4) {
                    sb.append("  ").append(word).append('\n');
                    kept += word.length();
                }
                word.setLength(0);
            }
            bin.close();
        } catch (Throwable ignored) {
        }
    }

    /** 32 y 64 bits: el motor nativo anota en la carpeta de la app; aqui se copia a DraStic/logs. */
    private static void mirrorNativeLog(Application app) {
        try {
            File base = app.getExternalFilesDir(null);
            if (base == null) {
                return;
            }
            File mark = new File(base, "wfc_logs_on");
            if (!LOGS_ON) {
                mark.delete();
                return;
            }
            String n = isSecond() ? "_2.txt" : ".txt";
            // 64 bits conserva su nombre; el de 32 se copia como wfc_eventos(_2).txt
            final String[] names = {"wfc_eventos64" + n, "wfc_eventos" + n};
            final File[] srcs = {new File(base, "wfc_eventos64" + n), new File(base, "wfc_eventos32" + n)};
            for (File src : srcs) {
                src.delete();                                      // el de la vez anterior
            }
            mark.createNewFile();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    long[] done = new long[srcs.length];
                    while (true) {
                        try {
                            Thread.sleep(2000L);
                        } catch (InterruptedException e) {
                            return;
                        }
                        for (int i = 0; i < srcs.length; i++) {
                            try {
                                long len = srcs[i].length();
                                if (len <= done[i]) {
                                    continue;
                                }
                                byte[] b = new byte[(int) Math.min(len - done[i], 100000L)];
                                java.io.RandomAccessFile in = new java.io.RandomAccessFile(srcs[i], "r");
                                try {
                                    in.seek(done[i]);
                                    in.readFully(b);
                                } finally {
                                    in.close();
                                }
                                done[i] += b.length;
                                diagWrite(names[i], new String(b, "UTF-8"));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "DraSticNativeLog");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void lifeInit(Application app) {
        mirrorNativeLog(app);
        if (!LOGS_ON) {
            return;
        }
        try {
            lifeFileName = isSecond() ? "drastic_life_java_2.txt" : "drastic_life_java.txt";
            File base = app.getExternalFilesDir(null);
            if (base == null) {
                base = app.getFilesDir();
            }
            String mirrorName = isSecond() ? "drastic_life_mirror_2.txt" : "drastic_life_mirror.txt";
            File f = new File(base, mirrorName);
            if (f.length() > 200 * 1024) {                         // rotate
                File old = new File(base, mirrorName + ".old");
                old.delete();
                f.renameTo(old);
                f = new File(base, mirrorName);
            }
            long len = f.length();
            if (len > 0) {                                         // carry the previous tail into the DraStic/logs copy
                long skip = Math.max(0L, len - 40000L);
                FileInputStream in = new FileInputStream(f);
                try {
                    long done = 0;
                    while (done < skip) {
                        long k = in.skip(skip - done);
                        if (k <= 0) {
                            break;
                        }
                        done += k;
                    }
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                    }
                    String prev = bo.toString("UTF-8");
                    if (skip > 0) {
                        int nl = prev.indexOf('\n');
                        if (nl >= 0) {
                            prev = prev.substring(nl + 1);
                        }
                    }
                    synchronized (lifePending) {
                        lifePending.append(prev);
                    }
                } finally {
                    in.close();
                }
            }
            lifeMirror = f;
        } catch (Throwable ignored) {
        }
        lifeLog("=== proceso nuevo: " + (isSecond() ? ":b" : "principal") + " sdk=" + Build.VERSION.SDK_INT
                + " modelo=" + Build.MODEL + " " + memInfo() + " ===");
        lifeLogPreviousExits(app);
        try {
            app.registerComponentCallbacks(new android.content.ComponentCallbacks2() {
                @Override
                public void onTrimMemory(int level) {
                    lifeLog("onTrimMemory nivel=" + level + " " + memInfo());
                }
                @Override
                public void onConfigurationChanged(android.content.res.Configuration c) { }
                @Override
                public void onLowMemory() {
                    lifeLog("onLowMemory " + memInfo());
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** One line in the lifecycle log: appended at once to a file in the app folder, copied to DraStic/logs within 1 s. */
    static void lifeLog(String msg) {
        if (!LOGS_ON) {
            return;
        }
        try {
            String line = "[" + System.currentTimeMillis() + " up=" + android.os.SystemClock.elapsedRealtime()
                    + "] pid=" + android.os.Process.myPid() + " " + Thread.currentThread().getName() + " " + msg + "\n";
            File m = lifeMirror;
            if (m != null) {
                FileOutputStream fo = null;
                try {
                    fo = new FileOutputStream(m, true);
                    fo.write(line.getBytes("UTF-8"));
                } catch (Throwable ignored) {
                } finally {
                    try {
                        if (fo != null) {
                            fo.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            synchronized (lifePending) {
                lifePending.append(line);
                if (lifePending.length() > 80000) {
                    lifePending.delete(0, lifePending.length() - 60000);
                }
                if (!lifeFlusher) {
                    lifeFlusher = true;
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            while (true) {
                                try {
                                    Thread.sleep(1000L);
                                } catch (InterruptedException e) {
                                    return;
                                }
                                String text = null;
                                synchronized (lifePending) {
                                    if (lifePending.length() > 0) {
                                        text = lifePending.toString();
                                        lifePending.setLength(0);
                                    }
                                }
                                if (text != null) {
                                    diagWrite(lifeFileName, text);
                                }
                            }
                        }
                    }, "DraSticLifeFlush");
                    t.setDaemon(true);
                    t.start();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ======================= segunda instancia (otro proceso :b) =======================

    private static final int SECOND_BUTTON_ID = 0x4d500002;
    private static final String SECOND_ACTIVITY = "com.dsemu.drastic.DraSticActivityB";
    private static Boolean second;

    /** True when this code runs inside the second emulator instance (process ":b"). */
    static boolean isSecond() {
        if (second == null) {
            boolean r = false;
            try {
                FileInputStream in = new FileInputStream("/proc/self/cmdline");
                byte[] b = new byte[256];
                int n = in.read(b);
                in.close();
                String name = new String(b, 0, Math.max(n, 0), "UTF-8");
                int z = name.indexOf(0);
                if (z >= 0) {
                    name = name.substring(0, z);
                }
                r = name.endsWith(":b");
            } catch (Throwable ignored) {
            }
            second = Boolean.valueOf(r);
        }
        return second.booleanValue();
    }

    // ---- filas de "Configurar opciones": WIFI / Multiplayer, 2da Instancia, Firmware y BIOS, arriba de "Idioma" ----

    private static final int WIFI_ROW_ID = 0x4d500005;

    private static final String ICON_WIFI =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAm+UlEQVR42u19eXgV1d3wOWfulj0khIQgkBAImyRGkEVFUYsgFlSs"
            + "GLVVeF+3vgJFxRZFq21RQVDrwsdTqaLyoqlKBYRaKC0CQbYoayBhMyRgEkhyt9zMzDlzzvn+mDn3zp3MzSYun5+HZx4Cme389n0A"
            + "+Gn9tP5/XvB7eSiE4QMAACilMc9NiE+AiUlJUnJSksMT55E8njhnQkK8M84T55QkycEBZ4QQJssyUVVVCwaD2Ofz4UAgoIVCIR7r"
            + "vpIkAQAA4JyHjx89AhBCAEJoC/CMjAxHTm5u0uBBg3r3z+vfr3fv3v2ze2X3z8jIyE1LS7soISEh3el0uiVJcjmcTpfL6XIgCAEH"
            + "HFBKASFEY4wxQkhLMBg819TUVHOu4dypszVnj9fU1ByvqKiorKysPFtVVdXc2NjI7N7NjJAfDQLsgA4hBDk5Oe6ioqJeV1555RVF"
            + "RUUT8wfkj+mR2SPX4XDEvBfnnDEAAOSccc6ZcS9kui8y/9u6qEZBbW1txZGjR7bu27fvP3v37P1y/4H9Z6qqqhTz+zkcDsAYA4yx"
            + "/zcRACEECCHAGAtTkyRJoKioKHXSpEnXXHPtNbcVDCsYn5aW1j0KQIRijTGNcwYgFMBFAELg0KUVAgAwADgASEKAc44QQIABBjgH"
            + "QOcHwASyOOcAcMAggIxDiCRJcklSNIKampp8R49W/Gfrtq0fbfznP7fs3bu3XpZl3h7H/iARACEEkiQBTdPC/zdkyJCEKZMnXzl5"
            + "ypR7hw8f/gu32x3+HcaawjkDCEEEAUQgCjYGUCEA0MCCADYCyDgjBoVyy87EvzkHjAMGGMcccgYhRE6nM16cpmka2Ldv3z9LSkpe"
            + "WPPxms9PfXVKNesMM0H94JZQagAAEB8XD2++6ea8Dz746Dm/zxfkxtI0TZUVJYQxVimhRNM0qmkaZRqj4mdxEEIoMS+NUKYx/VzS"
            + "+jrzz4SQqHvZnmfcgxJKMMaqoqgypZSId/V6vd5Vq1Y9+bOf/SwLWvYpjIcfxBLKCwAA3G43vP/++0eXlZVtFhthjFGMlZCqqDLB"
            + "hMQCuN1BCCGUUIEKysS1JDbiogBMIoBu6xDXEE2jWMWqoighxhgVe9i+ffuqu+765dCEhARoR3Dfj/lkMiMBBOC2224bUFZWtl68"
            + "NCFEVlUd6JRSwjRGGWNtAj9M4ZpGMcFEw5qKVayqqiorihJSsBJSFPOhyqra+hDXEaxzTpsIYNHPFQcllKiqKmuapoo9HT5cvmv2"
            + "7NnXOJ1OaNZ136u4ufbaa7P/9a9/LQ8DXiUyxljVjA0xM2CJQW3MntqxilWiEllVVJkQIpupsKuLUkoIIbKiKjpBEEJicUUs4hDv"
            + "Je65Y8eOD66//vpss9XUVbEEO0v1wlbOyMhwPP300w8++OCDr0mSBAghLZxDJEnQpStLXU3qtgsyFKauDU0WEmOUaQAi4HI5PNbn"
            + "BQKB5nPnzp34+uuvjzQ0NJz2+/3nGxoa6pqbm4MGITghhNDhcDjdbrcnMTExOT09PSs9vXtuZlZmv/S0tD5paWk9raYtpZRRSrEh"
            + "Qh0QQiQUO0AghvmJAGMa45xrLpfLAwAAH3744XNPPfXUc5WVlSEhjjtrusLOyHpx81tv/UX+888/VzJgwIAiTdMUShmQEHIgiAzT"
            + "kekvbGOlcM4ZpRRLkoQcjgjQfT6f79iJY9sP7j+48fDhw/uOHTtWXVNd7a2rr1e8Xi/tjCnodDpBQkIi6tYtxZmd3Supf//+vQYN"
            + "GpQ/bNiwMYMGD74qp0/f4ZIjwsWapinGKzsghAjw1tAJExECgGlMM57jamhoOLfw+YXFr73+2mcYYy5J0oU3W4XISU9Pd7z55puP"
            + "C1ZUFCVkNlSsLMwYi2JjVVVls3g4deLUgb/+9a+ziouL8/Py8jxtOWEIIYAQApIkAYfDARwOR6ufJUlqVyYnJyfDkSNHpjw85+HL"
            + "161bt7i2tvaU2WBQTFZaW5YaIYQqSmQ/pTt2rB41alR6K/14Iex6AAAoLChMKSsr28Q55xjjkKqqMjXME0xM1g2JtkSsiux01eny"
            + "pUuXPnjjjTf2Tk9Pl+wALQAqgC4cImsMyS62JBSjHcLsgNKnTx/nPffcM2zt2rWL/D6/30xciqroOkMA3qI7GGOUUEIwxiHOOff7"
            + "/aFf//rXl9tZiF32ZgEA4Napt+Y3nG84zznniqyEhJ3NwoqWtTL/VDXari4rK9s8d+7c63pm9XRYAS6AHYtq2gJ+rHNiHWakWAF0"
            + "8cUXJ/zhD3+4qbKy8kurNcdMe7P6FUxjUft98803H09JSUFdNlfNm5wzZ841mqZxxhhVFVXWSNtmJMZY1bBO8RrR+OrVq5+bNGlS"
            + "7/j4eGgF+oVyaDoK/FgIsSIjIyNDuu/e+4aXlpaWRDhClTHGxNaxMzgDY0ywonPDjh07PuzXr19cp5FgBspzzz53l/BgVRWrwpaP"
            + "4TRR1SQT165du/iKK65IBxfYi/wmwG7vEHrEbF7edNOUvmZEqKoqa0SLmNI2zp6iKCHOOa+qqqq8+uqrszuFBEEJL7zwwn8Luz6W"
            + "HBSUoGJVFex36NCh7TfddFOeVaZ3VR5axUZ7h1kZ2yG7M8gQKy4uDs6eNfuqqq++Oip8C4x1gmwlBQwCFcTo8/nIjTfemCcQ2iFr"
            + "Z/78+b/gnHMF41B7cRVh2aiqypcsWTIjLS1NMivw9mR3LGBfKBFlVertAT6WEQIAANnZ2c6XX3r5v7CqRrjB5OGHjRCi/4wVrDLG"
            + "aCAQkCdOmHCRHRKg1c6/++67R7z99tt7NU1rkaDk4pAjznlUiBkAACCHjEPOJEly7dq1a828efN+vXXr1jrxEDtb2C6SaN64nROT"
            + "lJgEe2T2cPXo0SM+LS0toXtG99Tu6d27JSUlJTudThcAABBCcHNzc3OT1+urq609X1NT4z93/rzq9/mooijcDqicc9vn2b2jsKhE"
            + "lPfaa6/t+dJLL71fWFh4NSEEh/MQHEQitVD3GYAGNORADr/fH5g6dergLVu21MV02C699NI0r9cb0jRNJYSQWPJeVVWVMUYZ43zR"
            + "ohemCQXbFpXZcZuVGtwuNygsLEyaPn16wYtLlhSvX7/+pcrKyu1NTU3niUY6HH4IhVrU2traU/v27dv40QcfPDt//pMTbrjhhl59"
            + "+/Z1WZEhxGN73GbmTgAA6Natm7R06dIHTLpBFdTfSiRhnRMaGxu9Y8eOzbJ9gNvthps2bVopWEsHvsFeTJhfGlUUReac86amJv8d"
            + "d9wxxBoPaU/cWEVLcnIyuuGGGy5avGTJHXt3710TCoVsIW34erIwCxVFkaMDc4pMCInyOayrrq7uzKZNm5bPmzfv+ssuu6ybmQDa"
            + "M4XN3Gq+rri4eGBdXV0155yrRkhbBPiEzjTDrbKysrxHjx6tlcGYMWMy5BaZGMErqgfTWBiLurzXb3Ly5Mnyq666KrMtqm8P8AUF"
            + "BYm///3vf37w4MH/WINniqKEZFkJKQoOYYxVPYBm0kV2wTQRomYa1ZUkIRjr3res+y5RXnhLSwvdtn37ezNnzhydmZkpWU3k9pBg"
            + "Pq+goCCpvLx8J+ecYwWHoiQH0SghQnLo71BcXDys1Y2nTLkpV1Ba+KKwiRVRtls/++zd/Pz8eBFzaU+hWalqwoQJ2WvWrFkSDAbD"
            + "AFGJKiuyElJVVcZYF396GEA4eGa2jp1cEdFXq3MYjvcTYiRflJDZSTxddfrAwoULpxYUFCRY5X5HuSEnJ8e9ZcuWVboEIbJdPkI1"
            + "iOCWm28e2OqGgwcPTvD7/EFCdOohhFFiIEKRdbv2o48+ekbIe6vIieXgiDX555P7bvznxlfNlK7KalCYudhIgdkBWouR+WptBpqB"
            + "HkFGdJjECCEQQlRFzzOIdwoGg8GSkpLfjxo1qltnQs2CExITE9GKFSseFRGDsOPGGFUUOcQ55x9//PGrZqc0ar366qsPcc653KIG"
            + "sZ69UhVF8XPO+caNG9+Kj4uDbb2UnQ1dWFiYvHr16sVm115RlBDBWIi76KBXDMXfmhMEi5NWKUjb65kVofpBCSGqhStkWaZ/+csb"
            + "M3NyctwdTbyYf79k8ZI7DF0aVBQlpKpqkHPON23atDI1NRXFZKn4+Hj40UcfvWqODhopuTVCcbRln5tZ0u12w3nz5o33+Xx+odh1"
            + "wBPSXgJE/E7ka1VFlVUlnFCRNU1TKaXEfBiWm6yLMWyIM6wav7O5f7RoEktRlHBMp7a2tvqhhx663MwNHSnBAQCAZcuWzTLrnPWf"
            + "fLI8NTVVihmkExd6PB74/PPP/7K2trb63LlzdStWrPhdz549nWbgx6J+ceMRI0akbt+2fZVZqUZROmk7D2yIpXYzYpRSTmn7STMN"
            + "a6pAiBX5Vo4T/28ONX/wwQfPZGdnOzoSaha/czqdYPr06ZcuX778sUceeWS8EDtW4EPrxcIRyczKdDgkBzx79iwRF8aqGjNf98D9"
            + "D4xc9MIL/05JSU5UFNwsSdAFEXRAEFHKgEVKShBAgHLKGGMaAgg4TJkxRVFwVVXVnhMnTuyuqKjYU1NTU3327NlzjY2NAYwx4/pD"
            + "IYQIxMd5XN3S0pKysrLSe/e+qE///gMK+/cfMKZPn95FKSkpqaZsGKaUMoSQQ5IkZH6XSBULBxBAwBhnAHDsdDrjq6qq9j3++ON3"
            + "lpSUVFj33BY8OvL/sZPtHcC4wKgkSWDJkiV3C6qXZdlI1sSWxxhjYk3SfHXqqwPvvPPOY/fdd98ll1xySWJSUlKX4xEJCYlw8ODB"
            + "ccW3F+cvW7bsgSPlR3ZE+RaqKhNDUUaHlzXKTGFn8zu+/vrrvxY6rj0ryZzT6HRYpSPxG1EFGB8fD997772nRbLGyupWc1DY52JT"
            + "58+fry8pKfnj7dOm5WfaOCl2gTgRLxKH9fd2wElOTkbXX399zxUrVjx2rr6+zhzhNAcco/IcTD8w1lSReFm1atWTHo8Hfq/lKQI5"
            + "qampaMOGDcsM6yEoUpOt0pOaYfqZAH/y5MnyJ598clJeXp7HCnCnw9mKgroS6xfIsQIqPz8/7oknnphUWVFRZkVEW1aVKusWzdq1"
            + "axclxCdAawj/O60JiouLg5988snSMPCxIXSs9jozEjWarlQrKyt3zJo1a4zZJTeHrb+teL850ipWenq6NGfOnLGnTp06FC4kE7mP"
            + "GFaaIus2/aef/nNpeno6umA54M5Wwz3xxBOTjPyp31TBRmyCd7Lh/pNnnnnmxuTkZGg27ToL9AuZCRMrMzPTsWDBgqnBYDAUjodZ"
            + "Ml569ZzOHbIsBznnfPny5Y9+4/xvV9OVpaWlJZqmqYqsJ68pjVQSCG9TxGC++OKLT8eOHZthFxvqKMDaS8xYkzFdQcSI4cNTdu7c"
            + "uVo4jVgPC9imXgkh8pEjR/YIffCdcYF40Lvvvvu0QdlBaqqlFWV9wo5ftnTZQyJRY+dFdzZ53tFSms4kYsyISE1NRW+88cYcc6hZ"
            + "KGMhllpaWoKcc75hw4a3hUjrCgJgVxHAOQc5OTmetWvXbiwoKLhKVdUWhJDLqKfHbrc73uv1Ns2cOfPK995776gAvrl03e6lBTCs"
            + "58XHx8OMjAxHVlZWfI+MHslp6WlJcXFxHs45UxQFBwKBFp/P13L27NlgdXW1Yk3EiKaL9uxwc3n9XXfeOWTJiy+uz8rKysUYK5Ik"
            + "uSCHDGsYezye+CNHjuyaNm3a+PLy8uYO2fjfBhf07t3btXfv3g1CEQvZWF19+ujlYy5Pt4uIxgrvmkWB0+kEI0eO7DZv3rzxH3/8"
            + "8eLDhw5/dv78+a81TWvT6/X5fP4DBw5sKikpeXLu3LlXjR49ups5+OV0OltxRKwMmBGkjCsvL98qYjvCCvrii72f5vTt6/5erCBr"
            + "FPCiiy5ylZaWrhZA2P/ll58NHTo0sb34iR3gs3v2dM6ePfvK0tLSEkVRWocVjJgPxjiSjAmHsnGrZIyiqnz37t3rH3vssZ/16tXL"
            + "aaf8Yy3xXrm5ue7S0tIPxT03b978VnZ2tvM7Vb7tWURJSUno1ltv7T9t2rTBQt6393JmczAnJ8e1YMGCW2qqa45FNXSYgBvu1YjR"
            + "B0AwIYbDpJe0y0qIkEjc/+zZs6eeffbZaRkZGVJH6/zFHuLj4+HkKZNzpk6dOiDOiAp/78CPJcc7A3yPxwPnzXt8wtdff30qqizQ"
            + "0tBhTb60stHtmjEMpFjj/sePn9x37733Frlcrk4hob09f+9I6Eg5iTlkPWjQoPh///vfb0cV+2JCNBsv2g4JMQ8Ss6A2XMfJOeel"
            + "paUfjB49Or29SG9n9veDX4Kabr7p5rza2tpqobyxKSgWrrNh0ZV4dvF7avrTVs7YjAxzCaHX6wsWFxcPulCVez/oJTb30P88dCUh"
            + "umgWUdNwSpHpHTRmwIvuGZGk56ztuL+qqlFNgLEOkQVjjPFHH3n06h+UXP+2KP/OO+4cIkoe9Vak6Br8MOBZ6+CdWLIsq42NjfXn"
            + "6s9V19fXVzc2Nta3tLS0soBEv1hbSMCq7tFyzvlDDz00+rtGAvyuKJ9zDhBCYMf2HSWjxoy6Dauq4pQcLogko5hMT4sghgBllFFG"
            + "Nbfb7QEAAJ/P11RWVvbB5zs/31C2t+xAVVVVk9/vx6qqMgAAcLlcKDU11ZWVlZVYUFCQP3HixLsvvfTSqWlpaWkAGB0wHDgggsiu"
            + "Ko1zjiVJctXU1BwrKioa2tTUxL5zx+q7ED0IIbB3z96P9bodJUSMfG04/k5YuICJc86PVVbum//E/BsGDBjg6Sy35ecPjJs5c+ao"
            + "fV9++am5ICC6LZWE8xOUUlJXV1eVmZnp+EFaORdKBN13/32XmRM3lFKiEY1iTIhiiJu6urr6+fPnT87IyHBYrSe77hlzoM5qUiYm"
            + "JsI5c34zrrq6+oSpwo6YFbIQcwsXLvwVBPDHqYjNJt68efMmiNRlS4sevhAOU8l7JX8c0H9AnNkbtVZZ2/WKmeW2nYfdt09f97Jl"
            + "yx4S3GB40rJ47oIFC4pdLhf8zmP735c4mjF9RqHf7/eaSgXJI488Ms7sqFmBakfhdrZ6W7X+t9xyS66o5TQ4gt93771F35eD9b0N"
            + "bOKcgxHDRyRPnzG9OCEhLuXdd1e+u2XLZ/UCaFZFaW7/7J7eXcrJzUlMT09PkCQJ+f1++atTpwJf19YSca51EJP5vgXDhiXOnDVr"
            + "elpaWvY7b7/9xifr11e1VfXxozZLrUCOlSsAAIC8vDzPn//85/86efJkeUtLS7ggiGqU19bWVq9evXrh+PHje7Z1P7vn/mht/44g"
            + "waxA20rUzJ49+/L6+vpq6wgCVSUy1iJRUMYYf+mll+4SWapYADcfP612EPTKK6/cb44XYRxtyVASLkcPl6Fv3LhxmYh6fhMg/6gV"
            + "ckdE1G9m/+YqUXePbYqorF40JZS0tLT4jdKRV0QC5icEdAH4eXl57vPnG+pFy1R7FdTmYJxsZK5mzJhxSUdCzj8tiw0PAACLFi26"
            + "I1IiwmxDzuYy9agYj9GXtXv37vUup+vHDTBz2cg3dWTEtSnJKejIkSO7IkVdbcT+ic3QJ6JziizLamFBQeKF0AV2e/3G3P5NLhaO"
            + "kWj5FFUH5sRFZ18ybHL2z0vs26dvEeecQSihtjwZHt6MaZgf1CuhPR6Pq7CwsO83QYDZmTPvVYRHvgkiHN8E+MIxcrlcMDVFbz7w"
            + "+X0UY8zFOZ0eYGRspkePHknxCfEuTdMUAGC0DDFPReSRH80TFQGI9B33uuiingCA8q44WSJ6KkpV0tLSkNvtRqFQiAUCASae0ZVh"
            + "Td8IAZRSMGTIkIR77733F5dffvmtmRkZAwBC4Pz58yd37dr18apVq/6+e/dur9nz7ezinIvZT+ERlmH/XSDBMp6SQQYis0TDXnCX"
            + "SFQANbVbKppxz4xxk26cdFdebt4Il8eVFAwGG8rLy7f8/e9//9+SkpJDjLEuI6ELFArBo488Oq6pqakxVn0OxpgvWrTolyIg1lEY"
            + "CFYvKipKag42hzSNUSzmvDEtPN0wulzQVL9pqusXc96mT58+rLOWkBBX48aN63H48OGtbdUi/eMfG97o00evEfpWHTtx88WLF99j"
            + "asQIqqoqY81UDqIoIdEwvfLdd580F0N1WAmnpKDKyuNhJWxnBVlHWFoT95RSoqoqHTFiRGpngCPOmzJlSk5zc7Ms8taKosgYY1Uc"
            + "5ga8o0crDojxNN8KEsRN77rrrkJREa2n86JrdPRuUz2PK6rIZs+efWVHKdCs8F577bV7hfdrC3yrXxDd1aIyxuiunTvXuV3uTu8z"
            + "Pz8/rr6+/mvdkjJ63Cgl4fZXk+Ult+jVgGvWrHnjmyrlNqkyPj4eHjp0aIfe9xrpKonqgDGZhSLhcvKrk+ViPFlHZjIIBAwaNCiu"
            + "saGxTp9XZMxisJamkEhmy25mz69+9avCzogfgYBXXnnlAVGOSCKdmK1HcYrRbEYIZOLEiX0uuOMnXuq6667LZoxxY2aDbS9AqzCB"
            + "MT3rxht/3qcrXDBnzsPjBCAEQtubvCvqU99///1nRDd/ZwgtMSERCh9EdM2EEcAifWTWHgjGGP3LX/7ycGd0HurMi40aNeoSCCHQ"
            + "DJtMghJCoHVEUZiChjWicc7Z4MGDcjqDdGFVvP76a58tXbp0lsvlSnQ4HA5N0xRCKWacMwihmJQeHofJOccejydx8+bNbz3wwAN/"
            + "IIR0mtMv6n2RJzs7e7DYI4QQQQ6FkwEYAK0GckKgj6wZOnTYNcI36ggSOqUtMjIyMsV1ksk5YswYKY8ijpC59RNCiFJTU5I7ZX4a"
            + "f2uaBmbPnv363EfnXuv1ehtcLleiy+XwSLrJp3HOMUKIORwOh8vl8kiS5Fm+fPnDt912232BQIB3xQROSkpyut3ueM4p44Aj4WUg"
            + "0GZXJAIAgOTkxAy3291huHYKAcFA0K97pjAM5LDzA6MHLiGADPudI845CwaCoa6KP845ePGlF7eMvfLK3MWLFxeXHz68RZZl5nA4"
            + "PA6Hw8MYc9TW1tasW7fuz5MmTep9//33/9nn83W5tESWZUop1cweOAPmfmKD4Hgki8aB/kGJlhbZRwjp8EM75YgdOnzoCNQ/hGCV"
            + "OQCx6Jn+zOBVSdJZ+OChg8fN1N0ZbhA64cjRoy2//e1v/7Zo0aIPc3Nzk7Kzs1MRQrCpqSlUXVMdqKmuUSmlXZ71L86vqamRz5w5"
            + "cyg/P38440yTgOSyilimSz8gAagjx6C+L7/8YhMhhF9Qp0zIsu7duztOnz5dKYZshE1A0wRy80xRrOoRyYqKii9TkvU5mp1RiALw"
            + "7Q67s6OsLrY2iWtE07ksy0FrjapmmcQisnOEEH7FFVdkdMYX6PTs6Dlz5lzz8ssv/wdj3Awh8iAU+exFWAcwADinjHO9zX/69OlF"
            + "77zzzv7OUIWwgkS8SUIS6JvT1z1kyJDMQYMG5WVnZ/dOTEhM5ozzZjnkq/366zMnT56sPnbs2Lnjx4+HMMZRiOzoc8U79uvXz7N9"
            + "+/Yj2dnZuYSQFoSQxy7mY+ipFo/Hk/j2228/MWPGjOe/lao6sRGXywVWrFgxz2igoKI7xajBFF5iePTLs88+O62zXqjZVB128bCE"
            + "P/7hjzdt27ZtVX19/Zn2BnMEAoHQnj17NixYsOAXw4cPTzHft8OmofCEJ0/JCQQCQcMZlIUnrGn6OHuMcdjj37x589tpaWnSt/pN"
            + "AXFjl8sFn/3Ts7cFA4FQG71a8u9+97sJXYkDAQDAyJEjU956661Zfn9knrN53pCiKCGs4BBWsBhtFrJOWAmFQqTkbyVPjxgxIsXu"
            + "GR3xQ6655prML4weONuKbE3jf/3r8oeTk5NRV8IQsCtcIDR/UVFR0uTJky8fPXr0hKysrHzAATzfcP7szp07N6xdu/azffv2+c3f"
            + "HGhvw5qmgV69ermeeuqp/5k+ffqLbrcbAQ6AitUWCKEDQoQiX1fSo58IAMBglCJljFKNA8CcTqcLIeRQFEVbuXLl3AULnl1WXX0a"
            + "W8PksSabIIQApRSkpKSgW2655eIJEyZMzs3NLXQ6nS6v13umrKzsP+vXr99WWlraYA6/fyu1RdYKM+tKiE+ACQkJqLPK0FwaMnHi"
            + "xN7Hjh07IPrDIvOaSavOF2s8xq4pg2ASnlWkd25WV069ZWqeAFZbYimW8pckCbjdbtiW8u9MLAh2VDSYB7EOzB8YV3RpUZ+iS4ou"
            + "yeuXVxifmJDMGKWappFQKBQ4eerk4f379h/8fMeOqrr6ei0WdZgV5JzfzLnqhcUvbHU6nUBRlGbJ4fDo37UyJQKsn6cC3EiHQcv/"
            + "6y4T5ZSJ0yil2O1xx3POwayZs0Yt/T9L90SMBhYFEGTab2pqKho9anT2yFEjL+3fr//g1LTULLfbncg5R0qL4q8+U12+/8CBsr17"
            + "9pw4cuRIKGw0XAhuMGPS7XbD4uLigRs3blze1NTk78gA1a9OflX+/PPP35aX199j1SNmjnrqqad+Hpbvxhh4MRA81ieuokxCYtcX"
            + "1jpaqmKsYiM2NX/+/PFmIrDud/DgwQkLFy4srjhasasjew0Gg6Ft27atmjNnztVZWVkO6367rHABAOD2228f/KWpzt6I0Ud/zUiJ"
            + "DFPFCo6a09nY1FS/8IUXirt16xZWVIK9586de50+upLIGLcO7lkjrLFC0h09iDFPlHPOX3755f82J9mFCHni8ccnNDY2NFp7k1VV"
            + "36f42wwDc9fU6dOnKx977LHrzROFuwT8tLQ0aeXKlb83l3RbhxtF2uT0ljkzcDDGRJblEDPG1OzcuWtNbm6uS9z/hhsm9SaEGEMx"
            + "LF83IoRqGmkl5yPUT1pxRAQhpPVwPiImLOrni27JOb+ZM04APjExEb7/3vvzwy1OiipjFdt+dSnyfTnLV6BMhLd169YPBw4cmNAp"
            + "JAjg9OvXz7Nnz55PRULE+BRJZKRXjLmdImQrWJ9SSrCG1VBI9hrx+aEA6N3nVVWnj4bLTkgMEUMi439t64KIBTmtMmX2StqoslMD"
            + "gUBo5MiRaQAAcNlll6UKUWj7TRzTt8fsa5O08DfQREi8pqbmxOVjxmR0CAkC+L169XLt379/u163r0/BolEjvUwTatv5OJu50W7P"
            + "7t2figFHK956a66gsuiZPCya0okNsO2KsYiNyBLnM/v+YlXV59Bv/te/3vJ4PNDtdoO//e1vf+KccxWrqqaxdsUcYyycEIpKhxJK"
            + "ZCNdWVtbWz18+PC206JCFsbFxcFPN3z6lh4HUUKa6cNrgsLsEi9R/bwsUhxFMCEa1lRFUcj48eN7AQDA2LFjM1paWlRs6mCMUK9V"
            + "1NgB3SJizIVZJAKQKMQR8/tHhsAKkXHPPfcUAKB/fLS+vv6MIB67EcnMmvwPi0AtamC3prFwZq6iouLLNudLiP985JFHJon+3ba6"
            + "0NtiQfOX8oSsXbly5ZOikGnVqlXP6KINh+zHDhDKjG9HmhER/p4ksWzUkO+xFDMhrQNo5jZVxhj9/PPPPxYzIBYsWDA18oGGNvZu"
            + "y5ms1ahl2UDCypUr/9QmF/Tq1ct19uzZM5qmf4vR7oF28jlWqaCYahsKheRRo0al6bGdixN9Xp9XR46d1aNFFGmbI4kj1Ee0tonC"
            + "/HsSxT3MLCbpuHHjMiGEID8/P+7cuXN1YuqXNRIaRRQaiU2IJgIwyiv52LFjM2MmZG6fdvvY7OzsXpqmaRKSUJRzYxRBQWiqBbQU"
            + "RiGEAIL6AQAAmqZpCCFH6bbS//3iiy+aAADgZ+PHF6WkpqRqRFOivq3MI4kP/d8QIBHG0D/UHHWeOBMCfSRsOFsFrX4at2wj4tQx"
            + "I7HCKNNcLheaMmXKBM45OH78uPyPf/zjZQgh4pRjxkCrfrWo+8H2/Ck9XyBJEnjggQcetEWAx+OBU2+dOsvIeCHWTgrONrnGWqcj"
            + "AQBgzbo1b2qaBpxOJ5gwYcKdepIFIA45svrkYc8RRpABw2Az1SGKtCXU41ICmIBHE42ZYAQQEUAASJFzJKQnmK677rq7k5KSIOcc"
            + "rF279kPOOQAIOMKJ4ChxjYA5HhV5Ngq/o/l5DofDxTlnEydOnC1M0ygEFBYUdi8sKLzBuNAhkGCHrXAKgJsyYgAAxiPjiCGEzOl0"
            + "uvx+f/PWrVsPAQBAdna265LCSyZDCAGSJAcC+h8z0KCVnKKAag5JwAhyBJBhdM2oGZmAG4l+YFNAgICDc8765eWNyc3JSQAAgLKy"
            + "sjNnzpw97nQ6XZxzRjkNX0EpM3LEEUIxpUUiRcLmFK0+hk1LT09Pu/ba6y5thYChFw/NTUxKdBmVBZGXR+aqY2uQKCINREWyuIZT"
            + "nZMqKiq2nDp1qgUAAHJyclO7paf1pJTiKEDAGCIEtAZq1DncIsG4wRncRP2Cq2Dkg5wMMFMKleqxIkJxQnx8fL9+/XoAAEB9fT05"
            + "evTIVgOQWqTbHwAo6UTDOA/Xf+hIiEApLLJ4dKSWc86GDh1S2AoBqampSXppBxfJbMY5Z5xyQDmNUKIhOznnANBoauPG35QyoDFN"
            + "Y4xpBw8e3CQG6CUlJnhcTifSNE0z7sHCXIZYTNGG7BBlQVZELMNI8a5ZZnMAmGUPuviAACLIGNCBnJScnAAAABhjfuLEiS8Y011P"
            + "AQ9GGQCUAgg403HAGYSccU4BNZDPOBMEyDjQuYdSGi6f6d69e49WSfm9e/Ye4pwjt9sZTwnFCCJkFCYzGKUtI/F4zjmLneBGACHk"
            + "qK6u/koAYf+B/bX19fVnMzMze2GMmwECjrDyZfpncBlDFl4zhngYck6wNUMGzlCkhohBXVYjiMKAEPIRGUDXgcURBJBxzhHTn6+5"
            + "XK5EjFWwf//+r8STKysrDyKEHE6X04Va247IGFaJILQ1LUUOnJmiyi4IIdq7d+9uW6DNmzfv5z6fT25uDpFQKERCLS0k1Nys+v3+"
            + "kDh8Pl/Q7/MF/X5/KBAIyP5AIBQIBORgIKgGAgE1EAioPp8vJFKD/fvrkVDhhhcXF+fX10XaTX8oq6mpqXHmzJlXiHeFEIIePXpI"
            + "69ate8Xr9fqbmpr8Xq836PP5gj6fDoumpiZ/Q0NDY2NjY2P4915vsKmpydvQ0HC+oaGhscnrDXq93pDX6w01NDT4X3nllVnmvEkr"
            + "A6qw8JJu6enpCZTq8yGNlD83KF6sSHYsLG4h5IJP9Y8qsFOnTjUHAgFmFgWcczB40KD4UaNHD3BIDpchMSDQf6c3+nLOkCRJ4cyX"
            + "LlORIY85Y4xBAABECAIAIAeAG/eAjDHKjKC8ZNyDc8BFJo0xxjRNw5xzLu5JCNEOHTx4+sDBgwErPJxOJxg4cGCSy+WSomUfB5RS"
            + "xhjnEAKI9HcRypdTShmEECJ9QUmSpGAwqB47dqwZ/LR+Wj8tY/1fpBhjIsgwspYAAAAASUVORK5CYII=";
    private static final String ICON_SECOND =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAX50lEQVR42u1dfZBVxZU/53Tf+2beDJ8ahkj4UkJGQYG4AkkwFdRE"
            + "CY6bEik1Ili7Jn4lRsDKroIhJTGrGGuNVoxSGo2xzAY36oLGmE02MSpBE8xUFthS/IhkcJAIEhjevHu7+5z9495+c+fNG4GZN2CZ"
            + "d6hX8z769u3b5/T5+J3TDUCNalSjGtWoRjWqUY1qVKMa1ahGNapRjWpUoxr9PRBW+pKIgJkBAKChoQE/+clPHjN16tTjBw0e3Agi"
            + "mLZBAADnnBMRBgAWEUFABATy/SAiMbNjZiYiQkQSEUZBhPQfIvpxCKbEzCIiDhEpO1wRlsxQRUQEEZGIFCIiCIAAACKAiKBSSvt7"
            + "ioBEUVR85ZWXX37xxRe3vfbaa8Xy5z3iRER+4um6f71uzqZNm56x1soHjd55552316xZ8+2pU6cNzj73EV0BXhKaP9ac/+GDP1wz"
            + "ffr0uQAAzriYgS0AADCAoBABAQMnA0+Fh4FBBEBh8lu2TxRkASFAAkq6yfxl4PQTAQEQAHPyu+83kXcCwKykEhABMCfXldolvYCg"
            + "MDAAAxMRMUDSVilFWus6AIBCoWCvvfbaT33/+99/8UisBCyf/EmTJjU89dRTL40ePXpisbPYQYpCSsVDRBgRqdvDSlcv3Seh5+du"
            + "JJLoiVIfngEpP6WCgpTelGY3nQReo4kk2goR/XtGQAIEQES21togCEIi0l+7+upP3XHnneuPmDpCRBg0aBC2trb+UkSk2Fncz8zO"
            + "WutMZDrjYrz/g6B6jDGdURR1WmudtdbFcWyMMZ3MLGecfvoxh1sd6azkXHH55WdMmTLl9GIx7sjlwjwAgLCwDpPlumfPnj3W2oiI"
            + "AiIKU+NmhYUFgIlQAwAxs02kDSiVckJAYGHOah9hYSTUiAhJH5IIOCJkjC+BCAMipb9pRCQQYRaJhYUBhAEQBBMLjIAgIJA6B4CI"
            + "pJTSRBQOHjw4DwBgjLGISIhEzllQSvF1119/8//8+tcL/co5rCpoUOMgfOHFF37X3Nx8ijEmVkqFLMKB1nrr1q3rb7zxxkvXr1//"
            + "ujGGlVKYPA+ic479gBMnByFxjMR7NH5SvWcjiIgsLMKlNph+nzREPzjspnJ8/95Lcs6Jc0681IoISNfsoX9PRKi1Rq01NX+seeTX"
            + "rvnajbNnz16QMCFx55CQjTEwc+bM4a2trfsOuyqaPXv2SBMb55wzsYlNHMWRtdZt27Zt8/jx43MfJN87X5/H55577j+Y2cVxHNnk"
            + "734RkauuumomAIBS6vB4nf7NSSee+FEdaLLWWgQEELBKKbrju9+96o033ojCMIRU+oCIDvmllAKlVLfveuvLtz3Ul++zfJzZNrlc"
            + "DgqdBfne9773zUQFpW5VKuxjx44dfziFoWQDhg8fPqxLLyEhoQYQePEPf9iUqpWSV1FNHdlbX12x2cFfcyh9t7W17fT2ATKqhojU"
            + "EWGAsTYq2TwQIEUEgMCJPj9kj6q/TBpIQygioJSiXsaOBxKAAVFBJYOVsc2pUeuzW/t+Jg+ldIVtR2bcunzpeR8RGEBIwBrrDlUi"
            + "D6cb1w8GlIJLB46P1DPo8qXXxYLkI3cHv6oW9HmDebjVlPduSisgfVwfsafxQtatrbiyD3Rv7wgw83u21RldRH45pp57ejOp+sQ7"
            + "58A5d0Qk39+3UCiYbk5HGvg55xQz9xoD9MUBUEr1yoiuSBhJPPBFQIAlFYlVMbg+sHHOwahjRumZn5g5euLEieOHDh06XGutMY1w"
            + "iSgJ2FgcC7ss1CzMIAIShEGIiGiMMcLiBMSlgJwiTSqNnFEppX1AVgoJEcAYY8aMGTfZOceokonXWmsR4ZaWlqvGjRs3NjXSqmwC"
            + "xDlniEgppULnXCwiooiUpKJKiIqZeffu3e0bNmz47bp16/7U3t5uDzhX3/jGN+Z4rMQY45xxRkRkxowZQ/uLj/hrm5qa9C233DJ/"
            + "x44df35f4ELOGGussybBhay1rtr3aG9vf3358uVztdYVjXzWBiRGiZmQCHrahr5PPjPD7Nmzm+67776fjx8/fioAQBzHRRHkLOQs"
            + "kohbFyakuiKkDDgNfn0mSZeeuiJFTUuQefKXwEMbgqwQSSkMOb2Fb2st2wTL4soorPg/3e9LiftOvh1KEuCNHDly/MqVK5+YPn36"
            + "nRdddNE1+/bt4+xKKDGAU6VXjvhWWjKHqnZOPvnkwY8++uiWoUOHDo+iaK9SKq+UCgUEhMVmXUER4TRNRmWeMlT63D1jlm3DpYkh"
            + "oO4PhkAiApbFZnMZXX0CdZsFzPTq30sPqJ28rKYRNhERWGstMxdbWlq++sADD8Tz58+/tuK8Llu27HMiInEcR8YkmBAzy/Tp03uo"
            + "oINZFN4LGDJkCLW2tj4tItLZ2bnPGWdSGDhyLlFzH0QyxnRaa52H9Ds7O/eJiCxatOikiirILy4U5HIEsi+egPd2rrjiitOnTJny"
            + "ubgYd4Q6rGNgYMc2DMNQRGDTpk3PRFG0R2udY2YnIpwaXcp4LgYAGBE1EQXpGKxzzqTCkMDbwiICjIjKS6FHWr06RURyzkXM7Lpy"
            + "xcJKqaCrn1J7lea0rYi49LkCEfHjDESEmdlkkkE0evToaSNHjhzPzJZdomUVUSgivGTJ0jt++tOfzu7o6JDKKyCKI2usMyZZATNm"
            + "zBh2qEbYr5BcLgetra1PM7PzSZAojiMRkY0bNz552mmnNdXX16NSCoIgAK01KKVAaw1aawiCAMIwhCAISt8HQdCtbflLaw06bVP+"
            + "CsMQwjBM2qRtPYinyj4TUWkcSilQpHq06QkAJtc1NTXpm2+++XxmFpOQM8Y4a23knJWzzjxzdI9JW7Zs2WdFRKIoiqyxJRXUFy/I"
            + "tz3hhBPyHR37O621zsTGxMYYZnbbtm17ecyYMeFAZfbeL/Tggw9e57OLJjbGQ97Lly8/u5JFw5KbgXBAL8hzPfs+CwMDABx77LHD"
            + "GxrydcxcBAQQZouIdPc9d39l27ZtcS6X6wZNV+NVaTy9vfpz797uk8YUgIjw0EMP/UhEQGlFlPEVhg0bNqxCJExd7lQagqcd4cEk"
            + "vys1a2hoyHXrPx3Dpv/d9H+ICNbaAc86lU9OFmTsL7ze23U+6t25c+ceay0opXT2OZm74J0SA5y41A1NSk7SpAy8Fxad/akSE7KG"
            + "VEAoE5rTQINdXrKzeYyKWIzWB2zTD9hDnHNWKZW4OPweWJCfaIE0GkLwiW3pq0RQN9+VAA4D/pPFmwAA6urqcOzYsbljjhk1qKGh"
            + "Ieec5Xfffbdz+/btHdu3bzfW2hJeU218Kuuhlc2TVGCAj/GwFLRUa2kmVQzce41QFR9YRMA5B83NzfWXXXbZ/DPOOOOScePGndLY"
            + "2NiY9bh37dr99iuvvPrsE0+sXX3/D+7/dfuOdnuwSOchjCeJxhiSio9UI2ClsJI5YT+m81+aK+nXEixVoyVVbOSlTQ3U5IdhCCtX"
            + "rvzHF1544a1rrrnmh5MnT57d0NCQt9YW4zguxnFcdIbjo446qukTn5hx3k033fSLjRs3brnssstOzhZyVSvpg4gJeIIqO9iKKihT"
            + "6ibAaYVtf/IB3XAa5CwzZQCWOgwaNAh//OMf3zZ37tzFzGzjYrEDiHxxbmk8DhxxzLFAEoR9+JgPf/Tuu+/+w8SJEy9eunTpQ15Q"
            + "qrUSfPlkJc+SMl+qcm+0qplPKY+5q+/hrF69etncuXMXd3Z27nVOWIdhnYgAEUEYhnW5XC6fy+XyYRiGAsJKqVDrsM5aa40xhSVL"
            + "lvzo+uuuO5OZq5Mw4pSDnOj4jNNPPVaA9nipR6u6EIg+j0JrrSrCaap6tX9KKbDWwoIFC0644IILVhaLxY4gCPIAAtY6m8vl6pxz"
            + "8Pzzz/9kR/uOrQ2NDcOmTZt2TlNT02hmtoJAChRZa0NrbXHZ8uVr165bN3zTpk37fVasHyxIrk+h20rILZXnhEG6RBT7Ka+lPqk7"
            + "G6WKPp9zDurr6/HapdfenhQPJyoHBTkMw7pnn332oU9/+tMfmjVr1gXnzT/vhjlz5nzl5JM/ftztt9/+T0SkUYSdc4CIZI3lfD4f"
            + "XnLJJS1VsQV+dVI6jZlQoHcGIFQ0Fn20AekSTLB+f1tnrauObk0kdObMmSMmn3jiZ51zsSLSzjlLmvQf//jHn33+859fuH79+ney"
            + "ke/27W+ZxYsX33//D36whIg0M8cICKSIRIRPPfXUc70r2x8mlNQjp4lP7wVVsgGli6SrAF9EukVt/TLCmbtVO+Q55ZRTTgCQOI7j"
            + "omNn2XEMAHDLLbcs7ujokDAM/bMAM5eggntWr37AxMZ69Uvp6hkzZsw/jBw5UlfNSVA+58x+XnoyQAScT0wgIKAgQT/qgrIhN5cv"
            + "rCozoLm5ebJSKszn80NzuVxdXX1dY6FQiJ977rnXERGMMRWhgh07duzv2N+xl4i0ADIpAhHhhoaGDw0ZMiTorxpKi5GTEh+QdPdD"
            + "dxnM1AWhzpiORHoJKQgC6pcV8lzOFFhwlUyAF462trfefOmll/7LGFNQSuWCIMi/9tprv3/nnXdsbzgVIsKIESPyDQ0NQ5nZIibb"
            + "bxCRCoXCu3v37rX9dUV9dXiqgICgZ5yRyQmTLmEoSa09E1KvJXyHYgMYkvKCakPG3rdeseKGtStW3LC2HAPqLTJXSoExBi688MKW"
            + "MAwpjuJYaRX65EzbX9pad+7caaoGjZeDEVIBCyrhpWmhUiZJ32cRcI5LtfvZmypSVd2Ckp3gA+E5QRCAMQZmz5494stf/vJdzrmY"
            + "FGkQAMeOlVL07HPPPmaM6ffuSWYGFgEF5WFQ14Ap8y1XO2bqIegDCAVVwuXLf9daQ7oJY9jDDz+8Pp/P5zPoLCulaN++fXvvvffe"
            + "n1RLNiC1AVgGj/VggPOs5kzxQLobpT9YCGStMHXZmINauoe4Cspx/nJ31VoLLS0tY55Yt27zyJEjj+MECtXMDOy4qJQKb/63m+dt"
            + "3ry5UI0dMiX4g94TI/CNuVQZV0U3BUt9ZuKAirU8vfnQVYiUmRkQEW644YY5jz322JvDjzqqyca2CEg6ZUwxrAsb165de/uqW1f9"
            + "sv8RcHeh8ELHXW4oV0BDxVXy4UeMGDG0pMcPefbLZpDK7M1Bwtn9mXznHDQ1NanHH3/81htvvPFnIlK01lrSpFMwrpjL5fLr1q27"
            + "fdGiRUuttf0qyy9XQF0y3ZWqrciAtra/bAcAUKgIpMuYLVy48EoAgDS1dkjbknx9KZXVOQU61DDA5Cf/4x8/edBvfvPb35xzzjnX"
            + "msgUAEAjIhljLBFBEAT5++699+p58+Yt3rNnD1djc0lJAAkRAEiwx4qnHm82btz4eqFQKJJO3FFFSjvn4nPPPXfpt1Z+67zGxkZ0"
            + "zpWiyfd6GWOAmSGO467UgnS5jSxODmX5Hqox9jDCggULmn/1q1++2tw8cVYUFQta6zpEJHZsc7lcXRRFvPiaa2Zd+qUv3WmMgWpO"
            + "vreB3o3PljJWjAO2bNnSseF3v/vJ7NNOu1hAYqVUCAzaORcvW77skXnnzVu/ZcuWZ1LfnkVElFIqCIJ6ZgZrbdE5FwOIBUASARo3"
            + "duwpzjnWRFpASkvQmDQPOECeEDPD9ddff8ZNN9303yLCcRQXA6VDx45BwIa5sG7Lli2/vfLKK8975pln/trbXoAqjKfbLhwvgL06"
            + "NmeeeeYxaXnifueSEkJrkp3yfS3Ri40p9RNFUSQi0tLSMsqriWqSZ/CqVavO989h0vvHcWx8xfcDDzywdNiwYTQQY8iOY+rUqY1x"
            + "HAtbdtaY0jx+5zvfWdDrRXfdddcVIiKdhc59cRQbX7odx3EURVFnXIz3F4vF5NWZ/I2iqDOKos6oGHWWfku/TyvCnDXJnlwRkXPO"
            + "Oecj1X5439c3v/nNlrTAbJ9JC8H8fY0x8i9f//oZmXzFgNifcgZYa53JMGDVqlUX9lBBPnO0ZMmSu/P5/OBFixbdnKgLUxBAQhBK"
            + "zuIRKu1gL9tAQ0ggINpbekQkleZEBbiEtAZBoKv9wM45+OIXL2pesWLF2iiKCgQUggA56zgIgnD3rl07//nSS2c8/vjjf/boaLpb"
            + "slcbVKU4wJ8Uk42Q+YAB0NVXf/VT7e3tf65ClbBJJMC6KIo6RUTmz59/bLVWQLYMcteuXW8750wcx5GJjYmiKHLOmba2ts0nnXRS"
            + "Ixwmyq6AKIrEOWecccY//6233npRjxXgOeY9gTvuuPP5Rx75z4/OmTNn0mc+85kzx40bNyUMw0YBYWdd0Uu4rzD2SR2ixItyzpmj"
            + "jz56wnHHHTcle8xNslKqX8C5YsWK64YPHz4ijuNiEAShiDBbZkQMn37q6YePPvro+i984QvDrbUsKU6enuAF2TMsKCF8++23927Y"
            + "sGFPf42w32+XbBApfa8OWqdmSWt9wIAMESEIAgAAWLRo0UneGFrbtQLOP//8CdVYAVnp379/f2JwM9uNjDEmjmMTx+aQtx61trb+"
            + "oq/QiB/XtGnTBvkVkNiAqIcR1r0jma7kU3t9aA/Ce/SFUel7U2lgXKWCUD8xZ5999ox8Pp8vFqNCoHWdLyxLVx0DAVtr4yQg6Vke"
            + "VtqoTQD+EKdisbinGpF5enYdIQC4LhvgDsiA8snsEw6exr/CXXunUuZWJSfs+Thr1qy5ySYKZha2BAScjfYdMAERI6epkQzUiwAs"
            + "zGU7gMgXlfXj2VPGod8/xpLW32ZGAAMKCRhjbHfwtXuipr/SLyJQX1+PkydPPo2IdH19fcnQKuip3ip9V0nNAgDU19X1yWiXZeCS"
            + "GhMU9ufapRCFOiwM8KqGem6sq5oRzuVy+Oabb/7JJPs/IqKksiE9DUsTJduMfLYrQei7ldZz2l6nmFeUy+VyW7du/X01k0VZNzT7"
            + "/APKAF8dzcCgUAGnqzoI+hYBVSh/h7179/JZZ511CRFhcuiZSCqFqJRKrknjlSzcUK4q/OcSXsXVP6KBK8QBA8qA3iSd+piSzLrJ"
            + "2e+iKALombx7X50YksDRPTeEDCgDMrsNGSSjiqTviflK5iNrQA/mEI2D7b+fFRGgFBGlhVkCmchaKlTGDYwNEKiU5Bn1kVEf8dBH"
            + "tbyh8pRkX17l/fQHlxIRGDN67NE6CMByegxcSnv+tudvA8oAP/i//nXn3nSi04MSQIsIL1y4cFk+n8fygqnDQb1NfpW9P0BAuPyK"
            + "y7/u51kRkqbE9m3duvX1gdV36TIf8aERuq2t7VVmdiaOE1g6tpGIyJNPPvnvkyZNyr/fT9bqy7NPmDCh7qEHH1rmsTDm0r5r197e"
            + "3jZ69Ohct0BpoAApZobbbrvt4iVLljwYRVEh2SkPwJxEm/v37y9s3rz554VCYY8vDi6dYiiZXVMZoy4iBADO71ZHREWKVLZpqaYp"
            + "k3sVEVJKERGpdEe+FURNyVnYnG2LiCQshIAMBCACpd0lRBSkHpJN3dsk4yrEzA7qwrpBE4//2GlDhwwZaoyJvdTHNi7mcrn8Pffc"
            + "s/jyyy+//bAggogIo0aNCtrfeut1ZnbFYjFiZudcggyyZfdBPSsiLib4V5KISs7FeHf37n0TJkyo7+4dDTATmBlaWlrGP/roo69r"
            + "rSGKooIm0oiKnDhOA6FUbSFhV8jCXbqZGEAIk/LKBMkEZCcuQTTTA7lLPj5gGoIKC3Shtmk+oxfbAJye+k49Eh3JZ/bXJ/mQZKwA"
            + "fsSYnvQCgEnVB6UOgj8Xgy684IJJax55ZEu25miAvaBkq8+6deveOG/evON27tz5l1wul1dBEDKzFS7B2EzJ7mRGSsCzNI5jAmIE"
            + "IZWcw5C2T1SDQuWPWONUdTEBMBIygLAAMkKyUVEQWZJJ9P0zAXHSJzEREkIC3hEgEwH7+wMIExAQpofNYjIGJGIkTNoRMkFy0Emq"
            + "Gq3WmnK5XN2+ffuKFy9YMHnNI49s8XVKh5W8uzl+/Pjc6tWrr3q/nJg10LRr1+5da9as+fbkyZMay+OVw6KCyn1jD4KOHTs2PPXU"
            + "Uyccf/wJk5Qi5ZIzJDBN1KAIiM9kJP/9CbDWFCqltIi41Ih6o8wiIskRN0kVMKbqwFhj0iSRSlWTSFqkSUiEiMpaGzvnjFY6IEUB"
            + "EaG11jjHTimidI+jZO8DSalnuu0n/R9TEuxJAQjEcdy59dVXX3thw4atL7/8cqH8+WtUoxrVqEY1qlGNalSjGtWoRjWqUY1qVKMa"
            + "1ejvj/4f2xdCuI9zoWMAAAAASUVORK5CYII=";
    private static final String ICON_BIOS =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAkW0lEQVR42u19eZQV1bX33vtU1b236QaaSW0Igy0gtgwSFEHRCDSI"
            + "GJEv+hySqJhAlHxG8tCneWZ4L1F8+V5MlonDMzGIyRMEJQHRBMWwggyi4oAMEmKYG2wa6OH2HarqnLO/P6rO7eru2xNDEl0cVi26"
            + "q+sMdfY5e/jtfXYBnC6ny+lyupwup8vpcrqcLqfL372Iv0cnI0eO7DJ+/Pizbdv2Dx065Lb1PCICAIBlWVBeXt77kksu6VtXW1dX"
            + "U1Oj2lOvc+fO9MUvfrF04DnndD5w4ECt7/vt6q+wsJCmT58+aOTIkSUHDx48lk6ntfnbp66Ygd9/3/3X1NfXu8zMyWQyNXfu3InR"
            + "v+erh4gQi8Vw4cKFP+awHDhQ8fHE8vISAAAialbP3Bs0aHBi06Z3Xzf11q5d+/s+ffo4LfVp+uvbt29s/fo3Xzb13v/gg7UDBw5M"
            + "IGLe/j4Vk9+3b99YXV2dYmZOpTJJZuaamppMv379Yi1NpBDBppw4ceKZzMy+72dS6XQtM/Mbb7zxQr46iJir9/Svnp4b9JeuzWSC"
            + "Pu+///6p0bbz9ffD//zPG5mZ0+lsbSaTqWZmfvTRR2e1NM6TVehUEuCsM8/qFIvHSUqZjdm2I6XMJhKJeO/evYvaaqNv375naK2l"
            + "lFJbQjjMrLt06dIzFothtA+zgpVSgIgw8JzSkVprKQQ5zEBaa9mnT5++AADM3Kwfc69vv36lWmuJyEREllJKl5SUnN1SvX9qAuRe"
            + "DpgxmCQCCv4nIiCiNhmrbdsOEVlhQ4CIJIiwNZ6MiKCYdVAvIAwRWZZlWe0YriIiCxEp3BlERKdcRtLfix1prUHrYDu3Z0tbliVy"
            + "9cM5JyGoKQGiqzP8mYN6wRW25bQ5EZF2mZnCvvWnmgBkVqwOpoVAm1WJHSAgmVXJrHVrbCRgR9Rs0rTWqs3dirnGQhICaK3lp5oA"
            + "udXKwcXceEW1wU4iS9tMCLephua65IZ6Sim/zbGGNZkxVw+CpQOnUhW1TuZkG9aCiMDMoLVmZgayiECBBgxWqyBCw4qarmhzz7Zt"
            + "Jzf5aCYJSAgBRJTrw/SntQbLspBI2E3oZvh7My2oiYqZY12mJBKJQjP5pk/DTk+WYD4pBBBCgFIKlGq8QKWUoJmBIhMLzJDJZnUg"
            + "E5qzWHNPSily8x9wIGAAnUwmW3xzz3UZEexgIhse833fb6k/M2allAjkDEUVgUJmzjvZ5p3/oQQwq1ApBYWFhTR+/BV9x4277PI+"
            + "ffoMcBxH9OzZ8zwE0KA1MBAhAyhm/b0HvvfjQ4cqtluOYxvDJ1xlRES2lFINHjx4gtYMgshCBGJmOPPMM8ueeeaZ7ygp60mQg0iI"
            + "gAKJ0LKEg4gFpaXnjGWltBAWaa2JmXV5efk3npn/TE9hCaGCWWPMbSsCRI6NHTP2yxxqUMxMzKyHDRtWvmLFip8zs0qn0/X79+3/"
            + "65sb39ywatWqXclkUkfn4B9mbCEizJo16+KPPvrobc5TfN/3lVK+7yvfFG5n8Xzfl1Iq6Uvl+8pXAUtrswS9qKBfpdrdn/KVH1bx"
            + "VSv1tm7duuaWW289vz2yrG3ZcwIrv2vXrjR//vxHpk+fPidgATKLxJqZCRE1M1gkyAq4K2ujsTCzRGStdchiONdwoB4hARFYRBSy"
            + "jYAtaFaglfaC96WQNzdmX0TkIApACFRJDrQnqZSWiKEyEAoWDPoJ1WOwhEAKuBQBgAZm1lppDQAaMLiHiOQ4ThwAYPnyl352553f"
            + "uO/QoU/8490JeLwrv7CwkJb9ftn88RPG35rNZuuJKE5IhIRAQKBYaQAC5kAHRUDg4JeGXrlhFAhIzUbFAAyoQ2Wk6UhCYoUTxjoq"
            + "dMFMdsQoBAw6AmYOBDAQ6LBtRNYABKABNIRClhvsECEEITKBApCspdZaxmKxgnXr1i276qqr/k99fT2faqu5Eej1P0/8zxxm5mw2"
            + "XRuwGKl8Xyo362ZUB7b9p6VorZXv+xkppdJaK621MljTT3/60xlGMHeUHWFHJ19rDWPHju2xZs2aKqVUOtjyCEIIUlJpyw7M/k8+"
            + "+WS/kjKDgdFFprNw8xMEEhRCI4sCDpIzfMisVsMyor+HoybzAwYrT3O4DRgCYYqIFjNLzVoDhzo9IDV9a61ZBtUZlNaaGTSwllqx"
            + "AgIQQiRKSkrOtW0bpNYSI5ayYqWVJ2HsJZf0fP/99+s6qh11SAsy2+uuu+76V8uyQHoSgHK6sbRsy1m8eNEPfvHzxx7ftXt3rZSS"
            + "gQNmYaxfAxeEbAANmGbshqilbFRADHkNAob8O+TjDcy8YXDMAEGbOdzItG2s88hjwAygtWLzdwRAHax40FoDAoJlW9ivX7/Cu+++"
            + "+/Zbbrnlp1JKKQQSABJLlvFEIn777bffdNdddz11yliQeZlevXrZ+/fvP6i1Vp7rub7v+67rZpiZf/ObZ7/7WfdgPfbYY7OYmT3P"
            + "c6WUynM9V2vNmzdv/nNTpPaU8P5Ro0YVZ7NZllK6vu/7nu/5WmtVWVlZefbZZydCAyZnORpr82Rcpr2T3W57xmrbgYF9xhlnWBUV"
            + "FXvCBeh7ruczMx+uOvxJnz597I4SoMNYUFFRkePEnAaNhkEjIr399tsv7t69O4OIIKVshlIez2XYgLmOt532XC2N1fQrpQREhMrK"
            + "SvnBBx+sRERiQIkUaHfxWKxTQUGB6CgBrI6yICLCUKUkQiLgQHBWV1fvY2YQQjQy+U+lWtZa20autARftzVJ+do2baZSqaMGqzMu"
            + "C2Bo3Vlx8qEIaoALAcASgfbTIAv5n4JnH884mtZpSsion0BrAIPxHQ/rt1pBB/P6Ts3oEFkzQM76IUF2dAv/I0tHrdL2PmuIoFTg"
            + "XwiqaQAtAAnJtm2yLCsnT/KVpkiqlQ9Yy+uvC+9nXVfnSI+UwxG4lbeIqoOn3PfQzr7zsae2iGTa0FrpqEUeuFvJSqXSSkp5fDuA"
            + "maGoqIi++pWvXHh2aelgRERmZuPDFUJYWkrdt3//zyulNKIgRgbQaOBjr72T1B7efTxsI9+EttTWCQFoYWXj9mRmLYSge+655xsV"
            + "FRUf2bYdjxBMEAkbEWDfvn27Fy5cuCmTyTQfVKdOnfDll1/+VfvRRt/XUitjA/z2t//7nai62thLhc1+btmjhce9A6JXR57vqCr+"
            + "/PPP/wczs+u6GelL5XvtR3mXLFkyLxaLNd8BkyZNGjh16tSvuxm3jpHJAGmIAAwECJoAEAiRhCWcAIbUOcBLUIMM+EcL2/ZM6gmO"
            + "k6IcCFgBM4Dr+ukA1MtBLAAaQLECYNAkCK6//vrvLFy48NfLli37WyMCUBgWoLQKwjqQwfjOMbT4Q+kbNKw0gCAAUAYaaOagaC2C"
            + "4RRMyt9F9Q3bVw3zBqCQALUGFEygAwdgwILM4hSAgNpXygMA6NKlS1GzHfDaa6v++uqrr86fPHny7W0NQEml2bgPdU5IyxNlI5+a"
            + "EqWvBkBgQiJtkRVvXeBa8e3btr2zcuXKrc0IkEwm9Y033jjzW9/61u9HjBgxTill8C6FiAoAlNYazjrrrBFjx4y5JjDGIqsNW159"
            + "/yw2wUnTuAhFzknNGggJfOXT5nc3v1afrq9ERqG19g1agIgWEYk9e/ZsfXjevEcrKyvlcWsFEyZM6B2AUQEWlMlkU4EQ/s39RlD9"
            + "I3fB8QjX9tY1Qnjx4sU/YmZ2s24mdPirVH1KDR8+vGtHVWarqRrX4AZsrDZalgVKKaBgN4QeJMhFWGnNMp8a2ZociL6wwV2ORy01"
            + "41ZKNWvf3D/euvlCUHI2T0MIEQGwZ1TxlsZsCBh9T6vp5EQHG23EAGIqYP/NXDoGT+/I5DW1mg2OlCfcsE0nkRl3cXExWZaFqVRK"
            + "p9NpNvfzjSVqfBIR9OjRQwgirE+lVDKZbFS3RQIy5NytSilu7b3zLbAOY0EkBLUwm81ejJnhwQcfnDZq1Kjxvu/7iEgiEh0lpfSr"
            + "q6s/2bhx49qlS5e+W1lZKYUQud1w4YUXdn3ooYceYsVsx+zY4cOHD8yePftHx44d02bnaK0hHo/j12fOvPj6666b3adPnzLHtmP1"
            + "qdSxbdu2vbFo0aJnli5d+rHZ4VENjZkhFovh7TNuH3Xzl2/+dr++/S4QlqD6+voj27dvX7N48eLfLHnhhR06JFDDmmugCANr1qxP"
            + "uZQz8zZp0qQSE7fv+76fzQYyYP78+XPMc2awhARvv/32K+0xUHb/bfe2CRMmnGH8CQAA11133aDoM3V1dSmDuZuA59LS0vjatWsX"
            + "NnbgNm77ueee+26nTp2wqZZ21llnWa+//vr8qN+3qT/7+eef/6+ioiJCxFyfxhDLZt2M53mullolk8nUkCFDEvmM0Q6joa2xjpwf"
            + "INQCzGN5sSBkqKurq1RKeZ7rZQUJMiYMMpIGLZVSmhmo/9n9z/v9737/8ZVTrhywYcOGIwAArut6SinPdd2s4zgF6XT6aBSbKikp"
            + "sZcvX/5qWVnZZZlMpg4AKO7EC1AgSSmzUkpJRHDzzTf/KJFIdLnpxpvu9WUQJmpZFjz9q6cfmTBhwoxUKl1DiFaiIFFoDKisl61H"
            + "hfqGG264r+LgwY/n/uu/Pp1PBhBRzjuNANha9Hc+oJKaTrxlWWDiKJt6hUL2wDkwrkEEQD4snE1cvxCOsIRDFsW11nHf9+NZN0uI"
            + "2LmgoKCrZVnxVCpdU9S5qHDu3Ln3R4kthHCEEFZYEkKInL/4hz/84d1lZWWXpdOZOktYBYlEorC6tvrYRzs+2qCUcuLxeCEzOOl0"
            + "pn769On3zJo1a6yRZePHjy+5aupV3/I8r95x7IJEQaLww82bVy1fvvyR/fv374w78UIGtlzXzd52222PDBw0KGGANuNXRm4IZQdE"
            + "8nxfaa2DkMwmziQj25rGp1LTVS+lzMV5Riv7vg9KKaitqXWDeBlBkcAEyHeYARHBCntUSnmWZVlPPfXU/x09enTXiRMnnDV58uSS"
            + "VateX2RZwgpOtLAuKyu7pGvXrmEURbAao0G/hgAjRowouvHGG3/k+75nWcKxHdtavnz5IxdddNHnLrrwokuvvPLKkr/85S/vO5Zt"
            + "YSAA5R133vHjLl26EABA+cTyy5hZSymlbdvOihUrfn7Z5Zdfee21195z6aWXDtu8efOaeCJeYJFF3YqLO1/xhS8MbgYqRuYQAZxz"
            + "zz237+DBgwuGDh1aVFZWVlhWVlZ03nllRUOGDCk899xzOxUXFwtzkievGtqtWzcxc+bM8QMHDhwWLmokEgTAWqkg1K9Pn88NVQaO"
            + "xQYsqCVvEIazp4IIM9i/f/9ftm3blrIsC6SUNfF44v7y8ok3aRlEnRUUFHROJBJUU1OjjTFv2ELIvxEA4OqrvziuU6dO8UzGrYvH"
            + "ncK9e/dunTlz5v1VVVWSiODPf/5z5Te/+c0vrlixYo+wLMf3pRxy7pBLx4wZ02vlypWflPQu+RwikgmZ37p169u1tbVaCAH79u1z"
            + "lyxZ8v9KSkrOyWQyRwsKCronEol404WLYbiMlhpsx4FFi57fEQThELHWOmiftQ7UH1lZWbnrgQceuG7JkiUfNSNA165d6Xe/+91z"
            + "l19++Q1tCQ6ttWRCCwM7vF1mOzXYFBRqQAAAUFZ23kAAAKmVFlrIurq6Y7W1tSrcNaoJDyXDAseMufjKgKcqjYi0/KWXflJVVSVt"
            + "2walFAghYPXq1RUbN2787RVXXDEjlUodi8Wc+MUXX3zBypUr/5isTSaZWSOC4/tS3j5jxo+3b9u+denvln6YyWT4v//7v/+wYMGC"
            + "/oboyWRSRuyCgA2GL8/IQEjQqVNBBKAAYGYZHfs555xz3vz58z/YtWvXmZs2bapuRICrrrqq7PLLL78hnc7UkSALOYyWwkiQFJhz"
            + "XpYVrOvWjxshQs5hQ4IsZtaXXXbZtdXV1VWO41BpaemQmTNnPh4cjgMgImv5S8ufSKfTHBp3TQU7KaU4FovB2QMGXBhODgEAfPD+"
            + "+x9E1V8TDv/hh1tWX3HFFTOM8lBaWloGAH98Y+2atbPumEXAoFlp3avXmb1/+7+//eDezfeuWfHyikdfeOGF1zZv3pzKZ0g17Egw"
            + "YZVGMQgjSw0Qmgtx1ABAruvWFRQUFI4ZM2b4pk2b/tyIAGa1WYRkIpR0cMpEMzA1WMVh0ypQM5GRom46aGqlcc6ZbzGznjZt2l3T"
            + "pk27KypoPc/3HMcpfO655x586MGHng/ZU47daKVzI2VmKCwspC5du/YM1V4CADhy5EhtPkXs6JGqo9FJO+OMMwYhIix/6aXtr7/+"
            + "+sKJEyfenE1n6103K4UlYNjwYZcPGz7s8rlz58o//elPv5g3b95DGzZsOGrsk5ADqKZEaWQ0hvHE1CBiCQDAduzO0vdh06ZN25oJ"
            + "4ZUr/7hj1auvznfi8cJYLFYQi8UKYvHcFXccJ7xsp2GfaTCnhvKsVmPOB34CHVicnudlPc+r9zyv3nXdOs9zs4jB6slkMlnLsjBi"
            + "MXJO9eWGlRachKFGB+9838/rC/R83w3YRMDrQ00K6uvr+bbbbrtt2bLfPRIviBfGE/ECy7Li2Wy2Jp1O19i2radOnfrt11577eAN"
            + "N9wwRDUyxqiZEhkO2UJEC5At8zMiWgBgaa2tqsNVh+bec8/4N998s6qZDKitrdPX33DDzFtvufXXQ84bckEgOBAcx3Ysy3IEClKs"
            + "ZO/eJSPGj59wMwJrBqAmx6nyWM4BAcxWtWwr3jRkRCnlSSmzX//61x/s1atXr+uvv/5uz/MazOucrgsUwY28aLfUAi8sSBQU5PwX"
            + "AKB85YfHmaCiosK/7rp/uWf69OlP3n777XePHTv2q126dOkKAOB7vuf7Mt2pU6eCp556atP27dvP2LJlS32IgxkABphJIyJlMilv"
            + "5syZo/bs2XOQiIiZWQhBIdShpZT64MGDqYMHD+YPZW8vejhu3LheJjTPl0E0NDPz0/OfbmYJW5YF69ev/31gNWZrmZl/+ctfzhkz"
            + "ZkzxhAkTek0qLy/51a9+da/vS85m3UwmHUQbl5dPPBMAYOrUqZ8L66a01qq6ujo5YMCAWDweh+3bP1obbXfGbbcNM3ZM9OT8k08+"
            + "eQczc11tsoqZecnzz89ryfgcOnRo4Zy754x7d9Om15iZPdfz06lMipn5v+bNu8k8++KLL84zLknP81yttaqrq0v169ev7eOwTdZJ"
            + "MzQ0yuuaQhFSSnAcJzRCUAOzNmuB8gTZhTaEGxVQ27Zte+vNN9+sNs+8sXbtT0aMGFE+atSo8nQ6XcPMesyYsaNWrXr9ZXNWuMk4"
            + "KJvNwr59ez8cMuTcS027I4YP/zwzfxiFGhzHgWFDh5WHHj+LmfXe/fu3FBcX09y5c692HCchSOCx6mPHHnvssVVbtmyp37Jly9oF"
            + "zy6Ysnjx4mfKy8u/7Hm+ZGY9dPjwixFxUTBPFB7+4BxbZGadSCSEMVrzAW/5EN9maGjTsIqoQz2cUM6xPwpMgdbQTh267xowCMjt"
            + "DikleJ7HnucnI4KSiouLu0Zti9DHQKy1xFCt2rJl67rJkyfPNrr2NddeO+fBefN+W1VVJU2I+Pgrxve5YOQFV/ue71m25SAivfXW"
            + "xre7d+9uP/DAA8ujY12+fHlRbW1tfVFREdbU1Ki1b6xdOmnSpK8Cs0ZESiQSBQ2sg5t5xhCRIDLB+QjQunO5Dcg4sivYYDmokdr0"
            + "zYYE0KAJAKCgoKBbly5d6Mwzz7T79+8f+7d/+7erP//5kVcrpTyBggBAV1RUHAgFN0f5vGaWSgeQ76rXV70R6vuO5/le//79hz35"
            + "5FOP9O7d2wEAGD364p4/++nPlsXjcUsza9u2ncrKTyrWrl23t7Ky0tv5l51vSSmzyWT9EaWUd+edd85IJBKYTCZ5wIABiWnXTpvN"
            + "zBpFQOBDhw7tzbuqMRgfEVoUWunHFRfUYYc3Nf69pbwKRv8WKBzf9+W353z71zNnzqoSRFRQUNCrR48ePZRirZWUKJC01rR+3foP"
            + "gwnXUX1ahxoFAgC8sWbNwQ0bNiwcN27czdlstt7zfe9LX5r+rQsvHDVl3949284/f+iVXYu7xqWUEsIDG08//es5xh24dt3aFwcN"
            + "HjRaCCG10jR79uyfX3TR6Gl79+75YMSIC64pLT17YAifECLSyj/+cXlEZTeHPQABgqP5jFF14QTiLULQrenlOA5YlgUTJ048g5lZ"
            + "SulKKZWBo5999tl7mgphAIDVq1fPl1KqTDqTcjONjy9JKd1sNlubyWRSRpi+sGTJfxnY9+qpU/tKKVU6la6VUrpHjxw5WlpamoME"
            + "xo4d2622traWmTmTziTT6XQyeuIxk8mkXNdNMjNv3LhxSefOnQ0yAkOHDiusrq4+ysycyWSSRpkwJZvNptJhmpx169YtTMQTubpL"
            + "lix5KOeS9IKTnMlkMnP++ed3siwLbNvOO4cnJe3NmDFjujX4hGUuMOvZZ5+9N0oAIzvWvrH2uXwYfb6y9MUX53Xv3l2YgU6bNq0/"
            + "M7MhWnV1dbVJvmSIdOXkyb337d27JXe01fPcrOtmpNTK3Fu/fv0S40eIwsXXXntt/6NHj1ZFAs4y2ayXigZZvfPOO0sHDBjQqM9G"
            + "BAiP0qZSKf+cyOLosE84p2ZeOq5n2fllpb7ve0opycyKEMkODlVD2XnnXaS1BkQmBGzuJ21S9uzdt+Xs0oN/S6VSdYgCEAOhBgDg"
            + "eV6murr64K6Pd32wfMXypUuXLt1hdHStNdTU1Kb279+/3fdd17Zjib17975fX18vjT+AiGDlq69WjBk7duR999331Wuuuebe7t17"
            + "9HccO15XV1NTUVGxeeFzz837+S9+sSqVSnFUOyEiWLZs2Z6dO3f2v/eee+6YNHnyXd26desthKBkMlmzf//+dxcvXvyTRx99tFnd"
            + "qKGPgEQBJENf+9rX/mXPnj3bLdt2chERwZk0ZGbetWtXxWuvvZZXlgARwcMPP/yV9oYmmgPUZutGd0DU2V5YWIg9uncX3bp1o+Li"
            + "4kZX56LOaLxf0XGYurZtQ3FxMfXo0UN0795dFBYWNgNdo9u6e/fu4vzzh3YaNWpUl4EDB8YTiQS2ZudE65aUlNgXXHBB0YUXXthl"
            + "0KBB8Xg8jlEVPBo5ntsBrpuRUioppfJ9X7Vn7p544om782XugksvvbSX7/vs+34mnUrXZjJu0vO8lOd5qaz5P+ulXLdh20nZwIIW"
            + "LFhwXz4CdETuNInB71A4SWth9a21FWWX+eo2Pb4EALBkcQMBtNZKS61831fZbDaVyWSSXjaYL8/zUl7WS2WzmVQmk0n6vp8JDM3y"
            + "Ps1YUP/+/c+0LAsymYwnLBEPtD6TO4eBw1Qw0axSbYV8tAhWtcNAMYZhU7O9pcCv6PMtRXm0AK1Dvoi+aN1mBMLmyjxqNHOjo20b"
            + "o4kILen7nmVZUFJS0h0ADjQiwJo1a/6ye/fuvw0YMKC0zdDEUA0D3aBmmonOd+bqRGI8O3rQ4nj7a0/dSJyUbkrAcBe3AUXYzu7d"
            + "u3euWrVqe7MdsH//fvfmm266+Af/8R/z+vb93DCltGJmyax9ZlCIKMIzBL3P7t9/kIaWIYjPXChok5CWpgoHEYHv+7Bnz54drufV"
            + "ACutNbistc8MWmkFiGhXVh7a9f3v/+D+gwcP+s0IgIiw8a23jkyZMmVWYWEhmSwyhsJCCPB9n8snTSp9ecWKj0EpT7GyTK6FaMTw"
            + "Z73kyyWnlKKvf+1rE959771DRIRSSg69Zxx4ZhFc12sWuNUIjDOqVn19vW4pVCWbydRHMHodWRWqoyEun6IJbyafG8Jy2KRz0TW1"
            + "tbWhN4/zO2ahGVBntSSQ8mkEYaQEN5ZH2Cau9GkiQjtjUSOurgagMF98bYfQ0NYEZ+TAsmbghniYPIPKxz8/Q6u/sR4UvrUKssxy"
            + "vsPfJ4SGthbpEM3p2ZI6d6Ka0D+DAM5zTxkyBJF9rAOFpeMv2mECBFFh2OK2/Ged7PYahu05YMKhI5w16xPVAjtcW8og/U6g91Nu"
            + "4nv37j34U5dl/DiIaNs29Ovfb0R4I5clVisllT6FiqCZ3HNKz4nXVNcktdbK86TruZ4vPenW19dnxowZ08O4AvPFlZ7sy7Ks3HUq"
            + "no9eBrOaMmVKX9d1cxkIPddzmZn37t27s2fPnlZHYZQOC6N4LIbvvvvua1prlQ3xcIMHvffee68OGDAg/lndARdffHG3XX/72/ta"
            + "ayWldLWWyvO8lNZavfLKK08ez9GodnvEjJ2QdV3+wx/++MuRI0eWs9YaBIElLEtKKS+44IJJ69ev3/n444/fuWbNmrc8z5NCCIzF"
            + "4nYiEXecWMxyLFsIKwh3dhzHtm3bdhzHISLBHCY4DvJF51JehT4BKaVSIR6VC1QJc43mQhaNxS6l9JhZW5awCEkgETY9QRBmcxes"
            + "tVJay1DFDrJ4BaF1CAxMAsWwYcNH33jDjf/ZqbBTgfJ9j0LnAAYZIun5RYueMNHPJyOha6tsaMCAAfGqqqpKKaXreZ6rlPKllMrz"
            + "gu0YThh7nsehavaZSdznuq4bnozPQfHvvffeq506dcLj2QF4PETQWsPsO2ePffyJx9f7vp8OdlKQRpKBNWiQKBqynoMGYMzlDW0G"
            + "ZOXVDUgHoS8NOzAaSq9ZM0GQ9C8MPkYiQt3wLJmDhO3b4ZobJZEmQh1NY4/MBGRZQRSGBq2VtG3bklJaEyZM6LVu3bqqlgyw1kqH"
            + "P1BgWNHb77y93xJi2xVXXPFlRGTf971w5xJaKCBIGY2gje8aggRPggQCiJCNECISQkAsQYKC6DcgQsqF9iGiRYiCiIQQiAhkkyBB"
            + "RCJAeklYJIgECYFoI5EgQoGAFhJaAGghEgkkQUiCBAgiIQBIIILAoG1LCGEHH3wQBASWhZZAQoECLQQKTqdorQDYi8ViBel0Ws+a"
            + "OXPky6+8sut4Jv+kCOXZs2dfcvTo0dqooz3njPC8lPKDfw0lOGcQvUwezujvQS7SSPH8Zs9H2F3unpZaKV/5OnQYRfN8RttWKhiX"
            + "lg33Tf1QyJr/XROAEPVrb9z45suXjL2kZ1OfR4fn8fgrNmShLTuvrOiub911+5QpU2b36dNnUHRAQWobwyZytoQVxgxpzSCj2FWI"
            + "l0jLsqyYE7MAGvJQaKXBl74RujKMv6fQN2uF55m1EBYhhlA5Afi+T77va8Agmi/YjUiaWWvWEhjIcRzLcZymuz0XciqlhLq6urpt"
            + "27atXvDMggefW/jce67r8omu/BNWWKNSv1evXta5555b3Ldv3162bVs9e/b83L9/598Xde7SuUBrLZVU2ok58e9+97vXv/TSS69a"
            + "loVSyvD7GoHigYhYX1/v33HHHbfOnTv3fzzXywICOY7j7Ny5c+ttt82YmM1m0korUFJpQQLCj8uA1lo89dQv/3f06Ium+r7vAQPY"
            + "ju0sXbr059///vcfiMVi5Pu+QkS0LIsYGLRSKpPJ6ocffnjel770pTm+73sEBMIWzoYNG1753ve+N8u2Hairrc1WHanK7Nu3L+t5"
            + "HudDNo+nnPD3A6Jh24cPH5aHDx+uAoAqAICioqItc+bMqerStcsArXRuJX/88V83b9myJdlauxUHKrab1W+CkTOZTNVbb22sbO2l"
            + "s9nM4YiHSwMAVFRUfLh9+/b61vqrrq7eldugWoIA4VRVVe1YvXr1wXyLrqXvEfzdCZAPiDOnUwoKEsia/RyeEmIqQljCWMdN/a4m"
            + "CBiiQb85wIVlLBZD13U536Hr8Ger6eZmrZmIcvGo+bQ6xCABR9NJNU79INV7kKr3ZOr51skUzM1ybqqGUxWImDtTpYJUwQ0v1gQw"
            + "01oDh3GJGpiIcwHClEsp3HI6AGmm3cgWjKQzaOmrHbnvzHAj4uRONZ4qkPGUf8QnmpY+d8aqHe9ickQ3TQvdjkUQyWiYOx5F7d3F"
            + "TXaHfaq1yVMLXwaH2IIQlkiKCRkmtWgN9s2pTRxaE8HW9/MlBcnvLmSAXBYvbvM9bdtuwLAwF+Hx6f6OGIZHKhsOr+lG3+Zqw2xn"
            + "rbUEBBAocudt25H2jJhZGxFgMjy2Q5sLwgkjk89/B+fGKSVAMplUyWSyFhHB8zwPg88DWocPH65ty/lxuLLyWPgpQ+lL30NEStWn"
            + "ki3xZMNlqqqqDiIiKaU9AJBCCDp27Fh1WwblkSNHKgKYQXnMykNEqqutO3rK4OVTTtlwQmbMmDEqk8nkrNYFC555wHGcNj9n26Vz"
            + "F1q9enUuC0pNTU3tlClT+rZkeZp7l1xySc/Dhw9/Yurt2LFj0+DBgwvaqjd48OCCv+7c+b6pd+jQoQOjR4/ufqKW7ik3xNpTvvCF"
            + "L5w1ceLEcR999NH2RYsWbW1Ni4mqlcXFxeLW2269rGePnj2XLVv2+jvvvHOstXpGpRw+fHjn66+/fnw2k3UXPLvgTwcOHPDa09/Z"
            + "AwbEv3rLLZOICBctWvT6jh07Up+FsJrT5XQ5XU6X0+V0OV1Ol9PldGlS/j9CzJ2nNrwhiAAAAABJRU5ErkJggg==";

    private static void addOptionRows(final Activity a) {
        try {
            // la instancia 2 usa las copias "B" de las pantallas (SettingsB)
            if (a == null || a.isFinishing() || !(a.getClass().getName().endsWith(".ui.Settings")
                    || a.getClass().getName().endsWith(".ui.SettingsB"))) {
                return;
            }
            // el boton viejo de General se oculta: ahora vive en la lista principal
            int wifiId = a.getResources().getIdentifier("btn_wifi", "id", a.getPackageName());
            View old = wifiId == 0 ? null : a.findViewById(wifiId);
            if (old != null && old.getVisibility() != View.GONE) {
                old.setVisibility(View.GONE);
            }
            if (a.findViewById(isSecond() ? SECOND_BUTTON_ID : WIFI_ROW_ID) != null) {
                refreshMacRow(a);
                return;
            }
            int langId = a.getResources().getIdentifier("btn_set_lang", "id", a.getPackageName());
            View lang = langId == 0 ? null : a.findViewById(langId);
            if (!(lang instanceof TextView) || !(lang.getParent() instanceof ViewGroup)) {
                return;
            }
            TextView ref = (TextView) lang;
            ViewGroup parent = (ViewGroup) lang.getParent();
            int at = parent.indexOfChild(lang);
            View line = at + 1 < parent.getChildCount() ? parent.getChildAt(at + 1) : null;
            if (isSecond()) {
                // instancia 2: fila MAC y fila que cierra la instancia 2, arriba de "Idioma"
                ensureMac2(a);
                at = addOptionRow(a, parent, ref, line, at, MAC_ROW_ID, "MAC", ICON_MAC,
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                if (gameStarted) {
                                    macBlockedToast(a);
                                } else {
                                    macDialog2(a);
                                }
                            }
                        });
                macRowNow(a);
                if (Pokewalker.available()) {
                    at = addOptionRow(a, parent, ref, line, at, Pokewalker.ROW_ID, "Pok\u00E9walker", Pokewalker.ICON,
                            new View.OnClickListener() {
                                public void onClick(View v) {
                                    Pokewalker.show(a);
                                }
                            });
                }
                addOptionRow(a, parent, ref, line, at, SECOND_BUTTON_ID, "Cerrar Instancia", ICON_SECOND,
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                closeSecondInstance(a);
                            }
                        });
                return;
            }
            at = addOptionRow(a, parent, ref, line, at, WIFI_ROW_ID, "WIFI / Multiplayer", ICON_WIFI,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            open(a);
                        }
                    });
            ensureMac(a);
            at = addOptionRow(a, parent, ref, line, at, MAC_ROW_ID, "MAC", ICON_MAC,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            if (gameStarted) {
                                macBlockedToast(a);
                            } else {
                                macDialog(a);
                            }
                        }
                    });
            macRowNow(a);
            at = addOptionRow(a, parent, ref, line, at, SECOND_BUTTON_ID,
                    isSecond() ? "Cerrar 2da Instancia" : "2da Instancia", ICON_SECOND, new View.OnClickListener() {
                        public void onClick(View v) {
                            if (isSecond()) {
                                closeSecondInstance(a);
                            } else {
                                secondInstanceDialog(a);
                            }
                        }
                    });
            // una sola fila "Firmware y BIOS" (una sola carpeta con los tres archivos)
            View.OnClickListener firmware = new View.OnClickListener() {
                public void onClick(View v) {
                    firmwareDialog(a);
                }
            };
            at = addOptionRow(a, parent, ref, line, at, FIRMWARE_BUTTON_ID, tr("Firmware y BIOS"), ICON_BIOS, firmware);
            if (Pokewalker.available()) {
                at = addOptionRow(a, parent, ref, line, at, Pokewalker.ROW_ID, "Pok\u00E9walker", Pokewalker.ICON,
                        new View.OnClickListener() {
                            public void onClick(View v) {
                                Pokewalker.show(a);
                            }
                        });
            }
        } catch (Throwable ignored) {
        }
    }

    /** Inserts one row (and its separator) at the given position with the look of the "Idioma" row. */
    private static int addOptionRow(Activity a, ViewGroup parent, TextView ref, View line, int at, int id,
            String text, String icon, View.OnClickListener click) {
        TextView row = new TextView(a);
        row.setId(id);
        row.setText(tr(text));
        row.setTextSize(TypedValue.COMPLEX_UNIT_PX, ref.getTextSize());
        row.setTextColor(ref.getTextColors());
        row.setTypeface(ref.getTypeface());
        row.setGravity(ref.getGravity());
        row.setMinHeight(ref.getMinHeight());
        row.setClickable(true);
        row.setFocusable(true);
        Drawable bg = ref.getBackground();
        if (bg != null && bg.getConstantState() != null) {
            row.setBackgroundDrawable(bg.getConstantState().newDrawable(a.getResources()).mutate());
        }
        row.setPadding(ref.getPaddingLeft(), ref.getPaddingTop(), ref.getPaddingRight(), ref.getPaddingBottom());
        Drawable model = ref.getCompoundDrawables()[0];
        if (model != null) { // la vista de TV no lleva iconos
            byte[] png = Base64.decode(icon, Base64.DEFAULT);
            Drawable d = new BitmapDrawable(a.getResources(), BitmapFactory.decodeByteArray(png, 0, png.length));
            d.setBounds(model.getBounds());
            int color = a.getResources().getIdentifier("dm_icon", "color", a.getPackageName());
            if (color != 0) {
                d.setColorFilter(a.getResources().getColor(color), PorterDuff.Mode.SRC_IN);
            }
            row.setCompoundDrawables(d, null, null, null);
            row.setCompoundDrawablePadding(ref.getCompoundDrawablePadding());
        }
        row.setOnClickListener(click);
        parent.addView(row, at++, copyParams(parent, ref));
        if (line != null) {
            View sep = new View(a);
            Drawable s = line.getBackground();
            if (s != null && s.getConstantState() != null) {
                sep.setBackgroundDrawable(s.getConstantState().newDrawable(a.getResources()));
            }
            parent.addView(sep, at++, copyParams(parent, line));
        }
        return at;
    }

    private static ViewGroup.LayoutParams copyParams(ViewGroup parent, View src) {
        ViewGroup.LayoutParams s = src.getLayoutParams();
        ViewGroup.MarginLayoutParams l = parent instanceof TableLayout
                ? new TableLayout.LayoutParams(s.width, s.height)
                : new LinearLayout.LayoutParams(s.width, s.height);
        if (s instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) s;
            l.setMargins(m.leftMargin, m.topMargin, m.rightMargin, m.bottomMargin);
        }
        return l;
    }

    // ---- instancia 2: guardados propios (carpeta users/instancia2) y menu de partida adaptado ----
    private static final String SECOND_PROFILE = "instancia2";
    private static String origProfile;
    private static boolean origKnown;
    private static boolean userDirDone;

    /** Classes of the app by (possibly cloned) name: the second instance may use the "B" copy or the original. */
    private static ArrayList<Class<?>> appClasses(String base) {
        ArrayList<Class<?>> r = new ArrayList<Class<?>>();
        String[] names = new String[] { base + "B", base };
        for (int i = 0; i < names.length; i++) {
            try {
                r.add(Class.forName(names[i]));
            } catch (Throwable ignored) {
            }
        }
        return r;
    }

    private static void setProfileName(String name) {
        ArrayList<Class<?>> cs = appClasses("f0.h");
        for (int i = 0; i < cs.size(); i++) {
            try {
                java.lang.reflect.Field f = cs.get(i).getDeclaredField("h");
                f.setAccessible(true);
                f.set(null, name);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Called by f0.h.w() (settings loader) right after it reads the profile from the preferences. That loader runs
     * every time an activity starts or comes back (also when a save is imported), and used to put the profile of
     * the preferences back, so a save could land in the wrong folder (instance 1's) until the next tick. In
     * instance 2 the profile is always its own folder; instance 1 gets what it loaded.
     */
    public static String profileGuard(String loaded) {
        try {
            if (isSecond()) {
                return SECOND_PROFILE;
            }
        } catch (Throwable ignored) {
        }
        return loaded;
    }

    /** The profile (user folder) instance 1 is really using, read from its own preferences file, not instance 2's. */
    private static String firstProfileName(Context c) {
        try {
            if (c != null) {
                String v = c.getSharedPreferences("_DraStic_User_", 4).getString("_CurrentUser", null); // 4 = MODE_MULTI_PROCESS
                if (v != null && v.length() > 0 && !SECOND_PROFILE.equals(v)) {
                    return v;
                }
                if (v == null || v.length() == 0) {
                    return null; // instance 1 uses the default folder
                }
            }
        } catch (Throwable ignored) {
        }
        return origProfile;
    }

    private static String readProfileName() {
        ArrayList<Class<?>> cs = appClasses("f0.h");
        for (int i = 0; i < cs.size(); i++) {
            try {
                java.lang.reflect.Field f = cs.get(i).getDeclaredField("h");
                f.setAccessible(true);
                Object o = f.get(null);
                return o == null ? null : o.toString();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * Instance 2 keeps its game saves in DraStic/users/instancia2 so they never collide with instance 1.
     * The core ("User/..." paths) and the app's own save menu both follow this folder.
     * Nothing is written to the shared preferences, so instance 1 keeps its normal profile.
     */
    private static void applySecondProfile(Context c) {
        if (!isSecond() || c == null) {
            return;
        }
        try {
            String cur = readProfileName();
            if (!origKnown) {
                origProfile = SECOND_PROFILE.equals(cur) ? null : cur;
                origKnown = true;
            }
            if (!SECOND_PROFILE.equals(cur)) {
                setProfileName(SECOND_PROFILE);
            }
            if (userDirDone) {
                return;
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            java.lang.reflect.Method u = bi.getMethod("u", String.class);
            java.lang.reflect.Method exists = bi.getMethod("c", Context.class);
            java.lang.reflect.Method mk = bi.getMethod("d", Context.class);
            ArrayList<Class<?>> ds = appClasses("com.dsemu.drastic.filesystem.d");
            for (int i = 0; i < ds.size(); i++) {
                Class<?> dc = ds.get(i);
                Object root = dc.getMethod("i").invoke(null);
                if (root == null) {
                    continue;
                }
                Object ud = u.invoke(root, "users/" + SECOND_PROFILE);
                Object bk = u.invoke(ud, "backup");
                if (!((Boolean) exists.invoke(root, c)).booleanValue()) {
                    continue;
                }
                Object users = u.invoke(root, "users");
                if (!((Boolean) exists.invoke(users, c)).booleanValue()) {
                    mk.invoke(users, c);
                }
                if (!((Boolean) exists.invoke(ud, c)).booleanValue()) {
                    mk.invoke(ud, c);
                }
                if (!((Boolean) exists.invoke(bk, c)).booleanValue()) {
                    mk.invoke(bk, c);
                }
                dc.getMethod("s", bi).invoke(null, ud);
                if (is32()) {   // carpeta de cache propia de la instancia 2 (ver motor_ci.py)
                    Object cache = u.invoke(root, "unzip_cach2");
                    if (!((Boolean) exists.invoke(cache, c)).booleanValue()) {
                        mk.invoke(cache, c);
                    }
                }
                userDirDone = true;
                startCheatDbCopy(c.getApplicationContext(), root, ud);
            }
        } catch (Throwable t) {
            // keep trying on the next tick
        }
    }

    /**
     * Instance 2 uses its own folder (users/instancia2), where the cheat database (usrcheat.dat) does not exist,
     * so its cheat list came out empty. The database is copied once from the folder of instance 1 (it only
     * copies when the file is missing there, so nothing of instance 2 is overwritten).
     */
    private static void startCheatDbCopy(final Context c, final Object root, final Object ud) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Object base = root;
                    String firstProfile = firstProfileName(c);
                    if (firstProfile != null && firstProfile.length() > 0) {
                        base = fsCall(root, "u", "users/" + firstProfile);
                    }
                    String[] rel = new String[] { "cheats", "", "backup" };
                    for (int i = 0; i < rel.length; i++) {
                        try {
                            Object sd = rel[i].length() == 0 ? base : fsCall(base, "u", rel[i]);
                            Object src = fsCall(sd, "u", "usrcheat.dat");
                            if (!((Boolean) fsCall(src, "c", c)).booleanValue()) {
                                continue;
                            }
                            Object dd = rel[i].length() == 0 ? ud : fsCall(ud, "u", rel[i]);
                            if (!((Boolean) fsCall(dd, "c", c)).booleanValue()) {
                                fsCall(dd, "d", c);
                            }
                            Object dst = fsCall(dd, "u", "usrcheat.dat");
                            if (((Boolean) fsCall(dst, "c", c)).booleanValue()) {
                                continue;
                            }
                            java.io.InputStream in = (java.io.InputStream) fsCall(src, "h", c);
                            fsCall(dst, "r", c);
                            java.io.OutputStream out = (java.io.OutputStream) fsCall(dst, "f", c);
                            try {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = in.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                }
                                out.flush();
                            } finally {
                                try {
                                    in.close();
                                } catch (Throwable ignored) {
                                }
                                out.close();
                            }
                            nativeNote("trucos: usrcheat.dat copiado a la instancia 2 (" + (rel[i].length() == 0 ? "raiz" : rel[i]) + ")");
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "cheatdb-copy").start();
    }

    // ---- instancia 2: ajustes propios, menu en la lista de usuarios y borrado ----
    // Instance 2 files use their own prefixes, so no user name can ever match them:
    //   _Dra$t1c_I2_Pref$_          (general settings)       _DraStic_I2_Prefs_<user>   (per-user settings)
    private static final String SECOND_APP_PREFS = "_Dra$t1c_I2_Pref$_";
    private static final String FIRST_USER_PREFS = "_DraStic_Prefs_";
    private static final String SECOND_USER_PREFS = "_DraStic_I2_Prefs_";
    private static final String SEED_FLAG = "_i2_seeded";
    private static boolean seedDone;

    /**
     * Stands in for Context.getSharedPreferences in every class of the app (apply_patches.py rewrites the calls).
     * Instance 1 gets exactly what it always got. Instance 2 reads and writes its own settings files
     * (name + "_i2"), so its settings never touch instance 1 and a deleted instance 2 starts from the defaults.
     */
    public static SharedPreferences prefs(Context c, String name, int mode) {
        if (name != null && isSecond()) {
            if (name.equals(APP_PREFS)) {
                seedSecondPrefs(c);
                return c.getSharedPreferences(SECOND_APP_PREFS, mode);
            }
            if (name.startsWith(FIRST_USER_PREFS)) {
                return c.getSharedPreferences(SECOND_USER_PREFS + name.substring(FIRST_USER_PREFS.length()), mode);
            }
        }
        return c.getSharedPreferences(name, mode);
    }

    private static boolean seedKey(String k) {
        return k.startsWith("_First_") || k.equals("_BasePathGeneric") || k.equals("_SystemPath")
                || k.equals("_GamesPaths") || k.equals("_PendingSystemPath");
    }

    /**
     * First time instance 2 has its own settings file: only the folders (games, system) and the "already shown"
     * notices come from instance 1, so it does not ask for them again. Every real setting starts at its default.
     */
    private static synchronized void seedSecondPrefs(Context c) {
        if (seedDone) {
            return;
        }
        seedDone = true;
        try {
            SharedPreferences mine = c.getSharedPreferences(SECOND_APP_PREFS, 0);
            if (mine.getBoolean(SEED_FLAG, false)) {
                return;
            }
            SharedPreferences.Editor e = mine.edit();
            for (Map.Entry<String, ?> en : c.getSharedPreferences(APP_PREFS, 0).getAll().entrySet()) {
                String k = en.getKey();
                Object v = en.getValue();
                if (v == null || !seedKey(k)) {
                    continue;
                }
                if (v instanceof Boolean) {
                    e.putBoolean(k, ((Boolean) v).booleanValue());
                } else if (v instanceof Integer) {
                    e.putInt(k, ((Integer) v).intValue());
                } else if (v instanceof Long) {
                    e.putLong(k, ((Long) v).longValue());
                } else if (v instanceof Float) {
                    e.putFloat(k, ((Float) v).floatValue());
                } else if (v instanceof String) {
                    e.putString(k, (String) v);
                } else if (v instanceof java.util.Set) {
                    HashSet<String> s = new HashSet<String>();
                    for (Object o : (java.util.Set<?>) v) {
                        s.add(String.valueOf(o));
                    }
                    e.putStringSet(k, s);
                }
            }
            e.putBoolean(SEED_FLAG, true);
            e.commit();
        } catch (Throwable ignored) {
        }
    }

    /** Called from Settings.onCreate. A Settings screen opened alone in process :b needs the app's settings loaded first. */
    public static void prepareSettings(Activity a) {
        if (!isSecond() || a == null) {
            return;
        }
        try {
            ArrayList<Class<?>> cs = appClasses("f0.h");
            for (int i = 0; i < cs.size(); i++) {
                try {
                    java.lang.reflect.Field loaded = cs.get(i).getDeclaredField("o1");
                    loaded.setAccessible(true);
                    if (!loaded.getBoolean(null)) {
                        cs.get(i).getMethod("w", Context.class).invoke(null, a.getApplicationContext());
                    }
                    break;
                } catch (NoSuchFieldException e) {
                    // try the next copy of the class
                }
            }
            applySecondProfile(a);
            Toast.makeText(a, tr("Ajustes de la instancia 2"), Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    /** Name of the profile in the user list (position 0 is "add user", 1 is "Default"), or null. */
    private static String userEntryName(Object[] users, int pos) {
        if (users == null || pos < 2 || pos >= users.length || users[pos] == null) {
            return null;
        }
        try {
            java.lang.reflect.Field f = users[pos].getClass().getDeclaredField("a");
            f.setAccessible(true);
            Object o = f.get(users[pos]);
            return o == null ? null : o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Profile in use by instance 1 (null = Default). */
    private static String firstProfile() {
        try {
            java.lang.reflect.Field f = Class.forName("f0.h").getDeclaredField("h");
            f.setAccessible(true);
            Object o = f.get(null);
            return o == null ? null : o.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Called by the user list of the main screen (instance 1). Tapping "instancia2" opens its own menu instead of
     * switching to it; a long press on any other user offers to delete it.
     */
    public static void userList(final android.widget.ListView lv, final AlertDialog list, final Object[] users) {
        try {
            if (lv == null || users == null || isSecond()) {
                return;
            }
            final android.widget.AdapterView.OnItemClickListener orig = lv.getOnItemClickListener();
            lv.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                    if (SECOND_PROFILE.equals(userEntryName(users, pos))) {
                        secondProfileMenu(lv.getContext(), list);
                    } else if (orig != null) {
                        orig.onItemClick(p, v, pos, id);
                    }
                }
            });
            lv.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
                @Override
                public boolean onItemLongClick(android.widget.AdapterView<?> p, View v, int pos, long id) {
                    String n = userEntryName(users, pos);
                    if (n == null) {
                        return false;
                    }
                    if (SECOND_PROFILE.equals(n)) {
                        secondProfileMenu(lv.getContext(), list);
                    } else {
                        userMenu(lv.getContext(), list, n);
                    }
                    return true;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void dismissQuiet(AlertDialog d) {
        try {
            if (d != null) {
                d.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void secondProfileMenu(final Context c, final AlertDialog list) {
        try {
            styled(builder(c).setTitle(tr("Instancia 2"))
                    .setItems(new CharSequence[] { tr("Configurar instancia 2"), tr("Borrar instancia 2") },
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    if (which == 0) {
                                        dismissQuiet(list);
                                        openSecondSettings(c);
                                    } else {
                                        confirmDeleteSecond(c, list);
                                    }
                                }
                            })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static void userMenu(final Context c, final AlertDialog list, final String name) {
        try {
            styled(builder(c).setTitle(tr("Usuario: ") + name)
                    .setItems(new CharSequence[] { tr("Borrar usuario") }, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            confirmDeleteUser(c, list, name);
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    /** Opens the Settings screen of instance 2 (its own process, its own settings file). */
    private static void openSecondSettings(Context c) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(c.getPackageName(), "com.dsemu.drastic.ui.SettingsB"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(c, tr("No se pudieron abrir los ajustes de la instancia 2"), Toast.LENGTH_LONG).show();
        }
    }

    private static void confirmDeleteSecond(final Context c, final AlertDialog list) {
        try {
            styled(builder(c).setTitle(tr("Borrar instancia 2"))
                    .setMessage(tr("Se borran los ajustes de la instancia 2 y su carpeta de guardados (users/") + SECOND_PROFILE
                            + tr("). Si la instancia 2 est\u00E1 abierta, se cierra.\n\nLa pr\u00F3xima vez que la abras empezar\u00E1 con "
                            + "los ajustes por defecto. No se puede deshacer."))
                    .setPositiveButton(tr("Borrar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            dismissQuiet(list);
                            deleteProfile(c.getApplicationContext(), SECOND_PROFILE, true);
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static void confirmDeleteUser(final Context c, final AlertDialog list, final String name) {
        try {
            String cur = firstProfile();
            if (name.equals(cur)) {
                Toast.makeText(c, tr("Es el usuario en uso. Cambia a otro usuario (o a Default) para poder borrarlo."),
                        Toast.LENGTH_LONG).show();
                return;
            }
            styled(builder(c).setTitle(tr("Borrar usuario"))
                    .setMessage(tr("Se borran los ajustes del usuario \"") + name + tr("\" y su carpeta users/") + name
                            + tr(", con sus partidas guardadas.\n\nNo se puede deshacer."))
                    .setPositiveButton(tr("Borrar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            dismissQuiet(list);
                            deleteProfile(c.getApplicationContext(), name, false);
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    /** Stops process :b (without letting instance 1 bring it back) so it cannot write its settings again. */
    private static void killSecondProcess(Context c) {
        try {
            new File(c.getFilesDir(), "second_alive.txt").delete();
            new File(c.getFilesDir(), RESTART_MARK).delete();
            posFile(c, true).delete();
            linkFile(c).delete();
        } catch (Throwable ignored) {
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
            if (l != null) {
                for (int i = 0; i < l.size(); i++) {
                    String pn = l.get(i).processName;
                    if (pn != null && pn.endsWith(":b")) {
                        android.os.Process.killProcess(l.get(i).pid);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean fsDeleteTree(Object node, Context c) throws Exception {
        if (!((Boolean) fsCall(node, "c", c)).booleanValue()) {
            return true;
        }
        if (((Boolean) fsCall(node, "i", c)).booleanValue()) {
            Object[] kids = (Object[]) fsCall(node, "q", c);
            if (kids != null) {
                for (int i = 0; i < kids.length; i++) {
                    fsDeleteTree(kids[i], c);
                }
            }
        }
        return ((Boolean) fsCall(node, "n", c)).booleanValue();
    }

    /** Deletes the settings file with exactly this name (and its backup). */
    private static void deletePrefsFile(File dir, String base) {
        new File(dir, base + ".xml").delete();
        new File(dir, base + ".xml.bak").delete();
    }

    /** Deletes every per-user settings file of instance 2 ("_DraStic_I2_Prefs_<user>"). */
    private static void deleteSecondProfilePrefs(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (int i = 0; i < fs.length; i++) {
            String n = fs[i].getName();
            if (n.startsWith(SECOND_USER_PREFS)) {
                fs[i].delete();
            }
        }
    }

    /** Deletes a profile: its settings files and its folder users/&lt;name&gt;. Runs in the background and reports with a toast. */
    private static void deleteProfile(final Context c, final String name, final boolean second) {
        if (name == null || name.length() == 0 || name.contains("/") || name.contains("\\") || name.contains("..")) {
            Toast.makeText(c, tr("Nombre de usuario no v\u00E1lido"), Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = true;
                try {
                    File prefsDir = new File(c.getApplicationInfo().dataDir, "shared_prefs");
                    if (second) {
                        killSecondProcess(c);
                        try {
                            Thread.sleep(500L);
                        } catch (InterruptedException ignored) {
                        }
                        deletePrefsFile(prefsDir, SECOND_APP_PREFS);
                        deleteSecondProfilePrefs(prefsDir);
                    } else {
                        deletePrefsFile(prefsDir, FIRST_USER_PREFS + name);
                        deletePrefsFile(prefsDir, SECOND_USER_PREFS + name);
                    }
                    Object root = Class.forName("com.dsemu.drastic.filesystem.d").getMethod("i").invoke(null);
                    if (root != null) {
                        Object dir = fsCall(root, "u", "users/" + name);
                        ok = fsDeleteTree(dir, c);
                    }
                } catch (Throwable t) {
                    ok = false;
                }
                final String msg = ok
                        ? (second ? tr("Instancia 2 borrada. Empezar\u00E1 con los ajustes por defecto.") : tr("Usuario \"") + name + tr("\" borrado."))
                        : tr("No se pudo borrar todo. Revisa la carpeta users/") + name + ".";
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(c, msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "profile-delete").start();
    }

    private static final int ROW_EXPORT_SAVE = 0x7f0902d0;
    private static final int ROW_IMPORT_SAVE = 0x7f0902d1;
    private static final int[] ROWS_HIDDEN_IN_SECOND = new int[] { 0x7f0902d7, 0x7f0902d8, 0x7f0902d9, 0x7f0902da };
    private static final int IMPORT_TOUCH_TAG = 0x4d500005;

    private static boolean textHas(CharSequence t, String... keys) {
        if (t == null) {
            return false;
        }
        String x = t.toString().toLowerCase();
        for (int i = 0; i < keys.length; i++) {
            if (x.contains(keys[i])) {
                return true;
            }
        }
        return false;
    }

    private static void hideRowsByText(View v) {
        if (v instanceof TextView && !(v instanceof EditText)) {
            if (hasId(v, "rom_continue", "rom_loadstate", "rom_shortcut")
                    || textHas(((TextView) v).getText(), "continuar \u00FAltimo", "continuar ultimo", "continuar otro",
                    "crear acceso directo", "continue last", "continue other", "create shortcut")) {
                v.setVisibility(View.GONE);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideRowsByText(g.getChildAt(i));
            }
        }
    }

    /** Instance 2, game screen ("Iniciar juego"): only start, save import/export (own saves), format and delete remain. */
    private static void tuneSaveMenu(final Activity a) {
        try {
            if (!isSecond() || a == null || a.isFinishing()) {
                return;
            }
            View root = a.getWindow().getDecorView();
            View exp = root.findViewById(ROW_EXPORT_SAVE);
            if (exp == null) {
                return;
            }
            for (int i = 0; i < ROWS_HIDDEN_IN_SECOND.length; i++) {
                View h = root.findViewById(ROWS_HIDDEN_IN_SECOND[i]);
                if (h != null && h.getVisibility() != View.GONE) {
                    h.setVisibility(View.GONE);
                }
            }
            hideRowsByText(root);
            if (exp instanceof TextView) {
                TextView t = (TextView) exp;
                if (!t.getText().toString().contains("instancia")) {
                    t.setText(tr("Exportar guardado (.sav / .dsv) de esta instancia"));
                }
            }
            final View imp = root.findViewById(ROW_IMPORT_SAVE);
            if (imp instanceof TextView) {
                TextView t = (TextView) imp;
                if (!t.getText().toString().contains("instancia")) {
                    t.setText(tr("Importar guardado (.sav / .dsv) para esta instancia"));
                }
                if (imp.getTag(IMPORT_TOUCH_TAG) == null) {
                    imp.setTag(IMPORT_TOUCH_TAG, Boolean.TRUE);
                    imp.setOnTouchListener(new View.OnTouchListener() {
                        public boolean onTouch(View v, MotionEvent e) {
                            int act = e.getActionMasked();
                            if (act == MotionEvent.ACTION_DOWN) {
                                v.setPressed(true);
                                return true;
                            }
                            if (act == MotionEvent.ACTION_UP) {
                                v.setPressed(false);
                                if (e.getX() >= 0 && e.getX() <= v.getWidth() && e.getY() >= 0 && e.getY() <= v.getHeight()) {
                                    importChoice(a, v);
                                }
                                return true;
                            }
                            if (act == MotionEvent.ACTION_CANCEL) {
                                v.setPressed(false);
                            }
                            return true;
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** True while fast-forward / restarts would desync: both instances open, or a room with another player. */
    private static boolean syncLocked(Context c) {
        if (bothActive(c)) {
            return true;
        }
        try {
            return nativeEnabled() && playerCount() >= 2;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- contador de rendimiento (porcentajes arriba): oculto con 2 instancias ----
    private static ArrayList<Class<?>> fpsHiddenIn = new ArrayList<Class<?>>();
    private static int fpsRepairTicks;

    private static boolean fpsFlag(Class<?> c) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField("U");
            f.setAccessible(true);
            return f.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setFpsFlag(Class<?> c, boolean v) throws Throwable {
        java.lang.reflect.Field f = c.getDeclaredField("U");
        f.setAccessible(true);
        f.setBoolean(null, v);
        java.lang.reflect.Method n = c.getDeclaredMethod("n");
        n.setAccessible(true);
        Class<?> jni = Class.forName("com.dsemu.drastic.DraSticJNI");
        jni.getMethod("applyConfig", long.class).invoke(null, (Long) n.invoke(null));
    }

    private static boolean fpsDefaultApplied;

    /**
     * With 2 instances the performance counter starts OFF. The player can still turn it on in Settings:
     * after the first hide it is left alone. When the second instance closes, the original setting returns
     * (unless the player already took control of it).
     */
    private static void lockFpsOverlay(Activity a) {
        try {
            if (a == null) {
                return;
            }
            if (ffClasses == null) {
                ffClasses = appClasses("f0.h");
            }
            if (bothActive(a)) {
                if (!fpsDefaultApplied) {
                    for (int i = 0; i < ffClasses.size(); i++) {
                        Class<?> c = ffClasses.get(i);
                        if (fpsFlag(c)) {
                            setFpsFlag(c, false);
                            if (!fpsHiddenIn.contains(c)) {
                                fpsHiddenIn.add(c);
                            }
                        }
                    }
                    fpsDefaultApplied = true;
                    fpsRepairTicks = 8;
                } else {
                    for (int i = fpsHiddenIn.size() - 1; i >= 0; i--) {
                        if (fpsFlag(fpsHiddenIn.get(i))) {
                            fpsHiddenIn.remove(i); // the player turned it on: theirs now
                        }
                    }
                }
                if (!fpsHiddenIn.isEmpty() && fpsRepairTicks > 0) {
                    fpsRepairTicks--;
                    // the saved setting (shared with instance 1) must not stay "off" because of this default
                    SharedPreferences sp = prefs(a.getApplicationContext(), APP_PREFS, 0);
                    if (!sp.getBoolean("_ShowFPS", true)) {
                        sp.edit().putBoolean("_ShowFPS", true).apply();
                    }
                }
            } else if (fpsDefaultApplied) {
                for (int i = 0; i < fpsHiddenIn.size(); i++) {
                    Class<?> c = fpsHiddenIn.get(i);
                    if (!fpsFlag(c)) {
                        setFpsFlag(c, true);
                    }
                }
                fpsHiddenIn.clear();
                fpsDefaultApplied = false;
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- avance rapido: bloqueado con 2 instancias o con jugadores en la sala (se desincronizarian) ----
    private static ArrayList<Class<?>> ffClasses;
    private static long ffToastAt;

    private static boolean ffOn(Class<?> c) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField("V");
            f.setAccessible(true);
            return f.getBoolean(null);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean wfcNoticeShown;
    private static boolean wfcRefusedShown;

    /** Tells the player why the game cannot connect: cheats are on. Shown once per attempt. */
    private static void noticeWfcRefused(Activity a) {
        try {
            boolean refused = false;
            try {
                refused = nativeWfcRefused();
            } catch (Throwable ignored) {
                refused = (wfc32(-1) & 2) != 0;
            }
            if (!refused) {
                wfcRefusedShown = false;
                return;
            }
            if (wfcRefusedShown) {
                return;
            }
            wfcRefusedShown = true;
            styled(builder(a).setTitle(tr("No se puede conectar a WFC"))
                    .setMessage(tr("Tienes trucos activados y el juego online no los permite.\n\n"
                            + "Desactiva todos los trucos (Men\u00FA de juego \u2192 Base de datos de trucos y "
                            + "Trucos personalizados) y vuelve a intentar la conexi\u00F3n desde el juego."))
                    .setPositiveButton("OK", null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- "Continuar" despues de jugar en WFC: el juego empieza desde el inicio, sin cargar estado (32 y 64 bits) ----
    private static String wfcGame;     // juego abierto en esta instancia
    private static String wfcMarked;   // para no escribir la marca en cada vuelta
    // En 32 bits "en linea" no se apaga al cambiar de juego: solo se marca el primero que se vio conectado
    private static String wfcOwner;

    private static android.content.SharedPreferences wfcContinuePrefs() {
        Context c = appRef != null ? appRef : current;
        return c == null ? null
                : c.getSharedPreferences(isSecond() ? "drastic_wfc_continue_2" : "drastic_wfc_continue", Context.MODE_PRIVATE);
    }

    /** Antes de "Cargar nuevo juego" (lo engancha apply_patches.py). */
    public static void noteGame(String path) {
        try {
            wfcGame = gameBaseName(path);
            wfcMarked = null;
            artPath = path;
            artRequested = null;
        } catch (Throwable ignored) {
        }
    }

    private static void markWfcSession() {
        try {
            if (wfcOwner == null) {
                wfcOwner = wfcGame;
            }
            if (wfcGame != null && wfcGame.equals(wfcOwner) && !wfcGame.equals(wfcMarked)) {
                forgetStates(wfcGame);
                wfcMarked = wfcGame;
            }
        } catch (Throwable ignored) {
        }
    }

    /** El estado que DraSticEmuActivity le pide a startGame (-1: ninguno). */
    public static int continueSlot(int slot) {
        try {
            wfcMarked = null;
            // marca que dejaba la v55: se convierte a la nueva
            android.content.SharedPreferences old = wfcContinuePrefs();
            if (old != null && wfcGame != null && old.getBoolean(wfcGame, false)) {
                forgetStates(wfcGame);
                old.edit().remove(wfcGame).commit();
            }
            if (slot < 0 || !stateTooOld(slot)) {
                return slot;
            }
            if (slot >= 0) {
                final Context c = appRef != null ? appRef : current;
                ui.post(new Runnable() {
                    public void run() {
                        Toast.makeText(c, tr("Jugaste en l\u00EDnea: el juego empieza desde el inicio"),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
            return -1;
        } catch (Throwable t) {
            return slot;
        }
    }

    private static void lockFastForward(Activity a) {
        try {
            if (a == null) {
                return;
            }
            watchWfc32(a);
            autoFireLocked = wfcOnline();
            lanLock32(a);
            fwWatch32(a);
            noticeWfcRefused(a);
            if (wfcOnline()) {
                markWfcSession();
                if (!wfcNoticeShown) {
                    wfcNoticeShown = true;
                    Toast.makeText(a, tr("Conexi\u00F3n WFC detectada: trucos, estados guardados y avance r\u00E1pido desactivados"),
                            Toast.LENGTH_LONG).show();
                }
            } else {
                wfcNoticeShown = false;
                wfcOwner = null;
            }
            if (ffClasses == null) {
                ffClasses = appClasses("f0.h");
            }
            boolean on = false;
            for (int i = 0; i < ffClasses.size(); i++) {
                if (ffOn(ffClasses.get(i))) {
                    on = true;
                    break;
                }
            }
            if (!on) {
                return;
            }
            final boolean online = wfcOnline();
            if (!online && !syncLocked(a)) {
                return;
            }
            Class<?> jni = Class.forName("com.dsemu.drastic.DraSticJNI");
            java.lang.reflect.Method apply = jni.getMethod("applyConfig", long.class);
            for (int i = 0; i < ffClasses.size(); i++) {
                Class<?> c = ffClasses.get(i);
                if (!ffOn(c)) {
                    continue;
                }
                java.lang.reflect.Field f = c.getDeclaredField("V");
                f.setAccessible(true);
                f.setBoolean(null, false);
                java.lang.reflect.Method n = c.getDeclaredMethod("n");
                n.setAccessible(true);
                apply.invoke(null, (Long) n.invoke(null));
            }
            ArrayList<Class<?>> fm = appClasses("com.dsemu.drastic.FfMute");
            for (int i = 0; i < fm.size(); i++) {
                try {
                    java.lang.reflect.Method m = fm.get(i).getDeclaredMethod("syncNow");
                    m.setAccessible(true);
                    m.invoke(null); // gives the sound volume back
                } catch (Throwable ignored) {
                }
            }
            long now = System.currentTimeMillis();
            if (now - ffToastAt > 3000L) {
                ffToastAt = now;
                Toast.makeText(a, online
                        ? tr("Avance r\u00E1pido desactivado: el juego est\u00E1 conectado a WFC y no se permiten trampas online.")
                        : tr("Funci\u00F3n no disponible por el momento: con las 2 instancias abiertas o una sala Wi-Fi activa, el avance r\u00E1pido desincronizar\u00EDa el juego."), Toast.LENGTH_LONG).show();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- estados guardados: fuera mientras el juego use WFC online o haya una sala Wi-Fi ----
    private static final int STATE_LOCK_TAG = 0x4d500008;

    /** Why save states are off right now, or null when they are allowed. */
    private static String stateBlockReason() {
        if (wfcOnline()) {
            return tr("Los estados guardados est\u00E1n desactivados mientras el juego usa WFC online");
        }
        try {
            if (nativeEnabled()) {
                return tr("Los estados guardados est\u00E1n desactivados en multijugador Wi-Fi");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** The clickable row that holds this text, or the text itself. */
    private static View rowOf(View v) {
        View r = v;
        for (int i = 0; i < 4 && r.getParent() instanceof View; i++) {
            if (r.isClickable()) {
                return r;
            }
            r = (View) r.getParent();
        }
        return r.isClickable() ? r : v;
    }

    /** Why cheats are off right now, or null when they are allowed. */
    private static String cheatBlockReason() {
        if (wfcOnline()) {
            return tr("Los trucos est\u00E1n desactivados mientras el juego usa WFC online");
        }
        try {
            if (nativeEnabled() && !updateCheatsAllowed()) {
                return tr("Los trucos est\u00E1n desactivados en esta sala (el anfitri\u00F3n puede permitirlos desde Multijugador)");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final int ROW_KIND_STATE = 1;
    private static final int ROW_KIND_CHEAT = 2;
    private static final int ROW_KIND_CONTINUE = 3;

    private static String rowReason(int kind) {
        if (kind == ROW_KIND_CHEAT) {
            return cheatBlockReason();
        }
        if (kind == ROW_KIND_CONTINUE) {
            if (wfcOnline()) {
                return tr("Continuar un archivo de guardado est\u00E1 desactivado mientras el juego usa WFC online");
            }
            return stateBlockReason() == null ? null
                    : tr("Continuar un archivo de guardado est\u00E1 desactivado en multijugador Wi-Fi");
        }
        return stateBlockReason();
    }

    /**
     * Called from DraSticGlView.a()/p()/l()/m() (patched in smali): the radial menu's LOAD / SAVE buttons are drawn
     * by the GL view, not by TextViews, so they are stopped here. Returns true (after telling the player why)
     * when save states are not allowed.
     */
    public static boolean stateBlocked(Context c) {
        try {
            final String why = stateBlockReason();
            if (why == null) {
                return false;
            }
            final Context ctx = c != null ? c.getApplicationContext() : appRef;
            if (ctx != null) {
                ui.post(new Runnable() {
                    public void run() {
                        Toast.makeText(ctx, why, Toast.LENGTH_LONG).show();
                    }
                });
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void lockStateRows(Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            lockStateRowsIn(a.getWindow().getDecorView(), stateBlockReason() != null, cheatBlockReason() != null);
        } catch (Throwable ignored) {
        }
    }

    /** True when the view has one of these resource ids (works in every language). */
    private static boolean hasId(View v, String... names) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return false;
        }
        for (int i = 0; i < names.length; i++) {
            if (id == v.getResources().getIdentifier(names[i], "id", v.getContext().getPackageName())) {
                return true;
            }
        }
        return false;
    }

    /** 1 = save state row, 2 = cheat row, 0 = any other view. */
    private static int rowKindOf(TextView tv) {
        if (hasId(tv, "btn_gm_loadstate", "btn_gm_savestate", "btn_gm_managestate", "rom_manage_states")) {
            return ROW_KIND_STATE;
        }
        if (hasId(tv, "btn_gm_cheats", "btn_gm_cheats_custom")) {
            return ROW_KIND_CHEAT;
        }
        if (hasId(tv, "rom_continue", "rom_loadstate")) {
            return ROW_KIND_CONTINUE;
        }
        CharSequence t = tv.getText();
        if (t == null || t.length() > 40) {
            return 0;
        }
        if (textHas(t, "cargar estado", "guardar estado", "administrar estado",
                "load state", "save state", "manage state")) {
            return ROW_KIND_STATE;
        }
        String x = t.toString().trim().toLowerCase();
        if (x.equals("cargar") || x.equals("guardar") || x.equals("load") || x.equals("save")) {
            return ROW_KIND_STATE; // quick buttons that are real views
        }
        if (textHas(t, "continuar \u00FAltimo", "continuar ultimo", "continuar otro",
                "continue last", "continue other")) {
            return ROW_KIND_CONTINUE;
        }
        if (textHas(t, "base de datos de trucos", "trucos personalizados", "cheat database", "custom cheats")) {
            return ROW_KIND_CHEAT;
        }
        return 0;
    }

    private static void lockStateRowsIn(View v, boolean stateOff, boolean cheatOff) {
        if (v instanceof TextView && !(v instanceof EditText)) {
            final int kind = rowKindOf((TextView) v);
            if (kind != 0) {
                boolean off = kind == ROW_KIND_CHEAT ? cheatOff : stateOff; // "continue" rows follow the save-state rule
                View row = rowOf(v);
                if (off && row.getTag(STATE_LOCK_TAG) == null) {
                    row.setTag(STATE_LOCK_TAG, Boolean.TRUE);
                    row.setAlpha(0.45f);
                    row.setOnTouchListener(new View.OnTouchListener() {
                        public boolean onTouch(View view, MotionEvent e) {
                            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                                String why = rowReason(kind);
                                Toast.makeText(view.getContext(), why == null ? tr("No disponible") : why,
                                        Toast.LENGTH_LONG).show();
                            }
                            return true;
                        }
                    });
                } else if (!off && row.getTag(STATE_LOCK_TAG) != null) {
                    row.setTag(STATE_LOCK_TAG, null);
                    row.setOnTouchListener(null);
                    row.setAlpha(1f);
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                lockStateRowsIn(g.getChildAt(i), stateOff, cheatOff);
            }
        }
    }

    // ---- cabecera: en modo oscuro, el icono de la app en lugar del de DraStic (drawable con_ds) ----
    private static void darkHeaderIcon(Activity a) {
        try {
            // En modo claro no se toca nada: al cambiar de tema la pantalla se vuelve a crear con su icono normal.
            if (a == null || a.isFinishing() || !dark(a)) {
                return;
            }
            int id = a.getResources().getIdentifier("con_ds", "drawable", a.getPackageName());
            if (id == 0) {
                return;
            }
            swapHeaderIcon(a, a.getWindow().getDecorView(), a.getResources().getDrawable(id).getConstantState());
        } catch (Throwable ignored) {
        }
    }

    /** Replaces every ImageView that shows the DraStic icon with the app's launcher icon. */
    private static void swapHeaderIcon(Activity a, View v, Object drasticIcon) {
        if (v instanceof android.widget.ImageView) {
            android.widget.ImageView image = (android.widget.ImageView) v;
            if (image.getDrawable() != null && image.getDrawable().getConstantState() == drasticIcon) {
                image.setImageDrawable(a.getApplicationInfo().loadIcon(a.getPackageManager()));
            }
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                swapHeaderIcon(a, group.getChildAt(i), drasticIcon);
            }
        }
    }

    // ---- cambiar de juego estando online: confirmar antes de "Iniciar juego" ----
    private static final int ROW_NEWGAME = 0x7f0901da; // rom_newgame ("Iniciar juego" in the game detail screen)
    private static final int START_GUARD_TAG = 0x4d50000a;
    private static final String PREF_SKIP_SWITCH = "skip_switch_game_warn";

    /** Why starting another game would drop the connection, or null when nothing is connected. */
    private static String switchGameWhy() {
        if (wfcOnline()) {
            return tr("Actualmente est\u00E1s conectado al servicio online WFC.");
        }
        try {
            if (nativeEnabled()) {
                return tr("Actualmente est\u00E1s en una sala multijugador local.");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final String PREF_SKIP_FIRST_SAVE = "skip_first_save_ask";

    /** Written by instance 1 when it starts a game: its process id and the game's name (read by instance 2). */
    private static final String FIRST_GAME_FILE = "first_game.txt";

    /** File name without folders or extension: the same name the save files use. */
    private static String gameBaseName(String path) {
        if (path == null) {
            return "";
        }
        String n = path.substring(path.lastIndexOf('/') + 1);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** Instance 1: notes which game it is running (no path = DS menu without a game: nothing to note). */
    private static void rememberFirstGame(Context c, String path) {
        if (c == null) {
            return;
        }
        try {
            File f = new File(c.getFilesDir(), FIRST_GAME_FILE);
            String game = gameBaseName(path);
            if (game.length() == 0) {
                f.delete();
                return;
            }
            FileOutputStream o = new FileOutputStream(f);
            try {
                o.write((android.os.Process.myPid() + "\n" + game).getBytes("UTF-8"));
            } finally {
                o.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * True only when instance 1 is running, right now, the game selected in this instance. The note of a closed
     * game is ignored: the app kills its process on closing a game, so the process id no longer matches.
     */
    private static boolean firstIsPlayingSelected(Activity a) {
        try {
            Object game = selectedGame(a);
            if (game == null) {
                return false;
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            String name = (String) bi.getMethod("g", Context.class).invoke(game, a.getApplicationContext());
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(new File(a.getFilesDir(), FIRST_GAME_FILE)), "UTF-8"));
            String pid;
            String playing;
            try {
                pid = r.readLine();
                playing = r.readLine();
            } finally {
                r.close();
            }
            if (pid == null || playing == null || !playing.equals(gameBaseName(name))) {
                return false;
            }
            // instance 1 is the main process of the app (its name is the package name)
            java.io.FileInputStream in = new java.io.FileInputStream("/proc/" + Integer.parseInt(pid) + "/cmdline");
            byte[] buf = new byte[256];
            int n;
            try {
                n = in.read(buf);
            } finally {
                in.close();
            }
            return n > 0 && a.getPackageName().equals(new String(buf, 0, n, "UTF-8").trim());
        } catch (Throwable t) {
            return false; // cannot tell: do not copy
        }
    }

    /**
     * Instance 2, "Iniciar juego": without asking, copies instance 1's .sav/.dsv of this game into instance 2's own
     * folder (users/instancia2) so it is handled separately, but only when instance 1 is running this same game
     * and instance 2 has no save file of this game yet
     * (an existing own save or copy is never overwritten); "Importar guardado" can copy instance 1's later.
     * No save in instance 1 (or an empty one, or the copy fails): the game starts anyway.
     */
    private static void askFirstSave(final Activity a, final View row) {
        try {
            if (isSecond() && firstIsPlayingSelected(a) && !ownHasSave(a) && firstHasSave(a)) {
                copyFromFirst(a, true); // sin partida que copiar, el juego se abre igual
            }
        } catch (Throwable ignored) {
        }
        confirmSwitchGame(row);
    }

    /** True when instance 2 (this process) already has a .sav or .dsv of the selected game. */
    private static boolean ownHasSave(Activity a) {
        try {
            Object game = selectedGame(a);
            ArrayList<Class<?>> sc = appClasses("com.dsemu.drastic.SaveIo");
            if (game == null || sc.isEmpty()) {
                return true; // cannot tell: do not overwrite anything
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            java.lang.reflect.Method detect = sc.get(0).getMethod("detect", Context.class, bi);
            setProfileName(SECOND_PROFILE);
            return ((Integer) detect.invoke(null, a.getApplicationContext(), game)).intValue() >= 0;
        } catch (Throwable t) {
            return true;
        }
    }

    /** True when instance 1 has a .sav or .dsv of the selected game. */
    private static boolean firstHasSave(Activity a) {
        String mine = SECOND_PROFILE;
        try {
            Object game = selectedGame(a);
            ArrayList<Class<?>> sc = appClasses("com.dsemu.drastic.SaveIo");
            if (game == null || sc.isEmpty()) {
                return false;
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            java.lang.reflect.Method detect = sc.get(0).getMethod("detect", Context.class, bi);
            Context c = a.getApplicationContext();
            int first;
            setProfileName(firstProfileName(c));
            try {
                first = ((Integer) detect.invoke(null, c, game)).intValue();
            } finally {
                setProfileName(mine);
            }
            detect.invoke(null, c, game); // detect() remembers the format: leave it as this instance's
            return first >= 0;
        } catch (Throwable t) {
            setProfileName(mine);
            return false;
        }
    }

    private static void guardStartGame(Activity a) {
        try {
            if (a == null || a.isFinishing() || !a.getClass().getName().contains("RomSelector")) {
                return;
            }
            View row = a.getWindow().getDecorView().findViewById(ROW_NEWGAME);
            if (row == null) {
                return;
            }
            SharedPreferences asks = a.getSharedPreferences("multiplayer", Context.MODE_PRIVATE);
            boolean on = (switchGameWhy() != null && !asks.getBoolean(PREF_SKIP_SWITCH, false)) || isSecond();
            final Activity screen = a;
            if (on && row.getTag(START_GUARD_TAG) == null) {
                row.setTag(START_GUARD_TAG, Boolean.TRUE);
                row.setOnTouchListener(new View.OnTouchListener() {
                    public boolean onTouch(final View v, MotionEvent e) {
                        int act = e.getActionMasked();
                        if (act == MotionEvent.ACTION_DOWN) {
                            v.setPressed(true);
                        } else if (act == MotionEvent.ACTION_UP) {
                            v.setPressed(false);
                            if (e.getX() >= 0 && e.getX() <= v.getWidth() && e.getY() >= 0 && e.getY() <= v.getHeight()) {
                                askFirstSave(screen, v);
                            }
                        } else if (act == MotionEvent.ACTION_CANCEL) {
                            v.setPressed(false);
                        }
                        return true;
                    }
                });
            } else if (!on && row.getTag(START_GUARD_TAG) != null) {
                row.setTag(START_GUARD_TAG, null);
                row.setOnTouchListener(null);
                row.setPressed(false);
            }
        } catch (Throwable ignored) {
        }
    }

    /** "Realmente cambiar de juego?" with a "don't show again" box. YES starts the game as the row normally would. */
    private static void confirmSwitchGame(final View row) {
        final String why = switchGameWhy();
        if (why == null || row.getContext().getSharedPreferences("multiplayer", Context.MODE_PRIVATE)
                .getBoolean(PREF_SKIP_SWITCH, false)) {
            row.performClick();
            return;
        }
        final Context c = row.getContext();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(c, 24), dp(c, 8), dp(c, 24), 0);
        box.addView(label(c, why + tr("\n\nSi cambias de juego, se cerrar\u00E1 la conexi\u00F3n dentro del juego actual.\n\n\u00BFRealmente cambiar de juego?"),
                15, ink(c), false));
        final CheckBox never = new CheckBox(c);
        never.setText(tr("No volver a mostrar"));
        never.setTextColor(muted(c));
        box.addView(never);
        styled(builder(c).setTitle(tr("Cambiar de juego")).setView(box)
                .setNegativeButton(tr("NO"), null)
                .setPositiveButton(tr("S\u00CD"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        try {
                            if (never.isChecked()) {
                                c.getSharedPreferences("multiplayer", Context.MODE_PRIVATE).edit()
                                        .putBoolean(PREF_SKIP_SWITCH, true).commit();
                            }
                        } catch (Throwable ignored) {
                        }
                        row.performClick();
                    }
                }).create());
    }

    // ---- boton de usuario (icono de persona): fuera mientras haya 2 instancias ----
    private static final int BUTTON_USER_ID = 0x7f0900d4;
    private static final int USER_HIDE_TAG = 0x4d500007;

    private static void lockUserButton(Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            View v = a.getWindow().getDecorView().findViewById(BUTTON_USER_ID);
            if (v == null) {
                return;
            }
            if (bothActive(a)) {
                if (v.getVisibility() != View.GONE) {
                    v.setVisibility(View.GONE);
                }
                v.setTag(USER_HIDE_TAG, Boolean.TRUE);
            } else if (v.getTag(USER_HIDE_TAG) != null) {
                v.setTag(USER_HIDE_TAG, null);
                v.setVisibility(View.VISIBLE);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- boton "Continuar" de la pantalla principal: bloqueado con las 2 instancias activas ----
    private static final int CONT_LOCK_TAG = 0x4d500006;

    /** The main screen's "Continuar" button (field k of DraSticActivity / DraSticActivityB), or null on other screens. */
    private static Button continueButton(Activity a) {
        String n = a.getClass().getName();
        if (!(n.endsWith(".DraSticActivity") || n.endsWith(".DraSticActivityB"))) {
            return null;
        }
        for (Class<?> k = a.getClass(); k != null && k != Activity.class; k = k.getSuperclass()) {
            try {
                java.lang.reflect.Field f = k.getDeclaredField("k");
                f.setAccessible(true);
                Object o = f.get(a);
                return o instanceof Button ? (Button) o : null;
            } catch (NoSuchFieldException e) {
                // try the superclass
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** While both instances are active the button is off (it makes the emulator restart); it comes back when only one is left. */
    private static void lockContinue(Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            Button b = continueButton(a);
            if (b == null) {
                return;
            }
            if (syncLocked(a)) {
                if (!b.isEnabled()) {
                    b.setEnabled(true); // stays tappable so it can explain itself
                }
                if (b.getAlpha() > 0.5f) {
                    b.setAlpha(0.45f);
                }
                if (b.getTag(CONT_LOCK_TAG) == null) {
                    b.setOnTouchListener(new View.OnTouchListener() {
                        public boolean onTouch(View v, MotionEvent e) {
                            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                                Toast.makeText(v.getContext(), tr("Funci\u00F3n no disponible por el momento: con las 2 instancias abiertas o una sala Wi-Fi activa, \"Continuar\" reiniciar\u00EDa el emulador y se desincronizar\u00EDan."), Toast.LENGTH_LONG).show();
                            }
                            return true;
                        }
                    });
                }
                b.setTag(CONT_LOCK_TAG, Boolean.TRUE);
            } else if (b.getTag(CONT_LOCK_TAG) != null) {
                b.setTag(CONT_LOCK_TAG, null);
                b.setOnTouchListener(null);
                b.setPressed(false);
                b.setAlpha(1f);
                boolean fixed = false;
                try {
                    boolean clone = a.getClass().getName().endsWith("B");
                    Class<?> cc = Class.forName("com.dsemu.drastic.Cont" + (clone ? "B" : ""));
                    java.lang.reflect.Method m = cc.getDeclaredMethod("fix", Button.class);
                    m.setAccessible(true);
                    m.invoke(null, b); // the app decides again if there is a last game to continue
                    fixed = true;
                } catch (Throwable ignored) {
                }
                if (!fixed) {
                    b.setEnabled(true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- instancia 2: sonido apagado por defecto, opcional desde Ajustes > Audio > "Sonido activado" ----
    private static final int CB_SOUND_ENABLED = 0x7f090100;
    private static final String APP_PREFS = "_Dra$t1c_Pref$_";
    private static boolean secondSoundOn; // always starts OFF in a new instance 2
    private static boolean audioScreenOpen;
    private static boolean origSoundKnown;
    private static boolean origSoundPref = true;
    private static int soundRepairTicks;
    private static Boolean lastMuteSent;

    private static void sendMute(boolean mute) {
        if (lastMuteSent != null && lastMuteSent.booleanValue() == mute) {
            return;
        }
        try {
            if (is32()) {
                muted32 = mute;
                if (volume32 >= 0) {
                    applyVolume32();
                }
            } else {
                nativeMuteAudio(mute);
            }
            lastMuteSent = Boolean.valueOf(mute);
        } catch (Throwable ignored) {
        }
    }

    private static volatile boolean muted32;
    private static volatile int volume32 = -1;

    private static void applyVolume32() {
        try {
            Class.forName("com.dsemu.drastic.DraSticJNI").getMethod("setAudioVolume", int.class)
                    .invoke(null, muted32 ? 0 : volume32);
        } catch (Throwable ignored) {
        }
    }

    /** 32 bits (apply_patches32.py): guarda el volumen que pide la app para poder silenciar y devolverlo. */
    public static void setVolume32(int volume) {
        volume32 = volume;
        applyVolume32();
    }

    private static void setSoundFlag(boolean v) {
        ArrayList<Class<?>> cs = appClasses("f0.h");
        for (int i = 0; i < cs.size(); i++) {
            try {
                java.lang.reflect.Field f = cs.get(i).getDeclaredField("S");
                f.setAccessible(true);
                f.setBoolean(null, v);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Instance 2 audio. The sound switch of the app is shared with instance 1, so here it is shown OFF
     * every time instance 2 starts; turning it on unmutes this instance only. The app's saved setting
     * (used by instance 1) is put back after leaving the audio screen so instance 2 never changes it.
     */
    private static void tuneSecondAudio(Activity a) {
        try {
            if (!isSecond() || a == null) {
                return;
            }
            SharedPreferences sp = prefs(a.getApplicationContext(), APP_PREFS, 0);
            if (!origSoundKnown) {
                origSoundPref = sp.getBoolean("_SoundEnabled", true);
                origSoundKnown = true;
            }
            View cb = a.getWindow().getDecorView().findViewById(CB_SOUND_ENABLED);
            boolean open = cb instanceof android.widget.CompoundButton && cb.isShown();
            if (open) {
                android.widget.CompoundButton c = (android.widget.CompoundButton) cb;
                if (!audioScreenOpen) {
                    audioScreenOpen = true;
                    c.setChecked(secondSoundOn); // OFF unless the player already turned it on in this instance
                }
                secondSoundOn = c.isChecked();
                setSoundFlag(secondSoundOn);
                soundRepairTicks = 8;
            } else {
                if (audioScreenOpen) {
                    audioScreenOpen = false;
                }
                setSoundFlag(true); // engine keeps audio enabled; this instance's own mute decides
            }
            sendMute(!secondSoundOn);
            if (!open && soundRepairTicks > 0) {
                soundRepairTicks--;
                if (sp.getBoolean("_SoundEnabled", true) != origSoundPref) {
                    sp.edit().putBoolean("_SoundEnabled", origSoundPref).apply();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object selectedGame(Activity a) {
        try {
            java.lang.reflect.Method q = a.getClass().getDeclaredMethod("q", a.getClass());
            q.setAccessible(true);
            return q.invoke(null, a);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Makes a TextView in the dialog body look like the dialog's own buttons (size, font, height, ripple). */
    private static void matchButtonLook(AlertDialog dialog, TextView cancel) {
        try {
            android.widget.Button ref = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (ref == null) {
                ref = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            }
            if (ref != null) {
                cancel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ref.getTextSize());
                cancel.setTypeface(ref.getTypeface());
                if (Build.VERSION.SDK_INT >= 28) { // isAllCaps() is Android 9
                    cancel.setAllCaps(ref.isAllCaps());
                }
                cancel.setMinHeight(ref.getMinHeight());
                cancel.setPadding(ref.getPaddingLeft(), ref.getPaddingTop(), ref.getPaddingRight(),
                        ref.getPaddingBottom());
                if (ref.getBackground() != null && ref.getBackground().getConstantState() != null) {
                    cancel.setBackground(ref.getBackground().getConstantState().newDrawable());
                }
                cancel.setClickable(true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void importChoice(final Activity a, final View row) {
        try {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(a, 24), dp(a, 8), dp(a, 24), 0);
            // "Cancelar" y "Recuperar" van encima de "Importar otro guardado" (van en el cuerpo del aviso)
            final TextView cancel = dialogOption(a, box, tr("Cancelar"));
            final TextView previous = hasPreviousSave(a) ? dialogOption(a, box, tr("Recuperar guardado anterior")) : null;
            AlertDialog.Builder b = builder(a).setTitle(tr("Importar guardado")).setView(box)
                    .setPositiveButton(tr("Usar guardado de la instancia 1"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            copyFromFirst(a);
                        }
                    })
                    .setNeutralButton(tr("Importar otro guardado"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (restoreOwnSave(a)) { // the import replaces the own save, not the copy
                                row.performClick(); // the app's own import: picks a .sav/.dsv for this instance
                            }
                        }
                    });
            final AlertDialog dialog = b.create();
            cancel.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dialog.dismiss(); // no cambia ningun guardado
                }
            });
            if (previous != null) {
                previous.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        dialog.dismiss();
                        restorePreviousSave(a);
                    }
                });
            }
            styled(dialog);
            matchButtonLook(dialog, cancel);
            if (previous != null) {
                matchButtonLook(dialog, previous);
            }
        } catch (Throwable ignored) {
        }
    }

    private static TextView dialogOption(Activity a, LinearLayout box, String text) {
        TextView t = label(a, text, 14, accent(a), true);
        t.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 8);
        box.addView(t, lp);
        return t;
    }

    /** True when there is a save of instance 2 from before using instance 1's. */
    private static boolean hasPreviousSave(Activity a) {
        try {
            Object game = selectedGame(a);
            if (game == null) {
                return false;
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            Class<?> sio = appClasses("com.dsemu.drastic.SaveIo").get(0);
            java.lang.reflect.Method file = sio.getMethod("file", Context.class, bi, String.class);
            Context c = a.getApplicationContext();
            setProfileName(SECOND_PROFILE);
            if (saveExists(c, file.invoke(null, c, game, PREV_EXT))) {
                return true;
            }
            // copies made by an earlier APK only kept the own save
            Object mark = file.invoke(null, c, game, MARK_FIRST);
            if (!saveExists(c, mark)) {
                return false;
            }
            byte[] ext = (byte[]) sio.getMethod("readFile", Context.class, bi).invoke(null, c, mark);
            return !"none".equals(new String(ext, "UTF-8").trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Puts back the save instance 2 had before instance 1's was last copied over it. */
    private static void restorePreviousSave(Activity a) {
        try {
            Object game = selectedGame(a);
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            Class<?> sio = appClasses("com.dsemu.drastic.SaveIo").get(0);
            java.lang.reflect.Method detect = sio.getMethod("detect", Context.class, bi);
            java.lang.reflect.Method file = sio.getMethod("file", Context.class, bi, String.class);
            java.lang.reflect.Method read = sio.getMethod("readFile", Context.class, bi);
            java.lang.reflect.Method write = sio.getMethod("writeFile", Context.class, bi, byte[].class);
            Context c = a.getApplicationContext();
            setProfileName(SECOND_PROFILE);
            Object prevExt = file.invoke(null, c, game, PREV_EXT);
            if (!saveExists(c, prevExt)) {
                restoreOwnSave(a);
                return;
            }
            String ext = new String((byte[]) read.invoke(null, c, prevExt), "UTF-8").trim();
            byte[] prev = (byte[]) read.invoke(null, c, file.invoke(null, c, game, KEEP_PREV));
            if ((!".sav".equals(ext) && !".dsv".equals(ext)) || prev == null || prev.length == 0) {
                throw new java.io.IOException(KEEP_PREV);
            }
            int now = ((Integer) detect.invoke(null, c, game)).intValue();
            if (now >= 0) { // keep a backup of what is being replaced
                byte[] cur = (byte[]) read.invoke(null, c, file.invoke(null, c, game, now == 0 ? ".dsv" : ".sav"));
                if (cur != null && cur.length > 0) {
                    keepSave(c, game, KEEP_COPY, cur);
                }
            }
            write.invoke(null, c, file.invoke(null, c, game, ext), prev); // newest file: the one that loads
            fsCall(prevExt, "n", c);
            Object mark = file.invoke(null, c, game, MARK_FIRST);
            if (saveExists(c, mark)) {
                fsCall(mark, "n", c);
            }
            detect.invoke(null, c, game);
            Toast.makeText(a, tr("Se recuper\u00F3 la partida de la instancia 2"), Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(a, tr("No se pudo recuperar tu partida: ") + t, Toast.LENGTH_LONG).show();
        }
    }

    /** Copies instance 1's save of the selected game into instance 2's own folder. */
    private static boolean copyFromFirst(Activity a) {
        return copyFromFirst(a, false);
    }

    /** quietIfNone: no notice when instance 1 has nothing to copy (automatic copy on "Iniciar juego"). */
    private static boolean copyFromFirst(Activity a, boolean quietIfNone) {
        String mine = SECOND_PROFILE;
        try {
            Object game = selectedGame(a);
            if (game == null) {
                Toast.makeText(a, tr("No se pudo saber qu\u00E9 juego est\u00E1 seleccionado"), Toast.LENGTH_LONG).show();
                return false;
            }
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            Class<?> sio = null;
            ArrayList<Class<?>> sc = appClasses("com.dsemu.drastic.SaveIo");
            if (!sc.isEmpty()) {
                sio = sc.get(0);
            }
            if (sio == null) {
                throw new RuntimeException(tr("sin acceso a los guardados"));
            }
            java.lang.reflect.Method detect = sio.getMethod("detect", Context.class, bi);
            java.lang.reflect.Method file = sio.getMethod("file", Context.class, bi, String.class);
            java.lang.reflect.Method read = sio.getMethod("readFile", Context.class, bi);
            java.lang.reflect.Method write = sio.getMethod("writeFile", Context.class, bi, byte[].class);
            Context c = a.getApplicationContext();
            byte[] data = null;
            String ext = ".sav";
            setProfileName(firstProfileName(c)); // look in instance 1's folder
            try {
                int idx = ((Integer) detect.invoke(null, c, game)).intValue();
                if (idx >= 0) {
                    ext = idx == 0 ? ".dsv" : ".sav";
                    Object src = file.invoke(null, c, game, ext);
                    data = (byte[]) read.invoke(null, c, src);
                }
            } finally {
                setProfileName(mine);
            }
            if (data == null || data.length == 0) {
                detect.invoke(null, c, game); // detect() remembers the format: leave it as this instance's
                if (!quietIfNone) {
                    Toast.makeText(a, tr("La instancia 1 no tiene guardado de este juego"), Toast.LENGTH_LONG).show();
                }
                return false;
            }
            Object dst = file.invoke(null, c, game, ext);
            // Before replacing anything: keep instance 2's own save, or the progress made on a previous copy.
            byte[] cur = null;
            String curExt = null;
            int now = ((Integer) detect.invoke(null, c, game)).intValue();
            if (now >= 0) {
                curExt = now == 0 ? ".dsv" : ".sav";
                cur = (byte[]) read.invoke(null, c, file.invoke(null, c, game, curExt));
            }
            if (cur != null && cur.length > 0 && !java.util.Arrays.equals(cur, data)) {
                keepSave(c, game, KEEP_PREV, cur); // what "Recuperar guardado anterior" brings back
                keepSave(c, game, PREV_EXT, curExt.getBytes("UTF-8"));
            }
            if (!saveExists(c, file.invoke(null, c, game, MARK_FIRST))) {
                if (cur != null && cur.length > 0) {
                    keepSave(c, game, KEEP_OWN, cur);
                } else {
                    curExt = null;
                }
                keepSave(c, game, MARK_FIRST, (curExt == null ? "none" : curExt).getBytes("UTF-8"));
            } else if (cur != null && cur.length > 0 && !java.util.Arrays.equals(cur, data)) {
                keepSave(c, game, KEEP_COPY, cur);
            }
            write.invoke(null, c, dst, data);
            detect.invoke(null, c, game);
            Toast.makeText(a, tr("Guardado de la instancia 1 copiado a la instancia 2 (") + data.length + tr(" bytes)"), Toast.LENGTH_LONG).show();
            return true;
        } catch (Throwable t) {
            setProfileName(mine);
            Toast.makeText(a, tr("No se pudo copiar el guardado: ") + t, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    // Files next to the saves of instance 2. MARK_FIRST exists while the active save is a copy of instance 1's;
    // it holds the format of the own save (".sav", ".dsv" or "none").
    private static final String MARK_FIRST = ".usa1";
    private static final String KEEP_OWN = ".propia";
    private static final String KEEP_COPY = ".copia1";
    private static final String KEEP_PREV = ".anterior";
    private static final String PREV_EXT = ".anteriorfmt";

    private static boolean saveExists(Context c, Object f) throws Exception {
        return ((Boolean) fsCall(f, "c", c)).booleanValue();
    }

    /** Writes <game><suffix> and reads it back; throws if it was not stored, so nothing gets replaced. */
    private static void keepSave(Context c, Object game, String suffix, byte[] data) throws Exception {
        Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
        Class<?> sio = appClasses("com.dsemu.drastic.SaveIo").get(0);
        Object f = sio.getMethod("file", Context.class, bi, String.class).invoke(null, c, game, suffix);
        sio.getMethod("writeFile", Context.class, bi, byte[].class).invoke(null, c, f, data);
        byte[] back = (byte[]) sio.getMethod("readFile", Context.class, bi).invoke(null, c, f);
        if (!java.util.Arrays.equals(back, data)) {
            throw new java.io.IOException(suffix);
        }
    }

    /** True when the selected game of instance 2 is using a copy of instance 1's save. */
    private static boolean usingFirstSave(Activity a) {
        try {
            Object game = selectedGame(a);
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            Class<?> sio = appClasses("com.dsemu.drastic.SaveIo").get(0);
            Context c = a.getApplicationContext();
            setProfileName(SECOND_PROFILE);
            return game != null && saveExists(c,
                    sio.getMethod("file", Context.class, bi, String.class).invoke(null, c, game, MARK_FIRST));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Puts instance 2's own save back. True when there was nothing to do or it worked. */
    private static boolean restoreOwnSave(Activity a) {
        if (!usingFirstSave(a)) {
            return true;
        }
        try {
            Object game = selectedGame(a);
            Class<?> bi = Class.forName("com.dsemu.drastic.filesystem.b");
            Class<?> sio = appClasses("com.dsemu.drastic.SaveIo").get(0);
            java.lang.reflect.Method detect = sio.getMethod("detect", Context.class, bi);
            java.lang.reflect.Method file = sio.getMethod("file", Context.class, bi, String.class);
            java.lang.reflect.Method read = sio.getMethod("readFile", Context.class, bi);
            java.lang.reflect.Method write = sio.getMethod("writeFile", Context.class, bi, byte[].class);
            Context c = a.getApplicationContext();
            Object mark = file.invoke(null, c, game, MARK_FIRST);
            String ownExt = new String((byte[]) read.invoke(null, c, mark), "UTF-8").trim();
            byte[] own = null;
            if (!"none".equals(ownExt)) {
                if (!".sav".equals(ownExt) && !".dsv".equals(ownExt)) {
                    throw new java.io.IOException(MARK_FIRST);
                }
                own = (byte[]) read.invoke(null, c, file.invoke(null, c, game, KEEP_OWN));
                if (own == null || own.length == 0) {
                    throw new java.io.IOException(KEEP_OWN);
                }
            }
            int now = ((Integer) detect.invoke(null, c, game)).intValue();
            if (now >= 0) { // keep what was played on the copy
                byte[] cur = (byte[]) read.invoke(null, c, file.invoke(null, c, game, now == 0 ? ".dsv" : ".sav"));
                if (cur != null && cur.length > 0) {
                    keepSave(c, game, KEEP_COPY, cur);
                }
            }
            if (own != null) {
                write.invoke(null, c, file.invoke(null, c, game, ownExt), own); // newest file: the one that loads
            } else { // instance 2 had no save of this game
                String[] both = new String[] { ".sav", ".dsv" };
                for (int i = 0; i < both.length; i++) {
                    Object f = file.invoke(null, c, game, both[i]);
                    if (saveExists(c, f)) {
                        fsCall(f, "n", c);
                    }
                }
            }
            fsCall(mark, "n", c);
            detect.invoke(null, c, game);
            Toast.makeText(a, tr("Se recuper\u00F3 la partida de la instancia 2"), Toast.LENGTH_SHORT).show();
            return true;
        } catch (Throwable t) {
            Toast.makeText(a, tr("No se pudo recuperar tu partida: ") + t, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** Instance 2: closes itself (only this one); instance 1 notices and goes back to normal. */
    private static void closeSecondInstance(final Activity a) {
        try {
            styled(builder(a).setTitle(tr("Cerrar instancia"))
                    .setMessage(tr("Se cierra solo esta instancia (la 2). La instancia 1 sigue abierta y vuelve a su estado normal."))
                    .setPositiveButton(tr("Cerrar"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            closingSecond = true; // the app's exit hook must not bring instance 2 back
                            try {
                                new File(a.getFilesDir(), "second_alive.txt").delete();
                                new File(a.getFilesDir(), RESTART_MARK).delete();
                                posFile(a, true).delete();
                                linkFile(a).delete();
                            } catch (Throwable ignored) {
                            }
                            try {
                                leaveWhy("L1745");
                            } catch (Throwable ignored) {
                            }
                            try {
                                a.finishAndRemoveTask();
                            } catch (Throwable t) {
                                a.finish();
                            }
                            ui.postDelayed(new Runnable() {
                                public void run() {
                                    android.os.Process.killProcess(android.os.Process.myPid());
                                }
                            }, 400L);
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static boolean launchVerified;
    private static boolean restartAccepted;
    private static boolean closingSecond;
    private static volatile String joinedHost; // instance 2: room of instance 1 it joined (to rejoin after a restart)
    private static final String RESTART_MARK = "second_restart.txt";

    private static boolean restartMarkFresh(Context c, long maxAgeMs) {
        try {
            File f = new File(c.getFilesDir(), RESTART_MARK);
            return f.exists() && System.currentTimeMillis() - f.lastModified() < maxAgeMs;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Called from ExitFlag.run() (patched), right before the app kills its own process after closing a game.
     * The engine is a singleton per process, so the app restarts the process to get a clean one.
     * Instance 1 keeps the app's own behaviour. In instance 2 the process must come back as instance 2:
     * it leaves a marker (so it is not closed as "not asked for") and a link to rejoin the room of
     * instance 1, then asks the helper process to start the second activity again.
     */
    public static void beforeExit() {
        try {
            if (!isSecond() || closingSecond || appRef == null) {
                return;
            }
            relaunchSecondProcess(appRef);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Called at the start of ThemedActivity.restartApp() (patched). That method is what "Cerrar juego y volver al
     * menu principal" (and the language/theme changes) use: it starts the launcher of the app and kills this process.
     * The launcher is the menu of instance 1, started with CLEAR_TASK, so from instance 2 it wiped instance 1 as well.
     * Instance 2 now comes back as instance 2 (its own menu) and instance 1 is never touched.
     * Returns true when it handled the call (the original restartApp must then do nothing).
     */
    public static boolean restartSecond(Activity a) {
        markPowerOff(a);
        markRoomRestore(a);
        try {
            if (!isSecond()) {
                return false;
            }
            if (closingSecond) {
                return true; // being closed on purpose: no restart, and above all no launcher of instance 1
            }
            relaunchSecondProcess(a);
        } catch (Throwable ignored) {
        }
        android.os.Process.killProcess(android.os.Process.myPid());
        return true;
    }

    // ---- la instancia 1 es la anfitriona: si se apaga desde el firmware, al volver crea la sala otra vez ----
    private static final String ROOM_RESTORE = "room_restore.txt";

    private static void markRoomRestore(Context c) {
        try {
            if (isSecond() || !selfRoom || !nativeEnabled() || roomMode() != MODE_HOST || !secondProcessAlive(c)
                    || !(is32() ? Fw32.poweredOff() : nativePoweredOff())) {
                return;
            }
            FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), ROOM_RESTORE));
            o.write(String.valueOf(android.os.Process.myPid()).getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) {
        }
    }

    private static void restoreRoom(Activity a) {
        try {
            if (isSecond() || a == null || !roomsAvailable() || nativeEnabled()) {
                return;
            }
            File f = new File(a.getFilesDir(), ROOM_RESTORE);
            if (!f.exists()) {
                return;
            }
            byte[] b = new byte[32];
            FileInputStream in = new FileInputStream(f);
            int n = in.read(b);
            in.close();
            if (new String(b, 0, Math.max(n, 0), "UTF-8").equals(String.valueOf(android.os.Process.myPid()))) {
                return; // el proceso que se esta cerrando no usa su propia marca
            }
            boolean fresh = System.currentTimeMillis() - f.lastModified() < 30000L;
            f.delete();
            if (!fresh || !secondProcessAlive(a)) {
                return;
            }
            String ip = is32() ? LOOPBACK : nativeLocalAddress();
            if (ip == null || ip.length() == 0) {
                ip = LOOPBACK;
            }
            nativeSelfLink(true);
            int r = nativeStart(MODE_HOST, playerName(), is32() ? LOOPBACK : "", MAX_PLAYERS);
            refreshLabel();
            if (r != 0) {
                nativeSelfLink(false);
                Toast.makeText(a, tr("No se pudo crear la sala (c\u00F3digo ") + r + ")", Toast.LENGTH_LONG).show();
                return;
            }
            selfRoom = true;
            selfIp = ip;
            startTrace("host (restaurada)");
            if (is32() || !LOOPBACK.equals(ip)) {
                startAnnouncer(a, playerName(), ip);
            }
            // tercera linea: la instancia 2 espera a salir de su juego en vez de rendirse
            FileOutputStream out = new FileOutputStream(linkFile(a));
            out.write((ip + "\n" + System.currentTimeMillis() + "\nrestore").getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {
        }
    }

    // ---- apagado desde el firmware: despues de reiniciar la app se abre la lista de juegos ----

    private static String powerOffMark() {
        return isSecond() ? "poweroff_2.txt" : "poweroff.txt";
    }

    private static void markPowerOff(Context c) {
        try {
            if (!(is32() ? Fw32.poweredOff() : nativePoweredOff())) {
                return;
            }
            writeOpenListMark(c);
        } catch (Throwable ignored) {
        }
    }

    private static void writeOpenListMark(Context c) throws java.io.IOException {
        FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), powerOffMark()));
        o.write(String.valueOf(android.os.Process.myPid()).getBytes("UTF-8"));
        o.close();
    }

    /** Main menu: if the console was just switched off, press "load game" once to show the game list. */
    private static void openListAfterPowerOff(final Activity a) {
        try {
            if (!a.getClass().getSimpleName().startsWith("DraSticActivity")) {
                return;
            }
            if (checkEngine32(a)) {
                return;
            }
            final File f = new File(a.getFilesDir(), powerOffMark());
            if (!f.exists()) {
                return;
            }
            byte[] b = new byte[32];
            FileInputStream in = new FileInputStream(f);
            int n = in.read(b);
            in.close();
            // the process that is closing also resumes its menu: only the new process uses the mark
            if (new String(b, 0, Math.max(n, 0), "UTF-8").equals(String.valueOf(android.os.Process.myPid()))) {
                return;
            }
            boolean fresh = System.currentTimeMillis() - f.lastModified() < 30000L;
            f.delete();
            if (fresh) {
                pressLoadGame(a, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void pressLoadGame(final Activity a, final int tries) {
        ui.postDelayed(new Runnable() {
            public void run() {
                try {
                    if (a.isFinishing()) {
                        return;
                    }
                    java.lang.reflect.Field field = a.getClass().getDeclaredField("l");
                    field.setAccessible(true);
                    View button = (View) field.get(a);
                    if (button != null && button.isEnabled() && button.isShown()) {
                        button.performClick();
                    } else if (tries < 10) {
                        pressLoadGame(a, tries + 1);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 500L);
    }

    /** Leaves the restart marker / room link and asks the helper process (:phoenix) to start the instance-2 menu again. */
    private static void relaunchSecondProcess(Context c) throws Exception {
        FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), RESTART_MARK));
        o.write(String.valueOf(System.currentTimeMillis()).getBytes("UTF-8"));
        o.close();
        String host = joinedHost;
        if (host != null && host.length() > 0) {
            FileOutputStream l = new FileOutputStream(linkFile(c));
            l.write((host + "\n" + System.currentTimeMillis()).getBytes("UTF-8"));
            l.close();
        }
        if (mainProcessRunning(c)) {
            // instance 1 is alive: IT opens instance 2 again next to itself (the way that already works the first
            // time), so it comes back inside the split screen instead of as a separate full-screen task
            FileOutputStream rf = new FileOutputStream(new File(c.getFilesDir(), REOPEN_MARK));
            rf.write(String.valueOf(System.currentTimeMillis()).getBytes("UTF-8"));
            rf.close();
            return;
        }
        Intent back = new Intent();
        back.setComponent(new ComponentName(c.getPackageName(), SECOND_ACTIVITY));
        back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Intent ph = new Intent();
        ph.setComponent(new ComponentName(c.getPackageName(), "com.dsemu.drastic.PhoenixActivity"));
        ph.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ph.putExtra("restart_intent", back);
        c.startActivity(ph);
    }

    /**
     * Instance 2 may only exist when the "2DA INSTANCIA" button asked for it just now.
     * If Android/Samsung restores it by itself (split screen, recents), it closes again.
     * Returns false while the instance is closing.
     */
    private static boolean verifySecondLaunch(final Activity a) {
        if (launchVerified) {
            return true;
        }
        try {
            File f = linkFile(a);
            boolean ok = false;
            if (f.exists()) {
                byte[] b = new byte[128];
                FileInputStream in = new FileInputStream(f);
                int n = in.read(b);
                in.close();
                String[] t = new String(b, 0, Math.max(n, 0), "UTF-8").split("\n");
                long when = t.length > 1 ? Long.parseLong(t[1].trim()) : 0L;
                ok = System.currentTimeMillis() - when < 30000L;
            }
            if (!ok && restartMarkFresh(a, 30000L)) {
                // the game was closed in this instance: the app restarts the process to reset the engine
                ok = true;
                restartAccepted = true;
            }
            if (ok) {
                launchVerified = true;
                return true;
            }
            new File(a.getFilesDir(), "second_alive.txt").delete();
            try {
                a.finishAndRemoveTask();
            } catch (Throwable t) {
                a.finish();
            }
            ui.postDelayed(new Runnable() {
                public void run() {
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            }, 400L);
            return false;
        } catch (Throwable t) {
            launchVerified = true;
            return true;
        }
    }

    private static final String REOPEN_MARK = "second_reopen.txt";

    private static boolean mainProcessRunning(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
            if (l != null) {
                for (int i = 0; i < l.size(); i++) {
                    if (c.getPackageName().equals(l.get(i).processName)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void reopenSecondAdjacent(Activity a) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(a.getPackageName(), SECOND_ACTIVITY));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | 0x00001000); // 0x1000 = LAUNCH_ADJACENT, as in launchSecond
            a.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private static boolean otherWasAlive;
    private static long deadSince;

    /** Instance 1: when instance 2 disappears, drop the link room and return to how things were. */
    private static void secondClosed(Activity a) {
        try {
            File f = linkFile(a);
            if (f.exists()) {
                f.delete();
            }
            if (selfRoom && nativeEnabled() && roomMode() == MODE_HOST) {
                leaveWhy("L1872");
                announcing = false;
                refreshLabel();
            }
            selfRoom = false;
            nativeSelfLink(false);
            Toast.makeText(a, tr("Instancia 2 cerrada. Multijugador vuelve a la normalidad."), Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    /** Copies everything that defines how a button looks and its size from another button. */
    private static void cloneButtonLook(Button src, Button b) {
        b.setTransformationMethod(src.getTransformationMethod());
        b.setTextColor(src.getTextColors());
        b.setLinkTextColor(src.getLinkTextColors());
        b.setTextSize(0, src.getTextSize());
        b.setTypeface(src.getTypeface());
        b.setLetterSpacing(src.getLetterSpacing());
        b.setGravity(src.getGravity());
        b.setIncludeFontPadding(src.getIncludeFontPadding());
        b.setLineSpacing(src.getLineSpacingExtra(), src.getLineSpacingMultiplier());
        b.setEllipsize(src.getEllipsize());
        b.setMaxLines(src.getMaxLines());
        b.setMinLines(src.getMinLines());
        b.setMinWidth(src.getMinWidth());
        b.setMinHeight(src.getMinHeight());
        b.setMinimumWidth(src.getMinimumWidth());
        b.setMinimumHeight(src.getMinimumHeight());
        if (src.getBackground() != null && src.getBackground().getConstantState() != null) {
            b.setBackground(src.getBackground().getConstantState().newDrawable(src.getResources()).mutate());
        } else {
            b.setBackground(src.getBackground());
        }
        b.setPadding(src.getPaddingLeft(), src.getPaddingTop(), src.getPaddingRight(), src.getPaddingBottom());
        b.setCompoundDrawablePadding(src.getCompoundDrawablePadding());
        b.setElevation(src.getElevation());
        b.setTranslationZ(src.getTranslationZ());
        if (src.getStateListAnimator() == null) {
            b.setStateListAnimator(null);
        }
        b.setOutlineProvider(src.getOutlineProvider());
        b.setClipToOutline(src.getClipToOutline());
        b.setAlpha(src.getAlpha());
        b.setScaleX(src.getScaleX());
        b.setScaleY(src.getScaleY());
        b.setFocusable(true);
        b.setSingleLine(src.getMaxLines() == 1);
    }

    private static void secondInstanceDialog(final Activity a) {
        try {
            if (Build.VERSION.SDK_INT < 24) {
                Toast.makeText(a, tr("Las instancias requieren Android 7.0 o superior"), Toast.LENGTH_LONG).show();
                return;
            }
            if (bothActive(a)) {
                Toast.makeText(a, tr("Las 2 instancias ya est\u00E1n abiertas"), Toast.LENGTH_SHORT).show();
                return;
            }
            styled(builder(a).setTitle(tr("2da instancia"))
                    .setMessage(roomsAvailable() ? tr("Abre una segunda copia del emulador, independiente de esta, y la conecta sola con esta "
                            + "para cargar otro juego en el mismo tel\u00E9fono y usar la conexi\u00F3n local entre los dos "
                            + "(por ejemplo intercambios de Pok\u00E9mon, como en melonDS).\n\n"
                            + "M\u00E1ximo 2 instancias. Se crea la sala aqu\u00ED y la instancia 2 se une sola. Solo elige un juego en cada instancia "
                            + "y entra a su modo inal\u00E1mbrico.\n\n"
                            + "Pon las dos en pantalla dividida para que ninguna se pause. "
                            + "Usa juegos o guardados distintos en cada instancia (si es el mismo juego, copia la ROM con otro nombre). "
                            + "Funciona con o sin Wi-Fi y con o sin datos móviles.")
                            : tr("Abre una segunda copia del emulador, independiente de esta, para cargar otro juego. "
                            + "En 32 bits las dos instancias no se conectan entre s\u00ED (no hay conexi\u00F3n local)."))
                    .setPositiveButton(tr("Abrir 2da instancia"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            launchSecond(a);
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    // ---- botón flotante para cambiar entre la instancia 1 y la 2 ----
    private static final int SWITCH_ID = 0x4d500003;

    private static void touchHeartbeat(Activity a) {
        writePosition(a);
        try {
            if (isSecond()) {
                // escritura atomica: la instancia 1 lee este archivo cada segundo y no debe verlo vacio a medias
                File tmp = new File(a.getFilesDir(), "second_alive.tmp");
                FileOutputStream o = new FileOutputStream(tmp);
                o.write(String.valueOf(android.os.Process.myPid()).getBytes("UTF-8"));
                o.close();
                tmp.renameTo(new File(a.getFilesDir(), "second_alive.txt"));
                if (restartAccepted) {
                    new File(a.getFilesDir(), RESTART_MARK).delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean otherInstanceAlive(Activity a) {
        if (isSecond()) {
            return true;
        }
        return secondProcessAlive(a);
    }

    /**
     * Instance 2 is alive while its process (":b") exists. A paused instance (file picker,
     * another app on top) stops updating the file, but it is not closed.
     */
    private static boolean secondProcessAlive(Context c) {
        try {
            byte[] b = new byte[32];
            FileInputStream in = new FileInputStream(new File(c.getFilesDir(), "second_alive.txt"));
            int n = in.read(b);
            in.close();
            int pid = Integer.parseInt(new String(b, 0, Math.max(n, 0), "UTF-8").trim());
            byte[] cmd = new byte[256];
            FileInputStream p = new FileInputStream("/proc/" + pid + "/cmdline");
            int m = p.read(cmd);
            p.close();
            String name = new String(cmd, 0, Math.max(m, 0), "UTF-8");
            int z = name.indexOf(0);
            if (!(z >= 0 ? name.substring(0, z) : name).endsWith(":b")) {
                return false;
            }
            // El proceso puede quedar vivo despues de cerrar su ventana: si ya no tiene ninguna tarea, se cierra
            if (secondHasTask(c) || secondPending(c) || restartMarkFresh(c, 25000L)) {
                noTaskSince = 0L;
                return true;
            }
            long now = System.currentTimeMillis();
            if (noTaskSince == 0L) {
                noTaskSince = now;
            }
            if (now - noTaskSince < 3000L) {
                return true;
            }
            noTaskSince = 0L;
            killSecondProcess(c);
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static long noTaskSince;

    /** True if some task of the app (recents) belongs to an activity of process ":b". In doubt, true. */
    private static boolean secondHasTask(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (android.app.ActivityManager.AppTask t : am.getAppTasks()) {
                ComponentName n = t.getTaskInfo().baseIntent.getComponent();
                if (n != null && c.getPackageManager().getActivityInfo(n, 0).processName.endsWith(":b")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    /** Instance 1: true from the moment "Abrir 2da instancia" was confirmed until instance 2 reports alive (or 15 s pass). */
    private static boolean secondPending(Context c) {
        try {
            File f = linkFile(c);
            return f.exists() && System.currentTimeMillis() - f.lastModified() < 15000L;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Both instances running (or the second one still opening): no third one may be created. */
    private static boolean bothActive(Context c) {
        if (isSecond()) {
            return true;
        }
        return secondProcessAlive(c) || secondPending(c);
    }

    private static File posFile(Context c, boolean secondInst) {
        return new File(c.getFilesDir(), secondInst ? "pos_2.txt" : "pos_1.txt");
    }

    /** Writes where this instance's window is on screen so the other can label "1" = top/left and "2" = bottom/right. */
    private static void writePosition(Activity a) {
        try {
            int[] xy = new int[2];
            a.getWindow().getDecorView().getLocationOnScreen(xy);
            FileOutputStream o = new FileOutputStream(posFile(a, isSecond()));
            o.write((xy[0] + "," + xy[1]).getBytes("UTF-8"));
            o.close();
        } catch (Throwable ignored) {
        }
    }

    /** Number shown for THIS window: 1 when it is the top (or left) one, 2 for the bottom (or right) one. */
    private static int visualNumber(Activity a) {
        int mine = isSecond() ? 2 : 1;
        try {
            File of = posFile(a, !isSecond());
            if (!of.exists() || System.currentTimeMillis() - of.lastModified() > 6000L) {
                return mine;
            }
            byte[] b = new byte[64];
            FileInputStream in = new FileInputStream(of);
            int n = in.read(b);
            in.close();
            String[] o = new String(b, 0, Math.max(n, 0), "UTF-8").split(",");
            int[] me = new int[2];
            a.getWindow().getDecorView().getLocationOnScreen(me);
            int ox = Integer.parseInt(o[0].trim()), oy = Integer.parseInt(o[1].trim());
            if (me[1] != oy) {
                return me[1] < oy ? 1 : 2;
            }
            if (me[0] != ox) {
                return me[0] < ox ? 1 : 2;
            }
        } catch (Throwable ignored) {
        }
        return mine;
    }

    private static boolean secondMuted;

    /** "Cerrar juego y volver al menu principal": it restarts the app and breaks the 2 instances, so it is off in instance 2. */
    private static boolean isCloseGameText(String x) {
        return x.contains("cerrar juego") || x.contains("close game") || x.contains("close the game");
    }

    private static boolean isPerGameText(String x) {
        return x.contains("por juego") || x.contains("per-game") || x.contains("per game")
                || x.contains("configuraci\u00F3n de este juego") || x.contains("configuracion de este juego")
                || x.contains("configuraci\u00F3n general") || x.contains("configuraci\u00F3n propia");
    }

    /** Instance 2 shares its settings with instance 1, so per-game options are disabled there. */
    private static void lockPerGameOptions(View v) {
        try {
            if (v instanceof TextView && !(v.getId() == SECOND_BUTTON_ID)) {
                CharSequence t = ((TextView) v).getText();
                String x = t == null ? "" : t.toString().toLowerCase();
                final boolean closeGame = isCloseGameText(x);
                if (isPerGameText(x) || closeGame) {
                    View row = null;
                    View p = v;
                    for (int i = 0; i < 6 && p != null; i++) {
                        Object par = p.getParent();
                        boolean inList = par instanceof android.widget.AbsListView
                                || (par != null && par.getClass().getName().contains("RecyclerView"));
                        if (p.isClickable() || p.isLongClickable() || inList
                                || p instanceof android.widget.CompoundButton) {
                            row = p;
                            break;
                        }
                        p = par instanceof View ? (View) par : null;
                    }
                    if (row == null && v.getParent() instanceof View) {
                        row = (View) v.getParent();
                    }
                    if (row != null && row.getTag() != "lockedPerGame" && row.getId() != android.R.id.content) {
                        row.setTag("lockedPerGame");
                        row.setAlpha(0.4f);
                        row.setLongClickable(false);
                        row.setOnTouchListener(new View.OnTouchListener() {
                            public boolean onTouch(View c, MotionEvent e) {
                                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                                    Toast.makeText(c.getContext(), closeGame
                                            ? tr("No disponible en la 2da instancia. Usa \"Cerrar Instancia\" en Configurar opciones.")
                                            : tr("No disponible en la 2da instancia (comparte ajustes con la 1)"), Toast.LENGTH_SHORT).show();
                                }
                                return true;
                            }
                        });
                    }
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    lockPerGameOptions(g.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateSwitchButton(final Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            touchHeartbeat(a);
            if (isSecond()) {
                lockPerGameOptions(a.getWindow().getDecorView());
                if (!secondMuted) {
                    // instance 2 starts silent; its own "Sonido activado" switch (Audio settings) turns it on
                    sendMute(!secondSoundOn);
                    secondMuted = lastMuteSent != null;
                }
            }
            boolean alive = otherInstanceAlive(a);
            if (!isSecond() && !alive) {
                // instance 2 closed its game and its process is gone: instance 1 (in the split screen) opens it again
                // next to itself, the same way it opened it the first time
                try {
                    File rf = new File(a.getFilesDir(), REOPEN_MARK);
                    if (rf.exists()) {
                        boolean fresh = System.currentTimeMillis() - rf.lastModified() < 30000L;
                        rf.delete();
                        if (fresh) {
                            reopenSecondAdjacent(a);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!isSecond() && !alive && restartMarkFresh(a, 25000L)) {
                alive = true; // instance 2 is restarting after closing its game: not closed
            }
            if (!isSecond()) {
                // una sola lectura fallida no basta para decir que la instancia 2 se cerro: se espera 8 s seguidos
                long nowMs = System.currentTimeMillis();
                if (alive) {
                    deadSince = 0L;
                } else if (otherWasAlive) {
                    if (deadSince == 0L) {
                        deadSince = nowMs;
                        try {
                            nativeNote(tr("instancia 2 no responde: se espera 8 s antes de cerrar la sala"));
                        } catch (Throwable ignored) {
                        }
                    }
                    if (nowMs - deadSince < 8000L) {
                        alive = true;
                    }
                }
                if (otherWasAlive && !alive) {
                    secondClosed(a);
                }
                otherWasAlive = alive;
            }
            boolean show = alive; // "→ 2" only exists while instance 2 is open
            // instance 1 (the original, has the chat icon): "→ 2" switches. Instance 2 (the new one): "✕ 2" only closes it.
            String swText = isSecond() ? "#2 \u2715" : "#1"; // #1 only labels; #2 only closes instance 2
            View sb = a.findViewById(SECOND_BUTTON_ID);
            if (sb instanceof TextView && !isSecond()) {
                boolean blocked = bothActive(a);
                TextView bb = (TextView) sb;
                bb.setEnabled(!blocked);
                bb.setAlpha(blocked ? 0.45f : 1f);
                String want = blocked ? tr("2da Instancia (ya abierta)") : tr("2da Instancia");
                if (!want.contentEquals(bb.getText())) {
                    bb.setText(want);
                }
            }
            View v = a.findViewById(SWITCH_ID);
            if (v == null) {
                if (!show) {
                    return;
                }
                Button b = new Button(a);
                b.setId(SWITCH_ID);
                b.setAllCaps(false);
                b.setText(swText);
                b.setTextSize(12f);
                b.setTextColor(0xFFFFFFFF);
                b.setPadding(0, 0, 0, 0);
                b.setAlpha(0.85f);
                b.setBackgroundDrawable(round(a, 0xFF4F6BED, 22));
                // always drawn above the game screens (chat icon uses 6, chat panel 8)
                b.setStateListAnimator(null);
                b.setElevation(dp(a, 7));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(a, isSecond() ? 68 : 48), dp(a, 40),
                        Gravity.TOP | Gravity.LEFT);
                a.addContentView(b, lp);
                makeDraggable(a, b);
                try {
                    // split screen divider / rotation: keep the button inside the window at every layout change
                    final View btn = b;
                    ((View) b.getParent()).addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                        public void onLayoutChange(View p, int l, int t, int r, int bm, int ol, int ot, int or, int ob) {
                            if (r - l != or - ol || bm - t != ob - ot) {
                                keepInside(btn);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
                v = b;
            }
            if (v instanceof Button && !swText.contentEquals(((Button) v).getText())) {
                ((Button) v).setText(swText);
            }
            v.setVisibility(show ? View.VISIBLE : View.GONE);
            keepInside(v);
        } catch (Throwable ignored) {
        }
    }

    /**
     * The game screen is a SurfaceView: Android cuts a "hole" in the window for it and only
     * recalculates that hole on a layout pass. setX/setY do not trigger one, so a moved button
     * showed only where it overlapped its old place. Force the recalculation after every move.
     */
    private static void refreshRegion(View v) {
        ViewParent p = v.getParent();
        if (p != null) {
            p.requestTransparentRegion(v);
            v.requestLayout();
        }
    }

    /** The window can shrink (split screen divider, rotation): pull the button back into view. */
    private static void keepInside(View v) {
        View parent = (View) v.getParent();
        if (parent == null || v.getWidth() <= 0 || parent.getWidth() <= 0) {
            return;
        }
        float x = Math.max(0, Math.min(v.getX(), parent.getWidth() - v.getWidth()));
        float y = Math.max(0, Math.min(v.getY(), parent.getHeight() - v.getHeight()));
        if (x != v.getX() || y != v.getY()) {
            v.setX(x);
            v.setY(y);
            refreshRegion(v);
        }
    }

    /** Lets the floating "1/2" button be dragged anywhere; a plain tap still switches instance. */
    private static void makeDraggable(final Activity a, final Button b) {
        final SharedPreferences prefs = a.getSharedPreferences("multiplayer", Context.MODE_PRIVATE);
        final String kx = isSecond() ? "sw2_x" : "sw1_x";
        final String ky = isSecond() ? "sw2_y" : "sw1_y";
        b.post(new Runnable() {
            public void run() {
                try {
                    View parent = (View) b.getParent();
                    float w = parent.getWidth(), h = parent.getHeight();
                    float x = prefs.getFloat(kx, -1f), y = prefs.getFloat(ky, -1f);
                    if (x < 0 || y < 0) {
                        x = w - b.getWidth() - dp(a, 6);
                        y = dp(a, 72);
                    }
                    b.setX(Math.max(0, Math.min(x, w - b.getWidth())));
                    b.setY(Math.max(0, Math.min(y, h - b.getHeight())));
                    refreshRegion(b);
                } catch (Throwable ignored) {
                }
            }
        });
        final float slop = dp(a, 8);
        b.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startX, startY;
            boolean dragging;

            public boolean onTouch(View v, MotionEvent e) {
                try {
                    View parent = (View) v.getParent();
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            downY = e.getRawY();
                            startX = v.getX();
                            startY = v.getY();
                            dragging = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                            if (!dragging && Math.abs(dx) + Math.abs(dy) > slop) {
                                dragging = true;
                                ((ViewGroup) parent).requestDisallowInterceptTouchEvent(true);
                            }
                            if (dragging) {
                                v.setX(Math.max(0, Math.min(startX + dx, parent.getWidth() - v.getWidth())));
                                v.setY(Math.max(0, Math.min(startY + dy, parent.getHeight() - v.getHeight())));
                                refreshRegion(v);
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (dragging) {
                                prefs.edit().putFloat(kx, v.getX()).putFloat(ky, v.getY()).apply();
                            } else {
                                if (isSecond()) {
                                    closeSecondInstance(a); // in instance 2 this button only closes instance 2
                                }
                                // instance 1: "#1" is only a label, it does nothing
                            }
                            return true;
                        default:
                            return true;
                    }
                } catch (Throwable t) {
                    return false;
                }
            }
        });
    }

    /** Brings the other instance to the front (like tapping its card in recents). */
    private static void switchInstance(Activity a) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            if (isSecond()) {
                Intent m = a.getPackageManager().getLaunchIntentForPackage(a.getPackageName());
                if (m != null) {
                    i = m;
                }
            } else {
                i.setComponent(new ComponentName(a.getPackageName(), SECOND_ACTIVITY));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(a, tr("No se pudo cambiar de instancia"), Toast.LENGTH_SHORT).show();
        }
    }

    private static File linkFile(Context c) {
        return new File(c.getFilesDir(), "second_link.txt");
    }

    /** Instance 1: makes sure a room is open, tells instance 2 where it is, and opens it. */
    private static boolean skipSplitHint;

    /** True when this window is NOT in split screen / multi-window (so LAUNCH_ADJACENT has nothing to sit next to). */
    private static boolean needsSplitHint(Activity a) {
        try {
            return !isSecond() && !skipSplitHint && !a.isInMultiWindowMode();
        } catch (Throwable t) {
            return false; // cannot tell: do not get in the way
        }
    }

    private static void splitHintDialog(final Activity a) {
        try {
            styled(builder(a).setTitle(tr("Pantalla dividida recomendada"))
                    .setMessage(tr("Para ver las dos instancias a la vez, primero pon esta app en pantalla dividida "
                            + "(en Recientes, toca el icono de la app y elige \u00ABPantalla dividida\u00BB). "
                            + "Si no, la instancia 2 se abrir\u00E1 a pantalla completa y la instancia 1 se pausar\u00E1."))
                    .setPositiveButton(tr("Abrir igual"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            skipSplitHint = true;
                            try {
                                launchSecond(a);
                            } finally {
                                skipSplitHint = false;
                            }
                        }
                    })
                    .setNegativeButton(tr("Cancelar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static void launchSecond(final Activity a) {
        try {
            if (bothActive(a)) {
                Toast.makeText(a, tr("Las 2 instancias ya est\u00E1n abiertas"), Toast.LENGTH_SHORT).show();
                return;
            }
            if (needsSplitHint(a)) {
                splitHintDialog(a);
                return;
            }
            if (!roomsAvailable()) {
                // sin libwfcdiag no hay salas: solo se abre la otra copia, solo se abre la otra copia
                FileOutputStream mark = new FileOutputStream(linkFile(a));
                mark.write(("-\n" + System.currentTimeMillis()).getBytes("UTF-8"));
                mark.close();
                Intent second = new Intent();
                second.setComponent(new ComponentName(a.getPackageName(), SECOND_ACTIVITY));
                second.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | 0x00001000);
                a.startActivity(second);
                return;
            }
            String ip = nativeLocalAddress();
            if (ip == null || ip.length() == 0) {
                ip = LOOPBACK; // sin Wi-Fi: las dos instancias se enlazan dentro del teléfono
            }
            boolean on = nativeEnabled();
            if (on && roomMode() != MODE_HOST) {
                Toast.makeText(a, tr("Ya est\u00E1s en la sala de otro jugador. Sal de ella para enlazar la instancia 2."), Toast.LENGTH_LONG).show();
                return;
            }
            if (on && !selfRoom && playerCount() <= 1) {
                // a room made earlier may be tied to the Wi-Fi device and cannot hear the other instance: remake it
                if (leaveWhy("L2327") == 0) {
                    announcing = false;
                    on = false;
                }
            }
            if (!on) {
                nativeSelfLink(true);
                // 32 bits: el enlace entre instancias va siempre por dentro del telefono (127.0.0.1), asi no
                // depende de que el Wi-Fi o los datos esten encendidos, apagados o cambien
                if (is32()) {
                    ip = LOOPBACK;
                }
                int r = nativeStart(MODE_HOST, playerName(), is32() ? LOOPBACK : "", MAX_PLAYERS);
                refreshLabel();
                if (r != 0) {
                    nativeSelfLink(false);
                    if (r == -2) {
                        gameOpenDialog(a);
                    } else {
                        Toast.makeText(a, tr("No se pudo crear la sala (c\u00F3digo ") + r + ")", Toast.LENGTH_LONG).show();
                    }
                    return;
                }
                selfRoom = true;
                selfIp = ip;
                startTrace("host (instancia 2)");
                // 32 bits: la sala tambien admite otros telefonos; con LOOPBACK el anuncio usa la direccion
                // que haya en cada momento (nada si no hay red)
                if (is32() || !LOOPBACK.equals(ip)) {
                    startAnnouncer(a, playerName(), ip);
                }
            }
            if (selfRoom && selfIp != null) {
                ip = selfIp; // la dirección con la que se creó la sala, aunque la red haya cambiado
            }
            FileOutputStream out = new FileOutputStream(linkFile(a));
            out.write((ip + "\n" + System.currentTimeMillis()).getBytes("UTF-8"));
            out.close();
            Intent i = new Intent();
            i.setComponent(new ComponentName(a.getPackageName(), SECOND_ACTIVITY));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | 0x00001000);
            a.startActivity(i);
            Toast.makeText(a, tr("Sala creada. La instancia 2 se unirá sola; elige el juego en cada una."), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(a, tr("No se pudo abrir la segunda instancia"), Toast.LENGTH_LONG).show();
        }
    }

    private static boolean selfRoom;
    private static String selfIp;
    private static final String LOOPBACK = "127.0.0.1";

    /** The room has to exist before a game starts, so with a game running it cannot be created. */
    private static void gameOpenDialog(Activity a) {
        try {
            styled(builder(a).setTitle(tr("Hay un juego abierto"))
                    .setMessage(tr("La conexi\u00F3n entre instancias se crea antes de iniciar el juego, "
                            + "as\u00ED que no se puede enlazar con un juego en marcha.\n\n"
                            + "Sal del juego en esta instancia (vuelve a la lista de juegos)")
                            + (isSecond() ? "." : tr(" y toca otra vez \"2da Instancia\"."))
                            + tr(" Despu\u00E9s abre el juego en cada instancia."))
                    .setPositiveButton("OK", null).create());
        } catch (Throwable ignored) {
        }
    }

    private static volatile boolean autoJoining;
    private static int autoTries;
    private static boolean restoreHint;

    /** Instance 2: joins the room that instance 1 announced in second_link.txt (retries a few times). */
    private static void autoJoinFromLink(final Activity a) {
        try {
            if (!isSecond() || autoJoining || a == null || !roomsAvailable() || nativeEnabled()) {
                return;
            }
            final File f = linkFile(a);
            if (!f.exists()) {
                return;
            }
            byte[] b = new byte[128];
            FileInputStream in = new FileInputStream(f);
            int n = in.read(b);
            in.close();
            String[] t = new String(b, 0, Math.max(n, 0), "UTF-8").split("\n");
            long when = t.length > 1 ? Long.parseLong(t[1].trim()) : 0L;
            final boolean restore = t.length > 2 && "restore".equals(t[2].trim());
            if (t.length < 2 || System.currentTimeMillis() - when > (restore ? 600000L : 120000L) || autoTries >= 20) {
                f.delete();
                autoTries = 0;
                return;
            }
            final String host = t[0].trim();
            autoJoining = true;
            autoTries++;
            new Thread(new Runnable() {
                public void run() {
                    nativeSelfLink(true);
                    nativeCancelConnect(false);
                    final int code = nativeStart(MODE_JOIN, playerName(), host, MAX_PLAYERS);
                    if (code != 0) {
                        nativeSelfLink(false);
                    }
                    ui.post(new Runnable() {
                        public void run() {
                            autoJoining = false;
                            if (code == 0) {
                                joinedHost = host;
                                restoreHint = false;
                                f.delete();
                                autoTries = 0;
                                refreshLabel();
                                startTrace("join " + host);
                                Toast.makeText(a, tr("Conectado a la instancia 1. Elige el juego y entra a su modo inalámbrico."), Toast.LENGTH_LONG).show();
                            } else if (code == -2 && restore) {
                                // hay un juego abierto: se conserva el enlace y se reintenta al salir del juego
                                autoTries = 0;
                                if (!restoreHint) {
                                    restoreHint = true;
                                    Toast.makeText(a, tr("Sal del juego en la instancia 2 para volver a conectarla."), Toast.LENGTH_LONG).show();
                                }
                            } else if (code == -2) {
                                f.delete();
                                autoTries = 0;
                                gameOpenDialog(a);
                            }
                        }
                    });
                }
            }, "DraSticAutoJoin").start();
        } catch (Throwable ignored) {
            autoJoining = false;
        }
    }

    /** Motor de 64 bits (2da instancia, firmware...). Las salas de Wi-Fi local estan en los dos. */
    private static boolean engineAvailable() {
        return roomsAvailable() && !is32();
    }

    private static boolean is32() {
        try {
            nativeWfc32(-1);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean roomsAvailable() {
        loadWfcDiag();
        try {
            nativeEnabled();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void message(String title, String text) {
        try {
            styled(builder(activity).setTitle(title).setMessage(text)
                    .setPositiveButton("OK", null).create());
        } catch (Throwable ignored) {
        }
    }

    private static String playerName() {
        String m = null;
        try {
            // DraStic's configured player nickname (f0.h.K, default "Dr Drastic")
            m = (String) Class.forName("f0.h").getField("K").get(null);
        } catch (Throwable ignored) {
        }
        if (m == null || m.trim().length() == 0) {
            m = Build.MODEL == null ? "DraStic" : Build.MODEL;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < m.length() && sb.length() < 24; i++) {
            char c = m.charAt(i);
            if (c >= 32 && c < 127 && c != '|') {
                sb.append(c);
            }
        }
        String n = sb.length() == 0 ? "DraStic" : sb.toString();
        if (isSecond()) {
            n = (n.length() > 22 ? n.substring(0, 22) : n) + " 2";
        }
        return n;
    }

    private void host() {
        String ip = nativeLocalAddress();
        if (ip == null || ip.length() == 0) {
            message(tr("Sin red"), tr("No se encontr\u00F3 una red local. Con\u00E9ctate a Wi-Fi o activa el punto de acceso y vuelve a intentar."));
            return;
        }
        nativeSelfLink(false);
        selfRoom = false;
        int r = nativeStart(MODE_HOST, playerName(), "", MAX_PLAYERS);
        refreshLabel();
        if (r == 0) {
            startTrace("host");
            startAnnouncer(activity, playerName(), ip);
            showRoom(tr("Sala creada"),
                    tr("Tu nombre: ") + playerName() + tr("\nTu IP: ") + ip
                            + tr("\n\nHasta ") + MAX_PLAYERS + tr(" jugadores por sala."
                            + "\nLos otros jugadores pueden elegir \"Buscar salas y unirme\" o \"Unirse escribiendo la IP\"."
                            + "\n\nIMPORTANTE: todos deben tener la misma ROM (mismo juego, misma regi\u00F3n y versi\u00F3n)."
                            + "\nDespu\u00E9s abre el juego y entra a su modo inal\u00E1mbrico/multijugador local."
                            + "\n\n") + tr(ANCLAJE_TIP),
                    false);
        } else {
            failed(r);
        }
    }

    private void join() {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        input.setHint("192.168.1.10");
        final SharedPreferences prefs = activity.getSharedPreferences("multiplayer", Context.MODE_PRIVATE);
        String own = isSecond() ? nativeLocalAddress() : "";
        input.setText(own != null && own.length() > 0 ? own : prefs.getString("last_ip", ""));
        styled(withBack(builder(activity))
                .setTitle(tr("Direcci\u00F3n IP del anfitri\u00F3n"))
                .setMessage(tr(ANCLAJE_TIP))
                .setView(input)
                .setPositiveButton(tr("Unirse"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String ip = input.getText().toString().trim();
                        prefs.edit().putString("last_ip", ip).apply();
                        joinRoom(ip);
                    }
                })
                .setNegativeButton(tr("Cancelar"), null)
                .create());
    }


    // ======================= Infrarrojo con otro telefono =======================

    /**
     * El infrarrojo solo habla con el jugador elegido aqui: su IP queda en files/ir_peer.txt, que lee el nucleo
     * (cart/ir.c). No hay nadie marcado hasta que cada quien elige; el archivo se borra al salir de la sala.
     */
    private void irPeer() {
        final File file = new File(activity.getFilesDir(), "ir_peer.txt");
        String saved = null;
        try {
            BufferedReader r = new BufferedReader(new FileReader(file));
            saved = r.readLine();
            r.close();
        } catch (IOException e) {
            // automatico
        }
        final List<String> ips = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                String ip = p.optString("ip");
                if (!p.optBoolean("local") && validIpv4(ip) && !ip.startsWith("127.") && !"0.0.0.0".equals(ip)) {
                    ips.add(ip);
                    names.add(p.optString("name"));
                }
            }
        } catch (Throwable ignored) {
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        box.addView(label(activity, tr("Solo se conecta con el jugador que elijas.") + "\n\n"
                + irConnectedText() + "\n\n"
                + tr("Desconectar no termina un combate o intercambio ya iniciado.") + "\n\n"
                + tr("Al usar el infrarrojo, solo hay trucos si el anfitrión de la sala los permite."), 15, ink(activity), false));
        final android.widget.RadioGroup group = new android.widget.RadioGroup(activity);
        final boolean choose = !ips.isEmpty();
        if (!choose) {
            TextView none = label(activity, tr("No hay otros teléfonos en la sala."), 15, muted(activity), false);
            none.setPadding(0, dp(activity, 16), 0, 0);
            box.addView(none);
        }
        if (choose) {
            TextView ask = label(activity, tr("Elige con quién conectar (esa persona debe aceptar):"), 15, ink(activity), true);
            ask.setPadding(0, dp(activity, 16), 0, dp(activity, 4));
            box.addView(ask);
            int checked = 0;
            for (int i = 1; i <= ips.size(); i++) {
                android.widget.RadioButton option = new android.widget.RadioButton(activity);
                option.setId(1000 + i);
                option.setText(names.get(i - 1) + " (" + ips.get(i - 1) + ")");
                option.setTextColor(ink(activity));
                group.addView(option);
                if (ips.get(i - 1).equals(saved)) {
                    checked = i;
                }
            }
            if (checked > 0) {
                group.check(1000 + checked);
            }
            box.addView(group);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog.Builder dialog = builder(activity)
                .setTitle(tr("Infrarrojo con otro teléfono"))
                .setView(scroll)
                .setNegativeButton(tr("Cancelar"), null);
        if (choose) {
            dialog.setPositiveButton(tr("Conectar"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    int i = group.getCheckedRadioButtonId() - 1000;
                    if (i <= 0) {
                        return; // no eligio a nadie
                    }
                    irPeerName = null;
                    irPeerAddress = null;
                    try {
                        if (!irLinked(activity, ips.get(i - 1))) {
                            new File(activity.getFilesDir(), "ir_link.txt").delete();
                        }
                        irSwitch(activity, ips.get(i - 1));
                        FileWriter w = new FileWriter(file);
                        w.write(ips.get(i - 1));
                        w.close();
                        irAskId = System.currentTimeMillis();
                        irAskLeft = 5;
                        irAskAddress = ips.get(i - 1);
                        Toast.makeText(activity, tr("Solicitud enviada. Esperando respuesta..."), Toast.LENGTH_LONG).show();
                    } catch (IOException e) {
                        message(tr("Infrarrojo con otro teléfono"), tr("No se pudo guardar."));
                    }
                }
            });
        }
        if (irChosen(activity) != null) {
            dialog.setNeutralButton(tr("Desconectar"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    irDisconnect(activity.getApplicationContext());
                }
            });
        }
        styled(dialog.create());
    }

    // ======================= ZeroTier (VPN) =======================

    private void zeroTier() {
        final String own = nativeVpnAddress();
        if (own == null || own.length() == 0) {
            messageBack("ZeroTier", tr("No se encontr\u00F3 la VPN. Abre ZeroTier One, activa tu red (debe estar autorizada) "
                    + "y vuelve a intentar."));
            return;
        }
        styled(withBack(builder(activity))
                .setTitle(tr("ZeroTier \u00B7 tu IP: ") + own)
                .setItems(new String[] { tr("Crear sala"), tr("Unirme con la IP ZeroTier del anfitri\u00F3n") },
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    hostZeroTier(own);
                                } else {
                                    joinZeroTier(own);
                                }
                            }
                        })
                .setNegativeButton(tr("Cancelar"), null)
                .create());
    }

    /** true for a plain IPv4 address such as 10.147.17.5. */
    private static boolean validIpv4(String t) {
        if (t == null) {
            return false;
        }
        String[] p = t.trim().split("\\.", -1);
        if (p.length != 4) {
            return false;
        }
        try {
            for (int i = 0; i < 4; i++) {
                if (p[i].length() == 0 || p[i].length() > 3) {
                    return false;
                }
                int v = Integer.parseInt(p[i]);
                if (v < 0 || v > 255) {
                    return false;
                }
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Copies the text to the clipboard (so the host can paste its ZeroTier IP in a chat). */
    private void copyText(String label, String text) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    activity.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
        } catch (Throwable ignored) {
        }
    }

    /** An IPv4 address found in the clipboard (the host may have sent it by chat), or null. */
    private String clipboardIp() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(activity);
                if (t != null && validIpv4(t.toString())) {
                    return t.toString().trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void hostZeroTier(String own) {
        nativeSelfLink(false);
        selfRoom = false;
        announcing = false; // room search uses broadcast and is only for the local Wi-Fi
        int r = nativeStart(MODE_HOST | VIA_VPN, playerName(), "", MAX_PLAYERS);
        refreshLabel();
        if (r == 0) {
            startTrace("host zerotier");
            copyText(tr("IP ZeroTier"), own);
            Toast.makeText(activity, tr("IP ZeroTier copiada: p\u00E9gala en el chat para los dem\u00E1s"), Toast.LENGTH_LONG).show();
            showRoom(tr("Sala creada (ZeroTier)"),
                    tr("Tu nombre: ") + playerName() + tr("\nTu IP ZeroTier: ") + own + tr(" (copiada)"
                            + "\n\nLos otros eligen \"Jugar por ZeroTier\" y escriben esa IP (si ya la copiaron, aparece sola)."
                            + "\n\nTodos deben estar en la misma red ZeroTier y tener la misma ROM."),
                    false);
        } else {
            failedZeroTier(r);
        }
    }

    private void joinZeroTier(final String own) {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_PHONE);
        input.setHint(tr("IP ZeroTier del anfitri\u00F3n"));
        final SharedPreferences prefs = activity.getSharedPreferences("multiplayer", Context.MODE_PRIVATE);
        String clip = clipboardIp();
        input.setText(clip != null && !clip.equals(own) ? clip : prefs.getString("last_zt_ip", ""));
        styled(builder(activity)
                .setTitle(tr("Unirme por ZeroTier"))
                .setView(input)
                .setPositiveButton(tr("Unirse"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String host = input.getText().toString().trim();
                        if (!validIpv4(host)) {
                            message("ZeroTier", tr("Escribe una IP v\u00E1lida, por ejemplo 10.147.17.5. "
                                    + "Es la que muestra el anfitri\u00F3n en su ventana \"Sala creada\"."));
                            return;
                        }
                        if (host.equals(own)) {
                            message("ZeroTier", tr("Esa es tu propia IP. Escribe la del anfitri\u00F3n."));
                            return;
                        }
                        prefs.edit().putString("last_zt_ip", host).apply();
                        connect(host, VIA_VPN);
                    }
                })
                .setNegativeButton(tr("Cancelar"), null)
                .create());
    }

    /** Join refused because the host runs another version of the app. */
    private void versionMismatch() {
        message(tr("Versi\u00F3n distinta"), tr("Tu versi\u00F3n y la del anfitri\u00F3n son distintas. Usa la misma versi\u00F3n o actualiza la app con la misma versi\u00F3n que la otra persona: los dos deben tener exactamente la misma para jugar juntos (por Wi-Fi local o por ZeroTier).\n\nTu versi\u00F3n: ")
                + appBuild() + hostBuildLine());
    }

    /** "\nVersión del anfitrión: N" when the host told us its build, else empty. */
    private static String hostBuildLine() {
        try {
            int b = nativePeerBuild();
            return b > 0 ? "\n" + tr("Versi\u00F3n del anfitri\u00F3n: ") + b : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private void failedZeroTier(int code) {
        if (code == -5) {
            versionMismatch();
            return;
        }
        if (code == -2) {
            failed(code);
            return;
        }
        message("ZeroTier", tr("No se pudo conectar por ZeroTier.\n\n\u2022 Los dos deben estar en la misma red y autorizados."
                + "\n\u2022 El anfitri\u00F3n debe crear la sala desde \"Jugar por ZeroTier\"."
                + "\n\u2022 Usa su IP de ZeroTier, no la del Wi-Fi."
                + "\n\u2022 La primera conexi\u00F3n puede tardar: ZeroTier busca un camino directo entre los dos. "
                + "Prueba otra vez en unos segundos."
                + "\n\u2022 Si va con mucho retraso, es que ZeroTier est\u00E1 usando un servidor intermedio (relay); "
                + "a veces mejora cambiando de Wi-Fi a datos m\u00F3viles en uno de los dos."
                + "\n\nC\u00F3digo ") + code + ":\n" + nativeDiagnostic());
    }

    private void joinRoom(String ip) {
        String own = nativeLocalAddress();
        if (!isSecond() && ip != null && own != null && own.length() > 0 && own.equals(ip.trim())) {
            message(tr("Multijugador"), tr("Esa IP (") + own + tr(") es la de este tel\u00E9fono. Escribe la IP del anfitri\u00F3n, la que aparece en su ventana \"Sala creada\"."));
            return;
        }
        connect(ip, 0);
    }

    private void connect(final String host, final int via) {
        final boolean[] cancelled = new boolean[1];
        nativeCancelConnect(false);
        final DialogInterface.OnClickListener onCancel = new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                cancelled[0] = true;
                try {
                    nativeCancelConnect(true);
                } catch (Throwable ignored) {
                }
            }
        };
        final AlertDialog wait = styled(builder(activity).setTitle(tr("Multijugador"))
                .setMessage(tr("Conectando con la sala\u2026")).setCancelable(true)
                .setOnCancelListener(new DialogInterface.OnCancelListener() { // back button
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        onCancel.onClick(dialog, 0);
                    }
                })
                .setNegativeButton(tr("Cancelar"), onCancel).create());
        new Thread(new Runnable() {
            public void run() {
                nativeSelfLink(false);
                int code = nativeStart(MODE_JOIN | via, playerName(), host, MAX_PLAYERS);
                // the host may not have answered yet (Wi-Fi waking up, first packets lost): try again, up to 3 times
                for (int tries = 1; code == -3 && tries < 3 && !cancelled[0]; tries++) {
                    try {
                        Thread.sleep(1000L);
                    } catch (InterruptedException ignored) {
                    }
                    if (cancelled[0]) {
                        break;
                    }
                    code = nativeStart(MODE_JOIN | via, playerName(), host, MAX_PLAYERS);
                }
                final int result = code;
                ui.post(new Runnable() {
                    public void run() {
                        try {
                            wait.dismiss();
                        } catch (Throwable ignored) {
                        }
                        if (cancelled[0] || result == -4) {
                            if (result == 0) {
                                leaveWhy("conexion cancelada"); // it connected just as the person cancelled
                            }
                            nativeCancelConnect(false);
                            refreshLabel();
                            Toast.makeText(activity, tr("Conexi\u00F3n cancelada"), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (via != 0 && result != 0) {
                            refreshLabel();
                            failedZeroTier(result);
                        } else {
                            joined(host, result);
                        }
                    }
                });
            }
        }, "DraSticJoin").start();
    }

    private void joined(String ip, int r) {
        refreshLabel();
        if (r == 0) {
            startTrace("join " + ip);
            showRoom(tr("Conectado a la sala"),
                    tr("Tu nombre: ") + playerName() + tr("\nSala en: ") + ip
                            + tr("\n\nIMPORTANTE: debes tener la misma ROM que el anfitri\u00F3n (mismo juego, misma regi\u00F3n y versi\u00F3n)."
                            + "\nAhora abre el juego y entra a su modo inal\u00E1mbrico/multijugador local."),
                    true);
        } else {
            failed(r);
        }
    }

    /** Leaves the settings screens and returns to the game list; the room stays active. */
    private void openGameList() {
        try {
            Intent i = activity.getPackageManager().getLaunchIntentForPackage(activity.getPackageName());
            if (isSecond()) {
                i = new Intent().setComponent(new ComponentName(activity.getPackageName(), SECOND_ACTIVITY));
            }
            if (i == null) {
                activity.finish();
                return;
            }
            ComponentName c = i.getComponent();
            boolean isList = c != null && c.getClassName().equals(activity.getClass().getName());
            if (isList) {
                Toast.makeText(activity, tr("Elige un juego de la lista"), Toast.LENGTH_LONG).show();
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            activity.startActivity(i);
            activity.finish();
            Toast.makeText(activity, tr("Elige el juego y entra a su modo inal\u00E1mbrico"), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            try {
                activity.finish();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---- live room / player list ----

    private static String playersText(boolean joined, HashSet<String> seen, Activity a, boolean first) {
        StringBuilder sb = new StringBuilder();
        try {
            JSONObject o = new JSONObject(nativeSnapshot());
            JSONArray ps = o.optJSONArray("players");
            String hostName = null;
            int total = ps == null ? 0 : ps.length();
            int active = 0;
            for (int i = 0; i < total; i++) {
                JSONObject p = ps.getJSONObject(i);
                int st = p.optInt("status");
                if (st == 1 || st == 2) {
                    active++;
                }
                if (st == 2) {
                    hostName = p.optString("name");
                }
            }
            if (joined && hostName != null) {
                sb.append(tr("Sala de: ")).append(hostName).append("\n\n");
            }
            sb.append(tr("Jugadores conectados (")).append(active).append("/").append(MAX_PLAYERS).append("):\n");
            for (int i = 0; i < total; i++) {
                JSONObject p = ps.getJSONObject(i);
                int st = p.optInt("status");
                if (st != 1 && st != 2 && st != 3) {
                    continue; // 4 = ya se desconecto: no se muestra
                }
                String name = p.optString("name");
                String ip = p.optString("ip");
                boolean local = p.optBoolean("local");
                int ping = p.optInt("ping");
                sb.append("\u2022 ").append(name);
                if (local) {
                    sb.append(tr(" (t\u00FA)"));
                }
                if (st == 2) {
                    sb.append(tr(" \u2014 anfitri\u00F3n"));
                }
                if (st == 3) {
                    sb.append(tr(" \u2014 conectando\u2026"));
                }
                StringBuilder detail = new StringBuilder();
                if (ip.length() > 0 && !ip.startsWith("127.")) {
                    detail.append(ip);
                }
                if (!local && st != 3) {
                    // ping de este telefono hacia ese jugador; 0 = menos de 1 ms (o aun sin medir)
                    if (detail.length() > 0) {
                        detail.append(" \u00B7 ");
                    }
                    detail.append("ping ").append(ping > 0 ? ping + " ms" : "<1 ms");
                }
                if (detail.length() > 0) {
                    sb.append("\n    ").append(detail);
                }
                sb.append('\n');
                if (st == 3) {
                    continue;
                }
                if (!local && seen.add(name) && !first) {
                    Toast.makeText(a, name + tr(" se uni\u00F3 a la sala"), Toast.LENGTH_SHORT).show();
                } else if (local) {
                    seen.add(name);
                }
            }
            if (active <= 1) {
                sb.append(joined ? tr("Esperando datos de la sala\u2026") : tr("Esperando a que se una alguien\u2026")).append('\n');
            }
        } catch (Throwable t) {
            sb.append(tr("(sin datos de la sala)"));
        }
        return sb.toString();
    }

    /** Botones "Cerrar sala" (anfitrion) y "Salir de la sala" (invitado) de las ventanas de sala. */
    private void leaveFromDialog(boolean joined) {
        if (bothActive(activity)) {
            // with the 2 instances linked, closing/leaving the room would break the link between them
            Toast.makeText(activity, tr("No disponible con las 2 instancias activas"), Toast.LENGTH_SHORT).show();
            return;
        }
        int r = leaveWhy(joined ? "boton Salir de la sala" : "boton Cerrar sala");
        refreshLabel();
        if (r == 0) {
            selfRoom = false;
            announcing = false;
            Toast.makeText(activity, joined ? tr("Saliste de la sala") : tr("Sala cerrada"), Toast.LENGTH_SHORT).show();
        } else if (r == -2) {
            message(tr("Multijugador"), tr("Cierra el juego primero y luego ") + (joined ? tr("sal de la sala.") : tr("cierra la sala.")));
        } else {
            message(tr("Multijugador"), tr("No se pudo ") + (joined ? tr("salir de la sala") : tr("cerrar la sala")) + tr(" (c\u00F3digo ") + r + ").");
        }
    }

    private void showRoom(final String title, final String intro, final boolean joined) {
        showRoom(title, intro, joined, true);
    }

    private void showRoom(final String title, final String intro, final boolean joined, boolean offerGame) {
        AlertDialog.Builder builder = builder(activity).setTitle(title).setMessage(intro);
        final boolean game = offerGame && !activity.getClass().getName().contains("Emu");
        final AlertDialog[] self = new AlertDialog[1];
        TextView pickView = null;
        if (game) {
            // bottom row: Atras / Cerrar / Cerrar sala (or Salir de la sala); "Elegir juego" sits in the top-right corner
            withBack(builder);
            builder.setNegativeButton(tr("Cerrar"), null);
            builder.setPositiveButton(joined ? tr("Salir de la sala") : tr("Cerrar sala"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    leaveFromDialog(joined);
                }
            });
            LinearLayout head = new LinearLayout(activity);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(activity, 24), dp(activity, 20), dp(activity, 24), dp(activity, 4));
            head.addView(label(activity, title, 20, ink(activity), true), new LinearLayout.LayoutParams(0, -2, 1f));
            pickView = label(activity, tr("Elegir juego"), 15, accent(activity), true);
            pickView.setPadding(dp(activity, 12), dp(activity, 6), 0, dp(activity, 6));
            pickView.setEnabled(false);
            pickView.setAlpha(0.4f);
            pickView.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (self[0] != null) {
                        self[0].dismiss();
                    }
                    openGameList();
                }
            });
            head.addView(pickView);
            builder.setCustomTitle(head);
        } else {
            builder.setPositiveButton("OK", null);
            withBack(builder);
        }
        final AlertDialog dialog = builder.create();
        self[0] = dialog;
        final Handler handler = new Handler(Looper.getMainLooper());
        final HashSet<String> seen = new HashSet<String>();
        final boolean[] first = { true };
        styled(dialog);
        final TextView pick = pickView;
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!dialog.isShowing()) {
                    return;
                }
                try {
                    dialog.setMessage(intro + "\n\n" + playersText(joined, seen, activity, first[0]));
                } catch (Throwable ignored) {
                }
                if (pick != null) {
                    boolean ready = playerCount() >= 2;
                    pick.setEnabled(ready);
                    pick.setAlpha(ready ? 1f : 0.4f);
                }
                try {
                    Button leaveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                    if (leaveBtn != null && game) {
                        boolean linked = bothActive(activity);
                        leaveBtn.setEnabled(!linked);
                        leaveBtn.setAlpha(linked ? 0.4f : 1f);
                    }
                } catch (Throwable ignored) {
                }
                first[0] = false;
                handler.postDelayed(this, 1000L);
            }
        });
    }

    // ---- automatic discovery (UDP broadcast on the local network) ----

    private static volatile int announceRound;
    private static final String PROBE = "DSMPQ";

    /** Build number of this app (comes from the core). Both players must have the same one to play together. */
    private static String appBuild() {
        try {
            return String.valueOf(nativeAppBuild());
        } catch (Throwable t) {
            return "0";
        }
    }

    private static void dlog(String text) {
        try {
            nativeNote("discovery: " + text);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Host: announces the room every second and answers anyone who asks for it. Keeps the Wi-Fi awake
     * while the room is open and restarts itself if its socket fails; every start/stop/error is logged.
     */
    private static void startAnnouncer(final Context ctx, final String name, final String ip) {
        announcing = true;
        final int round = ++announceRound;
        final Context app = ctx != null ? ctx.getApplicationContext() : null;
        Thread t = new Thread(new Runnable() {
            @SuppressWarnings("deprecation")
            public void run() {
                WifiManager.WifiLock wifiLock = null;
                WifiManager.MulticastLock multicast = null;
                try {
                    WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "drastic-room");
                    wifiLock.setReferenceCounted(false);
                    wifiLock.acquire();
                    multicast = wm.createMulticastLock("drastic-room-host");
                    multicast.setReferenceCounted(false);
                    multicast.acquire();
                } catch (Throwable err) {
                    dlog("announcer: could not hold the Wi-Fi awake: " + err);
                }
                dlog("announcer start round=" + round + " ip=" + ip + " name=" + name);
                int errors = 0;
                long sent = 0;
                while (announcing && round == announceRound && nativeEnabled()) {
                    DatagramSocket socket = null;
                    try {
                        socket = discoverySocket();
                        byte[] data = null;
                        byte[] in = new byte[512];
                        long next = 0;
                        while (announcing && round == announceRound && nativeEnabled()) {
                            if (System.currentTimeMillis() >= next) {
                                next = System.currentTimeMillis() + 1000L;
                                String cur = LOOPBACK.equals(ip) ? nativeLocalAddress() : ip;
                                data = cur == null || cur.length() == 0 ? null
                                        : ("DSMP1|" + name + "|" + cur + "|" + appBuild()).getBytes("UTF-8");
                                if (data != null) {
                                    for (InetAddress target : broadcastTargets()) {
                                        send(socket, data, target);
                                    }
                                    sent++;
                                }
                            }
                            DatagramPacket p = new DatagramPacket(in, in.length);
                            try {
                                socket.receive(p);
                            } catch (SocketTimeoutException e) {
                                continue;
                            }
                            if (data != null && PROBE.equals(new String(in, 0, p.getLength(), "UTF-8"))) {
                                send(socket, data, p.getAddress());
                            }
                        }
                    } catch (Throwable err) {
                        errors++;
                        if (errors <= 5) {
                            dlog("announcer error #" + errors + ": " + err + " (restarting)");
                        }
                        try {
                            Thread.sleep(1000L);
                        } catch (InterruptedException ignored) {
                        }
                    } finally {
                        if (socket != null) {
                            socket.close();
                        }
                    }
                }
                dlog("announcer end round=" + round + " announces=" + sent + " errors=" + errors
                        + " announcing=" + announcing + " enabled=" + nativeEnabled());
                try {
                    if (wifiLock != null && wifiLock.isHeld()) {
                        wifiLock.release();
                    }
                    if (multicast != null && multicast.isHeld()) {
                        multicast.release();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "DraSticRoomAnnouncer");
        t.setDaemon(true);
        t.start();
    }

    private static DatagramSocket discoverySocket() throws java.io.IOException {
        DatagramSocket socket = new DatagramSocket(null);
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(DISCOVERY_PORT));
        socket.setBroadcast(true);
        socket.setSoTimeout(300);
        return socket;
    }

    private static void send(DatagramSocket socket, byte[] data, InetAddress target) {
        try {
            socket.send(new DatagramPacket(data, data.length, target, DISCOVERY_PORT));
        } catch (Throwable ignored) {
        }
    }

    private static ArrayList<InetAddress> broadcastTargets() {
        ArrayList<InetAddress> list = new ArrayList<InetAddress>();
        try {
            list.add(InetAddress.getByName("255.255.255.255"));
        } catch (Throwable ignored) {
        }
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface ni = nets.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null && !list.contains(b)) {
                        list.add(b);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static boolean looksLikeIp(String s) {
        return s != null && s.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    // ---- room finder: runs while the app is on screen and not in a room ----

    private static final Map<String, String> found = new LinkedHashMap<String, String>();
    private static final Map<String, Long> foundAt = new java.util.HashMap<String, Long>();
    private static final Map<String, Long> notified = new java.util.HashMap<String, Long>();
    private static volatile boolean finding;
    private static volatile boolean sweep;
    private static volatile boolean scanning;

    /** Every address of this phone's own network (from its real prefix length), never more than a /22. */
    private static ArrayList<String> sweepTargets(String own) {
        ArrayList<String> out = new ArrayList<String>();
        if (!looksLikeIp(own)) {
            return out;
        }
        int prefix = 24;
        try {
            InetAddress me = InetAddress.getByName(own);
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                for (InterfaceAddress ia : nets.nextElement().getInterfaceAddresses()) {
                    if (me.equals(ia.getAddress())) {
                        prefix = ia.getNetworkPrefixLength();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (prefix < 22 || prefix > 30) {
            prefix = 24; // unknown or huge network: only the /24 around this phone
        }
        try {
            String[] b = own.split("\\.");
            long ip = (Long.parseLong(b[0]) << 24) | (Long.parseLong(b[1]) << 16)
                    | (Long.parseLong(b[2]) << 8) | Long.parseLong(b[3]);
            long mask = (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
            long net = ip & mask;
            long last = net | (~mask & 0xFFFFFFFFL);
            for (long x = net + 1; x < last; x++) {
                if (x != ip) {
                    out.add(((x >> 24) & 255) + "." + ((x >> 16) & 255) + "." + ((x >> 8) & 255) + "." + (x & 255));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void startFinder(final Context app) {
        if (finding) {
            return;
        }
        finding = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                DatagramSocket socket = null;
                WifiManager.MulticastLock lock = null;
                int heard = 0;
                dlog("finder start");
                try {
                    WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                    lock = wm.createMulticastLock("drastic-multiplayer");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                    socket = discoverySocket();
                    byte[] probe = PROBE.getBytes("UTF-8");
                    byte[] buf = new byte[512];
                    long next = 0;
                    while (current != null && !nativeEnabled()) {
                        if (sweep || System.currentTimeMillis() >= next) {
                            next = System.currentTimeMillis() + (scanning ? 1000L : 4000L);
                            for (InetAddress target : broadcastTargets()) {
                                send(socket, probe, target);
                            }
                        }
                        if (sweep) {
                            sweep = false;
                            // ask every address one by one, for networks that drop broadcasts
                            ArrayList<String> all = sweepTargets(nativeLocalAddress());
                            dlog("finder sweep of " + all.size() + " addresses from " + nativeLocalAddress());
                            int n = 0;
                            for (String target : all) {
                                send(socket, probe, InetAddress.getByName(target));
                                if (++n % 64 == 0) {
                                    Thread.sleep(2L);
                                }
                            }
                        }
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        try {
                            socket.receive(p);
                        } catch (SocketTimeoutException e) {
                            continue;
                        }
                        String[] parts = new String(buf, 0, p.getLength(), "UTF-8").split("\\|");
                        // the sender address is the one that is really reachable from here
                        String ip = p.getAddress().getHostAddress();
                        // solo salas de la misma version de la app (las de otra version no aparecen)
                        if (parts.length >= 4 && "DSMP1".equals(parts[0]) && appBuild().equals(parts[3].trim())
                                && (isSecond() || !ip.equals(nativeLocalAddress()))) {
                            synchronized (found) {
                                if (!found.containsKey(ip)) {
                                    dlog("finder heard room " + parts[1] + " at " + ip);
                                }
                                found.put(ip, parts[1]);
                                foundAt.put(ip, System.currentTimeMillis());
                            }
                            heard++;
                        }
                    }
                } catch (Throwable err) {
                    dlog("finder error: " + err);
                } finally {
                    if (socket != null) {
                        socket.close();
                    }
                    if (lock != null && lock.isHeld()) {
                        lock.release();
                    }
                    dlog("finder end heard=" + heard + " current=" + (current != null) + " enabled=" + nativeEnabled());
                    finding = false;
                }
            }
        }, "DraSticRoomFinder");
        t.setDaemon(true);
        t.start();
    }

    /** Rooms heard from in the last 8 seconds. */
    private static Map<String, String> liveRooms() {
        Map<String, String> rooms = new LinkedHashMap<String, String>();
        synchronized (found) {
            for (Map.Entry<String, String> e : found.entrySet()) {
                if (System.currentTimeMillis() - foundAt.get(e.getKey()) < 8000L) {
                    rooms.put(e.getKey(), e.getValue());
                }
            }
        }
        return rooms;
    }

    private static boolean roomNoticeHidden(Context c) {
        try {
            return c.getSharedPreferences("multiplayer", Context.MODE_PRIVATE).getBoolean("hide_room_notice", false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setRoomNoticeHidden(Context c, boolean hidden) {
        try {
            c.getSharedPreferences("multiplayer", Context.MODE_PRIVATE).edit().putBoolean("hide_room_notice", hidden).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Tells the player, on any screen, that somebody created a room. */
    private static void announceNewRooms(final Activity a) {
        try {
            if (a.isFinishing() || nativeEnabled() || roomNoticeHidden(a)) {
                return;
            }
            startFinder(a.getApplicationContext());
            if (scanning) {
                return;
            }
            long now = System.currentTimeMillis();
            for (final Map.Entry<String, String> room : liveRooms().entrySet()) {
                Long last = notified.put(room.getKey(), now);
                if (last != null && now - last < 30000L) {
                    continue;
                }
                if (a.getClass().getName().contains("Emu")) {
                    Toast.makeText(a, room.getValue() + tr(" cre\u00F3 una sala. Cierra el juego para unirte."),
                            Toast.LENGTH_LONG).show();
                } else {
                    LinearLayout noticeBox = new LinearLayout(a);
                    noticeBox.setOrientation(LinearLayout.VERTICAL);
                    noticeBox.setPadding(dp(a, 24), dp(a, 8), dp(a, 24), 0);
                    noticeBox.addView(label(a, tr("Est\u00E1 en tu misma red."), 16, ink(a), false));
                    final CheckBox never = new CheckBox(a);
                    never.setText(tr("No volver a mostrar este aviso"));
                    never.setTextColor(muted(a));
                    LinearLayout.LayoutParams neverLp = new LinearLayout.LayoutParams(-1, -2);
                    neverLp.topMargin = dp(a, 16);
                    noticeBox.addView(never, neverLp);
                    AlertDialog notice = builder(a).setTitle(room.getValue() + tr(" cre\u00F3 una sala"))
                            .setView(noticeBox)
                            .setPositiveButton(tr("Unirme"), new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int which) {
                                    new Multiplayer(a).joinRoom(room.getKey());
                                }
                            })
                            .setNegativeButton(tr("Ahora no"), null).create();
                    notice.setOnDismissListener(new DialogInterface.OnDismissListener() {
                        public void onDismiss(DialogInterface d) {
                            if (never.isChecked()) {
                                setRoomNoticeHidden(a, true);
                            }
                        }
                    });
                    styled(notice);
                }
                return;
            }
        } catch (Throwable ignored) {
        }
    }

    private void scan() {
        if (nativeEnabled()) {
            message(tr("Multijugador"), tr("Ya est\u00E1s en una sala. Sal de ella para buscar otra."));
            return;
        }
        scanning = true;
        sweep = true;
        startFinder(activity.getApplicationContext());
        AlertDialog.Builder searching = builder(activity);
        if (backTo != null) {
            searching.setNeutralButton(tr("Atr\u00E1s"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    scanning = false;
                    goBack();
                }
            });
        }
        final AlertDialog dialog = styled(searching
                .setTitle(tr("Multijugador"))
                .setMessage(tr("Buscando salas en tu red\u2026\n\n") + tr(ANCLAJE_TIP))
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    public void onCancel(DialogInterface d) {
                        scanning = false;
                        goBack();
                    }
                })
                .setNegativeButton(tr("Cancelar"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        scanning = false;
                    }
                }).create());
        final long end = System.currentTimeMillis() + SCAN_MILLIS;
        final boolean[] resweep = new boolean[1];
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!scanning) {
                    return;
                }
                Map<String, String> rooms = liveRooms();
                if (rooms.isEmpty() && System.currentTimeMillis() < end) {
                    if (!resweep[0] && System.currentTimeMillis() > end - SCAN_MILLIS / 2) {
                        resweep[0] = true; // nobody answered the first half: ask every address once more
                        sweep = true;
                    }
                    startFinder(activity.getApplicationContext());
                    ui.postDelayed(this, 500L);
                    return;
                }
                scanning = false;
                try {
                    dialog.dismiss();
                    showRooms(rooms);
                } catch (Throwable ignored) {
                }
            }
        }, 1500L);
    }

    private void showRooms(Map<String, String> rooms) {
        if (rooms.isEmpty()) {
            styled(withBack(builder(activity))
                    .setTitle(tr("Multijugador"))
                    .setMessage(tr("No se encontraron salas. Revisa que el otro jugador ya haya creado la sala y que los dos est\u00E9n en la misma red.\n\n") + tr(ANCLAJE_TIP))
                    .setPositiveButton(tr("Escribir IP"), new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            join();
                        }
                    })
                    .setNegativeButton(tr("Cerrar"), null)
                    .create());
            return;
        }
        if (rooms.size() == 1) {
            joinRoom(rooms.keySet().iterator().next());
            return;
        }
        final ArrayList<String> ips = new ArrayList<String>(rooms.keySet());
        String[] labels = new String[ips.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = rooms.get(ips.get(i)) + "  (" + ips.get(i) + ")";
        }
        styled(withBack(builder(activity))
                .setTitle(tr("Elige una sala"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        joinRoom(ips.get(which));
                    }
                })
                .setNegativeButton(tr("Cancelar"), null)
                .create());
    }

    private void stop() {
        int r = leaveWhy("L3087");
        refreshLabel();
        if (r == 0) {
            selfRoom = false;
            announcing = false;
            message(tr("Multijugador"), tr("Multijugador detenido."));
        } else if (r == -2) {
            message(tr("Multijugador"), tr("Cierra el juego primero y luego det\u00E9n el multijugador."));
        } else {
            message(tr("Multijugador"), tr("No se pudo detener (c\u00F3digo ") + r + ").");
        }
    }

    /** Host: lets everybody in this local room use cheats (everyone has to agree). Never applies to WFC. */
    private void toggleRoomCheats() {
        if (!hostCheatsOn) {
            styled(builder(activity).setTitle(tr("Permitir trucos en la sala"))
                    .setMessage(tr("Todos los jugadores de la sala podr\u00E1n usar trucos, y se avisa a los invitados.\n\n"
                            + "Ponte de acuerdo con ellos antes. En juegos que intercambian datos en casi cada "
                            + "fotograma, como Mario Kart DS, los trucos pueden desincronizar o cerrar la partida.\n\n"
                            + "Los estados guardados siguen bloqueados y esto no vale para WFC online."))
                    .setPositiveButton(tr("Permitir"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            hostCheatsOn = true;
                            updateCheatsAllowed();
                            Toast.makeText(activity, tr("Trucos permitidos en la sala"), Toast.LENGTH_LONG).show();
                        }
                    }).setNegativeButton(tr("Cancelar"), null).create());
        } else {
            hostCheatsOn = false;
            updateCheatsAllowed();
            Toast.makeText(activity, tr("Trucos bloqueados en la sala"), Toast.LENGTH_LONG).show();
        }
    }

    private void status() {
        String ip = nativeLocalAddress();
        String head = tr("Multijugador: ") + (nativeEnabled() ? "activo" : "inactivo")
                + tr("\nTu nombre: ") + playerName()
                + "\n" + tr("Versi\u00F3n de la app: ") + appBuild()
                + tr("\nTu IP: ") + (ip == null || ip.length() == 0 ? tr("(sin red)") : ip)
                + (bothActive(activity) ? "" : tr("\n\nIMPORTANTE: todos los jugadores deben tener la misma ROM."));
        showRoom(tr("Estado"), head, false, false);
    }

    private void failed(int code) {
        if (code == -5) {
            versionMismatch();
            return;
        }
        String why;
        String diag = nativeDiagnostic();
        if (code == -2) {
            why = tr("Hay un juego abierto. \u00C1brelo despu\u00E9s de crear o unirte a la sala.");
        } else if (code == -10) {
            why = tr("No se encontr\u00F3 una red Wi-Fi v\u00E1lida o la direcci\u00F3n IP es incorrecta.");
        } else if (diag != null && diag.contains("guest_wait_connect")) {
            why = tr("El anfitri\u00F3n no respondi\u00F3.\n\n\u2022 Comprueba que la sala siga abierta en el otro tel\u00E9fono."
                    + "\n\u2022 Usa la IP del anfitri\u00F3n, no la de este tel\u00E9fono."
                    + "\n\u2022 Ambos deben estar en la misma Wi-Fi, sin VPN ni datos m\u00F3viles."
                    + "\n\u2022 Si el router tiene \"aislamiento de clientes\", desact\u00EDvalo.");
        } else {
            why = tr("No se pudo abrir la sala. Revisa que ambos dispositivos est\u00E9n en la misma red.");
        }
        message(tr("Multijugador"), why + tr("\n\nDetalles t\u00E9cnicos (c\u00F3digo ") + code + "):\n" + diag);
    }

    /** Number of players currently in the room (0 when there is no room). */
    private static int playerCount() {
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            if (ps == null) {
                return 0;
            }
            // solo cuentan los que de verdad estan en la sala: 1 = invitado, 2 = anfitrion.
            // 3 = conectando y 4 = desconectado no son jugadores (antes quedaban como "fantasmas")
            int n = 0;
            for (int i = 0; i < ps.length(); i++) {
                int st = ps.getJSONObject(i).optInt("status");
                if (st == 1 || st == 2) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 1 = host, 2 = guest, 0 = no room. */
    private static int roomMode() {
        try {
            return nativeEnabled() ? new JSONObject(nativeSnapshot()).optInt("mode") : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Guest: ping to the host. Host: the slowest guest. */
    private static int roomPing(boolean host) {
        int worst = 0;
        int hostPing = 0;
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (p.optBoolean("local")) {
                    continue; // el propio jugador no tiene ping medido
                }
                int v = p.optInt("ping");
                if (!host && p.optInt("status") == 2) {
                    hostPing = v; // el invitado solo mide el ping hacia el anfitri\u00F3n
                } else {
                    worst = Math.max(worst, v);
                }
            }
        } catch (Throwable ignored) {
        }
        return host ? worst : (hostPing > 0 ? hostPing : worst);
    }

    private static void leaveRoom() {
        leaveWhy("L3164");
        announcing = false;
        refreshLabel();
    }

    /** Host: close the room. Guest: leave it. Works with a game running. */
    private static void closeRoom(final Activity a, final Runnable closed) {
        if (bothActive(a)) {
            Toast.makeText(a, tr("No disponible con las 2 instancias activas"), Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean host = roomMode() == MODE_HOST;
        final String action = host ? tr("Cerrar sala") : tr("Salir de la sala");
        styled(builder(a).setTitle(action)
                .setMessage(host ? tr("Se desconectar\u00E1 a todos los jugadores.")
                        : tr("Dejar\u00E1s de jugar con los dem\u00E1s."))
                .setPositiveButton(action, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        leaveRoom();
                        closed.run();
                    }
                })
                .setNegativeButton(tr("Cancelar"), null).create());
    }

    /** Host only: pick a connected player and remove them. */
    private static void kickMenu(final Activity a) {
        final ArrayList<String> names = new ArrayList<String>();
        final ArrayList<Integer> ids = new ArrayList<Integer>();
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (!p.optBoolean("local")) {
                    names.add(p.optString("name"));
                    ids.add(p.optInt("id"));
                }
            }
        } catch (Throwable ignored) {
        }
        styled(builder(a).setTitle(tr("Toca a quien quieras expulsar"))
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, final int which) {
                        styled(builder(a).setTitle(tr("\u00BFExpulsar a ") + names.get(which) + "?")
                                .setPositiveButton(tr("Expulsar"), new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d2, int w) {
                                        boolean ok = nativeKick(ids.get(which)) == 0;
                                        Toast.makeText(a, ok ? names.get(which) + tr(" fue expulsado")
                                                : tr("No se pudo expulsar"), Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setNegativeButton(tr("Cancelar"), null).create());
                    }
                })
                .setNegativeButton(tr("Cancelar"), null).create());
    }

    private static WifiManager.WifiLock wifiLock;

    /** Keeps Wi-Fi out of power saving during a room, and leaves a room whose host is gone. */
    private static int rejectedSeen = 0;

    private static WifiManager.WifiLock irWifi;
    private static WifiManager.MulticastLock irMulticast;

    /**
     * While the game uses the infrared (the core rewrites ir_diag_N.txt every second), keep Wi-Fi awake:
     * power saving delays packets and many phones drop the broadcast that finds the other phone.
     */
    private static final int IR_NAME_PORT = 47613;
    private static volatile String irPeerName, irPeerAddress;
    private static volatile long irPeerTime;
    private static volatile boolean irHello;
    private static Thread irNames;
    private static volatile String irAskAddress;   /* jugador al que hay que avisar que lo elegimos */
    private static volatile long irAskId;
    private static volatile int irAskLeft;         /* envios que faltan: UDP puede perder alguno */

    private static volatile String irReplyAddress, irReplyText; /* respuesta (acepto o rechazo) por enviar */
    private static volatile int irReplyLeft;
    private static volatile String irByeAddress, irByeText; /* aviso "ya no estamos conectados" por enviar */
    private static volatile int irByeLeft;
    private static int irGone;                              /* revisiones seguidas sin el companero en la sala */
    private static java.lang.ref.WeakReference<Activity> irActivity;
    private static AlertDialog irDialog;
    private static String irAskingIp;                       /* quien espera nuestra respuesta en pantalla */

    private static void irReply(String ip, boolean yes, long id) {
        irReplyText = (yes ? "DSIRY|" : "DSIRN|") + id;
        irReplyAddress = ip;
        irReplyLeft = 5;
    }

    /** Ventana de infrarrojo sobre la pantalla actual; si no hay pantalla, un aviso corto. */
    private static boolean irWindow(Context app, String text, String yes, DialogInterface.OnClickListener onYes,
            String no, DialogInterface.OnClickListener onNo) {
        irAskingIp = null;
        Activity a = irActivity == null ? null : irActivity.get();
        try {
            if (a != null && !a.isFinishing()) {
                if (irDialog != null && irDialog.isShowing()) {
                    irDialog.dismiss();
                }
                AlertDialog.Builder b = builder(a).setTitle(tr("Infrarrojo con otro teléfono")).setMessage(text)
                        .setPositiveButton(yes, onYes);
                if (no != null) {
                    b.setNegativeButton(no, onNo).setCancelable(false);
                }
                irDialog = styled(b.create());
                return true;
            }
        } catch (Throwable ignored) {
        }
        Toast.makeText(app, text, Toast.LENGTH_LONG).show();
        return false;
    }

    /** IP del jugador elegido (files/ir_peer.txt), o null. */
    private static String irChosen(Context c) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(new File(c.getFilesDir(), "ir_peer.txt")));
            String ip = r.readLine();
            r.close();
            return ip == null || ip.trim().length() == 0 ? null : ip.trim();
        } catch (IOException e) {
            return null;
        }
    }

    /** files/ir_link.txt: IP con la que los dos aceptaron conectar. */
    private static void irLink(Context c, String ip) {
        try {
            FileWriter w = new FileWriter(new File(c.getFilesDir(), "ir_link.txt"));
            w.write(ip);
            w.close();
        } catch (IOException ignored) {
        }
    }

    private static boolean irLinked(Context c, String ip) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(new File(c.getFilesDir(), "ir_link.txt")));
            String saved = r.readLine();
            r.close();
            return ip.equals(saved);
        } catch (IOException e) {
            return false;
        }
    }

    private static void irForget(Context c) {
        new File(c.getFilesDir(), "ir_link.txt").delete();
        new File(c.getFilesDir(), "ir_peer.txt").delete();
        irPeerName = null;
        irPeerAddress = null;
        irAskAddress = null;
    }

    private static void irBye(String ip) {
        irByeText = "DSIRX|" + System.currentTimeMillis();
        irByeAddress = ip;
        irByeLeft = 5;
    }

    /** Antes de elegir a otra persona: avisar a la anterior. */
    private static void irSwitch(Context c, String next) {
        String old = irChosen(c);
        if (old != null && !old.equals(next)) {
            irBye(old);
        }
    }

    /** Si el companero salio de la sala o cerro la app, deja de figurar como conectado. */
    private static void irCheckPartner(Context app) {
        String ip = irChosen(app);
        boolean present = false;
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            if (ip == null || ps == null) {
                irGone = 0;
                return;
            }
            for (int i = 0; i < ps.length(); i++) {
                present |= ip.equals(ps.getJSONObject(i).optString("ip"));
            }
        } catch (Throwable e) {
            return;
        }
        irGone = present ? 0 : irGone + 1;
        if (irGone >= 5) { // una lista incompleta suelta no corta nada
            irGone = 0;
            irForget(app);
            Toast.makeText(app, tr("La otra persona ya no está en la sala. Infrarrojo desconectado."),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Una solicitud sin respuesta caduca: se quita la eleccion y se cierra la ventana del otro. */
    private static void irExpire(Context app) {
        String ip = irAskAddress;
        if (ip == null || System.currentTimeMillis() - irAskId < 30000L) {
            return;
        }
        irAskAddress = null;
        if (irLinked(app, ip) || !ip.equals(irChosen(app))) {
            return; // ya estaban conectados, o ya no es el elegido
        }
        irForget(app);
        irBye(ip);
        Toast.makeText(app, tr("No hubo respuesta a la solicitud de infrarrojo."), Toast.LENGTH_LONG).show();
    }

    /** Corta la conexion y avisa a la otra persona. */
    private static void irDisconnect(Context app) {
        String ip = irChosen(app);
        irForget(app);
        if (ip != null) {
            irBye(ip);
        }
        Toast.makeText(app, tr("Infrarrojo desconectado."), Toast.LENGTH_SHORT).show();
    }

    /** La otra persona se desconecto. */
    private static void irClosed(Context app, String ip) {
        if (ip.equals(irAskingIp) && irDialog != null && irDialog.isShowing()) {
            irDialog.dismiss(); // cancelo antes de que contestaramos
            String who = irNickname(ip);
            irWindow(app, (who != null ? who : ip) + tr(" canceló la solicitud de infrarrojo."), "OK", null, null, null);
            return;
        }
        if (!ip.equals(irChosen(app))) {
            return;
        }
        String nick = irNickname(ip);
        irForget(app);
        irWindow(app, (nick != null ? nick : ip) + tr(" se desconectó del infrarrojo."), "OK", null, null, null);
    }

    /** Muestra en este telefono quien esta conectado con quien. */
    private static void irShowLink(Context app, String other) {
        String own = null;
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (p.optBoolean("local")) {
                    own = p.optString("name");
                }
            }
        } catch (Throwable ignored) {
        }
        if (own == null || own.length() == 0) {
            own = irDeviceName(app);
        }
        irWindow(app, tr("Conectados por infrarrojo:") + "\n\n" + own + "  \u2194  " + other + "\n\n"
                + tr("Desconectar no termina un combate o intercambio ya iniciado."), "OK", null,
                tr("Desconectar"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        irDisconnect(app);
                    }
                });
    }

    private static void irAccept(Context app, String ip, String nick, long id) {
        irSwitch(app, ip);
        try {
            FileWriter w = new FileWriter(new File(app.getFilesDir(), "ir_peer.txt"));
            w.write(ip);
            w.close();
        } catch (IOException e) {
            Toast.makeText(app, tr("No se pudo guardar."), Toast.LENGTH_LONG).show();
            return;
        }
        irPeerName = null;
        irPeerAddress = null;
        irLink(app, ip);
        irReply(ip, true, id);
        irShowLink(app, nick);
    }

    /** Otro jugador nos eligio: pedir confirmacion (si ya lo habiamos elegido, se acepta solo). */
    private static void irRequest(final Context app, final String ip, final long id) {
        final String nick = irNickname(ip); // solo jugadores de la sala
        if (nick == null) {
            return;
        }
        String chosen = null;
        try {
            BufferedReader r = new BufferedReader(new FileReader(new File(app.getFilesDir(), "ir_peer.txt")));
            chosen = r.readLine();
            r.close();
        } catch (IOException ignored) {
        }
        if (ip.equals(chosen)) {
            irLink(app, ip);
            irReply(ip, true, id);
            irShowLink(app, nick);
            return;
        }
        irWindow(app, nick + tr(" quiere conectarse contigo por infrarrojo"),
                tr("Aceptar"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        irAccept(app, ip, nick, id);
                    }
                }, tr("Rechazar"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        irReply(ip, false, id);
                    }
                });
        irAskingIp = ip; // irWindow la borra cada vez que abre otra ventana
    }

    /** Respuesta a nuestra solicitud. */
    private static void irAnswer(Context app, String ip, boolean yes) {
        String nick = irNickname(ip);
        if (nick == null) {
            return;
        }
        if (yes) {
            irLink(app, ip);
            irShowLink(app, nick);
            return;
        }
        File file = new File(app.getFilesDir(), "ir_peer.txt");
        try {
            BufferedReader r = new BufferedReader(new FileReader(file));
            String chosen = r.readLine();
            r.close();
            if (ip.equals(chosen)) {
                file.delete();
            }
        } catch (IOException ignored) {
        }
        irWindow(app, nick + tr(" rechazó la conexión por infrarrojo."), "OK", null, null, null);
    }

    /** Apodo del jugador de la sala con esa IP, o null. */
    private static String irNickname(String ip) {
        try {
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (!p.optBoolean("local") && p.optString("ip").equals(ip)) {
                    String name = p.optString("name");
                    return name.length() > 0 ? name : null;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String irDeviceName(Context c) {
        String name = null;
        try {
            name = android.provider.Settings.Global.getString(c.getContentResolver(), "device_name");
        } catch (Throwable ignored) {
        }
        return name != null && name.trim().length() > 0 ? name.trim() : Build.MANUFACTURER + " " + Build.MODEL;
    }

    /** Address of the phone the core is exchanging infrared with ("con=" in ir_diag_1.txt), or null. */
    private static String irCorePeer(File dir) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(new File(dir, "ir_diag_1.txt")));
            String line = r.readLine();
            r.close();
            int i = line == null ? -1 : line.indexOf(" con=");
            String ip = i < 0 ? "-" : line.substring(i + 5).trim();
            return "-".equals(ip) || ip.length() == 0 ? null : ip;
        } catch (IOException e) {
            return null;
        }
    }

    /** In a room: tells the chosen player, and while the infrared is in use both phones confirm the link. */
    private static void irExchangeNames(Activity a) {
        if (irNames != null && irNames.isAlive()) {
            return;
        }
        final Context app = a.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        irNames = new Thread(new Runnable() {
            public void run() {
                java.net.DatagramSocket socket = null;
                try {
                    socket = new java.net.DatagramSocket(IR_NAME_PORT);
                    socket.setSoTimeout(1000);
                    byte[] own = ("DSIR|" + irDeviceName(app)).getBytes("UTF-8");
                    byte[] in = new byte[200];
                    long sent = 0;
                    long asked = 0;
                    long seen = 0;
                    String closedSeen = null;
                    while (irHello) {
                        long now = System.currentTimeMillis();
                        File diag = new File(app.getFilesDir(), "ir_diag_1.txt");
                        String core = now - diag.lastModified() < 5000L ? irCorePeer(app.getFilesDir()) : null;
                        if (core != null && now - sent >= 1000L) {
                            sent = now;
                            socket.send(new java.net.DatagramPacket(own, own.length, InetAddress.getByName(core), IR_NAME_PORT));
                        }
                        String ask = irAskAddress;
                        if (ask != null && irAskLeft > 0 && now - asked >= 500L) {
                            asked = now;
                            irAskLeft--;
                            byte[] out = ("DSIRQ|" + irAskId).getBytes("UTF-8");
                            try {
                                socket.send(new java.net.DatagramPacket(out, out.length, InetAddress.getByName(ask),
                                        IR_NAME_PORT));
                            } catch (IOException ignored) {
                            }
                        }
                        String reply = irReplyAddress;
                        if (reply != null && irReplyLeft > 0) {
                            irReplyLeft--;
                            byte[] out = irReplyText.getBytes("UTF-8");
                            try {
                                socket.send(new java.net.DatagramPacket(out, out.length, InetAddress.getByName(reply),
                                        IR_NAME_PORT));
                            } catch (IOException ignored) {
                            }
                        }
                        String bye = irByeAddress;
                        if (bye != null && irByeLeft > 0) {
                            irByeLeft--;
                            byte[] out = irByeText.getBytes("UTF-8");
                            try {
                                socket.send(new java.net.DatagramPacket(out, out.length, InetAddress.getByName(bye),
                                        IR_NAME_PORT));
                            } catch (IOException ignored) {
                            }
                        }
                        java.net.DatagramPacket p = new java.net.DatagramPacket(in, in.length);
                        try {
                            socket.receive(p);
                        } catch (java.net.SocketTimeoutException e) {
                            continue;
                        }
                        String text = new String(in, 0, p.getLength(), "UTF-8");
                        if (text.startsWith("DSIRQ|")) {
                            long id;
                            try {
                                id = Long.parseLong(text.substring(6));
                            } catch (NumberFormatException e) {
                                continue;
                            }
                            if (id == seen) {
                                continue; // repeticion del mismo aviso
                            }
                            seen = id;
                            final String asker = p.getAddress().getHostAddress();
                            final long askId = id;
                            main.post(new Runnable() {
                                public void run() {
                                    irRequest(app, asker, askId);
                                }
                            });
                            continue;
                        }
                        if (text.startsWith("DSIRY|") || text.startsWith("DSIRN|")) {
                            final String from = p.getAddress().getHostAddress();
                            if (from.equals(irAskAddress) && text.substring(6).equals(String.valueOf(irAskId))) {
                                irAskAddress = null; // las repeticiones ya no cuentan
                                final boolean yes = text.startsWith("DSIRY|");
                                main.post(new Runnable() {
                                    public void run() {
                                        irAnswer(app, from, yes);
                                    }
                                });
                            } else if (text.startsWith("DSIRY|") && !from.equals(irChosen(app))) {
                                irBye(from); // acepto tarde: ya no lo tenemos elegido
                            }
                            continue;
                        }
                        if (text.startsWith("DSIRX|")) {
                            if (!text.equals(closedSeen)) { // las repeticiones no cuentan
                                closedSeen = text;
                                final String from = p.getAddress().getHostAddress();
                                main.post(new Runnable() {
                                    public void run() {
                                        irClosed(app, from);
                                    }
                                });
                            }
                            continue;
                        }
                        if (!text.startsWith("DSIR|")) {
                            continue;
                        }
                        String name = text.substring(5).replaceAll("\\p{Cntrl}", "");
                        final String device = name.length() > 40 ? name.substring(0, 40) : name;
                        String from = p.getAddress().getHostAddress();
                        if (!from.equals(irChosen(app)) || !irLinked(app, from)) {
                            continue;
                        }
                        boolean fresh = !from.equals(irPeerAddress) || System.currentTimeMillis() - irPeerTime > 60000L;
                        irPeerName = device;
                        irPeerAddress = from;
                        irPeerTime = System.currentTimeMillis();
                        if (fresh) {
                            main.post(new Runnable() {
                                public void run() {
                                    String nick = irNickname(irPeerAddress);
                                    Toast.makeText(app, tr("Conectado por infrarrojo con: ") + (nick != null ? nick : device),
                                            Toast.LENGTH_LONG).show();
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (socket != null) {
                        socket.close();
                    }
                }
            }
        }, "ir-names");
        irNames.setDaemon(true);
        irNames.start();
    }

    private String irConnectedText() {
        String ip = irChosen(activity);
        if (ip == null) {
            return tr("Todavía no se ha conectado ningún teléfono.");
        }
        String nick = irNickname(ip);
        return tr(irLinked(activity, ip) ? "Conectado por infrarrojo con: " : "Esperando respuesta de: ")
                + (nick != null ? nick : ip);
    }

    private static boolean irAsked;

    private static void watchInfrared(Activity a) {
        irActivity = new java.lang.ref.WeakReference<Activity>(a);
        try {
            long last = 0;
            for (int i = 1; i <= 2; i++) {
                last = Math.max(last, new File(a.getFilesDir(), "ir_diag_" + i + ".txt").lastModified());
            }
            boolean on = System.currentTimeMillis() - last < 15000L;
            irHello = !isSecond() && (on || nativeEnabled()); // en sala se escucha aunque no haya juego
            if (irHello) {
                irExchangeNames(a);
            }
            if (!isSecond()) {
                irExpire(a.getApplicationContext());
            }
            if (!isSecond() && nativeEnabled()) {
                irCheckPartner(a.getApplicationContext());
            }
            if (on && !isSecond()) {
                boolean missing = nativeEnabled() && !bothActive(a) && !new File(a.getFilesDir(), "ir_peer.txt").exists();
                if (missing && !irAsked) {
                    Toast.makeText(a, tr("Para usar el infrarrojo, elige al jugador en Multijugador > Local."),
                            Toast.LENGTH_LONG).show();
                }
                irAsked = missing;
            } else {
                irAsked = false;
            }
            if (irWifi == null) {
                WifiManager wm = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                irWifi = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? 4 : 3, "drastic-ir");
                irWifi.setReferenceCounted(false);
                irMulticast = wm.createMulticastLock("drastic-ir");
                irMulticast.setReferenceCounted(false);
            }
            if (on && !irWifi.isHeld()) {
                irWifi.acquire();
                irMulticast.acquire();
            } else if (!on && irWifi.isHeld()) {
                irWifi.release();
                irMulticast.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void watchRoom(Activity a) {
        watchInfrared(a);
        try {
            boolean on = nativeEnabled();
            if (!on && !isSecond()) {
                new File(a.getFilesDir(), "ir_peer.txt").delete(); // la eleccion vale solo para esa sala
                new File(a.getFilesDir(), "ir_link.txt").delete();
                irPeerName = null;
                irPeerAddress = null;
                irAskAddress = null;
                irReplyAddress = null;
            }
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                // 4 = low latency (Android 10+), 3 = high performance
                wifiLock = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? 4 : 3, "drastic-room");
                wifiLock.setReferenceCounted(false);
            }
            if (on && !wifiLock.isHeld()) {
                wifiLock.acquire();
            } else if (!on && wifiLock.isHeld()) {
                wifiLock.release();
            }
            if (on && roomMode() == MODE_HOST) {
                int rejected = nativeRejectedCount();
                if (rejected < rejectedSeen) rejectedSeen = 0; // nueva sala: contador reiniciado
                if (rejected > rejectedSeen) {
                    rejectedSeen = rejected;
                    Toast.makeText(a, tr("Alguien con la versi\u00F3n ") + nativeRejectedBuild()
                            + tr(" de la app intent\u00F3 entrar a tu sala. Los dos deben tener la misma versi\u00F3n. La tuya: ")
                            + appBuild(), Toast.LENGTH_LONG).show();
                }
            }
            if (!on || roomMode() != MODE_JOIN) {
                return;
            }
            JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
            for (int i = 0; ps != null && i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (p.optInt("id") == 0 && p.optInt("status") == 4) {
                    leaveRoom();
                    Toast.makeText(a, tr("Saliste de la sala: el anfitri\u00F3n la cerr\u00F3, te expuls\u00F3 o se perdi\u00F3 la conexi\u00F3n"),
                            Toast.LENGTH_LONG).show();
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ======================= startup (native load) diagnostics =======================

    private static volatile String jniError;

    /** Called from DraSticJNI.<clinit> when a native library fails to load. */
    public static void jniFailed(Throwable t) {
        try {
            StringBuilder sb = new StringBuilder();
            Throwable c = t;
            int depth = 0;
            while (c != null && depth++ < 4) {
                sb.append(c.toString()).append('\n');
                c = c.getCause();
            }
            sb.append("ABI: ");
            String[] abis = android.os.Build.SUPPORTED_ABIS;
            for (int i = 0; abis != null && i < abis.length; i++) {
                sb.append(abis[i]).append(' ');
            }
            sb.append("\nAndroid ").append(android.os.Build.VERSION.SDK_INT);
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Context app = (Context) at.getMethod("currentApplication").invoke(null);
                String dir = app.getApplicationInfo().nativeLibraryDir;
                sb.append("\nnativeLibraryDir: ").append(dir);
                String[] names = new File(dir).list();
                sb.append("\narchivos: ");
                if (names == null || names.length == 0) {
                    sb.append("(vacio)");
                } else {
                    for (String n : names) {
                        sb.append(n).append(' ');
                    }
                }
                File d = app.getExternalFilesDir(null);
                diagDir = d != null ? d : app.getFilesDir();
                logCtx = app;
            } catch (Throwable ignored) {
            }
            jniError = sb.toString();
            if (LOGS_ON) {
                android.util.Log.e("DraSticJNI", jniError);
            }
            diagWrite("drastic_jni_error.txt", "[" + System.currentTimeMillis() + "]\n" + jniError + "\n\n");
        } catch (Throwable ignored) {
        }
    }

    /** Adds the technical detail to the "DraStic could not be started" dialog. */
    public static String jniMessage(String base) {
        String e = jniError;
        if (e == null) {
            return base + "\n\n" + tr("(sin detalle: fall\u00F3 la llamada nativa de arranque)");
        }
        return base + "\n\n" + tr("Detalle t\u00E9cnico:") + "\n" + e;
    }

    // ======================= diagnostics =======================

    private static volatile File diagDir;
    private static volatile boolean crashHooked;
    private static volatile boolean tracing;

    private static volatile Context logCtx;
    private static final java.util.HashMap<String, StringBuilder> logBufs = new java.util.HashMap<String, StringBuilder>();
    private static final java.util.HashSet<String> logDirty = new java.util.HashSet<String>();
    private static boolean logFlusher;
    private static final int LOG_MAX = 300 * 1024;

    /** Logs of the app go to <DraStic data folder>/logs (test only). Falls back to the app's own folder if that fails. */
    /** Interruptor general de logs: false = no se escribe ningun archivo de log ni se envia nada a logcat
     *  (drastic_life_*, drastic_crash_java, drastic_mp_trace, drastic_jni_error...). Poner true para reactivarlos. */
    static final boolean LOGS_ON = logsEnabled();

    /** 32 y 64 bits: apagados, salvo que exista DraStic/wfc_logs.txt. */
    private static boolean logsEnabled() {
        try {
            return new File("/storage/emulated/0/DraStic/wfc_logs.txt").exists();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void diagWrite(String file, String text) {
        if (!LOGS_ON) {
            return;
        }
        try {
            synchronized (logBufs) {
                StringBuilder sb = logBufs.get(file);
                if (sb == null) {
                    sb = new StringBuilder();
                    logBufs.put(file, sb);
                }
                sb.append(text);
                if (sb.length() > LOG_MAX) {            // keep only the latest part
                    int cut = sb.indexOf("\n", sb.length() - LOG_MAX / 2);
                    sb.delete(0, cut < 0 ? sb.length() - LOG_MAX / 2 : cut + 1);
                }
                logDirty.add(file);
                if (!file.startsWith("drastic_mp_trace")) {
                    flushLogs();                         // errors: write right away (the process may die)
                } else {
                    startLogFlusher();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void startLogFlusher() {
        synchronized (logBufs) {
            if (logFlusher) {
                return;
            }
            logFlusher = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(2000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    synchronized (logBufs) {
                        flushLogs();
                    }
                }
            }
        }, "DraSticLogFlush");
        t.setDaemon(true);
        t.start();
    }

    private static boolean logsMarked;
    private static String logsStatus = "sin intentar";

    /**
     * The "logs" folder inside the DraStic data folder the app currently uses (so it follows a moved folder).
     * Created when missing, every time it is asked for. Returns null when the app cannot give a writable folder.
     */
    private static Object ensureLogsDir(Context c) {
        if (c == null) {
            logsStatus = "sin contexto";
            return null;
        }
        Object logs = fsChild("logs");
        if (logs == null) {
            logsStatus = "la app no da carpeta de datos de DraStic (root nulo)";
            return null;
        }
        try {
            if (!((Boolean) fsCall(logs, "c", c)).booleanValue()) {
                fsCall(logs, "s", c);                    // create the folder
            }
            if (!((Boolean) fsCall(logs, "c", c)).booleanValue()) {
                logsStatus = "no se pudo crear la carpeta logs";
                return null;
            }
        } catch (Throwable t) {
            logsStatus = "error al crear logs: " + t;
            return null;
        }
        logsStatus = "ok";
        if (!logsMarked) {                                // visible proof that the folder works
            logsMarked = true;
            java.io.OutputStream out = null;
            try {
                Object m = fsCall(logs, "u", "LEEME.txt");
                if (((Boolean) fsCall(m, "c", c)).booleanValue()) {
                    fsCall(m, "n", c);
                }
                fsCall(m, "r", c);
                out = (java.io.OutputStream) fsCall(m, "f", c);
                out.write(("Carpeta de logs de prueba de DraStic (se puede borrar).\nCreada: "
                        + new java.util.Date() + "\n").getBytes("UTF-8"));
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (out != null) {
                        out.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return logs;
    }

    /** Called when the app starts: creates the logs folder now (it may take a few tries until the app has its folder ready). */
    private static void prepareLogsDir() {
        if (!LOGS_ON) {
            return;
        }
        startLogFlusher();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 40; i++) {
                    Object logs;
                    synchronized (logBufs) {
                        logs = ensureLogsDir(logCtx);
                    }
                    if (logs != null) {
                        return;
                    }
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                diagWrite("drastic_logs_status.txt", "[" + System.currentTimeMillis() + "] no se pudo preparar DraStic/logs: " + logsStatus + "\n");
            }
        }, "DraSticLogDir");
        t.setDaemon(true);
        t.start();
    }

    /** Caller holds the logBufs lock. */
    private static void flushLogs() {
        Context c = logCtx;
        Object logs = ensureLogsDir(c);                  // also re-creates the folder if it was deleted or the data folder moved
        if (logDirty.isEmpty()) {
            return;
        }
        for (String file : new java.util.ArrayList<String>(logDirty)) {
            StringBuilder sb = logBufs.get(file);
            if (sb == null) {
                logDirty.remove(file);
                continue;
            }
            boolean ok = false;
            if (logs != null) {
                java.io.OutputStream out = null;
                try {
                    Object dst = fsCall(logs, "u", file);
                    if (((Boolean) fsCall(dst, "c", c)).booleanValue()) {
                        fsCall(dst, "n", c);
                    }
                    fsCall(dst, "r", c);
                    out = (java.io.OutputStream) fsCall(dst, "f", c);
                    out.write(sb.toString().getBytes("UTF-8"));
                    ok = true;
                } catch (Throwable t) {
                    ok = false;
                } finally {
                    try {
                        if (out != null) {
                            out.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (!ok) {
                File dir = diagDir;
                if (dir != null) {                        // fallback: the app's own folder
                    try {
                        FileOutputStream fo = new FileOutputStream(new File(dir, file), false);
                        try {
                            fo.write(sb.toString().getBytes("UTF-8"));
                        } finally {
                            fo.close();
                        }
                        ok = true;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (ok) {
                logDirty.remove(file);
            }
        }
    }

    private static boolean oldLogsDeleted;

    /** Borra los logs de depuracion desactivados que versiones anteriores dejaron en la carpeta de la app. */
    private static void deleteOldLogs() {
        final File dir = diagDir;
        if (oldLogsDeleted || dir == null) {
            return;
        }
        oldLogsDeleted = true;
        try {
            File[] list = dir.listFiles();
            if (list == null) {
                return;
            }
            for (File f : list) {
                String n = f.getName();
                if (n.startsWith("drastic_wfc_native") || n.startsWith("drastic_wfc_dump")
                        || n.startsWith("drastic_wfc_log") || n.startsWith("drastic_ram")) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Writes uncaught Java exceptions to drastic_crash_java.txt (same folder as drastic_log.txt). */
    private static void hookCrashLog(Activity a) {
        try {
            if (a != null) {
                logCtx = a.getApplicationContext();
            }
            if (!crashHooked) {
                prepareLogsDir();
            }
            if (diagDir == null && a != null) {
                File d = a.getApplicationContext().getExternalFilesDir(null);
                diagDir = d != null ? d : a.getApplicationContext().getFilesDir();
            }
            deleteOldLogs();
            if (crashHooked) {
                return;
            }
            crashHooked = true;
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread t, Throwable e) {
                    try {
                        StringWriter sw = new StringWriter();
                        e.printStackTrace(new PrintWriter(sw));
                        lifeLog("EXCEPCION JAVA NO CAPTURADA en hilo " + t.getName() + ": " + e);
                        diagWrite("drastic_crash_java.txt", "[" + System.currentTimeMillis() + "] thread="
                                + t.getName() + "\n" + sw + "\n");
                    } catch (Throwable ignored) {
                    }
                    if (previous != null) {
                        previous.uncaughtException(t, e);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static boolean wifiLogStarted;

    /**
     * Diagnostic for online (WFC) tests: copies the Wi-Fi service's own warnings/errors from this app's log
     * into drastic_wfc_log.txt (same folder as drastic_log.txt), without repeating lines.
     */
    private static void startWifiLogWatch() {
        if (true) {
            return; // drastic_wfc_log*.txt desactivado
        }
        if (wifiLogStarted || diagDir == null) {
            return;
        }
        wifiLogStarted = true;
        final String file = isSecond() ? "drastic_wfc_log_2.txt" : "drastic_wfc_log.txt";
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                HashSet<String> seen = new HashSet<String>();
                while (true) {
                    try {
                        Process p = Runtime.getRuntime().exec(new String[] { "logcat", "-d", "-v", "time", "-s", "SeedlessWifi:*" });
                        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
                        String line;
                        StringBuilder out = new StringBuilder();
                        while ((line = r.readLine()) != null) {
                            if (line.startsWith("---") || line.length() == 0 || !seen.add(line)) {
                                continue;
                            }
                            out.append(line).append('\n');
                        }
                        r.close();
                        if (seen.size() > 4000) {
                            seen.clear();
                        }
                        if (out.length() > 0) {
                            diagWrite(file, out.toString());
                        }
                        Thread.sleep(4000L);
                    } catch (InterruptedException e) {
                        return;
                    } catch (Throwable e) {
                        try {
                            Thread.sleep(15000L);
                        } catch (InterruptedException x) {
                            return;
                        }
                    }
                }
            }
        }, "DraSticWifiLog");
        t.setDaemon(true);
        t.start();
    }

    /** Records every change of the room state in drastic_mp_trace.txt, one line per change. */
    private static void startTrace(final String why) {
        diagWrite("drastic_mp_trace.txt", "[" + System.currentTimeMillis() + "] room start: " + why + "\n");
        if (tracing) {
            return;
        }
        tracing = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                String last = "";
                try {
                    while (true) {
                        String line;
                        try {
                            JSONObject o = new JSONObject(nativeSnapshot());
                            JSONArray ps = o.optJSONArray("players");
                            StringBuilder names = new StringBuilder();
                            for (int i = 0; ps != null && i < ps.length(); i++) {
                                JSONObject p = ps.getJSONObject(i);
                                names.append(p.optString("name")).append('/').append(p.optInt("status")).append(' ');
                            }
                            line = "enabled=" + nativeEnabled() + " game=" + o.optBoolean("game")
                                    + " players=" + (ps == null ? 0 : ps.length()) + " [" + names + "]"
                                    + " wm_peers=" + o.optInt("wm_peers") + " interrupted=" + o.optBoolean("interrupted")
                                    + " sent=" + o.optLong("sent") + " recv=" + o.optLong("received")
                                    + " error=" + o.optString("error");
                        } catch (Throwable e) {
                            line = "snapshot failed: " + e;
                        }
                        if (!line.equals(last)) {
                            last = line;
                            diagWrite("drastic_mp_trace.txt", "[" + System.currentTimeMillis() + "] " + line + "\n");
                        }
                        Thread.sleep(300L);
                    }
                } catch (Throwable ignored) {
                } finally {
                    tracing = false;
                }
            }
        }, "DraSticMpTrace");
        t.setDaemon(true);
        t.start();
    }

    // ======================= in-game chat =======================

    private static final int CHAT_PORT = 17064;

    /** Each instance listens on its own port so both can run on the same phone. */
    private static int chatListenPort() {
        return isSecond() ? CHAT_PORT + 1 : CHAT_PORT;
    }

    /** Sends one chat/fps datagram to both instance ports of the target. */
    private static void sendBoth(DatagramSocket socket, byte[] data, InetAddress target) {
        for (int i = 0; i < 2; i++) {
            try {
                socket.send(new DatagramPacket(data, data.length, target, CHAT_PORT + i));
            } catch (Throwable ignored) {
            }
        }
    }
    private static final int CHAT_ICON_ID = 0x4d500010;
    private static final int CHAT_PANEL_ID = 0x4d500011;
    private static final ArrayList<String> chatLog = new ArrayList<String>();
    private static volatile boolean chatListening;
    private static volatile int unread;
    private static volatile Runnable chatChanged;
    private static final java.util.LinkedHashSet<String> seenChatIds = new java.util.LinkedHashSet<String>();
    private static final java.util.Random chatRandom = new java.util.Random();

    /** True the first time an id is seen (the same message can arrive by broadcast and direct). */
    private static boolean firstTime(String id) {
        synchronized (seenChatIds) {
            if (!seenChatIds.add(id)) {
                return false;
            }
            while (seenChatIds.size() > 300) {
                java.util.Iterator<String> it = seenChatIds.iterator();
                it.next();
                it.remove();
            }
            return true;
        }
    }
    private static final Handler ui = new Handler(Looper.getMainLooper());

    private static void addChat(String line) {
        synchronized (chatLog) {
            chatLog.add(line);
            while (chatLog.size() > 200) {
                chatLog.remove(0);
            }
        }
    }

    private static String chatText(int last) {
        StringBuilder sb = new StringBuilder();
        synchronized (chatLog) {
            for (int i = Math.max(0, chatLog.size() - last); i < chatLog.size(); i++) {
                sb.append(chatLog.get(i)).append('\n');
            }
        }
        return sb.toString();
    }

    private static boolean cheatsAllowed;
    /** Host's choice for this room (memory only, cleared when the room ends). */
    private static volatile boolean hostCheatsOn;
    /** Guest: what the host last announced, and when. */
    private static volatile boolean peerRoomCheats;
    private static volatile long peerRoomCheatsAt;

    /** True when the host of this local room allows cheats (host: own switch; guest: the host's latest message). */
    private static boolean roomCheatsOn() {
        if (wfcOnline()) {
            return false;
        }
        if (roomMode() == MODE_HOST) {
            return hostCheatsOn;
        }
        return peerRoomCheats && System.currentTimeMillis() - peerRoomCheatsAt < 5000L;
    }

    /**
     * Custom cheats are allowed when there is no room, or when the room is only the link between the two instances
     * of this phone (the same person plays both, 2 players at most). With real Wi-Fi multiplayer they stay off.
     * Tells the engine too.
     */
    private static final String CHEATS32_PREFS = "mp_cheats32";
    private static volatile String cheatGame32 = "";
    private static long cheatReady32;

    /**
     * 32 bits: en 64 el nucleo no ejecuta los trucos personalizados en una sala sin permiso. El motor cerrado si,
     * asi que aqui se desmarcan uno por uno (los de la base de datos siguen) y despues se vuelven a marcar.
     * La lista de los desmarcados queda guardada antes de tocar nada: si el juego se cierra en plena sala, se
     * devuelven la proxima vez que se abra ese juego.
     */
    private static synchronized void enforceCheats32(boolean allowed) {
        try {
            Context c = appRef != null ? appRef : current;
            if (c == null || !is32() || !gameStarted || cheatGame32.length() == 0
                    || System.currentTimeMillis() < cheatReady32) {
                return;
            }
            SharedPreferences sp = c.getSharedPreferences(CHEATS32_PREFS + (isSecond() ? "2" : ""),
                    Context.MODE_PRIVATE);
            allowed = allowed || !nativeEnabled();
            String saved = sp.getString(cheatGame32, "");
            if (allowed && saved.length() == 0) {
                return;
            }
            Class<?> jni = Class.forName("com.dsemu.drastic.DraSticJNI");
            int n = (Integer) jni.getMethod("getCustomCheatCount").invoke(null);
            if (n <= 0) {
                return; // sin lista cargada: la nota se conserva
            }
            java.lang.reflect.Method on = jni.getMethod("getCustomCheatEnabled", int.class);
            java.lang.reflect.Method name = jni.getMethod("getCustomCheatName", int.class);
            java.lang.reflect.Method set = jni.getMethod("setCustomCheatEnabled", int.class, boolean.class);
            java.util.LinkedHashSet<String> off = new java.util.LinkedHashSet<String>();
            for (String line : saved.split("\n")) {
                if (line.length() > 0) {
                    off.add(line);
                }
            }
            ArrayList<Integer> change = new ArrayList<Integer>();
            for (int i = 0; i < n; i++) {
                byte[] raw = (byte[]) name.invoke(null, i);
                String id = raw == null ? "" : new String(raw, "ISO-8859-1").replace('\n', ' ');
                String key = i + ":" + id;
                boolean enabled = (Boolean) on.invoke(null, i);
                if (!allowed && enabled) {
                    off.add(key);
                    change.add(i);
                } else if (allowed && !enabled && off.contains(key)) {
                    change.add(i);
                }
            }
            if (!allowed) {
                if (change.isEmpty()) {
                    return;
                }
                StringBuilder b = new StringBuilder();
                for (String line : off) {
                    b.append(line).append('\n');
                }
                if (!sp.edit().putString(cheatGame32, b.toString()).commit()) {
                    return;
                }
            }
            for (int i : change) {
                set.invoke(null, i, allowed);
            }
            if (allowed) {
                sp.edit().remove(cheatGame32).commit();
            }
        } catch (Throwable ignored) {
        }
    }

    private static int openGames; // pantallas de juego de este proceso

    private static boolean isGameScreen(Activity a) {
        return a.getClass().getSimpleName().startsWith("DraSticEmuActivity");
    }

    /** El servicio hace falta con conexion o, sin ella, con un juego abierto (aunque este en pausa). */
    static boolean keepAliveNeeded() {
        return openGames > 0 || connectionActive();
    }

    // ---- imagen de la notificacion: caratula de DraStic/covers/ o, si no hay, el icono del juego ----
    private static volatile String artPath;      // juego que entro por noteGame()
    private static volatile String artRequested; // juego cuya imagen ya se pidio
    private static volatile String artOwner;     // juego al que pertenece artImage
    private static volatile android.graphics.Bitmap artImage;

    /** Null si no hay juego o imagen. Se lee en otro hilo y aparece en la siguiente vuelta del servicio. */
    static android.graphics.Bitmap keepAliveArt() {
        final String path = artPath;
        final String game = wfcGame;
        if (openGames == 0 || path == null || game == null || game.length() == 0) {
            return null;
        }
        if (!path.equals(artRequested)) {
            artRequested = path;
            artOwner = null;
            new Thread(new Runnable() {
                public void run() {
                    android.graphics.Bitmap b = null;
                    try {
                        b = coverImage(game);
                        if (b == null) {
                            b = romIcon(path);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (path.equals(artRequested)) {
                        artImage = b;
                        artOwner = path;
                    }
                }
            }, "DraSticImagen").start();
        }
        return path.equals(artOwner) ? artImage : null;
    }

    private static android.graphics.Bitmap coverImage(String game) {
        Context c = appRef != null ? appRef : current;
        Object dir = fsChild("covers");
        if (c == null || dir == null) {
            return null;
        }
        for (String ext : new String[] { ".png", ".jpg", ".jpeg", ".webp" }) {
            try {
                Object f = fsCall(dir, "u", game + ext);
                if (!((Boolean) fsCall(f, "c", c)).booleanValue()) {
                    continue;
                }
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                java.io.InputStream in = (java.io.InputStream) fsCall(f, "h", c);
                try {
                    android.graphics.BitmapFactory.decodeStream(in, null, o);
                } finally {
                    in.close();
                }
                o.inSampleSize = 1;
                while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 512) {
                    o.inSampleSize *= 2;
                }
                o.inJustDecodeBounds = false;
                in = (java.io.InputStream) fsCall(f, "h", c);
                android.graphics.Bitmap b;
                try {
                    b = android.graphics.BitmapFactory.decodeStream(in, null, o);
                } finally {
                    in.close();
                }
                if (b != null) {
                    return squared(b);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** La caratula entera dentro de un cuadrado, para que Android no la recorte. */
    private static android.graphics.Bitmap squared(android.graphics.Bitmap b) {
        float scale = 256f / Math.max(b.getWidth(), b.getHeight());
        float w = b.getWidth() * scale;
        float h = b.getHeight() * scale;
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(256, 256,
                android.graphics.Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(out).drawBitmap(b, null,
                new android.graphics.RectF((256 - w) / 2, (256 - h) / 2, (256 + w) / 2, (256 + h) / 2),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /** Icono de 32x32 que trae el juego (.nds o .zip; en .7z y .rar no se lee). */
    private static android.graphics.Bitmap romIcon(String path) throws java.io.IOException {
        Context c = appRef != null ? appRef : current;
        String low = path.toLowerCase(java.util.Locale.US);
        if (low.endsWith(".7z") || low.endsWith(".rar")) {
            return null;
        }
        java.io.InputStream in = path.startsWith("content:")
                ? c.getContentResolver().openInputStream(android.net.Uri.parse(path))
                : new java.io.FileInputStream(path);
        try {
            if (low.endsWith(".zip")) {
                java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in);
                in = zip;
                java.util.zip.ZipEntry e = zip.getNextEntry();
                while (e != null && !e.getName().toLowerCase(java.util.Locale.US).endsWith(".nds")) {
                    e = zip.getNextEntry();
                }
                if (e == null) {
                    return null;
                }
            }
            java.io.DataInputStream d = new java.io.DataInputStream(in);
            byte[] head = new byte[0x200];
            d.readFully(head);
            long at = (head[0x68] & 255L) | (head[0x69] & 255L) << 8
                    | (head[0x6a] & 255L) << 16 | (head[0x6b] & 255L) << 24;
            if (at < head.length) {
                return null;
            }
            long left = at - head.length;
            byte[] skip = new byte[65536];
            while (left > 0) {
                int n = (int) Math.min(left, skip.length);
                d.readFully(skip, 0, n);
                left -= n;
            }
            byte[] banner = new byte[0x240];
            d.readFully(banner);
            // 16 mosaicos de 8x8 a 4 bits por pixel; paleta BGR555 y el color 0 es transparente
            int[] pixels = new int[32 * 32];
            for (int i = 0; i < pixels.length; i++) {
                int index = (banner[0x20 + i / 2] >> ((i & 1) * 4)) & 15;
                if (index == 0) {
                    continue;
                }
                int v = (banner[0x220 + index * 2] & 255) | (banner[0x221 + index * 2] & 255) << 8;
                int x = (i / 64 % 4) * 8 + i % 8;
                int y = (i / 256) * 8 + i % 64 / 8;
                pixels[y * 32 + x] = 0xff000000 | ((v & 31) * 255 / 31) << 16
                        | ((v >> 5 & 31) * 255 / 31) << 8 | (v >> 10 & 31) * 255 / 31;
            }
            android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(pixels, 32, 32,
                    android.graphics.Bitmap.Config.ARGB_8888);
            return android.graphics.Bitmap.createScaledBitmap(small, 128, 128, false);
        } finally {
            in.close();
        }
    }

    static String keepAliveText() {
        String text;
        if (connectionActive()) {
            text = isSecond() ? tr("Conexión activa (instancia 2)") : tr("Conexión activa");
        } else {
            text = isSecond() ? tr("Juego abierto (instancia 2)") : tr("Juego abierto");
        }
        // Nombre del archivo del juego; vacio en el menu de la DS sin juego
        String game = openGames > 0 ? wfcGame : null;
        return game == null || game.length() == 0 ? text : text + ": " + game;
    }

    static boolean connectionActive() {
        try {
            return wfcOnline() || (roomsAvailable() && nativeEnabled());
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean statesBlocked32() {
        try {
            return wfcOnline() || (roomsAvailable() && nativeEnabled());
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- estados guardados (apply_patches.py, 32 y 64 bits) ----
    private static android.content.SharedPreferences stateMarks() {
        Context c = appRef != null ? appRef : current;
        return c == null ? null
                : c.getSharedPreferences(isSecond() ? "drastic_wfc_states_2" : "drastic_wfc_states", Context.MODE_PRIVATE);
    }

    /** Se jugo en linea: ningun estado de este juego vale hasta que se vuelva a guardar. */
    private static void forgetStates(String game) {
        android.content.SharedPreferences sp = stateMarks();
        if (sp == null) {
            return;
        }
        android.content.SharedPreferences.Editor e = sp.edit().putBoolean("online:" + game, true);
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("fresh:" + game + ":")) {
                e.remove(k);
            }
        }
        e.commit();
    }

    private static boolean stateTooOld(int slot) {
        android.content.SharedPreferences sp = stateMarks();
        return sp != null && wfcGame != null && sp.getBoolean("online:" + wfcGame, false)
                && !sp.getBoolean("fresh:" + wfcGame + ":" + slot, false);
    }

    /** Un estado importado puede ser anterior a la partida en linea (lo engancha apply_patches.py). */
    public static void stateImported() {
        try {
            android.content.SharedPreferences sp = stateMarks();
            if (sp == null) {
                return;
            }
            android.content.SharedPreferences.Editor e = sp.edit();
            for (String k : sp.getAll().keySet()) {
                if (k.startsWith("fresh:")) {
                    e.remove(k);
                }
            }
            e.commit();
        } catch (Throwable ignored) {
        }
    }

    // Guardar el estado espera al hilo del emulador: en el hilo de la pantalla se espera como mucho 4 s
    // y el guardado sigue por detras, para que Android no muestre "la app no responde".
    private static Thread saveThread;

    public static boolean saveStateApp(final int slot, final boolean flag) {
        if (is32() && statesBlocked32()) {
            return false;
        }
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            return saveStateNow(slot, flag);
        }
        if (saveThread != null && saveThread.isAlive()) {
            return false;
        }
        final boolean[] ok = new boolean[1];
        saveThread = new Thread(new Runnable() {
            public void run() {
                ok[0] = saveStateNow(slot, flag);
            }
        }, "DraSticGuardado");
        saveThread.start();
        try {
            saveThread.join(4000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !saveThread.isAlive() && ok[0];
    }

    /** Lista de juegos: por la extension, sin abrir cada comprimido en el hilo de la pantalla. */
    public static boolean isNdsList(String path) {
        if (path == null) {
            return false;
        }
        String p = path.toLowerCase(java.util.Locale.US);
        if (p.endsWith("drastic_bios.zip")) {
            return false;
        }
        if (p.endsWith(".nds") || p.endsWith(".zip") || p.endsWith(".7z") || p.endsWith(".rar")) {
            return true;
        }
        try {
            return (Boolean) Class.forName("com.dsemu.drastic.DraSticJNI")
                    .getMethod("isNdsFile", String.class).invoke(null, path);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean saveStateNow(int slot, boolean flag) {
        try {
            boolean ok = (Boolean) Class.forName("com.dsemu.drastic.DraSticJNI")
                    .getMethod("saveState", int.class, boolean.class).invoke(null, slot, flag);
            android.content.SharedPreferences sp = stateMarks();
            if (ok && !wfcOnline() && sp != null && wfcGame != null) {
                sp.edit().putBoolean("fresh:" + wfcGame + ":" + slot, true).commit();
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean loadStateApp(int slot) {
        if (is32() && statesBlocked32()) {
            return false;
        }
        try {
            if (!wfcOnline() && stateTooOld(slot)) {
                final Context c = appRef != null ? appRef : current;
                ui.post(new Runnable() {
                    public void run() {
                        Toast.makeText(c, tr("Ese estado es anterior a tu partida en l\u00EDnea y no se puede cargar"),
                                Toast.LENGTH_LONG).show();
                    }
                });
                return false;
            }
            return (Boolean) Class.forName("com.dsemu.drastic.DraSticJNI")
                    .getMethod("loadState", int.class).invoke(null, slot);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- autodisparo: apagado mientras el juego este en linea ----
    private static volatile boolean autoFireLocked;

    /** La mascara de autodisparo que se le pasa al motor (lo engancha apply_patches.py). */
    public static int autoFire(int mask) {
        return autoFireLocked ? 0 : mask;
    }

    private static boolean updateCheatsAllowed() {
        boolean ok = false;
        try {
            ok = !nativeEnabled() || (nativeIsSelfLink() && playerCount() <= 2)
                    || (appRef != null && bothActive(appRef) && playerCount() <= 2) || roomCheatsOn();
            if (ok != cheatsAllowed) {
                cheatsAllowed = ok;
                nativeCheatsOk(nativeEnabled() && ok);
            } else {
                nativeCheatsOk(nativeEnabled() && ok);
            }
        } catch (Throwable ignored) {
        }
        enforceCheats32(ok);
        return ok;
    }

    /** Custom cheats are not available while a (real) multiplayer room is active. */
    private static void blockCustomCheats(Activity a) {
        try {
            String screen = a.getClass().getName();
            if (screen.contains("Cheat") && wfcOnline()) {
                Toast.makeText(a, tr("Los trucos est\u00E1n desactivados mientras el juego usa WFC online"),
                        Toast.LENGTH_LONG).show();
                a.finish();
                return;
            }
            if ((screen.endsWith(".CheatsCustom") || screen.endsWith(".CheatEditor") || screen.endsWith(".Cheats"))
                    && nativeEnabled() && !updateCheatsAllowed()) {
                Toast.makeText(a, tr("Los trucos est\u00E1n desactivados en multijugador Wi-Fi"),
                        Toast.LENGTH_LONG).show();
                a.finish();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- rendimiento: fps propios y de los demás jugadores (para encontrar al más lento) ----
    private static int lastFrames = -1;
    private static long lastFrameTime;
    private static volatile int myFps;
    private static final Map<String, long[]> peerFps = new LinkedHashMap<String, long[]>();

    /** Called once a second: measures own fps and shares it with the room. */
    private static void samplePerf() {
        updateCheatsAllowed();
        try {
            if (!nativeEnabled()) {
                hostCheatsOn = false;
                peerRoomCheats = false;
                lastFrames = -1;
                myFps = 0;
                synchronized (peerFps) {
                    peerFps.clear();
                }
                return;
            }
            if (is32()) {
                myFps = fps32();
            } else {
                int f = nativeFrames();
                long now = System.currentTimeMillis();
                if (lastFrames >= 0 && now > lastFrameTime && f >= lastFrames) {
                    myFps = (int) Math.round((f - lastFrames) * 1000.0 / (now - lastFrameTime));
                } else {
                    myFps = 0;
                }
                lastFrames = f;
                lastFrameTime = now;
            }
            if (playerCount() >= 2) {
                sendPerf();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 32 bits: la velocidad que muestra "Mostrar FPS" (parte alta, % x 16; 100% = 60 fps). 0 = sin dato. */
    private static int fps32() {
        try {
            if (!gameStarted || System.currentTimeMillis() < cheatReady32) {
                return 0;
            }
            int w = (Integer) Class.forName("com.dsemu.drastic.DraSticJNI")
                    .getMethod("getPerformanceCounters").invoke(null);
            return w == -1 ? 0 : (int) Math.round((w >>> 16) / 16.0 * 0.6);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void sendPerf() {
        final String name = playerName();
        final int fps = myFps;
        final boolean hostMode = roomMode() == MODE_HOST;
        final boolean hostFlag = hostCheatsOn;
        new Thread(new Runnable() {
            public void run() {
                DatagramSocket socket = null;
                try {
                    socket = new DatagramSocket();
                    socket.setBroadcast(true);
                    byte[] data = ("DSFPS|" + name + "|" + fps).getBytes("UTF-8");
                    ArrayList<InetAddress> targets = new ArrayList<InetAddress>();
                    try {
                        JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
                        for (int i = 0; ps != null && i < ps.length(); i++) {
                            JSONObject p = ps.getJSONObject(i);
                            String ip = p.optString("ip");
                            if (!p.optBoolean("local") && looksLikeIp(ip) && !ip.startsWith("127.")) {
                                targets.add(InetAddress.getByName(ip));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (targets.isEmpty()) {
                        targets = broadcastTargets();
                    }
                    byte[] rc = hostMode ? ("DSCHEATS|" + name + "|" + (hostFlag ? "1" : "0")).getBytes("UTF-8") : null;
                    for (InetAddress target : targets) {
                        sendBoth(socket, data, target);
                        if (rc != null) {
                            sendBoth(socket, rc, target);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (socket != null) {
                        socket.close();
                    }
                }
            }
        }, "DraSticPerfSend").start();
    }

    /** One line for the chat panel: own fps, the other players' fps and the ping. */
    private static String perfLine(int ping) {
        StringBuilder sb = new StringBuilder(tr("Tú: ") + (myFps > 0 ? myFps + " fps" : "—"));
        int worst = myFps > 0 ? myFps : 1000;
        String worstName = tr("tú");
        long now = System.currentTimeMillis();
        synchronized (peerFps) {
            for (Map.Entry<String, long[]> e : peerFps.entrySet()) {
                long[] v = e.getValue();
                if (now - v[1] > 5000L) {
                    continue;
                }
                sb.append("  ·  ").append(e.getKey()).append(": ").append(v[0] > 0 ? v[0] + " fps" : "—");
                if (v[0] > 0 && v[0] < worst) {
                    worst = (int) v[0];
                    worstName = e.getKey();
                }
            }
        }
        if (ping > 0) {
            sb.append("  ·  ").append(ping).append(" ms");
        }
        if (worst < 55) {
            sb.append(tr("\nEl más lento: ")).append(worstName).append(" (").append(worst).append(" fps)");
        }
        return sb.toString();
    }

    private static void startChatListener() {
        if (chatListening) {
            return;
        }
        chatListening = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                DatagramSocket socket = null;
                try {
                    socket = new DatagramSocket(null);
                    socket.setReuseAddress(true);
                    socket.bind(new InetSocketAddress(chatListenPort()));
                    socket.setSoTimeout(500);
                    byte[] buf = new byte[1024];
                    while (nativeEnabled()) {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        try {
                            socket.receive(p);
                        } catch (SocketTimeoutException e) {
                            continue;
                        }
                        String own = nativeLocalAddress();
                        String from = p.getAddress() == null ? "" : p.getAddress().getHostAddress();
                        String[] parts = new String(p.getData(), 0, p.getLength(), "UTF-8").split("\\|", 4);
                        if (from.equals(own)) {
                            // same phone: skip only what this instance itself sent (the two instances have different names)
                            String sender = parts.length >= 3 && ("DSFPS".equals(parts[0]) || "DSCHEATS".equals(parts[0])) ? parts[1]
                                    : parts.length >= 3 ? parts[2] : "";
                            if (sender.equals(playerName())) {
                                continue;
                            }
                        }
                        if (parts.length >= 3 && "DSCHEATS".equals(parts[0])) {
                            peerRoomCheats = "1".equals(parts[2].trim());
                            peerRoomCheatsAt = System.currentTimeMillis();
                            continue;
                        }
                        if (parts.length >= 3 && "DSFPS".equals(parts[0])) {
                            try {
                                synchronized (peerFps) {
                                    peerFps.put(parts[1], new long[] { Long.parseLong(parts[2].trim()), System.currentTimeMillis() });
                                }
                            } catch (Throwable ignored) {
                            }
                            continue;
                        }
                        if (parts.length == 4 && "DSCHAT2".equals(parts[0]) && firstTime(parts[1])) {
                            final String line = parts[2] + ": " + parts[3];
                            addChat(line);
                            unread++;
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    Runnable r = chatChanged;
                                    if (r != null) {
                                        r.run();
                                    }
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    chatListening = false;
                    if (socket != null) {
                        socket.close();
                    }
                }
            }
        }, "DraSticChatListener");
        t.setDaemon(true);
        t.start();
    }

    private static void sendChat(final String text) {
        final String name = playerName();
        final String id = Long.toHexString(System.nanoTime()) + Integer.toHexString(chatRandom.nextInt());
        firstTime(id);
        addChat(name + ": " + text);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                DatagramSocket socket = null;
                try {
                    socket = new DatagramSocket();
                    socket.setBroadcast(true);
                    byte[] data = ("DSCHAT2|" + id + "|" + name + "|" + text).getBytes("UTF-8");
                    ArrayList<InetAddress> targets = new ArrayList<InetAddress>();
                    try {
                        JSONArray ps = new JSONObject(nativeSnapshot()).optJSONArray("players");
                        for (int i = 0; ps != null && i < ps.length(); i++) {
                            JSONObject p = ps.getJSONObject(i);
                            String ip = p.optString("ip");
                            if (!p.optBoolean("local") && looksLikeIp(ip) && !ip.startsWith("127.")) {
                                targets.add(InetAddress.getByName(ip));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (targets.isEmpty()) {
                        targets = broadcastTargets();
                    }
                    for (int attempt = 0; attempt < 3; attempt++) {
                        for (InetAddress target : targets) {
                            sendBoth(socket, data, target);
                        }
                        Thread.sleep(120L);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (socket != null) {
                        socket.close();
                    }
                }
            }
        }, "DraSticChatSend");
        t.start();
    }

    /** Adds the chat icon over the game screen (called from DraSticEmuActivity.onResume). */
    public static void chat(final Activity a) {
        hookCrashLog(a);
        if (a != null) {
            openListAfterPowerOff(a);
            fixMainBackground(a);
        }
        try {
            if (a == null || a.isFinishing() || isSecond()) {
                return; // instance 2 is the same player: no chat icon
            }
            View existing = a.findViewById(CHAT_ICON_ID);
            if (existing != null) {
                Object t = existing.getTag();
                if (t instanceof Runnable) {
                    chatChanged = (Runnable) t;
                }
                return;
            }
            final float d = a.getResources().getDisplayMetrics().density;
            final int sw = a.getResources().getDisplayMetrics().widthPixels;
            final int sh = a.getResources().getDisplayMetrics().heightPixels;
            final boolean landscape = sw > sh;
            final int size = (int) (44 * d);
            final SharedPreferences prefs = a.getSharedPreferences("multiplayer", Context.MODE_PRIVATE);
            final boolean inGame = a.getClass().getName().contains("Emu");
            final String key = (inGame ? "chat_" : "chatm_") + (landscape ? "l" : "p");

            final TextView icon = new TextView(a);
            icon.setId(CHAT_ICON_ID);
            icon.setText("\uD83D\uDCAC");
            icon.setTextSize(22f);
            icon.setGravity(Gravity.CENTER);
            icon.setTextColor(Color.WHITE);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor((accent(a) & 0x00FFFFFF) | 0xE6000000);
            icon.setElevation(6 * d);
            icon.setBackgroundDrawable(bg);
            icon.setVisibility(View.GONE);

            int defX = inGame ? (sw - size) / 2 : sw - size - (int) (12 * d);
            int defY = inGame ? (landscape ? sh - size - (int) (84 * d) : sh - size - (int) (150 * d))
                    : sh - size - (int) (120 * d);
            final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = Math.max(0, Math.min(sw - size, (int) (prefs.getFloat(key + "x", defX / (float) sw) * sw)));
            lp.topMargin = Math.max(0, Math.min(sh - size, (int) (prefs.getFloat(key + "y", defY / (float) sh) * sh)));
            a.addContentView(icon, lp);

            // ---- chat panel ----
            final LinearLayout panel = new LinearLayout(a);
            panel.setId(CHAT_PANEL_ID);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackgroundDrawable(round(a, (surface(a) & 0x00FFFFFF) | 0xF2000000, 20));
            panel.setElevation(8 * d);
            panel.setPadding((int) (8 * d), (int) (6 * d), (int) (8 * d), (int) (6 * d));
            panel.setVisibility(View.GONE);
            final int panelW = Math.min(sw - (int) (16 * d), (int) (380 * d));
            final FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(panelW,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
            plp.leftMargin = Math.max(0, Math.min(sw - panelW, (int) (prefs.getFloat(key + "px", (sw - panelW) / 2f / sw) * sw)));
            plp.topMargin = Math.max(0, Math.min(sh - (int) (120 * d),
                    (int) (prefs.getFloat(key + "py", inGame ? 0f : (sh - 300 * d) / sh) * sh)));
            LinearLayout head = new LinearLayout(a);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = label(a, tr("\u2630 Chat de la sala"), 14, ink(a), true);
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            final Button kick = new Button(a);
            final Button close = new Button(a);
            final Button hide = new Button(a);
            kick.setText(tr("Expulsar"));
            hide.setText("\u2715");
            for (Button x : new Button[] { hide, kick, close }) {
                x.setAllCaps(false);
                x.setTextSize(12f);
                x.setTextColor(accent(a));
                x.setBackgroundDrawable(round(a, card(a), 14));
                LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(-2, -2);
                xp.leftMargin = dp(a, 8);
                head.addView(x, xp);
            }
            panel.addView(head);
            final TextView perf = label(a, "", 11, muted(a), false);
            perf.setVisibility(View.GONE);
            panel.addView(perf);
            hide.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    panel.setVisibility(View.GONE);
                    try {
                        InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                        imm.hideSoftInputFromWindow(panel.getWindowToken(), 0);
                    } catch (Throwable ignored) {
                    }
                }
            });
            kick.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { kickMenu(a); }
            });
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    closeRoom(a, new Runnable() {
                        public void run() {
                            panel.setVisibility(View.GONE);
                            icon.setVisibility(View.GONE);
                        }
                    });
                }
            });
            final ScrollView scroll = new ScrollView(a);
            final TextView log = new TextView(a);
            log.setTextColor(ink(a));
            log.setTextSize(13f);
            scroll.addView(log);
            panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (110 * d)));
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            final EditText input = new EditText(a);
            input.setSingleLine(true);
            input.setHint(tr("Escribe un mensaje"));
            input.setTextColor(ink(a));
            input.setHintTextColor(muted(a));
            input.setTextSize(14f);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            Button send = new Button(a);
            send.setAllCaps(false);
            send.setTextColor(accent(a));
            send.setBackgroundDrawable(round(a, card(a), 14));
            send.setText(tr("Enviar"));
            send.setTextSize(12f);
            row.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(send, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.addView(row);
            a.addContentView(panel, plp);

            // El panel se mueve arrastrando el titulo o la linea de fps; no puede salirse de los bordes.
            final View.OnTouchListener dragPanel = new View.OnTouchListener() {
                private float downX, downY;
                private int startL, startT;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    View par = (View) panel.getParent();
                    int pw = par != null && par.getWidth() > 0 ? par.getWidth() : sw;
                    int ph = par != null && par.getHeight() > 0 ? par.getHeight() : sh;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            downY = e.getRawY();
                            startL = plp.leftMargin;
                            startT = plp.topMargin;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            plp.leftMargin = Math.max(0, Math.min(pw - panel.getWidth(), (int) (startL + e.getRawX() - downX)));
                            plp.topMargin = Math.max(0, Math.min(ph - panel.getHeight(), (int) (startT + e.getRawY() - downY)));
                            panel.setLayoutParams(plp);
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            prefs.edit().putFloat(key + "px", plp.leftMargin / (float) pw)
                                    .putFloat(key + "py", plp.topMargin / (float) ph).apply();
                            return true;
                        default:
                            return true;
                    }
                }
            };
            head.setOnTouchListener(dragPanel);
            perf.setOnTouchListener(dragPanel);
            try {
                if (inGame) {
                    a.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
                }
            } catch (Throwable ignored) {
            }

            final Runnable refresh = new Runnable() {
                @Override
                public void run() {
                    log.setText(chatText(40));
                    scroll.post(new Runnable() {
                        @Override
                        public void run() {
                            scroll.fullScroll(View.FOCUS_DOWN);
                        }
                    });
                    if (panel.getVisibility() == View.VISIBLE) {
                        unread = 0;
                    } else if (unread > 0) {
                        String last = chatText(1).trim();
                        Toast.makeText(a, last, Toast.LENGTH_SHORT).show();
                    }
                    icon.setText(unread > 0 ? "\uD83D\uDCAC" + unread : "\uD83D\uDCAC");
                }
            };
            chatChanged = refresh;
            icon.setTag(refresh);

            final Runnable sendNow = new Runnable() {
                @Override
                public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() == 0) {
                        return;
                    }
                    if (t.length() > 200) {
                        t = t.substring(0, 200);
                    }
                    input.setText("");
                    sendChat(t.replace('|', '/'));
                    refresh.run();
                }
            };
            send.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    sendNow.run();
                }
            });

            icon.setOnTouchListener(new View.OnTouchListener() {
                private float downX, downY;
                private int startL, startT;
                private boolean moved;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            downY = e.getRawY();
                            startL = lp.leftMargin;
                            startT = lp.topMargin;
                            moved = false;
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            float dx = e.getRawX() - downX;
                            float dy = e.getRawY() - downY;
                            if (Math.abs(dx) > 12 * d || Math.abs(dy) > 12 * d) {
                                moved = true;
                            }
                            if (moved) {
                                lp.leftMargin = Math.max(0, Math.min(sw - size, (int) (startL + dx)));
                                lp.topMargin = Math.max(0, Math.min(sh - size, (int) (startT + dy)));
                                v.setLayoutParams(lp);
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                            if (moved) {
                                prefs.edit().putFloat(key + "x", lp.leftMargin / (float) sw)
                                        .putFloat(key + "y", lp.topMargin / (float) sh).apply();
                            } else if (panel.getVisibility() == View.VISIBLE) {
                                panel.setVisibility(View.GONE);
                                try {
                                    InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                                    imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                                } catch (Throwable ignored) {
                                }
                            } else {
                                unread = 0;
                                panel.setVisibility(View.VISIBLE);
                                panel.post(new Runnable() {
                                    public void run() {
                                        View par = (View) panel.getParent();
                                        if (par == null || par.getWidth() == 0) {
                                            return;
                                        }
                                        plp.leftMargin = Math.max(0, Math.min(par.getWidth() - panel.getWidth(), plp.leftMargin));
                                        plp.topMargin = Math.max(0, Math.min(par.getHeight() - panel.getHeight(), plp.topMargin));
                                        panel.setLayoutParams(plp);
                                    }
                                });
                                refresh.run();
                                input.requestFocus();
                                try {
                                    InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
                                    imm.showSoftInput(input, 0);
                                } catch (Throwable ignored) {
                                }
                            }
                            return true;
                        default:
                            return true;
                    }
                }
            });

            // show the icon only while a multiplayer room is active
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (a.isFinishing() || icon.getParent() == null) {
                        if (chatChanged == refresh) {
                            chatChanged = null;
                        }
                        return;
                    }
                    boolean on = false;
                    try {
                        if (nativeEnabled()) {
                            startChatListener();
                            on = playerCount() >= (bothActive(a) ? 3 : 2); // hidden while the two instances are linked
                        }
                    } catch (Throwable ignored) {
                    }
                    icon.setVisibility(on ? View.VISIBLE : View.GONE);
                    boolean host = on && roomMode() == MODE_HOST;
                    kick.setVisibility(host ? View.VISIBLE : View.GONE);
                    close.setText(host ? tr("Cerrar sala") : tr("Salir de la sala"));
                    boolean linkedNow = bothActive(a);
                    close.setEnabled(!linkedNow);
                    close.setAlpha(linkedNow ? 0.4f : 1f);
                    int ms = on ? roomPing(host) : 0;
                    title.setText(ms > 0 ? tr("\u2630 Chat \u00B7 ") + ms + " ms" : tr("\u2630 Chat de la sala"));
                    perf.setText(on ? perfLine(ms) : "");
                    perf.setVisibility(on ? View.VISIBLE : View.GONE);
                    if (!on) {
                        panel.setVisibility(View.GONE);
                    }
                    ui.postDelayed(this, 1000L);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---- Ajustes generales: bloquear "System Directory" con 2 instancias ----
    private static final int SYSDIR_LOCK_TAG = 0x4d500015;

    private static boolean isSettingsScreen(Activity a) {
        String n = a.getClass().getName();
        return n.endsWith(".ui.Settings") || n.endsWith(".ui.SettingsB");
    }

    // ---- Ayuda: fila "Licencias y creditos" arriba de "Acerca de" (melonDS, SeedlessDS-Core, ENet) ----
    private static final String LICENSE_MARK = "Licencias y cr\u00E9ditos";
    private static final int LICENSE_ROW_ID = 0x4d500016;
    private static final String LICENSE_TEXT =
            "\u2022 Esta es una versi\u00F3n no oficial y modificada de DraStic, sin relaci\u00F3n con sus desarrolladores originales.\n\n"
            + "\u2022 El multijugador Wi-Fi local y la conexi\u00F3n WFC usan c\u00F3digo de melonDS (\u00A9 equipo de melonDS), "
            + "bajo la licencia GPL-3.0 o posterior.\n\n"
            + "\u2022 El n\u00FAcleo de emulaci\u00F3n es SeedlessDS-Core, bajo la licencia GPL-3.0 o posterior.\n\n"
            + "\u2022 La red usa ENet (\u00A9 Lee Salzman), licencia MIT.\n\n"
            + "• El Pokéwalker virtual (solo en 64 bits) usa código de silver115/WatermelonDS y silver115/melonDS-android (rama melonds-pokewalker), bajo la licencia GPL-3.0 o posterior. Se basa en la investigación pública de Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) y pret/pokeheartgold. Los nombres de Pokémon y objetos son datos de PokeAPI, licencia BSD-3-Clause.\n\n"
            + "\u2022 Este software se ofrece sin garant\u00EDa de ning\u00FAn tipo. Los textos completos de las licencias y el c\u00F3digo "
            + "fuente correspondiente se pueden solicitar al autor de esta versi\u00F3n.";

    // iconos de las filas de Ayuda (blancos, se tiñen con el color del texto)
    private static final String HELP_ICON_0 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAIK0lEQVR42u2dW6wdUxjHf2v23udU9CItQSKkVKXRooKgobTuigdx"
            + "ffREhEQjgkqkiSDEiwceCCKRkJC4UxWXNlopRZpGRKNNPLTaBy2N0O6zZzysb+WsrjOz98zee+2ZOTMrmZx9zpnLmu//3b9vra2i"
            + "KKIe+Y2gJkENQA1APfIbzT6uaQAdYB5wH3ArcCrQAlyDYv+u+pxjJIdyPhvmCa37K+s55twO8AewFXgV+NBivjBvAFRGI2wmfRHw"
            + "OrCghEz3BnA/8KfFTKUAwBB/KbABmAlMyEuoghM9sqQxAH4BrgN25Q1CWgCMaDeBLcDZQFvUTtmGmfdO4Iq8QQgycv8KIX6npMRH"
            + "5j0hdutz+dkREAoLgFExyxxxLrPz0SkCCFnd0JNLoO+zenPzgc/yAiHoY9LTaRgQTstLErICMB0SR5Hj/9uSsA44aZQgVBEAE8RF"
            + "MSAsAD4FThgVCFVKRRiC7wN2CxBxknCmqKORSEIVAdgFrAT2yPt3HBAmRglCFZNxsyQSvgbYGxOENQWEM4CP0TkvbyBUUQL+lvfe"
            + "BlwL7O8CwhIBYY78P8gbgOkQA5iovgX8CNwAHEgAoQNcAKwHjpPrghqA/r0fQ1iEw5vAN8DVliSEMTbhfEsShgpC1QsyBoQtwPUi"
            + "CUGCOjoP+AiYPUwQqqiCogQQNqNT1AdjJMGAsAxd0Jk5LBCqKAFBF0nYDKwSdRQkgHAJ8MGwQKgiAI0ekrBBXNQDXUC4TNTRwCBU"
            + "NReUxibcKOooCYRLgXeBcblnUAOQbnR62DMDwkYB4Z8uIKwE3hapivqxkVUMxA6nIJQB4SvxjrrZhFUCQkvOUTUAvT25NJJsQPga"
            + "uLKLTWgDNwEv9hMtV0kFmXddIAFVwGRHR9Jhat9bHXVk06ElINyFLvJnyhtVCQBD0HnAg/K5w2SNO+loC0E3StriUAwtDCgPZaXT"
            + "qFSQqUL5OFyC9XJBQ+Ax4DmRhnFRJWPyecw5TOriKOBLYLUFnE1HBVyMLuakdk2bfXBRlhE6ExzFCHswl+HW1cC96OJMaM0xirmf"
            + "8XCalgQEMXblaOB0dCuk8gFAVkKYSe6TiasEwrida93E2O4PNUQJxGiOiYqhBxcadTSOrgUPS8oVcEyWi3xJgHn5H4BHgO+Af4lv"
            + "oLWvUTEAuP61C1bTSqDNAJYDT4l66eabN+i/xynoYh+VTwDSEl8B24HL0QWQUY2D4pNvQqeZT0khCcNWjV7jgCjDJNYI8cd6uHrD"
            + "PsZFrz+RwefPbQxbAkxO5D90tUmJbh4lEdry3E2WTx5R0FS6LzdUFSDKbo8YeOV4YV4AUCn+H4oaOEsI0BzwpVTCs5P0d1Oeu5jJ"
            + "um5hC0k+uNRw3VoB4vCA94oS7E+SB3NYgqbHR6x6+vKCfABgos2lwPvoJqfmiIgwhi6gfwKcwwB5+qIa4SgDsCFwFfATsEMMs72w"
            + "zrirDYejox42xI0XQivVMQtYmCIQ82kDOj4BUBmlK5RnLBoxY4WUJNXuSwLcvMuovZE8iR8URQJ8RptFHIUxwlUdqh8tUQOQswT4"
            + "tgFmq4CAqaW8onJx5ES0XhdoND1zhHKeUQZboBzCZw3mCiEBZtL7gefRnQV/yd9aVsoiirkmSPCe3E05Qud8NzruWO/YtGKPuHeJ"
            + "0EnDDpOlyROBW4Cbfbq1PrwgQ5g9EohtL7Fefwt4El1USgtClDcAJvx/WIg/zpEp6aKqIXd+xh48im6+WkLv4o53ANK8REPSDl/I"
            + "ZNsUYF+eATSEQndDLKEAK2SyVMSmk4vb9EAjLxJgdxusAF6zVFDZfHrbEViegWFzBcDWnU8D35fYCBu1uQadUk+rfnLvijCcc7y4"
            + "n8+gV5606Z4XitvvTaUwbiqBcDYzhI5qjGt9sd3RCL0q8k45whSEjfoJ3HwFYubF54oklD3F4M2e+YyElZOKSOJkH60jqovbG6VU"
            + "IZHl1XlL1/jOBamYZ6hB9eaAMYsa8PqhXlfFJUqFGlVcJ+xT5UKBasI4urQKDFooI2y4oVFiyQlJX1KN+gHN9/qABrotfYfEAUGM"
            + "RxR18UJwfHjzux0j2DGDHU+oBG62219C62/KOi9A7wkxP+b/hQ/EsKLGNyWS3FlC7p+BXh35kgSVXtLRPrwg4/evB+4Q4g/SGeFe"
            + "m6ZFPct9k649hN4T4raUhnUkRXmV4Zy18rM1oCF2r41SHFnu2+3alqRT1jF1G5sk5sw1DjBhextdEVPkvD38gCkIEwlv8xUHDdvN"
            + "MrXaJnAs5a4L2Iu1F6bg7pGsD0jLOQp4QCYz4Xg/vY605w1yBDFHnC1oA+eiN3JKm5TLHQDTnn478AKTC5fDlPo77XmDHGkWfLfQ"
            + "u6G8Jx5RWlc096K8ATYC7hEv4leHg+xspRvAmBUtcQGcDVAvD0TFGMco5l5Yz7PnNwe96BqypaQLEQdg6c+5wIUlN8SBL63iOxXR"
            + "YOpu5WUywlm2WBhJKiLq80Wm2/cOFNYNrYdnAOp6wJBpVEtADUCtgmoVNNwR1gDkq3rqNWK1G1qPGoAagOqOCZ8A/E7dHdfLCO/O"
            + "YozTAmButp7qbD2QZZiNXH9Df0WWSuuOBhkeEKC/3OBbdHKtXdN9Cn2eRXdTpE4+9vOV5ovRW0LO5shyY9WGXT1rAO+g1xWn5v6s"
            + "NsA0Jm1HNyz9zOSmqVXV+WYH9pfRK2kyB2JZJMCVhNnA3YL6InTd1K6vQvxyIPclGo4exbEzdisiCTYorkUxyY4Fzr3t+SZtnxy3"
            + "eeBe9FedvIJu4LLn4RWAetRxQA1APWoApsf4H3n/mhshaF1mAAAAAElFTkSuQmCC";

    private static final String HELP_ICON_1 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAJgklEQVR42u2da6wkRRXHf909cxVBRGFd1BBAUEHksSs+cBUwgn7w"
            + "9WkxUdgoqNGgBhJMjCQqARNjgllWY3wQWElUHhuDGhGfEdeNBrJIJCaGCCzIZQVBWR5h997pbj/UOZmzTfd0zXCnu3q3K+nMnZ6Z"
            + "vtXnX/U/jzp1OsrznL611+JeBD0APQB9a68NpgAqM785G3gfcCqwGjgQSIBIvqffjeQ1l78T8z4378t+ExV+n5u+2PO22feZuUYE"
            + "pOZcXLhmVLhOVLhmXrh+AiwD/wb+AdwK/AL4j/k89RFs5KGE9WIR8DHgM8Cafuw+pz0E/Bj4JvCvwqCdGQAV/muA7wFnmpGQFUbp"
            + "/tjyEjp/HLgU+G7JTJsKABX+GcAW4DBgJBftdUc5GKmh9W8DF4ocsyoQqgDQ6bMGuA14sQh/0MvZC4gRMAS+A3xa5DbyBUBp5WDg"
            + "DuBYQTbpZTsTCBcBV1Up5jIA9ItXAxf0I/95gaBK+E3AXcIsqQ8FnQD8rWAq9m36psxxC/DeMsuoSpmebzR432ZvicjwPcDxZWZp"
            + "XOGcnR24p5wb5y2bZGUENAs+6BuKOA54XWAAZKKLUmMoxIUjMjc88nGCGmrarzN9QxFvABbkBuIABK96yPZlF/Bf4Fn5/EXAy4CX"
            + "FHRWbu6jLYcxNgP7hcDuOgCOqIiztEExKsxF4LfAH4G7gQcFhCX57gvEbF4NnAisA94hfycFKmirHQQcIvGjiQAsBMKZCbAd2AT8"
            + "VARe1XbL8agA9CP5/VuBjwMfNrO6rfBJXCbvuCa+0ZbwHwI+IQK8ToSfyA3E7B3ltIfe5ECutQ0XQFwL3GR+m7d0b8s+ALTFlSNj"
            + "M58qjqCeiwrKNa84VFmPDCAJ8HfgHOCjRghNK+nM1wxNWxL+QKjjA8AjZrqmM45YBSQ1M+MHAkTawmxPfCkoa2FqDnBBvw3GahnN"
            + "wYwdAjcD5xmvNA8NgKanZQLcA6w3SjKrsasTw/WJea2jz2UB4XrgK4xDxU1ZdrkPAHGDHQLYA3wIt5xXt4qk4ZHUcH1qXnOP/qte"
            + "uRz4K1MsH66QaV3riDVNPVfjIoWDGtpRcAbA6WIhHSnnF4GtwO8MhWU1wGfAZUJJTXvFEwHIGhoNiYz+Kz1oR0fpKcA1VK9JbwPO"
            + "BXbUgKBr3LcA/8Steczb8y/1xtvyA6wA7q8BQGPoa4Bfy6ulIEtF64DfAEd50FEsOuFPLRkfrSphHQlbjL1e9b0cOFS84VWGwweF"
            + "I5HQxLFibkaefbizTSukDSWcG+vj7irlZKgnxy1uHyEjdpLeWpCZcLo4c5lH/GexTQe0TStoD/BYDe1paGK9p4Vjzb21NYLNjVXU"
            + "pNUXTChiiMuoqwqOad9eARxTQ1VVs2Emy2SOtBuHAEBkQg9nycgoo5WBfLYeOMAobp/rR7jIqI/gVzVkfMRldNiWElaH6gsigCXT"
            + "wcQo1KNxWWbZFPQT4ULTWz2tmxManAHBmKEKwJFiNq4zgTM9ThMz9VDPmam5ODHwdVGuSY0vgCjspowPL084a3AWZMDJYovfDtwr"
            + "HT1aAMBT+WrEc4jLyfxyjfDVsXuL/P8sJACapiK9+TfLURwMcc1NaUhjGfgS8DXqI506m65oMBZU2kLIeIvNKM4LFsMk4Ss4A5k9"
            + "n5XXuozkoYC1QYyAJteKvXRAW4q5GGKOPChnN/BF0SG3y28zD+G/EZfH32TmR6kZ2sWcTx2xd+FyV+80NzeacPO6q2Ut8EtcFkVG"
            + "y/sbQlgRm0X4NwJvF+EPavqdGAvpHFx6yyqaz3vKygZIaFkRPsLfglvAeUbejyr6HDHOjjhIKOcG4KW0k3SWhWgFTdP5GBe6Pp+9"
            + "N95N8jNGuMTYjbjMtGyGkMbcFHCbCncWGzrCrWA9VWPjW9P2ctwOxuOMk9Ym53utiMUBjv5ERv+NHiM/Aw7Hpbi8k72319Ky8L0A"
            + "SAKlny24ZNyqtWO9uUOAXwEnMc6CCKF5x4JCa9rpP9fQh47+y0T4SwEJfyozNA+0j49O8HCVlg4GPiJADDswuDq13zf1uI8TcdHT"
            + "EDeQeydmhdomhSdU4Ed1wJnsHAA68l9LdWhasydOCdyZ7GQoQkf9RYyDaUPGgTs9dxguKSvv0szuQkfV6ToJlxV3oAhcE7KWgVfh"
            + "NmAcHjgAeRf9AGtingu8Tez8B+T8McD7gZcTxsbCSf6MFwBxwLM1A16NK4BR5bB1qg064AeUgTAyZp1GPUMvqeAdiggZAO3bQsUM"
            + "6FwBqa4BoAK+B7ci9oQo5bW4WgyYWRHi4OnseoDdBXkxrnzakvl8KCGIjbjd8iGCUApAKLskfTof4zZdf0tMT5tFNwI240rCPEtN"
            + "nbYAfJpOOWK6kPIzXN7/0AyU1AyYBdwOmY2UFEYKVQl3KRx9nQk5lNULVaCuxaW+J10ISYS0U76uj4s11KIc+yCwk/ZKEuxzoYhZ"
            + "+poHPps7BYBy+fE1M1SzHVbjYkKhzebO6gDt46cm9DsS5ZyJpTTNho6egjz6mOI23V3KuGKKbujQHKA9uFz/zxNmXGiZQrWsLukA"
            + "jQFdAXwDF37WDR2ZOF+fBH6OKwsWUkhC9dH/xHPvpCccGavmYlxS7h3Ak7iyyq8HXhloKEJjVNspSafpYixIsx/eVaKsY8LjfR08"
            + "t5Z9OOiAH1BsibH5c3ODIYajNYTyJC4l3guArlBSF0oq6/apzbhN6c/ZDtU/B2C+3D/AJZR9tcoz79L+gK4JX1/PExBKK8L0AKx8"
            + "Gxm5bsCV2KlMp+8paOWU7cjQzmO4p0z9kPEuHdq0gtJ9dGZFxvRVWf5EvPH7GC8WMQ0A8QqPjP3hIRA7cZv/rgH+YMzl2kWheZqh"
            + "tmr5zbjabJRwYVwAS8/FZoTZsENamKmxeW+9YGt15BWzvOq8LYVfNigz4GlcieV7cU8b2VX4rteK3LwoSHc0LuEe/Pb9/UAPJNMI"
            + "fp4zQGsB7RArYCv79kOA8sLMpC0AcmMF/F6Ev0h9PdD9uq1UVkRmwgNXAu9mXK+nF/6cZ4BSzh7cqtVmozzTXsTTA5DNIPyHcXUY"
            + "thnHI+vFOxsF+ThMlu+34srFbDN834czngcAdY6YrbewCbcwsqPn+5WjoNiDcp7GFc24qef7lQcgqhH+/bhantt7vm/GDLWF8W7D"
            + "FUra3vP9/AAoKlq17zfhnjH5cM/386WgvxQ+2yX2/fU93698q3qe8CW4MpA7gc8xrki4r8b1gwOgbwHogL71APQA9G3O7f+Uvr16"
            + "WMLg1AAAAABJRU5ErkJggg==";

    private static final String HELP_ICON_2 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAN8UlEQVR42u2deawddRXHPzP3vdKV8pCtLGpRZElrC7K4ICJRqFhQ"
            + "FEVagRoMLqQBtYaYgLgES4zVxK2CQVzQiIIWSioCKiotpBYQrYhAKwXKqyyttKUt7b1z/GPOyfsxzPK7c2fufbXvl0zue3Pnzvx+"
            + "5/s753d+Z5tARBhpvWvhCAlGABgBYKSNALDLtr5h3r/AObKaOMcIAB1yoxFbgFYJwjac3wsQDXcAgh6roaEerQxCTwT2AfYE+lO+"
            + "bwLrgWeADRkc1FAgohEAXkqUZuL8QcA04DhgKvBqYBIwkEF8F4TngbXAGmAlsAK4D3gsheNbw0lcdRMAEzEt59wxwLuBdwDTgXEF"
            + "cj5rjUhrW4EHgN8ANwN/TYiqYSGiugFA4IgZgP2Bs4CzFQC32exMLr5Fi3ByMTYuc69ZDvwC+BmwzgEi6iVH1A1AwyH8IcBcYLbK"
            + "dFeEBA6HVNXEIa6rbDwLXAd8G1iV0s//CwBCh71fCXwWmAOMd2Z60MV9iMsdxhmbgGuA+cDTDsdFOzsAfTqrG8A84BJdSHHOB/Su"
            + "mYprXLEW+BJwdaL/Ox0Arqyfpix+fIeElzYW4aBDIO4APgk80k1tqSoAXJHzMWCBajTtEt6V28mFtKi5C3jY5jMNiPXa/xuc38tw"
            + "B8AWsLHA94BzHII02iAeGddv0I3Wsyq3t+t141S07aNHmLI/aAcMt79fV9HZTEyuYQeAEf8AnTVvbGPWJ0UAwGbV3e8BlgEPA4O6"
            + "0cqSyxOAA4HD9PknAEcn7tvyBMI4sAHcBpypoNcGQicAGPEPBW4BXgvsKNi1JgdpbSnwY900PeFpmMvbSB0BnArMBN6WMcvzmo3j"
            + "br3H+tpUVREpczT08xAReVzitkOKW9P5e72ILBSRYxP3DkSkT58R6v9BRj/su1Cv70u59lgR+amIbHWe3fLoq41nuYjsofcKS9Ir"
            + "8yjzI+vEQSKy2pP4kUP8F0XkW/p7l5CNCgcYpoBxhIhcpX3xnTB2zV0iMsGZED0DwGbbHiLy95RZndbc2XariExPcFLlsyoFjIbz"
            + "/4kicr/Tt6ig/9v1c4nDnUEvAAicgdzkOYsMnBdE5OMJwgc1Ez6LKxCR0SKyoA2RZCBcqb/v6wUA9tArPIlv3/9TRI52iBB2mfBZ"
            + "6xciMktENnuAEDnjOTXlPrUDYA+b0SbxbxWRgQpnTVCRHA6c/hwnIoMe4tTE1dMisr/Tl47G5KOGmuq3u+roB6kKGOY4SPrUBv8B"
            + "Z+PUiQqXNGlXZUruV5Vzipoi9tV7hgWbtVuA06pQTUPPayLga2rZbHkQfwnwfh1cWAHxbdM2WvswJmF6KNt2aH9XAjNU38/bdJkn"
            + "byYwq83dfql9QMPRHIpEj7HvUhEZUxGLmqiZqIvmKl3QV+uCOCFxXdnDxNEJqiY3c7Sjlh5PqjbYkUj01RzuL5CRJh+fFJF9Ktq0"
            + "2CZrjIKa1paJyLiCzZrv0a+f53tMNvtufqcLss/sP9djgbLvTq5wwbV7zNN7b3OAbun/IiIXVfhMA+HagjFbHzaKyIGdcHuYI3cj"
            + "YBTwuYKFzuTgtWrAqsqhYXL4VP27zzGohfp/pPKYioxltr5dpBEVWeuB0WcC8JlO1qIw57zo4A5LMZ65RArVt/qpig1WBvrogn5O"
            + "rNBuHykhNwIXOgpA1oIswHlqDm+VASEsGPzcgoEZ8vPUZBzU4MCIPLSkKptx9BJgcc6kshCbAQ00oIxGFGYgG6lb8YScG1tHlwGL"
            + "SA+2qsrVmXe+Lv9yAFxeMLNtwp1bVt0OcwY22/OmV9LbVkdkha0F9+u6lkUHm5jTgCMTURelO98CdlNvUNY1tiasVCdKQH1xNc0e"
            + "AOBOxgUFnGYcckYZjgwz5Pp0YHKOycHk8vcdF2RdosdXu5EauADgTuAfBRoRwCllJmLW7HlnohPJgfYB21T2V6UCdsohdawFtgBf"
            + "nzNOo+EUNZNIO1yZdeGJOYOKHD/u4zU6rMWTsHUGedm4Fueo4oFjp3pDu31KA2BvFUF5IgrgV12Qwb6ztA4R5N5zJXGERlbool13"
            + "TBUAHEEcPJu1u7Od7h+6JH6khxwgjnp9T854rQ9HtkuTNACm5iBt51bpjOi1/O9GM+Ku8LjmdWq+iXwnRlqO2GEFMjFUraBFd8K6"
            + "i+KMWolNUafETgZwmYj7l8feyaL01qX0JzVNKg2AyR6s/UiX2B/dk+Q9Syp+ZitDy1qhmt/oFPFsxB6r3zdzJE5UBMB+Hh19bBiJ"
            + "iCoSOwJHfTyFODfN1cIiYA/P+3wU+FtCY9pOnKHzbx8OmJgz4+zcf2rUPJJEaRU8K3KIJx08C+AnxK7GMvYpO3dJxm82qc1oUdEi"
            + "PNrjwZu7OMNbBSLjFSqmopIqsYmFqQz5eZspR6uN/iaPHcS+g/k+WpBP8naziwAEOYQT4FXAz7XfUgIEu/+4BA2Sh6+5pZFymPNo"
            + "oq8tqCxR6iD8xpw+2ex9L3CjowKGbXKYWT7vph6zuj1jgQ8AL5ZUX+tYXM0YFhSAsAM4nThHYVRJTthGnDo76MzYqmxVfbq+eAHw"
            + "fA4n2LmBLnCCydwfaZ8aOUSxAKuZwE0lxJFxzRq9xwaqyZg04v8euCBNjKV1cIOHbr5fFzjAzACDxHlbbhGOPBBm6GwL2rRVmeP/"
            + "PuWEouf5TKA+4gz9M5TDxAcAHxVzchc1oAaxOfhChhzheSA0iTPxr3fGEbYxY/uB3xJHRpTd6ZvldK2Kxo1kWI3DNjdZgWOw65Yd"
            + "yGbSd5WNwwIQzFh4pmpH/SVA6AO+qc/sU85qh/gB8ALwHuKUq2zxmRIs9JGccG0L11srImMrCgtsN1BrlmdyhcX0L3aCpoISuRA3"
            + "t5FREzlhjaf7BIylnXxTwcAiPY6qK2/KI3Jtdpsg3KBJGWGbIIQa+rjcAwQ3h+B832i9tJMDIrIuMePT4iI/nYiz7zYI5ySCZYtA"
            + "+EGJCWPX7u8kIzYLnvP5dkIls764Pedhdu6OHnBAUhzN8eAEN0FwSok+myiaJiLPZYhnI/5Cp39BJ7Ghv8vRhEwTOR44uAMbTBX6"
            + "9Q9VZYT8ehL2/dQ2VVNXCXhANZqtznlhKKd4MfAJR3PyUl+zOnIb+UFGFjs0u8SAqgShXzWdsx3tKMrR4LaUtOIa4EsZClizagD9"
            + "amr+kKNq+t8/RwN4MEcbsnOPOckYgfQm6c5dmFvOOhU5C2MkIptEZL8ONTdX9K3SZPNbReSAsuI47yGXF6z8JlcvqDJrsEPCnKEZ"
            + "NGltTkX9NCKPEZF9U7J5Ok7SMzaaDDykLBbkbDie0I3ZVnpbQNU2YNOALxPXiOgHVgOXAb+muhgmd4fcUVmbrCxJe8Ai3c01Myyg"
            + "dv5S4Aq6XG2qgDCTiJP5HqeesjOV1BMqAuDtasmLcnwHotvu15OfVdKtFqaYSXpWlK+sFmQOhDvVSZEVdGoWwwnEBfDsnr2sCRc5"
            + "4jGk3sjt2gBwXX5XFBDUPEgnEeeTNRkeNamFconcQULNrNftV5ApbyDcBbyZ7MRkV/8+CfjTMFgPOl1D3HO1FXf1ASAijvq9h/wa"
            + "bMb263SXvHo4y96csY7SHfNY4FF1CEE9+W+FO1hzLNwLfKWAoMYtk4jrLhzCy2vCDcfmVlifpSaHFcrFD6lPYDydl0Xw3gln7YxH"
            + "eRZpsu/WiMihid3qcDvcYk6XpZjcrf1RN149q5hlnXyLQ+TIA4SnROStPSzS5Fs36BtOv1sJICwjf27VxZryrKFZvtmlqukUxc4Y"
            + "S09Sy+pcx0LYNwxkvYnSAeJq6hczlOsWJsSThai8rxY3bEmby8KEHdynXtx1IrJ3isuvW0fSefQuEXnUswpMJCL31uGCbdeMbJxw"
            + "IXHRov4Ch7UtzC01467g5ZV169a3Q8eH0SQOZbyGOBP+NR6Kgml3K2sxvXdYRuYuT05ILtzLtDZPUiZXsU4EiQJ9dhwoIl9UE7Jb"
            + "8aSIg82kPa0OD2CnJtkBEbm7RNSAtUUi8kEtyJRWp6iRUsA1ebhFWxsZQQZXO4T3KbUpCd/CWXW5XzspXWwblwnEMZknM1QCLPDY"
            + "X7is/CRxcO1iFVPPdyhyDieOkDuLl74mxbeutYnHLcR175bUtanstHi3gdBHnDU/x9ESimSla75wzRuDxOF8y4lz0dYATxHXc9vu"
            + "GApHKfh7qe/icLXIHkWc59ZIPMfXSGi2rGeI6979uU6zShXl691ItUvVGUKbRjlxCJsG3Bbgv2r2flHvO14B2D2DsM2c+2VxpfnB"
            + "VwAfJk7Mq9WmVdULHNyykjOA7zAUMdGu5pB8iUPoKdKihDm8zAsc0L7PIw6mrd2WVfU7ZKzDewJfBc53ZGonL+2RDO9TpzWDXOvu"
            + "GuLyYzcmxCs7EwBJk+5pasSbUhEQVfkJ3BnfBK4CvkD8lo6uvlusrtdYuSJpNHFdtYsZSgJ3MxuDLhE9+U6xJnEyx3y19tIL83k3"
            + "X+Q2RnfDFyRUw1YCtDqJDkMvcruWOJ8XevhGvV68ytC8ZucRl6TcK0Uup73OMCnrJfG3GxKT1PWbqtb+kjhxYzChHPQsiKCbL/NM"
            + "A2JvBWMmscvzYM+Z7SO2BlWdvF0tsg8mOHOXeZlnlmgiAcZuukZM1+Nw4hd/7qU6/266+XJn9TbigLDnlOAP6+btL/q5KcXztcu+"
            + "zjaPK8hZ/MYTJ1HbZ79eu4U4Y3+zbtCyqhoGjLzQ2RuMICGX2yGau+stG5KySwOQBQo5my3J+HunacM9YmGnJ7AP2460EQBGABhp"
            + "IwDsmu1/PILk4BNWfJkAAAAASUVORK5CYII=";

    private static final String HELP_ICON_3 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAONUlEQVR42u2dd5DdVRXHP6/sbhokhCC9JREQkY4oiA1jAuKABQYk"
            + "g45IM4IzioUJqAhSHMLIWHCEGWmDgDAOI9KlqDSN9N5BIAzBFJCQ7CvHP+45s2dvfr+37719v1eWvTN33u7v/cr9nXNP+55z78uJ"
            + "COOtcy0/ToJxBowzYLx1rhWbvC4HmPHYDzgC2AVY132fS7gm/tvuY93/H5+XdB87twqsBB4FLgaucxOs2s0MyDVhhI24ReB84Otd"
            + "+F6XA8cDy4ACUBlLDLBZdRVwsHu5blBn4sbysErna93MhEYZYC9yCHAlUFJJyHXZe5WAPuBxYE43MyHfxAzLASeoFOS7kPgo8cvA"
            + "9sBtwNZK/EIvS4AZyBnAc2pwpUsZYK2sEvoi8EngpW6ThEYkwAg9FZjYQ15eGdgKuBnYotskoRnDmesBwkvEhAqwDXALsEk3MSHf"
            + "5DXdzoRcxISCSsI2wI3Aht3ChGYloNsZ8IKOsZqgjj6kkrBxNzChGQZUo9nVTc2M68nAT/T9yilMuBXYrNNMaIYB0sUMsHH1A6cC"
            + "v3JEj5mwPXATsFEnmTDWJCDnGJFXOOLXIzDhZmDTTjFhrKKhVe39wLeARTWY0FGbMNaMsCRIQgE4EfiZEr2UwIQPADcA67ebCWM9"
            + "H2BQdVEN8wUKUyQxYSfgemB6O5nwXkjIiCPo0cBvGcKKYiZ8WOOEGe1iwlhlQCFFEvLAcSN4R3uod7RBO5jwXmGAd58L6h3VMsy7"
            + "KhPep0zIdxMDujkOSMKCkiTBDHMtSdhFDfM0MkR9iy18ubTIVDKcPGkTaGINb80z4Xg9ZwFD0HUsCVcD89x10mkJqAeME6cKihn1"
            + "PGvj+jauL+sYLGNXiLq9g8UJF+p5MXZUAvYFfpiVKmokIWO54PcTUn3FFNH0x/4KLHEDlxrxRDUigM24XML1k9RYbumMq79PHjgH"
            + "+BHwbp3vdybwAxdFe3W7ioCkLmFtpLXtKqiWBPgBHw5cm6GenwKcCxwVMcEmyonAF4DFwBrHyDxDWbGynltWaahGBtwQ1SnAXOAi"
            + "hqDtjjFgJAigAHxPid9HY3U59Rg6k7D/qV+/s0qDdxmNCbO0j9agixrli7rFCEvK8QKwnFCXY7Msq8Ioi2j/qAyQFJVZbYD5hRrf"
            + "rduEE5IJAyo1GGAzc42elyVmZLp6eZOeUjPSTavfqZVW3VdNbOB0bS6jXlCibN7h2KLtDMjVOF5VH/zHzrhJRn0NocrhGKf+eq4V"
            + "m2RArgYEUAWOVKKcqyoiKYDJJdwvza2VyC0d0CDpHEKCvdqrsEqxhRLgpUqAbxAKd992xJcU4tfDgKpjQL+6hkR+ezvwpY4b4XqZ"
            + "ZG7h1IyeUW0zoNg1WFAjMyZL0K7dKke6hQGNpCR7oYqu5xhQLxzdSBDUrErohOeT6wYG1EP8fBvURDu9n66RgHoj1FcIq2hei2Zq"
            + "LEF55zlVUlRdxdmVHDAB+BTwCRpLltTC9O15bbUtrVZBNiMfJCwPej3DsZ9KqHQ4bQRJMFVYqFNt2URohwRnJgEnKPEHyG4xRBU4"
            + "Hfi0SkOcQK8m4EGvA08RineXaTTdTyhFmUnIdWzi6FJJiGG6lgEeHHtc/x7M0BXt0xl9lzJAIjVjzHiUAI3fCDxCWM6a1tYl1AfN"
            + "A74EbMsQqtszbugE7TnWLhHPItibnqACC8BDwFnANQwvxOpjCKoWN04B3gL+rv10QgnLdwi1oz0BxlUIYNwx+neF7MC4QULZyEHR"
            + "+wwCCwlFVlcQAMEBN+6Sqp6SflfSazyTBgipzHMJiZhLslJFWYFxp+g5v1Fda96Fn21Jhr0SnRvPULMnk1VVLFKdbctSXwS+Atyj"
            + "5/UrcdeoVH4c2BvYTmf1JL32DeBJ4A5VaSscI5YCX1Vm02qb1kxSflvgMQc11FJHbwH/ZXglQpp/7cG2fATOmZtqudhJjiBWTvK0"
            + "6u4XGEqFVgh1PccBXyMk1kdqSwgZvfOA/zhbko0zISL19rx+biMiJQmtKumtLNm2qhvHEhGZqePrE5Gc/n24iLzgrqnoNSUdn+8l"
            + "/d7aUhE51r1/oQFa1d2zLE8vMBxGbmX3sPZqQh3Q8wwV3Qrwc+AywhLVsjPQvq7IZ9eKkaTNIOyFcSkB+s4kxdqMDSg0CMZlBciZ"
            + "33+c6u1+F0BdoUwxohUbGJudbzZnvqrdeepit3QHliwjPUtJjqZXRiD+XYSa/6LT+b9Q4g862xOPSwir5g9wBruawogSoerissgp"
            + "6GobUGmxrk+7/1wdU79+7q/HB2uMzWzTfL3mo3purTEP6ueCVtuDZryg2Rrp9lG7NPFRBePeSJiFPs3oZ5yfYdM1wp0TPcd0+SOE"
            + "oixrExWDmkV6mtK8rKfVjbV44hbgM6SvB7Dxvg18UAHG1gSZTUjAbDcjqimz61YRmdyiWbIgmqEmfQv1+wn6eWyC91VxHk5JRFbr"
            + "8SP1mgH9nKvH10RekpcKe+75rZSCVjOgqgPf0b1gcRTdXvJOR9yq9t30u6J+3u2eX6u9KiKT1FXN6XsVReSBOlRhVUSWi8j6+szc"
            + "aBnQyoSMqYkVGsDkWgDG9enngxrFmop4WVVcTo311oQylRjPf1b7MuBNjWpvJBQPe5VXJmxCdTBhueo0dUNna/dQyzRgL+DPJJfI"
            + "dxyOnqx+88oWDNBeetOI+U8qvGD1obtF0HcBeIChot2k+0rk/TwDnJFw7m0O7jZb8DFlQK6b3FAj1gTgu7SmMm4Q2BPYP4KYn3eE"
            + "RnF8L4VCWPO7nsN0ilGwlUQLO2dAj21I2E/COwc5wgr7lgBzrS7MMjDu2/pC56kXFINxtQA5O3eCJlsWqYfjPY4V0bWbJXhrWwC3"
            + "A4c67KoyQtxia4rXEBZ/XK/MrUbSPL3TDMiNIFVCWH91tAPjvH5OY4B/xgCwTpTsqaYAY/0pLvMOwD8UIb2hjijWdlfZTfMIW6a4"
            + "pi0LxLIoTfTqaEDh4tHADUko6jrR/8tTiGlG81rgi4QNXdMkIe/0+3WEir60uGBpqxiRJRThwbhmbUCMO9nfW0RS81yNMViu4PAR"
            + "iGYM+LwSf5DkBd+oSmsJA5qRgEaWarYajLN7zda/LYv1cGSUkzye+xOOFxIQ1ntJL3e35z/USTCuk4u0jQAzVbUZtHC/JmLSQLWc"
            + "m7VeOsusvTDvCXdMovcuKPx9b8qzukoFZcWAimbE9nHGeo0azRifEaeGnnIzvkLYKWu+YkcVp+9fAl5NmGx235sY2n+0Iwzo9I5Z"
            + "9uzDojTlL4F3Ij/fPp9WO2HGd4GqkUs1YDtDmVohJOMX15jhZ3c6JTlTQauRUpJZpiJFRFaJyFaKx/Tp2E6L4OOqw392FJHPKmYU"
            + "A2wiIo+LyCEisrmI3BsBe3beJb0AR7ejWSJ+EWFBdp/O3n7gbkIpSclhSR7Gjt3buJDrHYVT4mc9D+yuEEvLNizp1e1qTP9+k7Dn"
            + "W0nfZTWhTugphu+MJU41VSP3NvaGJjviGvGXahyxvNWOSK8yIOeSMH9g+F5vLyt49jeGylOqEcyRRgvPpIoS/xm930OtMrxjgQE4"
            + "j2drDZzEAWpLCHs7/J7h65UtzxwHh0bwspOwAuE3EvZSF7av1TBEL8YBSTDFSaqfLYFeVmKtJqzSnAP8heFb18TAoDHJfoziDo2I"
            + "DyXkEUydtbxItxkjPEuDlU4aYVM3i3WG2qz+PiEP/WI061EI+SDC7wjMUkTTmLaUkLi5W/38xRFSUCbkJE4irEd4gw7mhDvthorL"
            + "1+7pxneYfveaiBzhjvc7NxWXKp0hIhtqerEYfV90lRaIyMEi8ore//JO5YQt/7meiCzrIAPMN7/YTYxpSiCfD/6TiOyQQPh+N5n8"
            + "u/VHREdEdheRq9w9beLNaxUTGr3ABn5HnQnwVreK9jdFZCM3nkUuYPLjWi0iV4rIgcqkpEkVJ9anan3Rla4qouIqM6oatA0oA3Lt"
            + "CsRwWPoBhJxou39FyXT/UYR93nKEOp1/s3YFdozlvw7cB/yLUDRwHSFZD6EmaA9C6fouUQ4jvo/FBqcQFnGM7jdpmuCazbpzoirl"
            + "coa94sT/lqgc5fYa1djVhPoeEZEVqkrtXa5OkLRyioo1SVil9jCXoNIyU0Emtqb7zozwlHa07Z3Yz2+gFL6qKqkkIudFhVlz9B6D"
            + "dZZV2vOujiZD5iooKdGxg4bpexKqEOIQP/69SEj/zci8E3OJXMm8qg0T+3U0QNqY+ndMMbd5b3U5bX/QAb3XLOpf/G2qaS7hNwia"
            + "U0WjtOJ5yWDRwgjdXMqzExDNembtXZHasNl7VoP3M4P8hIhM1Ps1bJBHC0X4RQ/5KLIc7ZZkSfewBRjbMfRrfo3uF/G7SGIsmLpU"
            + "711oIDCt6FgW0uS2CaNRQZ1CQSuEep39qH93c1M9Kwl1PksZXhpjUf6dmmmrNnBfKyDbUYG7hlRRvgeJf6ASf9DZi3oWdKCY0NKE"
            + "fK/R4YIRXOp40Ynf9PWnWWNB3QA/9ynWv1UdajHp2L6EWs94lpo0TNX7J+1DVw/utbPC1nUvYyr2yOwXl5C/QZMwb+v/q1S1rCCU"
            + "KB4WEc/+fkxVTC5BUkRpsVLBvONT7nGf9mk66ydpn6iZtBXt9oK6sV8TeTP2efIIPrt5Rbs6D8cvh3ouBc6gnVBEN7R8gmryhnQK"
            + "8E/ComzLGZQUsnh2BPVgquge4COq3+0Z++jx/kiCJMEoj+mMmF8vXHHd8r8rNZHyriPKrXUQH+f5XOAMfIFQbn+PqqnB6LlJ65ff"
            + "0yqoGOUHREQ+VydkYOjoFC1lERG5cLRww1hTQfU6F2XCSvedNAtWqjOlah7SQk1n7q/pzUx+O2esMqAnDdp4G2fAOAPGW5vb/wEC"
            + "68q81+E01wAAAABJRU5ErkJggg==";

    private static final String HELP_ICON_4 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAOaUlEQVR42u2deaxdVRWHv3Pve4VW276CDLW0VKHSUgRkKAVlKsWA"
            + "CERQS9VA1CiIgJFIICQqMQEMCAYTQE0cEHAAlTFOWC2CgMWhQBlkaGmhVKADtrTQvnfP8o+9Vt72eIZ97j13aH07OXl5995z9t7r"
            + "t6a919rrRCLCSOteq42QYASAEQBGWvdaXw8xQg2I9fLbdsBuwGT9OwkYn8E8rwOvACuBl4AVwJqMeQvQ6PbEoy4a4UiJKAmi7wK8"
            + "BzgYOADYG3g78NaSzx8C1gLPAo8ADwKLgGcS/fVlAL/NAhABdSWQtT2BD+h1CDCQcW+sgBU9365kawD/BO4Bfgo85H1XT2GGbQqA"
            + "JOHHAicCHwfmANsnCB0niBmV7E8SoFn/fvsb8DO9VnQDiE4BUPf07c7AZ4FPA1MTKsPUUtSmcYhHXN/+rQduAa4FFntjDpG4ngag"
            + "5k16ADgbOE/1PB4o7SR6XosTYAwCPwQuB5alMM9WBYANPALOAi4Edve4vdZDbrBJhamofwPfBK4ENrVTGtoBgOnrGNgH+BZwtEf4"
            + "epPcLokrxAg300/DA2IJcL4abTxXuWcB8Ad4norymCY5PvaIXW+BmOKpuKgE2A1PNV0NXAxsrlolVQmADWwCcD0wL4WjQnVyGsHX"
            + "AC8Ay4FVajgHvb7fAuygC7apwESgP2VtUIYRYo+x/gKcDjytwAz1EgA2oBnAz3XxVEbdxB6nW1upbuIf1V9/JmNVm9bG6OJtJnAk"
            + "cBSwr/f8tP6KFnV92v/HgN9VBUIVANhADgd+AezkDbgMh6EcfitwlxJ/Q4akRQFuZrLN1IXePODADJ0fYhsawJnA9yoBQURaufr0"
            + "74kisklcG5LiFid+95CIfEpExieeX9c+6iISlRhXJCI1737/u5qIHC8it+k4bMyNgHE3vN+dn6BBU1cVxD/FI2bIJHzCLxaRU1Oe"
            + "W5bgIVcthVizROTOjLGFMM8FrYLQKvGPEJHNOqhGiYGvE5EvisioBLdXTfQs6ajrZZ99QkSWeyDEJeZydisgNDMBG/j+IrI2kPMb"
            + "3qRuF5E9Up7XjaumFyKys4jclBhzKAgfbhaEZgaMiOwmIisDB2qDHFSu96Uo6iLx0yQatUUbAlWS2YQ3ROSgZhiqjBfkb5TdCxwW"
            + "4O2Y57Ba3bd7urXtW2J+DeAg3Zx7R4k5Pg/M0rlGwfNrgkuu8Dg6hPOfE5EZVXgMGR6SXbWKpWGSiDwcOFf7/tdl7VlZvX+s12Ec"
            + "QPxnRGT3iolfy5lcVBEQNt/xIrKwJAjnlFFFISrI9lAGgEd1hSk5y/lYv3tRV6DPVbh09/dhDgH2B0bpCvUR4PEKt5DtGWOBhRoe"
            + "zVu0mVrdpKvu5UGqqAQ3XBfACeaOblAvqUrOr3uu78IMDvyNiOxToXdV99TRigCnwyT/jtAxhA7gQH14no/su2UntUHtICLzvT5i"
            + "Jfpgwlt5TUSOTtxXBQiHqLczFKh+jw8BIVTfLgxwy+y7S9rE+bM82zNYoIfXi8jMCm2CzeWMADrYmudREekvsFmETPyUEsR/2NuD"
            + "iSo2uveWNIZ3VygFPgi3lKDH6UXMmGeELbjyADA7EbJLMz5D+rvFFUaO7Dl7A48FBlVsQlt0e3xZReMxp2OiGvuxOeOxjI4n1VEY"
            + "Soztfx6a5gHEuiCZXbB3bsB8TYnfV+EiyyY3vQQRzfPYztt2riL2bERdCXylYDw+47w/z2ssGti5Ba6UuZxPagC7VnEGgQEwromA"
            + "uGiUrOosijpwncYriuYrSkOyxl/L+Kyh/v6pnkRkdRABl2p4sNamPJrXmogJR3pf1dkTFiH7coFKNJodC+yXpcJrOaB8SDmokaPn"
            + "6hoqvFV/U3X+jD1vkS5wogCAjSk2AQ8nnlPVmGrAb3VcefO2385LSHQuAKZuPhIYTrxODV69Ddxvtucl4CYd72DBPSaJ39f72jEu"
            + "0/HXFEim0feELHWV5QVNBZ5SQyYpnYgn4nvhUsIrz5lJTGJAd2H38YhcS8mo6NexH6qZE9IGACIv+P84LuEszmBo6//dwBOhRniO"
            + "Ej9L/RiSdyrx623cXrYMhrXqUfxBiVxPJGDV9fM/A8d5+r8dNskkcyNwc0IjZKmhY8p4QXMKBm/33ULzGWhlJ1zTfKC5uOTeBxWU"
            + "LcA64D79/EjdCKvR3piD0eb2wBSXI0PTUkbhUvKmZYiVffay/mZDoHGsSvT9fnbCnZZZr5KY1NGdGE9dd4lnFNDrOVWfbxZJwJ7A"
            + "lCyr7U3sXiV+vUPE922PqZ9XcSdgXkl83qlom513+FWOGjIaT1aGLVRBB6j+jwtUy+9zQGo3CA0PjJonGY0OMoOvhhYUqPRYNcu+"
            + "yS/SYp0zC/S/6brFBcanKg+o1gJInQJgCfAGMDrHa0RVUCEA7wxQAesYPsDQTo7r2uG5kgD8CxcBnJYBgP3/rhAAJueoFnv4ywpC"
            + "Ozk/VpE9WcXXn3CUMMj+mYR+3Zv6UQcYRLzF4QoPgKw2OQSAHQoAQAFotMnbMML24w7PTW/iGVuAO7w9pHaCYHRalQN4lKBtLgAh"
            + "53HXtNkAi3L9BNyhiDjh5RSpyNfp3CF0G8/qgN+OD/GCxgTovA0dcDU3e9sho3HHWPuVsEVXJ11Ra68HgLR9iASMCuDuwQ64oEO4"
            + "Hdn36jh3BL6qelQK+u60O4p6QUWtPwSAMmLXbu9iHXC39/n+wDn89/mtrPs7LQGDzdCtL4PzKOCyvg54GHgLrb4Aone79QVKdaEN"
            + "eCMAwbEdXvU2GD5zVkaCOtnGBoznzRAAXgvobKcOrILTJlAGgE6DsGvAb9aHALA6wJ+dRHawppdWqJ1otuUxLWD9tCYEgBUBAEz0"
            + "pKAXW9TBfkTdy8kBfa8MAWBpQIejGd6yHil75irA7BIgActCAHisAEkTuYM7yG1RCVePDjKG9bG3SkHWFr59tiRkkIvVE6oVqKG5"
            + "HTbEqW5cDmE6yRhHFdDCNuz+GgLAMlxMNcsO2D2zcZkKMb1piDsxJktaODZA/azC5VAVAjCIi3FmIWr7LG/TbYKohHtYlcj3QjMN"
            + "MR23bZ6V/xl76mdj6IQWFnRuDz2twz53fw+pID/pqo/sFB6jzX1lOGqBt/RPI27d63zHnM6r9utH9ZCkJDMIi3JEF4QONMJlGiwp"
            + "WA9YbaCTSq5St5YFVl6zTJDD1RvMOjth9nEp7hBhEACW5XZboJdzLsORsXaLfagX1KD9QXkBLiI/4ma0uxMXpesLAcBuupnhEl1Z"
            + "aqiBq3I7P4cLutHaWW7S5n0oLgUyb97GzDdlSXAWAHVVQ3eRn35t6F+GC2W2QwqS+Z/N3NeO9nXyz0MYzR4g5zBHkbG6tuB3pnqm"
            + "ABe0QQpsgkPe31Dib2E4MFMVEMb9HwWOoLjaVgR8N4+GtRz0asCfcMXq8qTAkL0QdxJkqEIvxM56jcNlFEwNWGSJSqOdK6tX5Cqb"
            + "tI8HriJ/J9jyQVepLc2kX62gwxi4omDCxl3bAT/Qv61ynN1/Ja7Y9uO4AP3cAo/L+hyNy119Sq8FuC30VlbIps+vwpXRj3PoZ+Bc"
            + "jQvWZ+fPBpzRrXtVQ4YCzuder/f2t1DRChEZ0FPvafV58q6s6l3zWzhA3sxB7aUiMqbooHYtgBMb6m4VNSvIcRauMPdgiZVr6IKq"
            + "FnBFZJ9UaabZvGYB3yngfN/3vwR3Ti334GJItRQzPD/RrYe8AkbiuYCnqBfVTKUUUxOX4wo91RIGNUnQKAWk2FsPPA18EpfDWQYM"
            + "m/tk4H51NuIC21lX9Xc0Acd2QwCwye+KixVMKNDx/kn1D+LS2Pspt5fvt9HeXotk6No0KfED+lta8Hgmqg2ZEaD3Y107Hai2pzh1"
            + "s2TBjPmB9RoaXtGMWS3YhKrqPEQla1eYzt9RRP5RskZFqXqizRiim0uCsEZE5rZQmjKq4GpmnlO1rmlI8T77/n6vJGZUNQBW+mWC"
            + "iCwrUVXQfndej5SqDClhOUdEXiwxx1hEXlXQSklusyphvyZrht4oIjt4INR6gPBRQl18ySN6EfFjr+zx3GaYq9XSYZsTBA4pcvq0"
            + "iBzXA/VDowSx9tCqh1KiErCp4c90qnBrUk/OK1HuN8lRN4rI9ASw9S5w/Gjl+rWBFSGtbamiQlgVFaTOSaksHqqSNorIN0RkSsqz"
            + "axVKRlq96LqInCYijzVRvNs4/5puFe9OgnC2R9QQECSl0N4NInJMToHWugdKVOAx+aXrk3Zmkoh8XkT+nhhLHEh8m9+lVRQdr/IF"
            + "Difoanks4S9wkJQt7EXAL3Xx82jOIiq5GMzb8Zyk4cOTNYgykAg+heze+lvPX8C9nKjltytV/QqTg3GvMJlCuVeYiLfK9H//rALy"
            + "AK7SyPO4BNf1OVkTA7hiU9NwBzoO05XpuAQxoxLb5sZQm4AzdI5Zq/OuAOCDMBm4geFXV5V5iY9xZZwhQYMKwGolhgVdarizbWMZ"
            + "rh+RFaEqk7LiS8gTup+0iB58iU9y/6SGK+l1saaSNPv+sDhBhDKBnrRyBmUC7v6JnG9rwGl9lcRvBwD+5p3g6k5cA7zPE+Vm3wnm"
            + "b/Sl6fsowzaUbb7ELsW9yO2ORAiWXgYgqZLquIN1FzF8iqRVINqRYuI7A5s0Hn4Z7sTQVvUqw7SgPbj8+fOBzzF8nqrXXuYpuPcM"
            + "X0q1ldi7BkBSGsDVIzoTV0lwcsLT6OTrbH0J3KCezfUMV1rcJl5nm9TRfoRoAPditTPUY+rPMKDtfKHzEuDHei1PrAm2qRc6p0Ws"
            + "fE9iL4ZfaT6b9HoVIW9SpQCwQVUtC3G13u73GGKbf6V5lkQkxXySLugOxeUZ7anGu2wZYlszLNVQ6n24HKdnU9Rj1+oSdRMAMgLp"
            + "cUpMeBLujUZTdKE1LmNNsBFXP+5FvV7AVVZMs0nSCR2/tQDwf9tGjpiOADACwEjrYvsPeQNKPkxh+eMAAAAASUVORK5CYII=";

    /** Icono de "Buscar actualizaciones" (flecha de descarga dentro de un circulo). */
    private static final String HELP_ICON_5 =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAOWUlEQVR42u2de7BVVR3HP3ufS4CIoCIqj0QMNRVtNLPAEjG1nEyt"
            + "fIeV+Zg0s5i0ycysxikzx2y0mrHJNM1JUyfzgaEhqQmab4IcAxQE1AB5JAL33vPrj/1b3d9s9mPtffY551Jnzew5956z915r/b6/"
            + "11rrt34rEBE6pX0l7JCgA0AHgE7pANABoFPaU7raXH9gmKA39tsQYAKwN7A/sDuwKzAC2B4YpO0PgTqwEVgLrALeBF4GXgTm6/V2"
            + "rN6aPldvKwHa5IaGevWY7wYroacAk4H9gFHAwAbr6gVeBZ4GZgMPA/8wv9cAaRcQrQYgVO5z3D4AOAz4NHAksEfCM3UlkOPcpE/M"
            + "PRK7P65me4C5wJ3AXQqOVcf1/0UA4oQfB5wOnArsGyNir95rr0aKxECpmd/WKBA/A54xv1vQt2oAHAc6wu8LXACcAgwzBKqncGsz"
            + "ilU3NcP1dwBXAs+a33q3ZgBsB8YD3wCmqa53qiAsSXSJfVJSWhwYDohNKg1XqDFvujQ0AwDL9YOArwFfB3YwRjH0JJbEONYHMDFE"
            + "CwrU1WuAWAxcCPzRPCtbAwChIdZU4GrgfYbjax7EsHaglnLPRmCdupaintJQYLsM4uIBhqvbuec/Ai4xTFPvzwDUDBddoSrHl+OT"
            + "9DLAv9WffxaYB7wELFXjuUGBEPWmtlG7MlqN/ETgELU7Q2NeUJ4kWYm7H/gs8Jb2QfojAF3asXHAjerLO/URFtDB6CDqIeAedRdf"
            + "abBt4xSITwFHG+Pf62H4uxXcp4GPAysrV0ci0ujVpZ9TRGSZRKVb8kuP+bsuIg+IyOkiMiKhjprWUxORUK8g4Qpj9wax94wWkeki"
            + "siClHUlls37+Xt8RVkCz/16NvqCmnyeLyDueHepVgrvO3SQiBye8t1ZRZ8OEdw0SkbNF5GXDAL0p7XW/bRCRXasGoQrOPydGXF+u"
            + "v11EDkogVFAlh8WuwLQbERkmIleZdvekAOCY5b39BQDXibMM4bOIbznsRRE5JsbtYROJngZEzfw/RUReMuqzHmOaXhF5TUS2Mc+3"
            + "DQBH/GkJKiVN5bjyExEZ0kbCZwGxo4jcGyO8lYjpMbXbFgBqhmM2eRDfdWCViHwm4T395bLt+aGIrDd9WCcilzfDAItIITfUDUR2"
            + "B/4K7KL/p7lxPeqe/h04WT+71P3rj6EY1sd344gAeA5YkjIGsBOGpaa0fQFw/nINeBT4QGzonjasf1T975VmrNDfS9IkXNJ3SSPj"
            + "MDbzWtmKmJvbuVKJ35PxrPttNnAssF47UAXxi84FlV3ACWNzQGnED4EDdaS92Awa/UfMBfTjR1Tf92Tofafz56qLV6W+D5t8fxHD"
            + "7ejxpOn7ehH5tYgMNwPDhm2A028Dgb8B+2Tofff9EmASsKzCOXXHcaOBT+hSZRAT+UCnk+cB9+k0QtVzN64/71c7OCBhyuUhnbbw"
            + "k0RP7r80Z5Tr/PxNIvLBmLtaFeefKCJvil+ZKyLjmiAJ7l13aT2bYjRw/3/TV/rzKgtEZKyIrM0ZbDlgLmwS8SeaOZnNOlhKu9x9"
            + "c0TkXaYfVamewSKyMGX6wqnoDSKyjw8DhB5u2cU6z542s+k8nhnAtcbVrGp9AeCLKu5udrIr4xqg9R8CfCjHVS7jqnbrVHja7y7C"
            + "4xqfVbrQw+f/fEYnnO5dB5yXEMVQxfotwFhTV5GF+HEJ0RONtMV5c/foO+sZduIo9QKz3PVMAAQ4B9jWLJqnGd6r1A3ralJYR70E"
            + "EYMmLKq7NYSrPforwGVmXTnwBSBQlIfqShA5Xs9SVT1hE6MIag2qsCojKkJgtTJn2qDLEf0glQJJ60OY0dlPAmPMwCRN/Vyjg63K"
            + "l+v6aXEq5SHgdx6u9kVZ68lhxnroGRkEdcuIK3QJMqC5EWX9DVjHfN9WgxwmtNFJwSR1COpJUpAGwBjg0Iw1U0fsW3SBPGwykWot"
            + "fs7HJoXAP4GbMxjQfTetqI48TKMMelOMR03dsZtbpHqCCr2ZqqXgp8DmFFqGRp0PTVJVaQBMzRB9B8ocHfZD8wNapaQqama7nGez"
            + "AJiV4nXZKZRDfSWgS2c8yTC+qC/cTDGvwgYELZDMQDVBFlBCFBLjBcAEolhOMtRPL1GcfasMZH9SPUnEnaGuaS2BHm5qe5IvAPup"
            + "/k8aPLjvFhGtcLVC/fTnYscFT6TQIzCM/W4fACZ66NTn1fDUWiQB0uLnig72AqLVv6Q6nZMyXJk7F4A9PRr/Yj9XDa2WAiFaL8mz"
            + "m/v6ADA2g7juuxdaPEAKWvxcGSlbSBStnTQmcv/v5QPADhmNd/cv6zD+FsR9nSiwOE0NYZybTAC2yxl4bNa5n1ZKgPRzAAKiUPlV"
            + "OZI40geAoTkVrieKle/vhGlHWZNDl+FJg654GZKjP3tUClqh291AJyyp04PYe5olZc7TWZ3TjmE+AOQt4UkFRHdrB3nvsnu9GlFd"
            + "Pqt0IeUXcVz7NubQaJAPAG8rUpJhiMMGOaXX1J+2WiRmnFEWgNDUkzZpKLExTpnJRXf/4BxJrfkAsC5JVEwZqCPlVQUb6+7diWjj"
            + "2+FEC+i2wZIiBbtl2Kysjn4f+CrpUXx2E/cK4Aai/cJFQZCYB5lWNvkAsJbsRfChakyWlhDRYcBM4IAm+/XuvlF6+ZT9iNIlnAf8"
            + "nGJBZQ6A7VPa6Wi52scLWpnRKWcfdi5IEKdKjlfib6IvU4nP1chUhG8d3Xr/JeqI9Hr2z4ai7JgD0CofAJZkqIP4iK6obh5pJrCK"
            + "XI2MhH3r6DJzNkNK1DWSKJVOmgS4wVouAPMziOteNLFg45yBe1Df0azwlUaK2z/8qGoB32VWR8P3KHBZITSLfQB43mMuaH/99BVT"
            + "p7peAM4yfnm9HxF/ANEU+5cKqjzXlwNjzJY1h5YrAWtSPIHQSMCYgi6iA+FG4DSauP2/BPG7gKeAjxLlDyrCHM5GTc5hXDHaJROA"
            + "pfRllEpaXOglipabSvEUM3Xt7G3ACfSFdPS2mfiPAR9THV0rQHwH1Pb0rXileUAr6VvEygRAtEGSY4hPoNy+KNfpe4mixtbSotw8"
            + "sdKt7ZgFHEPfkmKRdrjkI1N0fJM0i+Do8wx9s6WZAAD8KYO73SDnCFVDZaKPHQh/Vt97RYtBcDr/Pvq2UZWRRKd+TszQ/45hH8my"
            + "4PHyBLA8RUcnxY4GDYj/UwrmIqrbS+ZT7+0qxW+XtEXOS3K7dhKnGswYaKYvAF1EaWLuzkDVPXe2DkDqDYBQI4qtOYK+raw9TSb+"
            + "rUT56noacAScYT1DmbGH9CCG+eoBBb42AOAmUuIZjbiOJ0q+lxr961FcgqRXFIS5TQLBEf8GolBByWAwX+O7LXAu6ZtX3LtvVZuz"
            + "JY0ytuMEIvKY2XaTlvVkoeZQaHQrUM0k0Hi4QNqbvGLbf31s+1Wjbb3II8nHhqz9ann5IE7L2Zznvv9WRXvDXMeGiMiMCkCwxL/K"
            + "1BE0uG8tEJGRIrIyI9WNa/ddWRv28iTgXSIyL0MKXOXrRWRCRfuCHZcMFJE7GgDBtvl7FRHfMtmvcpjTaYjDygBgHzjJUwpmVdjJ"
            + "0HzeWAIES/yLm0D84zxpMjNvp2TetkyXRGlOToXdFasiYrvNr0vJ5ZNH/OmmPVUxxVgReUPrqeek6JmcpxV8dfLkhPw5SZ3uFZGj"
            + "KgbBteFKwwR1j8RQF1ZIfMeMXSIy25P77/BRyUUM43U5qsDpvFVmk3JVIDjuuywjSZT97pwmMUGe3ncMsEZEdo+1vTQALkvhMBFZ"
            + "nJMbzjVsoYpqVck6bK63C0xnu7Ut3UYlfK5C4oem/dd62CL32/lVpCpIkoKjTMfzMqbME5FRFXOie8+5CfVvFpFTKyY+BYjv+n1/"
            + "EaNfxgP4TiyfZlZj5ovI3hXnj3DMcLjq2bkicpuITKqwni6TF+IWD+I79fe6iIzxUT1lALC68O4CHPF6zBcOpXm5g8IK9f14EXnc"
            + "o5/W6zqyqNotaxCHichTHolae0wHpidwWKOSUKsQWNum40Rkuef4w/3+5TJ9a4T7xqixzQPBGuw7jV0IKjTQVWVM3FlEflkirfEP"
            + "yjJWo43eW0SWeDTWiulrInJmizPmpqmawPz/BdOXvHSclvOvb2SkXQXn7CUiizzF1YI02wzarBpoZjLXMIFLj9VZX1+ut8x0baOz"
            + "q1V5JOPV7fQBIT6x94CIHB0jfJCRAb0Mp8eJPlgTyT4SI3we11vJ+G4Vc0xVnB/g1nJHAL/VNV6f3Pzx9JDP6fP3EB3UkBThFsSC"
            + "auNxN0EsJDHeuQN0/fYkom2jdtEk9FzQ6Qa+AvyCEnlCt1jZqegAh9Csnv1YI5IdkWseK2KWuBuBJ4EHiHKPztfIiTJlBNHOxKnK"
            + "GAebgGRfwttjTRZpYNksKjrgp8ojTCw3nEKUR2gXT2nABMnGI7aXEWUlWaChfcuBfykobqfOQI3N2VFjNPfQ4LE92XJfVpHTm2yC"
            + "2juB84E3qozgqPoQH7v7ZSxRJpHjUzg9L6JZ8Dv0B08ODvE/6sre/yZwqa4lU3X4TLPOEbONPBO4nL79x0WOsbKxN0nHE8ZtQtJ9"
            + "RQCMt+03REmZXq1C37cSAKtb66oaLlIR3raEKmhmSTpIaAbREVazTKhOU0JlWnGWpJWGCUQHpE2jbz9yq48yhPRjs2YSZUR8MIGJ"
            + "2FoBiNsGNJ7oDDXWeyUY4iL62pfgYt5tgV4B/EHjoOaktJetHQCrluxW0EEa2HoKUWj46BTCWb2eBYzv/W8BjxNtyLuPvq1DLSN8"
            + "uwCwQMQPdB5OlGfzaODD6kruVFF9q9WHfwz4i0bfLU+I32z5XoV2AUCCRxPnulFEx5m7I813IzrSfAcFa3BsUPWOcvYqojj/JRpr"
            + "ukBH1q+mMEFbj1RpNwD/9yXskKADQAeATukA0AGgU9pT/gOlaAfD4dfRpQAAAABJRU5ErkJggg==";

    private static final int HELP_ICON_TAG = 0x4d500017;

    private static int helpId(Activity a, String name) {
        return a.getResources().getIdentifier(name, "id", a.getPackageName());
    }

    /** Index of the Help icon for a row, or -1. Uses the row id, so it works in every language. */
    private static int helpIconIndex(Activity a, int id) {
        if (id == UPDATE_ROW_ID) {
            return 5;
        }
        if (id == LICENSE_ROW_ID) {
            return 3;
        }
        String[] rows = { "btn_help_instructions", "btn_help_faq", "btn_help_changelog", null, "btn_help_about" };
        for (int i = 0; i < rows.length; i++) {
            if (rows[i] != null && id != View.NO_ID && id == helpId(a, rows[i])) {
                return i;
            }
        }
        return -1;
    }

    /** Puts the icon at the left of every row of the Help list (once per row). */
    private static void applyHelpIcons(Activity a, ViewGroup parent) {
        String[] icons = new String[] { HELP_ICON_0, HELP_ICON_1, HELP_ICON_2, HELP_ICON_3, HELP_ICON_4, HELP_ICON_5 };
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (!(c instanceof TextView) || c.getTag(HELP_ICON_TAG) != null) {
                continue;
            }
            TextView tv = (TextView) c;
            int k = helpIconIndex(a, tv.getId());
            if (k < 0) {
                continue;
            }
            byte[] png = Base64.decode(icons[k], Base64.DEFAULT);
            Drawable d = new BitmapDrawable(a.getResources(), BitmapFactory.decodeByteArray(png, 0, png.length));
            int size = dp(a, 28);
            d.setBounds(0, 0, size, size);
            d.setColorFilter(tv.getCurrentTextColor(), PorterDuff.Mode.SRC_IN);
            tv.setCompoundDrawables(d, null, null, null);
            tv.setCompoundDrawablePadding(dp(a, 20));
            tv.setTag(HELP_ICON_TAG, Boolean.TRUE);
        }
    }

    // ---- Aviso de actualizaciones: lee version.json del proyecto. No descarga ni instala nada. ----
    private static final String UPDATE_JSON = "https://manu5429.github.io/NucleoDual64-Android/version.json";
    private static final String UPDATE_PAGE = "https://manu5429.github.io/NucleoDual64-Android/";
    private static final long UPDATE_EVERY_MS = 24L * 60L * 60L * 1000L;
    private static final int UPDATE_ROW_ID = 0x4d500018;
    private static boolean updateChecked;
    private static JSONObject updatePending;

    private static int installedBuild(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return Integer.MAX_VALUE;
        }
    }

    /** Automatic check (once a day) and delayed display: never on top of a running game. */
    private static boolean wfcDiagTried;

    /** Solo en el APK de 32 bits existe libwfcdiag; en 64 bits no se carga nada. */
    private static void loadWfcDiag() {
        if (wfcDiagTried) {
            return;
        }
        wfcDiagTried = true;
        try {
            System.loadLibrary("wfcdiag");
        } catch (Throwable ignored) {
        }
    }

    private static void autoUpdateCheck(Activity a) {
        loadWfcDiag();
        try {
            if (a == null || a.isFinishing() || gameStarted || isSecond()) {
                return;
            }
            if (updatePending != null) {
                JSONObject j = updatePending;
                updatePending = null;
                showUpdate(a, j);
                return;
            }
            if (updateChecked) {
                return;
            }
            updateChecked = true;
            android.content.SharedPreferences p = a.getSharedPreferences("updates", 0);
            long since = System.currentTimeMillis() - p.getLong("last", 0L);
            if (!p.getBoolean("off", false) && (since < 0L || since >= UPDATE_EVERY_MS)) {
                fetchUpdate(a, false); // al iniciar, como mucho una vez al dia
            }
        } catch (Throwable ignored) {
        }
    }

    private static void fetchUpdate(final Activity a, final boolean manual) {
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                JSONObject found = null;
                java.net.HttpURLConnection con = null;
                try {
                    con = (java.net.HttpURLConnection) new java.net.URL(UPDATE_JSON).openConnection();
                    con.setConnectTimeout(8000);
                    con.setReadTimeout(8000);
                    con.setUseCaches(false);
                    if (con.getResponseCode() == 200) {
                        java.io.InputStream in = con.getInputStream();
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[2048];
                        int n;
                        while (out.size() < 16384 && (n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        in.close();
                        JSONObject j = new JSONObject(out.toString("UTF-8").replace("\uFEFF", ""));
                        if (j.optInt("build", 0) > 0) {
                            found = j;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (con != null) {
                        con.disconnect();
                    }
                }
                final JSONObject result = found;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        onUpdateResult(a, app, result, manual);
                    }
                });
            }
        }, "update-check").start();
    }

    private static void onUpdateResult(Activity a, Context app, JSONObject j, boolean manual) {
        try {
            if (j == null) {
                if (manual) {
                    showInstalledNews(a, "No se pudo buscar actualizaciones");
                }
                return;
            }
            app.getSharedPreferences("updates", 0).edit().putLong("last", System.currentTimeMillis()).apply();
            int build = j.optInt("build", 0);
            if (build <= installedBuild(app)) {
                if (manual) {
                    showInstalledNews(a, "Ya tienes la versi\u00F3n m\u00E1s reciente");
                }
                return;
            }
            if (manual) {
                showUpdate(a, j);
            } else {
                updatePending = j;
            }
        } catch (Throwable ignored) {
        }
    }

    /** Novedades de la APK instalada. CAMBIAR en cada version nueva (aqui y su traduccion en Tx). */
    private static final String NEW_IN_THIS_BUILD =
            "\u2022 Se agreg\u00F3 el sistema de actualizaciones.\n\u2022 Se arreglaron algunos fallos gr\u00E1ficos (HeartGold, SoulSilver y Platino).\n\u2022 Se a\u00F1adieron m\u00E1s textos traducidos.\n\u2022 Ahora el apagado del firmware DS cierra el emulador y regresa a la lista de juegos.\n\u2022 El nombre de la app cambió de DraStic a DraStic+.\n\u2022 El infrarrojo entre teléfonos ahora pide confirmación y muestra quién está conectado con quién.\n\u2022 Se agregó el botón Desconectar para el infrarrojo entre teléfonos.";

    /** 32 bits: el firmware DS todavia no esta disponible, asi que sus novedades no se muestran. */
    private static String newsFor32(String news) {
        loadWfcDiag(); // 32 bits ya muestra todas las novedades, tambien las del firmware
        if (is32()) { // pero no tiene infrarrojo entre telefonos
            news = news.replaceAll("\\n[^\\n]*(nfrarroj|nfrared|nfrarot|nfrarouge|nfraross|nfravermelho|\u8D64\u5916\u7DDA|\u7EA2\u5916)[^\\n]*", "");
        }
        return news;
    }

    /** Ventana del boton cuando no hay nada que instalar (o no hay conexion): muestra lo ultimo agregado. */
    private static void showInstalledNews(Activity a, String title) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            String msg = tr("Novedades de esta versi\u00F3n:") + " (build " + installedBuild(a) + ")\n\n" + newsFor32(tr(NEW_IN_THIS_BUILD));
            styled(builder(a).setTitle(tr(title)).setMessage(msg).setPositiveButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    private static void showUpdate(final Activity a, JSONObject j) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            final int build = j.optInt("build", 0);
            String link = j.optString("url", UPDATE_PAGE);
            // solo enlaces del propio proyecto
            if (!link.startsWith(UPDATE_PAGE) && !link.startsWith("https://github.com/manu5429/")) {
                link = UPDATE_PAGE;
            }
            final String url = link;
            String msg = tr("Nueva versi\u00F3n disponible:") + " " + j.optString("version", "") + " (build " + build + ")";
            String changes = newsFor32(j.optString("cambios", ""));
            if (changes.length() > 0) {
                msg += "\n\n" + changes;
            }
            styled(builder(a).setTitle(tr("Actualizaci\u00F3n disponible")).setMessage(msg)
                    .setPositiveButton(tr("Actualizar"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            try {
                                a.startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                            } catch (Throwable ignored) {
                            }
                        }
                    })
                    .setNegativeButton(tr("M\u00E1s tarde"), null)
                    .setNeutralButton(tr("No volver a mostrar"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            a.getSharedPreferences("updates", 0).edit().putBoolean("off", true).apply();
                        }
                    }).create());
        } catch (Throwable ignored) {
        }
    }

    private static final int MENU_LANG_TAG = 0x4d500019;

    /** Main menu buttons are images: swap them as soon as the chosen language changes, without restarting. */
    private static void refreshMainMenu(Activity a) {
        try {
            if (a == null || a.isFinishing() || Build.VERSION.SDK_INT < 17) {
                return;
            }
            String[] names = { "continue", "newgame", "options", "exit" };
            String lang = null;
            Resources localized = null;
            for (int i = 0; i < names.length; i++) {
                int id = a.getResources().getIdentifier("button_" + names[i], "id", a.getPackageName());
                View button = id == 0 ? null : a.findViewById(id);
                if (button == null) {
                    continue;
                }
                if (lang == null) {
                    lang = (String) Class.forName("com.dsemu.drastic.Lang")
                            .getMethod("effective", Context.class).invoke(null, a);
                }
                if (lang.equals(button.getTag(MENU_LANG_TAG))) {
                    continue;
                }
                if (localized == null) {
                    Configuration config = new Configuration(a.getResources().getConfiguration());
                    config.setLocale("pt".equals(lang) ? new java.util.Locale("pt", "BR") : new java.util.Locale(lang));
                    localized = a.createConfigurationContext(config).getResources();
                }
                int image = a.getResources().getIdentifier("btn_" + names[i], "drawable", a.getPackageName());
                if (image != 0) {
                    button.setBackgroundDrawable(localized.getDrawable(image));
                    button.setTag(MENU_LANG_TAG, lang);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Adds the "Licencias y creditos" row right above "Acerca de" in the Help list (once). */
    private static void addLicenseRow(final Activity a) {
        try {
            if (a == null || a.isFinishing() || !a.getClass().getName().contains(".ui.Help")) {
                return;
            }
            View decor = a.getWindow().getDecorView();
            View have = decor.findViewById(LICENSE_ROW_ID);
            if (have != null) {
                if (have.getParent() instanceof ViewGroup) {
                    applyHelpIcons(a, (ViewGroup) have.getParent());
                }
                return;
            }
            View about = decor.findViewById(helpId(a, "btn_help_about"));
            TextView ref = about instanceof TextView ? (TextView) about : null;
            if (ref == null || !(ref.getParent() instanceof ViewGroup)) {
                return;
            }
            ViewGroup parent = (ViewGroup) ref.getParent();
            if (!(parent instanceof LinearLayout) && !(parent instanceof TableLayout)) {
                return;
            }
            int at = parent.indexOfChild(ref);
            View line = at + 1 < parent.getChildCount() ? parent.getChildAt(at + 1) : null;
            at = addOptionRow(a, parent, ref, line, at, LICENSE_ROW_ID, LICENSE_MARK, ICON_SECOND,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            showLicenses(a);
                        }
                    });
            addOptionRow(a, parent, ref, line, at, UPDATE_ROW_ID, tr("Buscar actualizaciones"), ICON_SECOND,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            fetchUpdate(a, true);
                        }
                    });
            applyHelpIcons(a, parent);
        } catch (Throwable ignored) {
        }
    }


    private static void showLicenses(Activity a) {
        try {
            ScrollView sv = new ScrollView(a);
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(a, 24), dp(a, 8), dp(a, 24), dp(a, 8));
            android.widget.TextView lic = label(a, tr(LICENSE_TEXT)
                    + "\n\n" + tr("P\u00E1gina web del proyecto:") + "\nhttps://manu5429.github.io/NucleoDual64-Android/"
                    + "\n\n" + tr("C\u00F3digo fuente del proyecto:") + "\nhttps://github.com/manu5429/NucleoDual64-Android"
                    + "\n\n" + tr("Para obtener esta APK, cada persona debe tener su propia copia original de DraStic, adquirida leg\u00EDtimamente.")
                    + "\n\n" + tr("Si alguien te vendió este software, por favor exige la devolución de tu dinero."),
                    15, ink(a), false);
            android.text.util.Linkify.addLinks(lic, android.text.util.Linkify.WEB_URLS);
            box.addView(lic);
            sv.addView(box);
            styled(builder(a).setTitle(tr(LICENSE_MARK)).setView(sv).setPositiveButton(tr("Cerrar"), null).create());
        } catch (Throwable ignored) {
        }
    }

    /** With a game open or both instances active the system folder cannot be changed (the row is dimmed and ignores touches). */
    private static void lockSysDir(Activity a) {
        try {
            if (a == null || a.isFinishing() || !isSettingsScreen(a)) {
                return;
            }
            lockSysDirIn(a.getWindow().getDecorView(), gameStarted || bothActive(a));
        } catch (Throwable ignored) {
        }
    }

    private static void lockSysDirIn(View v, boolean off) {
        if (v instanceof TextView && !(v instanceof EditText) && v.getParent() instanceof ViewGroup) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && "system directory".equalsIgnoreCase(t.toString().trim())) {
                ViewGroup g = (ViewGroup) v.getParent();
                int i = g.indexOfChild(v);
                setSysDirLock(v, off);
                if (i + 1 < g.getChildCount() && g.getChildAt(i + 1) instanceof TextView) {
                    setSysDirLock(g.getChildAt(i + 1), off);
                }
                return;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                lockSysDirIn(g.getChildAt(i), off);
            }
        }
    }

    private static void setSysDirLock(View x, boolean off) {
        if (off && x.getTag(SYSDIR_LOCK_TAG) == null) {
            x.setTag(SYSDIR_LOCK_TAG, Boolean.TRUE);
            x.setAlpha(0.45f);
            x.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View view, MotionEvent e) {
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        Toast.makeText(view.getContext(), gameStarted
                                ? tr("Cierra el juego para cambiar System Directory")
                                : tr("System Directory no est\u00E1 disponible con las 2 instancias activas"),
                                Toast.LENGTH_LONG).show();
                    }
                    return true;
                }
            });
        } else if (!off && x.getTag(SYSDIR_LOCK_TAG) != null) {
            x.setTag(SYSDIR_LOCK_TAG, null);
            x.setOnTouchListener(null);
            x.setAlpha(1f);
        }
    }

    /** "Continuar otro archivo de guardado" uses another style: copy the side padding of the row above so the texts line up. */
    private static void alignLoadState(Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            int l = a.getResources().getIdentifier("rom_loadstate", "id", a.getPackageName());
            int c = a.getResources().getIdentifier("rom_continue", "id", a.getPackageName());
            if (l == 0 || c == 0) {
                return;
            }
            View lv = a.findViewById(l);
            View cv = a.findViewById(c);
            if (lv == null || cv == null || lv.getTag(ALIGN_TAG) != null) {
                return;
            }
            lv.setPadding(cv.getPaddingLeft(), lv.getPaddingTop(), cv.getPaddingRight(), lv.getPaddingBottom());
            lv.setTag(ALIGN_TAG, Boolean.TRUE);
        } catch (Throwable ignored) {
        }
    }

    private static final int ALIGN_TAG = 0x4d500016;

    // ======================= textos en varios idiomas =======================

    /** Returns the text in the language DraStic/the phone is using (en, de, fr, it, ja, pt, zh; Spanish is the source text). */
    /** Texto fijo en ingles del APK original (aviso de Android 10+): se muestra en el idioma de la app (patched). */
    public static String appText(String s) {
        try {
            if (s != null && s.startsWith("On Android 10+")) {
                return tr("En Android 10 o superior, DraStic usar\u00E1 su carpeta interna de datos para las partidas guardadas. Puedes acceder a ella con la app Archivos de Android y elegir otra carpeta en Opciones \u2192 Ajustes generales.");
            }
        } catch (Throwable ignored) {
        }
        return s;
    }

    /** Textos del DraStic original fijos en ingles (llamado desde los parches smali). */
    public static String trEn(String en) {
        String[] es = new String[] {
            "Este usuario usa una carpeta externa antigua (%s) que DraStic ya no admite. Copia su contenido a tu carpeta actual DraStic/users/%s y pulsa «Continuar». Si no quieres copiar los datos, pulsa «Continuar» para usar la carpeta tal cual.", "DraStic no puede acceder a su carpeta del sistema. Se cambiará de %s a %s.", "DraStic ya no puede usar otra carpeta del sistema en KitKat. Se cambiará de %s a %s.", "La nueva carpeta del sistema no es accesible; se sigue usando la anterior.", "Por actualizaciones de Android, tu carpeta de datos de DraStic no está disponible y hay que elegirla de nuevo. ¿Elegirla ahora o usar la externa predeterminada?", "Por actualizaciones de Android, tu carpeta de datos de DraStic no está disponible y hay que elegirla de nuevo. ¿Elegirla ahora o usar la interna predeterminada?", "¡Faltan las carpetas del sistema y no se pudieron crear!", "No se pudieron copiar los datos a la nueva carpeta. Reinicia la app.", "DraStic necesita permiso de almacenamiento para usar la carpeta externa predeterminada", "DraStic requiere permiso de almacenamiento para usar la carpeta externa predeterminada.", "Elige «Internal» en vez de «Scoped Storage» para usar la carpeta interna de DraStic.", "La carpeta del sistema no se puede cambiar en KitKat.", "Este dispositivo no tiene el selector de carpetas de Android. Consulta al fabricante.", "Este dispositivo no tiene el selector de archivos de Android. Consulta al fabricante.", "Demasiados juegos", "Externa predeterminada", "Interna predeterminada", "No volver a mostrar", "Conceder permisos", "Elegir externa", "Elegir externa", "DraStic necesita una carpeta de datos externa. Concede los permisos o elige una carpeta externa.", "Esta carpeta no se puede usar como carpeta del sistema", "Esta carpeta no parece de DraStic y no está vacía. ¿Quieres usarla igualmente, crear una subcarpeta o elegir otra?", "Migración del sistema", "DraStic copiará ahora tus archivos del sistema a la nueva carpeta.", "Archivos existentes", "La nueva carpeta parece tener datos de DraStic. ¿Quieres copiar los archivos antiguos y sobrescribir, o conservar los que hay?", "DraStic ya no tiene acceso a su carpeta de datos. ¿Elegirla de nuevo?", "No se puede abrir el acceso directo", "Espera...", "Preparando la carpeta del usuario...", "Formato de truco no válido", "Crear carpeta", "¡El nombre de la carpeta está vacío!", "Elegir carpeta", "Abrir archivo", "DraStic puede usar el permiso de Bluetooth para mostrar los nombres de los dispositivos conocidos", "Los nombres de los dispositivos Bluetooth no estarán disponibles", "El juego abierto está usando esta carpeta. Elige otro juego o reinicia DraStic para quitarla.", "¡Tienes demasiadas carpetas de juegos! Quita una antes de añadir otra.", "DraStic necesita permiso de almacenamiento para añadir la carpeta. También puedes elegir una carpeta con el selector de Android sin este permiso.", "No se pueden fijar accesos directos", "Esta carpeta ya no existe o DraStic perdió el permiso. ¿Elegirla de nuevo?", "Esta carpeta no se puede usar en Android 10 o superior. Quítala y elige otra.", "DraStic necesita permiso de almacenamiento para abrir esta carpeta.", "Esta carpeta ya no existe. ¿Elegirla de nuevo?", "¿Quitar la ruta de la lista?", "Esta carpeta ya está añadida", "Esta carpeta no se puede usar", "Este archivo no se puede usar", "No se concedió el permiso de almacenamiento.", "DraStic necesita permiso de almacenamiento para añadir una carpeta externa.", "Elegir nueva carpeta del sistema", "La carpeta del sistema ya es externa", "La carpeta del sistema ya es interna", "Todos los botones soltados. Modo normal.", "No se puede: primero apaga "
        };
        String[] eng = new String[] {
            "This user is using a legacy external directory %s which is no longer supported or accessible by DraStic. Please copy the contents of it to your current system DraStic/users/%s directory, and select 'Continue' when done to complete the migration. If you do not want to copy the data, select 'Continue' now to use the folder as-is.", "DraStic can no access its system directory. It will be reset from %s to %s.", "DraStic can no longer use an alternate system directory on KitKat. It will be reset from %s to %s.", "Newly selected system directory is inaccessible; Using the old one;", "Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default external?", "Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default internal?", "System folders are missing and could not be created!", "Could not copy data into new system dir; Please restart the app;", "DraStic needs the storage permission to use the default external system directory", "DraStic requires storage permissions to use the default external system directory.", "Please select \"Internal\" instead of \"Scoped Storage\" to use DraStic's internal data directory.", "Sorry, the system directory cannot be changed on KitKat.", "Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT_TREE!", "Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT!", "Too many games", "Default External", "Default Internal", "Don't show again", "Grant Permissions", "Select External", "Pick External", "DraStic requires an external data folder; Please grant permissions or select an external folder", "This directory is unusable as a system directory", "This directory doesn't look like a DraStic folder and isn't empty; Would you like to use this folder anyway, make a subfolder, or pick another folder?", "System Migration", "DraStic will now copy your system data files to your new system data folder.", "Existing Files", "The new system directory seems to contain DraStic data. Would you like to copy your old system files to it and overwrite the existing files, or keep them and use the folder as-is?", "DraStic no longer has access to its data dir. Reselect it?", "Unable to open shortcut", "Please wait...", "Initializing user dir...", "Invalid cheat format", "Create Folder", "Folder name is empty!", "Pick Directory", "Open File", "DraStic can use the bluetooth permission to list known device names", "Bluetooth device names will not be available", "Folder currently in use by running game. Please select another game or restart DraStic to remove it.", "You have too many games folders! Please remove one before adding another!", "DraStic needs the external storage permission to add game folder. Alternatively, you may select a scoped storage folder without this permission.", "Shortcut pinning not supported", "This folder no longer exists or DraStic no longer has permission to access it. Would you like to reselect it?", "This folder is unusable on Android 10.0 and above. Please remove it and select another.", "DraStic needs the external storage permission to access this game folder.", "This folder no longer exists. Would you like to reselect it?", "Remove path from list?", "This directory is already added", "This directory is unusable", "This file is unusable", "Storage permission not granted.", "DraStic requires storage permissions to add an external directory.", "Select New System Directory", "The system directory is already external", "The system directory is already internal", "All buttons released. Back to normal.", "Not possible: turn off first "
        };
        for (int i = 0; i < eng.length; i++) {
            if (eng[i].equals(en)) {
                return tr(es[i]);
            }
        }
        return en;
    }

    static String tr(String es) {
        return Tx.get(es);
    }

    private static final class Tx {
        private static final java.util.HashMap<String, String[]> MAP = new java.util.HashMap<String, String[]>();
        private static boolean loaded;

        private static void a(String es, String en, String de, String fr, String it, String ja, String pt, String zh) {
            MAP.put(es, new String[] { es, en, de, fr, it, ja, pt, zh });
        }

        private static String lang() {
            String l = null;
            try {
                Context c = current != null ? current : appRef;
                if (c != null) {
                    java.util.Locale loc = c.getResources().getConfiguration().locale;
                    if (loc != null) {
                        l = loc.getLanguage();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (l == null || l.length() == 0) {
                l = java.util.Locale.getDefault().getLanguage();
            }
            return l;
        }

        static synchronized String get(String es) {
            if (es == null) {
                return null;
            }
            try {
                String l = lang();
                if ("es".equals(l)) {
                    return es;
                }
                if (!loaded) {
                    loaded = true;
            load0();
            load1();
            load2();
            load3();
            load4();
            load5();
            load6();
            load7();
            load8();
            load32();
                }
                String[] r = MAP.get(es);
                if (r == null) {
                    return es;
                }
                int i = 1;
                if ("de".equals(l)) {
                    i = 2;
                } else if ("fr".equals(l)) {
                    i = 3;
                } else if ("it".equals(l)) {
                    i = 4;
                } else if ("ja".equals(l)) {
                    i = 5;
                } else if ("pt".equals(l)) {
                    i = 6;
                } else if ("zh".equals(l)) {
                    i = 7;
                }
                return r[i];
            } catch (Throwable t) {
                return es;
            }
        }

        private static void load0() {
            a("No disponible por el momento", "Not available for now", "Vorerst nicht verf\u00FCgbar",
                    "Indisponible pour le moment", "Non disponibile per ora", "\u73FE\u5728\u306F\u5229\u7528\u3067\u304D\u307E\u305B\u3093",
                    "Indispon\u00EDvel no momento", "\u6682\u65F6\u4E0D\u53EF\u7528");
            a("Consejo: para jugar con menos retraso, usa anclaje a red (punto de acceso): un tel\u00e9fono comparte su Wi-Fi y el otro se conecta a esa red, sin router de por medio.", "Tip: to play with less lag, use tethering (hotspot): one phone shares its Wi-Fi and the other connects to that network, with no router in between.", "Tipp: F\u00fcr weniger Verz\u00f6gerung nutze Tethering (Hotspot): Ein Telefon teilt sein WLAN und das andere verbindet sich damit, ganz ohne Router.", "Astuce : pour jouer avec moins de latence, utilisez le partage de connexion (point d'acc\u00e8s) : un t\u00e9l\u00e9phone partage son Wi-Fi et l'autre s'y connecte, sans routeur entre les deux.", "Suggerimento: per giocare con meno lag, usa il tethering (hotspot): un telefono condivide il suo Wi-Fi e l'altro si collega a quella rete, senza router di mezzo.", "\u30d2\u30f3\u30c8:\u9045\u5ef6\u3092\u6e1b\u3089\u3059\u306b\u306f\u30c6\u30b6\u30ea\u30f3\u30b0(\u30a2\u30af\u30bb\u30b9\u30dd\u30a4\u30f3\u30c8)\u3092\u4f7f\u3044\u307e\u3059\u3002\u7247\u65b9\u306e\u30b9\u30de\u30db\u304cWi-Fi\u3092\u5171\u6709\u3057\u3001\u3082\u3046\u7247\u65b9\u304c\u305d\u306e\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u63a5\u7d9a\u3057\u307e\u3059\u3002\u30eb\u30fc\u30bf\u30fc\u306f\u4e0d\u8981\u3067\u3059\u3002", "Dica: para jogar com menos atraso, use o compartilhamento de internet (ponto de acesso): um celular compartilha o Wi-Fi e o outro se conecta a essa rede, sem roteador no meio.", "\u63d0\u793a\uff1a\u60f3\u51cf\u5c11\u5ef6\u8fdf\uff0c\u53ef\u4ee5\u4f7f\u7528\u7f51\u7edc\u5171\u4eab\uff08\u70ed\u70b9\uff09\uff1a\u4e00\u90e8\u624b\u673a\u5171\u4eab Wi-Fi\uff0c\u53e6\u4e00\u90e8\u8fde\u63a5\u5230\u8fd9\u4e2a\u7f51\u7edc\uff0c\u4e2d\u95f4\u4e0d\u9700\u8981\u8def\u7531\u5668\u3002");
            a("Multijugador", "Multiplayer", "Mehrspieler", "Multijoueur", "Multigiocatore", "\u30de\u30eb\u30c1\u30d7\u30ec\u30a4", "Multijogador", "\u591a\u4eba\u8054\u673a");
            a("Multijugador \u25cf", "Multiplayer \u25cf", "Mehrspieler \u25cf", "Multijoueur \u25cf", "Multigiocatore \u25cf", "\u30de\u30eb\u30c1\u30d7\u30ec\u30a4 \u25cf", "Multijogador \u25cf", "\u591a\u4eba\u8054\u673a \u25cf");
            a("Solo est\u00e1 disponible con el motor de 64 bits. Este dispositivo est\u00e1 usando el motor de 32 bits.", "Only available with the 64-bit engine. This device is using the 32-bit engine.", "Nur mit der 64-Bit-Engine verf\u00fcgbar. Dieses Ger\u00e4t verwendet die 32-Bit-Engine.", "Disponible uniquement avec le moteur 64 bits. Cet appareil utilise le moteur 32 bits.", "Disponibile solo con il motore a 64 bit. Questo dispositivo usa il motore a 32 bit.", "64\u30d3\u30c3\u30c8\u30a8\u30f3\u30b8\u30f3\u3067\u306e\u307f\u5229\u7528\u3067\u304d\u307e\u3059\u3002\u3053\u306e\u7aef\u672b\u306f32\u30d3\u30c3\u30c8\u30a8\u30f3\u30b8\u30f3\u3092\u4f7f\u7528\u3057\u3066\u3044\u307e\u3059\u3002", "Dispon\u00edvel apenas com o motor de 64 bits. Este dispositivo est\u00e1 usando o motor de 32 bits.", "\u4ec5\u5728\u4f7f\u7528 64 \u4f4d\u5f15\u64ce\u65f6\u53ef\u7528\u3002\u6b64\u8bbe\u5907\u6b63\u5728\u4f7f\u7528 32 \u4f4d\u5f15\u64ce\u3002");
            a("Pantalla dividida recomendada", "Split screen recommended", "Splitscreen empfohlen", "\u00c9cran partag\u00e9 recommand\u00e9", "Schermo diviso consigliato", "\u5206\u5272\u753b\u9762\u3092\u304a\u3059\u3059\u3081\u3057\u307e\u3059", "Tela dividida recomendada", "\u5efa\u8bae\u4f7f\u7528\u5206\u5c4f");
            a("Para ver las dos instancias a la vez, primero pon esta app en pantalla dividida (en Recientes, toca el icono de la app y elige \u00abPantalla dividida\u00bb). Si no, la instancia 2 se abrir\u00e1 a pantalla completa y la instancia 1 se pausar\u00e1.", "To see both instances at once, first put this app in split screen (in Recents, tap the app icon and choose \"Split screen\"). Otherwise instance 2 will open full screen and instance 1 will pause.", "Um beide Instanzen gleichzeitig zu sehen, setze diese App zuerst in den Splitscreen (tippe in der \u00dcbersicht auf das App-Symbol und w\u00e4hle \u201eSplitscreen\u201c). Sonst \u00f6ffnet sich Instanz 2 im Vollbild und Instanz 1 pausiert.", "Pour voir les deux instances en m\u00eame temps, mettez d'abord cette application en \u00e9cran partag\u00e9 (dans les applications r\u00e9centes, touchez l'ic\u00f4ne de l'application et choisissez \u00ab \u00c9cran partag\u00e9 \u00bb). Sinon, l'instance 2 s'ouvrira en plein \u00e9cran et l'instance 1 sera mise en pause.", "Per vedere entrambe le istanze insieme, metti prima questa app in schermo diviso (in Recenti, tocca l'icona dell'app e scegli \u00abSchermo diviso\u00bb). Altrimenti l'istanza 2 si aprir\u00e0 a schermo intero e l'istanza 1 andr\u00e0 in pausa.", "2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u540c\u6642\u306b\u8868\u793a\u3059\u308b\u306b\u306f\u3001\u5148\u306b\u3053\u306e\u30a2\u30d7\u30ea\u3092\u5206\u5272\u753b\u9762\u306b\u3057\u3066\u304f\u3060\u3055\u3044(\u6700\u8fd1\u4f7f\u3063\u305f\u30a2\u30d7\u30ea\u3067\u30a2\u30d7\u30ea\u306e\u30a2\u30a4\u30b3\u30f3\u3092\u30bf\u30c3\u30d7\u3057\u3001\u300c\u5206\u5272\u753b\u9762\u300d\u3092\u9078\u3073\u307e\u3059)\u3002\u305d\u3046\u3057\u306a\u3044\u5834\u5408\u3001\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306f\u5168\u753b\u9762\u3067\u958b\u304d\u3001\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306f\u4e00\u6642\u505c\u6b62\u3057\u307e\u3059\u3002", "Para ver as duas inst\u00e2ncias ao mesmo tempo, primeiro coloque este app em tela dividida (em Recentes, toque no \u00edcone do app e escolha \u00abTela dividida\u00bb). Caso contr\u00e1rio, a inst\u00e2ncia 2 abrir\u00e1 em tela cheia e a inst\u00e2ncia 1 ser\u00e1 pausada.", "\u8981\u540c\u65f6\u67e5\u770b\u4e24\u4e2a\u5b9e\u4f8b\uff0c\u8bf7\u5148\u5c06\u6b64\u5e94\u7528\u8bbe\u4e3a\u5206\u5c4f\uff08\u5728\u6700\u8fd1\u4efb\u52a1\u4e2d\u70b9\u6309\u5e94\u7528\u56fe\u6807\uff0c\u9009\u62e9\u201c\u5206\u5c4f\u201d\uff09\u3002\u5426\u5219\u5b9e\u4f8b 2 \u5c06\u4ee5\u5168\u5c4f\u6253\u5f00\uff0c\u5b9e\u4f8b 1 \u4f1a\u88ab\u6682\u505c\u3002");
            a("Abrir igual", "Open anyway", "Trotzdem \u00f6ffnen", "Ouvrir quand m\u00eame", "Apri comunque", "\u305d\u306e\u307e\u307e\u958b\u304f", "Abrir mesmo assim", "\u4ecd\u7136\u6253\u5f00");
            a("Atras", "Back", "Zur\u00fcck", "Retour", "Indietro", "\u623b\u308b", "Voltar", "\u8fd4\u56de");
            a("Atr\u00e1s", "Back", "Zur\u00fcck", "Retour", "Indietro", "\u623b\u308b", "Voltar", "\u8fd4\u56de");
            a("Infrarrojo con otro teléfono", "Infrared with another phone", "Infrarot mit einem anderen Handy", "Infrarouge avec un autre téléphone", "Infrarossi con un altro telefono", "別のスマホと赤外線通信", "Infravermelho com outro celular", "与另一部手机进行红外通信");
            a("Wi-Fi local o ZeroTier (experimental)", "Local Wi-Fi or ZeroTier (experimental)", "Lokales WLAN oder ZeroTier (experimentell)", "Wi-Fi local ou ZeroTier (expérimental)", "Wi-Fi locale o ZeroTier (sperimentale)", "ローカルWi-FiまたはZeroTier（実験的）", "Wi-Fi local ou ZeroTier (experimental)", "本地 Wi-Fi 或 ZeroTier（实验性）");
            a("IP del otro teléfono", "The other phone's IP", "IP des anderen Handys", "IP de l'autre téléphone", "IP dell'altro telefono", "相手のスマホのIP", "IP do outro celular", "另一部手机的 IP");
            a("Elige con quién conectar (esa persona debe aceptar):", "Choose who to connect with (that person must accept):", "Wähle, mit wem du dich verbindest (die Person muss annehmen):", "Choisissez avec qui vous connecter (cette personne doit accepter) :", "Scegli con chi connetterti (quella persona deve accettare):", "接続する相手を選んでください（相手の承認が必要です）：", "Escolha com quem conectar (essa pessoa precisa aceitar):", "选择要连接的人（对方需要接受）：");
            a("Solo se conecta con el jugador que elijas.", "It only connects with the player you choose.", "Verbindet sich nur mit dem Spieler, den du wählst.", "La connexion se fait uniquement avec le joueur choisi.", "Si collega solo al giocatore che scegli.", "選んだプレイヤーにのみ接続します。", "Conecta apenas com o jogador que você escolher.", "只会与你选择的玩家连接。");
            a("Conectar", "Connect", "Verbinden", "Connecter", "Connetti", "接続", "Conectar", "连接");
            a("No hay otros teléfonos en la sala.", "There are no other phones in the room.", "Es sind keine anderen Handys im Raum.", "Aucun autre téléphone dans la salle.", "Non ci sono altri telefoni nella stanza.", "ルームに他のスマホはいません。", "Não há outros celulares na sala.", "房间里没有其他手机。");
            a("Para usar el infrarrojo, elige al jugador en Multijugador > Local.", "To use infrared, choose the player in Multiplayer > Local.", "Für Infrarot wähle den Spieler unter Mehrspieler > Lokal.", "Pour utiliser l'infrarouge, choisissez le joueur dans Multijoueur > Local.", "Per usare gli infrarossi, scegli il giocatore in Multigiocatore > Locale.", "赤外線通信を使うには、マルチプレイヤー＞ローカルで相手を選んでください。", "Para usar o infravermelho, escolha o jogador em Multijogador > Local.", "要使用红外线，请在“多人游戏 > 本地”中选择玩家。");
            a("Guardado", "Saved", "Gespeichert", "Enregistré", "Salvato", "保存しました", "Salvo", "已保存");
            a("Desactivar", "Turn off", "Deaktivieren", "Désactiver", "Disattiva", "無効にする", "Desativar", "停用");
            a("Esa IP no es válida.", "That IP is not valid.", "Diese IP ist ungültig.", "Cette IP n'est pas valide.", "Questo IP non è valido.", "このIPは無効です。", "Esse IP não é válido.", "该 IP 无效。");
            a("Automático", "Automatic", "Automatisch", "Automatique", "Automatico", "自動", "Automático", "自动");
            a("Todavía no se ha conectado ningún teléfono.", "No phone has connected yet.", "Noch kein Telefon verbunden.", "Aucun téléphone connecté pour l'instant.", "Nessun telefono ancora connesso.", "まだどの端末も接続されていません。", "Nenhum telefone conectado ainda.", "尚未连接任何手机。");
            a("Aceptar", "Accept", "Annehmen", "Accepter", "Accetta", "承認", "Aceitar", "接受");
            a("Rechazar", "Decline", "Ablehnen", "Refuser", "Rifiuta", "拒否", "Recusar", "拒绝");
            a("Conectados por infrarrojo:", "Connected by infrared:", "Per Infrarot verbunden:", "Connectés par infrarouge :", "Connessi via infrarossi:", "赤外線で接続中：", "Conectados por infravermelho:", "已通过红外连接：");
            a(" rechazó la conexión por infrarrojo.", " declined the infrared connection.", " hat die Infrarotverbindung abgelehnt.", " a refusé la connexion infrarouge.", " ha rifiutato la connessione a infrarossi.", "さんが赤外線接続を拒否しました。", " recusou a conexão por infravermelho.", " 拒绝了红外连接。");
            a("Solicitud enviada. Esperando respuesta...", "Request sent. Waiting for a reply...", "Anfrage gesendet. Warte auf Antwort...", "Demande envoyée. En attente de réponse...", "Richiesta inviata. In attesa di risposta...", "リクエストを送信しました。返事を待っています...", "Solicitação enviada. Aguardando resposta...", "请求已发送，等待回应...");
            a("Desconectar", "Disconnect", "Trennen", "Déconnecter", "Disconnetti", "切断", "Desconectar", "断开连接");
            a("Infrarrojo desconectado.", "Infrared disconnected.", "Infrarot getrennt.", "Infrarouge déconnecté.", "Infrarossi disconnessi.", "赤外線を切断しました。", "Infravermelho desconectado.", "红外已断开。");
            a(" se desconectó del infrarrojo.", " disconnected from infrared.", " hat die Infrarotverbindung getrennt.", " a coupé la connexion infrarouge.", " si è disconnesso dagli infrarossi.", "さんが赤外線を切断しました。", " se desconectou do infravermelho.", " 已断开红外连接。");
            a("Esperando respuesta de: ", "Waiting for a reply from: ", "Warte auf Antwort von: ", "En attente de réponse de : ", "In attesa di risposta da: ", "返事を待っています: ", "Aguardando resposta de: ", "等待回应：");
            a("Desconectar no termina un combate o intercambio ya iniciado.", "Disconnecting does not end a battle or trade already in progress.", "Trennen beendet keinen bereits begonnenen Kampf oder Tausch.", "Se déconnecter ne met pas fin à un combat ou un échange déjà commencé.", "Disconnettersi non termina una lotta o uno scambio già iniziato.", "切断しても、始まっているバトルや交換は終わりません。", "Desconectar não encerra uma batalha ou troca já iniciada.", "断开连接不会结束已经开始的对战或交换。");
            a("La otra persona ya no está en la sala. Infrarrojo desconectado.", "The other person is no longer in the room. Infrared disconnected.", "Die andere Person ist nicht mehr im Raum. Infrarot getrennt.", "L’autre personne n’est plus dans la salle. Infrarouge déconnecté.", "L’altra persona non è più nella stanza. Infrarossi disconnessi.", "相手はもうルームにいません。赤外線を切断しました。", "A outra pessoa não está mais na sala. Infravermelho desconectado.", "对方已不在房间内。红外已断开。");
            a(" canceló la solicitud de infrarrojo.", " cancelled the infrared request.", " hat die Infrarotanfrage abgebrochen.", " a annulé la demande infrarouge.", " ha annullato la richiesta a infrarossi.", "さんが赤外線のリクエストをキャンセルしました。", " cancelou a solicitação de infravermelho.", " 已取消红外请求。");
            a("No hubo respuesta a la solicitud de infrarrojo.", "No reply to the infrared request.", "Keine Antwort auf die Infrarotanfrage.", "Aucune réponse à la demande infrarouge.", "Nessuna risposta alla richiesta a infrarossi.", "赤外線のリクエストに返事がありませんでした。", "Sem resposta à solicitação de infravermelho.", "红外请求无人回应。");
            a(" quiere conectarse contigo por infrarrojo", " wants to connect with you by infrared", " möchte sich per Infrarot mit dir verbinden", " veut se connecter avec vous par infrarouge", " vuole connettersi con te via infrarossi", " さんが赤外線で接続しようとしています", " quer se conectar com você por infravermelho", " 想通过红外与你连接");
            a("Conectado por infrarrojo con: ", "Connected by infrared with: ", "Per Infrarot verbunden mit: ", "Connecté par infrarouge avec : ", "Connesso via infrarossi con: ", "赤外線で接続中: ", "Conectado por infravermelho com: ", "已通过红外连接：");
            a("Infrarrojo listo con: ", "Infrared ready with: ", "Infrarot bereit mit: ", "Infrarouge prêt avec : ", "Infrarossi pronti con: ", "赤外線の準備完了: ", "Infravermelho pronto com: ", "红外已就绪：");
            a("Primero entra a una sala o usa las 2 instancias", "Join a room or use both instances first", "Zuerst einem Raum beitreten oder beide Instanzen nutzen", "Rejoignez d'abord une salle ou utilisez les 2 instances", "Prima entra in una stanza o usa le 2 istanze", "先にルームに入るか、2つのインスタンスを使ってください", "Primeiro entre em uma sala ou use as 2 instâncias", "请先加入房间或使用两个实例");
            a("Al usar el infrarrojo, solo hay trucos si el anfitrión de la sala los permite.", "With infrared, cheats work only if the room host allows them.", "Bei Infrarot gibt es Cheats nur, wenn der Gastgeber des Raums sie erlaubt.", "Avec l'infrarouge, les codes de triche ne fonctionnent que si l'hôte de la salle les autorise.", "Con gli infrarossi, i trucchi funzionano solo se l'host della stanza li consente.", "赤外線通信では、ルームのホストが許可した場合のみチートが使えます。", "Com o infravermelho, as trapaças só funcionam se o anfitrião da sala permitir.", "使用红外线时，只有房主允许才能使用金手指。");
            a("Elige c\u00f3mo quieres jugar", "Choose how you want to play", "W\u00e4hle, wie du spielen m\u00f6chtest", "Choisissez comment jouer", "Scegli come vuoi giocare", "\u904a\u3073\u65b9\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044", "Escolha como voc\u00ea quer jogar", "\u9009\u62e9\u6e38\u620f\u65b9\u5f0f");
            a("Local", "Local", "Lokal", "Local", "Locale", "\u30ed\u30fc\u30ab\u30eb", "Local", "\u672c\u5730");
            a("Crear sala, buscar salas, IP, ZeroTier y estado", "Create room, find rooms, IP, ZeroTier and status", "Raum erstellen, R\u00e4ume suchen, IP, ZeroTier und Status", "Cr\u00e9er une salle, chercher des salles, IP, ZeroTier et \u00e9tat", "Crea stanza, cerca stanze, IP, ZeroTier e stato", "\u30eb\u30fc\u30e0\u4f5c\u6210\u3001\u30eb\u30fc\u30e0\u691c\u7d22\u3001IP\u3001ZeroTier\u3001\u72b6\u614b", "Criar sala, buscar salas, IP, ZeroTier e status", "\u521b\u5efa\u623f\u95f4\u3001\u67e5\u627e\u623f\u95f4\u3001IP\u3001ZeroTier \u548c\u72b6\u6001");
            a("Multijugador por Internet", "Online multiplayer", "Online-Mehrspieler", "Multijoueur en ligne", "Multigiocatore online", "\u30a4\u30f3\u30bf\u30fc\u30cd\u30c3\u30c8\u3067\u30de\u30eb\u30c1\u30d7\u30ec\u30a4", "Multijogador pela Internet", "\u4e92\u8054\u7f51\u591a\u4eba\u8054\u673a");
            a("Conexi\u00f3n WFC, DNS y prueba", "WFC connection, DNS and test", "WFC-Verbindung, DNS und Test", "Connexion WFC, DNS et test", "Connessione WFC, DNS e test", "WFC\u63a5\u7d9a\u3001DNS\u3001\u30c6\u30b9\u30c8", "Conex\u00e3o WFC, DNS e teste", "WFC \u8fde\u63a5\u3001DNS \u548c\u6d4b\u8bd5");
            a("Cerrar", "Close", "Schlie\u00dfen", "Fermer", "Chiudi", "\u9589\u3058\u308b", "Fechar", "\u5173\u95ed");
            a("Juega en la misma red Wi-Fi", "Play on the same Wi-Fi network", "Spiele im selben WLAN", "Jouez sur le m\u00eame r\u00e9seau Wi-Fi", "Gioca sulla stessa rete Wi-Fi", "\u540c\u3058Wi-Fi\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u3067\u904a\u3076", "Jogue na mesma rede Wi-Fi", "\u5728\u540c\u4e00 Wi-Fi \u7f51\u7edc\u4e2d\u6e38\u73a9");
            a("Crear sala", "Create room", "Raum erstellen", "Cr\u00e9er une salle", "Crea stanza", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210", "Criar sala", "\u521b\u5efa\u623f\u95f4");
            a("No disponible con las 2 instancias activas", "Not available with both instances active", "Nicht verf\u00fcgbar, wenn beide Instanzen aktiv sind", "Indisponible avec les 2 instances actives", "Non disponibile con le 2 istanze attive", "2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u304c\u52d5\u4f5c\u4e2d\u306f\u5229\u7528\u3067\u304d\u307e\u305b\u3093", "Indispon\u00edvel com as 2 inst\u00e2ncias ativas", "\u4e24\u4e2a\u5b9e\u4f8b\u90fd\u5728\u8fd0\u884c\u65f6\u4e0d\u53ef\u7528");
            a("T\u00fa eres el anfitri\u00f3n", "You are the host", "Du bist der Host", "Vous \u00eates l'h\u00f4te", "Sei tu l'host", "\u3042\u306a\u305f\u304c\u30db\u30b9\u30c8\u3067\u3059", "Voc\u00ea \u00e9 o anfitri\u00e3o", "\u4f60\u662f\u623f\u4e3b");
            a("Buscar salas", "Find rooms", "R\u00e4ume suchen", "Chercher des salles", "Cerca stanze", "\u30eb\u30fc\u30e0\u3092\u691c\u7d22", "Buscar salas", "\u67e5\u627e\u623f\u95f4");
            a("Encuentra una sala y \u00fanete", "Find a room and join it", "Finde einen Raum und tritt bei", "Trouvez une salle et rejoignez-la", "Trova una stanza e unisciti", "\u30eb\u30fc\u30e0\u3092\u898b\u3064\u3051\u3066\u53c2\u52a0\u3057\u307e\u3059", "Encontre uma sala e entre", "\u627e\u5230\u623f\u95f4\u5e76\u52a0\u5165");
            a(" (mismo dispositivo)", " (same device)", " (dasselbe Ger\u00e4t)", " (m\u00eame appareil)", " (stesso dispositivo)", " (\u540c\u3058\u7aef\u672b)", " (mesmo dispositivo)", " (\u672c\u8bbe\u5907)");
            a(" (2 de ellos en este dispositivo)", " (2 of them on this device)", " (2 davon auf diesem Ger\u00e4t)", " (2 d'entre eux sur cet appareil)", " (2 di loro su questo dispositivo)", " (\u3046\u30612\u4eba\u306f\u3053\u306e\u7aef\u672b)", " (2 deles neste dispositivo)", " (\u5176\u4e2d 2 \u4e2a\u5728\u672c\u8bbe\u5907\u4e0a)");
            a("\u25cf Sala activa, esperando jugadores", "\u25cf Room active, waiting for players", "\u25cf Raum aktiv, warte auf Spieler", "\u25cf Salle active, en attente de joueurs", "\u25cf Stanza attiva, in attesa di giocatori", "\u25cf \u30eb\u30fc\u30e0\u6709\u52b9\u3001\u30d7\u30ec\u30a4\u30e4\u30fc\u3092\u5f85\u3063\u3066\u3044\u307e\u3059", "\u25cf Sala ativa, aguardando jogadores", "\u25cf \u623f\u95f4\u5df2\u5f00\u542f\uff0c\u7b49\u5f85\u73a9\u5bb6\u52a0\u5165");
            a("\u25cf Sala activa, ", "\u25cf Room active, ", "\u25cf Raum aktiv, ", "\u25cf Salle active, ", "\u25cf Stanza attiva, ", "\u25cf \u30eb\u30fc\u30e0\u6709\u52b9\u3001", "\u25cf Sala ativa, ", "\u25cf \u623f\u95f4\u5df2\u5f00\u542f\uff0c");
            a(" conectado(s)", " connected", " verbunden", " connect\u00e9(s)", " connesso/i", " \u4eba\u63a5\u7d9a\u4e2d", " conectado(s)", " \u4f4d\u73a9\u5bb6\u5df2\u8fde\u63a5");
            a("Unirme con IP", "Join with IP", "Per IP beitreten", "Rejoindre avec l'IP", "Unisciti con IP", "IP\u3067\u53c2\u52a0", "Entrar com IP", "\u901a\u8fc7 IP \u52a0\u5165");
            a("Escribe la direcci\u00f3n del anfitri\u00f3n", "Enter the host's address", "Gib die Adresse des Hosts ein", "Saisissez l'adresse de l'h\u00f4te", "Inserisci l'indirizzo dell'host", "\u30db\u30b9\u30c8\u306e\u30a2\u30c9\u30ec\u30b9\u3092\u5165\u529b\u3057\u307e\u3059", "Digite o endere\u00e7o do anfitri\u00e3o", "\u8f93\u5165\u623f\u4e3b\u7684\u5730\u5740");
            a("Jugar por ZeroTier", "Play via ZeroTier", "\u00dcber ZeroTier spielen", "Jouer via ZeroTier", "Gioca tramite ZeroTier", "ZeroTier\u3067\u904a\u3076", "Jogar pelo ZeroTier", "\u901a\u8fc7 ZeroTier \u6e38\u73a9");
            a("Con jugadores de tu red ZeroTier", "With players on your ZeroTier network", "Mit Spielern in deinem ZeroTier-Netzwerk", "Avec les joueurs de votre r\u00e9seau ZeroTier", "Con i giocatori della tua rete ZeroTier", "ZeroTier\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u4e0a\u306e\u30d7\u30ec\u30a4\u30e4\u30fc\u3068\u904a\u3073\u307e\u3059", "Com jogadores da sua rede ZeroTier", "\u4e0e\u4f60 ZeroTier \u7f51\u7edc\u4e2d\u7684\u73a9\u5bb6\u4e00\u8d77\u73a9");
            a("Avisos de Salas Cercanas: NO", "Nearby room alerts: NO", "Hinweise auf R\u00e4ume in der N\u00e4he: NEIN", "Alertes de salles proches : NON", "Avvisi stanze vicine: NO", "\u8fd1\u304f\u306e\u30eb\u30fc\u30e0\u306e\u901a\u77e5:\u30aa\u30d5", "Avisos de Salas Pr\u00f3ximas: N\u00c3O", "\u9644\u8fd1\u623f\u95f4\u63d0\u9192\uff1a\u5426");
            a("Avisos de Salas Cercanas: S\u00cd", "Nearby room alerts: YES", "Hinweise auf R\u00e4ume in der N\u00e4he: JA", "Alertes de salles proches : OUI", "Avvisi stanze vicine: S\u00cc", "\u8fd1\u304f\u306e\u30eb\u30fc\u30e0\u306e\u901a\u77e5:\u30aa\u30f3", "Avisos de Salas Pr\u00f3ximas: SIM", "\u9644\u8fd1\u623f\u95f4\u63d0\u9192\uff1a\u662f");
            a("Avisa cuando alguien crea una sala en tu red", "Notifies you when someone creates a room on your network", "Benachrichtigt dich, wenn jemand in deinem Netzwerk einen Raum erstellt", "Vous pr\u00e9vient quand quelqu'un cr\u00e9e une salle sur votre r\u00e9seau", "Ti avvisa quando qualcuno crea una stanza nella tua rete", "\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u4e0a\u3067\u8ab0\u304b\u304c\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3059\u308b\u3068\u901a\u77e5\u3057\u307e\u3059", "Avisa quando algu\u00e9m cria uma sala na sua rede", "\u6709\u4eba\u5728\u4f60\u7684\u7f51\u7edc\u4e2d\u521b\u5efa\u623f\u95f4\u65f6\u901a\u77e5\u4f60");
            a("Estado", "Status", "Status", "\u00c9tat", "Stato", "\u72b6\u614b", "Status", "\u72b6\u6001");
            a("Jugadores, tu IP y diagn\u00f3stico", "Players, your IP and diagnostics", "Spieler, deine IP und Diagnose", "Joueurs, votre IP et diagnostic", "Giocatori, il tuo IP e diagnostica", "\u30d7\u30ec\u30a4\u30e4\u30fc\u3001IP\u3001\u8a3a\u65ad", "Jogadores, seu IP e diagn\u00f3stico", "\u73a9\u5bb6\u3001\u4f60\u7684 IP \u548c\u8bca\u65ad\u4fe1\u606f");
            a("Trucos en la sala: PERMITIDOS", "Cheats in the room: ALLOWED", "Cheats im Raum: ERLAUBT", "Triches dans la salle : AUTORIS\u00c9ES", "Trucchi nella stanza: CONSENTITI", "\u30eb\u30fc\u30e0\u5185\u306e\u30c1\u30fc\u30c8:\u8a31\u53ef", "Truques na sala: PERMITIDOS", "\u623f\u95f4\u5185\u91d1\u624b\u6307\uff1a\u5df2\u5141\u8bb8");
            a("Trucos en la sala: bloqueados", "Cheats in the room: blocked", "Cheats im Raum: gesperrt", "Triches dans la salle : bloqu\u00e9es", "Trucchi nella stanza: bloccati", "\u30eb\u30fc\u30e0\u5185\u306e\u30c1\u30fc\u30c8:\u7981\u6b62", "Truques na sala: bloqueados", "\u623f\u95f4\u5185\u91d1\u624b\u6307\uff1a\u5df2\u7981\u6b62");
            a("Solo Wi-Fi local, para todos los jugadores", "Local Wi-Fi only, for all players", "Nur lokales WLAN, f\u00fcr alle Spieler", "Wi-Fi local uniquement, pour tous les joueurs", "Solo Wi-Fi locale, per tutti i giocatori", "\u30ed\u30fc\u30ab\u30ebWi-Fi\u306e\u307f\u3001\u5168\u30d7\u30ec\u30a4\u30e4\u30fc\u5bfe\u8c61", "Apenas Wi-Fi local, para todos os jogadores", "\u4ec5\u9650\u672c\u5730 Wi-Fi\uff0c\u5bf9\u6240\u6709\u73a9\u5bb6\u751f\u6548");
            a("Detener multijugador", "Stop multiplayer", "Mehrspieler beenden", "Arr\u00eater le multijoueur", "Interrompi il multigiocatore", "\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u3092\u505c\u6b62", "Parar multijogador", "\u505c\u6b62\u591a\u4eba\u8054\u673a");
            a("Sales de la sala actual", "You leave the current room", "Du verl\u00e4sst den aktuellen Raum", "Vous quittez la salle actuelle", "Esci dalla stanza attuale", "\u73fe\u5728\u306e\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa\u3057\u307e\u3059", "Voc\u00ea sai da sala atual", "\u4f60\u5c06\u79bb\u5f00\u5f53\u524d\u623f\u95f4");
            a("Juega online con servidores WFC", "Play online with WFC servers", "Spiele online mit WFC-Servern", "Jouez en ligne avec les serveurs WFC", "Gioca online con i server WFC", "WFC\u30b5\u30fc\u30d0\u30fc\u3067\u30aa\u30f3\u30e9\u30a4\u30f3\u5bfe\u6226", "Jogue online com servidores WFC", "\u901a\u8fc7 WFC \u670d\u52a1\u5668\u5728\u7ebf\u6e38\u73a9");
            a("\nEl m\u00e1s lento: ", "\nSlowest: ", "\nAm langsamsten: ", "\nLe plus lent : ", "\nIl pi\u00f9 lento: ", "\n\u6700\u3082\u9045\u3044\u7aef\u672b: ", "\nO mais lento: ", "\n\u6700\u6162\u7684\u8bbe\u5907:");
            a("Conectado a la instancia 1. Elige el juego y entra a su modo inal\u00e1mbrico.", "Connected to instance 1. Pick the game and enter its wireless mode.", "Mit Instanz 1 verbunden. W\u00e4hle das Spiel und \u00f6ffne seinen Drahtlosmodus.", "Connect\u00e9 \u00e0 l'instance 1. Choisis le jeu et entre dans son mode sans fil.", "Connesso all'istanza 1. Scegli il gioco ed entra nella modalit\u00e0 wireless.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306b\u63a5\u7d9a\u3057\u307e\u3057\u305f\u3002\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u30ef\u30a4\u30e4\u30ec\u30b9\u30e2\u30fc\u30c9\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "Conectado \u00e0 inst\u00e2ncia 1. Escolha o jogo e entre no modo sem fio.", "\u5df2\u8fde\u63a5\u5230\u5b9e\u4f8b 1\u3002\u8bf7\u9009\u62e9\u6e38\u620f\u5e76\u8fdb\u5165\u65e0\u7ebf\u6a21\u5f0f\u3002");
            a("Novedades de esta versi\u00f3n:", "What's new in this version:", "Neu in dieser Version:", "Nouveaut\u00e9s de cette version :", "Novit\u00e0 di questa versione:", "\u3053\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u306e\u65b0\u6a5f\u80fd:", "Novidades desta vers\u00e3o:", "\u6b64\u7248\u672c\u65b0\u589e\u5185\u5bb9:");
            a("Sala creada. La instancia 2 se unir\u00e1 sola; elige el juego en cada una.", "Room created. Instance 2 will join by itself; pick the game on each one.", "Raum erstellt. Instanz 2 tritt selbst bei; w\u00e4hle in jeder das Spiel.", "Salon cr\u00e9\u00e9. L'instance 2 rejoindra seule ; choisis le jeu dans chacune.", "Stanza creata. L'istanza 2 si unir\u00e0 da sola; scegli il gioco in ognuna.", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306f\u81ea\u52d5\u3067\u53c2\u52a0\u3057\u307e\u3059\u3002\u305d\u308c\u305e\u308c\u3067\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", "Sala criada. A inst\u00e2ncia 2 entrar\u00e1 sozinha; escolha o jogo em cada uma.", "\u623f\u95f4\u5df2\u521b\u5efa\u3002\u5b9e\u4f8b 2 \u4f1a\u81ea\u52a8\u52a0\u5165;\u8bf7\u5728\u6bcf\u4e2a\u5b9e\u4f8b\u4e2d\u9009\u62e9\u6e38\u620f\u3002");
            a("T\u00fa: ", "You: ", "Du: ", "Toi : ", "Tu: ", "\u3042\u306a\u305f: ", "Voc\u00ea: ", "\u4f60:");
            a("t\u00fa", "you", "du", "toi", "tu", "\u3042\u306a\u305f", "voc\u00ea", "\u4f60");
            a("Conexi\u00f3n WFC: Activado", "WFC connection: On", "WFC-Verbindung: An", "Connexion WFC : activ\u00e9e", "Connessione WFC: attiva", "WFC\u63a5\u7d9a:\u30aa\u30f3", "Conex\u00e3o WFC: Ativada", "WFC \u8fde\u63a5\uff1a\u5df2\u5f00\u542f");
            a("Conexi\u00f3n WFC: Desactivado", "WFC connection: Off", "WFC-Verbindung: Aus", "Connexion WFC : d\u00e9sactiv\u00e9e", "Connessione WFC: disattivata", "WFC\u63a5\u7d9a:\u30aa\u30d5", "Conex\u00e3o WFC: Desativada", "WFC \u8fde\u63a5\uff1a\u5df2\u5173\u95ed");
            a("Juega online: Wiimmfi, AltWFC, Kaeru", "Play online: Wiimmfi, AltWFC, Kaeru", "Online spielen: Wiimmfi, AltWFC, Kaeru", "Jouez en ligne : Wiimmfi, AltWFC, Kaeru", "Gioca online: Wiimmfi, AltWFC, Kaeru", "\u30aa\u30f3\u30e9\u30a4\u30f3\u5bfe\u6226:Wiimmfi\u3001AltWFC\u3001Kaeru", "Jogue online: Wiimmfi, AltWFC, Kaeru", "\u5728\u7ebf\u6e38\u73a9\uff1aWiimmfi\u3001AltWFC\u3001Kaeru");
            a("Personalizar DNS", "Customize DNS", "DNS anpassen", "Personnaliser le DNS", "Personalizza DNS", "DNS\u3092\u30ab\u30b9\u30bf\u30de\u30a4\u30ba", "Personalizar DNS", "\u81ea\u5b9a\u4e49 DNS");
            a("Elige servidores, personalizados o ninguno", "Choose servers, custom ones or none", "W\u00e4hle Server, eigene oder keine", "Choisissez des serveurs, personnalis\u00e9s ou aucun", "Scegli server, personalizzati o nessuno", "\u30b5\u30fc\u30d0\u30fc\u3001\u30ab\u30b9\u30bf\u30e0\u3001\u306a\u3057\u304b\u3089\u9078\u3073\u307e\u3059", "Escolha servidores, personalizados ou nenhum", "\u9009\u62e9\u670d\u52a1\u5668\u3001\u81ea\u5b9a\u4e49\u6216\u4e0d\u4f7f\u7528");
            a("\u26a0 WFC desactivado, no tendr\u00e1s conexi\u00f3n", "\u26a0 WFC is off, you will have no connection", "\u26a0 WFC ist aus, du hast keine Verbindung", "\u26a0 WFC d\u00e9sactiv\u00e9, vous n'aurez pas de connexion", "\u26a0 WFC disattivato, non avrai connessione", "\u26a0 WFC\u304c\u30aa\u30d5\u306e\u305f\u3081\u3001\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093", "\u26a0 WFC desativado, voc\u00ea n\u00e3o ter\u00e1 conex\u00e3o", "\u26a0 WFC \u5df2\u5173\u95ed\uff0c\u5c06\u65e0\u6cd5\u8054\u7f51");
            a("Probar DNS WFC", "Test WFC DNS", "WFC-DNS testen", "Tester le DNS WFC", "Prova DNS WFC", "WFC\u306eDNS\u3092\u30c6\u30b9\u30c8", "Testar DNS WFC", "\u6d4b\u8bd5 WFC DNS");
            a("Comprueba si el DNS responde ahora mismo", "Checks whether the DNS responds right now", "Pr\u00fcft, ob der DNS gerade antwortet", "V\u00e9rifie si le DNS r\u00e9pond en ce moment", "Verifica se il DNS risponde in questo momento", "\u4ecaDNS\u304c\u5fdc\u7b54\u3059\u308b\u304b\u78ba\u8a8d\u3057\u307e\u3059", "Verifica se o DNS est\u00e1 respondendo agora", "\u68c0\u67e5 DNS \u5f53\u524d\u662f\u5426\u6709\u54cd\u5e94");
            a("Los BIOS y el firmware se guardan en una carpeta propia de la app: Android/data/com.dsemu.drastic/files/firmware/\nAl elegir una carpeta se COPIAN ah\u00ed (tus archivos originales no se tocan), as\u00ed no se pierden ni se desajustan si mueves la carpeta de datos de DraStic. Puedes borrarlos cuando quieras con \"Quitar BIOS\".", "The BIOS and firmware are stored in a folder of the app's own: Android/data/com.dsemu.drastic/files/firmware/\nWhen you choose a folder, the files are COPIED there (your original files are not touched), so they are not lost or out of sync if you move the DraStic data folder. You can delete them any time with \"Remove BIOS\".", "BIOS und Firmware werden in einem eigenen Ordner der App gespeichert: Android/data/com.dsemu.drastic/files/firmware/\nWenn du einen Ordner w\u00e4hlst, werden die Dateien dorthin KOPIERT (deine Originaldateien bleiben unver\u00e4ndert), damit sie nicht verloren gehen oder nicht mehr passen, wenn du den DraStic-Datenordner verschiebst. Du kannst sie jederzeit mit \"BIOS entfernen\" l\u00f6schen.", "Le BIOS et le firmware sont conserv\u00e9s dans un dossier propre \u00e0 l'application : Android/data/com.dsemu.drastic/files/firmware/\nQuand vous choisissez un dossier, les fichiers y sont COPI\u00c9S (vos fichiers d'origine ne sont pas modifi\u00e9s), ainsi ils ne se perdent pas et ne se d\u00e9synchronisent pas si vous d\u00e9placez le dossier de donn\u00e9es de DraStic. Vous pouvez les supprimer \u00e0 tout moment avec \u00ab Supprimer le BIOS \u00bb.", "Il BIOS e il firmware sono salvati in una cartella propria dell'app: Android/data/com.dsemu.drastic/files/firmware/\nScegliendo una cartella i file vengono COPIATI l\u00ec (i tuoi file originali non vengono toccati), cos\u00ec non si perdono n\u00e9 si disallineano se sposti la cartella dati di DraStic. Puoi eliminarli quando vuoi con \"Rimuovi BIOS\".", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306f\u3001\u30a2\u30d7\u30ea\u5c02\u7528\u306e\u30d5\u30a9\u30eb\u30c0\u306b\u4fdd\u5b58\u3055\u308c\u307e\u3059:Android/data/com.dsemu.drastic/files/firmware/\n\u30d5\u30a9\u30eb\u30c0\u3092\u9078\u3076\u3068\u3001\u30d5\u30a1\u30a4\u30eb\u304c\u305d\u3053\u306b\u30b3\u30d4\u30fc\u3055\u308c\u307e\u3059(\u5143\u306e\u30d5\u30a1\u30a4\u30eb\u306b\u306f\u624b\u3092\u52a0\u3048\u307e\u305b\u3093)\u3002DraStic\u306e\u30c7\u30fc\u30bf\u30d5\u30a9\u30eb\u30c0\u3092\u79fb\u52d5\u3057\u3066\u3082\u3001\u7d1b\u5931\u3057\u305f\u308a\u305a\u308c\u305f\u308a\u3057\u307e\u305b\u3093\u3002\u300cBIOS\u3092\u524a\u9664\u300d\u3067\u3044\u3064\u3067\u3082\u524a\u9664\u3067\u304d\u307e\u3059\u3002", "A BIOS e o firmware ficam guardados em uma pasta pr\u00f3pria do app: Android/data/com.dsemu.drastic/files/firmware/\nAo escolher uma pasta, os arquivos s\u00e3o COPIADOS para l\u00e1 (seus arquivos originais n\u00e3o s\u00e3o alterados), assim n\u00e3o se perdem nem ficam dessincronizados se voc\u00ea mover a pasta de dados do DraStic. Voc\u00ea pode apag\u00e1-los quando quiser com \"Remover BIOS\".", "BIOS \u548c\u56fa\u4ef6\u4fdd\u5b58\u5728\u5e94\u7528\u81ea\u5df1\u7684\u6587\u4ef6\u5939\u4e2d\uff1aAndroid/data/com.dsemu.drastic/files/firmware/\n\u9009\u62e9\u6587\u4ef6\u5939\u540e\uff0c\u6587\u4ef6\u4f1a\u88ab\u590d\u5236\u5230\u8fd9\u91cc\uff08\u4f60\u7684\u539f\u59cb\u6587\u4ef6\u4e0d\u4f1a\u88ab\u6539\u52a8\uff09\uff0c\u8fd9\u6837\u5373\u4f7f\u4f60\u79fb\u52a8 DraStic \u7684\u6570\u636e\u6587\u4ef6\u5939\uff0c\u5b83\u4eec\u4e5f\u4e0d\u4f1a\u4e22\u5931\u6216\u5931\u6548\u3002\u4f60\u53ef\u4ee5\u968f\u65f6\u901a\u8fc7\u201c\u79fb\u9664 BIOS\u201d\u5220\u9664\u5b83\u4eec\u3002");
            a("No encuentro la carpeta de destino o la carpeta del sistema de DraStic. No se copi\u00f3 nada.", "I can't find the destination folder or the DraStic system folder. Nothing was copied.", "Der Zielordner oder der DraStic-Systemordner wurde nicht gefunden. Es wurde nichts kopiert.", "Impossible de trouver le dossier de destination ou le dossier syst\u00e8me de DraStic. Rien n'a \u00e9t\u00e9 copi\u00e9.", "Non trovo la cartella di destinazione o la cartella di sistema di DraStic. Non \u00e8 stato copiato nulla.", "\u30b3\u30d4\u30fc\u5148\u30d5\u30a9\u30eb\u30c0\u307e\u305f\u306fDraStic\u306e\u30b7\u30b9\u30c6\u30e0\u30d5\u30a9\u30eb\u30c0\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093\u3002\u4f55\u3082\u30b3\u30d4\u30fc\u3055\u308c\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o encontrei a pasta de destino nem a pasta do sistema do DraStic. Nada foi copiado.", "\u627e\u4e0d\u5230\u76ee\u6807\u6587\u4ef6\u5939\u6216 DraStic \u7684\u7cfb\u7edf\u6587\u4ef6\u5939\u3002\u672a\u590d\u5236\u4efb\u4f55\u5185\u5bb9\u3002");
            a(" no se pudo copiar", " could not be copied", " konnte nicht kopiert werden", " n'a pas pu \u00eatre copi\u00e9", " non \u00e8 stato possibile copiare", " \u3092\u30b3\u30d4\u30fc\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", " n\u00e3o foi poss\u00edvel copiar", " \u65e0\u6cd5\u590d\u5236");
            a("\nQuedaron en Android/data/com.dsemu.drastic/files/firmware/", "\nThey remain in Android/data/com.dsemu.drastic/files/firmware/", "\nSie liegen in Android/data/com.dsemu.drastic/files/firmware/", "\nIls restent dans Android/data/com.dsemu.drastic/files/firmware/", "\nSono rimasti in Android/data/com.dsemu.drastic/files/firmware/", "\nAndroid/data/com.dsemu.drastic/files/firmware/ \u306b\u6b8b\u3063\u3066\u3044\u307e\u3059", "\nFicaram em Android/data/com.dsemu.drastic/files/firmware/", "\n\u5df2\u4fdd\u5b58\u5230 Android/data/com.dsemu.drastic/files/firmware/");
            a("Ahora no", "Not now", "Jetzt nicht", "Pas maintenant", "Non ora", "\u4eca\u306f\u3057\u306a\u3044", "Agora n\u00e3o", "\u6682\u4e0d");
            a("Copiar BIOS y firmware", "Copy BIOS and firmware", "BIOS und Firmware kopieren", "Copier le BIOS et le firmware", "Copia BIOS e firmware", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u30b3\u30d4\u30fc", "Copiar BIOS e firmware", "\u590d\u5236 BIOS \u548c\u56fa\u4ef6");
            a("Se copiar\u00e1n tus BIOS y firmware a Android/data/com.dsemu.drastic/files/firmware/ para que no se pierdan ni se desajusten si mueves la carpeta de datos de DraStic.\n\nTus archivos no se borran. Puedes quitar las copias cuando quieras con \"Quitar BIOS\" (en Firmware y BIOS).", "Your BIOS and firmware will be copied to Android/data/com.dsemu.drastic/files/firmware/ so they are not lost or out of sync if you move the DraStic data folder.\n\nYour files are not deleted. You can remove the copies any time with \"Remove BIOS\" (in Firmware and BIOS).", "Deine BIOS- und Firmware-Dateien werden nach Android/data/com.dsemu.drastic/files/firmware/ kopiert, damit sie nicht verloren gehen oder nicht mehr passen, wenn du den DraStic-Datenordner verschiebst.\n\nDeine Dateien werden nicht gel\u00f6scht. Die Kopien kannst du jederzeit mit \"BIOS entfernen\" (unter Firmware und BIOS) l\u00f6schen.", "Votre BIOS et votre firmware seront copi\u00e9s dans Android/data/com.dsemu.drastic/files/firmware/ pour ne pas \u00eatre perdus ni d\u00e9synchronis\u00e9s si vous d\u00e9placez le dossier de donn\u00e9es de DraStic.\n\nVos fichiers ne sont pas supprim\u00e9s. Vous pouvez supprimer les copies \u00e0 tout moment avec \u00ab Supprimer le BIOS \u00bb (dans Firmware et BIOS).", "Il tuo BIOS e il firmware verranno copiati in Android/data/com.dsemu.drastic/files/firmware/ cos\u00ec non si perdono n\u00e9 si disallineano se sposti la cartella dati di DraStic.\n\nI tuoi file non vengono eliminati. Puoi rimuovere le copie quando vuoi con \"Rimuovi BIOS\" (in Firmware e BIOS).", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092 Android/data/com.dsemu.drastic/files/firmware/ \u306b\u30b3\u30d4\u30fc\u3057\u307e\u3059\u3002DraStic\u306e\u30c7\u30fc\u30bf\u30d5\u30a9\u30eb\u30c0\u3092\u79fb\u52d5\u3057\u3066\u3082\u3001\u7d1b\u5931\u3057\u305f\u308a\u305a\u308c\u305f\u308a\u3057\u307e\u305b\u3093\u3002\n\n\u5143\u306e\u30d5\u30a1\u30a4\u30eb\u306f\u524a\u9664\u3055\u308c\u307e\u305b\u3093\u3002\u30b3\u30d4\u30fc\u306f\u300cBIOS\u3092\u524a\u9664\u300d(\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u300d\u5185)\u3067\u3044\u3064\u3067\u3082\u524a\u9664\u3067\u304d\u307e\u3059\u3002", "Sua BIOS e seu firmware ser\u00e3o copiados para Android/data/com.dsemu.drastic/files/firmware/ para que n\u00e3o se percam nem fiquem dessincronizados se voc\u00ea mover a pasta de dados do DraStic.\n\nSeus arquivos n\u00e3o s\u00e3o apagados. Voc\u00ea pode remover as c\u00f3pias quando quiser com \"Remover BIOS\" (em Firmware e BIOS).", "\u4f60\u7684 BIOS \u548c\u56fa\u4ef6\u5c06\u88ab\u590d\u5236\u5230 Android/data/com.dsemu.drastic/files/firmware/\uff0c\u8fd9\u6837\u5373\u4f7f\u4f60\u79fb\u52a8 DraStic \u7684\u6570\u636e\u6587\u4ef6\u5939\uff0c\u5b83\u4eec\u4e5f\u4e0d\u4f1a\u4e22\u5931\u6216\u5931\u6548\u3002\n\n\u4f60\u7684\u539f\u59cb\u6587\u4ef6\u4e0d\u4f1a\u88ab\u5220\u9664\u3002\u4f60\u53ef\u4ee5\u968f\u65f6\u901a\u8fc7\u201c\u79fb\u9664 BIOS\u201d\uff08\u5728\u201c\u56fa\u4ef6\u548c BIOS\u201d\u4e2d\uff09\u5220\u9664\u8fd9\u4e9b\u526f\u672c\u3002");
            a("Copiar", "Copy", "Kopieren", "Copier", "Copia", "\u30b3\u30d4\u30fc", "Copiar", "\u590d\u5236");
            a("Copiando BIOS y firmware...", "Copying BIOS and firmware...", "BIOS und Firmware werden kopiert...", "Copie du BIOS et du firmware...", "Copia di BIOS e firmware in corso...", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u30b3\u30d4\u30fc\u4e2d...", "Copiando BIOS e firmware...", "\u6b63\u5728\u590d\u5236 BIOS \u548c\u56fa\u4ef6\u2026\u2026");
            a("BIOS y firmware copiados", "BIOS and firmware copied", "BIOS und Firmware kopiert", "BIOS et firmware copi\u00e9s", "BIOS e firmware copiati", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u30b3\u30d4\u30fc\u3057\u307e\u3057\u305f", "BIOS e firmware copiados", "BIOS \u548c\u56fa\u4ef6\u5df2\u590d\u5236");
            a("Firmware del DS", "DS firmware", "DS-Firmware", "Firmware de la DS", "Firmware del DS", "DS\u306e\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2", "Firmware do DS", "DS \u56fa\u4ef6");
            a("no se pudo leer", "could not be read", "konnte nicht gelesen werden", "n'a pas pu \u00eatre lu", "impossibile da leggere", "\u8aad\u307f\u8fbc\u3081\u307e\u305b\u3093\u3067\u3057\u305f", "n\u00e3o foi poss\u00edvel ler", "\u65e0\u6cd5\u8bfb\u53d6");
            a("Arrancar juego desde firmware", "Boot game from firmware", "Spiel \u00fcber die Firmware starten", "D\u00e9marrer le jeu depuis le firmware", "Avvia il gioco dal firmware", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304b\u3089\u30b2\u30fc\u30e0\u3092\u8d77\u52d5", "Iniciar jogo pelo firmware", "\u4ece\u56fa\u4ef6\u542f\u52a8\u6e38\u620f");
            a("Nueva partida", "New game", "Neues Spiel", "Nouvelle partie", "Nuova partita", "\u30cb\u30e5\u30fc\u30b2\u30fc\u30e0", "Novo jogo", "\u65b0\u6e38\u620f");
        }

        private static void load1() {
            a("Firmware no encontrado", "Firmware not found", "Firmware nicht gefunden", "Firmware introuvable", "Firmware non trovato", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093", "Firmware n\u00e3o encontrado", "\u672a\u627e\u5230\u56fa\u4ef6");
            a("\"Usar Firmware y Bios\" estaba en S\u00cd, pero no se encontraron los archivos completos en la carpeta fija de la app. Este juego se abri\u00f3 sin firmware y la opci\u00f3n pas\u00f3 a NO.\n\n", "\"Use Firmware and BIOS\" was set to YES, but the complete files were not found in the app's fixed folder. This game was opened without firmware and the option was switched to NO.\n\n", "\u201eFirmware und BIOS verwenden\u201c stand auf JA, aber die vollst\u00e4ndigen Dateien wurden im festen App-Ordner nicht gefunden. Dieses Spiel wurde ohne Firmware ge\u00f6ffnet und die Option wurde auf NEIN gesetzt.\n\n", "\u00ab Utiliser le firmware et le BIOS \u00bb \u00e9tait sur OUI, mais les fichiers complets n'ont pas \u00e9t\u00e9 trouv\u00e9s dans le dossier fixe de l'application. Ce jeu s'est ouvert sans firmware et l'option est pass\u00e9e sur NON.\n\n", "\"Usa firmware e BIOS\" era su S\u00cc, ma i file completi non sono stati trovati nella cartella fissa dell'app. Questo gioco \u00e8 stato aperto senza firmware e l'opzione \u00e8 passata a NO.\n\n", "\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046\u300d\u304c\u30aa\u30f3\u3067\u3057\u305f\u304c\u3001\u30a2\u30d7\u30ea\u306e\u56fa\u5b9a\u30d5\u30a9\u30eb\u30c0\u306b\u5b8c\u5168\u306a\u30d5\u30a1\u30a4\u30eb\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u3053\u306e\u30b2\u30fc\u30e0\u306f\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306a\u3057\u3067\u8d77\u52d5\u3057\u3001\u8a2d\u5b9a\u306f\u30aa\u30d5\u306b\u306a\u308a\u307e\u3057\u305f\u3002\n\n", "\"Usar firmware e BIOS\" estava em SIM, mas os arquivos completos n\u00e3o foram encontrados na pasta fixa do app. Este jogo foi aberto sem firmware e a op\u00e7\u00e3o voltou para N\u00c3O.\n\n", "\u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\u201d\u4e4b\u524d\u8bbe\u4e3a\u201c\u662f\u201d\uff0c\u4f46\u5728\u5e94\u7528\u7684\u56fa\u5b9a\u6587\u4ef6\u5939\u4e2d\u6ca1\u6709\u627e\u5230\u5b8c\u6574\u7684\u6587\u4ef6\u3002\u6b64\u6e38\u620f\u5df2\u5728\u6ca1\u6709\u56fa\u4ef6\u7684\u60c5\u51b5\u4e0b\u6253\u5f00\uff0c\u8be5\u9009\u9879\u5df2\u6539\u4e3a\u201c\u5426\u201d\u3002\n\n");
            a("\n\nDespu\u00e9s vuelve a activar \"Usar Firmware y Bios\".", "\n\nThen turn \"Use Firmware and BIOS\" back on.", "\n\nSchalte danach \u201eFirmware und BIOS verwenden\u201c wieder ein.", "\n\nR\u00e9activez ensuite \u00ab Utiliser le firmware et le BIOS \u00bb.", "\n\nPoi riattiva \"Usa firmware e BIOS\".", "\n\n\u305d\u306e\u5f8c\u3001\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046\u300d\u3092\u518d\u3073\u30aa\u30f3\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "\n\nDepois, ative novamente \"Usar firmware e BIOS\".", "\n\n\u4e4b\u540e\u8bf7\u91cd\u65b0\u5f00\u542f\u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\u201d\u3002");
            a("Elegir carpeta", "Choose folder", "Ordner w\u00e4hlen", "Choisir un dossier", "Scegli cartella", "\u30d5\u30a9\u30eb\u30c0\u3092\u9078\u3076", "Escolher pasta", "\u9009\u62e9\u6587\u4ef6\u5939");
            a("Copiar de system", "Copy from system", "Aus system kopieren", "Copier depuis system", "Copia da system", "system\u304b\u3089\u30b3\u30d4\u30fc", "Copiar de system", "\u4ece system \u590d\u5236");
            a(" bytes)", " bytes)", " Bytes)", " octets)", " byte)", " \u30d0\u30a4\u30c8)", " bytes)", " \u5b57\u8282)");
            a(" \u2014 falta", " \u2014 missing", " \u2014 fehlt", " \u2014 manquant", " \u2014 mancante", " \u2014 \u898b\u3064\u304b\u308a\u307e\u305b\u3093", " \u2014 faltando", " \u2014 \u7f3a\u5931");
            a(" (est\u00e1 en la carpeta del sistema de DraStic: se puede copiar)", " (it is in the DraStic system folder: it can be copied)", " (liegt im DraStic-Systemordner: kann kopiert werden)", " (il se trouve dans le dossier syst\u00e8me de DraStic : il peut \u00eatre copi\u00e9)", " (\u00e8 nella cartella di sistema di DraStic: si pu\u00f2 copiare)", " (DraStic\u306e\u30b7\u30b9\u30c6\u30e0\u30d5\u30a9\u30eb\u30c0\u306b\u3042\u308a\u307e\u3059:\u30b3\u30d4\u30fc\u3067\u304d\u307e\u3059)", " (est\u00e1 na pasta do sistema do DraStic: pode ser copiado)", " (\u4f4d\u4e8e DraStic \u7684\u7cfb\u7edf\u6587\u4ef6\u5939\u4e2d\uff1a\u53ef\u4ee5\u590d\u5236)");
            a(" \u2014 mide ", " \u2014 is ", " \u2014 ist ", " \u2014 fait ", " \u2014 \u00e8 di ", " \u2014 \u30b5\u30a4\u30ba\u306f", " \u2014 tem ", " \u2014 \u5927\u5c0f\u4e3a ");
            a(", debe medir ", ", must be ", ", muss ", ", doit faire ", ", deve essere di ", "\u3001\u5fc5\u8981\u306a\u30b5\u30a4\u30ba\u306f", ", deveria ter ", "\uff0c\u5e94\u4e3a ");
            a("Firmware y BIOS (DS)", "Firmware and BIOS (DS)", "Firmware und BIOS (DS)", "Firmware et BIOS (DS)", "Firmware e BIOS (DS)", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS(DS)", "Firmware e BIOS (DS)", "\u56fa\u4ef6\u548c BIOS (DS)");
            a("Para arrancar un juego desde el firmware (men\u00fa del DS, Descarga DS) hacen falta estos archivos:\n\n", "To boot a game from the firmware (DS menu, DS Download Play) these files are needed:\n\n", "Um ein Spiel \u00fcber die Firmware zu starten (DS-Men\u00fc, DS-Download-Spiel), werden diese Dateien ben\u00f6tigt:\n\n", "Pour d\u00e9marrer un jeu depuis le firmware (menu de la DS, T\u00e9l\u00e9chargement DS), ces fichiers sont n\u00e9cessaires :\n\n", "Per avviare un gioco dal firmware (menu del DS, Download DS) servono questi file:\n\n", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304b\u3089\u30b2\u30fc\u30e0(DS\u30e1\u30cb\u30e5\u30fc\u3001DS\u30c0\u30a6\u30f3\u30ed\u30fc\u30c9\u30d7\u30ec\u30a4)\u3092\u8d77\u52d5\u3059\u308b\u306b\u306f\u3001\u6b21\u306e\u30d5\u30a1\u30a4\u30eb\u304c\u5fc5\u8981\u3067\u3059:\n\n", "Para iniciar um jogo pelo firmware (menu do DS, DS Download Play) s\u00e3o necess\u00e1rios estes arquivos:\n\n", "\u8981\u4ece\u56fa\u4ef6\u542f\u52a8\u6e38\u620f\uff08DS \u7cfb\u7edf\u83dc\u5355\u3001DS Download Play\uff09\uff0c\u9700\u8981\u4ee5\u4e0b\u6587\u4ef6\uff1a\n\n");
            a("\nElige la carpeta donde los tienes y se copian solos (si est\u00e1n en una subcarpeta tambi\u00e9n los encuentra). Acepta esos nombres o bios7.bin, bios9.bin y firmware.bin.\n\n", "\nChoose the folder where you have them and they are copied automatically (it also finds them in a subfolder). It accepts those names or bios7.bin, bios9.bin and firmware.bin.\n\n", "\nW\u00e4hle den Ordner, in dem du sie hast, und sie werden automatisch kopiert (auch in einem Unterordner werden sie gefunden). Diese Namen oder bios7.bin, bios9.bin und firmware.bin werden akzeptiert.\n\n", "\nChoisissez le dossier o\u00f9 vous les avez et ils sont copi\u00e9s automatiquement (ils sont aussi trouv\u00e9s dans un sous-dossier). Ces noms ou bios7.bin, bios9.bin et firmware.bin sont accept\u00e9s.\n\n", "\nScegli la cartella in cui li hai e verranno copiati automaticamente (li trova anche in una sottocartella). Accetta questi nomi oppure bios7.bin, bios9.bin e firmware.bin.\n\n", "\n\u30d5\u30a1\u30a4\u30eb\u304c\u3042\u308b\u30d5\u30a9\u30eb\u30c0\u3092\u9078\u3076\u3068\u3001\u81ea\u52d5\u3067\u30b3\u30d4\u30fc\u3055\u308c\u307e\u3059(\u30b5\u30d6\u30d5\u30a9\u30eb\u30c0\u5185\u3082\u691c\u7d22\u3057\u307e\u3059)\u3002\u3053\u308c\u3089\u306e\u540d\u524d\u3001\u307e\u305f\u306f bios7.bin\u3001bios9.bin\u3001firmware.bin \u304c\u4f7f\u3048\u307e\u3059\u3002\n\n", "\nEscolha a pasta onde voc\u00ea os tem e eles ser\u00e3o copiados automaticamente (tamb\u00e9m os encontra em uma subpasta). Aceita esses nomes ou bios7.bin, bios9.bin e firmware.bin.\n\n", "\n\u9009\u62e9\u5b58\u653e\u8fd9\u4e9b\u6587\u4ef6\u7684\u6587\u4ef6\u5939\uff0c\u5b83\u4eec\u4f1a\u88ab\u81ea\u52a8\u590d\u5236\uff08\u653e\u5728\u5b50\u6587\u4ef6\u5939\u91cc\u4e5f\u80fd\u627e\u5230\uff09\u3002\u4e5f\u63a5\u53d7 bios7.bin\u3001bios9.bin \u548c firmware.bin \u8fd9\u4e9b\u6587\u4ef6\u540d\u3002\n\n");
            a("\n\n\u00daltima carpeta elegida: ", "\n\nLast folder chosen: ", "\n\nZuletzt gew\u00e4hlter Ordner: ", "\n\nDernier dossier choisi : ", "\n\nUltima cartella scelta: ", "\n\n\u6700\u5f8c\u306b\u9078\u3093\u3060\u30d5\u30a9\u30eb\u30c0:", "\n\n\u00daltima pasta escolhida: ", "\n\n\u4e0a\u6b21\u9009\u62e9\u7684\u6587\u4ef6\u5939\uff1a");
            a("\n\nDespu\u00e9s, en Nueva partida > 3 puntos > \"Usar Firmware y Bios\", elige S\u00cd.", "\n\nThen, in New game > 3 dots > \"Use Firmware and BIOS\", choose YES.", "\n\nW\u00e4hle danach unter Neues Spiel > 3 Punkte > \u201eFirmware und BIOS verwenden\u201c JA.", "\n\nEnsuite, dans Nouvelle partie > 3 points > \u00ab Utiliser le firmware et le BIOS \u00bb, choisissez OUI.", "\n\nPoi, in Nuova partita > 3 puntini > \"Usa firmware e BIOS\", scegli S\u00cc.", "\n\n\u305d\u306e\u5f8c\u3001\u30cb\u30e5\u30fc\u30b2\u30fc\u30e0 > 3\u70b9\u30e1\u30cb\u30e5\u30fc > \u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046\u300d\u3067\u300c\u306f\u3044\u300d\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", "\n\nDepois, em Novo jogo > 3 pontos > \"Usar firmware e BIOS\", escolha SIM.", "\n\n\u7136\u540e\u5728 \u65b0\u6e38\u620f > \u4e09\u4e2a\u70b9 > \u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\u201d\u4e2d\u9009\u62e9\u201c\u662f\u201d\u3002");
            a("Quitar BIOS", "Remove BIOS", "BIOS entfernen", "Supprimer le BIOS", "Rimuovi BIOS", "BIOS\u3092\u524a\u9664", "Remover BIOS", "\u79fb\u9664 BIOS");
            a("Todav\u00eda no hay log. Abre un juego con \"Usar Firmware y Bios: S\u00cd\", espera unos 20 segundos y vuelve aqu\u00ed.\n\nBuscado en: ", "There is no log yet. Open a game with \"Use Firmware and BIOS: YES\", wait about 20 seconds and come back here.\n\nSearched in: ", "Es gibt noch kein Log. \u00d6ffne ein Spiel mit \u201eFirmware und BIOS verwenden: JA\u201c, warte etwa 20 Sekunden und komm dann hierher zur\u00fcck.\n\nGesucht in: ", "Il n'y a pas encore de journal. Ouvrez un jeu avec \u00ab Utiliser le firmware et le BIOS : OUI \u00bb, attendez environ 20 secondes et revenez ici.\n\nRecherch\u00e9 dans : ", "Non c'\u00e8 ancora nessun log. Apri un gioco con \"Usa firmware e BIOS: S\u00cc\", aspetta circa 20 secondi e torna qui.\n\nCercato in: ", "\u307e\u3060\u30ed\u30b0\u304c\u3042\u308a\u307e\u305b\u3093\u3002\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u306f\u3044\u300d\u3067\u30b2\u30fc\u30e0\u3092\u958b\u304d\u3001\u7d0420\u79d2\u5f85\u3063\u3066\u304b\u3089\u3053\u3053\u306b\u623b\u3063\u3066\u304f\u3060\u3055\u3044\u3002\n\n\u691c\u7d22\u5834\u6240:", "Ainda n\u00e3o h\u00e1 log. Abra um jogo com \"Usar firmware e BIOS: SIM\", espere cerca de 20 segundos e volte aqui.\n\nProcurado em: ", "\u8fd8\u6ca1\u6709\u65e5\u5fd7\u3002\u8bf7\u5728\u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u662f\u201d\u7684\u72b6\u6001\u4e0b\u6253\u5f00\u4e00\u4e2a\u6e38\u620f\uff0c\u7b49\u5f85\u7ea6 20 \u79d2\u540e\u518d\u56de\u5230\u8fd9\u91cc\u3002\n\n\u67e5\u627e\u4f4d\u7f6e\uff1a");
            a("(sin carpeta)", "(no folder)", "(kein Ordner)", "(aucun dossier)", "(nessuna cartella)", "(\u30d5\u30a9\u30eb\u30c0\u306a\u3057)", "(sem pasta)", "\uff08\u65e0\u6587\u4ef6\u5939\uff09");
            a("Archivo: ", "File: ", "Datei: ", "Fichier : ", "File: ", "\u30d5\u30a1\u30a4\u30eb:", "Arquivo: ", "\u6587\u4ef6\uff1a");
            a("Comandos al cartucho (", "Commands to the cartridge (", "Befehle an das Modul (", "Commandes envoy\u00e9es \u00e0 la cartouche (", "Comandi alla cartuccia (", "\u30ab\u30fc\u30c8\u30ea\u30c3\u30b8\u3078\u306e\u30b3\u30de\u30f3\u30c9(", "Comandos ao cartucho (", "\u53d1\u9001\u7ed9\u5361\u5e26\u7684\u547d\u4ee4 (");
            a("(ninguno: el firmware nunca habl\u00f3 con el cartucho, o no se activ\u00f3 el modo)\n", "(none: the firmware never talked to the cartridge, or the mode was not enabled)\n", "(keine: Die Firmware hat nie mit dem Modul gesprochen oder der Modus wurde nicht aktiviert)\n", "(aucune : le firmware n'a jamais communiqu\u00e9 avec la cartouche, ou le mode n'a pas \u00e9t\u00e9 activ\u00e9)\n", "(nessuno: il firmware non ha mai comunicato con la cartuccia, oppure la modalit\u00e0 non \u00e8 stata attivata)\n", "(\u306a\u3057:\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304c\u30ab\u30fc\u30c8\u30ea\u30c3\u30b8\u3068\u901a\u4fe1\u3057\u306a\u304b\u3063\u305f\u304b\u3001\u30e2\u30fc\u30c9\u304c\u6709\u52b9\u306b\u306a\u3063\u3066\u3044\u307e\u305b\u3093)\n", "(nenhum: o firmware nunca falou com o cartucho, ou o modo n\u00e3o foi ativado)\n", "\uff08\u65e0\uff1a\u56fa\u4ef6\u4ece\u672a\u4e0e\u5361\u5e26\u901a\u4fe1\uff0c\u6216\u672a\u542f\u7528\u8be5\u6a21\u5f0f\uff09\n");
            a("\nEstado de la CPU (\u00faltimos):\n", "\nCPU state (latest):\n", "\nCPU-Status (zuletzt):\n", "\n\u00c9tat du CPU (derniers) :\n", "\nStato della CPU (ultimi):\n", "\nCPU\u306e\u72b6\u614b(\u6700\u65b0):\n", "\nEstado da CPU (\u00faltimos):\n", "\nCPU \u72b6\u6001\uff08\u6700\u8fd1\uff09\uff1a\n");
            a("\n\u00daltimos estados:\n", "\nLatest states:\n", "\nLetzte Zust\u00e4nde:\n", "\nDerniers \u00e9tats :\n", "\nUltimi stati:\n", "\n\u6700\u65b0\u306e\u72b6\u614b:\n", "\n\u00daltimos estados:\n", "\n\u6700\u8fd1\u7684\u72b6\u6001\uff1a\n");
            a("No se pudo leer el log: ", "Could not read the log: ", "Das Log konnte nicht gelesen werden: ", "Impossible de lire le journal : ", "Impossibile leggere il log: ", "\u30ed\u30b0\u3092\u8aad\u307f\u8fbc\u3081\u307e\u305b\u3093\u3067\u3057\u305f:", "N\u00e3o foi poss\u00edvel ler o log: ", "\u65e0\u6cd5\u8bfb\u53d6\u65e5\u5fd7\uff1a");
            a("Log del firmware", "Firmware log", "Firmware-Log", "Journal du firmware", "Log del firmware", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306e\u30ed\u30b0", "Log do firmware", "\u56fa\u4ef6\u65e5\u5fd7");
            a("Copiado", "Copied", "Kopiert", "Copi\u00e9", "Copiato", "\u30b3\u30d4\u30fc\u3057\u307e\u3057\u305f", "Copiado", "\u5df2\u590d\u5236");
            a("No se pudo abrir el selector de carpetas", "Could not open the folder picker", "Der Ordnerw\u00e4hler konnte nicht ge\u00f6ffnet werden", "Impossible d'ouvrir le s\u00e9lecteur de dossier", "Impossibile aprire il selettore di cartelle", "\u30d5\u30a9\u30eb\u30c0\u9078\u629e\u3092\u958b\u3051\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel abrir o seletor de pastas", "\u65e0\u6cd5\u6253\u5f00\u6587\u4ef6\u5939\u9009\u62e9\u5668");
            a("Copiando firmware...", "Copying firmware...", "Firmware wird kopiert...", "Copie du firmware...", "Copia del firmware in corso...", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u30b3\u30d4\u30fc\u4e2d...", "Copiando firmware...", "\u6b63\u5728\u590d\u5236\u56fa\u4ef6\u2026\u2026");
            a("\n\nPara usarlo, activa \"Usar Firmware y Bios: S\u00cd\" en los 3 puntos de Nueva partida.", "\n\nTo use it, turn on \"Use Firmware and BIOS: YES\" in the 3 dots of New game.", "\n\nUm sie zu nutzen, aktiviere \u201eFirmware und BIOS verwenden: JA\u201c unter den 3 Punkten von Neues Spiel.", "\n\nPour l'utiliser, activez \u00ab Utiliser le firmware et le BIOS : OUI \u00bb dans les 3 points de Nouvelle partie.", "\n\nPer usarlo, attiva \"Usa firmware e BIOS: S\u00cc\" nei 3 puntini di Nuova partita.", "\n\n\u4f7f\u7528\u3059\u308b\u306b\u306f\u3001\u30cb\u30e5\u30fc\u30b2\u30fc\u30e0\u306e3\u70b9\u30e1\u30cb\u30e5\u30fc\u3067\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u306f\u3044\u300d\u3092\u30aa\u30f3\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "\n\nPara us\u00e1-lo, ative \"Usar firmware e BIOS: SIM\" nos 3 pontos de Novo jogo.", "\n\n\u8981\u4f7f\u7528\u5b83\uff0c\u8bf7\u5728\u201c\u65b0\u6e38\u620f\u201d\u7684\u4e09\u4e2a\u70b9\u83dc\u5355\u4e2d\u5f00\u542f\u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u662f\u201d\u3002");
            a("No pude crear la carpeta Android/data/com.dsemu.drastic/files/firmware. No se copi\u00f3 nada.", "I could not create the folder Android/data/com.dsemu.drastic/files/firmware. Nothing was copied.", "Der Ordner Android/data/com.dsemu.drastic/files/firmware konnte nicht erstellt werden. Es wurde nichts kopiert.", "Impossible de cr\u00e9er le dossier Android/data/com.dsemu.drastic/files/firmware. Rien n'a \u00e9t\u00e9 copi\u00e9.", "Non sono riuscito a creare la cartella Android/data/com.dsemu.drastic/files/firmware. Non \u00e8 stato copiato nulla.", "\u30d5\u30a9\u30eb\u30c0 Android/data/com.dsemu.drastic/files/firmware \u3092\u4f5c\u6210\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u4f55\u3082\u30b3\u30d4\u30fc\u3055\u308c\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o consegui criar a pasta Android/data/com.dsemu.drastic/files/firmware. Nada foi copiado.", "\u65e0\u6cd5\u521b\u5efa\u6587\u4ef6\u5939 Android/data/com.dsemu.drastic/files/firmware\u3002\u672a\u590d\u5236\u4efb\u4f55\u5185\u5bb9\u3002");
            a(" \u2014 encontr\u00e9 ", " \u2014 found ", " \u2014 gefunden: ", " \u2014 trouv\u00e9 : ", " \u2014 trovato: ", " \u2014 \u898b\u3064\u304b\u3063\u305f\u3082\u306e:", " \u2014 encontrei ", " \u2014 \u627e\u5230\u4e86 ");
            a(" pero mide ", " but it is ", " aber es ist ", " mais il fait ", " ma \u00e8 di ", " \u3067\u3059\u304c\u3001\u30b5\u30a4\u30ba\u306f", " mas tem ", " \u4f46\u5927\u5c0f\u4e3a ");
            a(" y debe medir ", " and it must be ", " und es muss ", " et il doit faire ", " e deve essere di ", " \u3001\u5fc5\u8981\u306a\u30b5\u30a4\u30ba\u306f", " e deveria ter ", "\uff0c\u5e94\u4e3a ");
            a(" \u2014 no est\u00e1 en esa carpeta", " \u2014 not in that folder", " \u2014 nicht in diesem Ordner", " \u2014 absent de ce dossier", " \u2014 non \u00e8 in quella cartella", " \u2014 \u305d\u306e\u30d5\u30a9\u30eb\u30c0\u306b\u306f\u3042\u308a\u307e\u305b\u3093", " \u2014 n\u00e3o est\u00e1 nessa pasta", " \u2014 \u4e0d\u5728\u8be5\u6587\u4ef6\u5939\u4e2d");
            a("no se pudo guardar el archivo", "the file could not be saved", "die Datei konnte nicht gespeichert werden", "le fichier n'a pas pu \u00eatre enregistr\u00e9", "impossibile salvare il file", "\u30d5\u30a1\u30a4\u30eb\u3092\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", "n\u00e3o foi poss\u00edvel salvar o arquivo", "\u65e0\u6cd5\u4fdd\u5b58\u6587\u4ef6");
            a(" \u2014 error al copiar: ", " \u2014 copy error: ", " \u2014 Kopierfehler: ", " \u2014 erreur de copie : ", " \u2014 errore di copia: ", " \u2014 \u30b3\u30d4\u30fc\u30a8\u30e9\u30fc:", " \u2014 erro ao copiar: ", " \u2014 \u590d\u5236\u51fa\u9519\uff1a");
            a(" (de ", " (of ", " (von ", " (sur ", " (di ", " (/", " (de ", " (\u6765\u81ea ");
            a(" \u2014 la copia no qued\u00f3 completa (", " \u2014 the copy is incomplete (", " \u2014 die Kopie ist unvollst\u00e4ndig (", " \u2014 la copie est incompl\u00e8te (", " \u2014 la copia non \u00e8 completa (", " \u2014 \u30b3\u30d4\u30fc\u304c\u4e0d\u5b8c\u5168\u3067\u3059(", " \u2014 a c\u00f3pia n\u00e3o ficou completa (", " \u2014 \u590d\u5236\u4e0d\u5b8c\u6574 (");
            a("Copiado a Android/data/com.dsemu.drastic/files/firmware/\n\n", "Copied to Android/data/com.dsemu.drastic/files/firmware/\n\n", "Kopiert nach Android/data/com.dsemu.drastic/files/firmware/\n\n", "Copi\u00e9 dans Android/data/com.dsemu.drastic/files/firmware/\n\n", "Copiato in Android/data/com.dsemu.drastic/files/firmware/\n\n", "Android/data/com.dsemu.drastic/files/firmware/ \u306b\u30b3\u30d4\u30fc\u3057\u307e\u3057\u305f\n\n", "Copiado para Android/data/com.dsemu.drastic/files/firmware/\n\n", "\u5df2\u590d\u5236\u5230 Android/data/com.dsemu.drastic/files/firmware/\n\n");
            a("\nListo. Ahora, en Nueva partida > 3 puntos > \"Usar Firmware y Bios\", elige S\u00cd.", "\nDone. Now, in New game > 3 dots > \"Use Firmware and BIOS\", choose YES.", "\nFertig. W\u00e4hle jetzt unter Neues Spiel > 3 Punkte > \u201eFirmware und BIOS verwenden\u201c JA.", "\nTermin\u00e9. Maintenant, dans Nouvelle partie > 3 points > \u00ab Utiliser le firmware et le BIOS \u00bb, choisissez OUI.", "\nFatto. Ora, in Nuova partita > 3 puntini > \"Usa firmware e BIOS\", scegli S\u00cc.", "\n\u5b8c\u4e86\u3002\u30cb\u30e5\u30fc\u30b2\u30fc\u30e0\u306e3\u70b9\u30e1\u30cb\u30e5\u30fc > \u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046\u300d\u3067\u300c\u306f\u3044\u300d\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", "\nPronto. Agora, em Novo jogo > 3 pontos > \"Usar firmware e BIOS\", escolha SIM.", "\n\u5b8c\u6210\u3002\u73b0\u5728\u8bf7\u5728 \u65b0\u6e38\u620f > \u4e09\u4e2a\u70b9 > \u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\u201d\u4e2d\u9009\u62e9\u201c\u662f\u201d\u3002");
            a("\nFalta algo. Elige otra carpeta o revisa los nombres y tama\u00f1os (16384, 4096 y 262144 bytes).", "\nSomething is missing. Choose another folder or check the names and sizes (16384, 4096 and 262144 bytes).", "\nEtwas fehlt. W\u00e4hle einen anderen Ordner oder pr\u00fcfe Namen und Gr\u00f6\u00dfen (16384, 4096 und 262144 Bytes).", "\nIl manque quelque chose. Choisissez un autre dossier ou v\u00e9rifiez les noms et les tailles (16384, 4096 et 262144 octets).", "\nManca qualcosa. Scegli un'altra cartella o controlla nomi e dimensioni (16384, 4096 e 262144 byte).", "\n\u8db3\u308a\u306a\u3044\u3082\u306e\u304c\u3042\u308a\u307e\u3059\u3002\u5225\u306e\u30d5\u30a9\u30eb\u30c0\u3092\u9078\u3076\u304b\u3001\u540d\u524d\u3068\u30b5\u30a4\u30ba(16384\u30014096\u3001262144\u30d0\u30a4\u30c8)\u3092\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "\nFalta alguma coisa. Escolha outra pasta ou confira os nomes e tamanhos (16384, 4096 e 262144 bytes).", "\n\u6709\u6587\u4ef6\u7f3a\u5931\u3002\u8bf7\u9009\u62e9\u5176\u4ed6\u6587\u4ef6\u5939\uff0c\u6216\u68c0\u67e5\u6587\u4ef6\u540d\u548c\u5927\u5c0f\uff0816384\u30014096 \u548c 262144 \u5b57\u8282\uff09\u3002");
            a("No se pudo copiar el firmware: ", "Could not copy the firmware: ", "Die Firmware konnte nicht kopiert werden: ", "Impossible de copier le firmware : ", "Impossibile copiare il firmware: ", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u30b3\u30d4\u30fc\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f:", "N\u00e3o foi poss\u00edvel copiar o firmware: ", "\u65e0\u6cd5\u590d\u5236\u56fa\u4ef6\uff1a");
            a("Usar Firmware y Bios: SI / NO", "Use Firmware and BIOS: YES / NO", "Firmware und BIOS verwenden: JA / NEIN", "Utiliser le firmware et le BIOS : OUI / NON", "Usa firmware e BIOS: S\u00cc / NO", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u306f\u3044 / \u3044\u3044\u3048", "Usar firmware e BIOS: SIM / N\u00c3O", "\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u662f / \u5426");
            a("Mas opciones", "More options", "Weitere Optionen", "Plus d'options", "Altre opzioni", "\u305d\u306e\u4ed6\u306e\u30aa\u30d7\u30b7\u30e7\u30f3", "Mais op\u00e7\u00f5es", "\u66f4\u591a\u9009\u9879");
            a("Usar Firmware y Bios: ", "Use Firmware and BIOS: ", "Firmware und BIOS verwenden: ", "Utiliser le firmware et le BIOS : ", "Usa firmware e BIOS: ", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:", "Usar firmware e BIOS: ", "\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a");
            a("S\u00cd", "YES", "JA", "OUI", "S\u00cc", "\u306f\u3044", "SIM", "\u662f");
            a("NO", "NO", "NEIN", "NON", "NO", "\u3044\u3044\u3048", "N\u00c3O", "\u5426");
            a("Usar Firmware y Bios", "Use Firmware and BIOS", "Firmware und BIOS verwenden", "Utiliser le firmware et le BIOS", "Usa firmware e BIOS", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046", "Usar firmware e BIOS", "\u4f7f\u7528\u56fa\u4ef6\u548c BIOS");
            a("Ahora: ", "Now: ", "Jetzt: ", "Actuellement : ", "Ora: ", "\u73fe\u5728:", "Agora: ", "\u5f53\u524d\uff1a");
            a("\n\nS\u00cd: los juegos arrancan pasando por el firmware del DS (men\u00fa del sistema, Descarga DS), con su cartucho puesto. Es una prueba.\nNO: arranque normal.\n\nNecesita nds_bios_arm7.bin, nds_bios_arm9.bin y nds_firmware.bin; se eligen con el bot\u00f3n Firmware y BIOS en Configurar opciones. Se aplica al abrir el siguiente juego.", "\n\nYES: games start by going through the DS firmware (system menu, DS Download Play), with their cartridge inserted. This is an experiment.\nNO: normal boot.\n\nIt needs nds_bios_arm7.bin, nds_bios_arm9.bin and nds_firmware.bin; they are chosen with the Firmware and BIOS button in Configure options. It applies when the next game is opened.", "\n\nJA: Spiele starten \u00fcber die DS-Firmware (Systemmen\u00fc, DS-Download-Spiel) mit eingelegtem Modul. Das ist ein Test.\nNEIN: normaler Start.\n\nBen\u00f6tigt nds_bios_arm7.bin, nds_bios_arm9.bin und nds_firmware.bin; sie werden mit der Schaltfl\u00e4che Firmware und BIOS unter Optionen konfigurieren gew\u00e4hlt. Gilt beim \u00d6ffnen des n\u00e4chsten Spiels.", "\n\nOUI : les jeux d\u00e9marrent en passant par le firmware de la DS (menu syst\u00e8me, T\u00e9l\u00e9chargement DS), avec leur cartouche ins\u00e9r\u00e9e. C'est un essai.\nNON : d\u00e9marrage normal.\n\nN\u00e9cessite nds_bios_arm7.bin, nds_bios_arm9.bin et nds_firmware.bin ; ils se choisissent avec le bouton Firmware et BIOS dans Configurer les options. S'applique \u00e0 l'ouverture du jeu suivant.", "\n\nS\u00cc: i giochi si avviano passando dal firmware del DS (menu di sistema, Download DS), con la cartuccia inserita. \u00c8 una prova.\nNO: avvio normale.\n\nServono nds_bios_arm7.bin, nds_bios_arm9.bin e nds_firmware.bin; si scelgono con il pulsante Firmware e BIOS in Configura opzioni. Si applica all'apertura del gioco successivo.", "\n\n\u306f\u3044:\u30b2\u30fc\u30e0\u306fDS\u306e\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2(\u30b7\u30b9\u30c6\u30e0\u30e1\u30cb\u30e5\u30fc\u3001DS\u30c0\u30a6\u30f3\u30ed\u30fc\u30c9\u30d7\u30ec\u30a4)\u3092\u7d4c\u7531\u3057\u3001\u30ab\u30fc\u30c8\u30ea\u30c3\u30b8\u3092\u633f\u3057\u305f\u72b6\u614b\u3067\u8d77\u52d5\u3057\u307e\u3059\u3002\u8a66\u9a13\u7684\u306a\u6a5f\u80fd\u3067\u3059\u3002\n\u3044\u3044\u3048:\u901a\u5e38\u306e\u8d77\u52d5\u3002\n\nnds_bios_arm7.bin\u3001nds_bios_arm9.bin\u3001nds_firmware.bin \u304c\u5fc5\u8981\u3067\u3059\u3002\u300c\u30aa\u30d7\u30b7\u30e7\u30f3\u8a2d\u5b9a\u300d\u306e\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u300d\u30dc\u30bf\u30f3\u3067\u9078\u3073\u307e\u3059\u3002\u6b21\u306b\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u53cd\u6620\u3055\u308c\u307e\u3059\u3002", "\n\nSIM: os jogos iniciam passando pelo firmware do DS (menu do sistema, DS Download Play), com o cartucho inserido. \u00c9 um teste.\nN\u00c3O: inicializa\u00e7\u00e3o normal.\n\nPrecisa de nds_bios_arm7.bin, nds_bios_arm9.bin e nds_firmware.bin; eles s\u00e3o escolhidos com o bot\u00e3o Firmware e BIOS em Configurar op\u00e7\u00f5es. Vale ao abrir o pr\u00f3ximo jogo.", "\n\n\u662f\uff1a\u6e38\u620f\u542f\u52a8\u65f6\u4f1a\u7ecf\u8fc7 DS \u56fa\u4ef6\uff08\u7cfb\u7edf\u83dc\u5355\u3001DS Download Play\uff09\uff0c\u5e76\u63d2\u5165\u5bf9\u5e94\u5361\u5e26\u3002\u8fd9\u662f\u6d4b\u8bd5\u529f\u80fd\u3002\n\u5426\uff1a\u6b63\u5e38\u542f\u52a8\u3002\n\n\u9700\u8981 nds_bios_arm7.bin\u3001nds_bios_arm9.bin \u548c nds_firmware.bin\uff1b\u8bf7\u5728\u201c\u914d\u7f6e\u9009\u9879\u201d\u4e2d\u901a\u8fc7\u201c\u56fa\u4ef6\u548c BIOS\u201d\u6309\u94ae\u9009\u62e9\u3002\u5c06\u5728\u6253\u5f00\u4e0b\u4e00\u4e2a\u6e38\u620f\u65f6\u751f\u6548\u3002");
            a("Usar Firmware y Bios: S\u00cd", "Use Firmware and BIOS: YES", "Firmware und BIOS verwenden: JA", "Utiliser le firmware et le BIOS : OUI", "Usa firmware e BIOS: S\u00cc", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u306f\u3044", "Usar firmware e BIOS: SIM", "\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u662f");
            a("Faltan archivos", "Missing files", "Dateien fehlen", "Fichiers manquants", "File mancanti", "\u30d5\u30a1\u30a4\u30eb\u304c\u8db3\u308a\u307e\u305b\u3093", "Arquivos faltando", "\u7f3a\u5c11\u6587\u4ef6");
            a("No est\u00e1n completos el BIOS y el firmware:\n\n", "The BIOS and firmware are not complete:\n\n", "BIOS und Firmware sind nicht vollst\u00e4ndig:\n\n", "Le BIOS et le firmware ne sont pas complets :\n\n", "BIOS e firmware non sono completi:\n\n", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304c\u63c3\u3063\u3066\u3044\u307e\u305b\u3093:\n\n", "A BIOS e o firmware n\u00e3o est\u00e3o completos:\n\n", "BIOS \u548c\u56fa\u4ef6\u4e0d\u5b8c\u6574\uff1a\n\n");
            a("\nElige la carpeta donde los tienes.\n\n", "\nChoose the folder where you have them.\n\n", "\nW\u00e4hle den Ordner, in dem du sie hast.\n\n", "\nChoisissez le dossier o\u00f9 vous les avez.\n\n", "\nScegli la cartella in cui li hai.\n\n", "\n\u30d5\u30a1\u30a4\u30eb\u304c\u3042\u308b\u30d5\u30a9\u30eb\u30c0\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002\n\n", "\nEscolha a pasta onde voc\u00ea os tem.\n\n", "\n\u8bf7\u9009\u62e9\u5b58\u653e\u8fd9\u4e9b\u6587\u4ef6\u7684\u6587\u4ef6\u5939\u3002\n\n");
            a("Usar Firmware y Bios: NO", "Use Firmware and BIOS: NO", "Firmware und BIOS verwenden: NEIN", "Utiliser le firmware et le BIOS : NON", "Usa firmware e BIOS: NO", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u3044\u3044\u3048", "Usar firmware e BIOS: N\u00c3O", "\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u5426");
            a("Cancelar", "Cancel", "Abbrechen", "Annuler", "Annulla", "\u30ad\u30e3\u30f3\u30bb\u30eb", "Cancelar", "\u53d6\u6d88");
            a("MAC aleatoria", "Random MAC", "Zuf\u00e4llige MAC", "MAC al\u00e9atoire", "MAC casuale", "\u30e9\u30f3\u30c0\u30e0MAC", "MAC aleat\u00f3rio", "\u968f\u673a MAC");
            a("Se generar\u00e1 al abrir el juego", "It will be generated when the game is opened", "Wird beim \u00d6ffnen des Spiels erzeugt", "Elle sera g\u00e9n\u00e9r\u00e9e \u00e0 l'ouverture du jeu", "Verr\u00e0 generato all'apertura del gioco", "\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u751f\u6210\u3055\u308c\u307e\u3059", "Ser\u00e1 gerado ao abrir o jogo", "\u5c06\u5728\u6253\u5f00\u6e38\u620f\u65f6\u751f\u6210");
            a("Se leer\u00e1 del firmware al abrir el juego", "It will be read from the firmware when the game is opened", "Wird beim \u00d6ffnen des Spiels aus der Firmware gelesen", "Elle sera lue depuis le firmware \u00e0 l'ouverture du jeu", "Verr\u00e0 letto dal firmware all'apertura del gioco", "\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u304b\u3089\u8aad\u307f\u8fbc\u307e\u308c\u307e\u3059", "Ser\u00e1 lido do firmware ao abrir o jogo", "\u5c06\u5728\u6253\u5f00\u6e38\u620f\u65f6\u4ece\u56fa\u4ef6\u8bfb\u53d6");
            a("Generada", "Generated", "Erzeugt", "G\u00e9n\u00e9r\u00e9e", "Generata", "\u751f\u6210\u6e08\u307f", "Gerado", "\u5df2\u751f\u6210");
        }

        private static void load2() {
            a("Firmware", "Firmware", "Firmware", "Firmware", "Firmware", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2", "Firmware", "\u56fa\u4ef6");
            a("Generada propia", "Own generated", "Eigene erzeugte", "Propre g\u00e9n\u00e9r\u00e9e", "Generata propria", "\u72ec\u81ea\u306b\u751f\u6210", "Gerado pr\u00f3prio", "\u72ec\u7acb\u751f\u6210");
            a("Como la instancia 1", "Same as instance 1", "Wie Instanz 1", "Comme l'instance 1", "Come l'istanza 1", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u3068\u540c\u3058", "Igual \u00e0 inst\u00e2ncia 1", "\u4e0e\u5b9e\u4f8b 1 \u76f8\u540c");
            a("Se definir\u00e1 al abrir el juego", "It will be set when the game is opened", "Wird beim \u00d6ffnen des Spiels festgelegt", "Elle sera d\u00e9finie \u00e0 l'ouverture du jeu", "Verr\u00e0 impostato all'apertura del gioco", "\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u8a2d\u5b9a\u3055\u308c\u307e\u3059", "Ser\u00e1 definido ao abrir o jogo", "\u5c06\u5728\u6253\u5f00\u6e38\u620f\u65f6\u786e\u5b9a");
            a("  \u00b7  Bloqueada (juego abierto)", "  \u00b7  Locked (game open)", "  \u00b7  Gesperrt (Spiel ge\u00f6ffnet)", "  \u00b7  Verrouill\u00e9e (jeu ouvert)", "  \u00b7  Bloccata (gioco aperto)", "  \u00b7  \u30ed\u30c3\u30af\u4e2d(\u30b2\u30fc\u30e0\u8d77\u52d5\u4e2d)", "  \u00b7  Bloqueado (jogo aberto)", "  \u00b7  \u5df2\u9501\u5b9a\uff08\u6e38\u620f\u5df2\u6253\u5f00\uff09");
            a("La MAC no se puede cambiar con un juego abierto. Cierra el juego para cambiarla.", "The MAC cannot be changed while a game is open. Close the game to change it.", "Die MAC kann bei ge\u00f6ffnetem Spiel nicht ge\u00e4ndert werden. Schlie\u00dfe das Spiel, um sie zu \u00e4ndern.", "La MAC ne peut pas \u00eatre modifi\u00e9e pendant qu'un jeu est ouvert. Fermez le jeu pour la modifier.", "Il MAC non pu\u00f2 essere cambiato con un gioco aperto. Chiudi il gioco per cambiarlo.", "\u30b2\u30fc\u30e0\u8d77\u52d5\u4e2d\u306fMAC\u3092\u5909\u66f4\u3067\u304d\u307e\u305b\u3093\u3002\u5909\u66f4\u3059\u308b\u306b\u306f\u30b2\u30fc\u30e0\u3092\u9589\u3058\u3066\u304f\u3060\u3055\u3044\u3002", "O MAC n\u00e3o pode ser alterado com um jogo aberto. Feche o jogo para alter\u00e1-lo.", "\u6e38\u620f\u6253\u5f00\u65f6\u65e0\u6cd5\u66f4\u6539 MAC\u3002\u8bf7\u5148\u5173\u95ed\u6e38\u620f\u518d\u66f4\u6539\u3002");
            a("MAC de la instancia 2", "MAC of instance 2", "MAC der Instanz 2", "MAC de l'instance 2", "MAC dell'istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306eMAC", "MAC da inst\u00e2ncia 2", "\u5b9e\u4f8b 2 \u7684 MAC");
            a("se definir\u00e1 al abrir el juego", "it will be set when the game is opened", "wird beim \u00d6ffnen des Spiels festgelegt", "elle sera d\u00e9finie \u00e0 l'ouverture du jeu", "verr\u00e0 impostato all'apertura del gioco", "\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u8a2d\u5b9a\u3055\u308c\u307e\u3059", "ser\u00e1 definido ao abrir o jogo", "\u5c06\u5728\u6253\u5f00\u6e38\u620f\u65f6\u786e\u5b9a");
            a("Nunca coincide con la de la instancia 1: si fueran iguales, se cambia el \u00faltimo bit. Se aplica al abrir el siguiente juego y no se puede cambiar con un juego abierto.", "It never matches the one of instance 1: if they were equal, the last bit is changed. It applies when the next game is opened and cannot be changed while a game is open.", "Sie stimmt nie mit der von Instanz 1 \u00fcberein: W\u00e4ren sie gleich, wird das letzte Bit ge\u00e4ndert. Gilt beim \u00d6ffnen des n\u00e4chsten Spiels und kann bei ge\u00f6ffnetem Spiel nicht ge\u00e4ndert werden.", "Elle ne co\u00efncide jamais avec celle de l'instance 1 : si elles \u00e9taient identiques, le dernier bit est modifi\u00e9. S'applique \u00e0 l'ouverture du jeu suivant et ne peut pas \u00eatre modifi\u00e9e pendant qu'un jeu est ouvert.", "Non coincide mai con quello dell'istanza 1: se fossero uguali, l'ultimo bit viene cambiato. Si applica all'apertura del gioco successivo e non si pu\u00f2 cambiare con un gioco aperto.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306eMAC\u3068\u306f\u6c7a\u3057\u3066\u540c\u3058\u306b\u306a\u308a\u307e\u305b\u3093\u3002\u540c\u3058\u5834\u5408\u306f\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u304c\u5909\u66f4\u3055\u308c\u307e\u3059\u3002\u6b21\u306b\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u53cd\u6620\u3055\u308c\u3001\u30b2\u30fc\u30e0\u8d77\u52d5\u4e2d\u306f\u5909\u66f4\u3067\u304d\u307e\u305b\u3093\u3002", "Nunca coincide com o da inst\u00e2ncia 1: se fossem iguais, o \u00faltimo bit \u00e9 alterado. Vale ao abrir o pr\u00f3ximo jogo e n\u00e3o pode ser alterado com um jogo aberto.", "\u6c38\u8fdc\u4e0d\u4f1a\u4e0e\u5b9e\u4f8b 1 \u7684 MAC \u76f8\u540c\uff1a\u5982\u679c\u76f8\u540c\uff0c\u4f1a\u6539\u53d8\u6700\u540e\u4e00\u4f4d\u3002\u5c06\u5728\u6253\u5f00\u4e0b\u4e00\u4e2a\u6e38\u620f\u65f6\u751f\u6548\uff0c\u6e38\u620f\u6253\u5f00\u65f6\u65e0\u6cd5\u66f4\u6539\u3002");
            a(" (la de la instancia 1 con el \u00faltimo bit invertido)", " (that of instance 1 with the last bit flipped)", " (die von Instanz 1 mit umgekehrtem letztem Bit)", " (celle de l'instance 1 avec le dernier bit invers\u00e9)", " (quello dell'istanza 1 con l'ultimo bit invertito)", " (\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306eMAC\u306e\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u3092\u53cd\u8ee2\u3057\u305f\u3082\u306e)", " (o da inst\u00e2ncia 1 com o \u00faltimo bit invertido)", " (\u5b9e\u4f8b 1 \u7684 MAC\uff0c\u6700\u540e\u4e00\u4f4d\u53d6\u53cd)");
            a("La de la instancia 1 con el \u00faltimo bit invertido", "That of instance 1 with the last bit flipped", "Die von Instanz 1 mit umgekehrtem letztem Bit", "Celle de l'instance 1 avec le dernier bit invers\u00e9", "Quello dell'istanza 1 con l'ultimo bit invertito", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306eMAC\u306e\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u3092\u53cd\u8ee2\u3057\u305f\u3082\u306e", "O da inst\u00e2ncia 1 com o \u00faltimo bit invertido", "\u5b9e\u4f8b 1 \u7684 MAC\uff0c\u6700\u540e\u4e00\u4f4d\u53d6\u53cd");
            a("Se usar\u00e1 la MAC de la instancia 1 (con el \u00faltimo bit invertido)", "The MAC of instance 1 will be used (with the last bit flipped)", "Die MAC von Instanz 1 wird verwendet (mit umgekehrtem letztem Bit)", "La MAC de l'instance 1 sera utilis\u00e9e (avec le dernier bit invers\u00e9)", "Verr\u00e0 usato il MAC dell'istanza 1 (con l'ultimo bit invertito)", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306eMAC\u3092\u4f7f\u7528\u3057\u307e\u3059(\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u3092\u53cd\u8ee2)", "Ser\u00e1 usado o MAC da inst\u00e2ncia 1 (com o \u00faltimo bit invertido)", "\u5c06\u4f7f\u7528\u5b9e\u4f8b 1 \u7684 MAC\uff08\u6700\u540e\u4e00\u4f4d\u53d6\u53cd\uff09");
            a("MAC generada propia", "Own generated MAC", "Eigene erzeugte MAC", "MAC propre g\u00e9n\u00e9r\u00e9e", "MAC generato proprio", "\u72ec\u81ea\u306b\u751f\u6210\u3057\u305fMAC", "MAC gerado pr\u00f3prio", "\u72ec\u7acb\u751f\u6210\u7684 MAC");
            a("Se crea una al elegirla", "One is created when you choose it", "Wird beim Ausw\u00e4hlen erstellt", "Elle est cr\u00e9\u00e9e lorsque vous la choisissez", "Ne viene creato uno quando lo scegli", "\u9078\u629e\u3059\u308b\u3068\u4f5c\u6210\u3055\u308c\u307e\u3059", "Um \u00e9 criado ao escolher", "\u9009\u62e9\u540e\u4f1a\u521b\u5efa\u4e00\u4e2a");
            a("MAC generada: ", "Generated MAC: ", "Erzeugte MAC: ", "MAC g\u00e9n\u00e9r\u00e9e : ", "MAC generato: ", "\u751f\u6210\u3055\u308c\u305fMAC:", "MAC gerado: ", "\u5df2\u751f\u6210\u7684 MAC\uff1a");
            a("No se pudo guardar la MAC", "Could not save the MAC", "Die MAC konnte nicht gespeichert werden", "Impossible d'enregistrer la MAC", "Impossibile salvare il MAC", "MAC\u3092\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel salvar o MAC", "\u65e0\u6cd5\u4fdd\u5b58 MAC");
            a("Generar una MAC nueva", "Generate a new MAC", "Neue MAC erzeugen", "G\u00e9n\u00e9rer une nouvelle MAC", "Genera un nuovo MAC", "\u65b0\u3057\u3044MAC\u3092\u751f\u6210", "Gerar um novo MAC", "\u751f\u6210\u65b0\u7684 MAC");
            a("Cambia la MAC propia de la instancia 2 por otra aleatoria", "Replaces the own MAC of instance 2 with a random one", "Ersetzt die eigene MAC der Instanz 2 durch eine zuf\u00e4llige", "Remplace la MAC propre de l'instance 2 par une MAC al\u00e9atoire", "Sostituisce il MAC proprio dell'istanza 2 con uno casuale", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u72ec\u81eaMAC\u3092\u30e9\u30f3\u30c0\u30e0\u306a\u3082\u306e\u306b\u7f6e\u304d\u63db\u3048\u307e\u3059", "Troca o MAC pr\u00f3prio da inst\u00e2ncia 2 por outro aleat\u00f3rio", "\u5c06\u5b9e\u4f8b 2 \u81ea\u5df1\u7684 MAC \u6362\u6210\u53e6\u4e00\u4e2a\u968f\u673a MAC");
            a("Nueva MAC: ", "New MAC: ", "Neue MAC: ", "Nouvelle MAC : ", "Nuovo MAC: ", "\u65b0\u3057\u3044MAC:", "Novo MAC: ", "\u65b0\u7684 MAC\uff1a");
            a("No se pudo guardar la MAC en la carpeta del sistema de DraStic.", "Could not save the MAC in the DraStic system folder.", "Die MAC konnte nicht im DraStic-Systemordner gespeichert werden.", "Impossible d'enregistrer la MAC dans le dossier syst\u00e8me de DraStic.", "Impossibile salvare il MAC nella cartella di sistema di DraStic.", "MAC\u3092DraStic\u306e\u30b7\u30b9\u30c6\u30e0\u30d5\u30a9\u30eb\u30c0\u306b\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o foi poss\u00edvel salvar o MAC na pasta do sistema do DraStic.", "\u65e0\u6cd5\u5c06 MAC \u4fdd\u5b58\u5230 DraStic \u7684\u7cfb\u7edf\u6587\u4ef6\u5939\u4e2d\u3002");
            a("MAC del firmware", "Firmware MAC", "Firmware-MAC", "MAC du firmware", "MAC del firmware", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306eMAC", "MAC do firmware", "\u56fa\u4ef6\u7684 MAC");
            a(" (si la instancia 1 usa la misma, se invierte el \u00faltimo bit)", " (if instance 1 uses the same one, the last bit is flipped)", " (wenn Instanz 1 dieselbe verwendet, wird das letzte Bit umgekehrt)", " (si l'instance 1 utilise la m\u00eame, le dernier bit est invers\u00e9)", " (se l'istanza 1 usa lo stesso, l'ultimo bit viene invertito)", " (\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u304c\u540c\u3058MAC\u3092\u4f7f\u3046\u5834\u5408\u3001\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u3092\u53cd\u8ee2\u3057\u307e\u3059)", " (se a inst\u00e2ncia 1 usar o mesmo, o \u00faltimo bit \u00e9 invertido)", " (\u5982\u679c\u5b9e\u4f8b 1 \u4f7f\u7528\u76f8\u540c\u7684 MAC\uff0c\u5219\u6700\u540e\u4e00\u4f4d\u53d6\u53cd)");
            a("La que traiga el firmware; si trae la de relleno, el motor genera una fija", "The one the firmware has; if it has the placeholder one, the engine generates a fixed one", "Die der Firmware; hat sie nur die Platzhalter-MAC, erzeugt die Engine eine feste", "Celle du firmware ; si elle contient celle par d\u00e9faut, le moteur en g\u00e9n\u00e8re une fixe", "Quello presente nel firmware; se c'\u00e8 quello segnaposto, il motore ne genera uno fisso", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306eMAC\u3092\u4f7f\u3044\u307e\u3059\u3002\u4eee\u306eMAC\u306e\u5834\u5408\u306f\u3001\u30a8\u30f3\u30b8\u30f3\u304c\u56fa\u5b9a\u306eMAC\u3092\u751f\u6210\u3057\u307e\u3059", "O que o firmware trouxer; se trouxer o gen\u00e9rico, o motor gera um fixo", "\u4f7f\u7528\u56fa\u4ef6\u81ea\u5e26\u7684 MAC\uff1b\u5982\u679c\u662f\u5360\u4f4d MAC\uff0c\u5f15\u64ce\u4f1a\u751f\u6210\u4e00\u4e2a\u56fa\u5b9a\u7684");
            a("Se usar\u00e1 la MAC del firmware", "The firmware MAC will be used", "Die Firmware-MAC wird verwendet", "La MAC du firmware sera utilis\u00e9e", "Verr\u00e0 usato il MAC del firmware", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u306eMAC\u3092\u4f7f\u7528\u3057\u307e\u3059", "Ser\u00e1 usado o MAC do firmware", "\u5c06\u4f7f\u7528\u56fa\u4ef6\u7684 MAC");
            a("MAC de la consola", "Console MAC", "MAC der Konsole", "MAC de la console", "MAC della console", "\u672c\u4f53\u306eMAC", "MAC do console", "\u4e3b\u673a\u7684 MAC");
            a("Identifica tu consola en WFC, en el Wi-Fi local y entre las 2 instancias (la 2da usa la misma con el \u00faltimo bit invertido). Se aplica al abrir el siguiente juego y no se puede cambiar con un juego abierto.", "Identifies your console on WFC, on local Wi-Fi and between the 2 instances (the 2nd one uses the same with the last bit flipped). It applies when the next game is opened and cannot be changed while a game is open.", "Identifiziert deine Konsole bei WFC, im lokalen WLAN und zwischen den 2 Instanzen (die 2. verwendet dieselbe mit umgekehrtem letztem Bit). Gilt beim \u00d6ffnen des n\u00e4chsten Spiels und kann bei ge\u00f6ffnetem Spiel nicht ge\u00e4ndert werden.", "Identifie votre console sur WFC, sur le Wi-Fi local et entre les 2 instances (la 2e utilise la m\u00eame avec le dernier bit invers\u00e9). S'applique \u00e0 l'ouverture du jeu suivant et ne peut pas \u00eatre modifi\u00e9e pendant qu'un jeu est ouvert.", "Identifica la tua console su WFC, sulla Wi-Fi locale e tra le 2 istanze (la 2\u00aa usa lo stesso con l'ultimo bit invertito). Si applica all'apertura del gioco successivo e non si pu\u00f2 cambiare con un gioco aperto.", "WFC\u3001\u30ed\u30fc\u30ab\u30ebWi-Fi\u30012\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u9593\u3067\u672c\u4f53\u3092\u8b58\u5225\u3057\u307e\u3059(2\u3064\u76ee\u306f\u6700\u5f8c\u306e\u30d3\u30c3\u30c8\u3092\u53cd\u8ee2\u3057\u305f\u540c\u3058MAC\u3092\u4f7f\u3044\u307e\u3059)\u3002\u6b21\u306b\u30b2\u30fc\u30e0\u3092\u958b\u304f\u3068\u304d\u306b\u53cd\u6620\u3055\u308c\u3001\u30b2\u30fc\u30e0\u8d77\u52d5\u4e2d\u306f\u5909\u66f4\u3067\u304d\u307e\u305b\u3093\u3002", "Identifica seu console no WFC, no Wi-Fi local e entre as 2 inst\u00e2ncias (a 2\u00aa usa o mesmo com o \u00faltimo bit invertido). Vale ao abrir o pr\u00f3ximo jogo e n\u00e3o pode ser alterado com um jogo aberto.", "\u7528\u4e8e\u5728 WFC\u3001\u672c\u5730 Wi-Fi \u4ee5\u53ca\u4e24\u4e2a\u5b9e\u4f8b\u4e4b\u95f4\u8bc6\u522b\u4f60\u7684\u4e3b\u673a\uff08\u5b9e\u4f8b 2 \u4f7f\u7528\u76f8\u540c\u7684 MAC\uff0c\u4f46\u6700\u540e\u4e00\u4f4d\u53d6\u53cd\uff09\u3002\u5c06\u5728\u6253\u5f00\u4e0b\u4e00\u4e2a\u6e38\u620f\u65f6\u751f\u6548\uff0c\u6e38\u620f\u6253\u5f00\u65f6\u65e0\u6cd5\u66f4\u6539\u3002");
            a("MAC generada", "Generated MAC", "Erzeugte MAC", "MAC g\u00e9n\u00e9r\u00e9e", "MAC generato", "\u751f\u6210\u3057\u305fMAC", "MAC gerado", "\u5df2\u751f\u6210\u7684 MAC");
            a(" (la de este dispositivo)", " (the one of this device)", " (die dieses Ger\u00e4ts)", " (celle de cet appareil)", " (quello di questo dispositivo)", " (\u3053\u306e\u7aef\u672b\u306eMAC)", " (o deste dispositivo)", " (\u672c\u8bbe\u5907\u7684)");
            a("Se crea una al elegirla (valor por defecto)", "One is created when you choose it (default)", "Wird beim Ausw\u00e4hlen erstellt (Standard)", "Elle est cr\u00e9\u00e9e lorsque vous la choisissez (par d\u00e9faut)", "Ne viene creato uno quando lo scegli (predefinito)", "\u9078\u629e\u3059\u308b\u3068\u4f5c\u6210\u3055\u308c\u307e\u3059(\u521d\u671f\u5024)", "Um \u00e9 criado ao escolher (valor padr\u00e3o)", "\u9009\u62e9\u540e\u4f1a\u521b\u5efa\u4e00\u4e2a\uff08\u9ed8\u8ba4\u503c\uff09");
            a("Cambia la MAC generada por otra aleatoria (prefijo 00:09:BF)", "Replaces the generated MAC with a random one (prefix 00:09:BF)", "Ersetzt die erzeugte MAC durch eine zuf\u00e4llige (Pr\u00e4fix 00:09:BF)", "Remplace la MAC g\u00e9n\u00e9r\u00e9e par une MAC al\u00e9atoire (pr\u00e9fixe 00:09:BF)", "Sostituisce il MAC generato con uno casuale (prefisso 00:09:BF)", "\u751f\u6210\u3057\u305fMAC\u3092\u30e9\u30f3\u30c0\u30e0\u306a\u3082\u306e\u306b\u7f6e\u304d\u63db\u3048\u307e\u3059(\u30d7\u30ec\u30d5\u30a3\u30c3\u30af\u30b9 00:09:BF)", "Troca o MAC gerado por outro aleat\u00f3rio (prefixo 00:09:BF)", "\u5c06\u5df2\u751f\u6210\u7684 MAC \u6362\u6210\u53e6\u4e00\u4e2a\u968f\u673a MAC\uff08\u524d\u7f00 00:09:BF\uff09");
            a(" (si dos dispositivos usan el mismo firmware real, tendr\u00e1n la misma MAC)", " (if two devices use the same real firmware, they will have the same MAC)", " (wenn zwei Ger\u00e4te dieselbe echte Firmware verwenden, haben sie dieselbe MAC)", " (si deux appareils utilisent le m\u00eame firmware r\u00e9el, ils auront la m\u00eame MAC)", " (se due dispositivi usano lo stesso firmware reale, avranno lo stesso MAC)", " (2\u53f0\u304c\u540c\u3058\u5b9f\u6a5f\u306e\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u4f7f\u3046\u3068\u3001MAC\u3082\u540c\u3058\u306b\u306a\u308a\u307e\u3059)", " (se dois dispositivos usarem o mesmo firmware real, ter\u00e3o o mesmo MAC)", " (\u5982\u679c\u4e24\u53f0\u8bbe\u5907\u4f7f\u7528\u540c\u4e00\u4e2a\u771f\u5b9e\u56fa\u4ef6\uff0c\u5b83\u4eec\u7684 MAC \u4f1a\u76f8\u540c)");
            a("No se pudo quitar la MAC generada.", "Could not remove the generated MAC.", "Die erzeugte MAC konnte nicht entfernt werden.", "Impossible de supprimer la MAC g\u00e9n\u00e9r\u00e9e.", "Impossibile rimuovere il MAC generato.", "\u751f\u6210\u3057\u305fMAC\u3092\u524a\u9664\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o foi poss\u00edvel remover o MAC gerado.", "\u65e0\u6cd5\u79fb\u9664\u5df2\u751f\u6210\u7684 MAC\u3002");
            a("Quitar BIOS y firmware", "Remove BIOS and firmware", "BIOS und Firmware entfernen", "Supprimer le BIOS et le firmware", "Rimuovi BIOS e firmware", "BIOS\u3068\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3092\u524a\u9664", "Remover BIOS e firmware", "\u79fb\u9664 BIOS \u548c\u56fa\u4ef6");
            a("Se borran de la carpeta fija de la app (Android/data/com.dsemu.drastic/files/firmware/) y tambi\u00e9n las copias antiguas de la carpeta system de DraStic:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\ny la copia guardada del men\u00fa del DS (nds_firmware_boot.bin y .sync)\n\nLa app dejar\u00e1 de usarlos y \"Usar Firmware y Bios\" pasa a NO. Tus archivos originales (los que elegiste) no se tocan. Si DraStic necesita sus BIOS para jugar normal, te los pedir\u00e1 otra vez.", "These are deleted from the app's fixed folder (Android/data/com.dsemu.drastic/files/firmware/) and also the old copies in the DraStic system folder:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\nand the saved copy of the DS menu (nds_firmware_boot.bin and .sync)\n\nThe app will stop using them and \"Use Firmware and BIOS\" changes to NO. Your original files (the ones you chose) are not touched. If DraStic needs its BIOS to play normally, it will ask for them again.", "Diese werden aus dem festen App-Ordner (Android/data/com.dsemu.drastic/files/firmware/) gel\u00f6scht, ebenso die alten Kopien im DraStic-Systemordner:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\nund die gespeicherte Kopie des DS-Men\u00fcs (nds_firmware_boot.bin und .sync)\n\nDie App verwendet sie nicht mehr und \u201eFirmware und BIOS verwenden\u201c wechselt auf NEIN. Deine Originaldateien (die du gew\u00e4hlt hast) bleiben unver\u00e4ndert. Wenn DraStic seine BIOS-Dateien zum normalen Spielen braucht, fragt es erneut danach.", "Ils sont supprim\u00e9s du dossier fixe de l'application (Android/data/com.dsemu.drastic/files/firmware/) ainsi que les anciennes copies du dossier system de DraStic :\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\net la copie enregistr\u00e9e du menu de la DS (nds_firmware_boot.bin et .sync)\n\nL'application ne les utilisera plus et \u00ab Utiliser le firmware et le BIOS \u00bb passe sur NON. Vos fichiers d'origine (ceux que vous avez choisis) ne sont pas modifi\u00e9s. Si DraStic a besoin de ses BIOS pour jouer normalement, il vous les redemandera.", "Vengono eliminati dalla cartella fissa dell'app (Android/data/com.dsemu.drastic/files/firmware/) e anche le vecchie copie nella cartella system di DraStic:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\ne la copia salvata del menu del DS (nds_firmware_boot.bin e .sync)\n\nL'app smetter\u00e0 di usarli e \"Usa firmware e BIOS\" passa a NO. I tuoi file originali (quelli che hai scelto) non vengono toccati. Se DraStic ha bisogno dei suoi BIOS per giocare normalmente, te li chieder\u00e0 di nuovo.", "\u30a2\u30d7\u30ea\u306e\u56fa\u5b9a\u30d5\u30a9\u30eb\u30c0(Android/data/com.dsemu.drastic/files/firmware/)\u3068\u3001DraStic\u306esystem\u30d5\u30a9\u30eb\u30c0\u306b\u3042\u308b\u53e4\u3044\u30b3\u30d4\u30fc\u304c\u524a\u9664\u3055\u308c\u307e\u3059:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\n\u304a\u3088\u3073\u4fdd\u5b58\u6e08\u307f\u306eDS\u30e1\u30cb\u30e5\u30fc\u306e\u30b3\u30d4\u30fc(nds_firmware_boot.bin \u3068 .sync)\n\n\u30a2\u30d7\u30ea\u306f\u3053\u308c\u3089\u3092\u4f7f\u308f\u306a\u304f\u306a\u308a\u3001\u300c\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046\u300d\u306f\u30aa\u30d5\u306b\u306a\u308a\u307e\u3059\u3002\u9078\u3093\u3060\u5143\u306e\u30d5\u30a1\u30a4\u30eb\u306b\u306f\u624b\u3092\u52a0\u3048\u307e\u305b\u3093\u3002DraStic\u304c\u901a\u5e38\u306e\u30d7\u30ec\u30a4\u306bBIOS\u3092\u5fc5\u8981\u3068\u3059\u308b\u5834\u5408\u306f\u3001\u518d\u5ea6\u8981\u6c42\u3055\u308c\u307e\u3059\u3002", "S\u00e3o apagados da pasta fixa do app (Android/data/com.dsemu.drastic/files/firmware/) e tamb\u00e9m as c\u00f3pias antigas da pasta system do DraStic:\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\ne a c\u00f3pia salva do menu do DS (nds_firmware_boot.bin e .sync)\n\nO app deixar\u00e1 de us\u00e1-los e \"Usar firmware e BIOS\" passa para N\u00c3O. Seus arquivos originais (os que voc\u00ea escolheu) n\u00e3o s\u00e3o alterados. Se o DraStic precisar da BIOS para jogar normalmente, ele pedir\u00e1 novamente.", "\u5c06\u4ece\u5e94\u7528\u7684\u56fa\u5b9a\u6587\u4ef6\u5939\uff08Android/data/com.dsemu.drastic/files/firmware/\uff09\u4e2d\u5220\u9664\uff0c\u540c\u65f6\u4e5f\u4f1a\u5220\u9664 DraStic \u7684 system \u6587\u4ef6\u5939\u4e2d\u7684\u65e7\u526f\u672c\uff1a\n\nnds_bios_arm7.bin\nnds_bios_arm9.bin\nnds_firmware.bin\n\u4ee5\u53ca\u5df2\u4fdd\u5b58\u7684 DS \u83dc\u5355\u526f\u672c\uff08nds_firmware_boot.bin \u548c .sync\uff09\n\n\u5e94\u7528\u5c06\u4e0d\u518d\u4f7f\u7528\u5b83\u4eec\uff0c\u201c\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\u201d\u4f1a\u6539\u4e3a\u201c\u5426\u201d\u3002\u4f60\u539f\u6765\u9009\u62e9\u7684\u6587\u4ef6\u4e0d\u4f1a\u88ab\u6539\u52a8\u3002\u5982\u679c DraStic \u9700\u8981 BIOS \u624d\u80fd\u6b63\u5e38\u6e38\u73a9\uff0c\u5b83\u4f1a\u518d\u6b21\u5411\u4f60\u7d22\u53d6\u3002");
            a("Quitar", "Remove", "Entfernen", "Supprimer", "Rimuovi", "\u524a\u9664", "Remover", "\u79fb\u9664");
            a(" no se pudo borrar", " could not be deleted", " konnte nicht gel\u00f6scht werden", " n'a pas pu \u00eatre supprim\u00e9", " impossibile eliminare", " \u3092\u524a\u9664\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", " n\u00e3o foi poss\u00edvel apagar", " \u65e0\u6cd5\u5220\u9664");
            a("\nUsar Firmware y Bios: NO", "\nUse Firmware and BIOS: NO", "\nFirmware und BIOS verwenden: NEIN", "\nUtiliser le firmware et le BIOS : NON", "\nUsa firmware e BIOS: NO", "\n\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS\u3092\u4f7f\u3046:\u3044\u3044\u3048", "\nUsar firmware e BIOS: N\u00c3O", "\n\u4f7f\u7528\u56fa\u4ef6\u548c BIOS\uff1a\u5426");
            a("Activado", "On", "An", "Activ\u00e9", "Attivato", "\u30aa\u30f3", "Ativado", "\u5df2\u5f00\u542f");
            a("Desactivado", "Off", "Aus", "D\u00e9sactiv\u00e9", "Disattivato", "\u30aa\u30d5", "Desativado", "\u5df2\u5173\u95ed");
            a("Conexi\u00f3n WFC", "WFC connection", "WFC-Verbindung", "Connexion WFC", "Connessione WFC", "WFC\u63a5\u7d9a", "Conex\u00e3o WFC", "WFC \u8fde\u63a5");
            a("Conexi\u00f3n WFC\n\u26a0 WFC desactivado, no tendr\u00e1s conexi\u00f3n", "WFC connection\n\u26a0 WFC is off, you will have no connection", "WFC-Verbindung\n\u26a0 WFC ist aus, du hast keine Verbindung", "Connexion WFC\n\u26a0 WFC d\u00e9sactiv\u00e9, vous n'aurez pas de connexion", "Connessione WFC\n\u26a0 WFC disattivato, non avrai connessione", "WFC\u63a5\u7d9a\n\u26a0 WFC\u304c\u30aa\u30d5\u306e\u305f\u3081\u3001\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093", "Conex\u00e3o WFC\n\u26a0 WFC desativado, voc\u00ea n\u00e3o ter\u00e1 conex\u00e3o", "WFC \u8fde\u63a5\n\u26a0 WFC \u5df2\u5173\u95ed\uff0c\u5c06\u65e0\u6cd5\u8054\u7f51");
            a("Nombre (opcional)", "Name (optional)", "Name (optional)", "Nom (facultatif)", "Nome (facoltativo)", "\u540d\u524d(\u4efb\u610f)", "Nome (opcional)", "\u540d\u79f0\uff08\u53ef\u9009\uff09");
            a(": DNS 1 no es v\u00e1lido. Cada n\u00famero va de 0 a 255 (ej. 178.62.43.212) o elige Ninguno.", ": DNS 1 is not valid. Each number goes from 0 to 255 (e.g. 178.62.43.212) or choose None.", ": DNS 1 ist ung\u00fcltig. Jede Zahl liegt zwischen 0 und 255 (z. B. 178.62.43.212) oder w\u00e4hle Keiner.", " : le DNS 1 n'est pas valide. Chaque nombre va de 0 \u00e0 255 (ex. 178.62.43.212) ou choisissez Aucun.", ": il DNS 1 non \u00e8 valido. Ogni numero va da 0 a 255 (es. 178.62.43.212) oppure scegli Nessuno.", ":DNS 1\u304c\u6b63\u3057\u304f\u3042\u308a\u307e\u305b\u3093\u3002\u5404\u6570\u5024\u306f0\u301c255\u3067\u3059(\u4f8b:178.62.43.212)\u3002\u307e\u305f\u306f\u300c\u306a\u3057\u300d\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", ": o DNS 1 n\u00e3o \u00e9 v\u00e1lido. Cada n\u00famero vai de 0 a 255 (ex.: 178.62.43.212) ou escolha Nenhum.", "\uff1aDNS 1 \u65e0\u6548\u3002\u6bcf\u4e2a\u6570\u5b57\u8303\u56f4\u4e3a 0 \u5230 255\uff08\u4f8b\u5982 178.62.43.212\uff09\uff0c\u6216\u9009\u62e9\u201c\u65e0\u201d\u3002");
            a(": DNS 2 no es v\u00e1lido. Cada n\u00famero va de 0 a 255 (ej. 1.1.1.1) o d\u00e9jalo vac\u00edo.", ": DNS 2 is not valid. Each number goes from 0 to 255 (e.g. 1.1.1.1) or leave it empty.", ": DNS 2 ist ung\u00fcltig. Jede Zahl liegt zwischen 0 und 255 (z. B. 1.1.1.1) oder lass das Feld leer.", " : le DNS 2 n'est pas valide. Chaque nombre va de 0 \u00e0 255 (ex. 1.1.1.1) ou laissez vide.", ": il DNS 2 non \u00e8 valido. Ogni numero va da 0 a 255 (es. 1.1.1.1) oppure lascialo vuoto.", ":DNS 2\u304c\u6b63\u3057\u304f\u3042\u308a\u307e\u305b\u3093\u3002\u5404\u6570\u5024\u306f0\u301c255\u3067\u3059(\u4f8b:1.1.1.1)\u3002\u307e\u305f\u306f\u7a7a\u6b04\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", ": o DNS 2 n\u00e3o \u00e9 v\u00e1lido. Cada n\u00famero vai de 0 a 255 (ex.: 1.1.1.1) ou deixe vazio.", "\uff1aDNS 2 \u65e0\u6548\u3002\u6bcf\u4e2a\u6570\u5b57\u8303\u56f4\u4e3a 0 \u5230 255\uff08\u4f8b\u5982 1.1.1.1\uff09\uff0c\u6216\u7559\u7a7a\u3002");
            a("Personalizado", "Custom", "Benutzerdefiniert", "Personnalis\u00e9", "Personalizzato", "\u30ab\u30b9\u30bf\u30e0", "Personalizado", "\u81ea\u5b9a\u4e49");
            a("Ninguno (usa la conexi\u00f3n dentro del juego)", "None (uses the connection inside the game)", "Keiner (Verbindung im Spiel verwenden)", "Aucun (utilise la connexion du jeu)", "Nessuno (usa la connessione nel gioco)", "\u306a\u3057(\u30b2\u30fc\u30e0\u5185\u306e\u63a5\u7d9a\u3092\u4f7f\u3046)", "Nenhum (usa a conex\u00e3o dentro do jogo)", "\u65e0\uff08\u4f7f\u7528\u6e38\u620f\u5185\u7684\u8fde\u63a5\uff09");
            a(" (DNS 1: ", " (DNS 1: ", " (DNS 1: ", " (DNS 1 : ", " (DNS 1: ", " (DNS 1:", " (DNS 1: ", " (DNS 1\uff1a");
            a(", DNS 2: ", ", DNS 2: ", ", DNS 2: ", ", DNS 2 : ", ", DNS 2: ", "\u3001DNS 2:", ", DNS 2: ", "\uff0cDNS 2\uff1a");
            a("Conexi\u00f3n 1: ", "Connection 1: ", "Verbindung 1: ", "Connexion 1 : ", "Connessione 1: ", "\u63a5\u7d9a1:", "Conex\u00e3o 1: ", "\u8fde\u63a5 1\uff1a");
            a("\nConexi\u00f3n 2: ", "\nConnection 2: ", "\nVerbindung 2: ", "\nConnexion 2 : ", "\nConnessione 2: ", "\n\u63a5\u7d9a2:", "\nConex\u00e3o 2: ", "\n\u8fde\u63a5 2\uff1a");
            a("\nConexi\u00f3n 3: ", "\nConnection 3: ", "\nVerbindung 3: ", "\nConnexion 3 : ", "\nConnessione 3: ", "\n\u63a5\u7d9a3:", "\nConex\u00e3o 3: ", "\n\u8fde\u63a5 3\uff1a");
            a("Elegir otro", "Choose another", "Anderen w\u00e4hlen", "En choisir un autre", "Sceglierne un altro", "\u5225\u306e\u3082\u306e\u3092\u9078\u3076", "Escolher outro", "\u9009\u62e9\u5176\u4ed6");
            a("Servidor DNS", "DNS server", "DNS-Server", "Serveur DNS", "Server DNS", "DNS\u30b5\u30fc\u30d0\u30fc", "Servidor DNS", "DNS \u670d\u52a1\u5668");
            a("\n\nCierra el emulador o reinicia el juego por completo para que se aplique.", "\n\nClose the emulator or restart the game completely for this to take effect.", "\n\nSchlie\u00dfe den Emulator oder starte das Spiel vollst\u00e4ndig neu, damit die \u00c4nderung wirksam wird.", "\n\nFermez compl\u00e8tement l'\u00e9mulateur ou red\u00e9marrez le jeu pour que cela prenne effet.", "\n\nChiudi completamente l'emulatore o riavvia il gioco perch\u00e9 abbia effetto.", "\n\n\u53cd\u6620\u3059\u308b\u306b\u306f\u3001\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u5b8c\u5168\u306b\u7d42\u4e86\u3059\u308b\u304b\u3001\u30b2\u30fc\u30e0\u3092\u518d\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "\n\nFeche o emulador ou reinicie o jogo por completo para que seja aplicado.", "\n\n\u8bf7\u5b8c\u5168\u5173\u95ed\u6a21\u62df\u5668\u6216\u91cd\u542f\u6e38\u620f\uff0c\u4ee5\u4f7f\u5176\u751f\u6548\u3002");
            a("Las 3 conexiones est\u00e1n ocupadas:\n", "All 3 connections are in use:\n", "Alle 3 Verbindungen sind belegt:\n", "Les 3 connexions sont occup\u00e9es :\n", "Tutte e 3 le connessioni sono occupate:\n", "3\u3064\u306e\u63a5\u7d9a\u304c\u3059\u3079\u3066\u4f7f\u7528\u4e2d\u3067\u3059:\n", "As 3 conex\u00f5es est\u00e3o ocupadas:\n", "3 \u4e2a\u8fde\u63a5\u90fd\u5df2\u88ab\u5360\u7528\uff1a\n");
            a("\n\nPara elegir otro, toca un servidor ya elegido (libera su conexi\u00f3n) o usa \"Quitar una conexi\u00f3n\".", "\n\nTo choose another one, tap a server that is already chosen (this frees its connection) or use \"Remove a connection\".", "\n\nUm einen anderen zu w\u00e4hlen, tippe auf einen bereits gew\u00e4hlten Server (gibt seine Verbindung frei) oder nutze \u201eEine Verbindung entfernen\u201c.", "\n\nPour en choisir un autre, touchez un serveur d\u00e9j\u00e0 choisi (cela lib\u00e8re sa connexion) ou utilisez \u00ab Retirer une connexion \u00bb.", "\n\nPer sceglierne un altro, tocca un server gi\u00e0 scelto (libera la sua connessione) oppure usa \"Rimuovi una connessione\".", "\n\n\u5225\u306e\u30b5\u30fc\u30d0\u30fc\u3092\u9078\u3076\u306b\u306f\u3001\u9078\u629e\u6e08\u307f\u306e\u30b5\u30fc\u30d0\u30fc\u3092\u30bf\u30c3\u30d7\u3059\u308b(\u63a5\u7d9a\u304c\u7a7a\u304d\u307e\u3059)\u304b\u3001\u300c\u63a5\u7d9a\u3092\u5916\u3059\u300d\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "\n\nPara escolher outro, toque em um servidor j\u00e1 escolhido (libera a conex\u00e3o dele) ou use \"Remover uma conex\u00e3o\".", "\n\n\u8981\u9009\u62e9\u5176\u4ed6\u670d\u52a1\u5668\uff0c\u8bf7\u70b9\u51fb\u4e00\u4e2a\u5df2\u9009\u4e2d\u7684\u670d\u52a1\u5668\uff08\u5c06\u91ca\u653e\u5176\u8fde\u63a5\uff09\uff0c\u6216\u4f7f\u7528\u201c\u91ca\u653e\u4e00\u4e2a\u8fde\u63a5\u201d\u3002");
            a(" ya est\u00e1 en la Conexi\u00f3n ", " is already in Connection ", " ist bereits in Verbindung ", " est d\u00e9j\u00e0 dans la connexion ", " \u00e8 gi\u00e0 nella connessione ", " \u306f\u3059\u3067\u306b\u63a5\u7d9a", " j\u00e1 est\u00e1 na Conex\u00e3o ", " \u5df2\u5728\u8fde\u63a5 ");
            a("No se pudo guardar. Revisa que la carpeta de datos de DraStic est\u00e9 accesible.", "Could not save. Check that the DraStic data folder is accessible.", "Speichern fehlgeschlagen. Pr\u00fcfe, ob der DraStic-Datenordner erreichbar ist.", "Impossible d'enregistrer. V\u00e9rifiez que le dossier de donn\u00e9es de DraStic est accessible.", "Impossibile salvare. Controlla che la cartella dati di DraStic sia accessibile.", "\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002DraStic\u306e\u30c7\u30fc\u30bf\u30d5\u30a9\u30eb\u30c0\u306b\u30a2\u30af\u30bb\u30b9\u3067\u304d\u308b\u304b\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "N\u00e3o foi poss\u00edvel salvar. Verifique se a pasta de dados do DraStic est\u00e1 acess\u00edvel.", "\u65e0\u6cd5\u4fdd\u5b58\u3002\u8bf7\u68c0\u67e5 DraStic \u7684\u6570\u636e\u6587\u4ef6\u5939\u662f\u5426\u53ef\u4ee5\u8bbf\u95ee\u3002");
            a(" liberada (", " freed (", " freigegeben (", " lib\u00e9r\u00e9e (", " liberata (", " \u3092\u89e3\u653e\u3057\u307e\u3057\u305f(", " liberada (", " \u5df2\u91ca\u653e (");
            a(" asignada a ", " assigned to ", " zugewiesen an ", " attribu\u00e9e \u00e0 ", " assegnata a ", " \u306b\u5272\u308a\u5f53\u3066\u307e\u3057\u305f:", " atribu\u00edda a ", " \u5df2\u5206\u914d\u7ed9 ");
            a("\nLa Conexi\u00f3n ", "\nConnection ", "\nVerbindung ", "\nLa connexion ", "\nLa connessione ", "\n\u63a5\u7d9a", "\nA Conex\u00e3o ", "\n\u8fde\u63a5 ");
            a(" ya estaba ocupada por ", " was already taken by ", " war bereits belegt durch ", " \u00e9tait d\u00e9j\u00e0 occup\u00e9e par ", " era gi\u00e0 occupata da ", " \u306f\u3059\u3067\u306b\u6b21\u306e\u30b5\u30fc\u30d0\u30fc\u304c\u4f7f\u7528\u4e2d\u3067\u3059:", " j\u00e1 estava ocupada por ", " \u5df2\u88ab\u5360\u7528\uff0c\u5360\u7528\u8005\u662f ");
        }

        private static void load3() {
            a("no se pudo leer (abre el juego una vez)", "could not be read (open the game once)", "konnte nicht gelesen werden (\u00f6ffne das Spiel einmal)", "n'a pas pu \u00eatre lu (ouvrez le jeu une fois)", "impossibile da leggere (apri il gioco una volta)", "\u8aad\u307f\u8fbc\u3081\u307e\u305b\u3093\u3067\u3057\u305f(\u4e00\u5ea6\u30b2\u30fc\u30e0\u3092\u958b\u3044\u3066\u304f\u3060\u3055\u3044)", "n\u00e3o foi poss\u00edvel ler (abra o jogo uma vez)", "\u65e0\u6cd5\u8bfb\u53d6\uff08\u8bf7\u5148\u6253\u5f00\u4e00\u6b21\u6e38\u620f\uff09");
            a("sin configurar", "not configured", "nicht konfiguriert", "non configur\u00e9", "non configurato", "\u672a\u8a2d\u5b9a", "sem configurar", "\u672a\u914d\u7f6e");
            a("sin DNS (0.0.0.0)", "no DNS (0.0.0.0)", "kein DNS (0.0.0.0)", "sans DNS (0.0.0.0)", "senza DNS (0.0.0.0)", "DNS\u306a\u3057(0.0.0.0)", "sem DNS (0.0.0.0)", "\u65e0 DNS (0.0.0.0)");
            a("DNS 1: ", "DNS 1: ", "DNS 1: ", "DNS 1 : ", "DNS 1: ", "DNS 1:", "DNS 1: ", "DNS 1\uff1a");
            a("DNS elegidos en la app:\n", "DNS chosen in the app:\n", "In der App gew\u00e4hlte DNS:\n", "DNS choisis dans l'application :\n", "DNS scelti nell'app:\n", "\u30a2\u30d7\u30ea\u3067\u9078\u3093\u3060DNS:\n", "DNS escolhidos no app:\n", "\u5e94\u7528\u4e2d\u9009\u62e9\u7684 DNS\uff1a\n");
            a("\nDNS dentro del juego:\n", "\nDNS inside the game:\n", "\nDNS im Spiel:\n", "\nDNS dans le jeu :\n", "\nDNS all'interno del gioco:\n", "\n\u30b2\u30fc\u30e0\u5185\u306eDNS:\n", "\nDNS dentro do jogo:\n", "\n\u6e38\u620f\u5185\u7684 DNS\uff1a\n");
            a("Conexi\u00f3n ", "Connection ", "Verbindung ", "Connexion ", "Connessione ", "\u63a5\u7d9a", "Conex\u00e3o ", "\u8fde\u63a5 ");
            a(" (dentro del juego)\n", " (inside the game)\n", " (im Spiel)\n", " (dans le jeu)\n", " (all'interno del gioco)\n", " (\u30b2\u30fc\u30e0\u5185)\n", " (dentro do jogo)\n", " (\u6e38\u620f\u5185)\n");
            a("\nLo de \"dentro del juego\" es lo que el juego tiene guardado en su configuraci\u00f3n Wi-Fi.", "\n\"Inside the game\" is what the game has saved in its Wi-Fi settings.", "\n\u201eIm Spiel\u201c ist das, was das Spiel in seinen WLAN-Einstellungen gespeichert hat.", "\n\u00ab Dans le jeu \u00bb correspond \u00e0 ce que le jeu a enregistr\u00e9 dans ses r\u00e9glages Wi-Fi.", "\n\"All'interno del gioco\" indica ci\u00f2 che il gioco ha salvato nelle sue impostazioni Wi-Fi.", "\n\u300c\u30b2\u30fc\u30e0\u5185\u300d\u3068\u306f\u3001\u30b2\u30fc\u30e0\u306eWi-Fi\u8a2d\u5b9a\u306b\u4fdd\u5b58\u3055\u308c\u3066\u3044\u308b\u5185\u5bb9\u306e\u3053\u3068\u3067\u3059\u3002", "\nO que aparece como \"dentro do jogo\" \u00e9 o que o jogo tem salvo na sua configura\u00e7\u00e3o Wi-Fi.", "\n\u201c\u6e38\u620f\u5185\u201d\u6307\u7684\u662f\u6e38\u620f\u81ea\u5df1\u4fdd\u5b58\u5728\u5176 Wi-Fi \u8bbe\u7f6e\u4e2d\u7684\u5185\u5bb9\u3002");
            a("Listo: el DNS de esa conexi\u00f3n dentro del juego se borrar\u00e1 al abrir o reiniciar el juego, y tambi\u00e9n se quit\u00f3 de la lista de la app.\n\nCierra el emulador o reinicia el juego por completo.", "Done: the DNS of that connection inside the game will be erased when the game opens or restarts, and it was also removed from the app's list.\n\nClose the emulator or restart the game completely.", "Fertig: Der DNS dieser Verbindung wird im Spiel beim \u00d6ffnen oder Neustarten gel\u00f6scht und wurde auch aus der Liste der App entfernt.\n\nSchlie\u00dfe den Emulator oder starte das Spiel vollst\u00e4ndig neu.", "Termin\u00e9 : le DNS de cette connexion dans le jeu sera effac\u00e9 \u00e0 l'ouverture ou au red\u00e9marrage du jeu et a aussi \u00e9t\u00e9 retir\u00e9 de la liste de l'application.\n\nFermez compl\u00e8tement l'\u00e9mulateur ou red\u00e9marrez le jeu.", "Fatto: il DNS di quella connessione all'interno del gioco verr\u00e0 cancellato all'apertura o al riavvio del gioco ed \u00e8 stato rimosso anche dall'elenco dell'app.\n\nChiudi completamente l'emulatore o riavvia il gioco.", "\u5b8c\u4e86:\u305d\u306e\u63a5\u7d9a\u306e\u30b2\u30fc\u30e0\u5185DNS\u306f\u3001\u30b2\u30fc\u30e0\u3092\u958b\u304f\u304b\u518d\u8d77\u52d5\u3059\u308b\u3068\u304d\u306b\u6d88\u53bb\u3055\u308c\u3001\u30a2\u30d7\u30ea\u306e\u4e00\u89a7\u304b\u3089\u3082\u524a\u9664\u3055\u308c\u307e\u3057\u305f\u3002\n\n\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u5b8c\u5168\u306b\u7d42\u4e86\u3059\u308b\u304b\u3001\u30b2\u30fc\u30e0\u3092\u518d\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Pronto: o DNS dessa conex\u00e3o dentro do jogo ser\u00e1 apagado ao abrir ou reiniciar o jogo e tamb\u00e9m foi removido da lista do app.\n\nFeche o emulador ou reinicie o jogo por completo.", "\u5b8c\u6210\uff1a\u8be5\u8fde\u63a5\u5728\u6e38\u620f\u5185\u7684 DNS \u5c06\u5728\u6253\u5f00\u6216\u91cd\u542f\u6e38\u620f\u65f6\u88ab\u6e05\u9664\uff0c\u5e76\u4e14\u5df2\u4ece\u5e94\u7528\u5217\u8868\u4e2d\u79fb\u9664\u3002\n\n\u8bf7\u5b8c\u5168\u5173\u95ed\u6a21\u62df\u5668\u6216\u91cd\u542f\u6e38\u620f\u3002");
            a("Borrar DNS del juego", "Erase game DNS", "DNS im Spiel l\u00f6schen", "Effacer le DNS du jeu", "Cancella DNS del gioco", "\u30b2\u30fc\u30e0\u5185\u306eDNS\u3092\u6d88\u53bb", "Apagar DNS do jogo", "\u6e05\u9664\u6e38\u620f\u5185 DNS");
            a("Se borrar\u00e1 el DNS 1 y el DNS 2 de ", "DNS 1 and DNS 2 of ", "DNS 1 und DNS 2 von ", "Le DNS 1 et le DNS 2 de ", "DNS 1 e DNS 2 di ", "\u6b21\u306eDNS 1\u3068DNS 2\u304c\u6d88\u53bb\u3055\u308c\u307e\u3059:", "Ser\u00e3o apagados o DNS 1 e o DNS 2 d", "\u5c06\u6e05\u9664 ");
            a(" dentro del juego (quedan en 0.0.0.0) y tambi\u00e9n se quitar\u00e1n de los servidores elegidos aqu\u00ed.\n\nSe aplica al abrir o reiniciar el juego: cierra el emulador o reinicia el juego por completo.", " inside the game will be erased (they become 0.0.0.0) and will also be removed from the servers chosen here.\n\nIt applies when the game is opened or restarted: close the emulator or restart the game completely.", " werden im Spiel gel\u00f6scht (sie werden zu 0.0.0.0) und auch aus den hier gew\u00e4hlten Servern entfernt.\n\nGilt beim \u00d6ffnen oder Neustarten des Spiels: Schlie\u00dfe den Emulator oder starte das Spiel vollst\u00e4ndig neu.", " dans le jeu seront effac\u00e9s (ils passent \u00e0 0.0.0.0) et seront aussi retir\u00e9s des serveurs choisis ici.\n\nS'applique \u00e0 l'ouverture ou au red\u00e9marrage du jeu : fermez compl\u00e8tement l'\u00e9mulateur ou red\u00e9marrez le jeu.", " all'interno del gioco verranno cancellati (diventano 0.0.0.0) e verranno rimossi anche dai server scelti qui.\n\nSi applica all'apertura o al riavvio del gioco: chiudi completamente l'emulatore o riavvia il gioco.", " \u30b2\u30fc\u30e0\u5185\u3067\u6d88\u53bb\u3055\u308c(0.0.0.0\u306b\u306a\u308a\u307e\u3059)\u3001\u3053\u3053\u3067\u9078\u3093\u3060\u30b5\u30fc\u30d0\u30fc\u304b\u3089\u3082\u5916\u3055\u308c\u307e\u3059\u3002\n\n\u30b2\u30fc\u30e0\u3092\u958b\u304f\u304b\u518d\u8d77\u52d5\u3059\u308b\u3068\u304d\u306b\u53cd\u6620\u3055\u308c\u307e\u3059\u3002\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u5b8c\u5168\u306b\u7d42\u4e86\u3059\u308b\u304b\u3001\u30b2\u30fc\u30e0\u3092\u518d\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044\u3002", " dentro do jogo (ficam em 0.0.0.0) e tamb\u00e9m ser\u00e3o removidos dos servidores escolhidos aqui.\n\nVale ao abrir ou reiniciar o jogo: feche o emulador ou reinicie o jogo por completo.", " \u5728\u6e38\u620f\u5185\u7684 DNS 1 \u548c DNS 2\uff08\u6062\u590d\u4e3a 0.0.0.0\uff09\uff0c\u540c\u65f6\u4e5f\u4f1a\u4ece\u8fd9\u91cc\u9009\u62e9\u7684\u670d\u52a1\u5668\u4e2d\u79fb\u9664\u3002\n\n\u5c06\u5728\u6253\u5f00\u6216\u91cd\u542f\u6e38\u620f\u65f6\u751f\u6548\uff1a\u8bf7\u5b8c\u5168\u5173\u95ed\u6a21\u62df\u5668\u6216\u91cd\u542f\u6e38\u620f\u3002");
            a("Borrar", "Delete", "L\u00f6schen", "Effacer", "Cancella", "\u6d88\u53bb", "Apagar", "\u6e05\u9664");
            a(" (dentro del juego): ", " (inside the game): ", " (im Spiel): ", " (dans le jeu) : ", " (all'interno del gioco): ", " (\u30b2\u30fc\u30e0\u5185):", " (dentro do jogo): ", " (\u6e38\u620f\u5185): ");
            a("Borrar las 3 conexiones", "Erase all 3 connections", "Alle 3 Verbindungen l\u00f6schen", "Effacer les 3 connexions", "Cancella tutte e 3 le connessioni", "3\u3064\u306e\u63a5\u7d9a\u3059\u3079\u3066\u3092\u6d88\u53bb", "Apagar as 3 conex\u00f5es", "\u6e05\u9664 3 \u4e2a\u8fde\u63a5");
            a("Borrar DNS dentro del juego", "Erase DNS inside the game", "DNS im Spiel l\u00f6schen", "Effacer le DNS dans le jeu", "Cancella DNS all'interno del gioco", "\u30b2\u30fc\u30e0\u5185\u306eDNS\u3092\u6d88\u53bb", "Apagar DNS dentro do jogo", "\u6e05\u9664\u6e38\u620f\u5185 DNS");
            a("las 3 conexiones", "all 3 connections", "alle 3 Verbindungen", "les 3 connexions", "tutte e 3 le connessioni", "3\u3064\u306e\u63a5\u7d9a\u3059\u3079\u3066", "as 3 conex\u00f5es", "3 \u4e2a\u8fde\u63a5");
            a("La Conexi\u00f3n ", "Connection ", "Die Verbindung ", "La connexion ", "La connessione ", "\u63a5\u7d9a", "A Conex\u00e3o ", "\u8fde\u63a5 ");
            a(" no tiene ning\u00fan DNS guardado dentro del juego.", " has no DNS saved inside the game.", " hat keinen im Spiel gespeicherten DNS.", " n'a aucun DNS enregistr\u00e9 dans le jeu.", " non ha nessun DNS salvato all'interno del gioco.", " \u306b\u306f\u3001\u30b2\u30fc\u30e0\u5185\u306b\u4fdd\u5b58\u3055\u308c\u305fDNS\u304c\u3042\u308a\u307e\u305b\u3093\u3002", " n\u00e3o tem nenhum DNS salvo dentro do jogo.", " \u5728\u6e38\u620f\u5185\u6ca1\u6709\u4fdd\u5b58\u4efb\u4f55 DNS\u3002");
            a("la Conexi\u00f3n ", "connection ", "die Verbindung ", "la connexion ", "la connessione ", "\u63a5\u7d9a", "a Conex\u00e3o ", "\u8fde\u63a5 ");
            a("Vac\u00edo (sin datos)", "Empty (no data)", "Leer (keine Daten)", "Vide (sans donn\u00e9es)", "Vuota (senza dati)", "\u7a7a(\u30c7\u30fc\u30bf\u306a\u3057)", "Vazio (sem dados)", "\u7a7a\uff08\u65e0\u6570\u636e\uff09");
            a("\"Vac\u00edo\" deja la conexi\u00f3n solo con el nombre Drastic y todo lo dem\u00e1s en blanco. La X de cada conexi\u00f3n la pone en Vac\u00edo.", "\"Empty\" leaves the connection with only the name Drastic and everything else blank. The X next to each connection sets it to Empty.", "\u201eLeer\u201c l\u00e4sst die Verbindung nur mit dem Namen Drastic und alles andere leer. Das X neben jeder Verbindung setzt sie auf Leer.", "\u00ab Vide \u00bb laisse la connexion avec seulement le nom Drastic et tout le reste vierge. Le X \u00e0 c\u00f4t\u00e9 de chaque connexion la met sur Vide.", "\"Vuota\" lascia la connessione solo con il nome Drastic e tutto il resto in bianco. La X accanto a ogni connessione la imposta su Vuota.", "\u300c\u7a7a\u300d\u3092\u9078\u3076\u3068\u3001\u63a5\u7d9a\u306fDrastic\u3068\u3044\u3046\u540d\u524d\u3060\u3051\u306b\u306a\u308a\u3001\u4ed6\u306f\u3059\u3079\u3066\u7a7a\u767d\u306b\u306a\u308a\u307e\u3059\u3002\u5404\u63a5\u7d9a\u306e\u2715\u3067\u300c\u7a7a\u300d\u306b\u3067\u304d\u307e\u3059\u3002", "\"Vazio\" deixa a conex\u00e3o apenas com o nome Drastic e todo o resto em branco. O X de cada conex\u00e3o a coloca em Vazio.", "\u9009\u62e9\u201c\u7a7a\u201d\u540e\uff0c\u8fde\u63a5\u53ea\u4fdd\u7559 Drastic \u8fd9\u4e2a\u540d\u79f0\uff0c\u5176\u4f59\u5168\u90e8\u7559\u7a7a\u3002\u6bcf\u4e2a\u8fde\u63a5\u65c1\u7684 \u2715 \u53ef\u5c06\u5176\u8bbe\u4e3a\u201c\u7a7a\u201d\u3002");
            a("Dejar esta conexi\u00f3n vac\u00eda", "Leave this connection empty", "Diese Verbindung leeren", "Laisser cette connexion vide", "Lascia vuota questa connessione", "\u3053\u306e\u63a5\u7d9a\u3092\u7a7a\u306b\u3059\u308b", "Deixar esta conex\u00e3o vazia", "\u5c06\u6b64\u8fde\u63a5\u8bbe\u4e3a\u7a7a");
            a("Versi\u00f3n distinta", "Different version", "Andere Version", "Version diff\u00e9rente", "Versione diversa", "\u30d0\u30fc\u30b8\u30e7\u30f3\u304c\u7570\u306a\u308a\u307e\u3059", "Vers\u00e3o diferente", "\u7248\u672c\u4e0d\u540c");
            a("Tu versi\u00f3n y la del anfitri\u00f3n son distintas. Usa la misma versi\u00f3n o actualiza la app con la misma versi\u00f3n que la otra persona: los dos deben tener exactamente la misma para jugar juntos (por Wi-Fi local o por ZeroTier).\n\nTu versi\u00f3n: ", "Your version and the host's version are different. Use the same version or update the app to the same version as the other person: both must have exactly the same one to play together (over local Wi-Fi or ZeroTier).\n\nYour version: ", "Deine Version und die des Gastgebers sind verschieden. Verwende dieselbe Version oder aktualisiere die App auf dieselbe Version wie die andere Person: Beide m\u00fcssen genau dieselbe haben, um zusammen zu spielen (per lokalem WLAN oder ZeroTier).\n\nDeine Version: ", "Votre version et celle de l'h\u00f4te sont diff\u00e9rentes. Utilisez la m\u00eame version ou mettez l'application \u00e0 jour vers la m\u00eame version que l'autre personne : les deux doivent avoir exactement la m\u00eame pour jouer ensemble (en Wi-Fi local ou via ZeroTier).\n\nVotre version : ", "La tua versione e quella dell'host sono diverse. Usa la stessa versione o aggiorna l'app alla stessa versione dell'altra persona: entrambi dovete avere esattamente la stessa per giocare insieme (con Wi-Fi locale o ZeroTier).\n\nLa tua versione: ", "\u3042\u306a\u305f\u3068\u30db\u30b9\u30c8\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u304c\u7570\u306a\u308a\u307e\u3059\u3002\u76f8\u624b\u3068\u540c\u3058\u30d0\u30fc\u30b8\u30e7\u30f3\u3092\u4f7f\u3046\u304b\u3001\u30a2\u30d7\u30ea\u3092\u76f8\u624b\u3068\u540c\u3058\u30d0\u30fc\u30b8\u30e7\u30f3\u306b\u30a2\u30c3\u30d7\u30c7\u30fc\u30c8\u3057\u3066\u304f\u3060\u3055\u3044\u3002\u4e00\u7dd2\u306b\u904a\u3076\u306b\u306f\u4e21\u8005\u304c\u307e\u3063\u305f\u304f\u540c\u3058\u30d0\u30fc\u30b8\u30e7\u30f3\u3067\u3042\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059(\u30ed\u30fc\u30ab\u30ebWi-Fi\u307e\u305f\u306fZeroTier)\u3002\n\n\u3042\u306a\u305f\u306e\u30d0\u30fc\u30b8\u30e7\u30f3:", "Sua vers\u00e3o e a do anfitri\u00e3o s\u00e3o diferentes. Use a mesma vers\u00e3o ou atualize o app para a mesma vers\u00e3o da outra pessoa: os dois devem ter exatamente a mesma para jogar juntos (por Wi-Fi local ou ZeroTier).\n\nSua vers\u00e3o: ", "\u4f60\u7684\u7248\u672c\u4e0e\u623f\u4e3b\u7684\u7248\u672c\u4e0d\u540c\u3002\u8bf7\u4f7f\u7528\u76f8\u540c\u7684\u7248\u672c\uff0c\u6216\u5c06\u5e94\u7528\u66f4\u65b0\u5230\u4e0e\u5bf9\u65b9\u76f8\u540c\u7684\u7248\u672c\uff1a\u53cc\u65b9\u5fc5\u987b\u5b8c\u5168\u4e00\u81f4\u624d\u80fd\u4e00\u8d77\u6e38\u620f\uff08\u901a\u8fc7\u672c\u5730 Wi-Fi \u6216 ZeroTier\uff09\u3002\n\n\u4f60\u7684\u7248\u672c\uff1a");
            a("Versi\u00f3n del anfitri\u00f3n: ", "Host version: ", "Version des Gastgebers: ", "Version de l'h\u00f4te : ", "Versione dell'host: ", "\u30db\u30b9\u30c8\u306e\u30d0\u30fc\u30b8\u30e7\u30f3:", "Vers\u00e3o do anfitri\u00e3o: ", "\u623f\u4e3b\u7248\u672c\uff1a");
            a("Alguien con la versi\u00f3n ", "Someone with app version ", "Jemand mit App-Version ", "Quelqu'un avec la version ", "Qualcuno con la versione ", "\u30d0\u30fc\u30b8\u30e7\u30f3", "Algu\u00e9m com a vers\u00e3o ", "\u6709\u4eba\u4f7f\u7528\u7248\u672c ");
            a(" de la app intent\u00f3 entrar a tu sala. Los dos deben tener la misma versi\u00f3n. La tuya: ", " tried to join your room. Both must have the same version. Yours: ", " wollte deinem Raum beitreten. Beide m\u00fcssen dieselbe Version haben. Deine: ", " de l'application a essay\u00e9 de rejoindre ta salle. Les deux doivent avoir la m\u00eame version. La tienne : ", " dell'app ha provato a entrare nella tua stanza. Devono avere la stessa versione. La tua: ", "\u306e\u30a2\u30d7\u30ea\u3092\u4f7f\u3046\u4eba\u304c\u30eb\u30fc\u30e0\u306b\u53c2\u52a0\u3057\u3088\u3046\u3068\u3057\u307e\u3057\u305f\u3002\u4e21\u65b9\u3068\u3082\u540c\u3058\u30d0\u30fc\u30b8\u30e7\u30f3\u304c\u5fc5\u8981\u3067\u3059\u3002\u3042\u306a\u305f\u306e\u30d0\u30fc\u30b8\u30e7\u30f3:", " do app tentou entrar na sua sala. Os dois devem ter a mesma vers\u00e3o. A sua: ", " \u7684\u5e94\u7528\u5c1d\u8bd5\u52a0\u5165\u4f60\u7684\u623f\u95f4\u3002\u53cc\u65b9\u5fc5\u987b\u4f7f\u7528\u76f8\u540c\u7248\u672c\u3002\u4f60\u7684\u7248\u672c\uff1a");
            a("Versi\u00f3n de la app: ", "App version: ", "App-Version: ", "Version de l'application : ", "Versione dell'app: ", "\u30a2\u30d7\u30ea\u306e\u30d0\u30fc\u30b8\u30e7\u30f3:", "Vers\u00e3o do app: ", "\u5e94\u7528\u7248\u672c\uff1a");
            a(" (los dos jugadores deben tener la misma)", " (both players must have the same one)", " (beide Spieler m\u00fcssen dieselbe haben)", " (les deux joueurs doivent avoir la m\u00eame)", " (entrambi i giocatori devono avere la stessa)", "(\u4e21\u8005\u304c\u540c\u3058\u30d0\u30fc\u30b8\u30e7\u30f3\u3092\u4f7f\u3046\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059)", " (os dois jogadores devem ter a mesma)", "\uff08\u53cc\u65b9\u5fc5\u987b\u4f7f\u7528\u76f8\u540c\u7684\u7248\u672c\uff09");
            a("Personalizado...", "Custom...", "Benutzerdefiniert...", "Personnalis\u00e9...", "Personalizzato...", "\u30ab\u30b9\u30bf\u30e0...", "Personalizado...", "\u81ea\u5b9a\u4e49\u2026\u2026");
            a("Elige un DNS para cada conexi\u00f3n. \"Ninguno\" deja el que ya tienes dentro del juego; si ya hab\u00edas elegido uno aqu\u00ed, se borra al reiniciar.", "Choose a DNS for each connection. \"None\" keeps the one you already have inside the game; if you had already chosen one here, it is erased on restart.", "W\u00e4hle f\u00fcr jede Verbindung einen DNS. \u201eKeiner\u201c beh\u00e4lt den, den du bereits im Spiel hast; hattest du hier schon einen gew\u00e4hlt, wird er beim Neustart gel\u00f6scht.", "Choisissez un DNS pour chaque connexion. \u00ab Aucun \u00bb conserve celui que vous avez d\u00e9j\u00e0 dans le jeu ; si vous en aviez choisi un ici, il est effac\u00e9 au red\u00e9marrage.", "Scegli un DNS per ogni connessione. \"Nessuno\" mantiene quello che hai gi\u00e0 nel gioco; se ne avevi scelto uno qui, viene cancellato al riavvio.", "\u63a5\u7d9a\u3054\u3068\u306bDNS\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002\u300c\u306a\u3057\u300d\u306f\u30b2\u30fc\u30e0\u5185\u306e\u65e2\u5b58\u306eDNS\u3092\u6b8b\u3057\u307e\u3059\u3002\u3053\u3053\u3067\u9078\u3093\u3067\u3044\u305f\u5834\u5408\u306f\u518d\u8d77\u52d5\u6642\u306b\u6d88\u53bb\u3055\u308c\u307e\u3059\u3002", "Escolha um DNS para cada conex\u00e3o. \"Nenhum\" mant\u00e9m o que voc\u00ea j\u00e1 tem dentro do jogo; se voc\u00ea j\u00e1 tinha escolhido um aqui, ele \u00e9 apagado ao reiniciar.", "\u4e3a\u6bcf\u4e2a\u8fde\u63a5\u9009\u62e9\u4e00\u4e2a DNS\u3002\u9009\u62e9\u201c\u65e0\u201d\u4f1a\u4fdd\u7559\u6e38\u620f\u5185\u5df2\u6709\u7684\u8bbe\u7f6e\uff1b\u5982\u679c\u4e4b\u524d\u5728\u8fd9\u91cc\u9009\u8fc7\uff0c\u91cd\u542f\u65f6\u4f1a\u88ab\u6e05\u9664\u3002");
            a("Si tienes problemas de conexi\u00f3n, usa una VPN.", "If you have connection problems, use a VPN.", "Bei Verbindungsproblemen nutze ein VPN.", "En cas de probl\u00e8me de connexion, utilisez un VPN.", "Se hai problemi di connessione, usa una VPN.", "\u63a5\u7d9a\u306b\u554f\u984c\u304c\u3042\u308b\u5834\u5408\u306f\u3001VPN\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "Se voc\u00ea tiver problemas de conex\u00e3o, use uma VPN.", "\u5982\u679c\u9047\u5230\u8fde\u63a5\u95ee\u9898\uff0c\u8bf7\u4f7f\u7528 VPN\u3002");
            a("DNS 1 (primario)", "DNS 1 (primary)", "DNS 1 (prim\u00e4r)", "DNS 1 (principal)", "DNS 1 (primario)", "DNS 1(\u30d7\u30e9\u30a4\u30de\u30ea)", "DNS 1 (prim\u00e1rio)", "DNS 1\uff08\u4e3b\uff09");
            a("DNS 2 (vac\u00edo = 0.0.0.0)", "DNS 2 (empty = 0.0.0.0)", "DNS 2 (leer = 0.0.0.0)", "DNS 2 (vide = 0.0.0.0)", "DNS 2 (vuoto = 0.0.0.0)", "DNS 2(\u7a7a\u6b04 = 0.0.0.0)", "DNS 2 (vazio = 0.0.0.0)", "DNS 2\uff08\u7559\u7a7a = 0.0.0.0\uff09");
            a("Ver DNS elegidos y los de dentro del juego", "View chosen DNS and those inside the game", "Gew\u00e4hlte DNS und die im Spiel anzeigen", "Voir les DNS choisis et ceux du jeu", "Vedi i DNS scelti e quelli all'interno del gioco", "\u9078\u3093\u3060DNS\u3068\u30b2\u30fc\u30e0\u5185\u306eDNS\u3092\u898b\u308b", "Ver DNS escolhidos e os de dentro do jogo", "\u67e5\u770b\u5df2\u9009\u62e9\u7684 DNS \u548c\u6e38\u620f\u5185\u7684 DNS");
            a("Borrar DNS dentro del juego...", "Erase DNS inside the game...", "DNS im Spiel l\u00f6schen...", "Effacer le DNS dans le jeu...", "Cancella DNS all'interno del gioco...", "\u30b2\u30fc\u30e0\u5185\u306eDNS\u3092\u6d88\u53bb...", "Apagar DNS dentro do jogo...", "\u6e05\u9664\u6e38\u620f\u5185 DNS\u2026\u2026");
            a("Guardar", "Save", "Speichern", "Enregistrer", "Salva", "\u4fdd\u5b58", "Salvar", "\u4fdd\u5b58");
            a(": escribe un DNS v\u00e1lido (ej. 178.62.43.212) o elige Ninguno.", ": enter a valid DNS (e.g. 178.62.43.212) or choose None.", ": Gib einen g\u00fcltigen DNS ein (z. B. 178.62.43.212) oder w\u00e4hle Keiner.", " : saisissez un DNS valide (ex. 178.62.43.212) ou choisissez Aucun.", ": scrivi un DNS valido (es. 178.62.43.212) oppure scegli Nessuno.", ":\u6709\u52b9\u306aDNS(\u4f8b:178.62.43.212)\u3092\u5165\u529b\u3059\u308b\u304b\u3001\u300c\u306a\u3057\u300d\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", ": digite um DNS v\u00e1lido (ex.: 178.62.43.212) ou escolha Nenhum.", "\uff1a\u8bf7\u8f93\u5165\u6709\u6548\u7684 DNS\uff08\u4f8b\u5982 178.62.43.212\uff09\uff0c\u6216\u9009\u62e9\u201c\u65e0\u201d\u3002");
            a("La Conexi\u00f3n ", "Connection ", "Verbindung ", "La connexion ", "La connessione ", "\u63a5\u7d9a", "A Conex\u00e3o ", "\u8fde\u63a5 ");
            a(" y la Conexi\u00f3n ", " and Connection ", " und Verbindung ", " et la connexion ", " e la connessione ", " \u3068\u63a5\u7d9a", " e a Conex\u00e3o ", " \u548c\u8fde\u63a5 ");
            a(" tienen el mismo DNS. Cada conexi\u00f3n debe ser distinta.", " have the same DNS. Each connection must be different.", " haben denselben DNS. Jede Verbindung muss unterschiedlich sein.", " ont le m\u00eame DNS. Chaque connexion doit \u00eatre diff\u00e9rente.", " hanno lo stesso DNS. Ogni connessione deve essere diversa.", " \u306eDNS\u304c\u540c\u3058\u3067\u3059\u3002\u63a5\u7d9a\u3054\u3068\u306b\u5225\u306eDNS\u306b\u3057\u3066\u304f\u3060\u3055\u3044.", " t\u00eam o mesmo DNS. Cada conex\u00e3o deve ser diferente.", " \u7684 DNS \u76f8\u540c\u3002\u6bcf\u4e2a\u8fde\u63a5\u5fc5\u987b\u4f7f\u7528\u4e0d\u540c\u7684 DNS\u3002");
            a("No se pudo guardar. Revisa la carpeta de datos de DraStic.", "Could not save. Check the DraStic data folder.", "Speichern fehlgeschlagen. Pr\u00fcfe den DraStic-Datenordner.", "Impossible d'enregistrer. V\u00e9rifiez le dossier de donn\u00e9es de DraStic.", "Impossibile salvare. Controlla la cartella dati di DraStic.", "\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002DraStic\u306e\u30c7\u30fc\u30bf\u30d5\u30a9\u30eb\u30c0\u3092\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "N\u00e3o foi poss\u00edvel salvar. Verifique a pasta de dados do DraStic.", "\u65e0\u6cd5\u4fdd\u5b58\u3002\u8bf7\u68c0\u67e5 DraStic \u7684\u6570\u636e\u6587\u4ef6\u5939\u3002");
            a("Guardado.\n\n", "Saved.\n\n", "Gespeichert.\n\n", "Enregistr\u00e9.\n\n", "Salvato.\n\n", "\u4fdd\u5b58\u3057\u307e\u3057\u305f\u3002\n\n", "Salvo.\n\n", "\u5df2\u4fdd\u5b58\u3002\n\n");
            a("Quitar una conexi\u00f3n", "Remove a connection", "Eine Verbindung entfernen", "Retirer une connexion", "Rimuovi una connessione", "\u63a5\u7d9a\u3092\u5916\u3059", "Remover uma conex\u00e3o", "\u91ca\u653e\u4e00\u4e2a\u8fde\u63a5");
            a(" ya estaba libre.\n\n", " was already free.\n\n", " war bereits frei.\n\n", " \u00e9tait d\u00e9j\u00e0 libre.\n\n", " era gi\u00e0 libero.\n\n", " \u306f\u3059\u3067\u306b\u7a7a\u3044\u3066\u3044\u307e\u3059\u3002\n\n", " j\u00e1 estava livre.\n\n", " \u672c\u6765\u5c31\u662f\u7a7a\u95f2\u7684\u3002\n\n");
            a("No se pudo guardar.", "Could not save.", "Speichern fehlgeschlagen.", "Impossible d'enregistrer.", "Impossibile salvare.", "\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o foi poss\u00edvel salvar.", "\u65e0\u6cd5\u4fdd\u5b58\u3002");
            a(" liberada.\n\n", " freed.\n\n", " freigegeben.\n\n", " lib\u00e9r\u00e9e.\n\n", " liberata.\n\n", " \u3092\u89e3\u653e\u3057\u307e\u3057\u305f\u3002\n\n", " liberada.\n\n", " \u5df2\u91ca\u653e\u3002\n\n");
            a("DNS 2 (secundario, vac\u00edo = 0.0.0.0)", "DNS 2 (secondary, empty = 0.0.0.0)", "DNS 2 (sekund\u00e4r, leer = 0.0.0.0)", "DNS 2 (secondaire, vide = 0.0.0.0)", "DNS 2 (secondario, vuoto = 0.0.0.0)", "DNS 2(\u30bb\u30ab\u30f3\u30c0\u30ea\u3001\u7a7a\u6b04 = 0.0.0.0)", "DNS 2 (secund\u00e1rio, vazio = 0.0.0.0)", "DNS 2\uff08\u5907\u7528\uff0c\u7559\u7a7a = 0.0.0.0\uff09");
            a(": ocupada por ", ": taken by ", ": belegt durch ", " : occup\u00e9e par ", ": occupata da ", ":\u4f7f\u7528\u4e2d(\u4f7f\u7528\u5148:", ": ocupada por ", "\uff1a\u5df2\u88ab\u5360\u7528\uff0c\u5360\u7528\u8005\u662f ");
            a(" (se cambia desde la lista)", " (change it from the list)", " (wird \u00fcber die Liste ge\u00e4ndert)", " (se modifie depuis la liste)", " (si cambia dall'elenco)", " (\u4e00\u89a7\u304b\u3089\u5909\u66f4\u3057\u307e\u3059)", " (altere pela lista)", " (\u5728\u5217\u8868\u4e2d\u66f4\u6539)");
            a("DNS personalizado (hasta 3)", "Custom DNS (up to 3)", "Benutzerdefinierter DNS (bis zu 3)", "DNS personnalis\u00e9 (jusqu'\u00e0 3)", "DNS personalizzato (fino a 3)", "\u30ab\u30b9\u30bf\u30e0DNS(\u6700\u59273\u3064)", "DNS personalizado (at\u00e9 3)", "\u81ea\u5b9a\u4e49 DNS\uff08\u6700\u591a 3 \u4e2a\uff09");
            a("DNS personalizado", "Custom DNS", "Benutzerdefinierter DNS", "DNS personnalis\u00e9", "DNS personalizzato", "\u30ab\u30b9\u30bf\u30e0DNS", "DNS personalizado", "\u81ea\u5b9a\u4e49 DNS");
            a(": escribe direcciones v\u00e1lidas, por ejemplo 178.62.43.212.", ": enter valid addresses, for example 178.62.43.212.", ": Gib g\u00fcltige Adressen ein, zum Beispiel 178.62.43.212.", " : saisissez des adresses valides, par exemple 178.62.43.212.", ": scrivi indirizzi validi, ad esempio 178.62.43.212.", ":\u6709\u52b9\u306a\u30a2\u30c9\u30ec\u30b9(\u4f8b:178.62.43.212)\u3092\u5165\u529b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", ": digite endere\u00e7os v\u00e1lidos, por exemplo 178.62.43.212.", "\uff1a\u8bf7\u8f93\u5165\u6709\u6548\u7684\u5730\u5740\uff0c\u4f8b\u5982 178.62.43.212\u3002");
            a("El DNS ", "The DNS ", "Der DNS ", "Le DNS ", "Il DNS ", "DNS", "O DNS ", "DNS ");
            a(" est\u00e1 repetido en la Conexi\u00f3n ", " is repeated in Connection ", " ist doppelt in Verbindung ", " est r\u00e9p\u00e9t\u00e9 dans la connexion ", " \u00e8 ripetuto nella connessione ", " \u304c\u63a5\u7d9a", " est\u00e1 repetido na Conex\u00e3o ", " \u4e0e\u8fde\u63a5 ");
            a(". Cada conexi\u00f3n debe tener un DNS distinto.", ". Each connection must have a different DNS.", ". Jede Verbindung muss einen anderen DNS haben.", ". Chaque connexion doit avoir un DNS diff\u00e9rent.", ". Ogni connessione deve avere un DNS diverso.", " \u3067\u91cd\u8907\u3057\u3066\u3044\u307e\u3059\u3002\u63a5\u7d9a\u3054\u3068\u306b\u5225\u306eDNS\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", ". Cada conex\u00e3o deve ter um DNS diferente.", " \u91cd\u590d\u3002\u6bcf\u4e2a\u8fde\u63a5\u5fc5\u987b\u4f7f\u7528\u4e0d\u540c\u7684 DNS\u3002");
            a("DNS personalizado guardado.\n\n", "Custom DNS saved.\n\n", "Benutzerdefinierter DNS gespeichert.\n\n", "DNS personnalis\u00e9 enregistr\u00e9.\n\n", "DNS personalizzato salvato.\n\n", "\u30ab\u30b9\u30bf\u30e0DNS\u3092\u4fdd\u5b58\u3057\u307e\u3057\u305f\u3002\n\n", "DNS personalizado salvo.\n\n", "\u81ea\u5b9a\u4e49 DNS \u5df2\u4fdd\u5b58\u3002\n\n");
            a("error: respuesta no v\u00e1lida", "error: invalid response", "Fehler: ung\u00fcltige Antwort", "erreur : r\u00e9ponse non valide", "errore: risposta non valida", "\u30a8\u30e9\u30fc:\u7121\u52b9\u306a\u5fdc\u7b54", "erro: resposta inv\u00e1lida", "\u9519\u8bef\uff1a\u54cd\u5e94\u65e0\u6548");
            a("error: el servidor no conoce ese nombre", "error: the server does not know that name", "Fehler: Der Server kennt diesen Namen nicht", "erreur : le serveur ne conna\u00eet pas ce nom", "errore: il server non conosce quel nome", "\u30a8\u30e9\u30fc:\u30b5\u30fc\u30d0\u30fc\u304c\u305d\u306e\u540d\u524d\u3092\u8a8d\u8b58\u3057\u307e\u305b\u3093", "erro: o servidor n\u00e3o reconhece esse nome", "\u9519\u8bef\uff1a\u670d\u52a1\u5668\u65e0\u6cd5\u8bc6\u522b\u8be5\u57df\u540d");
            a("error: sin direcci\u00f3n en la respuesta", "error: no address in the response", "Fehler: keine Adresse in der Antwort", "erreur : aucune adresse dans la r\u00e9ponse", "errore: nessun indirizzo nella risposta", "\u30a8\u30e9\u30fc:\u5fdc\u7b54\u306b\u30a2\u30c9\u30ec\u30b9\u304c\u3042\u308a\u307e\u305b\u3093", "erro: sem endere\u00e7o na resposta", "\u9519\u8bef\uff1a\u54cd\u5e94\u4e2d\u6ca1\u6709\u5730\u5740");
            a("error: el servidor no responde (3 s)", "error: the server does not respond (3 s)", "Fehler: Der Server antwortet nicht (3 s)", "erreur : le serveur ne r\u00e9pond pas (3 s)", "errore: il server non risponde (3 s)", "\u30a8\u30e9\u30fc:\u30b5\u30fc\u30d0\u30fc\u304c\u5fdc\u7b54\u3057\u307e\u305b\u3093(3\u79d2)", "erro: o servidor n\u00e3o responde (3 s)", "\u9519\u8bef\uff1a\u670d\u52a1\u5668\u65e0\u54cd\u5e94\uff083 \u79d2\uff09");
            a("error: el tel\u00e9fono no puede llegar a internet", "error: the phone cannot reach the internet", "Fehler: Das Telefon hat keine Internetverbindung", "erreur : le t\u00e9l\u00e9phone n'a pas acc\u00e8s \u00e0 internet", "errore: il telefono non riesce a raggiungere internet", "\u30a8\u30e9\u30fc:\u30b9\u30de\u30db\u304c\u30a4\u30f3\u30bf\u30fc\u30cd\u30c3\u30c8\u306b\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093", "erro: o telefone n\u00e3o consegue acessar a internet", "\u9519\u8bef\uff1a\u624b\u673a\u65e0\u6cd5\u8bbf\u95ee\u4e92\u8054\u7f51");
            a("Probando DNS WFC...", "Testing WFC DNS...", "WFC-DNS wird getestet...", "Test du DNS WFC...", "Test del DNS WFC in corso...", "WFC\u306eDNS\u3092\u30c6\u30b9\u30c8\u4e2d...", "Testando DNS WFC...", "\u6b63\u5728\u6d4b\u8bd5 WFC DNS\u2026\u2026");
            a("\u2713 Conexi\u00f3n WFC activada\n", "\u2713 WFC connection on\n", "\u2713 WFC-Verbindung an\n", "\u2713 Connexion WFC activ\u00e9e\n", "\u2713 Connessione WFC attiva\n", "\u2713 WFC\u63a5\u7d9a:\u30aa\u30f3\n", "\u2713 Conex\u00e3o WFC ativada\n", "\u2713 WFC \u8fde\u63a5\u5df2\u5f00\u542f\n");
            a("\u2717 Conexi\u00f3n WFC desactivada (act\u00edvala y reinicia)\n", "\u2717 WFC connection off (turn it on and restart)\n", "\u2717 WFC-Verbindung aus (aktiviere sie und starte neu)\n", "\u2717 Connexion WFC d\u00e9sactiv\u00e9e (activez-la et red\u00e9marrez)\n", "\u2717 Connessione WFC disattivata (attivala e riavvia)\n", "\u2717 WFC\u63a5\u7d9a:\u30aa\u30d5(\u30aa\u30f3\u306b\u3057\u3066\u518d\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044)\n", "\u2717 Conex\u00e3o WFC desativada (ative-a e reinicie)\n", "\u2717 WFC \u8fde\u63a5\u5df2\u5173\u95ed\uff08\u8bf7\u5f00\u542f\u5e76\u91cd\u542f\uff09\n");
            a("\u2022 Conexi\u00f3n ", "\u2022 Connection ", "\u2022 Verbindung ", "\u2022 Connexion ", "\u2022 Connessione ", "\u2022 \u63a5\u7d9a", "\u2022 Conex\u00e3o ", "\u2022 \u8fde\u63a5 ");
            a(": libre\n", ": free\n", ": frei\n", " : libre\n", ": libero\n", ":\u7a7a\u304d\n", ": livre\n", "\uff1a\u7a7a\u95f2\n");
        }

        private static void load4() {
            a("\u2717 No hay ning\u00fan DNS elegido en Servidor DNS\n", "\u2717 No DNS is chosen in DNS server\n", "\u2717 Unter DNS-Server ist kein DNS gew\u00e4hlt\n", "\u2717 Aucun DNS n'est choisi dans Serveur DNS\n", "\u2717 Nessun DNS scelto in Server DNS\n", "\u2717 \u300cDNS\u30b5\u30fc\u30d0\u30fc\u300d\u3067DNS\u304c\u9078\u3070\u308c\u3066\u3044\u307e\u305b\u3093\n", "\u2717 Nenhum DNS escolhido em Servidor DNS\n", "\u2717 \u5728\u201cDNS \u670d\u52a1\u5668\u201d\u4e2d\u6ca1\u6709\u9009\u62e9\u4efb\u4f55 DNS\n");
            a("\u2717 El juego se mantiene sin conexi\u00f3n porque tiene trucos activados\n", "\u2717 The game stays offline because cheats are enabled\n", "\u2717 Das Spiel bleibt offline, weil Cheats aktiviert sind\n", "\u2717 Le jeu reste hors ligne car des triches sont activ\u00e9es\n", "\u2717 Il gioco resta offline perch\u00e9 ha i trucchi attivi\n", "\u2717 \u30c1\u30fc\u30c8\u304c\u6709\u52b9\u306a\u305f\u3081\u3001\u30b2\u30fc\u30e0\u306f\u30aa\u30d5\u30e9\u30a4\u30f3\u306e\u307e\u307e\u3067\u3059\n", "\u2717 O jogo permanece sem conex\u00e3o porque tem truques ativados\n", "\u2717 \u6e38\u620f\u56e0\u5f00\u542f\u4e86\u91d1\u624b\u6307\u800c\u4fdd\u6301\u79bb\u7ebf\n");
            a("\u2713 El juego est\u00e1 conectado a WFC ahora mismo", "\u2713 The game is connected to WFC right now", "\u2713 Das Spiel ist gerade mit WFC verbunden", "\u2713 Le jeu est connect\u00e9 \u00e0 WFC en ce moment", "\u2713 Il gioco \u00e8 connesso a WFC in questo momento", "\u2713 \u30b2\u30fc\u30e0\u306f\u73fe\u5728WFC\u306b\u63a5\u7d9a\u3055\u308c\u3066\u3044\u307e\u3059", "\u2713 O jogo est\u00e1 conectado ao WFC agora", "\u2713 \u6e38\u620f\u5f53\u524d\u5df2\u8fde\u63a5\u5230 WFC");
            a("\u2022 El juego a\u00fan no se ha conectado a WFC (abre el juego y usa su Conexi\u00f3n Wi-Fi Nintendo, o no est\u00e1 abierto)", "\u2022 The game has not connected to WFC yet (open the game and use its Nintendo Wi-Fi Connection, or it is not open)", "\u2022 Das Spiel hat sich noch nicht mit WFC verbunden (\u00f6ffne das Spiel und nutze die Nintendo-WFC-Verbindung, oder es ist nicht ge\u00f6ffnet)", "\u2022 Le jeu ne s'est pas encore connect\u00e9 \u00e0 WFC (ouvrez le jeu et utilisez sa Connexion Wi-Fi Nintendo, ou il n'est pas ouvert)", "\u2022 Il gioco non si \u00e8 ancora connesso a WFC (apri il gioco e usa la sua Connessione Wi-Fi Nintendo, oppure non \u00e8 aperto)", "\u2022 \u30b2\u30fc\u30e0\u306f\u307e\u3060WFC\u306b\u63a5\u7d9a\u3057\u3066\u3044\u307e\u305b\u3093(\u30b2\u30fc\u30e0\u3092\u958b\u3044\u3066\u30cb\u30f3\u30c6\u30f3\u30c9\u30fcWi-Fi\u30b3\u30cd\u30af\u30b7\u30e7\u30f3\u3092\u4f7f\u3046\u304b\u3001\u30b2\u30fc\u30e0\u304c\u958b\u304b\u308c\u3066\u3044\u307e\u305b\u3093)", "\u2022 O jogo ainda n\u00e3o se conectou ao WFC (abra o jogo e use a Conex\u00e3o Wi-Fi Nintendo, ou ele n\u00e3o est\u00e1 aberto)", "\u2022 \u6e38\u620f\u5c1a\u672a\u8fde\u63a5\u5230 WFC\uff08\u8bf7\u6253\u5f00\u6e38\u620f\u5e76\u4f7f\u7528\u5176 Nintendo Wi-Fi \u8fde\u63a5\uff0c\u6216\u8005\u6e38\u620f\u5c1a\u672a\u6253\u5f00\uff09");
            a("No se pudo acceder a la carpeta de la app.", "Could not access the app folder.", "Auf den App-Ordner konnte nicht zugegriffen werden.", "Impossible d'acc\u00e9der au dossier de l'application.", "Impossibile accedere alla cartella dell'app.", "\u30a2\u30d7\u30ea\u306e\u30d5\u30a9\u30eb\u30c0\u306b\u30a2\u30af\u30bb\u30b9\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o foi poss\u00edvel acessar a pasta do app.", "\u65e0\u6cd5\u8bbf\u95ee\u5e94\u7528\u7684\u6587\u4ef6\u5939\u3002");
            a("Conexi\u00f3n WFC desactivada.\n\nCierra el juego o el emulador y vuelve a abrirlo para que surta efecto.", "WFC connection turned off.\n\nClose the game or the emulator and open it again for this to take effect.", "WFC-Verbindung ausgeschaltet.\n\nSchlie\u00dfe das Spiel oder den Emulator und \u00f6ffne ihn erneut, damit die \u00c4nderung wirksam wird.", "Connexion WFC d\u00e9sactiv\u00e9e.\n\nFermez le jeu ou l'\u00e9mulateur et rouvrez-le pour que cela prenne effet.", "Connessione WFC disattivata.\n\nChiudi il gioco o l'emulatore e riaprilo perch\u00e9 abbia effetto.", "WFC\u63a5\u7d9a\u3092\u30aa\u30d5\u306b\u3057\u307e\u3057\u305f\u3002\n\n\u53cd\u6620\u3059\u308b\u306b\u306f\u3001\u30b2\u30fc\u30e0\u307e\u305f\u306f\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u7d42\u4e86\u3057\u3066\u304b\u3089\u3082\u3046\u4e00\u5ea6\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002", "Conex\u00e3o WFC desativada.\n\nFeche o jogo ou o emulador e abra-o novamente para que tenha efeito.", "WFC \u8fde\u63a5\u5df2\u5173\u95ed\u3002\n\n\u8bf7\u5173\u95ed\u6e38\u620f\u6216\u6a21\u62df\u5668\u540e\u91cd\u65b0\u6253\u5f00\uff0c\u4ee5\u4f7f\u5176\u751f\u6548\u3002");
            a("No se pudo desactivar.", "Could not turn it off.", "Das Ausschalten ist fehlgeschlagen.", "Impossible de la d\u00e9sactiver.", "Impossibile disattivarla.", "\u30aa\u30d5\u306b\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002", "N\u00e3o foi poss\u00edvel desativar.", "\u65e0\u6cd5\u5173\u95ed\u3002");
            a("Conexi\u00f3n WFC activada.\n\nCierra el juego o el emulador y vuelve a abrirlo para que surta efecto. Entra al juego sin crear ninguna sala. Mientras est\u00e9 activada no funcionan los estados guardados.\n\nTambi\u00e9n se desactivar\u00e1n los trucos y el modo r\u00e1pido.", "WFC connection turned on.\n\nClose the game or the emulator and open it again for this to take effect. Enter the game without creating any room. While it is on, save states do not work.\n\nCheats and fast mode will also be turned off.", "WFC-Verbindung eingeschaltet.\n\nSchlie\u00dfe das Spiel oder den Emulator und \u00f6ffne ihn erneut, damit die \u00c4nderung wirksam wird. Starte das Spiel, ohne einen Raum zu erstellen. Solange sie eingeschaltet ist, funktionieren Savestates nicht.\n\nCheats und der Schnellmodus werden ebenfalls ausgeschaltet.", "Connexion WFC activ\u00e9e.\n\nFermez le jeu ou l'\u00e9mulateur et rouvrez-le pour que cela prenne effet. Entrez dans le jeu sans cr\u00e9er de salle. Tant qu'elle est activ\u00e9e, les sauvegardes d'\u00e9tat ne fonctionnent pas.\n\nLes triches et le mode rapide seront aussi d\u00e9sactiv\u00e9s.", "Connessione WFC attivata.\n\nChiudi il gioco o l'emulatore e riaprilo perch\u00e9 abbia effetto. Entra nel gioco senza creare nessuna stanza. Finch\u00e9 \u00e8 attiva, i salvataggi di stato non funzionano.\n\nVerranno disattivati anche i trucchi e la modalit\u00e0 veloce.", "WFC\u63a5\u7d9a\u3092\u30aa\u30f3\u306b\u3057\u307e\u3057\u305f\u3002\n\n\u53cd\u6620\u3059\u308b\u306b\u306f\u3001\u30b2\u30fc\u30e0\u307e\u305f\u306f\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u7d42\u4e86\u3057\u3066\u304b\u3089\u3082\u3046\u4e00\u5ea6\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002\u30eb\u30fc\u30e0\u306f\u4f5c\u6210\u305b\u305a\u306b\u30b2\u30fc\u30e0\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044\u3002\u30aa\u30f3\u306e\u9593\u306f\u3001\u30b9\u30c6\u30fc\u30c8\u30bb\u30fc\u30d6\u306f\u4f7f\u3048\u307e\u305b\u3093\u3002\n\n\u30c1\u30fc\u30c8\u3068\u9ad8\u901f\u30e2\u30fc\u30c9\u3082\u7121\u52b9\u306b\u306a\u308a\u307e\u3059\u3002", "Conex\u00e3o WFC ativada.\n\nFeche o jogo ou o emulador e abra-o novamente para que tenha efeito. Entre no jogo sem criar nenhuma sala. Enquanto estiver ativada, os estados salvos n\u00e3o funcionam.\n\nOs truques e o modo r\u00e1pido tamb\u00e9m ser\u00e3o desativados.", "WFC \u8fde\u63a5\u5df2\u5f00\u542f\u3002\n\n\u8bf7\u5173\u95ed\u6e38\u620f\u6216\u6a21\u62df\u5668\u540e\u91cd\u65b0\u6253\u5f00\uff0c\u4ee5\u4f7f\u5176\u751f\u6548\u3002\u8fdb\u5165\u6e38\u620f\u65f6\u4e0d\u8981\u521b\u5efa\u4efb\u4f55\u623f\u95f4\u3002\u5f00\u542f\u671f\u95f4\u65e0\u6cd5\u4f7f\u7528\u5373\u65f6\u5b58\u6863\u3002\n\n\u91d1\u624b\u6307\u548c\u5feb\u901f\u6a21\u5f0f\u4e5f\u4f1a\u88ab\u5173\u95ed\u3002");
            a("Error: ", "Error: ", "Fehler: ", "Erreur : ", "Errore: ", "\u30a8\u30e9\u30fc:", "Erro: ", "\u9519\u8bef\uff1a");
            a("Continuar", "Continue", "Fortsetzen", "Continuer", "Continua", "\u7d9a\u3051\u308b", "Continuar", "\u7ee7\u7eed");
            a("Firmware y BIOS", "Firmware and BIOS", "Firmware und BIOS", "Firmware et BIOS", "Firmware e BIOS", "\u30d5\u30a1\u30fc\u30e0\u30a6\u30a7\u30a2\u3068BIOS", "Firmware e BIOS", "\u56fa\u4ef6\u548c BIOS");
            a("Ajustes de la instancia 2", "Instance 2 settings", "Einstellungen der Instanz 2", "R\u00e9glages de l'instance 2", "Impostazioni dell'istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u8a2d\u5b9a", "Configura\u00e7\u00f5es da inst\u00e2ncia 2", "\u5b9e\u4f8b 2 \u8bbe\u7f6e");
            a("Instancia 2", "Instance 2", "Instanz 2", "Instance 2", "Istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92", "Inst\u00e2ncia 2", "\u5b9e\u4f8b 2");
            a("Configurar instancia 2", "Configure instance 2", "Instanz 2 konfigurieren", "Configurer l'instance 2", "Configura istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u3092\u8a2d\u5b9a", "Configurar inst\u00e2ncia 2", "\u914d\u7f6e\u5b9e\u4f8b 2");
            a("Borrar instancia 2", "Delete instance 2", "Instanz 2 l\u00f6schen", "Supprimer l'instance 2", "Elimina istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u3092\u524a\u9664", "Apagar inst\u00e2ncia 2", "\u5220\u9664\u5b9e\u4f8b 2");
            a("Usuario: ", "User: ", "Benutzer: ", "Utilisateur : ", "Utente: ", "\u30e6\u30fc\u30b6\u30fc:", "Usu\u00e1rio: ", "\u7528\u6237\uff1a");
            a("Borrar usuario", "Delete user", "Benutzer l\u00f6schen", "Supprimer l'utilisateur", "Elimina utente", "\u30e6\u30fc\u30b6\u30fc\u3092\u524a\u9664", "Apagar usu\u00e1rio", "\u5220\u9664\u7528\u6237");
            a("No se pudieron abrir los ajustes de la instancia 2", "Could not open the settings of instance 2", "Die Einstellungen der Instanz 2 konnten nicht ge\u00f6ffnet werden", "Impossible d'ouvrir les r\u00e9glages de l'instance 2", "Impossibile aprire le impostazioni dell'istanza 2", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u8a2d\u5b9a\u3092\u958b\u3051\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel abrir as configura\u00e7\u00f5es da inst\u00e2ncia 2", "\u65e0\u6cd5\u6253\u5f00\u5b9e\u4f8b 2 \u7684\u8bbe\u7f6e");
            a("Se borran los ajustes de la instancia 2 y su carpeta de guardados (users/", "The settings of instance 2 and its saves folder are deleted (users/", "Die Einstellungen der Instanz 2 und ihr Speicherordner werden gel\u00f6scht (users/", "Les r\u00e9glages de l'instance 2 et son dossier de sauvegardes sont supprim\u00e9s (users/", "Le impostazioni dell'istanza 2 e la sua cartella dei salvataggi vengono eliminate (users/", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u8a2d\u5b9a\u3068\u30bb\u30fc\u30d6\u30d5\u30a9\u30eb\u30c0\u304c\u524a\u9664\u3055\u308c\u307e\u3059(users/", "S\u00e3o apagadas as configura\u00e7\u00f5es da inst\u00e2ncia 2 e sua pasta de salvamentos (users/", "\u5c06\u5220\u9664\u5b9e\u4f8b 2 \u7684\u8bbe\u7f6e\u53ca\u5176\u5b58\u6863\u6587\u4ef6\u5939 (users/");
            a("). Si la instancia 2 est\u00e1 abierta, se cierra.\n\nLa pr\u00f3xima vez que la abras empezar\u00e1 con los ajustes por defecto. No se puede deshacer.", "). If instance 2 is open, it is closed.\n\nThe next time you open it, it will start with the default settings. This cannot be undone.", "). Ist die Instanz 2 ge\u00f6ffnet, wird sie geschlossen.\n\nBeim n\u00e4chsten \u00d6ffnen startet sie mit den Standardeinstellungen. Das kann nicht r\u00fcckg\u00e4ngig gemacht werden.", "). Si l'instance 2 est ouverte, elle est ferm\u00e9e.\n\nLa prochaine fois que vous l'ouvrirez, elle d\u00e9marrera avec les r\u00e9glages par d\u00e9faut. Cette action est irr\u00e9versible.", "). Se l'istanza 2 \u00e8 aperta, viene chiusa.\n\nLa prossima volta che la aprirai partir\u00e0 con le impostazioni predefinite. Non si pu\u00f2 annullare.", ")\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u304c\u8d77\u52d5\u4e2d\u306e\u5834\u5408\u306f\u7d42\u4e86\u3057\u307e\u3059\u3002\n\n\u6b21\u306b\u958b\u304f\u3068\u304d\u306f\u521d\u671f\u8a2d\u5b9a\u3067\u59cb\u307e\u308a\u307e\u3059\u3002\u5143\u306b\u623b\u3059\u3053\u3068\u306f\u3067\u304d\u307e\u305b\u3093\u3002", "). Se a inst\u00e2ncia 2 estiver aberta, ela ser\u00e1 fechada.\n\nNa pr\u00f3xima vez que voc\u00ea abri-la, ela come\u00e7ar\u00e1 com as configura\u00e7\u00f5es padr\u00e3o. N\u00e3o \u00e9 poss\u00edvel desfazer.", ")\u3002\u5982\u679c\u5b9e\u4f8b 2 \u6b63\u5728\u8fd0\u884c\uff0c\u5b83\u4f1a\u88ab\u5173\u95ed\u3002\n\n\u4e0b\u6b21\u6253\u5f00\u65f6\u5c06\u4f7f\u7528\u9ed8\u8ba4\u8bbe\u7f6e\u3002\u6b64\u64cd\u4f5c\u65e0\u6cd5\u64a4\u9500\u3002");
            a("Es el usuario en uso. Cambia a otro usuario (o a Default) para poder borrarlo.", "This is the user in use. Switch to another user (or to Default) to be able to delete it.", "Das ist der aktuell verwendete Benutzer. Wechsle zu einem anderen Benutzer (oder zu Default), um ihn zu l\u00f6schen.", "C'est l'utilisateur en cours d'utilisation. Passez \u00e0 un autre utilisateur (ou \u00e0 Default) pour pouvoir le supprimer.", "\u00c8 l'utente in uso. Passa a un altro utente (o a Default) per poterlo eliminare.", "\u4f7f\u7528\u4e2d\u306e\u30e6\u30fc\u30b6\u30fc\u3067\u3059\u3002\u524a\u9664\u3059\u308b\u306b\u306f\u3001\u5225\u306e\u30e6\u30fc\u30b6\u30fc(\u307e\u305f\u306fDefault)\u306b\u5207\u308a\u66ff\u3048\u3066\u304f\u3060\u3055\u3044\u3002", "\u00c9 o usu\u00e1rio em uso. Mude para outro usu\u00e1rio (ou para Default) para poder apag\u00e1-lo.", "\u8fd9\u662f\u5f53\u524d\u6b63\u5728\u4f7f\u7528\u7684\u7528\u6237\u3002\u8bf7\u5207\u6362\u5230\u5176\u4ed6\u7528\u6237\uff08\u6216 Default\uff09\u540e\u518d\u5220\u9664\u3002");
            a("Se borran los ajustes del usuario \"", "The settings of user \"", "Die Einstellungen des Benutzers \u201e", "Les r\u00e9glages de l'utilisateur \u00ab ", "Le impostazioni dell'utente \"", "\u30e6\u30fc\u30b6\u30fc\u300c", "S\u00e3o apagadas as configura\u00e7\u00f5es do usu\u00e1rio \"", "\u5c06\u5220\u9664\u7528\u6237\u201c");
            a("\" y su carpeta users/", "\" and its users/", "\u201c und sein Ordner users/", " \u00bb et son dossier users/", "\" e la sua cartella users/", "\u300d\u306e\u8a2d\u5b9a\u3068\u30d5\u30a9\u30eb\u30c0 users/", "\" e a pasta users/", "\u201d\u7684\u8bbe\u7f6e\u53ca\u5176\u6587\u4ef6\u5939 users/");
            a(", con sus partidas guardadas.\n\nNo se puede deshacer.", " folder are deleted, including its saved games.\n\nThis cannot be undone.", " werden gel\u00f6scht, einschlie\u00dflich seiner Spielst\u00e4nde.\n\nDas kann nicht r\u00fcckg\u00e4ngig gemacht werden.", " sont supprim\u00e9s, y compris ses parties sauvegard\u00e9es.\n\nCette action est irr\u00e9versible.", " vengono eliminate, comprese le sue partite salvate.\n\nNon si pu\u00f2 annullare.", " \u304c\u3001\u4fdd\u5b58\u30c7\u30fc\u30bf\u3092\u542b\u3081\u3066\u524a\u9664\u3055\u308c\u307e\u3059\u3002\n\n\u5143\u306b\u623b\u3059\u3053\u3068\u306f\u3067\u304d\u307e\u305b\u3093\u3002", ", com os jogos salvos.\n\nN\u00e3o \u00e9 poss\u00edvel desfazer.", "\uff0c\u5305\u62ec\u5176\u4e2d\u7684\u5b58\u6863\u3002\n\n\u6b64\u64cd\u4f5c\u65e0\u6cd5\u64a4\u9500\u3002");
            a("Nombre de usuario no v\u00e1lido", "Invalid user name", "Ung\u00fcltiger Benutzername", "Nom d'utilisateur non valide", "Nome utente non valido", "\u7121\u52b9\u306a\u30e6\u30fc\u30b6\u30fc\u540d\u3067\u3059", "Nome de usu\u00e1rio inv\u00e1lido", "\u7528\u6237\u540d\u65e0\u6548");
            a("Instancia 2 borrada. Empezar\u00e1 con los ajustes por defecto.", "Instance 2 deleted. It will start with the default settings.", "Instanz 2 gel\u00f6scht. Sie startet mit den Standardeinstellungen.", "Instance 2 supprim\u00e9e. Elle d\u00e9marrera avec les r\u00e9glages par d\u00e9faut.", "Istanza 2 eliminata. Partir\u00e0 con le impostazioni predefinite.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u3092\u524a\u9664\u3057\u307e\u3057\u305f\u3002\u521d\u671f\u8a2d\u5b9a\u3067\u59cb\u307e\u308a\u307e\u3059\u3002", "Inst\u00e2ncia 2 apagada. Ela come\u00e7ar\u00e1 com as configura\u00e7\u00f5es padr\u00e3o.", "\u5b9e\u4f8b 2 \u5df2\u5220\u9664\u3002\u5b83\u5c06\u4f7f\u7528\u9ed8\u8ba4\u8bbe\u7f6e\u542f\u52a8\u3002");
            a("Usuario \"", "User \"", "Benutzer \u201e", "Utilisateur \u00ab ", "Utente \"", "\u30e6\u30fc\u30b6\u30fc\u300c", "Usu\u00e1rio \"", "\u7528\u6237\u201c");
            a("\" borrado.", "\" deleted.", "\u201c gel\u00f6scht.", " \u00bb supprim\u00e9.", "\" eliminato.", "\u300d\u3092\u524a\u9664\u3057\u307e\u3057\u305f\u3002", "\" apagado.", "\u201d\u5df2\u5220\u9664\u3002");
            a("No se pudo borrar todo. Revisa la carpeta users/", "Could not delete everything. Check the users/ folder", "Es konnte nicht alles gel\u00f6scht werden. Pr\u00fcfe den Ordner users/", "Impossible de tout supprimer. V\u00e9rifiez le dossier users/", "Impossibile eliminare tutto. Controlla la cartella users/", "\u3059\u3079\u3066\u3092\u524a\u9664\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u30d5\u30a9\u30eb\u30c0 users/ \u3092\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044", "N\u00e3o foi poss\u00edvel apagar tudo. Verifique a pasta users/", "\u65e0\u6cd5\u5168\u90e8\u5220\u9664\u3002\u8bf7\u68c0\u67e5\u6587\u4ef6\u5939 users/");
            a("Iniciar juego", "Start game", "Spiel starten", "Lancer le jeu", "Avvia gioco", "\u30b2\u30fc\u30e0\u3092\u958b\u59cb", "Iniciar jogo", "\u5f00\u59cb\u6e38\u620f");
            a("Exportar guardado (.sav / .dsv) de esta instancia", "Export save (.sav / .dsv) of this instance", "Spielstand (.sav / .dsv) dieser Instanz exportieren", "Exporter la sauvegarde (.sav / .dsv) de cette instance", "Esporta il salvataggio (.sav / .dsv) di questa istanza", "\u3053\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf(.sav / .dsv)\u3092\u66f8\u304d\u51fa\u3059", "Exportar salvamento (.sav / .dsv) desta inst\u00e2ncia", "\u5bfc\u51fa\u672c\u5b9e\u4f8b\u7684\u5b58\u6863 (.sav / .dsv)");
            a("Hay una partida de este juego en la instancia 1. \u00bfCu\u00e1l usar?", "Instance 1 has a save of this game. Which one to use?", "Instanz 1 hat einen Spielstand dieses Spiels. Welchen verwenden?", "L\u2019instance 1 a une sauvegarde de ce jeu. Laquelle utiliser ?", "L\u2019istanza 1 ha un salvataggio di questo gioco. Quale usare?", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306b\u3053\u306e\u30b2\u30fc\u30e0\u306e\u30bb\u30fc\u30d6\u304c\u3042\u308a\u307e\u3059\u3002\u3069\u308c\u3092\u4f7f\u3044\u307e\u3059\u304b\uff1f", "A inst\u00e2ncia 1 tem um save deste jogo. Qual usar?", "\u5b9e\u4f8b1\u4e2d\u6709\u6b64\u6e38\u620f\u7684\u5b58\u6863\u3002\u8981\u4f7f\u7528\u54ea\u4e2a\uff1f");
        a("Usar la de la instancia 1", "Use instance 1\u2019s", "Von Instanz 1 verwenden", "Utiliser celle de l\u2019instance 1", "Usa quello dell\u2019istanza 1", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306e\u3092\u4f7f\u3046", "Usar o da inst\u00e2ncia 1", "\u4f7f\u7528\u5b9e\u4f8b1\u7684\u5b58\u6863");
        a("Usar la actual", "Use current", "Aktuellen verwenden", "Utiliser l\u2019actuelle", "Usa quello attuale", "\u73fe\u5728\u306e\u3092\u4f7f\u3046", "Usar o atual", "\u4f7f\u7528\u5f53\u524d\u5b58\u6863");
        a("Volver a mi partida", "Back to my save", "Zur\u00fcck zu meinem Spielstand", "Revenir \u00e0 ma sauvegarde", "Torna al mio salvataggio", "\u81ea\u5206\u306e\u30bb\u30fc\u30d6\u306b\u623b\u3059", "Voltar ao meu save", "\u8fd4\u56de\u6211\u7684\u5b58\u6863");
        a("Se recuper\u00f3 la partida de la instancia 2", "Instance 2's save was restored", "Spielstand von Instanz 2 wiederhergestellt", "Sauvegarde de l\u2019instance 2 restaur\u00e9e", "Salvataggio dell\u2019istanza 2 ripristinato", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u30bb\u30fc\u30d6\u3092\u5fa9\u5143\u3057\u307e\u3057\u305f", "Save da inst\u00e2ncia 2 recuperado", "\u5df2\u6062\u590d\u5b9e\u4f8b2\u7684\u5b58\u6863");
        a("No se pudo recuperar tu partida: ", "Could not restore your save: ", "Spielstand konnte nicht wiederhergestellt werden: ", "Impossible de restaurer ta sauvegarde : ", "Impossibile ripristinare il salvataggio: ", "\u30bb\u30fc\u30d6\u3092\u5fa9\u5143\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f: ", "N\u00e3o foi poss\u00edvel recuperar seu save: ", "\u65e0\u6cd5\u6062\u590d\u4f60\u7684\u5b58\u6863\uff1a");
        a("Importar guardado (.sav / .dsv) para esta instancia", "Import save (.sav / .dsv) for this instance", "Spielstand (.sav / .dsv) f\u00fcr diese Instanz importieren", "Importer une sauvegarde (.sav / .dsv) pour cette instance", "Importa un salvataggio (.sav / .dsv) per questa istanza", "\u3053\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u7528\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf(.sav / .dsv)\u3092\u8aad\u307f\u8fbc\u3080", "Importar salvamento (.sav / .dsv) para esta inst\u00e2ncia", "\u4e3a\u672c\u5b9e\u4f8b\u5bfc\u5165\u5b58\u6863 (.sav / .dsv)");
            a("No se puede conectar a WFC", "Cannot connect to WFC", "Verbindung zu WFC nicht m\u00f6glich", "Impossible de se connecter \u00e0 WFC", "Impossibile connettersi a WFC", "WFC\u306b\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093", "N\u00e3o \u00e9 poss\u00edvel conectar ao WFC", "\u65e0\u6cd5\u8fde\u63a5\u5230 WFC");
            a("Tienes trucos activados y el juego online no los permite.\n\nDesactiva todos los trucos (Men\u00fa de juego \u2192 Base de datos de trucos y Trucos personalizados) y vuelve a intentar la conexi\u00f3n desde el juego.", "You have cheats enabled and online play does not allow them.\n\nTurn off all cheats (Game menu \u2192 Cheat database and Custom cheats) and try connecting again from the game.", "Du hast Cheats aktiviert und das Online-Spiel erlaubt sie nicht.\n\nSchalte alle Cheats aus (Spielmen\u00fc \u2192 Cheat-Datenbank und Eigene Cheats) und versuche die Verbindung erneut im Spiel.", "Vous avez des triches activ\u00e9es et le jeu en ligne ne les autorise pas.\n\nD\u00e9sactivez toutes les triches (Menu du jeu \u2192 Base de donn\u00e9es de triches et Triches personnalis\u00e9es) et r\u00e9essayez la connexion depuis le jeu.", "Hai dei trucchi attivi e il gioco online non li consente.\n\nDisattiva tutti i trucchi (Menu di gioco \u2192 Database trucchi e Trucchi personalizzati) e riprova la connessione dal gioco.", "\u30c1\u30fc\u30c8\u304c\u6709\u52b9\u306b\u306a\u3063\u3066\u3044\u307e\u3059\u304c\u3001\u30aa\u30f3\u30e9\u30a4\u30f3\u30d7\u30ec\u30a4\u3067\u306f\u4f7f\u3048\u307e\u305b\u3093\u3002\n\n\u3059\u3079\u3066\u306e\u30c1\u30fc\u30c8\u3092\u30aa\u30d5\u306b\u3057\u3066(\u30b2\u30fc\u30e0\u30e1\u30cb\u30e5\u30fc \u2192 \u30c1\u30fc\u30c8\u30c7\u30fc\u30bf\u30d9\u30fc\u30b9 \u3068 \u30ab\u30b9\u30bf\u30e0\u30c1\u30fc\u30c8)\u3001\u30b2\u30fc\u30e0\u304b\u3089\u3082\u3046\u4e00\u5ea6\u63a5\u7d9a\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Voc\u00ea tem truques ativados e o jogo online n\u00e3o os permite.\n\nDesative todos os truques (Menu do jogo \u2192 Banco de dados de truques e Truques personalizados) e tente a conex\u00e3o novamente pelo jogo.", "\u4f60\u5f00\u542f\u4e86\u91d1\u624b\u6307\uff0c\u800c\u5728\u7ebf\u6e38\u620f\u4e0d\u5141\u8bb8\u4f7f\u7528\u3002\n\n\u8bf7\u5173\u95ed\u6240\u6709\u91d1\u624b\u6307\uff08\u6e38\u620f\u83dc\u5355 \u2192 \u91d1\u624b\u6307\u6570\u636e\u5e93 \u548c \u81ea\u5b9a\u4e49\u91d1\u624b\u6307\uff09\uff0c\u7136\u540e\u518d\u4ece\u6e38\u620f\u4e2d\u91cd\u8bd5\u8fde\u63a5\u3002");
            a("Conexi\u00f3n WFC detectada: trucos, estados guardados y avance r\u00e1pido desactivados", "WFC connection detected: cheats, save states and fast-forward turned off", "WFC-Verbindung erkannt: Cheats, Savestates und Vorspulen ausgeschaltet", "Connexion WFC d\u00e9tect\u00e9e : triches, sauvegardes d'\u00e9tat et avance rapide d\u00e9sactiv\u00e9es", "Connessione WFC rilevata: trucchi, salvataggi di stato e avanzamento rapido disattivati", "WFC\u63a5\u7d9a\u3092\u691c\u51fa:\u30c1\u30fc\u30c8\u3001\u30b9\u30c6\u30fc\u30c8\u30bb\u30fc\u30d6\u3001\u65e9\u9001\u308a\u3092\u7121\u52b9\u306b\u3057\u307e\u3057\u305f", "Conex\u00e3o WFC detectada: truques, estados salvos e avan\u00e7o r\u00e1pido desativados", "\u68c0\u6d4b\u5230 WFC \u8fde\u63a5\uff1a\u91d1\u624b\u6307\u3001\u5373\u65f6\u5b58\u6863\u548c\u5feb\u8fdb\u5df2\u5173\u95ed");
            a("Avance r\u00e1pido desactivado: el juego est\u00e1 conectado a WFC y no se permiten trampas online.", "Fast-forward turned off: the game is connected to WFC and cheating is not allowed online.", "Vorspulen ausgeschaltet: Das Spiel ist mit WFC verbunden und Schummeln ist online nicht erlaubt.", "Avance rapide d\u00e9sactiv\u00e9e : le jeu est connect\u00e9 \u00e0 WFC et la triche n'est pas autoris\u00e9e en ligne.", "Avanzamento rapido disattivato: il gioco \u00e8 connesso a WFC e imbrogliare online non \u00e8 consentito.", "\u65e9\u9001\u308a\u3092\u7121\u52b9\u306b\u3057\u307e\u3057\u305f:\u30b2\u30fc\u30e0\u306fWFC\u306b\u63a5\u7d9a\u3055\u308c\u3066\u304a\u308a\u3001\u30aa\u30f3\u30e9\u30a4\u30f3\u3067\u306e\u4e0d\u6b63\u306f\u8a31\u53ef\u3055\u308c\u3066\u3044\u307e\u305b\u3093\u3002", "Avan\u00e7o r\u00e1pido desativado: o jogo est\u00e1 conectado ao WFC e trapa\u00e7as online n\u00e3o s\u00e3o permitidas.", "\u5feb\u8fdb\u5df2\u5173\u95ed\uff1a\u6e38\u620f\u5df2\u8fde\u63a5\u5230 WFC\uff0c\u5728\u7ebf\u6e38\u620f\u4e0d\u5141\u8bb8\u4f5c\u5f0a\u3002");
            a("Funci\u00f3n no disponible por el momento: con las 2 instancias abiertas o una sala Wi-Fi activa, el avance r\u00e1pido desincronizar\u00eda el juego.", "Feature not available for now: with both instances open or a Wi-Fi room active, fast-forward would desync the game.", "Funktion derzeit nicht verf\u00fcgbar: Bei zwei ge\u00f6ffneten Instanzen oder einem aktiven WLAN-Raum w\u00fcrde das Vorspulen das Spiel desynchronisieren.", "Fonction indisponible pour le moment : avec les 2 instances ouvertes ou une salle Wi-Fi active, l'avance rapide d\u00e9synchroniserait le jeu.", "Funzione al momento non disponibile: con le 2 istanze aperte o una stanza Wi-Fi attiva, l'avanzamento rapido desincronizzerebbe il gioco.", "\u73fe\u5728\u3053\u306e\u6a5f\u80fd\u306f\u5229\u7528\u3067\u304d\u307e\u305b\u3093:2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u958b\u3044\u3066\u3044\u308b\u304b\u3001Wi-Fi\u30eb\u30fc\u30e0\u304c\u6709\u52b9\u306a\u9593\u306f\u3001\u65e9\u9001\u308a\u3059\u308b\u3068\u30b2\u30fc\u30e0\u306e\u540c\u671f\u304c\u305a\u308c\u307e\u3059\u3002", "Fun\u00e7\u00e3o indispon\u00edvel no momento: com as 2 inst\u00e2ncias abertas ou uma sala Wi-Fi ativa, o avan\u00e7o r\u00e1pido dessincronizaria o jogo.", "\u8be5\u529f\u80fd\u6682\u65f6\u4e0d\u53ef\u7528\uff1a\u5728\u4e24\u4e2a\u5b9e\u4f8b\u90fd\u5df2\u6253\u5f00\u6216\u6709 Wi-Fi \u623f\u95f4\u5904\u4e8e\u6d3b\u52a8\u72b6\u6001\u65f6\uff0c\u5feb\u8fdb\u4f1a\u5bfc\u81f4\u6e38\u620f\u4e0d\u540c\u6b65\u3002");
            a("Jugaste en l\u00ednea: el juego empieza desde el inicio", "You played online: the game starts from the beginning", "Du hast online gespielt: Das Spiel startet von vorn", "Vous avez jou\u00e9 en ligne : le jeu d\u00e9marre depuis le d\u00e9but", "Hai giocato online: il gioco riparte dall'inizio", "\u30aa\u30f3\u30e9\u30a4\u30f3\u3067\u30d7\u30ec\u30a4\u3057\u305f\u305f\u3081\u3001\u30b2\u30fc\u30e0\u306f\u6700\u521d\u304b\u3089\u59cb\u307e\u308a\u307e\u3059", "Voc\u00ea jogou online: o jogo come\u00e7a do in\u00edcio", "\u4f60\u73a9\u8fc7\u5728\u7ebf\u6a21\u5f0f\uff1a\u6e38\u620f\u5c06\u4ece\u5934\u5f00\u59cb");
            a("Los estados guardados est\u00e1n desactivados mientras el juego usa WFC online", "Save states are turned off while the game uses online WFC", "Savestates sind ausgeschaltet, solange das Spiel Online-WFC nutzt", "Les sauvegardes d'\u00e9tat sont d\u00e9sactiv\u00e9es tant que le jeu utilise WFC en ligne", "I salvataggi di stato sono disattivati mentre il gioco usa WFC online", "\u30b2\u30fc\u30e0\u304c\u30aa\u30f3\u30e9\u30a4\u30f3WFC\u3092\u4f7f\u7528\u3057\u3066\u3044\u308b\u9593\u306f\u3001\u30b9\u30c6\u30fc\u30c8\u30bb\u30fc\u30d6\u306f\u7121\u52b9\u3067\u3059", "Os estados salvos ficam desativados enquanto o jogo usa o WFC online", "\u6e38\u620f\u4f7f\u7528\u5728\u7ebf WFC \u671f\u95f4\uff0c\u5373\u65f6\u5b58\u6863\u5df2\u5173\u95ed");
            a("Los estados guardados est\u00e1n desactivados en multijugador Wi-Fi", "Save states are turned off in Wi-Fi multiplayer", "Savestates sind im WLAN-Mehrspielermodus ausgeschaltet", "Les sauvegardes d'\u00e9tat sont d\u00e9sactiv\u00e9es en multijoueur Wi-Fi", "I salvataggi di stato sono disattivati nel multigiocatore Wi-Fi", "Wi-Fi\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u4e2d\u306f\u3001\u30b9\u30c6\u30fc\u30c8\u30bb\u30fc\u30d6\u306f\u7121\u52b9\u3067\u3059", "Os estados salvos ficam desativados no multijogador Wi-Fi", "Wi-Fi \u591a\u4eba\u8054\u673a\u65f6\uff0c\u5373\u65f6\u5b58\u6863\u5df2\u5173\u95ed");
            a("Los trucos est\u00e1n desactivados mientras el juego usa WFC online", "Cheats are turned off while the game uses online WFC", "Cheats sind ausgeschaltet, solange das Spiel Online-WFC nutzt", "Les triches sont d\u00e9sactiv\u00e9es tant que le jeu utilise WFC en ligne", "I trucchi sono disattivati mentre il gioco usa WFC online", "\u30b2\u30fc\u30e0\u304c\u30aa\u30f3\u30e9\u30a4\u30f3WFC\u3092\u4f7f\u7528\u3057\u3066\u3044\u308b\u9593\u306f\u3001\u30c1\u30fc\u30c8\u306f\u7121\u52b9\u3067\u3059", "Os truques ficam desativados enquanto o jogo usa o WFC online", "\u6e38\u620f\u4f7f\u7528\u5728\u7ebf WFC \u671f\u95f4\uff0c\u91d1\u624b\u6307\u5df2\u5173\u95ed");
            a("Los trucos est\u00e1n desactivados en esta sala (el anfitri\u00f3n puede permitirlos desde Multijugador)", "Cheats are turned off in this room (the host can allow them from Multiplayer)", "Cheats sind in diesem Raum ausgeschaltet (der Host kann sie unter Mehrspieler erlauben)", "Les triches sont d\u00e9sactiv\u00e9es dans cette salle (l'h\u00f4te peut les autoriser depuis Multijoueur)", "I trucchi sono disattivati in questa stanza (l'host pu\u00f2 consentirli da Multigiocatore)", "\u3053\u306e\u30eb\u30fc\u30e0\u3067\u306f\u30c1\u30fc\u30c8\u306f\u7121\u52b9\u3067\u3059(\u30db\u30b9\u30c8\u304c\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u753b\u9762\u304b\u3089\u8a31\u53ef\u3067\u304d\u307e\u3059)", "Os truques est\u00e3o desativados nesta sala (o anfitri\u00e3o pode permiti-los em Multijogador)", "\u6b64\u623f\u95f4\u5df2\u5173\u95ed\u91d1\u624b\u6307\uff08\u623f\u4e3b\u53ef\u4ee5\u5728\u201c\u591a\u4eba\u8054\u673a\u201d\u4e2d\u5141\u8bb8\u4f7f\u7528\uff09");
            a("Continuar un archivo de guardado est\u00e1 desactivado mientras el juego usa WFC online", "Continuing from a save file is turned off while the game uses online WFC", "Das Fortsetzen aus einer Speicherdatei ist ausgeschaltet, solange das Spiel Online-WFC nutzt", "Reprendre depuis un fichier de sauvegarde est d\u00e9sactiv\u00e9 tant que le jeu utilise WFC en ligne", "Continuare da un file di salvataggio \u00e8 disattivato mentre il gioco usa WFC online", "\u30b2\u30fc\u30e0\u304c\u30aa\u30f3\u30e9\u30a4\u30f3WFC\u3092\u4f7f\u7528\u3057\u3066\u3044\u308b\u9593\u306f\u3001\u30bb\u30fc\u30d6\u30d5\u30a1\u30a4\u30eb\u304b\u3089\u306e\u7d9a\u884c\u306f\u7121\u52b9\u3067\u3059", "Continuar um arquivo de salvamento fica desativado enquanto o jogo usa o WFC online", "\u6e38\u620f\u4f7f\u7528\u5728\u7ebf WFC \u671f\u95f4\uff0c\u201c\u7ee7\u7eed\u5b58\u6863\u6587\u4ef6\u201d\u5df2\u5173\u95ed");
            a("Continuar un archivo de guardado est\u00e1 desactivado en multijugador Wi-Fi", "Continuing from a save file is turned off in Wi-Fi multiplayer", "Das Fortsetzen aus einer Speicherdatei ist im WLAN-Mehrspielermodus ausgeschaltet", "Reprendre depuis un fichier de sauvegarde est d\u00e9sactiv\u00e9 en multijoueur Wi-Fi", "Continuare da un file di salvataggio \u00e8 disattivato nel multigiocatore Wi-Fi", "Wi-Fi\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u4e2d\u306f\u3001\u30bb\u30fc\u30d6\u30d5\u30a1\u30a4\u30eb\u304b\u3089\u306e\u7d9a\u884c\u306f\u7121\u52b9\u3067\u3059", "Continuar um arquivo de salvamento fica desativado no multijogador Wi-Fi", "Wi-Fi \u591a\u4eba\u8054\u673a\u65f6\uff0c\u201c\u7ee7\u7eed\u5b58\u6863\u6587\u4ef6\u201d\u5df2\u5173\u95ed");
            a("No disponible", "Not available", "Nicht verf\u00fcgbar", "Indisponible", "Non disponibile", "\u5229\u7528\u3067\u304d\u307e\u305b\u3093", "Indispon\u00edvel", "\u4e0d\u53ef\u7528");
            a("Actualmente est\u00e1s conectado al servicio online WFC.", "You are currently connected to the WFC online service.", "Du bist derzeit mit dem WFC-Onlinedienst verbunden.", "Vous \u00eates actuellement connect\u00e9 au service en ligne WFC.", "Al momento sei connesso al servizio online WFC.", "\u73fe\u5728\u3001WFC\u30aa\u30f3\u30e9\u30a4\u30f3\u30b5\u30fc\u30d3\u30b9\u306b\u63a5\u7d9a\u3057\u3066\u3044\u307e\u3059\u3002", "No momento voc\u00ea est\u00e1 conectado ao servi\u00e7o online WFC.", "\u4f60\u5f53\u524d\u5df2\u8fde\u63a5\u5230 WFC \u5728\u7ebf\u670d\u52a1\u3002");
            a("Actualmente est\u00e1s en una sala multijugador local.", "You are currently in a local multiplayer room.", "Du befindest dich derzeit in einem lokalen Mehrspieler-Raum.", "Vous \u00eates actuellement dans une salle multijoueur locale.", "Al momento sei in una stanza multigiocatore locale.", "\u73fe\u5728\u3001\u30ed\u30fc\u30ab\u30eb\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u306e\u30eb\u30fc\u30e0\u306b\u3044\u307e\u3059\u3002", "No momento voc\u00ea est\u00e1 em uma sala multijogador local.", "\u4f60\u5f53\u524d\u5904\u4e8e\u672c\u5730\u591a\u4eba\u8054\u673a\u623f\u95f4\u4e2d\u3002");
            a("Realmente cambiar de juego?", "Really switch games?", "Wirklich das Spiel wechseln?", "Vraiment changer de jeu ?", "Cambiare davvero gioco?", "\u672c\u5f53\u306b\u30b2\u30fc\u30e0\u3092\u5207\u308a\u66ff\u3048\u307e\u3059\u304b?", "Realmente trocar de jogo?", "\u786e\u5b9a\u8981\u5207\u6362\u6e38\u620f\u5417\uff1f");
            a("\n\nSi cambias de juego, se cerrar\u00e1 la conexi\u00f3n dentro del juego actual.\n\n\u00bfRealmente cambiar de juego?", "\n\nIf you switch games, the connection inside the current game will be closed.\n\nReally switch games?", "\n\nWenn du das Spiel wechselst, wird die Verbindung im aktuellen Spiel getrennt.\n\nWirklich das Spiel wechseln?", "\n\nSi vous changez de jeu, la connexion dans le jeu actuel sera ferm\u00e9e.\n\nVraiment changer de jeu ?", "\n\nSe cambi gioco, la connessione all'interno del gioco attuale verr\u00e0 chiusa.\n\nCambiare davvero gioco?", "\n\n\u30b2\u30fc\u30e0\u3092\u5207\u308a\u66ff\u3048\u308b\u3068\u3001\u73fe\u5728\u306e\u30b2\u30fc\u30e0\u5185\u306e\u63a5\u7d9a\u304c\u5207\u65ad\u3055\u308c\u307e\u3059\u3002\n\n\u672c\u5f53\u306b\u30b2\u30fc\u30e0\u3092\u5207\u308a\u66ff\u3048\u307e\u3059\u304b?", "\n\nSe voc\u00ea trocar de jogo, a conex\u00e3o dentro do jogo atual ser\u00e1 encerrada.\n\nRealmente trocar de jogo?", "\n\n\u5982\u679c\u5207\u6362\u6e38\u620f\uff0c\u5f53\u524d\u6e38\u620f\u5185\u7684\u8fde\u63a5\u5c06\u88ab\u65ad\u5f00\u3002\n\n\u786e\u5b9a\u8981\u5207\u6362\u6e38\u620f\u5417\uff1f");
            a("No volver a mostrar", "Don't show again", "Nicht mehr anzeigen", "Ne plus afficher", "Non mostrare pi\u00f9", "\u4eca\u5f8c\u306f\u8868\u793a\u3057\u306a\u3044", "N\u00e3o mostrar novamente", "\u4e0d\u518d\u663e\u793a");
            a("Cambiar de juego", "Switch game", "Spiel wechseln", "Changer de jeu", "Cambia gioco", "\u30b2\u30fc\u30e0\u3092\u5207\u308a\u66ff\u3048\u308b", "Trocar de jogo", "\u5207\u6362\u6e38\u620f");
            a("Funci\u00f3n no disponible por el momento: con las 2 instancias abiertas o una sala Wi-Fi activa, \"Continuar\" reiniciar\u00eda el emulador y se desincronizar\u00edan.", "Feature not available for now: with both instances open or a Wi-Fi room active, \"Continue\" would restart the emulator and they would desync.", "Funktion derzeit nicht verf\u00fcgbar: Bei zwei ge\u00f6ffneten Instanzen oder einem aktiven WLAN-Raum w\u00fcrde \u201eFortsetzen\u201c den Emulator neu starten und sie w\u00fcrden desynchronisieren.", "Fonction indisponible pour le moment : avec les 2 instances ouvertes ou une salle Wi-Fi active, \u00ab Continuer \u00bb red\u00e9marrerait l'\u00e9mulateur et elles se d\u00e9synchroniseraient.", "Funzione al momento non disponibile: con le 2 istanze aperte o una stanza Wi-Fi attiva, \"Continua\" riavvierebbe l'emulatore e si desincronizzerebbero.", "\u73fe\u5728\u3053\u306e\u6a5f\u80fd\u306f\u5229\u7528\u3067\u304d\u307e\u305b\u3093:2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u958b\u3044\u3066\u3044\u308b\u304b\u3001Wi-Fi\u30eb\u30fc\u30e0\u304c\u6709\u52b9\u306a\u9593\u306f\u3001\u300c\u7d9a\u3051\u308b\u300d\u3092\u62bc\u3059\u3068\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u304c\u518d\u8d77\u52d5\u3057\u3001\u540c\u671f\u304c\u305a\u308c\u307e\u3059\u3002", "Fun\u00e7\u00e3o indispon\u00edvel no momento: com as 2 inst\u00e2ncias abertas ou uma sala Wi-Fi ativa, \"Continuar\" reiniciaria o emulador e eles perderiam a sincronia.", "\u8be5\u529f\u80fd\u6682\u65f6\u4e0d\u53ef\u7528\uff1a\u5728\u4e24\u4e2a\u5b9e\u4f8b\u90fd\u5df2\u6253\u5f00\u6216\u6709 Wi-Fi \u623f\u95f4\u5904\u4e8e\u6d3b\u52a8\u72b6\u6001\u65f6\uff0c\u201c\u7ee7\u7eed\u201d\u4f1a\u91cd\u542f\u6a21\u62df\u5668\u5e76\u5bfc\u81f4\u4e0d\u540c\u6b65\u3002");
            a("Sonido activado", "Sound on", "Ton an", "Son activ\u00e9", "Audio attivato", "\u30b5\u30a6\u30f3\u30c9\u30aa\u30f3", "Som ativado", "\u58f0\u97f3\u5df2\u5f00\u542f");
            a("Importar guardado", "Import save", "Spielstand importieren", "Importer la sauvegarde", "Importa salvataggio", "\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u8aad\u307f\u8fbc\u3080", "Importar salvamento", "\u5bfc\u5165\u5b58\u6863");
            a("El guardado de la instancia 2 es independiente del de la instancia 1, para que no se pisen.", "The save of instance 2 is independent from the one of instance 1, so they do not overwrite each other.", "Der Spielstand der Instanz 2 ist unabh\u00e4ngig von dem der Instanz 1, damit sie sich nicht \u00fcberschreiben.", "La sauvegarde de l'instance 2 est ind\u00e9pendante de celle de l'instance 1, pour qu'elles ne s'\u00e9crasent pas.", "Il salvataggio dell'istanza 2 \u00e8 indipendente da quello dell'istanza 1, cos\u00ec non si sovrascrivono.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u306f\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u3068\u306f\u72ec\u7acb\u3057\u3066\u3044\u308b\u305f\u3081\u3001\u4e0a\u66f8\u304d\u3057\u5408\u3046\u3053\u3068\u306f\u3042\u308a\u307e\u305b\u3093\u3002", "O salvamento da inst\u00e2ncia 2 \u00e9 independente do da inst\u00e2ncia 1, para que um n\u00e3o sobrescreva o outro.", "\u5b9e\u4f8b 2 \u7684\u5b58\u6863\u4e0e\u5b9e\u4f8b 1 \u76f8\u4e92\u72ec\u7acb\uff0c\u4ee5\u514d\u4e92\u76f8\u8986\u76d6\u3002");
            a("Usar guardado de la instancia 1", "Use the save of instance 1", "Spielstand der Instanz 1 verwenden", "Utiliser la sauvegarde de l'instance 1", "Usa il salvataggio dell'istanza 1", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u4f7f\u3046", "Usar o salvamento da inst\u00e2ncia 1", "\u4f7f\u7528\u5b9e\u4f8b 1 \u7684\u5b58\u6863");
            a("Recuperar guardado anterior", "Restore previous save", "Vorherigen Spielstand wiederherstellen", "Restaurer la sauvegarde pr\u00e9c\u00e9dente", "Ripristina salvataggio precedente", "\u4ee5\u524d\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u5fa9\u5143", "Restaurar salvamento anterior", "\u6062\u590d\u4e4b\u524d\u7684\u5b58\u6863");
            a("Importar otro guardado", "Import another save", "Anderen Spielstand importieren", "Importer une autre sauvegarde", "Importa un altro salvataggio", "\u5225\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u8aad\u307f\u8fbc\u3080", "Importar outro salvamento", "\u5bfc\u5165\u5176\u4ed6\u5b58\u6863");
            a("No se pudo saber qu\u00e9 juego est\u00e1 seleccionado", "Could not tell which game is selected", "Es konnte nicht ermittelt werden, welches Spiel ausgew\u00e4hlt ist", "Impossible de savoir quel jeu est s\u00e9lectionn\u00e9", "Impossibile sapere quale gioco \u00e8 selezionato", "\u9078\u629e\u4e2d\u306e\u30b2\u30fc\u30e0\u3092\u7279\u5b9a\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel saber qual jogo est\u00e1 selecionado", "\u65e0\u6cd5\u786e\u5b9a\u5f53\u524d\u9009\u62e9\u7684\u662f\u54ea\u4e2a\u6e38\u620f");
            a("sin acceso a los guardados", "no access to the saves", "kein Zugriff auf die Spielst\u00e4nde", "aucun acc\u00e8s aux sauvegardes", "nessun accesso ai salvataggi", "\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u306b\u30a2\u30af\u30bb\u30b9\u3067\u304d\u307e\u305b\u3093", "sem acesso aos salvamentos", "\u65e0\u6cd5\u8bbf\u95ee\u5b58\u6863");
            a("La instancia 1 no tiene guardado de este juego", "Instance 1 has no save for this game", "Instanz 1 hat keinen Spielstand f\u00fcr dieses Spiel", "L'instance 1 n'a pas de sauvegarde pour ce jeu", "L'istanza 1 non ha un salvataggio di questo gioco", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306b\u306f\u3053\u306e\u30b2\u30fc\u30e0\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u304c\u3042\u308a\u307e\u305b\u3093", "A inst\u00e2ncia 1 n\u00e3o tem salvamento deste jogo", "\u5b9e\u4f8b 1 \u6ca1\u6709\u8fd9\u4e2a\u6e38\u620f\u7684\u5b58\u6863");
            a("Guardado de la instancia 1 copiado a la instancia 2 (", "Save of instance 1 copied to instance 2 (", "Spielstand der Instanz 1 in Instanz 2 kopiert (", "Sauvegarde de l'instance 1 copi\u00e9e dans l'instance 2 (", "Salvataggio dell'istanza 1 copiato nell'istanza 2 (", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306e\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u306b\u30b3\u30d4\u30fc\u3057\u307e\u3057\u305f(", "Salvamento da inst\u00e2ncia 1 copiado para a inst\u00e2ncia 2 (", "\u5b9e\u4f8b 1 \u7684\u5b58\u6863\u5df2\u590d\u5236\u5230\u5b9e\u4f8b 2 (");
        }

        private static void load5() {
            a("No se pudo copiar el guardado: ", "Could not copy the save: ", "Der Spielstand konnte nicht kopiert werden: ", "Impossible de copier la sauvegarde : ", "Impossibile copiare il salvataggio: ", "\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u30b3\u30d4\u30fc\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f:", "N\u00e3o foi poss\u00edvel copiar o salvamento: ", "\u65e0\u6cd5\u590d\u5236\u5b58\u6863\uff1a");
            a("Cerrar instancia", "Close instance", "Instanz schlie\u00dfen", "Fermer l'instance", "Chiudi istanza", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u9589\u3058\u308b", "Fechar inst\u00e2ncia", "\u5173\u95ed\u5b9e\u4f8b");
            a("Se cierra solo esta instancia (la 2). La instancia 1 sigue abierta y vuelve a su estado normal.", "Only this instance (2) is closed. Instance 1 stays open and returns to its normal state.", "Nur diese Instanz (2) wird geschlossen. Instanz 1 bleibt ge\u00f6ffnet und kehrt in den Normalzustand zur\u00fcck.", "Seule cette instance (la 2) est ferm\u00e9e. L'instance 1 reste ouverte et revient \u00e0 son \u00e9tat normal.", "Viene chiusa solo questa istanza (la 2). L'istanza 1 resta aperta e torna al suo stato normale.", "\u3053\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9(2)\u3060\u3051\u3092\u9589\u3058\u307e\u3059\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306f\u958b\u3044\u305f\u307e\u307e\u3067\u3001\u901a\u5e38\u306e\u72b6\u614b\u306b\u623b\u308a\u307e\u3059\u3002", "Somente esta inst\u00e2ncia (a 2) ser\u00e1 fechada. A inst\u00e2ncia 1 continua aberta e volta ao estado normal.", "\u53ea\u4f1a\u5173\u95ed\u8fd9\u4e2a\u5b9e\u4f8b\uff08\u5b9e\u4f8b 2\uff09\u3002\u5b9e\u4f8b 1 \u7ee7\u7eed\u4fdd\u6301\u6253\u5f00\uff0c\u5e76\u6062\u590d\u6b63\u5e38\u72b6\u6001\u3002");
            a("2DA INSTANCIA", "2ND INSTANCE", "2. INSTANZ", "2E INSTANCE", "2\u00aa ISTANZA", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9", "2\u00aa INST\u00c2NCIA", "\u7b2c\u4e8c\u5b9e\u4f8b");
            a("Instancia 2 cerrada. Multijugador vuelve a la normalidad.", "Instance 2 closed. Multiplayer goes back to normal.", "Instanz 2 geschlossen. Der Mehrspielermodus kehrt zum Normalzustand zur\u00fcck.", "Instance 2 ferm\u00e9e. Le multijoueur revient \u00e0 la normale.", "Istanza 2 chiusa. Il multigiocatore torna alla normalit\u00e0.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u3092\u9589\u3058\u307e\u3057\u305f\u3002\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u306f\u901a\u5e38\u306e\u72b6\u614b\u306b\u623b\u308a\u307e\u3059\u3002", "Inst\u00e2ncia 2 fechada. O multijogador volta ao normal.", "\u5b9e\u4f8b 2 \u5df2\u5173\u95ed\u3002\u591a\u4eba\u8054\u673a\u6062\u590d\u6b63\u5e38\u3002");
            a("Las 2 instancias ya est\u00e1n abiertas", "Both instances are already open", "Beide Instanzen sind bereits ge\u00f6ffnet", "Les 2 instances sont d\u00e9j\u00e0 ouvertes", "Le 2 istanze sono gi\u00e0 aperte", "2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u306f\u3059\u3067\u306b\u958b\u3044\u3066\u3044\u307e\u3059", "As 2 inst\u00e2ncias j\u00e1 est\u00e3o abertas", "\u4e24\u4e2a\u5b9e\u4f8b\u90fd\u5df2\u6253\u5f00");
            a("2da instancia", "2nd instance", "2. Instanz", "2e instance", "2\u00aa istanza", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9", "2\u00aa inst\u00e2ncia", "\u7b2c\u4e8c\u5b9e\u4f8b");
            a("Abre una segunda copia del emulador, independiente de esta, y la conecta sola con esta para cargar otro juego en el mismo tel\u00e9fono y usar la conexi\u00f3n local entre los dos (por ejemplo intercambios de Pok\u00e9mon, como en melonDS).\n\nM\u00e1ximo 2 instancias. Se crea la sala aqu\u00ed y la instancia 2 se une sola. Solo elige un juego en cada instancia y entra a su modo inal\u00e1mbrico.\n\nPon las dos en pantalla dividida para que ninguna se pause. Usa juegos o guardados distintos en cada instancia (si es el mismo juego, copia la ROM con otro nombre). Funciona con o sin Wi-Fi y con o sin datos m\u00f3viles.", "Opens a second copy of the emulator, independent from this one, and connects it automatically to this one so you can load another game on the same phone and use the local connection between the two (for example Pok\u00e9mon trades, as in melonDS).\n\nMaximum 2 instances. The room is created here and instance 2 joins by itself. Just choose a game in each instance and enter its wireless mode.\n\nPut both in split screen so neither pauses. Use different games or saves in each instance (if it is the same game, copy the ROM with another name). It works with or without Wi-Fi and with or without mobile data.", "\u00d6ffnet eine zweite, unabh\u00e4ngige Kopie des Emulators und verbindet sie automatisch mit dieser, damit du ein anderes Spiel auf demselben Telefon laden und die lokale Verbindung zwischen beiden nutzen kannst (zum Beispiel Pok\u00e9mon-Tauschen, wie in melonDS).\n\nMaximal 2 Instanzen. Der Raum wird hier erstellt und Instanz 2 tritt von selbst bei. W\u00e4hle einfach in jeder Instanz ein Spiel und starte dessen Drahtlosmodus.\n\nNutze beide im Splitscreen, damit keine pausiert. Verwende in jeder Instanz verschiedene Spiele oder Spielst\u00e4nde (bei demselben Spiel kopiere die ROM unter einem anderen Namen). Funktioniert mit oder ohne WLAN und mit oder ohne mobile Daten.", "Ouvre une seconde copie de l'\u00e9mulateur, ind\u00e9pendante de celle-ci, et la connecte automatiquement \u00e0 celle-ci pour charger un autre jeu sur le m\u00eame t\u00e9l\u00e9phone et utiliser la connexion locale entre les deux (par exemple des \u00e9changes Pok\u00e9mon, comme dans melonDS).\n\nMaximum 2 instances. La salle est cr\u00e9\u00e9e ici et l'instance 2 la rejoint toute seule. Choisissez simplement un jeu dans chaque instance et entrez dans son mode sans fil.\n\nMettez les deux en \u00e9cran partag\u00e9 pour qu'aucune ne se mette en pause. Utilisez des jeux ou des sauvegardes diff\u00e9rents dans chaque instance (s'il s'agit du m\u00eame jeu, copiez la ROM sous un autre nom). Fonctionne avec ou sans Wi-Fi et avec ou sans donn\u00e9es mobiles.", "Apre una seconda copia dell'emulatore, indipendente da questa, e la collega automaticamente a questa per caricare un altro gioco sullo stesso telefono e usare la connessione locale tra i due (per esempio gli scambi Pok\u00e9mon, come in melonDS).\n\nMassimo 2 istanze. La stanza viene creata qui e l'istanza 2 si unisce da sola. Scegli solo un gioco in ogni istanza ed entra nella sua modalit\u00e0 wireless.\n\nMetti le due in schermo diviso cos\u00ec nessuna va in pausa. Usa giochi o salvataggi diversi in ogni istanza (se \u00e8 lo stesso gioco, copia la ROM con un altro nome). Funziona con o senza Wi-Fi e con o senza dati mobili.", "\u3053\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3068\u306f\u72ec\u7acb\u3057\u305f2\u3064\u76ee\u306e\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u958b\u304d\u3001\u81ea\u52d5\u7684\u306b\u3053\u3061\u3089\u3068\u63a5\u7d9a\u3057\u307e\u3059\u3002\u540c\u3058\u30b9\u30de\u30db\u3067\u5225\u306e\u30b2\u30fc\u30e0\u3092\u8d77\u52d5\u3057\u30012\u3064\u306e\u9593\u306e\u30ed\u30fc\u30ab\u30eb\u63a5\u7d9a\u3092\u4f7f\u3048\u307e\u3059(\u4f8b:melonDS\u306e\u3088\u3046\u306a\u30dd\u30b1\u30e2\u30f3\u306e\u4ea4\u63db)\u3002\n\n\u6700\u59272\u3064\u307e\u3067\u3002\u30eb\u30fc\u30e0\u306f\u3053\u3061\u3089\u3067\u4f5c\u6210\u3055\u308c\u3001\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u304c\u81ea\u52d5\u3067\u53c2\u52a0\u3057\u307e\u3059\u3002\u305d\u308c\u305e\u308c\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3067\u30b2\u30fc\u30e0\u3092\u9078\u3073\u3001\u30ef\u30a4\u30e4\u30ec\u30b9\u30e2\u30fc\u30c9\u306b\u5165\u308b\u3060\u3051\u3067\u3059\u3002\n\n\u3069\u3061\u3089\u3082\u4e00\u6642\u505c\u6b62\u3057\u306a\u3044\u3088\u3046\u30012\u3064\u3092\u5206\u5272\u753b\u9762\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3054\u3068\u306b\u5225\u306e\u30b2\u30fc\u30e0\u307e\u305f\u306f\u30bb\u30fc\u30d6\u30c7\u30fc\u30bf\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044(\u540c\u3058\u30b2\u30fc\u30e0\u306e\u5834\u5408\u306f\u3001ROM\u3092\u5225\u306e\u540d\u524d\u3067\u30b3\u30d4\u30fc\u3057\u307e\u3059)\u3002Wi-Fi\u306e\u6709\u7121\u3084\u30e2\u30d0\u30a4\u30eb\u30c7\u30fc\u30bf\u306e\u6709\u7121\u306b\u304b\u304b\u308f\u3089\u305a\u52d5\u4f5c\u3057\u307e\u3059\u3002", "Abre uma segunda c\u00f3pia do emulador, independente desta, e a conecta sozinha com esta para carregar outro jogo no mesmo celular e usar a conex\u00e3o local entre os dois (por exemplo, trocas de Pok\u00e9mon, como no melonDS).\n\nM\u00e1ximo de 2 inst\u00e2ncias. A sala \u00e9 criada aqui e a inst\u00e2ncia 2 entra sozinha. Basta escolher um jogo em cada inst\u00e2ncia e entrar no modo sem fio dele.\n\nColoque as duas em tela dividida para que nenhuma pause. Use jogos ou salvamentos diferentes em cada inst\u00e2ncia (se for o mesmo jogo, copie a ROM com outro nome). Funciona com ou sem Wi-Fi e com ou sem dados m\u00f3veis.", "\u4f1a\u6253\u5f00\u6a21\u62df\u5668\u7684\u7b2c\u4e8c\u4e2a\u526f\u672c\uff0c\u5b83\u4e0e\u5f53\u524d\u5b9e\u4f8b\u76f8\u4e92\u72ec\u7acb\uff0c\u5e76\u81ea\u52a8\u4e0e\u5f53\u524d\u5b9e\u4f8b\u8fde\u63a5\uff0c\u8fd9\u6837\u4f60\u53ef\u4ee5\u5728\u540c\u4e00\u90e8\u624b\u673a\u4e0a\u52a0\u8f7d\u53e6\u4e00\u4e2a\u6e38\u620f\uff0c\u5e76\u4f7f\u7528\u4e24\u8005\u4e4b\u95f4\u7684\u672c\u5730\u8fde\u63a5\uff08\u4f8b\u5982\u4ea4\u6362\u5b9d\u53ef\u68a6\uff0c\u5c31\u50cf\u5728 melonDS \u4e2d\u4e00\u6837\uff09\u3002\n\n\u6700\u591a 2 \u4e2a\u5b9e\u4f8b\u3002\u623f\u95f4\u5728\u8fd9\u91cc\u521b\u5efa\uff0c\u5b9e\u4f8b 2 \u4f1a\u81ea\u52a8\u52a0\u5165\u3002\u53ea\u9700\u5728\u6bcf\u4e2a\u5b9e\u4f8b\u4e2d\u9009\u62e9\u4e00\u4e2a\u6e38\u620f\u5e76\u8fdb\u5165\u5176\u65e0\u7ebf\u6a21\u5f0f\u3002\n\n\u8bf7\u5c06\u4e24\u4e2a\u5b9e\u4f8b\u8bbe\u7f6e\u4e3a\u5206\u5c4f\u663e\u793a\uff0c\u8fd9\u6837\u90fd\u4e0d\u4f1a\u88ab\u6682\u505c\u3002\u6bcf\u4e2a\u5b9e\u4f8b\u8bf7\u4f7f\u7528\u4e0d\u540c\u7684\u6e38\u620f\u6216\u5b58\u6863\uff08\u5982\u679c\u662f\u540c\u4e00\u4e2a\u6e38\u620f\uff0c\u8bf7\u628a ROM \u590d\u5236\u4e00\u4efd\u5e76\u6539\u540d\uff09\u3002\u65e0\u8bba\u662f\u5426\u6709 Wi-Fi\u3001\u662f\u5426\u5f00\u542f\u79fb\u52a8\u6570\u636e\u90fd\u53ef\u4ee5\u4f7f\u7528\u3002");
            a("Abrir 2da instancia", "Open 2nd instance", "2. Instanz \u00f6ffnen", "Ouvrir la 2e instance", "Apri la 2\u00aa istanza", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u958b\u304f", "Abrir 2\u00aa inst\u00e2ncia", "\u6253\u5f00\u7b2c\u4e8c\u5b9e\u4f8b");
            a("Cerrar juego y volver al menu principal", "Close game and return to main menu", "Spiel schlie\u00dfen und zum Hauptmen\u00fc zur\u00fcckkehren", "Fermer le jeu et revenir au menu principal", "Chiudi il gioco e torna al menu principale", "\u30b2\u30fc\u30e0\u3092\u9589\u3058\u3066\u30e1\u30a4\u30f3\u30e1\u30cb\u30e5\u30fc\u306b\u623b\u308b", "Fechar o jogo e voltar ao menu principal", "\u5173\u95ed\u6e38\u620f\u5e76\u8fd4\u56de\u4e3b\u83dc\u5355");
            a("No disponible en la 2da instancia. Usa \"Cerrar Instancia\" en Configurar opciones.", "Not available in the 2nd instance. Use \"Close Instance\" in Configure options.", "In der 2. Instanz nicht verf\u00fcgbar. Nutze \u201eInstanz schlie\u00dfen\u201c unter Optionen konfigurieren.", "Indisponible dans la 2e instance. Utilisez \u00ab Fermer l'instance \u00bb dans Configurer les options.", "Non disponibile nella 2\u00aa istanza. Usa \"Chiudi istanza\" in Configura opzioni.", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3067\u306f\u5229\u7528\u3067\u304d\u307e\u305b\u3093\u3002\u300c\u30aa\u30d7\u30b7\u30e7\u30f3\u8a2d\u5b9a\u300d\u306e\u300c\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u9589\u3058\u308b\u300d\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "Indispon\u00edvel na 2\u00aa inst\u00e2ncia. Use \"Fechar inst\u00e2ncia\" em Configurar op\u00e7\u00f5es.", "\u7b2c\u4e8c\u5b9e\u4f8b\u4e2d\u4e0d\u53ef\u7528\u3002\u8bf7\u5728\u201c\u914d\u7f6e\u9009\u9879\u201d\u4e2d\u4f7f\u7528\u201c\u5173\u95ed\u5b9e\u4f8b\u201d\u3002");
            a("No disponible en la 2da instancia (comparte ajustes con la 1)", "Not available in the 2nd instance (it shares settings with the 1st)", "In der 2. Instanz nicht verf\u00fcgbar (sie teilt die Einstellungen mit der 1.)", "Indisponible dans la 2e instance (elle partage les r\u00e9glages avec la 1re)", "Non disponibile nella 2\u00aa istanza (condivide le impostazioni con la 1\u00aa)", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3067\u306f\u5229\u7528\u3067\u304d\u307e\u305b\u3093(\u8a2d\u5b9a\u306f1\u3064\u76ee\u3068\u5171\u6709\u3055\u308c\u307e\u3059)", "Indispon\u00edvel na 2\u00aa inst\u00e2ncia (compartilha as configura\u00e7\u00f5es com a 1)", "\u7b2c\u4e8c\u5b9e\u4f8b\u4e2d\u4e0d\u53ef\u7528\uff08\u4e0e\u5b9e\u4f8b 1 \u5171\u7528\u8bbe\u7f6e\uff09");
            a("instancia 2 no responde: se espera 8 s antes de cerrar la sala", "instance 2 is not responding: waiting 8 s before closing the room", "Instanz 2 antwortet nicht: Es wird 8 s gewartet, bevor der Raum geschlossen wird", "l'instance 2 ne r\u00e9pond pas : attente de 8 s avant de fermer la salle", "l'istanza 2 non risponde: attesa di 8 s prima di chiudere la stanza", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u304c\u5fdc\u7b54\u3057\u307e\u305b\u3093:8\u79d2\u5f85\u3063\u3066\u304b\u3089\u30eb\u30fc\u30e0\u3092\u9589\u3058\u307e\u3059", "a inst\u00e2ncia 2 n\u00e3o responde: aguardando 8 s antes de fechar a sala", "\u5b9e\u4f8b 2 \u6ca1\u6709\u54cd\u5e94\uff1a\u7b49\u5f85 8 \u79d2\u540e\u5173\u95ed\u623f\u95f4");
            a("2da Instancia (ya abierta)", "2nd Instance (already open)", "2. Instanz (bereits ge\u00f6ffnet)", "2e instance (d\u00e9j\u00e0 ouverte)", "2\u00aa istanza (gi\u00e0 aperta)", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9(\u8d77\u52d5\u6e08\u307f)", "2\u00aa inst\u00e2ncia (j\u00e1 aberta)", "\u7b2c\u4e8c\u5b9e\u4f8b\uff08\u5df2\u6253\u5f00\uff09");
            a("No se pudo cambiar de instancia", "Could not switch instance", "Die Instanz konnte nicht gewechselt werden", "Impossible de changer d'instance", "Impossibile cambiare istanza", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u5207\u308a\u66ff\u3048\u3089\u308c\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel trocar de inst\u00e2ncia", "\u65e0\u6cd5\u5207\u6362\u5b9e\u4f8b");
            a("Solo disponible con el motor de 64 bits", "Only available with the 64-bit engine", "Nur mit der 64-Bit-Engine verf\u00fcgbar", "Disponible uniquement avec le moteur 64 bits", "Disponibile solo con il motore a 64 bit", "64\u30d3\u30c3\u30c8\u30a8\u30f3\u30b8\u30f3\u3067\u306e\u307f\u5229\u7528\u3067\u304d\u307e\u3059", "Dispon\u00edvel apenas com o motor de 64 bits", "\u4ec5\u5728\u4f7f\u7528 64 \u4f4d\u5f15\u64ce\u65f6\u53ef\u7528");
            a("Ya est\u00e1s en la sala de otro jugador. Sal de ella para enlazar la instancia 2.", "You are already in another player's room. Leave it to link instance 2.", "Du bist bereits im Raum eines anderen Spielers. Verlasse ihn, um Instanz 2 zu verkn\u00fcpfen.", "Vous \u00eates d\u00e9j\u00e0 dans la salle d'un autre joueur. Quittez-la pour lier l'instance 2.", "Sei gi\u00e0 nella stanza di un altro giocatore. Esci per collegare l'istanza 2.", "\u3059\u3067\u306b\u4ed6\u306e\u30d7\u30ec\u30a4\u30e4\u30fc\u306e\u30eb\u30fc\u30e0\u306b\u3044\u307e\u3059\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u3092\u30ea\u30f3\u30af\u3059\u308b\u306b\u306f\u3001\u5148\u306b\u9000\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Voc\u00ea j\u00e1 est\u00e1 na sala de outro jogador. Saia dela para vincular a inst\u00e2ncia 2.", "\u4f60\u5df2\u5728\u5176\u4ed6\u73a9\u5bb6\u7684\u623f\u95f4\u4e2d\u3002\u8bf7\u5148\u9000\u51fa\u8be5\u623f\u95f4\uff0c\u624d\u80fd\u5173\u8054\u5b9e\u4f8b 2\u3002");
            a("No se pudo crear la sala (c\u00f3digo ", "Could not create the room (code ", "Der Raum konnte nicht erstellt werden (Code ", "Impossible de cr\u00e9er la salle (code ", "Impossibile creare la stanza (codice ", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f(\u30b3\u30fc\u30c9", "N\u00e3o foi poss\u00edvel criar a sala (c\u00f3digo ", "\u65e0\u6cd5\u521b\u5efa\u623f\u95f4 (\u4ee3\u7801 ");
            a("Sala creada. La instancia 2 se unir\u00e1 sola; elige el juego en cada una.", "Room created. Instance 2 will join by itself; choose the game in each one.", "Raum erstellt. Instanz 2 tritt von selbst bei; w\u00e4hle in jeder das Spiel.", "Salle cr\u00e9\u00e9e. L'instance 2 la rejoindra toute seule ; choisissez le jeu dans chacune.", "Stanza creata. L'istanza 2 si unir\u00e0 da sola; scegli il gioco in ognuna.", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f\u3002\u30a4\u30f3\u30b9\u30bf\u30f3\u30b92\u304c\u81ea\u52d5\u3067\u53c2\u52a0\u3057\u307e\u3059\u3002\u305d\u308c\u305e\u308c\u3067\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044\u3002", "Sala criada. A inst\u00e2ncia 2 entrar\u00e1 sozinha; escolha o jogo em cada uma.", "\u623f\u95f4\u5df2\u521b\u5efa\u3002\u5b9e\u4f8b 2 \u4f1a\u81ea\u52a8\u52a0\u5165\uff1b\u8bf7\u5728\u6bcf\u4e2a\u5b9e\u4f8b\u4e2d\u9009\u62e9\u6e38\u620f\u3002");
            a("No se pudo abrir la segunda instancia", "Could not open the second instance", "Die zweite Instanz konnte nicht ge\u00f6ffnet werden", "Impossible d'ouvrir la deuxi\u00e8me instance", "Impossibile aprire la seconda istanza", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u958b\u3051\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel abrir a segunda inst\u00e2ncia", "\u65e0\u6cd5\u6253\u5f00\u7b2c\u4e8c\u4e2a\u5b9e\u4f8b");
            a("Hay un juego abierto", "A game is open", "Ein Spiel ist ge\u00f6ffnet", "Un jeu est ouvert", "C'\u00e8 un gioco aperto", "\u30b2\u30fc\u30e0\u304c\u8d77\u52d5\u4e2d\u3067\u3059", "H\u00e1 um jogo aberto", "\u6709\u6e38\u620f\u6b63\u5728\u8fd0\u884c");
            a("La conexi\u00f3n entre instancias se crea antes de iniciar el juego, as\u00ed que no se puede enlazar con un juego en marcha.\n\nSal del juego en esta instancia (vuelve a la lista de juegos)", "The connection between instances is created before the game starts, so it cannot be linked while a game is running.\n\nExit the game in this instance (go back to the game list)", "Die Verbindung zwischen den Instanzen wird vor dem Spielstart erstellt und kann daher nicht bei laufendem Spiel verkn\u00fcpft werden.\n\nBeende das Spiel in dieser Instanz (zur\u00fcck zur Spieleliste)", "La connexion entre les instances est cr\u00e9\u00e9e avant le lancement du jeu, elle ne peut donc pas \u00eatre li\u00e9e pendant qu'un jeu est en cours.\n\nQuittez le jeu dans cette instance (retour \u00e0 la liste des jeux)", "La connessione tra le istanze viene creata prima dell'avvio del gioco, quindi non si pu\u00f2 collegare con un gioco in corso.\n\nEsci dal gioco in questa istanza (torna all'elenco dei giochi)", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u9593\u306e\u63a5\u7d9a\u306f\u30b2\u30fc\u30e0\u306e\u8d77\u52d5\u524d\u306b\u4f5c\u6210\u3055\u308c\u308b\u305f\u3081\u3001\u30b2\u30fc\u30e0\u306e\u5b9f\u884c\u4e2d\u306f\u30ea\u30f3\u30af\u3067\u304d\u307e\u305b\u3093\u3002\n\n\u3053\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3067\u30b2\u30fc\u30e0\u3092\u7d42\u4e86\u3057\u3066\u304f\u3060\u3055\u3044(\u30b2\u30fc\u30e0\u4e00\u89a7\u306b\u623b\u308a\u307e\u3059)", "A conex\u00e3o entre inst\u00e2ncias \u00e9 criada antes de iniciar o jogo, por isso n\u00e3o \u00e9 poss\u00edvel vincul\u00e1-las com um jogo em andamento.\n\nSaia do jogo nesta inst\u00e2ncia (volta \u00e0 lista de jogos)", "\u5b9e\u4f8b\u4e4b\u95f4\u7684\u8fde\u63a5\u662f\u5728\u542f\u52a8\u6e38\u620f\u4e4b\u524d\u5efa\u7acb\u7684\uff0c\u56e0\u6b64\u65e0\u6cd5\u5728\u6e38\u620f\u8fd0\u884c\u65f6\u5173\u8054\u3002\n\n\u8bf7\u5148\u9000\u51fa\u672c\u5b9e\u4f8b\u4e2d\u7684\u6e38\u620f\uff08\u8fd4\u56de\u6e38\u620f\u5217\u8868\uff09");
            a(" y toca otra vez \"2da Instancia\".", " and tap \"2nd Instance\" again.", " und tippe erneut auf \u201e2. Instanz\u201c.", " et touchez \u00e0 nouveau \u00ab 2e instance \u00bb.", " e tocca di nuovo \"2\u00aa istanza\".", " \u305d\u3057\u3066\u3001\u3082\u3046\u4e00\u5ea6\u300c2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u300d\u3092\u30bf\u30c3\u30d7\u3057\u3066\u304f\u3060\u3055\u3044\u3002", " e toque em \"2\u00aa inst\u00e2ncia\" novamente.", "\uff0c\u7136\u540e\u518d\u6b21\u70b9\u51fb\u201c\u7b2c\u4e8c\u5b9e\u4f8b\u201d\u3002");
            a(" Despu\u00e9s abre el juego en cada instancia.", " Then open the game in each instance.", " \u00d6ffne danach das Spiel in jeder Instanz.", " Ouvrez ensuite le jeu dans chaque instance.", " Poi apri il gioco in ogni istanza.", " \u305d\u306e\u5f8c\u3001\u305d\u308c\u305e\u308c\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3067\u30b2\u30fc\u30e0\u3092\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002", " Depois, abra o jogo em cada inst\u00e2ncia.", "\u4e4b\u540e\uff0c\u8bf7\u5728\u6bcf\u4e2a\u5b9e\u4f8b\u4e2d\u6253\u5f00\u6e38\u620f\u3002");
            a("Conectado a la instancia 1. Elige el juego y entra a su modo inal\u00e1mbrico.", "Connected to instance 1. Choose the game and enter its wireless mode.", "Mit Instanz 1 verbunden. W\u00e4hle das Spiel und starte dessen Drahtlosmodus.", "Connect\u00e9 \u00e0 l'instance 1. Choisissez le jeu et entrez dans son mode sans fil.", "Connesso all'istanza 1. Scegli il gioco ed entra nella sua modalit\u00e0 wireless.", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b91\u306b\u63a5\u7d9a\u3057\u307e\u3057\u305f\u3002\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u3001\u30ef\u30a4\u30e4\u30ec\u30b9\u30e2\u30fc\u30c9\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "Conectado \u00e0 inst\u00e2ncia 1. Escolha o jogo e entre no modo sem fio dele.", "\u5df2\u8fde\u63a5\u5230\u5b9e\u4f8b 1\u3002\u8bf7\u9009\u62e9\u6e38\u620f\u5e76\u8fdb\u5165\u5176\u65e0\u7ebf\u6a21\u5f0f\u3002");
            a("Sin red", "No network", "Kein Netzwerk", "Aucun r\u00e9seau", "Nessuna rete", "\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306a\u3057", "Sem rede", "\u65e0\u7f51\u7edc");
            a("No se encontr\u00f3 una red local. Con\u00e9ctate a Wi-Fi o activa el punto de acceso y vuelve a intentar.", "No local network was found. Connect to Wi-Fi or turn on the hotspot and try again.", "Es wurde kein lokales Netzwerk gefunden. Verbinde dich mit einem WLAN oder aktiviere den Hotspot und versuche es erneut.", "Aucun r\u00e9seau local n'a \u00e9t\u00e9 trouv\u00e9. Connectez-vous au Wi-Fi ou activez le point d'acc\u00e8s et r\u00e9essayez.", "Non \u00e8 stata trovata nessuna rete locale. Connettiti al Wi-Fi o attiva l'hotspot e riprova.", "\u30ed\u30fc\u30ab\u30eb\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093\u3002Wi-Fi\u306b\u63a5\u7d9a\u3059\u308b\u304b\u30a2\u30af\u30bb\u30b9\u30dd\u30a4\u30f3\u30c8\u3092\u30aa\u30f3\u306b\u3057\u3066\u3001\u3082\u3046\u4e00\u5ea6\u304a\u8a66\u3057\u304f\u3060\u3055\u3044\u3002", "Nenhuma rede local encontrada. Conecte-se ao Wi-Fi ou ative o ponto de acesso e tente novamente.", "\u672a\u627e\u5230\u672c\u5730\u7f51\u7edc\u3002\u8bf7\u8fde\u63a5 Wi-Fi \u6216\u5f00\u542f\u70ed\u70b9\uff0c\u7136\u540e\u91cd\u8bd5\u3002");
            a("Sala creada", "Room created", "Raum erstellt", "Salle cr\u00e9\u00e9e", "Stanza creata", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f", "Sala criada", "\u623f\u95f4\u5df2\u521b\u5efa");
            a("Tu nombre: ", "Your name: ", "Dein Name: ", "Votre nom : ", "Il tuo nome: ", "\u540d\u524d:", "Seu nome: ", "\u4f60\u7684\u540d\u5b57\uff1a");
            a("\nTu IP: ", "\nYour IP: ", "\nDeine IP: ", "\nVotre IP : ", "\nIl tuo IP: ", "\nIP:", "\nSeu IP: ", "\n\u4f60\u7684 IP\uff1a");
            a("\n\nHasta ", "\n\nUp to ", "\n\nBis zu ", "\n\nJusqu'\u00e0 ", "\n\nFino a ", "\n\n\u6700\u5927", "\n\nAt\u00e9 ", "\n\n\u6bcf\u4e2a\u623f\u95f4\u6700\u591a ");
            a(" jugadores por sala.\nLos otros jugadores pueden elegir \"Buscar salas y unirme\" o \"Unirse escribiendo la IP\".\n\nIMPORTANTE: todos deben tener la misma ROM (mismo juego, misma regi\u00f3n y versi\u00f3n).\nDespu\u00e9s abre el juego y entra a su modo inal\u00e1mbrico/multijugador local.\n\n", " players per room.\nThe other players can choose \"Find rooms and join\" or \"Join by typing the IP\".\n\nIMPORTANT: everyone must have the same ROM (same game, same region and version).\nThen open the game and enter its wireless/local multiplayer mode.\n\n", " Spieler pro Raum.\nDie anderen Spieler k\u00f6nnen \u201eR\u00e4ume suchen und beitreten\u201c oder \u201ePer IP-Eingabe beitreten\u201c w\u00e4hlen.\n\nWICHTIG: Alle m\u00fcssen dieselbe ROM haben (dasselbe Spiel, dieselbe Region und Version).\n\u00d6ffne danach das Spiel und starte dessen Drahtlos-/lokalen Mehrspielermodus.\n\n", " joueurs par salle.\nLes autres joueurs peuvent choisir \u00ab Chercher des salles et rejoindre \u00bb ou \u00ab Rejoindre en saisissant l'IP \u00bb.\n\nIMPORTANT : tous doivent avoir la m\u00eame ROM (m\u00eame jeu, m\u00eame r\u00e9gion et m\u00eame version).\nOuvrez ensuite le jeu et entrez dans son mode sans fil/multijoueur local.\n\n", " giocatori per stanza.\nGli altri giocatori possono scegliere \"Cerca stanze e unisciti\" oppure \"Unisciti scrivendo l'IP\".\n\nIMPORTANTE: tutti devono avere la stessa ROM (stesso gioco, stessa regione e versione).\nPoi apri il gioco ed entra nella sua modalit\u00e0 wireless/multigiocatore locale.\n\n", " \u4eba\u307e\u3067\u3067\u3059\u3002\n\u4ed6\u306e\u30d7\u30ec\u30a4\u30e4\u30fc\u306f\u300c\u30eb\u30fc\u30e0\u3092\u691c\u7d22\u3057\u3066\u53c2\u52a0\u300d\u307e\u305f\u306f\u300cIP\u3092\u5165\u529b\u3057\u3066\u53c2\u52a0\u300d\u3092\u9078\u3079\u307e\u3059\u3002\n\n\u91cd\u8981:\u5168\u54e1\u304c\u540c\u3058ROM(\u540c\u3058\u30b2\u30fc\u30e0\u3001\u540c\u3058\u30ea\u30fc\u30b8\u30e7\u30f3\u3068\u30d0\u30fc\u30b8\u30e7\u30f3)\u3092\u6301\u3063\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002\n\u305d\u306e\u5f8c\u30b2\u30fc\u30e0\u3092\u958b\u304d\u3001\u30ef\u30a4\u30e4\u30ec\u30b9/\u30ed\u30fc\u30ab\u30eb\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u30e2\u30fc\u30c9\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044\u3002\n\n", " jogadores por sala.\nOs outros jogadores podem escolher \"Buscar salas e entrar\" ou \"Entrar digitando o IP\".\n\nIMPORTANTE: todos devem ter a mesma ROM (mesmo jogo, mesma regi\u00e3o e vers\u00e3o).\nDepois abra o jogo e entre no modo sem fio/multijogador local.\n\n", " \u540d\u73a9\u5bb6\u3002\n\u5176\u4ed6\u73a9\u5bb6\u53ef\u4ee5\u9009\u62e9\u201c\u67e5\u627e\u623f\u95f4\u5e76\u52a0\u5165\u201d\u6216\u201c\u8f93\u5165 IP \u52a0\u5165\u201d\u3002\n\n\u91cd\u8981\uff1a\u6240\u6709\u4eba\u5fc5\u987b\u4f7f\u7528\u76f8\u540c\u7684 ROM\uff08\u540c\u4e00\u6e38\u620f\u3001\u540c\u4e00\u5730\u533a\u548c\u7248\u672c\uff09\u3002\n\u7136\u540e\u6253\u5f00\u6e38\u620f\u5e76\u8fdb\u5165\u5176\u65e0\u7ebf/\u672c\u5730\u591a\u4eba\u6a21\u5f0f\u3002\n\n");
            a("Direcci\u00f3n IP del anfitri\u00f3n", "Host IP address", "IP-Adresse des Hosts", "Adresse IP de l'h\u00f4te", "Indirizzo IP dell'host", "\u30db\u30b9\u30c8\u306eIP\u30a2\u30c9\u30ec\u30b9", "Endere\u00e7o IP do anfitri\u00e3o", "\u623f\u4e3b\u7684 IP \u5730\u5740");
            a("Unirse", "Join", "Beitreten", "Rejoindre", "Unisciti", "\u53c2\u52a0", "Entrar", "\u52a0\u5165");
            a("No se encontr\u00f3 la VPN. Abre ZeroTier One, activa tu red (debe estar autorizada) y vuelve a intentar.", "The VPN was not found. Open ZeroTier One, turn on your network (it must be authorized) and try again.", "Das VPN wurde nicht gefunden. \u00d6ffne ZeroTier One, aktiviere dein Netzwerk (es muss autorisiert sein) und versuche es erneut.", "Le VPN est introuvable. Ouvrez ZeroTier One, activez votre r\u00e9seau (il doit \u00eatre autoris\u00e9) et r\u00e9essayez.", "La VPN non \u00e8 stata trovata. Apri ZeroTier One, attiva la tua rete (deve essere autorizzata) e riprova.", "VPN\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093\u3002ZeroTier One\u3092\u958b\u3044\u3066\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u3092\u30aa\u30f3\u306b\u3057(\u627f\u8a8d\u3055\u308c\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059)\u3001\u3082\u3046\u4e00\u5ea6\u304a\u8a66\u3057\u304f\u3060\u3055\u3044\u3002", "VPN n\u00e3o encontrada. Abra o ZeroTier One, ative sua rede (ela deve estar autorizada) e tente novamente.", "\u672a\u627e\u5230 VPN\u3002\u8bf7\u6253\u5f00 ZeroTier One\uff0c\u542f\u7528\u4f60\u7684\u7f51\u7edc\uff08\u5fc5\u987b\u5df2\u83b7\u6388\u6743\uff09\uff0c\u7136\u540e\u91cd\u8bd5\u3002");
            a("ZeroTier \u00b7 tu IP: ", "ZeroTier \u00b7 your IP: ", "ZeroTier \u00b7 deine IP: ", "ZeroTier \u00b7 votre IP : ", "ZeroTier \u00b7 il tuo IP: ", "ZeroTier \u00b7 \u3042\u306a\u305f\u306eIP:", "ZeroTier \u00b7 seu IP: ", "ZeroTier \u00b7 \u4f60\u7684 IP\uff1a");
            a("Unirme con la IP ZeroTier del anfitri\u00f3n", "Join with the host's ZeroTier IP", "Mit der ZeroTier-IP des Hosts beitreten", "Rejoindre avec l'IP ZeroTier de l'h\u00f4te", "Unisciti con l'IP ZeroTier dell'host", "\u30db\u30b9\u30c8\u306eZeroTier IP\u3067\u53c2\u52a0", "Entrar com o IP ZeroTier do anfitri\u00e3o", "\u4f7f\u7528\u623f\u4e3b\u7684 ZeroTier IP \u52a0\u5165");
            a("IP ZeroTier", "ZeroTier IP", "ZeroTier-IP", "IP ZeroTier", "IP ZeroTier", "ZeroTier IP", "IP ZeroTier", "ZeroTier IP");
            a("IP ZeroTier copiada: p\u00e9gala en el chat para los dem\u00e1s", "ZeroTier IP copied: paste it in the chat for the others", "ZeroTier-IP kopiert: F\u00fcge sie im Chat f\u00fcr die anderen ein", "IP ZeroTier copi\u00e9e : collez-la dans le chat pour les autres", "IP ZeroTier copiato: incollalo nella chat per gli altri", "ZeroTier IP\u3092\u30b3\u30d4\u30fc\u3057\u307e\u3057\u305f:\u30c1\u30e3\u30c3\u30c8\u306b\u8cbc\u308a\u4ed8\u3051\u3066\u4ed6\u306e\u4eba\u306b\u4f1d\u3048\u3066\u304f\u3060\u3055\u3044", "IP ZeroTier copiado: cole-o no chat para os outros", "ZeroTier IP \u5df2\u590d\u5236\uff1a\u8bf7\u7c98\u8d34\u5230\u804a\u5929\u4e2d\u53d1\u7ed9\u5176\u4ed6\u4eba");
            a("Sala creada (ZeroTier)", "Room created (ZeroTier)", "Raum erstellt (ZeroTier)", "Salle cr\u00e9\u00e9e (ZeroTier)", "Stanza creata (ZeroTier)", "\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f(ZeroTier)", "Sala criada (ZeroTier)", "\u623f\u95f4\u5df2\u521b\u5efa (ZeroTier)");
            a("\nTu IP ZeroTier: ", "\nYour ZeroTier IP: ", "\nDeine ZeroTier-IP: ", "\nVotre IP ZeroTier : ", "\nIl tuo IP ZeroTier: ", "\n\u3042\u306a\u305f\u306eZeroTier IP:", "\nSeu IP ZeroTier: ", "\n\u4f60\u7684 ZeroTier IP\uff1a");
            a(" (copiada)\n\nLos otros eligen \"Jugar por ZeroTier\" y escriben esa IP (si ya la copiaron, aparece sola).\n\nTodos deben estar en la misma red ZeroTier y tener la misma ROM.", " (copied)\n\nThe others choose \"Play via ZeroTier\" and type that IP (if they already copied it, it appears by itself).\n\nEveryone must be on the same ZeroTier network and have the same ROM.", " (kopiert)\n\nDie anderen w\u00e4hlen \u201e\u00dcber ZeroTier spielen\u201c und geben diese IP ein (wenn sie sie schon kopiert haben, erscheint sie von selbst).\n\nAlle m\u00fcssen im selben ZeroTier-Netzwerk sein und dieselbe ROM haben.", " (copi\u00e9e)\n\nLes autres choisissent \u00ab Jouer via ZeroTier \u00bb et saisissent cette IP (s'ils l'ont d\u00e9j\u00e0 copi\u00e9e, elle appara\u00eet toute seule).\n\nTous doivent \u00eatre sur le m\u00eame r\u00e9seau ZeroTier et avoir la m\u00eame ROM.", " (copiato)\n\nGli altri scelgono \"Gioca tramite ZeroTier\" e scrivono quell'IP (se l'hanno gi\u00e0 copiato, appare da solo).\n\nTutti devono essere nella stessa rete ZeroTier e avere la stessa ROM.", " (\u30b3\u30d4\u30fc\u6e08\u307f)\n\n\u4ed6\u306e\u4eba\u306f\u300cZeroTier\u3067\u904a\u3076\u300d\u3092\u9078\u3093\u3067\u305d\u306eIP\u3092\u5165\u529b\u3057\u307e\u3059(\u3059\u3067\u306b\u30b3\u30d4\u30fc\u6e08\u307f\u306a\u3089\u81ea\u52d5\u3067\u5165\u529b\u3055\u308c\u307e\u3059)\u3002\n\n\u5168\u54e1\u304c\u540c\u3058ZeroTier\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u53c2\u52a0\u3057\u3066\u3044\u3066\u3001\u540c\u3058ROM\u3092\u6301\u3063\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002", " (copiado)\n\nOs outros escolhem \"Jogar pelo ZeroTier\" e digitam esse IP (se j\u00e1 o copiaram, ele aparece sozinho).\n\nTodos devem estar na mesma rede ZeroTier e ter a mesma ROM.", " (\u5df2\u590d\u5236)\n\n\u5176\u4ed6\u4eba\u9009\u62e9\u201c\u901a\u8fc7 ZeroTier \u6e38\u73a9\u201d\u5e76\u8f93\u5165\u8fd9\u4e2a IP\uff08\u5982\u679c\u4ed6\u4eec\u5df2\u7ecf\u590d\u5236\u8fc7\uff0c\u5b83\u4f1a\u81ea\u52a8\u51fa\u73b0\uff09\u3002\n\n\u6240\u6709\u4eba\u5fc5\u987b\u5728\u540c\u4e00\u4e2a ZeroTier \u7f51\u7edc\u4e2d\uff0c\u5e76\u4f7f\u7528\u76f8\u540c\u7684 ROM\u3002");
            a("IP ZeroTier del anfitri\u00f3n", "Host's ZeroTier IP", "ZeroTier-IP des Hosts", "IP ZeroTier de l'h\u00f4te", "IP ZeroTier dell'host", "\u30db\u30b9\u30c8\u306eZeroTier IP", "IP ZeroTier do anfitri\u00e3o", "\u623f\u4e3b\u7684 ZeroTier IP");
            a("Unirme por ZeroTier", "Join via ZeroTier", "\u00dcber ZeroTier beitreten", "Rejoindre via ZeroTier", "Unisciti tramite ZeroTier", "ZeroTier\u3067\u53c2\u52a0", "Entrar pelo ZeroTier", "\u901a\u8fc7 ZeroTier \u52a0\u5165");
            a("Escribe una IP v\u00e1lida, por ejemplo 10.147.17.5. Es la que muestra el anfitri\u00f3n en su ventana \"Sala creada\".", "Enter a valid IP, for example 10.147.17.5. It is the one the host shows in their \"Room created\" window.", "Gib eine g\u00fcltige IP ein, zum Beispiel 10.147.17.5. Es ist die, die der Host in seinem Fenster \u201eRaum erstellt\u201c anzeigt.", "Saisissez une IP valide, par exemple 10.147.17.5. C'est celle que l'h\u00f4te affiche dans sa fen\u00eatre \u00ab Salle cr\u00e9\u00e9e \u00bb.", "Scrivi un IP valido, ad esempio 10.147.17.5. \u00c8 quello che l'host mostra nella sua finestra \"Stanza creata\".", "\u6709\u52b9\u306aIP(\u4f8b:10.147.17.5)\u3092\u5165\u529b\u3057\u3066\u304f\u3060\u3055\u3044\u3002\u30db\u30b9\u30c8\u306e\u300c\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f\u300d\u753b\u9762\u306b\u8868\u793a\u3055\u308c\u308bIP\u3067\u3059\u3002", "Digite um IP v\u00e1lido, por exemplo 10.147.17.5. \u00c9 o que o anfitri\u00e3o mostra na janela \"Sala criada\".", "\u8bf7\u8f93\u5165\u6709\u6548\u7684 IP\uff0c\u4f8b\u5982 10.147.17.5\u3002\u5c31\u662f\u623f\u4e3b\u5728\u201c\u623f\u95f4\u5df2\u521b\u5efa\u201d\u7a97\u53e3\u4e2d\u663e\u793a\u7684\u90a3\u4e2a\u3002");
            a("Esa es tu propia IP. Escribe la del anfitri\u00f3n.", "That is your own IP. Enter the host's.", "Das ist deine eigene IP. Gib die des Hosts ein.", "C'est votre propre IP. Saisissez celle de l'h\u00f4te.", "Quello \u00e8 il tuo IP. Scrivi quello dell'host.", "\u305d\u308c\u306f\u3042\u306a\u305f\u81ea\u8eab\u306eIP\u3067\u3059\u3002\u30db\u30b9\u30c8\u306eIP\u3092\u5165\u529b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Esse \u00e9 o seu pr\u00f3prio IP. Digite o do anfitri\u00e3o.", "\u8fd9\u662f\u4f60\u81ea\u5df1\u7684 IP\u3002\u8bf7\u8f93\u5165\u623f\u4e3b\u7684 IP\u3002");
            a("No se pudo conectar por ZeroTier.\n\n\u2022 Los dos deben estar en la misma red y autorizados.\n\u2022 El anfitri\u00f3n debe crear la sala desde \"Jugar por ZeroTier\".\n\u2022 Usa su IP de ZeroTier, no la del Wi-Fi.\n\u2022 La primera conexi\u00f3n puede tardar: ZeroTier busca un camino directo entre los dos. Prueba otra vez en unos segundos.\n\u2022 Si va con mucho retraso, es que ZeroTier est\u00e1 usando un servidor intermedio (relay); a veces mejora cambiando de Wi-Fi a datos m\u00f3viles en uno de los dos.\n\nC\u00f3digo ", "Could not connect via ZeroTier.\n\n\u2022 Both must be on the same network and authorized.\n\u2022 The host must create the room from \"Play via ZeroTier\".\n\u2022 Use their ZeroTier IP, not the Wi-Fi one.\n\u2022 The first connection can take a while: ZeroTier looks for a direct path between the two. Try again in a few seconds.\n\u2022 If there is a lot of lag, ZeroTier is using an intermediate server (relay); it sometimes improves by switching from Wi-Fi to mobile data on one of the two.\n\nCode ", "Die Verbindung \u00fcber ZeroTier ist fehlgeschlagen.\n\n\u2022 Beide m\u00fcssen im selben Netzwerk und autorisiert sein.\n\u2022 Der Host muss den Raum \u00fcber \u201e\u00dcber ZeroTier spielen\u201c erstellen.\n\u2022 Nutze seine ZeroTier-IP, nicht die des WLANs.\n\u2022 Die erste Verbindung kann dauern: ZeroTier sucht einen direkten Weg zwischen beiden. Versuche es in ein paar Sekunden erneut.\n\u2022 Bei starker Verz\u00f6gerung nutzt ZeroTier einen Zwischenserver (Relay); manchmal hilft es, bei einem von beiden vom WLAN auf mobile Daten zu wechseln.\n\nCode ", "Impossible de se connecter via ZeroTier.\n\n\u2022 Les deux doivent \u00eatre sur le m\u00eame r\u00e9seau et autoris\u00e9s.\n\u2022 L'h\u00f4te doit cr\u00e9er la salle depuis \u00ab Jouer via ZeroTier \u00bb.\n\u2022 Utilisez son IP ZeroTier, pas celle du Wi-Fi.\n\u2022 La premi\u00e8re connexion peut prendre du temps : ZeroTier cherche un chemin direct entre les deux. R\u00e9essayez dans quelques secondes.\n\u2022 S'il y a beaucoup de latence, c'est que ZeroTier utilise un serveur interm\u00e9diaire (relais) ; cela s'am\u00e9liore parfois en passant du Wi-Fi aux donn\u00e9es mobiles sur l'un des deux.\n\nCode ", "Impossibile connettersi tramite ZeroTier.\n\n\u2022 Entrambi devono essere nella stessa rete e autorizzati.\n\u2022 L'host deve creare la stanza da \"Gioca tramite ZeroTier\".\n\u2022 Usa il suo IP ZeroTier, non quello del Wi-Fi.\n\u2022 La prima connessione pu\u00f2 richiedere tempo: ZeroTier cerca un percorso diretto tra i due. Riprova tra qualche secondo.\n\u2022 Se c'\u00e8 molto lag, ZeroTier sta usando un server intermedio (relay); a volte migliora passando dal Wi-Fi ai dati mobili su uno dei due.\n\nCodice ", "ZeroTier\u7d4c\u7531\u3067\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002\n\n\u2022 \u4e21\u65b9\u304c\u540c\u3058\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u3044\u3066\u3001\u627f\u8a8d\u3055\u308c\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002\n\u2022 \u30db\u30b9\u30c8\u306f\u300cZeroTier\u3067\u904a\u3076\u300d\u304b\u3089\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3059\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002\n\u2022 Wi-Fi\u306eIP\u3067\u306f\u306a\u304f\u3001\u30db\u30b9\u30c8\u306eZeroTier IP\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002\n\u2022 \u6700\u521d\u306e\u63a5\u7d9a\u306b\u306f\u6642\u9593\u304c\u304b\u304b\u308b\u3053\u3068\u304c\u3042\u308a\u307e\u3059\u3002ZeroTier\u304c2\u53f0\u306e\u9593\u306e\u76f4\u63a5\u7d4c\u8def\u3092\u63a2\u3057\u3066\u3044\u307e\u3059\u3002\u6570\u79d2\u5f8c\u306b\u3082\u3046\u4e00\u5ea6\u304a\u8a66\u3057\u304f\u3060\u3055\u3044\u3002\n\u2022 \u9045\u5ef6\u304c\u5927\u304d\u3044\u5834\u5408\u306f\u3001ZeroTier\u304c\u4e2d\u7d99\u30b5\u30fc\u30d0\u30fc(\u30ea\u30ec\u30fc)\u3092\u4f7f\u3063\u3066\u3044\u307e\u3059\u3002\u3069\u3061\u3089\u304b\u3092Wi-Fi\u304b\u3089\u30e2\u30d0\u30a4\u30eb\u30c7\u30fc\u30bf\u306b\u5207\u308a\u66ff\u3048\u308b\u3068\u6539\u5584\u3059\u308b\u3053\u3068\u304c\u3042\u308a\u307e\u3059\u3002\n\n\u30b3\u30fc\u30c9", "N\u00e3o foi poss\u00edvel conectar pelo ZeroTier.\n\n\u2022 Os dois devem estar na mesma rede e autorizados.\n\u2022 O anfitri\u00e3o deve criar a sala em \"Jogar pelo ZeroTier\".\n\u2022 Use o IP ZeroTier dele, n\u00e3o o do Wi-Fi.\n\u2022 A primeira conex\u00e3o pode demorar: o ZeroTier procura um caminho direto entre os dois. Tente novamente em alguns segundos.\n\u2022 Se houver muito atraso, \u00e9 porque o ZeroTier est\u00e1 usando um servidor intermedi\u00e1rio (relay); \u00e0s vezes melhora trocando de Wi-Fi para dados m\u00f3veis em um dos dois.\n\nC\u00f3digo ", "\u65e0\u6cd5\u901a\u8fc7 ZeroTier \u8fde\u63a5\u3002\n\n\u2022 \u53cc\u65b9\u5fc5\u987b\u5728\u540c\u4e00\u4e2a\u7f51\u7edc\u4e2d\uff0c\u5e76\u4e14\u90fd\u5df2\u83b7\u5f97\u6388\u6743\u3002\n\u2022 \u623f\u4e3b\u5fc5\u987b\u5728\u201c\u901a\u8fc7 ZeroTier \u6e38\u73a9\u201d\u4e2d\u521b\u5efa\u623f\u95f4\u3002\n\u2022 \u8bf7\u4f7f\u7528\u5bf9\u65b9\u7684 ZeroTier IP\uff0c\u800c\u4e0d\u662f Wi-Fi \u7684 IP\u3002\n\u2022 \u7b2c\u4e00\u6b21\u8fde\u63a5\u53ef\u80fd\u9700\u8981\u4e00\u4e9b\u65f6\u95f4\uff1aZeroTier \u6b63\u5728\u5bfb\u627e\u4e24\u8005\u4e4b\u95f4\u7684\u76f4\u8fde\u8def\u5f84\u3002\u8bf7\u51e0\u79d2\u949f\u540e\u91cd\u8bd5\u3002\n\u2022 \u5982\u679c\u5ef6\u8fdf\u5f88\u9ad8\uff0c\u8bf4\u660e ZeroTier \u6b63\u5728\u4f7f\u7528\u4e2d\u7ee7\u670d\u52a1\u5668\uff08relay\uff09\uff1b\u6709\u65f6\u8ba9\u5176\u4e2d\u4e00\u65b9\u4ece Wi-Fi \u5207\u6362\u5230\u79fb\u52a8\u6570\u636e\u4f1a\u6709\u6539\u5584\u3002\n\n\u4ee3\u7801 ");
            a("Esa IP (", "That IP (", "Diese IP (", "Cette IP (", "Quell'IP (", "\u305d\u306eIP(", "Esse IP (", "\u8be5 IP (");
            a(") es la de este tel\u00e9fono. Escribe la IP del anfitri\u00f3n, la que aparece en su ventana \"Sala creada\".", ") is the one of this phone. Enter the host's IP, the one shown in their \"Room created\" window.", ") ist die dieses Telefons. Gib die IP des Hosts ein, die in seinem Fenster \u201eRaum erstellt\u201c angezeigt wird.", ") est celle de ce t\u00e9l\u00e9phone. Saisissez l'IP de l'h\u00f4te, celle qui s'affiche dans sa fen\u00eatre \u00ab Salle cr\u00e9\u00e9e \u00bb.", ") \u00e8 quello di questo telefono. Scrivi l'IP dell'host, quello mostrato nella sua finestra \"Stanza creata\".", ")\u306f\u3053\u306e\u30b9\u30de\u30db\u306eIP\u3067\u3059\u3002\u30db\u30b9\u30c8\u306e\u300c\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f\u300d\u753b\u9762\u306b\u8868\u793a\u3055\u308c\u308bIP\u3092\u5165\u529b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", ") \u00e9 o deste celular. Digite o IP do anfitri\u00e3o, o que aparece na janela \"Sala criada\" dele.", ") \u662f\u8fd9\u90e8\u624b\u673a\u7684\u3002\u8bf7\u8f93\u5165\u623f\u4e3b\u7684 IP\uff0c\u4e5f\u5c31\u662f\u5bf9\u65b9\u201c\u623f\u95f4\u5df2\u521b\u5efa\u201d\u7a97\u53e3\u4e2d\u663e\u793a\u7684\u90a3\u4e2a\u3002");
            a("Conectando con la sala\u2026", "Connecting to the room\u2026", "Verbindung zum Raum wird hergestellt\u2026", "Connexion \u00e0 la salle\u2026", "Connessione alla stanza in corso\u2026", "\u30eb\u30fc\u30e0\u306b\u63a5\u7d9a\u4e2d\u2026", "Conectando \u00e0 sala\u2026", "\u6b63\u5728\u8fde\u63a5\u623f\u95f4\u2026");
            a("Conexi\u00f3n cancelada", "Connection cancelled", "Verbindung abgebrochen", "Connexion annul\u00e9e", "Connessione annullata", "\u63a5\u7d9a\u3092\u30ad\u30e3\u30f3\u30bb\u30eb\u3057\u307e\u3057\u305f", "Conex\u00e3o cancelada", "\u8fde\u63a5\u5df2\u53d6\u6d88");
            a("Conectado a la sala", "Connected to the room", "Mit dem Raum verbunden", "Connect\u00e9 \u00e0 la salle", "Connesso alla stanza", "\u30eb\u30fc\u30e0\u306b\u63a5\u7d9a\u3057\u307e\u3057\u305f", "Conectado \u00e0 sala", "\u5df2\u8fde\u63a5\u5230\u623f\u95f4");
            a("\nSala en: ", "\nRoom at: ", "\nRaum bei: ", "\nSalle sur : ", "\nStanza su: ", "\n\u30eb\u30fc\u30e0\u306e\u5834\u6240:", "\nSala em: ", "\n\u623f\u95f4\u5730\u5740\uff1a");
            a("\n\nIMPORTANTE: debes tener la misma ROM que el anfitri\u00f3n (mismo juego, misma regi\u00f3n y versi\u00f3n).\nAhora abre el juego y entra a su modo inal\u00e1mbrico/multijugador local.", "\n\nIMPORTANT: you must have the same ROM as the host (same game, same region and version).\nNow open the game and enter its wireless/local multiplayer mode.", "\n\nWICHTIG: Du musst dieselbe ROM wie der Host haben (dasselbe Spiel, dieselbe Region und Version).\n\u00d6ffne jetzt das Spiel und starte dessen Drahtlos-/lokalen Mehrspielermodus.", "\n\nIMPORTANT : vous devez avoir la m\u00eame ROM que l'h\u00f4te (m\u00eame jeu, m\u00eame r\u00e9gion et m\u00eame version).\nOuvrez maintenant le jeu et entrez dans son mode sans fil/multijoueur local.", "\n\nIMPORTANTE: devi avere la stessa ROM dell'host (stesso gioco, stessa regione e versione).\nOra apri il gioco ed entra nella sua modalit\u00e0 wireless/multigiocatore locale.", "\n\n\u91cd\u8981:\u30db\u30b9\u30c8\u3068\u540c\u3058ROM(\u540c\u3058\u30b2\u30fc\u30e0\u3001\u540c\u3058\u30ea\u30fc\u30b8\u30e7\u30f3\u3068\u30d0\u30fc\u30b8\u30e7\u30f3)\u304c\u5fc5\u8981\u3067\u3059\u3002\n\u30b2\u30fc\u30e0\u3092\u958b\u3044\u3066\u3001\u30ef\u30a4\u30e4\u30ec\u30b9/\u30ed\u30fc\u30ab\u30eb\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u30e2\u30fc\u30c9\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044\u3002", "\n\nIMPORTANTE: voc\u00ea deve ter a mesma ROM do anfitri\u00e3o (mesmo jogo, mesma regi\u00e3o e vers\u00e3o).\nAgora abra o jogo e entre no modo sem fio/multijogador local.", "\n\n\u91cd\u8981\uff1a\u4f60\u5fc5\u987b\u4f7f\u7528\u4e0e\u623f\u4e3b\u76f8\u540c\u7684 ROM\uff08\u540c\u4e00\u6e38\u620f\u3001\u540c\u4e00\u5730\u533a\u548c\u7248\u672c\uff09\u3002\n\u73b0\u5728\u8bf7\u6253\u5f00\u6e38\u620f\u5e76\u8fdb\u5165\u5176\u65e0\u7ebf/\u672c\u5730\u591a\u4eba\u6a21\u5f0f\u3002");
            a("Elige un juego de la lista", "Choose a game from the list", "W\u00e4hle ein Spiel aus der Liste", "Choisissez un jeu dans la liste", "Scegli un gioco dall'elenco", "\u4e00\u89a7\u304b\u3089\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044", "Escolha um jogo da lista", "\u8bf7\u4ece\u5217\u8868\u4e2d\u9009\u62e9\u4e00\u4e2a\u6e38\u620f");
            a("Elige el juego y entra a su modo inal\u00e1mbrico", "Choose the game and enter its wireless mode", "W\u00e4hle das Spiel und starte dessen Drahtlosmodus", "Choisissez le jeu et entrez dans son mode sans fil", "Scegli il gioco ed entra nella sua modalit\u00e0 wireless", "\u30b2\u30fc\u30e0\u3092\u9078\u3093\u3067\u3001\u30ef\u30a4\u30e4\u30ec\u30b9\u30e2\u30fc\u30c9\u306b\u5165\u3063\u3066\u304f\u3060\u3055\u3044", "Escolha o jogo e entre no modo sem fio dele", "\u9009\u62e9\u6e38\u620f\u5e76\u8fdb\u5165\u5176\u65e0\u7ebf\u6a21\u5f0f");
            a("Sala de: ", "Room of: ", "Raum von: ", "Salle de : ", "Stanza di: ", "\u30eb\u30fc\u30e0\u306e\u4e3b:", "Sala de: ", "\u623f\u4e3b\uff1a");
            a("Jugadores conectados (", "Connected players (", "Verbundene Spieler (", "Joueurs connect\u00e9s (", "Giocatori connessi (", "\u63a5\u7d9a\u4e2d\u306e\u30d7\u30ec\u30a4\u30e4\u30fc(", "Jogadores conectados (", "\u5df2\u8fde\u63a5\u7684\u73a9\u5bb6 (");
            a(" (t\u00fa)", " (you)", " (du)", " (vous)", " (tu)", " (\u3042\u306a\u305f)", " (voc\u00ea)", " (\u4f60)");
            a(" \u2014 anfitri\u00f3n", " \u2014 host", " \u2014 Host", " \u2014 h\u00f4te", " \u2014 host", " \u2014 \u30db\u30b9\u30c8", " \u2014 anfitri\u00e3o", " \u2014 \u623f\u4e3b");
        }

        private static void load6() {
            a(" \u2014 conectando\u2026", " \u2014 connecting\u2026", " \u2014 verbinde\u2026", " \u2014 connexion\u2026", " \u2014 connessione\u2026", " \u2014 \u63a5\u7d9a\u4e2d\u2026", " \u2014 conectando\u2026", " \u2014 \u6b63\u5728\u8fde\u63a5\u2026");
            a(" se uni\u00f3 a la sala", " joined the room", " ist dem Raum beigetreten", " a rejoint la salle", " si \u00e8 unito alla stanza", " \u304c\u30eb\u30fc\u30e0\u306b\u53c2\u52a0\u3057\u307e\u3057\u305f", " entrou na sala", " \u52a0\u5165\u4e86\u623f\u95f4");
            a("Esperando datos de la sala\u2026", "Waiting for room data\u2026", "Warte auf Raumdaten\u2026", "En attente des donn\u00e9es de la salle\u2026", "In attesa dei dati della stanza\u2026", "\u30eb\u30fc\u30e0\u306e\u30c7\u30fc\u30bf\u3092\u5f85\u3063\u3066\u3044\u307e\u3059\u2026", "Aguardando dados da sala\u2026", "\u6b63\u5728\u7b49\u5f85\u623f\u95f4\u6570\u636e\u2026");
            a("Esperando a que se una alguien\u2026", "Waiting for someone to join\u2026", "Warte darauf, dass jemand beitritt\u2026", "En attente que quelqu'un rejoigne\u2026", "In attesa che qualcuno si unisca\u2026", "\u8ab0\u304b\u304c\u53c2\u52a0\u3059\u308b\u306e\u3092\u5f85\u3063\u3066\u3044\u307e\u3059\u2026", "Aguardando algu\u00e9m entrar\u2026", "\u6b63\u5728\u7b49\u5f85\u6709\u4eba\u52a0\u5165\u2026");
            a("(sin datos de la sala)", "(no room data)", "(keine Raumdaten)", "(aucune donn\u00e9e de salle)", "(nessun dato della stanza)", "(\u30eb\u30fc\u30e0\u306e\u30c7\u30fc\u30bf\u306a\u3057)", "(sem dados da sala)", "\uff08\u6ca1\u6709\u623f\u95f4\u6570\u636e\uff09");
            a("Cerrar sala", "Close room", "Raum schlie\u00dfen", "Fermer la salle", "Chiudi stanza", "\u30eb\u30fc\u30e0\u3092\u9589\u3058\u308b", "Fechar sala", "\u5173\u95ed\u623f\u95f4");
            a("Salir de la sala", "Leave room", "Raum verlassen", "Quitter la salle", "Esci dalla stanza", "\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa", "Sair da sala", "\u79bb\u5f00\u623f\u95f4");
            a("Saliste de la sala", "You left the room", "Du hast den Raum verlassen", "Vous avez quitt\u00e9 la salle", "Sei uscito dalla stanza", "\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa\u3057\u307e\u3057\u305f", "Voc\u00ea saiu da sala", "\u4f60\u5df2\u79bb\u5f00\u623f\u95f4");
            a("Sala cerrada", "Room closed", "Raum geschlossen", "Salle ferm\u00e9e", "Stanza chiusa", "\u30eb\u30fc\u30e0\u3092\u9589\u3058\u307e\u3057\u305f", "Sala fechada", "\u623f\u95f4\u5df2\u5173\u95ed");
            a("Cierra el juego primero y luego ", "Close the game first and then ", "Schlie\u00dfe zuerst das Spiel und dann ", "Fermez d'abord le jeu, puis ", "Chiudi prima il gioco e poi ", "\u5148\u306b\u30b2\u30fc\u30e0\u3092\u9589\u3058\u3066\u304b\u3089\u3001", "Feche o jogo primeiro e depois ", "\u8bf7\u5148\u5173\u95ed\u6e38\u620f\uff0c\u7136\u540e");
            a("sal de la sala.", "leave the room.", "verlasse den Raum.", "quittez la salle.", "esci dalla stanza.", "\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "saia da sala.", "\u79bb\u5f00\u623f\u95f4\u3002");
            a("cierra la sala.", "close the room.", "schlie\u00dfe den Raum.", "fermez la salle.", "chiudi la stanza.", "\u30eb\u30fc\u30e0\u3092\u9589\u3058\u3066\u304f\u3060\u3055\u3044\u3002", "feche a sala.", "\u5173\u95ed\u623f\u95f4\u3002");
            a("No se pudo ", "Could not ", "Es konnte nicht ", "Impossible de ", "Impossibile ", "\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f:", "N\u00e3o foi poss\u00edvel ", "\u65e0\u6cd5");
            a("salir de la sala", "leave the room", "den Raum verlassen werden", "quitter la salle", "uscire dalla stanza", "\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa", "sair da sala", "\u79bb\u5f00\u623f\u95f4");
            a("cerrar la sala", "close the room", "der Raum geschlossen werden", "fermer la salle", "chiudere la stanza", "\u30eb\u30fc\u30e0\u3092\u9589\u3058\u308b", "fechar a sala", "\u5173\u95ed\u623f\u95f4");
            a(" (c\u00f3digo ", " (code ", " (Code ", " (code ", " (codice ", " (\u30b3\u30fc\u30c9", " (c\u00f3digo ", " (\u4ee3\u7801 ");
            a("Elegir juego", "Choose game", "Spiel w\u00e4hlen", "Choisir un jeu", "Scegli gioco", "\u30b2\u30fc\u30e0\u3092\u9078\u3076", "Escolher jogo", "\u9009\u62e9\u6e38\u620f");
            a(" cre\u00f3 una sala. Cierra el juego para unirte.", " created a room. Close the game to join.", " hat einen Raum erstellt. Schlie\u00dfe das Spiel, um beizutreten.", " a cr\u00e9\u00e9 une salle. Fermez le jeu pour la rejoindre.", " ha creato una stanza. Chiudi il gioco per unirti.", " \u304c\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f\u3002\u53c2\u52a0\u3059\u308b\u306b\u306f\u30b2\u30fc\u30e0\u3092\u9589\u3058\u3066\u304f\u3060\u3055\u3044\u3002", " criou uma sala. Feche o jogo para entrar.", " \u521b\u5efa\u4e86\u623f\u95f4\u3002\u8bf7\u5173\u95ed\u6e38\u620f\u540e\u52a0\u5165\u3002");
            a("Est\u00e1 en tu misma red.", "It is on your same network.", "Er ist in deinem Netzwerk.", "Elle est sur votre m\u00eame r\u00e9seau.", "\u00c8 nella tua stessa rete.", "\u540c\u3058\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u4e0a\u306b\u3042\u308a\u307e\u3059\u3002", "Est\u00e1 na mesma rede que voc\u00ea.", "\u4e0e\u4f60\u5728\u540c\u4e00\u7f51\u7edc\u4e2d\u3002");
            a("No volver a mostrar este aviso", "Don't show this notice again", "Diesen Hinweis nicht mehr anzeigen", "Ne plus afficher cet avis", "Non mostrare pi\u00f9 questo avviso", "\u3053\u306e\u901a\u77e5\u3092\u4eca\u5f8c\u306f\u8868\u793a\u3057\u306a\u3044", "N\u00e3o mostrar este aviso novamente", "\u4e0d\u518d\u663e\u793a\u6b64\u63d0\u793a");
            a(" cre\u00f3 una sala", " created a room", " hat einen Raum erstellt", " a cr\u00e9\u00e9 une salle", " ha creato una stanza", " \u304c\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u307e\u3057\u305f", " criou uma sala", " \u521b\u5efa\u4e86\u623f\u95f4");
            a("Unirme", "Join", "Beitreten", "Rejoindre", "Unisciti", "\u53c2\u52a0\u3059\u308b", "Entrar", "\u52a0\u5165");
            a("Ya est\u00e1s en una sala. Sal de ella para buscar otra.", "You are already in a room. Leave it to look for another.", "Du bist bereits in einem Raum. Verlasse ihn, um nach einem anderen zu suchen.", "Vous \u00eates d\u00e9j\u00e0 dans une salle. Quittez-la pour en chercher une autre.", "Sei gi\u00e0 in una stanza. Esci per cercarne un'altra.", "\u3059\u3067\u306b\u30eb\u30fc\u30e0\u306b\u3044\u307e\u3059\u3002\u5225\u306e\u30eb\u30fc\u30e0\u3092\u63a2\u3059\u306b\u306f\u3001\u5148\u306b\u9000\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Voc\u00ea j\u00e1 est\u00e1 em uma sala. Saia dela para procurar outra.", "\u4f60\u5df2\u5728\u4e00\u4e2a\u623f\u95f4\u4e2d\u3002\u8bf7\u5148\u79bb\u5f00\uff0c\u518d\u67e5\u627e\u5176\u4ed6\u623f\u95f4\u3002");
            a("Buscando salas en tu red\u2026\n\n", "Looking for rooms on your network\u2026\n\n", "Suche nach R\u00e4umen in deinem Netzwerk\u2026\n\n", "Recherche de salles sur votre r\u00e9seau\u2026\n\n", "Ricerca di stanze nella tua rete\u2026\n\n", "\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u4e0a\u306e\u30eb\u30fc\u30e0\u3092\u691c\u7d22\u4e2d\u2026\n\n", "Procurando salas na sua rede\u2026\n\n", "\u6b63\u5728\u4f60\u7684\u7f51\u7edc\u4e2d\u67e5\u627e\u623f\u95f4\u2026\n\n");
            a("No se encontraron salas. Revisa que el otro jugador ya haya creado la sala y que los dos est\u00e9n en la misma red.\n\n", "No rooms were found. Check that the other player has already created the room and that both of you are on the same network.\n\n", "Es wurden keine R\u00e4ume gefunden. Pr\u00fcfe, ob der andere Spieler den Raum schon erstellt hat und ihr im selben Netzwerk seid.\n\n", "Aucune salle trouv\u00e9e. V\u00e9rifiez que l'autre joueur a d\u00e9j\u00e0 cr\u00e9\u00e9 la salle et que vous \u00eates tous les deux sur le m\u00eame r\u00e9seau.\n\n", "Non \u00e8 stata trovata nessuna stanza. Controlla che l'altro giocatore abbia gi\u00e0 creato la stanza e che siate nella stessa rete.\n\n", "\u30eb\u30fc\u30e0\u304c\u898b\u3064\u304b\u308a\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u76f8\u624b\u304c\u3059\u3067\u306b\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3057\u3066\u3044\u3066\u3001\u304a\u4e92\u3044\u304c\u540c\u3058\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u3044\u308b\u304b\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002\n\n", "Nenhuma sala encontrada. Verifique se o outro jogador j\u00e1 criou a sala e se os dois est\u00e3o na mesma rede.\n\n", "\u672a\u627e\u5230\u623f\u95f4\u3002\u8bf7\u786e\u8ba4\u53e6\u4e00\u4f4d\u73a9\u5bb6\u5df2\u7ecf\u521b\u5efa\u4e86\u623f\u95f4\uff0c\u5e76\u4e14\u4f60\u4eec\u5728\u540c\u4e00\u7f51\u7edc\u4e2d\u3002\n\n");
            a("Escribir IP", "Enter IP", "IP eingeben", "Saisir l'IP", "Scrivi IP", "IP\u3092\u5165\u529b", "Digitar IP", "\u8f93\u5165 IP");
            a("Elige una sala", "Choose a room", "W\u00e4hle einen Raum", "Choisissez une salle", "Scegli una stanza", "\u30eb\u30fc\u30e0\u3092\u9078\u3093\u3067\u304f\u3060\u3055\u3044", "Escolha uma sala", "\u9009\u62e9\u4e00\u4e2a\u623f\u95f4");
            a("Multijugador detenido.", "Multiplayer stopped.", "Mehrspieler beendet.", "Multijoueur arr\u00eat\u00e9.", "Multigiocatore interrotto.", "\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u3092\u505c\u6b62\u3057\u307e\u3057\u305f\u3002", "Multijogador parado.", "\u591a\u4eba\u8054\u673a\u5df2\u505c\u6b62\u3002");
            a("Cierra el juego primero y luego det\u00e9n el multijugador.", "Close the game first and then stop multiplayer.", "Schlie\u00dfe zuerst das Spiel und beende dann den Mehrspielermodus.", "Fermez d'abord le jeu, puis arr\u00eatez le multijoueur.", "Chiudi prima il gioco e poi interrompi il multigiocatore.", "\u5148\u306b\u30b2\u30fc\u30e0\u3092\u9589\u3058\u3066\u304b\u3089\u3001\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u3092\u505c\u6b62\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Feche o jogo primeiro e depois pare o multijogador.", "\u8bf7\u5148\u5173\u95ed\u6e38\u620f\uff0c\u7136\u540e\u518d\u505c\u6b62\u591a\u4eba\u8054\u673a\u3002");
            a("No se pudo detener (c\u00f3digo ", "Could not stop it (code ", "Das Beenden ist fehlgeschlagen (Code ", "Impossible de l'arr\u00eater (code ", "Impossibile interromperlo (codice ", "\u505c\u6b62\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f(\u30b3\u30fc\u30c9", "N\u00e3o foi poss\u00edvel parar (c\u00f3digo ", "\u65e0\u6cd5\u505c\u6b62 (\u4ee3\u7801 ");
            a("Permitir trucos en la sala", "Allow cheats in the room", "Cheats im Raum erlauben", "Autoriser les triches dans la salle", "Consenti i trucchi nella stanza", "\u30eb\u30fc\u30e0\u5185\u306e\u30c1\u30fc\u30c8\u3092\u8a31\u53ef", "Permitir truques na sala", "\u5141\u8bb8\u623f\u95f4\u5185\u4f7f\u7528\u91d1\u624b\u6307");
            a("Todos los jugadores de la sala podr\u00e1n usar trucos, y se avisa a los invitados.\n\nPonte de acuerdo con ellos antes. En juegos que intercambian datos en casi cada fotograma, como Mario Kart DS, los trucos pueden desincronizar o cerrar la partida.\n\nLos estados guardados siguen bloqueados y esto no vale para WFC online.", "All players in the room will be able to use cheats, and the guests are notified.\n\nAgree with them first. In games that exchange data almost every frame, like Mario Kart DS, cheats can desync or end the match.\n\nSave states remain blocked and this does not apply to online WFC.", "Alle Spieler im Raum k\u00f6nnen Cheats verwenden, und die G\u00e4ste werden benachrichtigt.\n\nSprich dich vorher mit ihnen ab. In Spielen, die fast in jedem Frame Daten austauschen, wie Mario Kart DS, k\u00f6nnen Cheats das Spiel desynchronisieren oder beenden.\n\nSavestates bleiben gesperrt und das gilt nicht f\u00fcr Online-WFC.", "Tous les joueurs de la salle pourront utiliser des triches, et les invit\u00e9s sont pr\u00e9venus.\n\nMettez-vous d'accord avec eux avant. Dans les jeux qui \u00e9changent des donn\u00e9es presque \u00e0 chaque image, comme Mario Kart DS, les triches peuvent d\u00e9synchroniser ou interrompre la partie.\n\nLes sauvegardes d'\u00e9tat restent bloqu\u00e9es et cela ne s'applique pas \u00e0 WFC en ligne.", "Tutti i giocatori della stanza potranno usare i trucchi e gli ospiti vengono avvisati.\n\nMettiti d'accordo con loro prima. Nei giochi che scambiano dati quasi a ogni fotogramma, come Mario Kart DS, i trucchi possono desincronizzare o chiudere la partita.\n\nI salvataggi di stato restano bloccati e questo non vale per il WFC online.", "\u30eb\u30fc\u30e0\u306e\u5168\u30d7\u30ec\u30a4\u30e4\u30fc\u304c\u30c1\u30fc\u30c8\u3092\u4f7f\u3048\u308b\u3088\u3046\u306b\u306a\u308a\u3001\u30b2\u30b9\u30c8\u306b\u306f\u901a\u77e5\u3055\u308c\u307e\u3059\u3002\n\n\u4e8b\u524d\u306b\u5168\u54e1\u3067\u8a71\u3057\u5408\u3063\u3066\u304f\u3060\u3055\u3044\u3002\u30de\u30ea\u30aa\u30ab\u30fc\u30c8DS\u306e\u3088\u3046\u306b\u3001\u307b\u307c\u6bce\u30d5\u30ec\u30fc\u30e0\u30c7\u30fc\u30bf\u3092\u3084\u308a\u53d6\u308a\u3059\u308b\u30b2\u30fc\u30e0\u3067\u306f\u3001\u30c1\u30fc\u30c8\u306b\u3088\u3063\u3066\u540c\u671f\u304c\u305a\u308c\u305f\u308a\u3001\u5bfe\u6226\u304c\u7d42\u4e86\u3057\u305f\u308a\u3059\u308b\u3053\u3068\u304c\u3042\u308a\u307e\u3059\u3002\n\n\u30b9\u30c6\u30fc\u30c8\u30bb\u30fc\u30d6\u306f\u5f15\u304d\u7d9a\u304d\u7981\u6b62\u3067\u3001\u30aa\u30f3\u30e9\u30a4\u30f3WFC\u306b\u306f\u9069\u7528\u3055\u308c\u307e\u305b\u3093\u3002", "Todos os jogadores da sala poder\u00e3o usar truques, e os convidados s\u00e3o avisados.\n\nCombine com eles antes. Em jogos que trocam dados quase a cada quadro, como Mario Kart DS, os truques podem dessincronizar ou encerrar a partida.\n\nOs estados salvos continuam bloqueados e isto n\u00e3o vale para o WFC online.", "\u623f\u95f4\u5185\u7684\u6240\u6709\u73a9\u5bb6\u90fd\u5c06\u53ef\u4ee5\u4f7f\u7528\u91d1\u624b\u6307\uff0c\u5e76\u4e14\u4f1a\u901a\u77e5\u5176\u4ed6\u52a0\u5165\u8005\u3002\n\n\u8bf7\u4e8b\u5148\u4e0e\u4ed6\u4eec\u5546\u91cf\u597d\u3002\u5728\u51e0\u4e4e\u6bcf\u4e00\u5e27\u90fd\u8981\u4ea4\u6362\u6570\u636e\u7684\u6e38\u620f\u4e2d\uff08\u4f8b\u5982 Mario Kart DS\uff09\uff0c\u91d1\u624b\u6307\u53ef\u80fd\u5bfc\u81f4\u4e0d\u540c\u6b65\u6216\u4f7f\u5bf9\u6218\u4e2d\u65ad\u3002\n\n\u5373\u65f6\u5b58\u6863\u4ecd\u7136\u4fdd\u6301\u7981\u7528\uff0c\u5e76\u4e14\u6b64\u8bbe\u7f6e\u4e0d\u9002\u7528\u4e8e\u5728\u7ebf WFC\u3002");
            a("Permitir", "Allow", "Erlauben", "Autoriser", "Consenti", "\u8a31\u53ef\u3059\u308b", "Permitir", "\u5141\u8bb8");
            a("Trucos permitidos en la sala", "Cheats allowed in the room", "Cheats im Raum erlaubt", "Triches autoris\u00e9es dans la salle", "Trucchi consentiti nella stanza", "\u30eb\u30fc\u30e0\u5185\u306e\u30c1\u30fc\u30c8\u3092\u8a31\u53ef\u3057\u307e\u3057\u305f", "Truques permitidos na sala", "\u623f\u95f4\u5185\u5df2\u5141\u8bb8\u91d1\u624b\u6307");
            a("Ese estado es anterior a tu partida en l\u00ednea y no se puede cargar", "That state is older than your online session and cannot be loaded", "Dieser Spielstand ist \u00e4lter als deine Online-Sitzung und kann nicht geladen werden", "Cette sauvegarde est ant\u00e9rieure \u00e0 votre partie en ligne et ne peut pas \u00eatre charg\u00e9e", "Questo stato \u00e8 precedente alla tua partita online e non pu\u00f2 essere caricato", "\u3053\u306e\u30b9\u30c6\u30fc\u30c8\u306f\u30aa\u30f3\u30e9\u30a4\u30f3\u30d7\u30ec\u30a4\u3088\u308a\u524d\u306e\u3082\u306e\u306a\u306e\u3067\u8aad\u307f\u8fbc\u3081\u307e\u305b\u3093", "Esse estado \u00e9 anterior \u00e0 sua partida online e n\u00e3o pode ser carregado", "\u8be5\u5373\u65f6\u5b58\u6863\u65e9\u4e8e\u60a8\u7684\u8054\u673a\u6e38\u620f\uff0c\u65e0\u6cd5\u8bfb\u53d6");
            a("Trucos bloqueados en la sala", "Cheats blocked in the room", "Cheats im Raum gesperrt", "Triches bloqu\u00e9es dans la salle", "Trucchi bloccati nella stanza", "\u30eb\u30fc\u30e0\u5185\u306e\u30c1\u30fc\u30c8\u3092\u7981\u6b62\u3057\u307e\u3057\u305f", "Truques bloqueados na sala", "\u623f\u95f4\u5185\u5df2\u7981\u6b62\u91d1\u624b\u6307");
            a("Multijugador: ", "Multiplayer: ", "Mehrspieler: ", "Multijoueur : ", "Multigiocatore: ", "\u30de\u30eb\u30c1\u30d7\u30ec\u30a4:", "Multijogador: ", "\u591a\u4eba\u8054\u673a\uff1a");
            a("\nTu nombre: ", "\nYour name: ", "\nDein Name: ", "\nVotre nom : ", "\nIl tuo nome: ", "\n\u540d\u524d:", "\nSeu nome: ", "\n\u4f60\u7684\u540d\u5b57\uff1a");
            a("(sin red)", "(no network)", "(kein Netzwerk)", "(aucun r\u00e9seau)", "(nessuna rete)", "(\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306a\u3057)", "(sem rede)", "\uff08\u65e0\u7f51\u7edc\uff09");
            a("\n\nIMPORTANTE: todos los jugadores deben tener la misma ROM.", "\n\nIMPORTANT: all players must have the same ROM.", "\n\nWICHTIG: Alle Spieler m\u00fcssen dieselbe ROM haben.", "\n\nIMPORTANT : tous les joueurs doivent avoir la m\u00eame ROM.", "\n\nIMPORTANTE: tutti i giocatori devono avere la stessa ROM.", "\n\n\u91cd\u8981:\u5168\u30d7\u30ec\u30a4\u30e4\u30fc\u304c\u540c\u3058ROM\u3092\u6301\u3063\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002", "\n\nIMPORTANTE: todos os jogadores devem ter a mesma ROM.", "\n\n\u91cd\u8981\uff1a\u6240\u6709\u73a9\u5bb6\u5fc5\u987b\u4f7f\u7528\u76f8\u540c\u7684 ROM\u3002");
            a("Hay un juego abierto. \u00c1brelo despu\u00e9s de crear o unirte a la sala.", "A game is open. Open it after creating or joining the room.", "Ein Spiel ist ge\u00f6ffnet. \u00d6ffne es, nachdem du den Raum erstellt hast oder beigetreten bist.", "Un jeu est ouvert. Ouvrez-le apr\u00e8s avoir cr\u00e9\u00e9 ou rejoint la salle.", "C'\u00e8 un gioco aperto. Aprilo dopo aver creato la stanza o esserti unito.", "\u30b2\u30fc\u30e0\u304c\u8d77\u52d5\u4e2d\u3067\u3059\u3002\u30eb\u30fc\u30e0\u3092\u4f5c\u6210\u3059\u308b\u304b\u53c2\u52a0\u3057\u3066\u304b\u3089\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002", "H\u00e1 um jogo aberto. Abra-o depois de criar a sala ou entrar nela.", "\u6709\u6e38\u620f\u6b63\u5728\u8fd0\u884c\u3002\u8bf7\u5728\u521b\u5efa\u6216\u52a0\u5165\u623f\u95f4\u4e4b\u540e\u518d\u6253\u5f00\u6e38\u620f\u3002");
            a("No se encontr\u00f3 una red Wi-Fi v\u00e1lida o la direcci\u00f3n IP es incorrecta.", "No valid Wi-Fi network was found or the IP address is wrong.", "Es wurde kein g\u00fcltiges WLAN gefunden oder die IP-Adresse ist falsch.", "Aucun r\u00e9seau Wi-Fi valide n'a \u00e9t\u00e9 trouv\u00e9 ou l'adresse IP est incorrecte.", "Non \u00e8 stata trovata una rete Wi-Fi valida oppure l'indirizzo IP non \u00e8 corretto.", "\u6709\u52b9\u306aWi-Fi\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u304c\u898b\u3064\u304b\u3089\u306a\u3044\u304b\u3001IP\u30a2\u30c9\u30ec\u30b9\u304c\u6b63\u3057\u304f\u3042\u308a\u307e\u305b\u3093\u3002", "Nenhuma rede Wi-Fi v\u00e1lida foi encontrada ou o endere\u00e7o IP est\u00e1 incorreto.", "\u672a\u627e\u5230\u6709\u6548\u7684 Wi-Fi \u7f51\u7edc\uff0c\u6216\u8005 IP \u5730\u5740\u4e0d\u6b63\u786e\u3002");
            a("El anfitri\u00f3n no respondi\u00f3.\n\n\u2022 Comprueba que la sala siga abierta en el otro tel\u00e9fono.\n\u2022 Usa la IP del anfitri\u00f3n, no la de este tel\u00e9fono.\n\u2022 Ambos deben estar en la misma Wi-Fi, sin VPN ni datos m\u00f3viles.\n\u2022 Si el router tiene \"aislamiento de clientes\", desact\u00edvalo.", "The host did not respond.\n\n\u2022 Check that the room is still open on the other phone.\n\u2022 Use the host's IP, not this phone's.\n\u2022 Both must be on the same Wi-Fi, without VPN or mobile data.\n\u2022 If the router has \"client isolation\", turn it off.", "Der Host hat nicht geantwortet.\n\n\u2022 Pr\u00fcfe, ob der Raum auf dem anderen Telefon noch offen ist.\n\u2022 Nutze die IP des Hosts, nicht die dieses Telefons.\n\u2022 Beide m\u00fcssen im selben WLAN sein, ohne VPN und ohne mobile Daten.\n\u2022 Hat der Router eine \u201eClient-Isolierung\u201c, schalte sie aus.", "L'h\u00f4te n'a pas r\u00e9pondu.\n\n\u2022 V\u00e9rifiez que la salle est toujours ouverte sur l'autre t\u00e9l\u00e9phone.\n\u2022 Utilisez l'IP de l'h\u00f4te, pas celle de ce t\u00e9l\u00e9phone.\n\u2022 Les deux doivent \u00eatre sur le m\u00eame Wi-Fi, sans VPN ni donn\u00e9es mobiles.\n\u2022 Si le routeur a l'\u00ab isolation des clients \u00bb, d\u00e9sactivez-la.", "L'host non ha risposto.\n\n\u2022 Controlla che la stanza sia ancora aperta sull'altro telefono.\n\u2022 Usa l'IP dell'host, non quello di questo telefono.\n\u2022 Entrambi devono essere sullo stesso Wi-Fi, senza VPN n\u00e9 dati mobili.\n\u2022 Se il router ha l'\"isolamento dei client\", disattivalo.", "\u30db\u30b9\u30c8\u304c\u5fdc\u7b54\u3057\u307e\u305b\u3093\u3067\u3057\u305f\u3002\n\n\u2022 \u76f8\u624b\u306e\u30b9\u30de\u30db\u3067\u30eb\u30fc\u30e0\u304c\u307e\u3060\u958b\u3044\u3066\u3044\u308b\u304b\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002\n\u2022 \u3053\u306e\u30b9\u30de\u30db\u306eIP\u3067\u306f\u306a\u304f\u3001\u30db\u30b9\u30c8\u306eIP\u3092\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002\n\u2022 \u4e21\u65b9\u304c\u540c\u3058Wi-Fi\u306b\u3044\u3066\u3001VPN\u3084\u30e2\u30d0\u30a4\u30eb\u30c7\u30fc\u30bf\u306f\u4f7f\u308f\u306a\u3044\u3067\u304f\u3060\u3055\u3044\u3002\n\u2022 \u30eb\u30fc\u30bf\u30fc\u306b\u300c\u30af\u30e9\u30a4\u30a2\u30f3\u30c8\u5206\u96e2\u300d\u304c\u3042\u308b\u5834\u5408\u306f\u3001\u30aa\u30d5\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "O anfitri\u00e3o n\u00e3o respondeu.\n\n\u2022 Verifique se a sala continua aberta no outro celular.\n\u2022 Use o IP do anfitri\u00e3o, n\u00e3o o deste celular.\n\u2022 Os dois devem estar no mesmo Wi-Fi, sem VPN nem dados m\u00f3veis.\n\u2022 Se o roteador tiver \"isolamento de clientes\", desative-o.", "\u623f\u4e3b\u6ca1\u6709\u54cd\u5e94\u3002\n\n\u2022 \u8bf7\u786e\u8ba4\u623f\u95f4\u5728\u5bf9\u65b9\u624b\u673a\u4e0a\u4ecd\u7136\u5f00\u7740\u3002\n\u2022 \u8bf7\u4f7f\u7528\u623f\u4e3b\u7684 IP\uff0c\u800c\u4e0d\u662f\u8fd9\u90e8\u624b\u673a\u7684 IP\u3002\n\u2022 \u53cc\u65b9\u5fc5\u987b\u8fde\u63a5\u540c\u4e00\u4e2a Wi-Fi\uff0c\u4e0d\u80fd\u4f7f\u7528 VPN \u6216\u79fb\u52a8\u6570\u636e\u3002\n\u2022 \u5982\u679c\u8def\u7531\u5668\u5f00\u542f\u4e86\u201c\u5ba2\u6237\u7aef\u9694\u79bb\u201d\uff08AP \u9694\u79bb\uff09\uff0c\u8bf7\u5c06\u5176\u5173\u95ed\u3002");
            a("No se pudo abrir la sala. Revisa que ambos dispositivos est\u00e9n en la misma red.", "Could not open the room. Check that both devices are on the same network.", "Der Raum konnte nicht ge\u00f6ffnet werden. Pr\u00fcfe, ob beide Ger\u00e4te im selben Netzwerk sind.", "Impossible d'ouvrir la salle. V\u00e9rifiez que les deux appareils sont sur le m\u00eame r\u00e9seau.", "Impossibile aprire la stanza. Controlla che entrambi i dispositivi siano nella stessa rete.", "\u30eb\u30fc\u30e0\u3092\u958b\u3051\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u4e21\u65b9\u306e\u7aef\u672b\u304c\u540c\u3058\u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u3044\u308b\u304b\u78ba\u8a8d\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "N\u00e3o foi poss\u00edvel abrir a sala. Verifique se os dois dispositivos est\u00e3o na mesma rede.", "\u65e0\u6cd5\u6253\u5f00\u623f\u95f4\u3002\u8bf7\u786e\u8ba4\u4e24\u53f0\u8bbe\u5907\u5728\u540c\u4e00\u7f51\u7edc\u4e2d\u3002");
            a("\n\nDetalles t\u00e9cnicos (c\u00f3digo ", "\n\nTechnical details (code ", "\n\nTechnische Details (Code ", "\n\nD\u00e9tails techniques (code ", "\n\nDettagli tecnici (codice ", "\n\n\u6280\u8853\u7684\u306a\u8a73\u7d30(\u30b3\u30fc\u30c9", "\n\nDetalhes t\u00e9cnicos (c\u00f3digo ", "\n\n\u6280\u672f\u8be6\u60c5 (\u4ee3\u7801 ");
            a("Se desconectar\u00e1 a todos los jugadores.", "All players will be disconnected.", "Alle Spieler werden getrennt.", "Tous les joueurs seront d\u00e9connect\u00e9s.", "Tutti i giocatori verranno disconnessi.", "\u5168\u30d7\u30ec\u30a4\u30e4\u30fc\u306e\u63a5\u7d9a\u304c\u5207\u65ad\u3055\u308c\u307e\u3059\u3002", "Todos os jogadores ser\u00e3o desconectados.", "\u6240\u6709\u73a9\u5bb6\u90fd\u4f1a\u88ab\u65ad\u5f00\u8fde\u63a5\u3002");
            a("Dejar\u00e1s de jugar con los dem\u00e1s.", "You will stop playing with the others.", "Du spielst dann nicht mehr mit den anderen.", "Vous ne jouerez plus avec les autres.", "Smetterai di giocare con gli altri.", "\u4ed6\u306e\u30d7\u30ec\u30a4\u30e4\u30fc\u3068\u306e\u5bfe\u6226\u304c\u7d42\u4e86\u3057\u307e\u3059\u3002", "Voc\u00ea deixar\u00e1 de jogar com os outros.", "\u4f60\u5c06\u65e0\u6cd5\u518d\u4e0e\u5176\u4ed6\u73a9\u5bb6\u4e00\u8d77\u6e38\u73a9\u3002");
            a("Toca a quien quieras expulsar", "Tap the player you want to kick", "Tippe auf den Spieler, den du entfernen m\u00f6chtest", "Touchez le joueur \u00e0 expulser", "Tocca chi vuoi espellere", "\u9000\u51fa\u3055\u305b\u305f\u3044\u30d7\u30ec\u30a4\u30e4\u30fc\u3092\u30bf\u30c3\u30d7\u3057\u3066\u304f\u3060\u3055\u3044", "Toque em quem voc\u00ea quer expulsar", "\u70b9\u51fb\u4f60\u60f3\u8e22\u51fa\u7684\u73a9\u5bb6");
            a("\u00bfExpulsar a ", "Kick ", "Entfernen: ", "Expulser ", "Espellere ", "\u9000\u51fa\u3055\u305b\u307e\u3059\u304b:", "Expulsar ", "\u8981\u8e22\u51fa ");
            a("Expulsar", "Kick", "Entfernen", "Expulser", "Espelli", "\u9000\u51fa\u3055\u305b\u308b", "Expulsar", "\u8e22\u51fa");
            a(" fue expulsado", " was kicked", " wurde entfernt", " a \u00e9t\u00e9 expuls\u00e9", " \u00e8 stato espulso", " \u3092\u9000\u51fa\u3055\u305b\u307e\u3057\u305f", " foi expulso", " \u5df2\u88ab\u8e22\u51fa");
            a("No se pudo expulsar", "Could not kick the player", "Der Spieler konnte nicht entfernt werden", "Impossible d'expulser le joueur", "Impossibile espellere il giocatore", "\u9000\u51fa\u3055\u305b\u3089\u308c\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel expulsar", "\u65e0\u6cd5\u8e22\u51fa");
            a("Saliste de la sala: el anfitri\u00f3n la cerr\u00f3, te expuls\u00f3 o se perdi\u00f3 la conexi\u00f3n", "You left the room: the host closed it, kicked you or the connection was lost", "Du hast den Raum verlassen: Der Host hat ihn geschlossen, dich entfernt oder die Verbindung ging verloren", "Vous avez quitt\u00e9 la salle : l'h\u00f4te l'a ferm\u00e9e, vous a expuls\u00e9 ou la connexion a \u00e9t\u00e9 perdue", "Sei uscito dalla stanza: l'host l'ha chiusa, ti ha espulso o si \u00e8 persa la connessione", "\u30eb\u30fc\u30e0\u304b\u3089\u9000\u51fa\u3057\u307e\u3057\u305f:\u30db\u30b9\u30c8\u304c\u30eb\u30fc\u30e0\u3092\u9589\u3058\u305f\u304b\u3001\u3042\u306a\u305f\u3092\u9000\u51fa\u3055\u305b\u305f\u304b\u3001\u63a5\u7d9a\u304c\u5207\u308c\u307e\u3057\u305f", "Voc\u00ea saiu da sala: o anfitri\u00e3o a fechou, expulsou voc\u00ea ou a conex\u00e3o foi perdida", "\u4f60\u5df2\u79bb\u5f00\u623f\u95f4\uff1a\u623f\u4e3b\u5173\u95ed\u4e86\u623f\u95f4\u3001\u5c06\u4f60\u8e22\u51fa\uff0c\u6216\u8fde\u63a5\u5df2\u4e2d\u65ad");
            a("Los trucos est\u00e1n desactivados en multijugador Wi-Fi", "Cheats are turned off in Wi-Fi multiplayer", "Cheats sind im WLAN-Mehrspielermodus ausgeschaltet", "Les triches sont d\u00e9sactiv\u00e9es en multijoueur Wi-Fi", "I trucchi sono disattivati nel multigiocatore Wi-Fi", "Wi-Fi\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u4e2d\u306f\u3001\u30c1\u30fc\u30c8\u306f\u7121\u52b9\u3067\u3059", "Os truques est\u00e3o desativados no multijogador Wi-Fi", "Wi-Fi \u591a\u4eba\u8054\u673a\u65f6\uff0c\u91d1\u624b\u6307\u5df2\u5173\u95ed");
            a("\nEl m\u00e1s lento: ", "\nThe slowest: ", "\nDer Langsamste: ", "\nLe plus lent : ", "\nIl pi\u00f9 lento: ", "\n\u6700\u3082\u9045\u3044\u63a5\u7d9a:", "\nO mais lento: ", "\n\u6700\u6162\u7684\uff1a");
            a("T\u00fa: ", "You: ", "Du: ", "Vous : ", "Tu: ", "\u3042\u306a\u305f:", "Voc\u00ea: ", "\u4f60\uff1a");
            a("t\u00fa", "you", "du", "vous", "tu", "\u3042\u306a\u305f", "voc\u00ea", "\u4f60");
            a("\u2630 Chat de la sala", "\u2630 Room chat", "\u2630 Raum-Chat", "\u2630 Chat de la salle", "\u2630 Chat della stanza", "\u2630 \u30eb\u30fc\u30e0\u30c1\u30e3\u30c3\u30c8", "\u2630 Chat da sala", "\u2630 \u623f\u95f4\u804a\u5929");
            a("Escribe un mensaje", "Type a message", "Nachricht eingeben", "\u00c9crivez un message", "Scrivi un messaggio", "\u30e1\u30c3\u30bb\u30fc\u30b8\u3092\u5165\u529b", "Digite uma mensagem", "\u8f93\u5165\u6d88\u606f");
            a("Enviar", "Send", "Senden", "Envoyer", "Invia", "\u9001\u4fe1", "Enviar", "\u53d1\u9001");
            a("\u2630 Chat \u00b7 ", "\u2630 Chat \u00b7 ", "\u2630 Chat \u00b7 ", "\u2630 Chat \u00b7 ", "\u2630 Chat \u00b7 ", "\u2630 \u30c1\u30e3\u30c3\u30c8 \u00b7 ", "\u2630 Chat \u00b7 ", "\u2630 \u804a\u5929 \u00b7 ");
        }

        private static void load32() {
            a("Servidor WFC (32 bits)", "WFC server (32-bit)", "WFC-Server (32 Bit)", "Serveur WFC (32 bits)", "Server WFC (32 bit)", "WFC\u30b5\u30fc\u30d0\u30fc\uff0832\u30d3\u30c3\u30c8\uff09", "Servidor WFC (32 bits)", "WFC \u670d\u52a1\u5668\uff0832 \u4f4d\uff09");
            a("Guardado. Cierra el emulador por completo y \u00e1brelo de nuevo. Deja el DNS del juego en autom\u00e1tico.", "Saved. Close the emulator completely and open it again. Leave the game\u2019s DNS on automatic.", "Gespeichert. Schlie\u00dfe den Emulator vollst\u00e4ndig und \u00f6ffne ihn erneut. Lass den DNS im Spiel auf automatisch.", "Enregistr\u00e9. Fermez compl\u00e8tement l\u2019\u00e9mulateur puis rouvrez-le. Laissez le DNS du jeu en automatique.", "Salvato. Chiudi completamente l\u2019emulatore e riaprilo. Lascia il DNS del gioco su automatico.", "\u4fdd\u5b58\u3057\u307e\u3057\u305f\u3002\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u5b8c\u5168\u306b\u7d42\u4e86\u3057\u3066\u3001\u3082\u3046\u4e00\u5ea6\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002\u30b2\u30fc\u30e0\u306eDNS\u306f\u81ea\u52d5\u306e\u307e\u307e\u306b\u3057\u3066\u304f\u3060\u3055\u3044\u3002", "Salvo. Feche o emulador completamente e abra de novo. Deixe o DNS do jogo em autom\u00e1tico.", "\u5df2\u4fdd\u5b58\u3002\u8bf7\u5b8c\u5168\u5173\u95ed\u6a21\u62df\u5668\u540e\u91cd\u65b0\u6253\u5f00\u3002\u6e38\u620f\u5185\u7684 DNS \u4fdd\u6301\u81ea\u52a8\u3002");
            a("No se pudo guardar el servidor", "Could not save the server", "Server konnte nicht gespeichert werden", "Impossible d\u2019enregistrer le serveur", "Impossibile salvare il server", "\u30b5\u30fc\u30d0\u30fc\u3092\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel salvar o servidor", "\u65e0\u6cd5\u4fdd\u5b58\u670d\u52a1\u5668");
            a("Las instancias requieren Android 7.0 o superior", "Instances require Android 7.0 or later", "Instanzen erfordern Android 7.0 oder neuer", "Les instances n\u00e9cessitent Android 7.0 ou plus r\u00e9cent", "Le istanze richiedono Android 7.0 o successivo", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u306b\u306fAndroid 7.0\u4ee5\u964d\u304c\u5fc5\u8981\u3067\u3059", "As inst\u00e2ncias exigem Android 7.0 ou superior", "\u591a\u5f00\u5b9e\u4f8b\u9700\u8981 Android 7.0 \u6216\u66f4\u9ad8\u7248\u672c");
            a("Abre una segunda copia del emulador, independiente de esta, para cargar otro juego. En 32 bits las dos instancias no se conectan entre s\u00ed (no hay conexi\u00f3n local).", "Opens a second copy of the emulator, separate from this one, to load another game. On 32-bit the two instances do not connect to each other (no local wireless).", "\u00d6ffnet eine zweite, unabh\u00e4ngige Kopie des Emulators f\u00fcr ein anderes Spiel. Mit 32 Bit verbinden sich die beiden Instanzen nicht (keine lokale Verbindung).", "Ouvre une seconde copie ind\u00e9pendante de l\u2019\u00e9mulateur pour charger un autre jeu. En 32 bits, les deux instances ne se connectent pas entre elles (pas de connexion locale).", "Apre una seconda copia indipendente dell\u2019emulatore per caricare un altro gioco. A 32 bit le due istanze non si collegano tra loro (nessuna connessione locale).", "\u5225\u306e\u30b2\u30fc\u30e0\u3092\u8aad\u307f\u8fbc\u3080\u305f\u3081\u306b\u3001\u72ec\u7acb\u3057\u305f2\u3064\u76ee\u306e\u30a8\u30df\u30e5\u30ec\u30fc\u30bf\u30fc\u3092\u958b\u304d\u307e\u3059\u300232\u30d3\u30c3\u30c8\u3067\u306f2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u306f\u4e92\u3044\u306b\u63a5\u7d9a\u3067\u304d\u307e\u305b\u3093\uff08\u30ed\u30fc\u30ab\u30eb\u901a\u4fe1\u306a\u3057\uff09\u3002", "Abre uma segunda c\u00f3pia independente do emulador para carregar outro jogo. Em 32 bits, as duas inst\u00e2ncias n\u00e3o se conectam entre si (sem conex\u00e3o local).", "\u6253\u5f00\u6a21\u62df\u5668\u7684\u7b2c\u4e8c\u4e2a\u72ec\u7acb\u526f\u672c\u4ee5\u8f7d\u5165\u53e6\u4e00\u4e2a\u6e38\u620f\u300232 \u4f4d\u7248\u672c\u4e2d\u4e24\u4e2a\u5b9e\u4f8b\u65e0\u6cd5\u4e92\u76f8\u8fde\u63a5\uff08\u6ca1\u6709\u672c\u5730\u8054\u673a\uff09\u3002");
        }

        private static void load8() {
            a("Este usuario usa una carpeta externa antigua (%s) que DraStic ya no admite. Copia su contenido a tu carpeta actual DraStic/users/%s y pulsa «Continuar». Si no quieres copiar los datos, pulsa «Continuar» para usar la carpeta tal cual.", "This user is using a legacy external directory %s which is no longer supported or accessible by DraStic. Please copy the contents of it to your current system DraStic/users/%s directory, and select 'Continue' when done to complete the migration. If you do not want to copy the data, select 'Continue' now to use the folder as-is.", "Dieser Benutzer verwendet einen alten externen Ordner (%s), der nicht mehr unterstützt wird. Kopiere den Inhalt nach DraStic/users/%s und wähle „Continue“. Ohne Kopie wird der Ordner unverändert verwendet.", "Cet utilisateur emploie un ancien dossier externe (%s) qui n’est plus pris en charge. Copiez son contenu vers DraStic/users/%s puis choisissez « Continue ». Sans copie, le dossier est utilisé tel quel.", "Questo utente usa una vecchia cartella esterna (%s) non più supportata. Copia il contenuto in DraStic/users/%s e scegli «Continue». Senza copia, la cartella viene usata così com’è.", "このユーザーは非対応の古い外部フォルダ（%s）を使用しています。内容を DraStic/users/%s にコピーして「Continue」を選んでください。コピーしない場合はそのまま使用します。", "Este usuário usa uma pasta externa antiga (%s) que não é mais compatível. Copie o conteúdo para DraStic/users/%s e toque em “Continue”. Sem copiar, a pasta é usada como está.", "此用户使用的旧外部文件夹（%s）已不再受支持。请将内容复制到 DraStic/users/%s 后选择“Continue”。若不复制，将按原样使用该文件夹。");
            a("DraStic no puede acceder a su carpeta del sistema. Se cambiará de %s a %s.", "DraStic can no access its system directory. It will be reset from %s to %s.", "DraStic kann nicht auf den Systemordner zugreifen. Er wird von %s auf %s zurückgesetzt.", "DraStic n’accède pas à son dossier système. Il passera de %s à %s.", "DraStic non può accedere alla cartella di sistema. Passerà da %s a %s.", "システムフォルダにアクセスできません。%s から %s に戻します。", "O DraStic não acessa a pasta do sistema. Ela mudará de %s para %s.", "DraStic 无法访问系统文件夹，将从 %s 重置为 %s。");
            a("DraStic ya no puede usar otra carpeta del sistema en KitKat. Se cambiará de %s a %s.", "DraStic can no longer use an alternate system directory on KitKat. It will be reset from %s to %s.", "Unter KitKat ist kein anderer Systemordner mehr möglich. Zurückgesetzt von %s auf %s.", "Sous KitKat, un autre dossier système n’est plus possible. Passage de %s à %s.", "Su KitKat non è più possibile un’altra cartella di sistema. Passerà da %s a %s.", "KitKatでは別のシステムフォルダを使えません。%s から %s に戻します。", "No KitKat não é mais possível usar outra pasta do sistema. Mudará de %s para %s.", "KitKat 上无法再使用其他系统文件夹，将从 %s 重置为 %s。");
            a("La nueva carpeta del sistema no es accesible; se sigue usando la anterior.", "Newly selected system directory is inaccessible; Using the old one;", "Der neue Systemordner ist nicht zugänglich; der alte wird weiter verwendet.", "Le nouveau dossier système est inaccessible ; l’ancien est conservé.", "La nuova cartella di sistema è inaccessibile; si usa la precedente.", "新しいシステムフォルダにアクセスできないため、以前のものを使用します。", "A nova pasta do sistema está inacessível; a anterior será usada.", "无法访问新的系统文件夹，继续使用原文件夹。");
            a("Por actualizaciones de Android, tu carpeta de datos de DraStic no está disponible y hay que elegirla de nuevo. ¿Elegirla ahora o usar la externa predeterminada?", "Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default external?", "Durch Android-Updates ist dein DraStic-Datenordner nicht verfügbar. Jetzt neu wählen oder den externen Standardordner nutzen?", "À cause d’une mise à jour d’Android, votre dossier de données est indisponible. Le choisir maintenant ou utiliser l’externe par défaut ?", "Per gli aggiornamenti di Android la cartella dati non è disponibile. Sceglierla ora o usare quella esterna predefinita?", "Androidの更新によりデータフォルダが使えません。今選び直すか、既定の外部フォルダを使いますか？", "Por atualizações do Android, sua pasta de dados está indisponível. Escolher agora ou usar a externa padrão?", "由于 Android 系统更新，数据文件夹不可用。现在重新选择，还是使用默认外部文件夹？");
            a("Por actualizaciones de Android, tu carpeta de datos de DraStic no está disponible y hay que elegirla de nuevo. ¿Elegirla ahora o usar la interna predeterminada?", "Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default internal?", "Durch Android-Updates ist dein DraStic-Datenordner nicht verfügbar. Jetzt neu wählen oder den internen Standardordner nutzen?", "À cause d’une mise à jour d’Android, votre dossier de données est indisponible. Le choisir maintenant ou utiliser l’interne par défaut ?", "Per gli aggiornamenti di Android la cartella dati non è disponibile. Sceglierla ora o usare quella interna predefinita?", "Androidの更新によりデータフォルダが使えません。今選び直すか、既定の内部フォルダを使いますか？", "Por atualizações do Android, sua pasta de dados está indisponível. Escolher agora ou usar a interna padrão?", "由于 Android 系统更新，数据文件夹不可用。现在重新选择，还是使用默认内部文件夹？");
            a("¡Faltan las carpetas del sistema y no se pudieron crear!", "System folders are missing and could not be created!", "Systemordner fehlen und konnten nicht erstellt werden!", "Des dossiers système manquent et n’ont pas pu être créés !", "Mancano cartelle di sistema e non è stato possibile crearle!", "システムフォルダがなく、作成できませんでした。", "Faltam pastas do sistema e não foi possível criá-las!", "系统文件夹缺失且无法创建！");
            a("No se pudieron copiar los datos a la nueva carpeta. Reinicia la app.", "Could not copy data into new system dir; Please restart the app;", "Daten konnten nicht kopiert werden. Bitte starte die App neu.", "Impossible de copier les données. Redémarrez l’application.", "Impossibile copiare i dati. Riavvia l’app.", "データをコピーできませんでした。アプリを再起動してください。", "Não foi possível copiar os dados. Reinicie o app.", "无法复制数据，请重启应用。");
            a("DraStic necesita permiso de almacenamiento para usar la carpeta externa predeterminada", "DraStic needs the storage permission to use the default external system directory", "DraStic braucht die Speicherberechtigung für den externen Standardordner", "DraStic a besoin de l’autorisation de stockage pour le dossier externe par défaut", "DraStic richiede l’autorizzazione per la cartella esterna predefinita", "既定の外部フォルダを使うにはストレージ権限が必要です", "O DraStic precisa de permissão para usar a pasta externa padrão", "使用默认外部系统文件夹需要存储权限");
            a("DraStic requiere permiso de almacenamiento para usar la carpeta externa predeterminada.", "DraStic requires storage permissions to use the default external system directory.", "Für den externen Standardordner ist die Speicherberechtigung erforderlich.", "L’autorisation de stockage est requise pour le dossier externe par défaut.", "Serve l’autorizzazione di archiviazione per la cartella esterna predefinita.", "既定の外部フォルダの使用にはストレージ権限が必須です。", "É necessária a permissão de armazenamento para a pasta externa padrão.", "必须授予存储权限才能使用默认外部系统文件夹。");
            a("Elige «Internal» en vez de «Scoped Storage» para usar la carpeta interna de DraStic.", "Please select \"Internal\" instead of \"Scoped Storage\" to use DraStic's internal data directory.", "Wähle „Internal“ statt „Scoped Storage“, um den internen Ordner zu nutzen.", "Choisissez « Internal » plutôt que « Scoped Storage » pour le dossier interne.", "Scegli «Internal» invece di «Scoped Storage» per la cartella interna.", "内部データフォルダを使うには「Scoped Storage」ではなく「Internal」を選んでください。", "Escolha “Internal” em vez de “Scoped Storage” para usar a pasta interna.", "要使用内部数据目录，请选择“Internal”而非“Scoped Storage”。");
            a("La carpeta del sistema no se puede cambiar en KitKat.", "Sorry, the system directory cannot be changed on KitKat.", "Unter KitKat kann der Systemordner nicht geändert werden.", "Le dossier système ne peut pas être changé sous KitKat.", "Su KitKat la cartella di sistema non si può cambiare.", "KitKatではシステムフォルダを変更できません。", "No KitKat não é possível mudar a pasta do sistema.", "KitKat 上无法更改系统文件夹。");
            a("Este dispositivo no tiene el selector de carpetas de Android. Consulta al fabricante.", "Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT_TREE!", "Die Android-Ordnerauswahl fehlt auf diesem Gerät. Frage den Hersteller.", "Le sélecteur de dossiers d’Android est absent. Contactez le fabricant.", "Manca il selettore di cartelle di Android. Contatta il produttore.", "この端末にはAndroidのフォルダ選択機能がありません。メーカーにお問い合わせください。", "Este aparelho não tem o seletor de pastas do Android. Consulte o fabricante.", "此设备没有 Android 文件夹选择器，请咨询制造商。");
            a("Este dispositivo no tiene el selector de archivos de Android. Consulta al fabricante.", "Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT!", "Die Android-Dateiauswahl fehlt auf diesem Gerät. Frage den Hersteller.", "Le sélecteur de fichiers d’Android est absent. Contactez le fabricant.", "Manca il selettore di file di Android. Contatta il produttore.", "この端末にはAndroidのファイル選択機能がありません。メーカーにお問い合わせください。", "Este aparelho não tem o seletor de arquivos do Android. Consulte o fabricante.", "此设备没有 Android 文件选择器，请咨询制造商。");
            a("Demasiados juegos", "Too many games", "Zu viele Spiele", "Trop de jeux", "Troppi giochi", "ゲームが多すぎます", "Jogos demais", "游戏过多");
            a("Externa predeterminada", "Default External", "Standard (extern)", "Externe par défaut", "Esterna predefinita", "既定の外部", "Externa padrão", "默认外部");
            a("Interna predeterminada", "Default Internal", "Standard (intern)", "Interne par défaut", "Interna predefinita", "既定の内部", "Interna padrão", "默认内部");
            a("No volver a mostrar", "Don't show again", "Nicht mehr anzeigen", "Ne plus afficher", "Non mostrare più", "今後表示しない", "Não mostrar novamente", "不再显示");
            a("Conceder permisos", "Grant Permissions", "Berechtigungen erteilen", "Accorder les autorisations", "Concedi autorizzazioni", "権限を許可", "Conceder permissões", "授予权限");
            a("Elegir externa", "Select External", "Extern auswählen", "Choisir externe", "Scegli esterna", "外部を選択", "Selecionar externa", "选择外部");
            a("Elegir externa", "Pick External", "Extern wählen", "Choisir externe", "Scegli esterna", "外部を選ぶ", "Escolher externa", "选取外部");
            a("DraStic necesita una carpeta de datos externa. Concede los permisos o elige una carpeta externa.", "DraStic requires an external data folder; Please grant permissions or select an external folder", "DraStic benötigt einen externen Datenordner. Erteile die Berechtigungen oder wähle einen externen Ordner.", "DraStic a besoin d’un dossier de données externe. Accordez les autorisations ou choisissez un dossier externe.", "DraStic richiede una cartella dati esterna. Concedi le autorizzazioni o scegli una cartella esterna.", "DraSticには外部データフォルダが必要です。権限を許可するか、外部フォルダを選択してください。", "O DraStic precisa de uma pasta de dados externa. Conceda as permissões ou selecione uma pasta externa.", "DraStic 需要外部数据文件夹。请授予权限或选择外部文件夹。");
            a("Esta carpeta no se puede usar como carpeta del sistema", "This directory is unusable as a system directory", "Dieser Ordner kann nicht als Systemordner verwendet werden", "Ce dossier ne peut pas servir de dossier système", "Questa cartella non può essere usata come cartella di sistema", "このフォルダはシステムフォルダとして使用できません", "Esta pasta não pode ser usada como pasta do sistema", "此文件夹无法用作系统文件夹");
            a("Esta carpeta no parece de DraStic y no está vacía. ¿Quieres usarla igualmente, crear una subcarpeta o elegir otra?", "This directory doesn't look like a DraStic folder and isn't empty; Would you like to use this folder anyway, make a subfolder, or pick another folder?", "Dieser Ordner sieht nicht wie ein DraStic-Ordner aus und ist nicht leer. Trotzdem verwenden, einen Unterordner erstellen oder einen anderen wählen?", "Ce dossier ne ressemble pas à un dossier DraStic et n’est pas vide. L’utiliser quand même, créer un sous-dossier ou en choisir un autre ?", "Questa cartella non sembra di DraStic e non è vuota. Vuoi usarla comunque, creare una sottocartella o sceglierne un’altra?", "このフォルダはDraSticのフォルダではないようで、空ではありません。このまま使うか、サブフォルダを作成するか、別のフォルダを選びますか？", "Esta pasta não parece ser do DraStic e não está vazia. Usar mesmo assim, criar uma subpasta ou escolher outra?", "此文件夹不像是 DraStic 文件夹且不为空。是否仍然使用、创建子文件夹或另选文件夹？");
            a("Migración del sistema", "System Migration", "Systemmigration", "Migration du système", "Migrazione del sistema", "システムの移行", "Migração do sistema", "系统迁移");
            a("DraStic copiará ahora tus archivos del sistema a la nueva carpeta.", "DraStic will now copy your system data files to your new system data folder.", "DraStic kopiert jetzt deine Systemdaten in den neuen Ordner.", "DraStic va copier vos données système dans le nouveau dossier.", "DraStic copierà ora i dati di sistema nella nuova cartella.", "システムデータを新しいフォルダにコピーします。", "O DraStic vai copiar seus arquivos do sistema para a nova pasta.", "DraStic 现在会将系统数据复制到新文件夹。");
            a("Archivos existentes", "Existing Files", "Vorhandene Dateien", "Fichiers existants", "File esistenti", "既存のファイル", "Arquivos existentes", "现有文件");
            a("La nueva carpeta parece tener datos de DraStic. ¿Quieres copiar los archivos antiguos y sobrescribir, o conservar los que hay?", "The new system directory seems to contain DraStic data. Would you like to copy your old system files to it and overwrite the existing files, or keep them and use the folder as-is?", "Der neue Ordner scheint DraStic-Daten zu enthalten. Alte Dateien kopieren und überschreiben oder die vorhandenen behalten?", "Le nouveau dossier semble contenir des données DraStic. Copier les anciens fichiers en écrasant, ou garder ceux présents ?", "La nuova cartella sembra contenere dati di DraStic. Copiare i vecchi file sovrascrivendo o tenere quelli presenti?", "新しいフォルダにはDraSticのデータがあるようです。古いファイルで上書きしますか、それとも現在のファイルを保持しますか？", "A nova pasta parece ter dados do DraStic. Copiar os arquivos antigos e sobrescrever ou manter os existentes?", "新文件夹似乎已有 DraStic 数据。是复制旧文件并覆盖，还是保留现有文件？");
            a("DraStic ya no tiene acceso a su carpeta de datos. ¿Elegirla de nuevo?", "DraStic no longer has access to its data dir. Reselect it?", "DraStic hat keinen Zugriff mehr auf seinen Datenordner. Neu auswählen?", "DraStic n’a plus accès à son dossier de données. Le sélectionner à nouveau ?", "DraStic non ha più accesso alla cartella dati. Selezionarla di nuovo?", "データフォルダにアクセスできません。選び直しますか？", "O DraStic perdeu o acesso à pasta de dados. Selecionar novamente?", "DraStic 无法再访问数据文件夹。要重新选择吗？");
            a("No se puede abrir el acceso directo", "Unable to open shortcut", "Verknüpfung kann nicht geöffnet werden", "Impossible d’ouvrir le raccourci", "Impossibile aprire il collegamento", "ショートカットを開けません", "Não foi possível abrir o atalho", "无法打开快捷方式");
            a("Espera...", "Please wait...", "Bitte warten...", "Veuillez patienter...", "Attendere...", "お待ちください...", "Aguarde...", "请稍候...");
            a("Preparando la carpeta del usuario...", "Initializing user dir...", "Benutzerordner wird eingerichtet...", "Préparation du dossier utilisateur...", "Preparazione della cartella utente...", "ユーザーフォルダを準備中...", "Preparando a pasta do usuário...", "正在初始化用户文件夹...");
            a("Formato de truco no válido", "Invalid cheat format", "Ungültiges Cheat-Format", "Format de triche non valide", "Formato del trucco non valido", "チートの形式が正しくありません", "Formato de truque inválido", "金手指格式无效");
            a("Crear carpeta", "Create Folder", "Ordner erstellen", "Créer un dossier", "Crea cartella", "フォルダを作成", "Criar pasta", "新建文件夹");
            a("¡El nombre de la carpeta está vacío!", "Folder name is empty!", "Der Ordnername ist leer!", "Le nom du dossier est vide !", "Il nome della cartella è vuoto!", "フォルダ名が空です", "O nome da pasta está vazio!", "文件夹名称为空！");
            a("Elegir carpeta", "Pick Directory", "Ordner wählen", "Choisir le dossier", "Scegli cartella", "フォルダを選択", "Escolher pasta", "选择文件夹");
            a("Abrir archivo", "Open File", "Datei öffnen", "Ouvrir le fichier", "Apri file", "ファイルを開く", "Abrir arquivo", "打开文件");
            a("DraStic puede usar el permiso de Bluetooth para mostrar los nombres de los dispositivos conocidos", "DraStic can use the bluetooth permission to list known device names", "DraStic kann mit der Bluetooth-Berechtigung die Namen bekannter Geräte anzeigen", "DraStic peut utiliser l’autorisation Bluetooth pour afficher les noms des appareils connus", "DraStic può usare l’autorizzazione Bluetooth per mostrare i nomi dei dispositivi noti", "Bluetooth権限を使うと、登録済み機器の名前を表示できます", "O DraStic pode usar a permissão de Bluetooth para listar os nomes dos dispositivos conhecidos", "DraStic 可使用蓝牙权限列出已知设备名称");
            a("Los nombres de los dispositivos Bluetooth no estarán disponibles", "Bluetooth device names will not be available", "Namen von Bluetooth-Geräten sind nicht verfügbar", "Les noms des appareils Bluetooth ne seront pas disponibles", "I nomi dei dispositivi Bluetooth non saranno disponibili", "Bluetooth機器の名前は表示されません", "Os nomes dos dispositivos Bluetooth não estarão disponíveis", "将无法显示蓝牙设备名称");
            a("El juego abierto está usando esta carpeta. Elige otro juego o reinicia DraStic para quitarla.", "Folder currently in use by running game. Please select another game or restart DraStic to remove it.", "Der laufende Spiel nutzt diesen Ordner. Wähle ein anderes Spiel oder starte DraStic neu, um ihn zu entfernen.", "Le jeu en cours utilise ce dossier. Choisissez un autre jeu ou redémarrez DraStic pour le retirer.", "Il gioco in esecuzione usa questa cartella. Scegli un altro gioco o riavvia DraStic per rimuoverla.", "実行中のゲームがこのフォルダを使用しています。別のゲームを選ぶか、DraSticを再起動してください。", "O jogo aberto está usando esta pasta. Escolha outro jogo ou reinicie o DraStic para removê-la.", "正在运行的游戏在使用此文件夹。请选择其他游戏或重启 DraStic 后移除。");
            a("¡Tienes demasiadas carpetas de juegos! Quita una antes de añadir otra.", "You have too many games folders! Please remove one before adding another!", "Zu viele Spieleordner! Entferne einen, bevor du einen neuen hinzufügst.", "Trop de dossiers de jeux ! Retirez-en un avant d’en ajouter un autre.", "Troppe cartelle di giochi! Rimuovine una prima di aggiungerne un’altra.", "ゲームフォルダが多すぎます。追加する前に1つ削除してください。", "Há pastas de jogos demais! Remova uma antes de adicionar outra.", "游戏文件夹过多！请先移除一个再添加。");
            a("DraStic necesita permiso de almacenamiento para añadir la carpeta. También puedes elegir una carpeta con el selector de Android sin este permiso.", "DraStic needs the external storage permission to add game folder. Alternatively, you may select a scoped storage folder without this permission.", "DraStic braucht die Speicherberechtigung, um den Ordner hinzuzufügen. Ohne sie kannst du einen Ordner über die Android-Auswahl wählen.", "DraStic a besoin de l’autorisation de stockage pour ajouter le dossier. Sans elle, vous pouvez utiliser le sélecteur d’Android.", "DraStic richiede l’autorizzazione di archiviazione per aggiungere la cartella. In alternativa usa il selettore di Android.", "フォルダの追加にはストレージ権限が必要です。権限なしでAndroidの選択画面を使うこともできます。", "O DraStic precisa da permissão de armazenamento para adicionar a pasta. Sem ela, use o seletor do Android.", "添加游戏文件夹需要存储权限。也可以不授权，改用 Android 的文件夹选择器。");
            a("No se pueden fijar accesos directos", "Shortcut pinning not supported", "Anheften von Verknüpfungen wird nicht unterstützt", "L’épinglage de raccourcis n’est pas pris en charge", "Il fissaggio dei collegamenti non è supportato", "ショートカットの固定に対応していません", "Não é possível fixar atalhos", "不支持固定快捷方式");
            a("Esta carpeta ya no existe o DraStic perdió el permiso. ¿Elegirla de nuevo?", "This folder no longer exists or DraStic no longer has permission to access it. Would you like to reselect it?", "Der Ordner existiert nicht mehr oder DraStic hat keinen Zugriff. Neu auswählen?", "Ce dossier n’existe plus ou DraStic n’y a plus accès. Le sélectionner à nouveau ?", "La cartella non esiste più o DraStic non ha più accesso. Selezionarla di nuovo?", "フォルダが存在しないか、アクセス権がありません。選び直しますか？", "A pasta não existe mais ou o DraStic perdeu o acesso. Selecionar novamente?", "此文件夹已不存在或 DraStic 无权访问。要重新选择吗？");
            a("Esta carpeta no se puede usar en Android 10 o superior. Quítala y elige otra.", "This folder is unusable on Android 10.0 and above. Please remove it and select another.", "Dieser Ordner ist ab Android 10 nicht nutzbar. Entferne ihn und wähle einen anderen.", "Ce dossier est inutilisable à partir d’Android 10. Retirez-le et choisissez-en un autre.", "Questa cartella non è utilizzabile da Android 10. Rimuovila e scegline un’altra.", "このフォルダはAndroid 10以降では使えません。削除して別のフォルダを選んでください。", "Esta pasta não funciona no Android 10 ou superior. Remova-a e escolha outra.", "此文件夹在 Android 10 及以上无法使用。请移除并另选。");
            a("DraStic necesita permiso de almacenamiento para abrir esta carpeta.", "DraStic needs the external storage permission to access this game folder.", "DraStic braucht die Speicherberechtigung für diesen Ordner.", "DraStic a besoin de l’autorisation de stockage pour ce dossier.", "DraStic richiede l’autorizzazione di archiviazione per questa cartella.", "このフォルダを開くにはストレージ権限が必要です。", "O DraStic precisa da permissão de armazenamento para acessar esta pasta.", "访问此游戏文件夹需要存储权限。");
            a("Esta carpeta ya no existe. ¿Elegirla de nuevo?", "This folder no longer exists. Would you like to reselect it?", "Dieser Ordner existiert nicht mehr. Neu auswählen?", "Ce dossier n’existe plus. Le sélectionner à nouveau ?", "La cartella non esiste più. Selezionarla di nuovo?", "このフォルダは存在しません。選び直しますか？", "Esta pasta não existe mais. Selecionar novamente?", "此文件夹已不存在。要重新选择吗？");
            a("¿Quitar la ruta de la lista?", "Remove path from list?", "Pfad aus der Liste entfernen?", "Retirer le chemin de la liste ?", "Rimuovere il percorso dall’elenco?", "一覧からパスを削除しますか？", "Remover o caminho da lista?", "从列表中移除此路径？");
            a("Esta carpeta ya está añadida", "This directory is already added", "Dieser Ordner wurde bereits hinzugefügt", "Ce dossier est déjà ajouté", "Questa cartella è già aggiunta", "このフォルダは追加済みです", "Esta pasta já foi adicionada", "此文件夹已添加");
            a("Esta carpeta no se puede usar", "This directory is unusable", "Dieser Ordner ist nicht nutzbar", "Ce dossier est inutilisable", "Questa cartella non è utilizzabile", "このフォルダは使用できません", "Esta pasta não pode ser usada", "此文件夹无法使用");
            a("Este archivo no se puede usar", "This file is unusable", "Diese Datei ist nicht nutzbar", "Ce fichier est inutilisable", "Questo file non è utilizzabile", "このファイルは使用できません", "Este arquivo não pode ser usado", "此文件无法使用");
            a("No se concedió el permiso de almacenamiento.", "Storage permission not granted.", "Speicherberechtigung nicht erteilt.", "Autorisation de stockage refusée.", "Autorizzazione di archiviazione non concessa.", "ストレージ権限が許可されていません。", "Permissão de armazenamento não concedida.", "未授予存储权限。");
            a("DraStic necesita permiso de almacenamiento para añadir una carpeta externa.", "DraStic requires storage permissions to add an external directory.", "DraStic braucht die Speicherberechtigung für einen externen Ordner.", "DraStic a besoin de l’autorisation de stockage pour ajouter un dossier externe.", "DraStic richiede l’autorizzazione per aggiungere una cartella esterna.", "外部フォルダの追加にはストレージ権限が必要です。", "O DraStic precisa de permissão para adicionar uma pasta externa.", "添加外部文件夹需要存储权限。");
            a("Elegir nueva carpeta del sistema", "Select New System Directory", "Neuen Systemordner wählen", "Choisir un nouveau dossier système", "Scegli una nuova cartella di sistema", "新しいシステムフォルダを選択", "Selecionar nova pasta do sistema", "选择新的系统文件夹");
            a("La carpeta del sistema ya es externa", "The system directory is already external", "Der Systemordner ist bereits extern", "Le dossier système est déjà externe", "La cartella di sistema è già esterna", "システムフォルダはすでに外部です", "A pasta do sistema já é externa", "系统文件夹已在外部存储");
            a("La carpeta del sistema ya es interna", "The system directory is already internal", "Der Systemordner ist bereits intern", "Le dossier système est déjà interne", "La cartella di sistema è già interna", "システムフォルダはすでに内部です", "A pasta do sistema já é interna", "系统文件夹已在内部存储");
            a("Todos los botones soltados. Modo normal.", "All buttons released. Back to normal.", "Alle Tasten losgelassen. Wieder normal.", "Tous les boutons relâchés. Retour à la normale.", "Tutti i pulsanti rilasciati. Modalità normale.", "すべてのボタンを解除しました。", "Todos os botões soltos. Modo normal.", "已松开所有按键，恢复正常。");
            a("No se puede: primero apaga ", "Not possible: turn off first ", "Nicht möglich: zuerst ausschalten: ", "Impossible : désactivez d’abord ", "Non possibile: disattiva prima ", "先にオフにしてください：", "Não é possível: desative primeiro ", "无法操作：请先关闭 ");
        }

        private static void load7() {
            a("Cerrar Instancia", "Close Instance", "Instanz schlie\u00dfen", "Fermer l\u2019instance", "Chiudi istanza", "\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u9589\u3058\u308b", "Fechar inst\u00e2ncia", "\u5173\u95ed\u5b9e\u4f8b");
            a("2da Instancia", "2nd Instance", "2. Instanz", "2e instance", "2\u00aa istanza", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9", "2\u00aa inst\u00e2ncia", "\u7b2c\u4e8c\u4e2a\u5b9e\u4f8b");
            a("Cerrar 2da Instancia", "Close 2nd Instance", "2. Instanz schlie\u00dfen", "Fermer la 2e instance", "Chiudi 2\u00aa istanza", "2\u3064\u76ee\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3092\u9589\u3058\u308b", "Fechar 2\u00aa inst\u00e2ncia", "\u5173\u95ed\u7b2c\u4e8c\u4e2a\u5b9e\u4f8b");
            a("(sin detalle: fall\u00f3 la llamada nativa de arranque)", "(no details: the native startup call failed)", "(keine Details: der native Startaufruf ist fehlgeschlagen)", "(aucun d\u00e9tail : l\u2019appel natif de d\u00e9marrage a \u00e9chou\u00e9)", "(nessun dettaglio: chiamata nativa di avvio non riuscita)", "\uff08\u8a73\u7d30\u306a\u3057\uff1a\u30cd\u30a4\u30c6\u30a3\u30d6\u306e\u8d77\u52d5\u547c\u3073\u51fa\u3057\u306b\u5931\u6557\u3057\u307e\u3057\u305f\uff09", "(sem detalhes: a chamada nativa de inicializa\u00e7\u00e3o falhou)", "\uff08\u65e0\u8be6\u7ec6\u4fe1\u606f\uff1a\u539f\u751f\u542f\u52a8\u8c03\u7528\u5931\u8d25\uff09");
            a("Detalle t\u00e9cnico:", "Technical details:", "Technische Details:", "D\u00e9tails techniques :", "Dettagli tecnici:", "\u6280\u8853\u7684\u306a\u8a73\u7d30\uff1a", "Detalhes t\u00e9cnicos:", "\u6280\u672f\u8be6\u60c5\uff1a");
            a("Novedades de esta versión:", "What’s new in this version:", "Neu in dieser Version:", "Nouveautés de cette version :", "Novità di questa versione:", "このバージョンの新機能：", "Novidades desta versão:", "本版本更新内容：");
            a("• Se agregó el sistema de actualizaciones.\n• Se arreglaron algunos fallos gráficos (HeartGold, SoulSilver y Platino).\n• Se añadieron más textos traducidos.\n• Ahora el apagado del firmware DS cierra el emulador y regresa a la lista de juegos.\n\u2022 El nombre de la app cambió de DraStic a DraStic+.\n\u2022 El infrarrojo entre teléfonos ahora pide confirmación y muestra quién está conectado con quién.\n\u2022 Se agregó el botón Desconectar para el infrarrojo entre teléfonos.", "• Added the update system.\n• Fixed some graphical bugs (HeartGold, SoulSilver and Platinum).\n• Added more translated text.\n• Shutting down from the DS firmware now closes the emulator and returns to the game list.\n\u2022 The app name changed from DraStic to DraStic+.\n\u2022 Infrared between phones now asks for confirmation and shows who is connected to whom.\n\u2022 Added a Disconnect button for infrared between phones.", "• Update-System hinzugefügt.\n• Einige Grafikfehler behoben (HeartGold, SoulSilver und Platin).\n• Weitere übersetzte Texte hinzugefügt.\n• Das Ausschalten über die DS-Firmware beendet jetzt den Emulator und führt zur Spieleliste zurück.\n\u2022 Der Name der App wurde von DraStic in DraStic+ geändert.\n\u2022 Infrarot zwischen Handys fragt jetzt nach Bestätigung und zeigt, wer mit wem verbunden ist.\n\u2022 Neue Schaltfläche „Trennen“ für Infrarot zwischen Handys.", "• Ajout du système de mises à jour.\n• Correction de quelques bugs graphiques (HeartGold, SoulSilver et Platine).\n• Ajout de textes traduits supplémentaires.\n• L’extinction depuis le firmware DS ferme maintenant l’émulateur et revient à la liste des jeux.\n\u2022 Le nom de l’application est passé de DraStic à DraStic+.\n\u2022 L’infrarouge entre téléphones demande maintenant une confirmation et indique qui est connecté avec qui.\n\u2022 Ajout d’un bouton Déconnecter pour l’infrarouge entre téléphones.", "• Aggiunto il sistema di aggiornamenti.\n• Corretti alcuni errori grafici (HeartGold, SoulSilver e Platino).\n• Aggiunti altri testi tradotti.\n• Lo spegnimento dal firmware DS ora chiude l’emulatore e torna all’elenco dei giochi.\n\u2022 Il nome dell’app è cambiato da DraStic a DraStic+.\n\u2022 L’infrarosso tra telefoni ora chiede conferma e mostra chi è connesso con chi.\n\u2022 Aggiunto il pulsante Disconnetti per gli infrarossi tra telefoni.", "• アップデート通知の仕組みを追加しました。\n• 一部の描画の不具合を修正しました（ハートゴールド・ソウルシルバー・プラチナ）。\n• 翻訳されたテキストを追加しました。\n• DSファームウェアから電源を切ると、エミュレータが終了してゲーム一覧に戻るようになりました。\n\u2022 アプリ名が DraStic から DraStic+ に変わりました。\n\u2022 端末間の赤外線は確認を求め、誰と誰が接続中かを表示するようになりました。\n\u2022 端末間の赤外線に「切断」ボタンを追加しました。", "• Adicionado o sistema de atualizações.\n• Corrigidas algumas falhas gráficas (HeartGold, SoulSilver e Platinum).\n• Adicionados mais textos traduzidos.\n• Desligar pelo firmware do DS agora fecha o emulador e volta à lista de jogos.\n\u2022 O nome do app mudou de DraStic para DraStic+.\n\u2022 O infravermelho entre celulares agora pede confirmação e mostra quem está conectado com quem.\n\u2022 Adicionado o botão Desconectar para o infravermelho entre celulares.", "• 新增更新系统。\n• 修复了一些图形问题（心金、魂银和白金）。\n• 新增了更多翻译文本。\n• 现在从 DS 固件关机会关闭模拟器并返回游戏列表。\n\u2022 应用名称已从 DraStic 改为 DraStic+。\n\u2022 手机间红外现在需要确认，并显示谁与谁已连接。\n\u2022 手机间红外新增“断开连接”按钮。");
            a("Buscar actualizaciones", "Check for updates", "Nach Updates suchen", "Rechercher des mises \u00e0 jour", "Cerca aggiornamenti", "\u30a2\u30c3\u30d7\u30c7\u30fc\u30c8\u3092\u78ba\u8a8d", "Procurar atualiza\u00e7\u00f5es", "\u68c0\u67e5\u66f4\u65b0");
            a("No se pudo buscar actualizaciones", "Could not check for updates", "Updates konnten nicht gesucht werden", "Impossible de rechercher des mises \u00e0 jour", "Impossibile cercare aggiornamenti", "\u30a2\u30c3\u30d7\u30c7\u30fc\u30c8\u3092\u78ba\u8a8d\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f", "N\u00e3o foi poss\u00edvel procurar atualiza\u00e7\u00f5es", "\u65e0\u6cd5\u68c0\u67e5\u66f4\u65b0");
            a("Ya tienes la versi\u00f3n m\u00e1s reciente", "You already have the latest version", "Du hast bereits die neueste Version", "Vous avez d\u00e9j\u00e0 la derni\u00e8re version", "Hai gi\u00e0 la versione pi\u00f9 recente", "\u6700\u65b0\u30d0\u30fc\u30b8\u30e7\u30f3\u3092\u4f7f\u7528\u3057\u3066\u3044\u307e\u3059", "Voc\u00ea j\u00e1 tem a vers\u00e3o mais recente", "\u5df2\u662f\u6700\u65b0\u7248\u672c");
            a("Nueva versi\u00f3n disponible:", "New version available:", "Neue Version verf\u00fcgbar:", "Nouvelle version disponible :", "Nuova versione disponibile:", "\u65b0\u3057\u3044\u30d0\u30fc\u30b8\u30e7\u30f3\u304c\u3042\u308a\u307e\u3059\uff1a", "Nova vers\u00e3o dispon\u00edvel:", "\u6709\u65b0\u7248\u672c\uff1a");
            a("Actualizaci\u00f3n disponible", "Update available", "Update verf\u00fcgbar", "Mise \u00e0 jour disponible", "Aggiornamento disponibile", "\u30a2\u30c3\u30d7\u30c7\u30fc\u30c8\u304c\u3042\u308a\u307e\u3059", "Atualiza\u00e7\u00e3o dispon\u00edvel", "\u6709\u53ef\u7528\u66f4\u65b0");
            a("Conexión activa", "Connection active", "Verbindung aktiv", "Connexion active", "Connessione attiva", "接続中", "Conexão ativa", "连接中");
            a("Conexión activa (instancia 2)", "Connection active (instance 2)", "Verbindung aktiv (Instanz 2)", "Connexion active (instance 2)", "Connessione attiva (istanza 2)", "接続中（インスタンス2）", "Conexão ativa (instância 2)", "连接中（实例 2）");
            a("Juego abierto", "Game open", "Spiel geöffnet", "Jeu ouvert", "Gioco aperto", "ゲーム起動中", "Jogo aberto", "游戏已打开");
            a("Juego abierto (instancia 2)", "Game open (instance 2)", "Spiel geöffnet (Instanz 2)", "Jeu ouvert (instance 2)", "Gioco aperto (istanza 2)", "ゲーム起動中（インスタンス2）", "Jogo aberto (instância 2)", "游戏已打开（实例 2）");
            a("Actualizar", "Update", "Aktualisieren", "Mettre \u00e0 jour", "Aggiorna", "\u66f4\u65b0", "Atualizar", "\u66f4\u65b0");
            a("M\u00e1s tarde", "Later", "Sp\u00e4ter", "Plus tard", "Pi\u00f9 tardi", "\u5f8c\u3067", "Mais tarde", "\u7a0d\u540e");
            a("No volver a mostrar", "Don’t show again", "Nicht mehr anzeigen", "Ne plus afficher", "Non mostrare più", "今後表示しない", "Não mostrar novamente", "不再显示");
            a("P\u00e1gina web del proyecto:", "Project website:", "Projekt-Website:", "Site web du projet :", "Sito web del progetto:", "\u30d7\u30ed\u30b8\u30a7\u30af\u30c8\u306e\u30a6\u30a7\u30d6\u30b5\u30a4\u30c8\uff1a", "Site do projeto:", "\u9879\u76ee\u7f51\u7ad9\uff1a");
            a("C\u00f3digo fuente del proyecto:", "Project source code:", "Quellcode des Projekts:", "Code source du projet :", "Codice sorgente del progetto:", "\u30d7\u30ed\u30b8\u30a7\u30af\u30c8\u306e\u30bd\u30fc\u30b9\u30b3\u30fc\u30c9\uff1a", "C\u00f3digo-fonte do projeto:", "\u9879\u76ee\u6e90\u4ee3\u7801\uff1a");
            a("Para obtener esta APK, cada persona debe tener su propia copia original de DraStic, adquirida leg\u00edtimamente.", "To obtain this APK, each person must have their own original, legitimately acquired copy of DraStic.", "Um diese APK zu erhalten, muss jede Person eine eigene, rechtm\u00e4\u00dfig erworbene Originalkopie von DraStic besitzen.", "Pour obtenir cet APK, chaque personne doit poss\u00e9der sa propre copie originale de DraStic, acquise l\u00e9gitimement.", "Per ottenere questo APK, ogni persona deve avere una propria copia originale di DraStic, acquistata legittimamente.", "\u3053\u306e APK \u3092\u5165\u624b\u3059\u308b\u306b\u306f\u3001\u5404\u81ea\u304c\u6b63\u898f\u306b\u5165\u624b\u3057\u305f DraStic \u306e\u30aa\u30ea\u30b8\u30ca\u30eb\u3092\u6240\u6709\u3057\u3066\u3044\u308b\u5fc5\u8981\u304c\u3042\u308a\u307e\u3059\u3002", "Para obter este APK, cada pessoa deve ter sua pr\u00f3pria c\u00f3pia original do DraStic, adquirida legitimamente.", "\u8981\u83b7\u53d6\u6b64 APK\uff0c\u6bcf\u4e2a\u4eba\u90fd\u5fc5\u987b\u62e5\u6709\u81ea\u5df1\u5408\u6cd5\u83b7\u5f97\u7684 DraStic \u539f\u7248\u526f\u672c\u3002");
            a("Licencias y creditos", "Licenses and credits", "Lizenzen und Danksagungen", "Licences et cr\u00e9dits", "Licenze e crediti", "\u30e9\u30a4\u30bb\u30f3\u30b9\u3068\u30af\u30ec\u30b8\u30c3\u30c8", "Licen\u00e7as e cr\u00e9ditos", "\u8bb8\u53ef\u8bc1\u548c\u81f4\u8c22");
            a("Acerca de", "About", "\u00dcber", "\u00c0 propos", "Informazioni", "\u3053\u306e\u30a2\u30d7\u30ea\u306b\u3064\u3044\u3066", "Sobre", "\u5173\u4e8e");
            a("Licencias y cr\u00e9ditos", "Licenses and credits", "Lizenzen und Danksagungen", "Licences et cr\u00e9dits", "Licenze e crediti", "\u30e9\u30a4\u30bb\u30f3\u30b9\u3068\u30af\u30ec\u30b8\u30c3\u30c8", "Licen\u00e7as e cr\u00e9ditos", "\u8bb8\u53ef\u8bc1\u548c\u81f4\u8c22");
            a("\u2022 Esta es una versi\u00f3n no oficial y modificada de DraStic, sin relaci\u00f3n con sus desarrolladores originales.\n\n\u2022 El multijugador Wi-Fi local y la conexi\u00f3n WFC usan c\u00f3digo de melonDS (\u00a9 equipo de melonDS), bajo la licencia GPL-3.0 o posterior.\n\n\u2022 El n\u00facleo de emulaci\u00f3n es SeedlessDS-Core, bajo la licencia GPL-3.0 o posterior.\n\n\u2022 La red usa ENet (\u00a9 Lee Salzman), licencia MIT.\n\n• El Pokéwalker virtual (solo en 64 bits) usa código de silver115/WatermelonDS y silver115/melonDS-android (rama melonds-pokewalker), bajo la licencia GPL-3.0 o posterior. Se basa en la investigación pública de Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) y pret/pokeheartgold. Los nombres de Pokémon y objetos son datos de PokeAPI, licencia BSD-3-Clause.\n\n\u2022 Este software se ofrece sin garant\u00eda de ning\u00fan tipo. Los textos completos de las licencias y el c\u00f3digo fuente correspondiente se pueden solicitar al autor de esta versi\u00f3n.", "\u2022 This is an unofficial, modified version of DraStic, unrelated to its original developers.\n\n\u2022 The local Wi-Fi multiplayer and the WFC connection use code from melonDS (\u00a9 the melonDS team), under the GPL-3.0 license or later.\n\n\u2022 The emulation core is SeedlessDS-Core, under the GPL-3.0 license or later.\n\n\u2022 Networking uses ENet (\u00a9 Lee Salzman), MIT license.\n\n• The virtual Pokéwalker (64-bit only) uses code from silver115/WatermelonDS and silver115/melonDS-android (melonds-pokewalker branch), under the GPL-3.0 license or later. It is based on public research by Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) and pret/pokeheartgold. Pokémon and item names are data from PokeAPI, BSD-3-Clause license.\n\n\u2022 This software is provided without warranty of any kind. The full license texts and the corresponding source code can be requested from the author of this version.", "\u2022 Dies ist eine inoffizielle, modifizierte Version von DraStic, die in keiner Verbindung zu den urspr\u00fcnglichen Entwicklern steht.\n\n\u2022 Der lokale WLAN-Mehrspielermodus und die WFC-Verbindung verwenden Code von melonDS (\u00a9 das melonDS-Team) unter der Lizenz GPL-3.0 oder neuer.\n\n\u2022 Der Emulationskern ist SeedlessDS-Core unter der Lizenz GPL-3.0 oder neuer.\n\n\u2022 Das Netzwerk nutzt ENet (\u00a9 Lee Salzman), MIT-Lizenz.\n\n• Der virtuelle Pokéwalker (nur 64 Bit) verwendet Code von silver115/WatermelonDS und silver115/melonDS-android (Zweig melonds-pokewalker) unter der Lizenz GPL-3.0 oder neuer. Er basiert auf öffentlicher Forschung von Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) und pret/pokeheartgold. Die Namen der Pokémon und Items sind Daten von PokeAPI, BSD-3-Clause-Lizenz.\n\n\u2022 Diese Software wird ohne jegliche Garantie bereitgestellt. Die vollst\u00e4ndigen Lizenztexte und der zugeh\u00f6rige Quellcode k\u00f6nnen beim Autor dieser Version angefordert werden.", "\u2022 Il s'agit d'une version non officielle et modifi\u00e9e de DraStic, sans lien avec ses d\u00e9veloppeurs d'origine.\n\n\u2022 Le multijoueur Wi-Fi local et la connexion WFC utilisent du code de melonDS (\u00a9 l'\u00e9quipe melonDS), sous licence GPL-3.0 ou ult\u00e9rieure.\n\n\u2022 Le noyau d'\u00e9mulation est SeedlessDS-Core, sous licence GPL-3.0 ou ult\u00e9rieure.\n\n\u2022 Le r\u00e9seau utilise ENet (\u00a9 Lee Salzman), licence MIT.\n\n• Le Pokéwalker virtuel (64 bits uniquement) utilise du code de silver115/WatermelonDS et silver115/melonDS-android (branche melonds-pokewalker), sous licence GPL-3.0 ou ultérieure. Il s'appuie sur les recherches publiques de Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) et pret/pokeheartgold. Les noms des Pokémon et des objets sont des données de PokeAPI, licence BSD-3-Clause.\n\n\u2022 Ce logiciel est fourni sans garantie d'aucune sorte. Les textes complets des licences et le code source correspondant peuvent \u00eatre demand\u00e9s \u00e0 l'auteur de cette version.", "\u2022 Questa \u00e8 una versione non ufficiale e modificata di DraStic, senza alcun legame con i suoi sviluppatori originali.\n\n\u2022 Il multigiocatore Wi-Fi locale e la connessione WFC usano codice di melonDS (\u00a9 il team di melonDS), con licenza GPL-3.0 o successiva.\n\n\u2022 Il core di emulazione \u00e8 SeedlessDS-Core, con licenza GPL-3.0 o successiva.\n\n\u2022 La rete usa ENet (\u00a9 Lee Salzman), licenza MIT.\n\n• Il Pokéwalker virtuale (solo 64 bit) usa codice di silver115/WatermelonDS e silver115/melonDS-android (ramo melonds-pokewalker), con licenza GPL-3.0 o successiva. Si basa sulle ricerche pubbliche di Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) e pret/pokeheartgold. I nomi di Pokémon e strumenti sono dati di PokeAPI, licenza BSD-3-Clause.\n\n\u2022 Questo software \u00e8 fornito senza garanzia di alcun tipo. I testi completi delle licenze e il codice sorgente corrispondente possono essere richiesti all'autore di questa versione.", "\u2022 \u3053\u308c\u306fDraStic\u306e\u975e\u516c\u5f0f\u306e\u6539\u5909\u7248\u3067\u3042\u308a\u3001\u5143\u306e\u958b\u767a\u8005\u3068\u306f\u95a2\u4fc2\u3042\u308a\u307e\u305b\u3093\u3002\n\n\u2022 \u30ed\u30fc\u30ab\u30ebWi-Fi\u30de\u30eb\u30c1\u30d7\u30ec\u30a4\u3068WFC\u63a5\u7d9a\u306b\u306f\u3001melonDS(\u00a9 melonDS\u30c1\u30fc\u30e0)\u306e\u30b3\u30fc\u30c9\u3092\u4f7f\u7528\u3057\u3066\u304a\u308a\u3001GPL-3.0\u4ee5\u964d\u306e\u30e9\u30a4\u30bb\u30f3\u30b9\u306b\u57fa\u3065\u304d\u307e\u3059\u3002\n\n\u2022 \u30a8\u30df\u30e5\u30ec\u30fc\u30b7\u30e7\u30f3\u30b3\u30a2\u306fSeedlessDS-Core\u3067\u3001GPL-3.0\u4ee5\u964d\u306e\u30e9\u30a4\u30bb\u30f3\u30b9\u306b\u57fa\u3065\u304d\u307e\u3059\u3002\n\n\u2022 \u30cd\u30c3\u30c8\u30ef\u30fc\u30af\u306b\u306fENet(\u00a9 Lee Salzman)\u3092\u4f7f\u7528\u3057\u3066\u304a\u308a\u3001MIT\u30e9\u30a4\u30bb\u30f3\u30b9\u3067\u3059\u3002\n\n• バーチャルポケウォーカー（64ビット版のみ）は、silver115/WatermelonDSとsilver115/melonDS-android（melonds-pokewalkerブランチ）のコードを使用しており、GPL-3.0以降のライセンスに基づきます。Dmitry Grinberg、mamba2410（reverse-pokewalker）、picowalker、melonDS-IR（DaveuRrr、Ceravia）、pret/pokeheartgoldの公開研究を基にしています。ポケモンと道具の名前はPokeAPIのデータで、BSD-3-Clauseライセンスです。\n\n\u2022 \u672c\u30bd\u30d5\u30c8\u30a6\u30a7\u30a2\u306f\u3044\u304b\u306a\u308b\u4fdd\u8a3c\u3082\u306a\u304f\u63d0\u4f9b\u3055\u308c\u307e\u3059\u3002\u30e9\u30a4\u30bb\u30f3\u30b9\u306e\u5168\u6587\u3068\u5bfe\u5fdc\u3059\u308b\u30bd\u30fc\u30b9\u30b3\u30fc\u30c9\u306f\u3001\u3053\u306e\u30d0\u30fc\u30b8\u30e7\u30f3\u306e\u4f5c\u8005\u306b\u8acb\u6c42\u3067\u304d\u307e\u3059\u3002", "\u2022 Esta \u00e9 uma vers\u00e3o n\u00e3o oficial e modificada do DraStic, sem rela\u00e7\u00e3o com seus desenvolvedores originais.\n\n\u2022 O multijogador Wi-Fi local e a conex\u00e3o WFC usam c\u00f3digo do melonDS (\u00a9 equipe do melonDS), sob a licen\u00e7a GPL-3.0 ou posterior.\n\n\u2022 O n\u00facleo de emula\u00e7\u00e3o \u00e9 o SeedlessDS-Core, sob a licen\u00e7a GPL-3.0 ou posterior.\n\n\u2022 A rede usa o ENet (\u00a9 Lee Salzman), licen\u00e7a MIT.\n\n• O Pokéwalker virtual (somente 64 bits) usa código de silver115/WatermelonDS e silver115/melonDS-android (ramo melonds-pokewalker), sob a licença GPL-3.0 ou posterior. É baseado em pesquisas públicas de Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) e pret/pokeheartgold. Os nomes de Pokémon e itens são dados da PokeAPI, licença BSD-3-Clause.\n\n\u2022 Este software \u00e9 oferecido sem garantia de nenhum tipo. Os textos completos das licen\u00e7as e o c\u00f3digo-fonte correspondente podem ser solicitados ao autor desta vers\u00e3o.", "\u2022 \u8fd9\u662f DraStic \u7684\u975e\u5b98\u65b9\u4fee\u6539\u7248\uff0c\u4e0e\u5176\u539f\u5f00\u53d1\u8005\u6ca1\u6709\u5173\u7cfb\u3002\n\n\u2022 \u672c\u5730 Wi-Fi \u591a\u4eba\u8054\u673a\u548c WFC \u8fde\u63a5\u4f7f\u7528\u4e86 melonDS\uff08\u00a9 melonDS \u56e2\u961f\uff09\u7684\u4ee3\u7801\uff0c\u9075\u5faa GPL-3.0 \u6216\u66f4\u9ad8\u7248\u672c\u8bb8\u53ef\u8bc1\u3002\n\n\u2022 \u6a21\u62df\u5185\u6838\u662f SeedlessDS-Core\uff0c\u9075\u5faa GPL-3.0 \u6216\u66f4\u9ad8\u7248\u672c\u8bb8\u53ef\u8bc1\u3002\n\n\u2022 \u7f51\u7edc\u90e8\u5206\u4f7f\u7528 ENet\uff08\u00a9 Lee Salzman\uff09\uff0cMIT \u8bb8\u53ef\u8bc1\u3002\n\n• 虚拟 Pokéwalker（仅限 64 位）使用了 silver115/WatermelonDS 和 silver115/melonDS-android（melonds-pokewalker 分支）的代码，遵循 GPL-3.0 或更高版本许可证。它基于 Dmitry Grinberg、mamba2410（reverse-pokewalker）、picowalker、melonDS-IR（DaveuRrr、Ceravia）和 pret/pokeheartgold 的公开研究。宝可梦和道具名称数据来自 PokeAPI，采用 BSD-3-Clause 许可证。\n\n\u2022 \u672c\u8f6f\u4ef6\u4e0d\u63d0\u4f9b\u4efb\u4f55\u5f62\u5f0f\u7684\u62c5\u4fdd\u3002\u8bb8\u53ef\u8bc1\u5168\u6587\u4ee5\u53ca\u5bf9\u5e94\u7684\u6e90\u4ee3\u7801\u53ef\u5411\u672c\u7248\u672c\u7684\u4f5c\u8005\u7d22\u53d6\u3002");
            a("Si alguien te vendió este software, por favor exige la devolución de tu dinero.", "If someone sold you this software, please demand your money back.", "Falls dir jemand diese Software verkauft hat, verlange bitte dein Geld zurück.", "Si quelqu’un vous a vendu ce logiciel, veuillez exiger le remboursement de votre argent.", "Se qualcuno ti ha venduto questo software, pretendi la restituzione dei tuoi soldi.", "このソフトウェアを誰かから購入した場合は、返金を求めてください。", "Se alguém vendeu este software para você, exija seu dinheiro de volta.", "如果有人向你出售了本软件，请要求退款。");
            a("En Android 10 o superior, DraStic usar\u00E1 su carpeta interna de datos para las partidas guardadas. Puedes acceder a ella con la app Archivos de Android y elegir otra carpeta en Opciones \u2192 Ajustes generales.", "On Android 10+, DraStic will use its internal app data folder for saves. You can access it with the Android Files app, and you can choose a different folder in Options \u2192 General.", "Ab Android 10 verwendet DraStic seinen internen App-Datenordner f\u00FCr Spielst\u00E4nde. Du kannst mit der Android-App \u201EDateien\u201C darauf zugreifen und unter Optionen \u2192 Allgemein einen anderen Ordner w\u00E4hlen.", "Sur Android 10 et versions ult\u00E9rieures, DraStic utilise son dossier de donn\u00E9es interne pour les sauvegardes. Vous pouvez y acc\u00E9der avec l\u2019application Fichiers d\u2019Android et choisir un autre dossier dans Options \u2192 G\u00E9n\u00E9ral.", "Su Android 10 e versioni successive, DraStic user\u00E0 la propria cartella dati interna per i salvataggi. Puoi accedervi con l\u2019app File di Android e scegliere un\u2019altra cartella in Opzioni \u2192 Generali.", "Android 10\u4EE5\u964D\u3067\u306F\u3001DraStic\u306F\u30BB\u30FC\u30D6\u30C7\u30FC\u30BF\u306B\u30A2\u30D7\u30EA\u5185\u90E8\u306E\u30C7\u30FC\u30BF\u30D5\u30A9\u30EB\u30C0\u3092\u4F7F\u7528\u3057\u307E\u3059\u3002Android\u306E\u300C\u30D5\u30A1\u30A4\u30EB\u300D\u30A2\u30D7\u30EA\u304B\u3089\u30A2\u30AF\u30BB\u30B9\u3067\u304D\u3001\u30AA\u30D7\u30B7\u30E7\u30F3 \u2192 \u4E00\u822C\u3067\u5225\u306E\u30D5\u30A9\u30EB\u30C0\u3092\u9078\u3079\u307E\u3059\u3002", "No Android 10 ou superior, o DraStic usar\u00E1 sua pasta interna de dados para os saves. Voc\u00EA pode acess\u00E1-la pelo app Arquivos do Android e escolher outra pasta em Op\u00E7\u00F5es \u2192 Geral.", "\u5728 Android 10 \u53CA\u4EE5\u4E0A\u7248\u672C\u4E2D\uFF0CDraStic \u5C06\u4F7F\u7528\u5E94\u7528\u7684\u5185\u90E8\u6570\u636E\u6587\u4EF6\u5939\u4FDD\u5B58\u5B58\u6863\u3002\u53EF\u901A\u8FC7 Android \u7684\u201C\u6587\u4EF6\u201D\u5E94\u7528\u8BBF\u95EE\uFF0C\u4E5F\u53EF\u5728\u201C\u9009\u9879 \u2192 \u5E38\u89C4\u201D\u4E2D\u9009\u62E9\u5176\u4ED6\u6587\u4EF6\u5939\u3002");
            a("Cierra el juego para cambiar System Directory", "Close the game to change System Directory", "Beende das Spiel, um System Directory zu \u00e4ndern", "Fermez le jeu pour changer System Directory", "Chiudi il gioco per cambiare System Directory", "System Directory \u3092\u5909\u66f4\u3059\u308b\u306b\u306f\u30b2\u30fc\u30e0\u3092\u7d42\u4e86\u3057\u3066\u304f\u3060\u3055\u3044", "Feche o jogo para alterar o System Directory", "\u8bf7\u5173\u95ed\u6e38\u620f\u540e\u518d\u66f4\u6539 System Directory");
            a("System Directory no est\u00e1 disponible con las 2 instancias activas", "System Directory is not available with both instances active", "System Directory ist nicht verf\u00fcgbar, wenn beide Instanzen aktiv sind", "System Directory est indisponible avec les 2 instances actives", "System Directory non \u00e8 disponibile con le 2 istanze attive", "2\u3064\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u304c\u52d5\u4f5c\u4e2d\u306f System Directory \u3092\u5229\u7528\u3067\u304d\u307e\u305b\u3093", "O System Directory n\u00e3o est\u00e1 dispon\u00edvel com as 2 inst\u00e2ncias ativas", "\u4e24\u4e2a\u5b9e\u4f8b\u90fd\u5728\u8fd0\u884c\u65f6\uff0cSystem Directory \u4e0d\u53ef\u7528");
            a("Continuar otro archivo de guardado", "Continue another save file", "Andere Speicherdatei fortsetzen", "Reprendre un autre fichier de sauvegarde", "Continua un altro file di salvataggio", "\u5225\u306e\u30bb\u30fc\u30d6\u30d5\u30a1\u30a4\u30eb\u304b\u3089\u7d9a\u3051\u308b", "Continuar outro arquivo de salvamento", "\u7ee7\u7eed\u5176\u4ed6\u5b58\u6863\u6587\u4ef6");
        }

    }
}
