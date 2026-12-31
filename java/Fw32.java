package com.dsemu.drastic;

import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

/** 32 bits: lo que en 64 bits hace el nucleo (firmware.c) y aqui tiene que hacer la app, porque el motor es cerrado. */
public final class Fw32 {
    private static final int SIZE = 0x40000;
    private static final String BOOT = "nds_firmware_boot.bin";
    private static final String SYNC = "nds_firmware_boot.sync";
    /** Lo crea el motor parchado cuando la consola se apaga (registro de energia, bit 6). */
    private static File offFile() {
        return new File("/data/data/com.dsemu.drastic/files/"
                + (Multiplayer.isSecond() ? "poweroff2b.flag" : "poweroff32.flag"));
    }

    public static boolean poweredOff() {
        return biosEngine() && offFile().exists();
    }

    /** true si este proceso tiene cargado el motor con arranque por firmware. */
    private static boolean biosEngine() {
        return Multiplayer.biosLoaded32();
    }

    /** Archivo de firmware que usa el motor: el mismo criterio que 64 bits (copia propia al arrancar por firmware). */
    public static String gameFw() {
        return biosEngine() ? BOOT : "nds_firmware_modified.bin";
    }

    private static Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method m = Class.forName("com.dsemu.drastic.Multiplayer").getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    private static Object context() throws Exception {
        for (String n : new String[] { "appRef", "current" }) {
            Field f = Class.forName("com.dsemu.drastic.Multiplayer").getDeclaredField(n);
            f.setAccessible(true);
            Object c = f.get(null);
            if (c != null) return c;
        }
        return null;
    }

    private static byte[] read(Object c, String name, int len) throws Exception {
        return (byte[]) call("readSysBytes", new Class<?>[] { Class.forName("android.content.Context"), String.class,
                int.class }, c, name, len);
    }

    private static boolean write(Object c, String name, byte[] data) throws Exception {
        return (Boolean) call("writeSysBytes", new Class<?>[] { Class.forName("android.content.Context"),
                String.class, byte[].class }, c, name, data);
    }

    /** MAC del nds_firmware.bin de la carpeta fija (en 64 bits el nucleo redirige ahi), o null. */
    public static byte[] fixedMac(Object c) {
        try {
            File d = (File) call("fwDir", new Class<?>[] { Class.forName("android.content.Context") }, c);
            RandomAccessFile f = new RandomAccessFile(new File(d, "nds_firmware.bin"), "r");
            try {
                byte[] m = new byte[6];
                f.seek(0x36);
                f.readFully(m);
                boolean ok = (Boolean) call("macUsable", new Class<?>[] { byte[].class }, (Object) m);
                return ok ? m : null;
            } finally {
                f.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static int crc16(int crc, byte[] d, int off, int len) {
        for (int i = off; i < off + len; i++) {
            crc ^= d[i] & 0xff;
            for (int k = 0; k < 8; k++) crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xa001 : crc >>> 1;
        }
        return crc;
    }

    private static void put16(byte[] d, int off, int v) {
        d[off] = (byte) v;
        d[off + 1] = (byte) (v >> 8);
    }

    /** Ajustes de la instancia actual: f0.h es la 1 y f0.hB la copia de la 2 (en la 1, hB esta vacia). */
    private static Object appSetting(String name) throws Exception {
        boolean second = (Boolean) call("isSecond", new Class<?>[0]);
        Field f = Class.forName(second ? "f0.hB" : "f0.h").getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static int setting(String name) throws Exception {
        return (Integer) appSetting(name);
    }

    private static Thread watcher;

    private static Object current() throws Exception {
        Field f = Class.forName("com.dsemu.drastic.Multiplayer").getDeclaredField("current");
        f.setAccessible(true);
        return f.get(null);
    }

    /** Si la consola se apago y el juego no se cerro solo (pantalla negra), reinicia la app; al volver se abre la
     *  lista de juegos (Multiplayer.restartSecond deja la marca y openListAfterPowerOff la usa). */
    private static synchronized void watchPowerOff() {
        if (watcher != null) watcher.interrupt();
        watcher = new Thread("poweroff32") {
            @Override
            public void run() {
                try {
                    Object first = null;
                    File off = offFile();
                    while (!off.exists()) {
                        if (first == null) first = current();
                        Thread.sleep(250);
                    }
                    Thread.sleep(2000);   // si el cierre normal funciona, el proceso muere antes
                    try {
                        Class.forName("com.dsemu.drastic.Multiplayer").getMethod("quit32").invoke(null);
                    } catch (Throwable ignored) {
                    }
                    Object a = current();
                    if (a == null) a = first;
                    if (a == null) return;
                    Class.forName("com.dsemu.drastic.ThemedActivity")
                            .getMethod("restartApp", Class.forName("android.app.Activity")).invoke(null, a);
                } catch (InterruptedException ignored) {
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
        };
        watcher.setDaemon(true);
        watcher.start();
    }

    /** Antes de startGame: borra la marca de apagado y deja lista la copia de arranque del firmware. */
    public static void prepare() {
        try {
            offFile().delete();
            if (!biosEngine()) return;
            watchPowerOff();
            Object c = context();
            if (c == null) return;
            byte[] img = read(c, BOOT, SIZE);
            boolean first = img == null;
            if (first) img = read(c, "nds_firmware.bin", SIZE);
            if (img == null) img = read(c, "nds_firmware_modified.bin", SIZE);
            if (img == null) return;
            byte[] before = img.clone();

            Class<?> ctx = Class.forName("android.content.Context");
            boolean second = (Boolean) call("isSecond", new Class<?>[0]);
            byte[] mac = (byte[]) call(second ? "mac2Now" : "mac1Base", new Class<?>[] { ctx }, c);
            if (mac != null && !Arrays.equals(mac, Arrays.copyOfRange(img, 0x36, 0x3c))) {
                System.arraycopy(mac, 0, img, 0x36, 6);
                if (new String(img, 8, 4, "ISO-8859-1").equals("MACP")) {
                    int len = (img[0x2c] & 0xff) | ((img[0x2d] & 0xff) << 8);
                    if (len > 0x1d4) len = 0x138;
                    put16(img, 0x2a, crc16(0, img, 0x2c, len));
                }
            }

            /* los mismos datos que la app le pasa al motor (Ajustes de sistema) */
            String nick = (String) appSetting("K");
            if (nick == null) nick = "";
            if (nick.length() > 10) nick = nick.substring(0, 10);
            int lang = setting("G") & 7, color = setting("H") & 15, month = setting("I"), day = setting("J");
            int want = 0x811c9dc5;
            for (int i = 0; i < nick.length(); i++) want = (want ^ nick.charAt(i)) * 16777619;
            for (int v : new int[] { 0xffff, lang, color, month, day }) want = (want ^ v) * 16777619;
            byte[] w = { (byte) want, (byte) (want >> 8), (byte) (want >> 16), (byte) (want >> 24) };

            /* como firmware_boot_sync: si la app no cambio nada, se respeta lo puesto dentro del menu del DS */
            boolean sync = first || !Arrays.equals(w, read(c, SYNC, 4));
            if (sync) {
                for (int o : new int[] { 0x3fe00, 0x3ff00 }) {
                    if (((img[o] | img[o + 1]) == 0) || ((img[o] & img[o + 1]) == -1)) put16(img, o, 5);
                    img[o + 2] = (byte) color;
                    img[o + 3] = (byte) month;   /* la app guarda el mes de 1 a 12 */
                    img[o + 4] = (byte) day;
                    if (nick.length() > 0) {
                        Arrays.fill(img, o + 6, o + 26, (byte) 0);
                        for (int i = 0; i < nick.length(); i++) put16(img, o + 6 + 2 * i, nick.charAt(i));
                        put16(img, o + 26, nick.length());
                    }
                    img[o + 0x64] = (byte) ((img[o + 0x64] & ~7) | lang);
                    put16(img, o + 0x72, crc16(0xffff, img, o, 0x70));
                }
            }
            if ((first || !Arrays.equals(before, img)) && !write(c, BOOT, img)) return;
            if (sync) write(c, SYNC, w);
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }
}
