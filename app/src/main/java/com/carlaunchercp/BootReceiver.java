package com.carlaunchercp;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

/**
 * All'accensione dell'auto porta in primo piano il launcher, cosi' la ripresa
 * automatica della traccia puo' partire anche sui firmware che all'avvio mostrano
 * un'altra schermata o ritardano la home. Agisce solo se questo launcher e' davvero
 * la home predefinita: se il guidatore usa un altro launcher, non deve rubargli
 * lo schermo a ogni accensione.
 */
public class BootReceiver extends BroadcastReceiver {

    static final String EXTRA_AUTO_RESUME = "com.carlaunchercp.AUTO_RESUME";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        if (!new Prefs(context).resumeMedia()) return;
        if (!isDefaultHome(context)) return;
        Intent launch = new Intent(context, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        launch.putExtra(EXTRA_AUTO_RESUME, true);
        try {
            context.startActivity(launch);
        } catch (Exception ignored) {
            // Alcuni firmware bloccano l'avvio da ricevitore: la home verra' comunque
            // mostrata dal sistema e la ripresa partira' dal primo resume.
        }
    }

    private boolean isDefaultHome(Context context) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo info = context.getPackageManager()
                    .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (info == null || info.activityInfo == null) return false;
            ComponentName component = new ComponentName(info.activityInfo.packageName,
                    info.activityInfo.name);
            return component.getPackageName().equals(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }
}
