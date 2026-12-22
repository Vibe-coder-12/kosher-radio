package org.kosherradio;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * Records a station that keeps no rewind of its own (everything but the BBC) while it is on,
 * so it can be paused and rewound back to when you started listening. One download only: the
 * app always plays from this recording ({@link RecordingDataSource}); "live" is its end.
 *
 * <p>Time in the recording is worked out from its size and the stream's bitrate (the "icy-br"
 * header, or else measured). Only plain streams (MP3/AAC); a station with nothing but HLS
 * plays straight from the internet, without rewind.
 * At most {@link #MAX_HOURS} hours are kept; the file is deleted when the station is changed.
 */
final class Recorder {

    static final int MAX_HOURS = 3;

    private static final Map<String, Recorder> active = new HashMap<>();

    /** The recorder of this station, started if needed; any other station's is stopped. */
    static synchronized Recorder start(Stations.Station s, File dir) {
        Recorder r = active.get(s.id);
        if (r != null && r.running) return r;
        stopAll();
        r = new Recorder(s, new File(dir, "rec-" + s.id + ".bin"));
        active.put(s.id, r);
        r.thread.start();
        return r;
    }

    static synchronized Recorder get(String id) {
        return active.get(id);
    }

    static synchronized void stopAll() {
        for (Recorder r : active.values()) r.stop();
        active.clear();
    }

    final Stations.Station station;
    final File file;
    final long startClock;                      // wall clock when recording began (ms)
    private volatile long bytes;                // written so far
    private volatile double bytesPerSecond;     // 0 until known
    private volatile boolean running = true;
    private volatile IOException failure;
    private final Thread thread;
    private HttpURLConnection connection;

    private Recorder(Stations.Station station, File file) {
        this.station = station;
        this.file = file;
        this.startClock = System.currentTimeMillis();
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        thread = new Thread(this::run, "recorder-" + station.id);
        thread.setDaemon(true);
    }

    long bytes() {
        return bytes;
    }

    boolean isRunning() {
        return running;
    }

    IOException failure() {
        return failure;
    }

    /** True once the bitrate is known, so times can be turned into places in the file. */
    boolean timed() {
        return bytesPerSecond > 0;
    }

    /** How long the recording is (ms). */
    long lengthMs() {
        return toMs(bytes);
    }

    long toMs(long byteOffset) {
        double r = bytesPerSecond;
        return r > 0 ? (long) (byteOffset * 1000 / r) : 0;
    }

    long toBytes(long ms) {
        double r = bytesPerSecond;
        long b = r > 0 ? (long) (ms * r / 1000) : bytes;
        return Math.max(0, Math.min(b, bytes));
    }

    void stop() {
        running = false;
        thread.interrupt();
        HttpURLConnection c = connection;
        if (c != null) c.disconnect();
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /** Waits (up to timeoutMs) until there is data past this offset. */
    boolean waitFor(long offset, long timeoutMs) throws InterruptedException {
        long until = System.currentTimeMillis() + timeoutMs;
        while (bytes <= offset) {
            if (!running || System.currentTimeMillis() > until) return false;
            Thread.sleep(150);
        }
        return true;
    }

    // --- recording ---

    private void run() {
        int fails = 0;
        try (OutputStream out = new FileOutputStream(file, true)) {
            while (running) {
                boolean got = false;
                for (String address : station.addresses) {
                    if (!running) break;
                    try {
                        long before = bytes;
                        if (address.contains(".m3u8")) continue;     // plain streams only
                        recordPlain(address, out);
                        got = bytes > before;
                    } catch (IOException e) {
                        failure = e;
                    }
                    if (got) break;
                }
                if (!running) break;
                if (tooLong()) {
                    running = false;
                    break;
                }
                fails = got ? 0 : fails + 1;
                if (fails >= 4) {
                    if (failure == null) failure = new IOException("Station not reachable");
                    running = false;
                    break;
                }
                Thread.sleep(got ? 500 : 5000);   // the stream dropped: carry on recording
            }
        } catch (InterruptedException ignored) {
            // stopped
        } catch (IOException e) {
            failure = e;
        } finally {
            running = false;
        }
    }

    private boolean tooLong() {
        return timed() && lengthMs() > MAX_HOURS * 3_600_000L;
    }

    private HttpURLConnection open(String address) throws IOException {
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "KosherRadio/1.0");
            c.setRequestProperty("Icy-MetaData", "0");      // sound only, no song/programme text mixed in
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null) break;
                address = new URL(new URL(address), next).toString();
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }

    private void recordPlain(String address, OutputStream out) throws IOException {
        HttpURLConnection c = open(address);
        connection = c;
        try (InputStream in = c.getInputStream()) {
            String br = c.getHeaderField("icy-br");
            if (br != null && bytesPerSecond == 0) {
                try {
                    int kbps = Integer.parseInt(br.split(",")[0].trim());
                    if (kbps >= 16 && kbps <= 512) bytesPerSecond = kbps * 125.0;
                } catch (NumberFormatException ignored) {
                }
            }
            copy(in, out);
        } finally {
            c.disconnect();
            connection = null;
        }
    }

    private long measuredFrom = -1;
    private long measuredBytes;

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        while (running && (n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
            bytes += n;
            measure();
            if (tooLong()) break;
        }
    }

    /** Without an icy-br header: the average rate, leaving out the first 15 s (a quick burst). */
    private void measure() {
        if (bytesPerSecond > 0 && measuredFrom < 0) return;   // known from the header
        long now = System.currentTimeMillis();
        if (now - startClock < 15_000) return;
        if (measuredFrom < 0) {
            measuredFrom = now;
            measuredBytes = bytes;
            return;
        }
        long span = now - measuredFrom;
        if (span >= 20_000) bytesPerSecond = (bytes - measuredBytes) * 1000.0 / span;
        if (span >= 60_000) measuredFrom = -1;     // settled: keep it, so places don't shift
    }

    private static String readText(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "KosherRadio/1.0");
        try (InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                o.write(buf, 0, n);
                if (o.size() > 2_000_000) break;
            }
            return o.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }
}
