package com.gomantv.mandotele.nucleo;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Web del mando. Solo atiende a la red de casa y pide un PIN. */
public final class Servidor {
    /** Lo que pone Android. */
    public interface Entorno {
        byte[] archivo(String nombre) throws IOException;

        String leer(String clave);

        void guardar(String clave, String valor);

        /** Pares paquete, nombre. */
        List<String[]> apps();

        byte[] icono(String paquete);

        /** Teles de la red: dirección, nombre. Tarda unos segundos. */
        List<String[]> buscar();

        /** Dirección de este aparato, o null. */
        String propia();
    }

    private static final Map<String, Integer> TECLAS = new HashMap<>();

    static {
        String[] n = {"inicio", "atras", "arriba", "abajo", "izquierda", "derecha", "ok", "subir", "bajar", "power",
                "intro", "borrar", "menu", "play", "siguiente", "anterior", "rebobinar", "avanzar", "mudo",
                "canalmas", "canalmenos", "guia", "ajustes", "entrada", "encender"};
        int[] c = {3, 4, 19, 20, 21, 22, 23, 24, 25, 26, 66, 67, 82, 85, 87, 88, 89, 90, 164, 166, 167, 172, 176, 178, 224};
        for (int i = 0; i < n.length; i++) TECLAS.put(n[i], c[i]);
        for (int i = 0; i < 10; i++) TECLAS.put("n" + i, 7 + i);
    }

    private final Entorno e;
    private final Mando mando;
    private final int puerto;
    private final String monkey;
    private final SecureRandom azar = new SecureRandom();
    private final ExecutorService hilos = Executors.newFixedThreadPool(12);
    private ServerSocket ss;
    private int fallos;
    private long bloqueo;

    public Servidor(Entorno e, Mando mando, int puerto, String monkey) {
        this.e = e;
        this.mando = mando;
        this.puerto = puerto;
        this.monkey = monkey;
    }

    public synchronized void arrancar() throws IOException {
        if (ss != null) return;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(puerto), 50);
        ss = s;
        Thread t = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    Socket c = s.accept();
                    hilos.execute(() -> atender(c));
                } catch (IOException ex) {
                    if (s.isClosed()) return;
                } catch (RuntimeException ex) {
                    return;
                }
            }
        }, "web");
        t.setDaemon(true);
        t.start();
    }

    public synchronized void parar() {
        try {
            if (ss != null) ss.close();
        } catch (IOException ignorada) {
        }
        hilos.shutdownNow();
    }

    public synchronized String pin() {
        String p = e.leer("pin");
        if (p.isEmpty()) {
            p = String.format(Locale.ROOT, "%06d", azar.nextInt(1000000));
            e.guardar("pin", p);
        }
        return p;
    }

    /** PIN nuevo; todos los móviles tienen que volver a entrar. */
    public synchronized void cambiarPin() {
        e.guardar("pin", "");
        e.guardar("claves", "");
        pin();
    }

    // ---- HTTP ----

    private static final class Fallo extends IOException {
        final int codigo;

        Fallo(int codigo, String m) {
            super(m);
            this.codigo = codigo;
        }
    }

    private void atender(Socket c) {
        try (Socket s = c) {
            s.setSoTimeout(10000);
            s.setTcpNoDelay(true);
            InetAddress quien = s.getInetAddress();
            if (!quien.isSiteLocalAddress() && !quien.isLoopbackAddress() && !quien.isLinkLocalAddress()) return;
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            try {
                String[] l = linea(in).split(" ");
                if (l.length < 2) return;
                Map<String, String> cab = new HashMap<>();
                for (String h = linea(in); !h.isEmpty(); h = linea(in)) {
                    int k = h.indexOf(':');
                    if (k > 0 && cab.size() < 60) cab.put(h.substring(0, k).toLowerCase(Locale.ROOT), h.substring(k + 1).trim());
                }
                int n = 0;
                try {
                    if (cab.containsKey("content-length")) n = Integer.parseInt(cab.get("content-length"));
                } catch (NumberFormatException ex) {
                    throw new Fallo(400, "Petición mal formada");
                }
                if (n < 0 || n > 20000) throw new Fallo(413, "Demasiado largo");
                byte[] b = new byte[n];
                for (int i = 0; i < n; ) {
                    int k = in.read(b, i, n - i);
                    if (k < 0) return;
                    i += k;
                }
                int q = l[1].indexOf('?');
                String ruta = q < 0 ? l[1] : l[1].substring(0, q);
                Map<String, String> p = campos(q < 0 ? "" : l[1].substring(q + 1));
                p.putAll(campos(new String(b, StandardCharsets.UTF_8)));
                responder(out, l[0], ruta, p, cab.get("x-clave"));
            } catch (Fallo f) {
                enviar(out, f.codigo, "application/json", bytes("{\"error\":" + js(f.getMessage()) + "}"));
            } catch (java.net.SocketTimeoutException f) {
                // el navegador abrió la conexión y no pidió nada
            } catch (IOException | RuntimeException f) {
                String m = f instanceof IOException && f.getMessage() != null ? f.getMessage() : "Algo ha fallado";
                enviar(out, 502, "application/json", bytes("{\"error\":" + js(m) + "}"));
            }
        } catch (IOException ignorada) {
        }
    }

    private static String linea(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int x = in.read(); x != '\n'; x = in.read()) {
            if (x < 0) break;
            if (x != '\r') o.write(x);
            if (o.size() > 8000) throw new Fallo(431, "Demasiado largo");
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, String> campos(String s) throws IOException {
        Map<String, String> m = new HashMap<>();
        for (String x : s.split("&")) {
            int i = x.indexOf('=');
            try {
                if (i > 0) m.put(URLDecoder.decode(x.substring(0, i), "UTF-8"), URLDecoder.decode(x.substring(i + 1), "UTF-8"));
            } catch (IllegalArgumentException ex) {
                throw new Fallo(400, "Petición mal formada");
            }
        }
        return m;
    }

    private static void enviar(OutputStream o, int cod, String tipo, byte[] b) throws IOException {
        o.write(bytes("HTTP/1.1 " + cod + " X\r\nContent-Type: " + tipo + "\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n\r\n"));
        o.write(b);
        o.flush();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String js(String s) {
        StringBuilder o = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') o.append('\\').append(c);
            else if (c < 32 || c == '<' || c == 0x2028 || c == 0x2029) o.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else o.append(c);
        }
        return o.append('"').toString();
    }

    private void responder(OutputStream o, String metodo, String ruta, Map<String, String> p, String clave) throws IOException {
        if (metodo.equals("GET")) {
            if (ruta.equals("/")) {
                enviar(o, 200, "text/html; charset=utf-8", e.archivo("web.html"));
                return;
            }
            if (ruta.equals("/icono.png")) {
                enviar(o, 200, "image/png", e.archivo("icono.png"));
                return;
            }
        }
        if (!ruta.startsWith("/api/")) throw new Fallo(404, "No existe");
        if (ruta.equals("/api/entrar") && metodo.equals("POST")) {
            json(o, "{\"clave\":" + js(entrar(p.getOrDefault("pin", ""))) + "}");
            return;
        }
        if (clave == null || clave.length() != 32 || !("," + e.leer("claves") + ",").contains("," + clave + ","))
            throw new Fallo(401, "Hay que entrar con el PIN");

        if (metodo.equals("GET")) {
            switch (ruta) {
                case "/api/estado":
                    json(o, "{\"mando\":" + js(mando.estado) + ",\"encendida\":" + mando.encendida
                            + ",\"volumen\":" + mando.volumen + ",\"max\":" + mando.volumenMax
                            + ",\"silencio\":" + mando.silencio
                            + ",\"detalle\":" + js(mando.detalle)
                            + ",\"tele\":" + js(e.leer("tele")) + ",\"nombre\":" + js(e.leer("nombre")) + ",\"propia\":" + propia() + "}");
                    return;
                case "/api/teles":
                    StringBuilder v = new StringBuilder("[");
                    for (String[] x : e.buscar()) {
                        if (x[0].equals(e.propia())) continue;
                        if (v.length() > 1) v.append(',');
                        v.append("{\"ip\":").append(js(x[0])).append(",\"n\":").append(js(x[1])).append('}');
                    }
                    json(o, v.append(']').toString());
                    return;
                case "/api/apps":
                    StringBuilder a = new StringBuilder("[");
                    for (String[] x : apps()) {
                        if (a.length() > 1) a.append(',');
                        a.append("{\"p\":").append(js(x[0])).append(",\"n\":").append(js(x[1])).append('}');
                    }
                    json(o, a.append(']').toString());
                    return;
                case "/api/icono":
                    byte[] i = propia() && conocida(p.getOrDefault("p", "")) ? e.icono(p.get("p")) : null;
                    if (i == null) throw new Fallo(404, "Sin icono");
                    enviar(o, 200, "image/png", i);
                    return;
                case "/api/casa":
                    json(o, casa());
                    return;
                default:
                    throw new Fallo(404, "No existe");
            }
        }
        if (!metodo.equals("POST")) throw new Fallo(405, "No permitido");
        switch (ruta) {
            case "/api/tecla":
                Integer t = TECLAS.get(p.getOrDefault("t", ""));
                if (t == null) throw new Fallo(400, "Tecla desconocida");
                String modo = p.getOrDefault("m", "");
                mando.tecla(t, modo.equals("baja") ? 1 : modo.equals("sube") ? 2 : 3);
                break;
            case "/api/abrir":
                if (!conocida(p.getOrDefault("p", ""))) throw new Fallo(400, "Esa app no está en la tele");
                mando.abrir("market://launch?id=" + p.get("p"));
                break;
            case "/api/texto":
                String x = p.getOrDefault("x", "");
                if (x.isEmpty() || x.length() > 500) throw new Fallo(400, "Escribe algo primero");
                mando.texto(x);
                break;
            case "/api/tele":
                String ip = p.getOrDefault("ip", "").trim();
                if (!ip.matches("(\\d{1,3}\\.){3}\\d{1,3}") || !InetAddress.getByName(ip).isSiteLocalAddress())
                    throw new Fallo(400, "Escribe la IP de la tele, por ejemplo 192.168.1.50");
                if (ip.equals(e.propia())) throw new Fallo(400, "Esa es la dirección de este mismo aparato");
                String nom = p.getOrDefault("n", "").trim();
                e.guardar("tele", ip);
                e.guardar("nombre", nom.isEmpty() ? "Tele" : nom.substring(0, Math.min(40, nom.length())));
                mando.cambiarTele();
                break;
            case "/api/vincular":
                mando.empezarVinculo();
                break;
            case "/api/codigo":
                mando.terminarVinculo(p.getOrDefault("c", ""));
                break;
            case "/api/token":
                String k = p.getOrDefault("token", "").trim();
                if (k.length() > 200) throw new Fallo(400, "Ese token no es válido");
                e.guardar("token", k);
                break;
            case "/api/casa":
                guardarCasa(p);
                break;
            case "/api/casa/borrar":
                synchronized (this) {
                    List<String[]> l = aparatos();
                    l.removeIf(d -> d[0].equals(p.get("id")));
                    guardarAparatos(l);
                }
                break;
            case "/api/casa/pulsar":
                pulsar(p.getOrDefault("id", ""), "1".equals(p.get("on")));
                break;
            default:
                throw new Fallo(404, "No existe");
        }
        json(o, "{\"ok\":true}");
    }

    private static void json(OutputStream o, String s) throws IOException {
        enviar(o, 200, "application/json; charset=utf-8", bytes(s));
    }

    /** Cierto si aún no se ha elegido otra tele. */
    public boolean sinTele() {
        return propia();
    }

    private boolean propia() {
        return e.leer("tele").isEmpty();
    }

    // Las apps de otra tele no se pueden listar por la red: se ofrecen las habituales.
    private static final String[][] HABITUALES = {
            {"com.google.android.youtube.tv", "YouTube"}, {"com.netflix.ninja", "Netflix"},
            {"com.amazon.amazonvideo.livingroom", "Prime Video"}, {"com.disney.disneyplus", "Disney+"},
            {"com.wbd.stream", "HBO Max"}, {"com.rtve.androidtv", "RTVE Play"}, {"com.a3.sgt", "atresplayer"},
            {"com.spotify.tv.android", "Spotify"}, {"com.plexapp.android", "Plex"}, {"org.xbmc.kodi", "Kodi"},
            {"org.videolan.vlc", "VLC"}, {"com.tv.tdtspain", "TDTSpain"}, {"com.gomantv.telelalinea", "Tele La Línea"},
            {"com.android.vending", "Play Store"}, {"com.android.tv.settings", "Ajustes"}};

    private List<String[]> apps() {
        return propia() ? e.apps() : java.util.Arrays.asList(HABITUALES);
    }

    private boolean conocida(String paquete) {
        for (String[] a : apps()) if (a[0].equals(paquete)) return true;
        return false;
    }

    private synchronized String entrar(String pin) throws Fallo {
        long ahora = System.currentTimeMillis();
        if (ahora < bloqueo) throw new Fallo(429, "Demasiados intentos. Espera un minuto");
        if (!MessageDigest.isEqual(bytes(pin.trim()), bytes(pin()))) {
            if (++fallos >= 5) {
                fallos = 0;
                bloqueo = ahora + 60000;
            }
            throw new Fallo(403, "Ese PIN no es correcto");
        }
        fallos = 0;
        StringBuilder k = new StringBuilder();
        for (int i = 0; i < 32; i++) k.append(Character.forDigit(azar.nextInt(16), 16));
        String[] v = e.leer("claves").split(",");
        StringBuilder t = new StringBuilder(k);
        for (int i = 0; i < Math.min(v.length, 19); i++) if (!v[i].isEmpty()) t.append(',').append(v[i]);
        e.guardar("claves", t.toString());
        return k.toString();
    }

    // ---- Luces y enchufes de Alexa, mediante Voice Monkey ----
    // Cada aparato: id, nombre, tipo, disparador de encender, disparador de apagar

    private List<String[]> aparatos() {
        List<String[]> l = new ArrayList<>();
        for (String f : e.leer("casa").split("\n")) {
            String[] d = f.split("\t", -1);
            if (d.length == 5) l.add(d);
        }
        return l;
    }

    private void guardarAparatos(List<String[]> l) {
        StringBuilder s = new StringBuilder();
        for (String[] d : l) s.append(String.join("\t", d)).append('\n');
        e.guardar("casa", s.toString());
    }

    private String casa() {
        StringBuilder s = new StringBuilder("{\"token\":" + !e.leer("token").isEmpty() + ",\"aparatos\":[");
        boolean primero = true;
        for (String[] d : aparatos()) {
            if (!primero) s.append(',');
            primero = false;
            s.append("{\"id\":").append(js(d[0])).append(",\"nombre\":").append(js(d[1])).append(",\"tipo\":").append(js(d[2]))
                    .append(",\"on\":").append(js(d[3])).append(",\"off\":").append(js(d[4])).append('}');
        }
        return s.append("]}").toString();
    }

    private synchronized void guardarCasa(Map<String, String> p) throws Fallo {
        String nombre = p.getOrDefault("nombre", "").replaceAll("\\s+", " ").trim();
        String on = p.getOrDefault("on", "").trim(), off = p.getOrDefault("off", "").trim();
        if (nombre.isEmpty() || nombre.length() > 40) throw new Fallo(400, "Ponle un nombre de hasta 40 letras");
        if (!on.matches("[\\w.-]{1,100}") || !off.matches("[\\w.-]{1,100}"))
            throw new Fallo(400, "Copia los dos ID tal como salen en Voice Monkey");
        String tipo = "enchufe".equals(p.get("tipo")) ? "enchufe" : "luz";
        List<String[]> l = aparatos();
        String id = p.getOrDefault("id", "");
        for (String[] d : l) {
            if (d[0].equals(id)) {
                d[1] = nombre;
                d[2] = tipo;
                d[3] = on;
                d[4] = off;
                guardarAparatos(l);
                return;
            }
        }
        if (l.size() >= 60) throw new Fallo(400, "Ya hay 60 aparatos");
        l.add(new String[]{Long.toString(Math.abs(azar.nextLong()), 36), nombre, tipo, on, off});
        guardarAparatos(l);
    }

    private void pulsar(String id, boolean on) throws IOException {
        List<String> ids = new ArrayList<>();
        for (String[] d : aparatos()) if (d[0].equals(id) || id.equals("todos")) ids.add(on ? d[3] : d[4]);
        if (ids.isEmpty()) throw new Fallo(404, "Ese aparato ya no está");
        String token = e.leer("token");
        if (token.isEmpty()) throw new Fallo(400, "Falta el token de Voice Monkey");
        for (int i = 0; i < ids.size(); i += 10)
            llamar(token, String.join(",", ids.subList(i, Math.min(i + 10, ids.size()))));
    }

    private void llamar(String token, String ids) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(monkey + "/trigger").openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try {
            try (OutputStream o = c.getOutputStream()) {
                o.write(bytes("{\"token\":" + js(token) + ",\"device\":" + js(ids) + "}"));
            }
            int cod = c.getResponseCode();
            ByteArrayOutputStream r = new ByteArrayOutputStream();
            try (InputStream in = cod < 400 ? c.getInputStream() : c.getErrorStream()) {
                byte[] b = new byte[2000];
                for (int n; in != null && r.size() < 20000 && (n = in.read(b)) > 0; ) r.write(b, 0, n);
            }
            String t = r.toString("UTF-8");
            if (t.contains("INVALID_TOKEN") || t.contains("UNAUTHORIZED")) throw new Fallo(502, "Voice Monkey no acepta el token");
            if (t.contains("DEVICE_NOT_FOUND")) throw new Fallo(502, "Voice Monkey no encuentra ese ID");
            if (t.contains("MONTHLY_QUOTA")) throw new Fallo(502, "Has gastado el cupo mensual de Voice Monkey");
            if (cod >= 400) throw new Fallo(502, "Voice Monkey ha respondido con un error (" + cod + ")");
            if (t.contains("PARTIAL")) throw new Fallo(502, "Algunos aparatos no han respondido");
        } catch (Fallo f) {
            throw f;
        } catch (IOException f) {
            throw new Fallo(502, "No se pudo hablar con Voice Monkey. Mira si la tele tiene internet");
        } finally {
            c.disconnect();
        }
    }
}
