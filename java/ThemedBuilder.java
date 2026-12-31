package com.dsemu.drastic;

import android.app.AlertDialog;
import android.content.Context;

/** Ventanas de la app original: siguen el claro/oscuro elegido en la app, no el del telefono. */
public final class ThemedBuilder extends AlertDialog.Builder {
    public ThemedBuilder(Context c) {
        super(c, c.getSharedPreferences("drastic_ui", 0).getBoolean("dark_mode", false)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert);
    }
}
