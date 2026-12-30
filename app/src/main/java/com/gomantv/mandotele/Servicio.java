package com.gomantv.mandotele;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.wifi.WifiManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;
import com.gomantv.mandotele.nucleo.Mando;
import com.gomantv.mandotele.nucleo.Servidor;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Mantiene la web y el mando funcionando aunque se vea otra app. */
public class Servicio extends Service implements Servidor.Entorno {
    static final int PUERTO = 8090;
    static volatile Servidor servidor;
    static volatile Mando mando;
    static volatile String error;
    private WifiManager.WifiLock wifi;
    private SharedPreferences datos;

    static void arrancar(Context c) {
        Intent i = new Intent(c, Servicio.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** Dirección de la tele en la red de casa, o null si no hay. */
    static String ip() {
        String r = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()
                            && (r == null || n.getName().startsWith("wlan") || n.getName().startsWith("eth"))) r = a.getHostAddress();
                }
            }
        } catch (IOException | RuntimeException ignorada) {
        }
        return r;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("web", "Web del mando", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, (Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "web") : new Notification.Builder(this)).setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("Mando Tele").setContentText("La web del mando está encendida")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build());
        datos = getSharedPreferences("mando", MODE_PRIVATE);
        WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (w != null) {
            wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mando");
            wifi.acquire();
        }
        Mando m = new Mando(new File(getFilesDir(), "mando.p12"), () -> {
            String tele = leer("tele");
            if (!tele.isEmpty()) return new String[]{tele};
            String ip = ip();
            return ip == null ? new String[]{"127.0.0.1"} : new String[]{"127.0.0.1", ip};
        }, 6466, 6467);
        m.arrancar();
        mando = m;
        Servidor s = new Servidor(this, m, PUERTO, "https://api-v3.voicemonkey.io");
        try {
            s.arrancar();
            error = null;
        } catch (IOException e) {
            error = "No se pudo abrir la web: " + e.getMessage();
        }
        servidor = s;
    }

    @Override
    public int onStartCommand(Intent i, int f, int id) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (servidor != null) servidor.parar();
        if (mando != null) mando.parar();
        servidor = null;
        mando = null;
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    // ---- Lo que necesita la web ----

    @Override
    public byte[] archivo(String nombre) throws IOException {
        try (InputStream in = getAssets().open(nombre)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    @Override
    public String leer(String clave) {
        return datos.getString(clave, "");
    }

    @Override
    public void guardar(String clave, String valor) {
        datos.edit().putString(clave, valor).apply();
    }

    @Override
    public String propia() {
        return ip();
    }

    /** Busca Google TV en la red de casa por el anuncio de su propio mando. */
    @Override
    public synchronized List<String[]> buscar() {
        NsdManager nsd = (NsdManager) getSystemService(NSD_SERVICE);
        BlockingQueue<NsdServiceInfo> vistos = new LinkedBlockingQueue<>();
        Map<String, String> r = new LinkedHashMap<>();
        NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String t) {
            }

            public void onDiscoveryStopped(String t) {
            }

            public void onStartDiscoveryFailed(String t, int c) {
            }

            public void onStopDiscoveryFailed(String t, int c) {
            }

            public void onServiceFound(NsdServiceInfo i) {
                vistos.add(i);
            }

            public void onServiceLost(NsdServiceInfo i) {
            }
        };
        nsd.discoverServices("_androidtvremote2._tcp.", NsdManager.PROTOCOL_DNS_SD, l);
        try {
            long fin = System.currentTimeMillis() + 6000;
            for (long q; (q = fin - System.currentTimeMillis()) > 0; ) {
                NsdServiceInfo i = vistos.poll(q, TimeUnit.MILLISECONDS);
                if (i == null) break;
                CountDownLatch listo = new CountDownLatch(1); // se resuelven de una en una
                nsd.resolveService(i, new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo x, int c) {
                        listo.countDown();
                    }

                    public void onServiceResolved(NsdServiceInfo x) {
                        if (x.getHost() instanceof Inet4Address) {
                            synchronized (r) {
                                r.put(x.getHost().getHostAddress(), x.getServiceName());
                            }
                        }
                        listo.countDown();
                    }
                });
                listo.await(3, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            try {
                nsd.stopServiceDiscovery(l);
            } catch (RuntimeException ignorada) {
            }
        }
        List<String[]> o = new ArrayList<>();
        synchronized (r) {
            for (Map.Entry<String, String> e : r.entrySet()) o.add(new String[]{e.getKey(), e.getValue()});
        }
        return o;
    }

    private List<String[]> apps;
    private long appsHora;

    @Override
    public synchronized List<String[]> apps() {
        if (apps != null && System.currentTimeMillis() - appsHora < 60000) return apps;
        PackageManager pm = getPackageManager();
        Map<String, String> m = new LinkedHashMap<>();
        for (String c : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER})
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(c), 0))
                m.putIfAbsent(r.activityInfo.packageName, r.loadLabel(pm).toString());
        m.remove(getPackageName());
        List<String[]> l = new ArrayList<>();
        for (Map.Entry<String, String> e : m.entrySet())
            l.add(new String[]{e.getKey(), e.getValue().isEmpty() ? e.getKey() : e.getValue()});
        l.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        apps = l;
        appsHora = System.currentTimeMillis();
        return l;
    }

    @Override
    public byte[] icono(String paquete) {
        try {
            PackageManager pm = getPackageManager();
            Drawable d = null;
            Intent tv = pm.getLeanbackLaunchIntentForPackage(paquete);
            if (tv != null) d = pm.getActivityBanner(tv);
            if (d == null) d = pm.getApplicationBanner(paquete);
            boolean banner = d != null;
            if (!banner) d = pm.getApplicationIcon(paquete);
            Bitmap b = Bitmap.createBitmap(banner ? 320 : 180, 180, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, b.getWidth(), b.getHeight());
            d.draw(new Canvas(b));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            b.recycle();
            return o.toByteArray();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }
}
