package com.gomantv.mandotele.nucleo;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Lo mínimo de protobuf que hace falta para hablar con la tele. */
final class Proto {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    Proto num(int campo, long v) {
        varint(out, (long) campo << 3);
        varint(out, v);
        return this;
    }

    Proto bytes(int campo, byte[] b) {
        varint(out, ((long) campo << 3) | 2);
        varint(out, b.length);
        out.write(b, 0, b.length);
        return this;
    }

    Proto txt(int campo, String s) {
        return bytes(campo, s.getBytes(StandardCharsets.UTF_8));
    }

    Proto msg(int campo, Proto p) {
        return bytes(campo, p.out.toByteArray());
    }

    /** Mensaje precedido de su longitud, tal como viaja por la red. */
    byte[] trama() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, out.size());
        byte[] b = out.toByteArray();
        o.write(b, 0, b.length);
        return o.toByteArray();
    }

    private static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7FL) != 0) {
            o.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
    }

    /** Mensaje recibido: campo -> último valor (Long o byte[]). */
    static final class Leido {
        private final Map<Integer, Object> c = new HashMap<>();

        boolean tiene(int campo) {
            return c.containsKey(campo);
        }

        long num(int campo) {
            Object o = c.get(campo);
            return o instanceof Long ? (Long) o : 0;
        }

        String txt(int campo) {
            Object o = c.get(campo);
            return o instanceof byte[] ? new String((byte[]) o, StandardCharsets.UTF_8) : "";
        }

        Leido msg(int campo) throws IOException {
            Object o = c.get(campo);
            return leer(o instanceof byte[] ? (byte[]) o : new byte[0]);
        }
    }

    static Leido leer(byte[] b) throws IOException {
        Leido r = new Leido();
        int[] p = {0};
        while (p[0] < b.length) {
            long clave = varint(b, p);
            int campo = (int) (clave >>> 3);
            switch ((int) (clave & 7)) {
                case 0:
                    r.c.put(campo, varint(b, p));
                    break;
                case 1:
                    p[0] += 8;
                    break;
                case 2:
                    int n = (int) varint(b, p);
                    if (n < 0 || n > b.length - p[0]) throw new IOException("Mensaje mal formado");
                    byte[] v = new byte[n];
                    System.arraycopy(b, p[0], v, 0, n);
                    p[0] += n;
                    r.c.put(campo, v);
                    break;
                case 5:
                    p[0] += 4;
                    break;
                default:
                    throw new IOException("Mensaje mal formado");
            }
        }
        return r;
    }

    private static long varint(byte[] b, int[] p) throws IOException {
        long v = 0;
        for (int s = 0; s < 64; s += 7) {
            if (p[0] >= b.length) throw new IOException("Mensaje mal formado");
            byte x = b[p[0]++];
            v |= (long) (x & 0x7F) << s;
            if (x >= 0) return v;
        }
        throw new IOException("Mensaje mal formado");
    }

    static Leido recibir(InputStream in) throws IOException {
        int n = 0;
        for (int s = 0; ; s += 7) {
            int x = in.read();
            if (x < 0) throw new EOFException("La tele ha cerrado la conexión");
            n |= (x & 0x7F) << s;
            if (x < 0x80) break;
            if (s > 21) throw new IOException("Mensaje mal formado");
        }
        if (n > 1 << 20) throw new IOException("Mensaje demasiado largo");
        byte[] b = new byte[n];
        int leido = 0;
        while (leido < n) {
            int k = in.read(b, leido, n - leido);
            if (k < 0) throw new EOFException("La tele ha cerrado la conexión");
            leido += k;
        }
        return leer(b);
    }
}
