package com.gomantv.mandotele;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.gomantv.mandotele.nucleo.Mando;
import com.gomantv.mandotele.nucleo.Servidor;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/** Pantalla de la tele: dirección, PIN y código QR. */
public class MainActivity extends Activity {
    private final Handler mano = new Handler(Looper.getMainLooper());
    private TextView direccion, pin, estado;
    private ImageView qr;
    private String pintado = "";
    private final Runnable refresco = new Runnable() {
        @Override
        public void run() {
            pintar();
            mano.postDelayed(this, 1000);
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView texto(LinearLayout l, String t, float sp, int color, boolean fuerte, int arriba) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (fuerte) v.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(arriba);
        l.addView(v, p);
        return v;
    }

    private GradientDrawable forma(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Servicio.arrancar(this);
        int gris = 0xFF9AA4B8;
        LinearLayout raiz = new LinearLayout(this);
        raiz.setGravity(Gravity.CENTER_VERTICAL);
        raiz.setPadding(dp(64), dp(32), dp(64), dp(32));
        LinearLayout izq = new LinearLayout(this);
        izq.setOrientation(LinearLayout.VERTICAL);
        raiz.addView(izq, new LinearLayout.LayoutParams(0, -2, 1));
        texto(izq, "Mando Tele", 34, Color.WHITE, true, 0);
        texto(izq, "Escanea el código con el móvil, o abre esta dirección en un aparato de tu wifi:", 16, gris, false, 8);
        direccion = texto(izq, "", 26, 0xFF8FB5FF, true, 14);
        texto(izq, "PIN", 14, gris, false, 20);
        pin = texto(izq, "", 40, Color.WHITE, true, 0);
        pin.setLetterSpacing(0.15f);
        estado = texto(izq, "", 16, gris, false, 16);
        Button nuevo = new Button(this);
        nuevo.setText("Cambiar PIN y desconectar móviles");
        nuevo.setAllCaps(false);
        nuevo.setTextSize(15);
        nuevo.setTextColor(Color.WHITE);
        nuevo.setPadding(dp(20), 0, dp(20), 0);
        StateListDrawable f = new StateListDrawable();
        f.addState(new int[]{android.R.attr.state_focused}, forma(0xFF2F62C9));
        f.addState(new int[]{}, forma(0xFF232936));
        nuevo.setBackground(f);
        nuevo.setOnClickListener(v -> {
            Servidor s = Servicio.servidor;
            if (s == null) return;
            s.cambiarPin();
            pintar();
            Toast.makeText(this, "PIN cambiado", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(48));
        p.topMargin = dp(22);
        izq.addView(nuevo, p);
        qr = new ImageView(this);
        LinearLayout.LayoutParams q = new LinearLayout.LayoutParams(dp(280), dp(280));
        q.leftMargin = dp(48);
        raiz.addView(qr, q);
        setContentView(raiz);
    }

    private void pintar() {
        Servidor s = Servicio.servidor;
        Mando m = Servicio.mando;
        if (s == null || m == null) return;
        String ip = Servicio.ip(), n = s.pin();
        pin.setText(n);
        direccion.setText(ip == null ? "La tele no está conectada a la red" : "http://" + ip + ":" + Servicio.PUERTO);
        String e;
        if (Servicio.error != null) e = Servicio.error;
        else if (s.sinTele()) e = "Entra en la web para elegir qué tele quieres manejar.";
        else if (m.estado.equals("listo")) e = "✓ Mando vinculado. Ya puedes salir de esta pantalla.";
        else if (m.estado.equals("sin_vincular")) e = "Falta vincular el mando: entra en la web y pulsa «Mostrar código en la tele».";
        else e = "Conectando con el mando de la tele…";
        estado.setText(e);
        String url = ip == null ? "" : "http://" + ip + ":" + Servicio.PUERTO + "/#" + n;
        if (url.equals(pintado)) return;
        pintado = url;
        if (url.isEmpty()) qr.setImageDrawable(null);
        else try {
            BitMatrix x = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 600, 600);
            int[] c = new int[600 * 600];
            for (int i = 0; i < c.length; i++) c[i] = x.get(i % 600, i / 600) ? Color.BLACK : Color.WHITE;
            qr.setImageBitmap(Bitmap.createBitmap(c, 600, 600, Bitmap.Config.ARGB_8888));
        } catch (WriterException ignorada) {
            qr.setImageDrawable(null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        mano.post(refresco);
    }

    @Override
    protected void onPause() {
        mano.removeCallbacks(refresco);
        super.onPause();
    }
}
