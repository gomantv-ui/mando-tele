package com.gomantv.mandotele.nucleo;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** Mando de Google TV: se vincula una vez con un código y después envía las teclas. */
public final class Mando {
    private static final int FUNCIONES = 1 | 2 | 4 | 32 | 64 | 512;

    public interface Direcciones {
        String[] lista();
    }

    private final File archivo;
    private final Direcciones dirs;
    private final int puertoMando, puertoVincular;
    private Certificado id;

    private volatile SSLSocket socket;
    private OutputStream salida;
    private SSLSocket vinculo;
    private Thread hilo;
    private volatile boolean activo, listo;
    private int rechazos;

    public volatile String estado = "conectando";
    /** Último fallo, para poder saber qué pasa si no conecta. */
    public volatile String detalle = "";
    public volatile boolean encendida;
    public volatile int volumen, volumenMax;
    public volatile boolean silencio;
    private volatile int funciones = FUNCIONES;
    private volatile long imeApp, imeCampo;

    public Mando(File archivo, Direcciones dirs, int puertoMando, int puertoVincular) {
        this.archivo = archivo;
        this.dirs = dirs;
        this.puertoMando = puertoMando;
        this.puertoVincular = puertoVincular;
    }

    private synchronized Certificado id() throws IOException {
        try {
            if (id == null) id = new Certificado(archivo);
            return id;
        } catch (Exception e) {
            throw new IOException("No se pudo crear la identidad del mando", e);
        }
    }

    private SSLSocket conectar(int puerto) throws IOException {
        IOException fallo = new IOException("Sin red");
        for (String d : dirs.lista()) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(d, puerto), 3000);
                s.setTcpNoDelay(true);
                SSLSocket t = (SSLSocket) id().fabrica.createSocket(s, d, puerto, true);
                t.setSoTimeout(16000);
                t.startHandshake();
                t.getSession().invalidate(); // siempre conexión nueva, sin reutilizar sesión
                return t;
            } catch (IOException e) {
                fallo = e;
                try {
                    s.close();
                } catch (IOException ignorada) {
                }
            }
        }
        throw fallo;
    }

    public synchronized void arrancar() {
        if (activo) return;
        activo = true;
        hilo = new Thread(this::bucle, "mando");
        hilo.setDaemon(true);
        hilo.start();
    }

    public synchronized void parar() {
        activo = false;
        cerrar(socket);
        if (hilo != null) hilo.interrupt();
    }

    /** Se ha elegido otra tele: olvida la anterior. */
    public synchronized void cambiarTele() {
        cerrar(vinculo);
        vinculo = null;
        marca().delete();
        rechazos = 0;
        encendida = false;
        volumenMax = 0;
        estado = "conectando";
        detalle = "";
        cerrar(socket);
        if (hilo != null) hilo.interrupt();
    }

    private void bucle() {
        while (activo) {
            boolean estuvo = false;
            try {
                SSLSocket s = conectar(puertoMando);
                socket = s;
                synchronized (this) {
                    salida = s.getOutputStream();
                }
                while (activo) {
                    atender(Proto.recibir(s.getInputStream()));
                    estuvo |= listo;
                }
            } catch (IOException | RuntimeException e) {
                detalle = explicar(e);
                // Una tele que no nos conoce corta nada más empezar.
                boolean rechazo = !estuvo && (e instanceof SSLException || e instanceof java.io.EOFException);
                if (rechazo && marca().exists() && ++rechazos >= 3) marca().delete();
                estado = !marca().exists() ? "sin_vincular" : estuvo ? "conectando" : "sin_servicio";
            }
            if (estuvo) rechazos = 0;
            listo = false;
            cerrar(socket);
            socket = null;
            if (!activo) return;
            try {
                Thread.sleep(estuvo ? 1000 : 5000);
            } catch (InterruptedException e) {
                if (!activo) return;
            }
        }
    }

    /** Existe cuando la tele ya nos ha aceptado. */
    private File marca() {
        return new File(archivo.getPath() + ".vinculado");
    }

    private static String explicar(Throwable e) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; e != null && i < 4; e = e.getCause(), i++)
            s.append(i > 0 ? " < " : "").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
        return s.toString();
    }

    private void atender(Proto.Leido m) throws IOException {
        if (m.tiene(1)) {
            funciones = FUNCIONES & (int) m.msg(1).num(1);
            enviar(new Proto().msg(1, new Proto().num(1, funciones).msg(2, new Proto()
                    .num(3, 1).txt(4, "1").txt(5, "atvremote").txt(6, "1.0.0"))));
        } else if (m.tiene(2)) {
            enviar(new Proto().msg(2, new Proto().num(1, funciones)));
        } else if (m.tiene(8)) {
            enviar(new Proto().msg(9, new Proto().num(1, m.msg(8).num(1))));
        } else if (m.tiene(20)) {
            Proto.Leido i = m.msg(20);
            imeApp = i.msg(1).num(1);
            imeCampo = i.msg(2).num(1);
        } else if (m.tiene(21)) {
            if (imeApp == 0) imeApp = m.msg(21).num(1);
            if (imeCampo == 0) imeCampo = m.msg(21).num(2);
        } else if (m.tiene(22)) {
            if (m.msg(22).tiene(2)) imeCampo = m.msg(22).msg(2).num(1);
        } else if (m.tiene(40)) {
            encendida = m.msg(40).num(1) != 0;
            listo = true;
            detalle = "";
            estado = "listo";
        } else if (m.tiene(50)) {
            Proto.Leido v = m.msg(50);
            volumenMax = (int) v.num(6);
            volumen = (int) v.num(7);
            silencio = v.num(8) != 0;
        }
    }

    private synchronized void enviar(Proto p) throws IOException {
        if (socket == null || salida == null) throw new IOException("El mando no está conectado");
        salida.write(p.trama());
        salida.flush();
    }

    private void exigir() throws IOException {
        if (!listo) throw new IOException("sin_vincular".equals(estado)
                ? "Falta vincular el mando" : "La tele no responde. Prueba en unos segundos");
    }

    /** modo: 3 pulsación, 1 empieza a mantener, 2 suelta. */
    public void tecla(int codigo, int modo) throws IOException {
        exigir();
        enviar(new Proto().msg(10, new Proto().num(1, codigo).num(2, modo)));
    }

    public void abrir(String enlace) throws IOException {
        exigir();
        enviar(new Proto().msg(90, new Proto().txt(1, enlace)));
    }

    public void texto(String t) throws IOException {
        exigir();
        Proto campo = new Proto().num(1, t.length()).num(2, t.length()).txt(3, t);
        enviar(new Proto().msg(21, new Proto().num(1, imeApp).num(2, imeCampo)
                .msg(3, new Proto().num(1, 1).msg(2, campo))));
    }

    // ---- Vincular ----

    private static Proto base() {
        return new Proto().num(1, 2).num(2, 200);
    }

    /** Hace que la tele muestre un código de 6 caracteres. */
    public synchronized void empezarVinculo() throws IOException {
        cerrar(vinculo);
        SSLSocket s = conectar(puertoVincular);
        try {
            Proto cod = new Proto().num(1, 3).num(2, 6);
            pedir(s, base().msg(10, new Proto().txt(1, "atvremote").txt(2, "Mando Tele")), 11);
            pedir(s, base().msg(20, new Proto().msg(1, cod).num(3, 1)), 20);
            pedir(s, base().msg(30, new Proto().msg(1, cod).num(2, 1)), 31);
            vinculo = s;
        } catch (IOException e) {
            cerrar(s);
            throw e;
        }
    }

    public synchronized void terminarVinculo(String codigo) throws IOException {
        SSLSocket s = vinculo;
        if (s == null) throw new IOException("Pulsa primero en Vincular");
        String c = codigo.trim();
        if (!c.matches("[0-9a-fA-F]{6}")) throw new IOException("El código tiene 6 caracteres: números y letras de la A a la F");
        byte[] cod = new byte[3];
        for (int i = 0; i < 3; i++) cod[i] = (byte) Integer.parseInt(c.substring(i * 2, i * 2 + 2), 16);
        byte[] h;
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            RSAPublicKey mia = (RSAPublicKey) id().cert.getPublicKey();
            RSAPublicKey suya = (RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey();
            for (BigInteger n : new BigInteger[]{mia.getModulus(), mia.getPublicExponent(),
                    suya.getModulus(), suya.getPublicExponent()}) d.update(sinSigno(n));
            d.update(cod, 1, 2);
            h = d.digest();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("No se pudo comprobar el código", e);
        }
        if (h[0] != cod[0]) throw new IOException("Ese código no es correcto. Míralo otra vez en la tele");
        try {
            pedir(s, base().msg(40, new Proto().bytes(1, h)), 41);
        } finally {
            cerrar(s);
            vinculo = null;
        }
        marca().createNewFile();
        rechazos = 0;
        estado = "conectando";
        if (hilo != null) hilo.interrupt();
    }

    private static void pedir(SSLSocket s, Proto p, int espera) throws IOException {
        s.getOutputStream().write(p.trama());
        s.getOutputStream().flush();
        try {
            Proto.Leido r = Proto.recibir(s.getInputStream());
            if (r.num(2) != 200 || !r.tiene(espera)) throw new IOException("La tele ha rechazado la vinculación");
        } catch (SocketTimeoutException e) {
            throw new IOException("La tele no contesta");
        }
    }

    private static byte[] sinSigno(BigInteger n) {
        byte[] b = n.toByteArray();
        return b.length > 1 && b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    private static void cerrar(Socket s) {
        try {
            if (s != null) s.close();
        } catch (IOException ignorada) {
        }
    }
}
