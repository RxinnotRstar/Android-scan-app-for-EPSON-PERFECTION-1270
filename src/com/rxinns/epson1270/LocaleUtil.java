package com.rxinns.epson1270;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;

import java.util.Locale;

/** Shared locale override so every Activity (and its Toasts/dialogs) follows the selected app language. */
public final class LocaleUtil {
    private LocaleUtil() {}

    public static Context wrap(Context base) {
        String mode = base.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).getString("ui_lang", "auto");
        Locale loc;
        if ("zh".equals(mode)) loc = Locale.SIMPLIFIED_CHINESE;
        else if ("en".equals(mode)) loc = Locale.ENGLISH;
        else {
            Configuration c = base.getResources().getConfiguration();
            Locale sys = Build.VERSION.SDK_INT >= 24 ? (c.getLocales().isEmpty() ? null : c.getLocales().get(0)) : c.locale;
            loc = (sys != null && "zh".equals(sys.getLanguage())) ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
        }
        Configuration nc = new Configuration(base.getResources().getConfiguration());
        nc.setLocale(loc);
        return base.createConfigurationContext(nc);
    }
}
