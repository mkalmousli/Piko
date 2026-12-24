package com.piko.launcher.core;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.MathContext;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Currency;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects "<amount> <CUR> to <CUR>" style search queries and resolves them
 * against frankfurter.app's free, key-less exchange-rate API on a
 * background thread.
 */
public final class CurrencyConverter {

    public interface Callback {
        void onResult(String query, double convertedValue, String toCurrency);
        void onFailure(String query);
    }

    private static final Pattern PATTERN = Pattern.compile(
            "([0-9][0-9.,]*)\\s*([a-z]{3})\\s+(?:to|in)\\s+([a-z]{3})", Pattern.CASE_INSENSITIVE);

    private static final String URL_LATEST = "https://api.frankfurter.app/latest";
    // The source updates once per working day.
    private static final long FRESH_MS = 60 * 60 * 1000L, USABLE_MS = 24 * FRESH_MS, RETRY_MS = 5000L;

    /** Units per euro by currency code; guarded by the class lock, like the two times below. */
    private static Map<String, Double> rates;
    private static long ratesAt, failedAt;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private CurrencyConverter() {
    }

    public static boolean looksLikeConversion(String query) {
        if (query == null) return false;
        Matcher m = PATTERN.matcher(query.trim());
        return m.matches() && isCurrency(m.group(2)) && isCurrency(m.group(3)) && !Double.isNaN(amount(m.group(1)));
    }

    /** Keeps phrases such as "10 day in may" from being taken for a conversion. */
    private static boolean isCurrency(String code) {
        try {
            return Currency.getInstance(code.toUpperCase(Locale.ENGLISH)) != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static double amount(String typed) {
        try {
            return Double.parseDouble(MathEval.normalizeNumber(typed));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** Fires {@code callback} on the main thread. Safe to call off the UI thread's query-changed path. */
    public static void convertAsync(String rawQuery, Callback callback) {
        Matcher m = PATTERN.matcher(rawQuery.trim());
        double amount = m.matches() ? amount(m.group(1)) : Double.NaN;
        if (Double.isNaN(amount)) {
            callback.onFailure(rawQuery);
            return;
        }
        String from = m.group(2).toUpperCase(Locale.ENGLISH);
        String to = m.group(3).toUpperCase(Locale.ENGLISH);

        new Thread(() -> {
            try {
                Map<String, Double> perEuro = rates();
                Double f = perEuro.get(from), t = perEuro.get(to);
                if (f == null || t == null) throw new IllegalStateException("rate not found");
                double value = round(amount / f * t);
                MAIN.post(() -> callback.onResult(rawQuery, value, to));
            } catch (Exception e) {
                MAIN.post(() -> callback.onFailure(rawQuery));
            }
        }).start();
    }

    /** Cents are enough, except for tiny amounts that would then read as zero. */
    private static double round(double value) {
        if (Double.isInfinite(value)) throw new ArithmeticException("overflow");
        BigDecimal d = new BigDecimal(value);
        return (value >= 1 ? d.setScale(2, BigDecimal.ROUND_HALF_UP) : d.round(new MathContext(4))).doubleValue();
    }

    /** One download serves every pair and amount; callers typing ahead wait here for the same one. */
    private static synchronized Map<String, Double> rates() throws Exception {
        long now = SystemClock.elapsedRealtime();
        if (rates != null && now - ratesAt < FRESH_MS) return rates;
        try {
            if (failedAt != 0 && now - failedAt < RETRY_MS) throw new IOException("just failed");
            Map<String, Double> fresh = download();
            ratesAt = SystemClock.elapsedRealtime();
            return rates = fresh;
        } catch (Exception e) {
            if (failedAt == 0 || now - failedAt >= RETRY_MS) failedAt = SystemClock.elapsedRealtime();
            if (rates != null && now - ratesAt < USABLE_MS) return rates;
            throw e;
        }
    }

    private static Map<String, Double> download() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(URL_LATEST).openConnection();
        try {
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
            }
            JSONObject json = new JSONObject(body.toString()).getJSONObject("rates");
            Map<String, Double> out = new HashMap<>();
            out.put("EUR", 1.0);
            for (Iterator<String> it = json.keys(); it.hasNext(); ) {
                String code = it.next();
                double rate = json.getDouble(code);
                if (rate > 0) out.put(code, rate);
            }
            return out;
        } finally {
            conn.disconnect();
        }
    }
}
