package com.carlaunchercp;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * Provider esposto alla sola app gemella CarPlayer (controllo in
 * {@link SyncCP#callerAllowed}). La sua esistenza risveglia il processo
 * anche se il launcher era chiuso, cosi' il cambiamento arriva subito; se
 * l'app e' stata forzata a chiudersi da Android, ci pensa la
 * riconciliazione alla prossima apertura.
 */
public class SyncProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        Context context = getContext();
        if (context == null || !SyncCP.callerAllowed(context)) return null;
        MatrixCursor cursor = new MatrixCursor(new String[]{"key", "value", "ts"});
        for (String key : new String[]{SyncCP.KEY_HFP, SyncCP.KEY_AUDIO}) {
            cursor.addRow(new Object[]{
                    key,
                    SyncCP.localValue(context, key) ? 1 : 0,
                    SyncCP.localTs(context, key)});
        }
        return cursor;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null || !SyncCP.callerAllowed(context)) return null;
        if (!"set".equals(method)) return null;
        if (!SyncCP.KEY_HFP.equals(arg) && !SyncCP.KEY_AUDIO.equals(arg)) return null;
        if (extras == null || !extras.containsKey("value")
                || !extras.containsKey("ts")) {
            return null;
        }
        boolean value = extras.getBoolean("value");
        long ts = extras.getLong("ts");
        if (ts <= 0L || !SyncCP.validTs(ts)) return null;
        boolean localVal = SyncCP.localValue(context, arg);
        long localTs = SyncCP.localTs(context, arg);
        boolean applied;
        if (ts > localTs) {
            SyncCP.applyRemote(context, arg, value, ts);
            applied = true;
        } else {
            // Stesso istante e stesso valore: gia' allineati.
            applied = ts == localTs && value == localVal;
        }
        Bundle result = new Bundle();
        result.putBoolean("applied", applied);
        return result;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
