package com.gomantv.mandotele;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Deja la web en marcha al encender la tele o actualizar la app. */
public class Arranque extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) Servicio.arrancar(c);
    }
}
