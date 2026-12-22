package org.kosherradio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * BBC programme times, for "start of the programme". Read from two fixed BBC addresses (the
 * programmes on now and next, and today's schedule); only times and titles are kept.
 * Blocking: call off the main thread. Kept for 2 minutes.
 */
final class Schedule {

    static final class Programme {
        final long start, end;
        final String title;

        Programme(long start, long end, String title) {
            this.start = start;
            this.end = end;
            this.title = title;
        }
    }

    private static final long KEEP_MS = 2 * 60 * 1000;
    private static final Map<String, List<Programme>> cache = new HashMap<>();
    private static final Map<String, Long> fetched = new HashMap<>();

    static synchronized List<Programme> get(String service) {
        Long when = fetched.get(service);
        if (when != null && System.currentTimeMillis() - when < KEEP_MS) return cache.get(service);
        List<Programme> out = new ArrayList<>();
        try {
            JSONArray data = new JSONObject(download("https://rms.api.bbc.co.uk/v2/broadcasts/poll/" + service))
                    .getJSONArray("data");
            for (int i = 0; i < data.length(); i++) {
                JSONObject b = data.getJSONObject(i);
                JSONObject t = b.optJSONObject("titles");
                String title = t == null ? "" : t.optString("primary", "");
                String sub = t == null ? "" : t.optString("secondary", "");
                if (!sub.isEmpty() && !title.isEmpty()) title += ": " + sub;
                add(out, time(b.getString("start")), time(b.getString("end")), title);
            }
        } catch (Exception ignored) {
        }
        try {
            JSONArray items = new JSONObject(download("https://ess.api.bbci.co.uk/schedules?serviceId=" + service))
                    .getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                JSONObject pt = it.getJSONObject("published_time");
                JSONObject brand = it.optJSONObject("brand");
                JSONObject ep = it.optJSONObject("episode");
                String title = brand != null ? brand.optString("title", "") : "";
                if (title.isEmpty() && ep != null) title = ep.optString("title", "");
                add(out, time(pt.getString("start")), time(pt.getString("end")), title);
            }
        } catch (Exception ignored) {
        }
        if (!out.isEmpty()) {
            cache.put(service, out);
            fetched.put(service, System.currentTimeMillis());
        }
        return out;
    }

    /** Skips a programme already known from the first list (same start, give or take a minute). */
    private static void add(List<Programme> out, long start, long end, String title) {
        if (start <= 0 || end <= start) return;
        for (Programme p : out) if (Math.abs(p.start - start) < 60_000) return;
        out.add(new Programme(start, end, title));
    }

    static Programme at(List<Programme> list, long wallMs) {
        if (list == null) return null;
        for (Programme p : list) if (p.start <= wallMs && wallMs < p.end) return p;
        return null;
    }

    private static long time(String iso) throws Exception {
        String s = iso.replace("Z", "+0000");
        if (s.contains(".")) s = s.replaceAll("\\.\\d+", "");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.parse(s).getTime();
    }

    private static String download(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "KosherRadio/1.0");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 2_000_000) break;
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private Schedule() {}
}
