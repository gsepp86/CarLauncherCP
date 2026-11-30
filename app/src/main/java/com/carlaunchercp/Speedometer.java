package com.carlaunchercp;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;

/**
 * GPS speed source for the speed card.
 *
 * <p>A receiver left standing still keeps inventing a speed: the position wanders a few metres
 * and the reported speed can jump to 20-30 km/h with nothing moving. The reported speed is
 * therefore never believed on its own: the ground actually covered over a window of a few
 * seconds is measured, the fix noise is subtracted from it, and a car that covered no ground is
 * reported as stopped no matter what the receiver says. On top of that the last three readings
 * are medianed, the reading is capped by the ground covered, and a dead band with hysteresis
 * keeps the gauge still at a red light. A stale fix is dropped instead of freezing the value.</p>
 *
 * <p>Car units power their GPS after the app starts and some of them lose it while the engine
 * cranks: the provider is therefore watched and re-opened by itself instead of asking the driver
 * to enable a location that is already on. The permission dialog is shown once, the first time
 * the launcher runs, and never again on later starts.</p>
 */
public final class Speedometer implements LocationListener {

    public interface Listener {
        void onSpeed(float kmh, boolean hasFix);

        void onGpsPermissionMissing();
    }

    /** Parked: up to 3 km/h of ground is fix noise, so it is reported as 0 km/h. */
    private static final float STOPPED_KMH = 3f;
    /** Moving again: the bit of hysteresis that keeps the reading from flickering at a stop. */
    private static final float MOVING_KMH = 5f;
    /** A car that produces no fix for this long is not moving as far as the gauge knows. */
    private static final long FIX_TIMEOUT_MS = 12_000L;
    /** Displacement is only trusted once the window spans this long. */
    private static final long MIN_WINDOW_MS = 4_000L;
    /** Older fixes are dropped: the window slides, it never grows into the whole trip. */
    private static final long MAX_WINDOW_MS = 15_000L;
    /** How often a provider that was off at boot is checked again. */
    private static final long PROVIDER_RETRY_MS = 4_000L;

    private final Activity activity;
    private final Listener listener;
    private final Prefs prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Sliding window of accepted fixes, used to measure the ground actually covered. */
    private final ArrayList<Location> window = new ArrayList<>();
    /** Last three speeds claimed by the receiver, medianed to drop single bad fixes. */
    private final float[] recent = new float[3];

    private LocationManager manager;
    private int recentCount;
    private boolean running;
    private boolean requested;
    private boolean retrying;
    private boolean moving;
    private float smoothed;

    private final Runnable fixTimeout = new Runnable() {
        @Override
        public void run() {
            reset();
            listener.onSpeed(0f, true);
        }
    };

    /** Car units switch the GPS on a moment after the app: reopen it without bothering anyone. */
    private final Runnable providerRetry = new Runnable() {
        @Override
        public void run() {
            retrying = false;
            if (!running || manager == null) return;
            boolean enabled;
            try {
                enabled = manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
            } catch (Exception e) {
                enabled = false;
            }
            if (enabled) {
                listen();
            } else {
                scheduleProviderRetry();
            }
        }
    };

    public Speedometer(Activity activity, Listener listener, Prefs prefs) {
        this.activity = activity;
        this.listener = listener;
        this.prefs = prefs;
    }

    public void start() {
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            listener.onGpsPermissionMissing();
            // Ask once, ever: on a car unit the driver cannot reach the permission screen, and a
            // dialog on every start is worse than a dim gauge.
            if (!requested && !prefs.gpsPrompted()) {
                requested = true;
                prefs.setGpsPrompted(true);
                activity.requestPermissions(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 41);
            }
            return;
        }
        if (running) return;
        manager = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            listener.onGpsPermissionMissing();
            return;
        }
        reset();
        running = true;
        boolean enabled;
        try {
            enabled = manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Exception e) {
            enabled = false;
        }
        if (!enabled) {
            // GPS still coming up after ignition: show no fix and wait for it quietly.
            listener.onSpeed(0f, false);
            scheduleProviderRetry();
            return;
        }
        listen();
    }

    public void stop() {
        if (manager != null && running) {
            try {
                manager.removeUpdates(this);
            } catch (Exception ignored) {
            }
        }
        handler.removeCallbacks(fixTimeout);
        handler.removeCallbacks(providerRetry);
        retrying = false;
        running = false;
        reset();
    }

    private void listen() {
        if (manager == null) return;
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 900L, 0f, this,
                    Looper.getMainLooper());
        } catch (SecurityException e) {
            listener.onGpsPermissionMissing();
        } catch (Exception e) {
            scheduleProviderRetry();
        }
    }

    private void scheduleProviderRetry() {
        if (retrying) return;
        retrying = true;
        handler.postDelayed(providerRetry, PROVIDER_RETRY_MS);
    }

    @Override
    public void onLocationChanged(Location location) {
        if (location == null) return;
        handler.removeCallbacks(fixTimeout);
        handler.postDelayed(fixTimeout, FIX_TIMEOUT_MS);

        long stamp = location.getTime() > 0L ? location.getTime() : System.currentTimeMillis();
        window.add(location);
        while (window.size() > 2 && stamp - window.get(0).getTime() > MAX_WINDOW_MS) {
            window.remove(0);
        }

        float travelled = travelledKmh();
        if (travelled < 0f) {
            // Cold start: too short a window to tell a parked car from a moving one, and a
            // receiver that invents 25 km/h at a red light would be believed. Stay at zero.
            moving = false;
            smoothed = 0f;
            listener.onSpeed(0f, true);
            return;
        }
        if (travelled < STOPPED_KMH) {
            // No ground covered: parked, whatever the receiver claims about its own speed.
            moving = false;
            smoothed = 0f;
            recentCount = 0;
            listener.onSpeed(0f, true);
            return;
        }

        float claimed = claimedKmh(location);
        float raw = claimed >= 0f ? claimed : travelled;
        // A receiver claiming more speed than the ground covered allows is wrong.
        raw = Math.min(raw, travelled * 1.6f + 2f);

        if (!moving) {
            if (raw >= MOVING_KMH) {
                moving = true;
            } else {
                raw = 0f;
            }
        } else if (raw < STOPPED_KMH) {
            moving = false;
            raw = 0f;
        }

        if (raw <= 0f) {
            // Standstill: snap to zero so the gauge never lingers on "1 km/h".
            smoothed = 0f;
        } else {
            float factor = raw > smoothed ? 0.5f : 0.3f;
            smoothed += (raw - smoothed) * factor;
        }
        listener.onSpeed(smoothed, true);
    }

    /** Median of the last three speeds the receiver claimed, or -1 when it claims none. */
    private float claimedKmh(Location location) {
        if (!location.hasSpeed()) return -1f;
        recent[2] = recent[1];
        recent[1] = recent[0];
        recent[0] = Math.max(0f, location.getSpeed() * 3.6f);
        if (recentCount < 3) recentCount++;
        if (recentCount == 1) return recent[0];
        if (recentCount == 2) return Math.min(recent[0], recent[1]);
        // Median of three: one wild fix cannot swing the gauge.
        return Math.max(Math.min(recent[0], recent[1]),
                Math.min(Math.max(recent[0], recent[1]), recent[2]));
    }

    /**
     * Speed over the sliding window, with the fix radius taken off the distance so that position
     * noise never reads as movement. Returns -1 until the window is long enough.
     */
    private float travelledKmh() {
        if (window.size() < 2) return -1f;
        Location first = window.get(0);
        Location last = window.get(window.size() - 1);
        long millis = last.getTime() - first.getTime();
        if (millis < MIN_WINDOW_MS) return -1f;
        float noise = 0f;
        if (first.hasAccuracy()) noise = Math.max(noise, first.getAccuracy() * 0.5f);
        if (last.hasAccuracy()) noise = Math.max(noise, last.getAccuracy() * 0.5f);
        float meters = Math.max(0f, last.distanceTo(first) - noise);
        // A wandering fix goes back and forth: the path it walked is far longer than the
        // distance between where it started and where it ended. A car always goes somewhere.
        float path = 0f;
        for (int i = 1; i < window.size(); i++) {
            path += window.get(i).distanceTo(window.get(i - 1));
        }
        if (path > 0f && meters < path * 0.55f) meters = 0f;
        return meters / (millis / 1000f) * 3.6f;
    }

    private void reset() {
        window.clear();
        recentCount = 0;
        moving = false;
        smoothed = 0f;
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
        // not used
    }

    @Override
    public void onProviderEnabled(String provider) {
        if (running) listen();
    }

    @Override
    public void onProviderDisabled(String provider) {
        handler.removeCallbacks(fixTimeout);
        reset();
        listener.onSpeed(0f, false);
        // Units lose the GPS for a second while the engine cranks: reopen it by ourselves.
        if (running) scheduleProviderRetry();
    }
}
