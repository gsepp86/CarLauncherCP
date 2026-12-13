package com.carlaunchercp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort bridge to the CAN data an aftermarket Android head unit already has.
 *
 * <p>Android itself has no public CAN API: every unit exposes its vehicle bus through vendor
 * broadcasts or system properties. This reader listens for the broadcasts the most common
 * Chinese platforms send (and reads a matching set of properties) and picks out odometer, trip
 * distance, fuel level, range, consumption, engine speed, coolant and outside temperature and
 * battery voltage. When the unit says nothing, nothing is reported and the launcher simply hides
 * the rows it cannot fill: no fake numbers, and no crash on a radio without a CAN box.</p>
 */
public final class CanBusReader {

    /** A snapshot of the vehicle values that are actually available. Missing ones stay null. */
    public static final class Data {

        public final Float tripKm;
        public final Float totalKm;
        public final Float petrolPercent;
        public final Float petrolLiters;
        public final Float methanePercent;
        public final Float methaneLiters;
        public final Float rangeKm;
        public final Float consumption;
        public final Float rpm;
        public final Float coolantC;
        public final Float outsideC;
        public final Float batteryVolts;

        public Data(Float tripKm, Float totalKm, Float petrolPercent, Float petrolLiters,
                    Float methanePercent, Float methaneLiters, Float rangeKm, Float consumption,
                    Float rpm, Float coolantC, Float outsideC, Float batteryVolts) {
            this.tripKm = tripKm;
            this.totalKm = totalKm;
            this.petrolPercent = petrolPercent;
            this.petrolLiters = petrolLiters;
            this.methanePercent = methanePercent;
            this.methaneLiters = methaneLiters;
            this.rangeKm = rangeKm;
            this.consumption = consumption;
            this.rpm = rpm;
            this.coolantC = coolantC;
            this.outsideC = outsideC;
            this.batteryVolts = batteryVolts;
        }

        public boolean isEmpty() {
            return tripKm == null && totalKm == null
                    && petrolPercent == null && petrolLiters == null
                    && methanePercent == null && methaneLiters == null
                    && rangeKm == null && consumption == null
                    && rpm == null && coolantC == null && outsideC == null
                    && batteryVolts == null;
        }

        boolean sameAs(Data other) {
            return other != null
                    && Objects.equals(tripKm, other.tripKm)
                    && Objects.equals(totalKm, other.totalKm)
                    && Objects.equals(petrolPercent, other.petrolPercent)
                    && Objects.equals(petrolLiters, other.petrolLiters)
                    && Objects.equals(methanePercent, other.methanePercent)
                    && Objects.equals(methaneLiters, other.methaneLiters)
                    && Objects.equals(rangeKm, other.rangeKm)
                    && Objects.equals(consumption, other.consumption)
                    && Objects.equals(rpm, other.rpm)
                    && Objects.equals(coolantC, other.coolantC)
                    && Objects.equals(outsideC, other.outsideC)
                    && Objects.equals(batteryVolts, other.batteryVolts);
        }
    }

    public interface Listener {
        void onCanData(Data data);
    }

    /** Actions used by the head-unit platforms that expose the bus this way. */
    private static final String[] ACTIONS = {
            "com.canbus.action.CANBUS_INFO",
            "com.canbus.CAN_INFO",
            "com.canbus.data",
            "com.syu.canbus.broadcast",
            "com.syu.canservice.CanbusData",
            "com.hiworld.canbus.DATA",
            "com.autochips.canbus",
            "com.mcu.canbus",
            "android.intent.action.CANBUS",
            "android.intent.action.CAN_DATA"
    };

    private static final String[] TOTAL_KM_KEYS = {
            "ro.can.odometer", "persist.can.odometer", "persist.sys.can.odometer",
            "ro.canbus.odometer", "persist.canbus.odometer", "persist.sys.odometer", "sys.odo"
    };
    private static final String[] TRIP_KM_KEYS = {
            "persist.can.trip", "persist.sys.can.trip", "persist.canbus.trip", "persist.sys.trip",
            "persist.can.journey"
    };
    private static final String[] PETROL_KEYS = {
            "persist.can.fuel", "ro.can.fuel", "persist.sys.can.fuel",
            "persist.canbus.fuel", "persist.sys.fuel", "persist.can.petrol"
    };
    private static final String[] METHANE_KEYS = {
            "persist.can.methane", "persist.can.metano", "persist.sys.can.methane",
            "persist.canbus.gas", "ro.can.gas", "persist.sys.gas"
    };
    private static final String[] RANGE_KEYS = {
            "persist.can.range", "persist.sys.can.range", "persist.canbus.range",
            "persist.can.autonomia", "persist.sys.dte"
    };
    private static final String[] CONSUMPTION_KEYS = {
            "persist.can.consumption", "persist.sys.can.consumption",
            "persist.canbus.consumption", "persist.can.consumo"
    };
    private static final String[] RPM_KEYS = {
            "persist.can.rpm", "persist.sys.can.rpm", "persist.canbus.rpm",
            "persist.sys.engine_rpm"
    };
    private static final String[] COOLANT_KEYS = {
            "persist.can.coolant", "persist.sys.can.coolant", "persist.canbus.coolant",
            "persist.can.water_temp", "persist.sys.coolant_temp"
    };
    private static final String[] OUTSIDE_KEYS = {
            "persist.can.outside_temp", "persist.sys.can.outside_temp",
            "persist.canbus.outside_temp", "persist.can.ambient", "persist.sys.outside_temp"
    };
    private static final String[] BATTERY_KEYS = {
            "persist.can.battery", "persist.sys.can.battery", "persist.canbus.battery",
            "persist.can.voltage", "persist.sys.battery_voltage"
    };

    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:[.,]\\d+)?");
    private static final long POLL_MS = 5_000L;

    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Float tripKm;
    private Float totalKm;
    private Float petrolPercent;
    private Float petrolLiters;
    private Float methanePercent;
    private Float methaneLiters;
    private Float rangeKm;
    private Float consumption;
    private Float rpm;
    private Float coolantC;
    private Float outsideC;
    private Float batteryVolts;

    private Data last;
    private boolean registered;
    private boolean polling;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (intent == null) return;
            Bundle extras = intent.getExtras();
            if (extras == null) return;
            for (String key : extras.keySet()) {
                apply(key, extras.get(key));
            }
            publish();
        }
    };

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshFromProperties();
            publish();
            handler.postDelayed(this, POLL_MS);
        }
    };

    public CanBusReader(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void start() {
        if (!registered) {
            IntentFilter filter = new IntentFilter();
            for (String action : ACTIONS) filter.addAction(action);
            try {
                // registerReceiver con i flag esiste solo da Android 13 (API 33): con il
                // controllo a O (API 26) sulle autoradio vecchie scattava NoSuchMethodError,
                // che catch (Exception) non intercetta, e il launcher si chiudeva.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    context.registerReceiver(receiver, filter);
                }
                registered = true;
            } catch (Exception ignored) {
                // Unit without a CAN service: the extra rows simply never appear.
            }
        }
        refreshFromProperties();
        publish();
        if (!polling) {
            polling = true;
            handler.postDelayed(poll, POLL_MS);
        }
    }

    public void stop() {
        handler.removeCallbacks(poll);
        polling = false;
        if (registered) {
            try {
                context.unregisterReceiver(receiver);
            } catch (Exception ignored) {
            }
            registered = false;
        }
    }

    // ------------------------------------------------------------------ parsing

    private void apply(String key, Object value) {
        if (key == null || value == null) return;
        Float number = toNumber(value);
        if (number == null) return;
        String k = key.toLowerCase(Locale.ROOT);
        // The specific channels are matched before fuel and trip, whose keywords are broader.
        if (isMethane(k)) {
            setMethane(number);
        } else if (isConsumption(k)) {
            setConsumption(number);
        } else if (isRange(k)) {
            setRange(number);
        } else if (isRpm(k)) {
            setRpm(number);
        } else if (isCoolant(k)) {
            setCoolant(number);
        } else if (isOutside(k)) {
            setOutside(number);
        } else if (isBattery(k)) {
            setBattery(number);
        } else if (isPetrol(k)) {
            setPetrol(number);
        } else if (isTrip(k)) {
            setTrip(number);
        } else if (isOdometer(k)) {
            setOdometer(number);
        }
    }

    private static boolean isMethane(String key) {
        return key.contains("methan") || key.contains("metano") || key.contains("cng");
    }

    private static boolean isConsumption(String key) {
        return key.contains("consum") || key.contains("l100") || key.contains("fuel_econ")
                || key.contains("l/100");
    }

    private static boolean isRange(String key) {
        return key.contains("range") || key.contains("autonom") || key.contains("remaining")
                || key.contains("distance_to_empty") || key.contains("_dte") || key.endsWith("dte");
    }

    private static boolean isRpm(String key) {
        return key.contains("rpm") || key.contains("engine_speed") || key.contains("enginespeed")
                || key.contains("giri");
    }

    private static boolean isCoolant(String key) {
        return key.contains("coolant") || key.contains("water_temp") || key.contains("watertemp")
                || key.contains("engine_temp") || key.contains("enginetemp")
                || key.contains("temp_engine") || key.contains("refriger");
    }

    private static boolean isOutside(String key) {
        return key.contains("outside") || key.contains("outdoor") || key.contains("external")
                || key.contains("ambient") || key.contains("out_temp") || key.contains("temp_out")
                || key.contains("aria_esterna");
    }

    private static boolean isBattery(String key) {
        return key.contains("battery") || key.contains("batt") || key.contains("voltage")
                || key.contains("volt");
    }

    private static boolean isPetrol(String key) {
        return key.contains("fuel") || key.contains("petrol") || key.contains("benzin")
                || key.contains("gasolin") || key.contains("carburante") || key.equals("gas");
    }

    private static boolean isTrip(String key) {
        return key.contains("trip") || key.contains("journey") || key.contains("parziale");
    }

    private static boolean isOdometer(String key) {
        return key.contains("odo") || key.contains("mileage") || key.contains("total_km")
                || key.contains("totalkm") || key.contains("km_total") || key.contains("km_totali")
                || key.contains("chilometr");
    }

    /** Values come as percent, litres or raw counters: up to 100 is read as a percentage. */
    private void setPetrol(float value) {
        if (value < 0f) return;
        if (value <= 100.5f) {
            petrolPercent = value;
            petrolLiters = null;
        } else if (value <= 1000f) {
            petrolLiters = value;
            petrolPercent = null;
        }
    }

    private void setMethane(float value) {
        if (value < 0f) return;
        if (value <= 100.5f) {
            methanePercent = value;
            methaneLiters = null;
        } else if (value <= 1000f) {
            methaneLiters = value;
            methanePercent = null;
        }
    }

    private void setTrip(float value) {
        if (value >= 0f && value <= 9999f) tripKm = value;
    }

    private void setOdometer(float value) {
        if (value >= 0f && value <= 2_000_000f) totalKm = value;
    }

    private void setRange(float value) {
        if (value < 0f || value > 2000f) return;
        rangeKm = value;
    }

    private void setConsumption(float value) {
        if (value < 0f || value > 99f) return;
        consumption = value;
    }

    private void setRpm(float value) {
        if (value < 0f || value > 8000f) return;
        rpm = value;
    }

    private void setCoolant(float value) {
        // Units report Celsius, occasionally in Fahrenheit's numeric range: keep sane values.
        if (value < -40f || value > 150f) return;
        coolantC = value;
    }

    private void setOutside(float value) {
        if (value < -50f || value > 70f) return;
        outsideC = value;
    }

    /** Some units send decivolts (124), others millivolts or percent: normalise to volts. */
    private void setBattery(float value) {
        if (value < 0f) return;
        if (value > 60f && value <= 300f) {
            batteryVolts = value / 10f;
        } else if (value > 3000f && value <= 30000f) {
            batteryVolts = value / 1000f;
        } else if (value >= 6f && value <= 20f) {
            batteryVolts = value;
        }
    }

    private static Float toNumber(Object value) {
        if (value instanceof Number) return ((Number) value).floatValue();
        if (value instanceof Boolean || value == null) return null;
        Matcher matcher = NUMBER.matcher(String.valueOf(value));
        if (!matcher.find()) return null;
        try {
            return Float.parseFloat(matcher.group().replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void refreshFromProperties() {
        Float odometer = firstNumber(TOTAL_KM_KEYS);
        if (odometer != null) setOdometer(odometer);
        Float trip = firstNumber(TRIP_KM_KEYS);
        if (trip != null) setTrip(trip);
        Float petrol = firstNumber(PETROL_KEYS);
        if (petrol != null) setPetrol(petrol);
        Float methane = firstNumber(METHANE_KEYS);
        if (methane != null) setMethane(methane);
        Float range = firstNumber(RANGE_KEYS);
        if (range != null) setRange(range);
        Float used = firstNumber(CONSUMPTION_KEYS);
        if (used != null) setConsumption(used);
        Float revs = firstNumber(RPM_KEYS);
        if (revs != null) setRpm(revs);
        Float coolant = firstNumber(COOLANT_KEYS);
        if (coolant != null) setCoolant(coolant);
        Float outside = firstNumber(OUTSIDE_KEYS);
        if (outside != null) setOutside(outside);
        Float battery = firstNumber(BATTERY_KEYS);
        if (battery != null) setBattery(battery);
    }

    private Float firstNumber(String[] keys) {
        for (String key : keys) {
            Float value = toNumber(property(key));
            if (value != null) return value;
        }
        return null;
    }

    /** Reads a system property; the class is hidden from the SDK, so it is reached by reflection. */
    private static String property(String key) {
        try {
            Class<?> properties = Class.forName("android.os.SystemProperties");
            Method get = properties.getMethod("get", String.class);
            Object value = get.invoke(null, key);
            return value instanceof String ? (String) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void publish() {
        Data data = new Data(tripKm, totalKm, petrolPercent, petrolLiters,
                methanePercent, methaneLiters, rangeKm, consumption, rpm, coolantC, outsideC,
                batteryVolts);
        if (last != null && last.sameAs(data)) return;
        last = data;
        if (listener != null) listener.onCanData(data);
    }
}
