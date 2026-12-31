package com.dsemu.drastic;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Lee la traza nativa de Android (tombstone en protobuf) y saca senal, direccion, archivo en memoria e hilo. */
final class Tombstone {
    private static final class Field {
        int number;
        long value;
        byte[] bytes;
    }

    private static List<Field> fields(byte[] d) {
        List<Field> out = new ArrayList<Field>();
        int[] p = { 0 };
        while (d != null && p[0] < d.length) {
            long tag = varint(d, p);
            Field f = new Field();
            f.number = (int) (tag >>> 3);
            int type = (int) (tag & 7);
            if (type == 0) {
                f.value = varint(d, p);
            } else if (type == 2) {
                int n = (int) varint(d, p);
                if (n < 0 || n > d.length - p[0]) break;
                f.bytes = java.util.Arrays.copyOfRange(d, p[0], p[0] + n);
                p[0] += n;
            } else if (type == 1 || type == 5) {
                p[0] += type == 1 ? 8 : 4;
            } else {
                break;
            }
            out.add(f);
        }
        return out;
    }

    private static long varint(byte[] d, int[] p) {
        long v = 0;
        for (int s = 0; s < 64 && p[0] < d.length; s += 7) {
            byte b = d[p[0]++];
            v |= (long) (b & 0x7f) << s;
            if (b >= 0) break;
        }
        return v;
    }

    private static long num(List<Field> l, int n) {
        for (Field f : l) if (f.number == n) return f.value;
        return 0;
    }

    private static byte[] sub(List<Field> l, int n) {
        for (Field f : l) if (f.number == n) return f.bytes;
        return null;
    }

    private static String text(List<Field> l, int n) throws Exception {
        byte[] b = sub(l, n);
        return b == null ? "" : new String(b, "UTF-8");
    }

    static String summary(InputStream in) throws Exception {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0 && all.size() < 8 * 1024 * 1024; ) all.write(buf, 0, n);
        List<Field> t = fields(all.toByteArray());
        List<Field> signal = fields(sub(t, 10));
        long tid = num(t, 6), address = num(signal, 9);
        StringBuilder sb = new StringBuilder();
        sb.append("  senal=").append(text(signal, 2)).append(' ').append(text(signal, 4))
                .append(" direccion=0x").append(Long.toHexString(address)).append(" hilo=").append(tid).append('\n');
        for (Field f : t) {
            if (f.number == 17) {   // mapa de memoria
                List<Field> m = fields(f.bytes);
                if (address >= num(m, 1) && address < num(m, 2)) {
                    sb.append("  zona=0x").append(Long.toHexString(num(m, 1))).append("-0x")
                            .append(Long.toHexString(num(m, 2))).append(" desplazamiento=0x")
                            .append(Long.toHexString(num(m, 3))).append(" archivo=").append(text(m, 7)).append('\n');
                }
            } else if (f.number == 16) {   // hilos: solo el que fallo
                List<Field> entry = fields(f.bytes);
                if (num(entry, 1) != tid) continue;
                List<Field> thread = fields(sub(entry, 2));
                sb.append("  nombre del hilo=").append(text(thread, 2)).append('\n');
                int i = 0;
                for (Field b : thread) {
                    if (b.number != 4 || i >= 30) continue;
                    List<Field> frame = fields(b.bytes);
                    sb.append("    #").append(i++).append(" 0x").append(Long.toHexString(num(frame, 1))).append(' ')
                            .append(text(frame, 6)).append(' ').append(text(frame, 4)).append('\n');
                }
            }
        }
        return sb.toString();
    }
}
