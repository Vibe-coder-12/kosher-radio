package org.kosherradio;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Podcast episodes saved on the phone, to listen without internet. Downloaded by Android's
 * download manager (it carries on with the app closed) into the app's own folder; only an
 * episode from a podcast feed can be downloaded. What each one is (title, date, length) is kept
 * too, so it stays listed after it drops off the end of its podcast's feed.
 */
final class Downloads {

    enum State { NONE, WAITING, RUNNING, DONE, FAILED }

    static final class Status {
        final State state;
        final int percent;

        Status(State state, int percent) {
            this.state = state;
            this.percent = percent;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("downloads", Context.MODE_PRIVATE);
    }

    private static String name(String url) {
        String ext = ".mp3";
        String path = url.toLowerCase(Locale.ROOT).split("\\?")[0];
        if (path.endsWith(".m4a")) ext = ".m4a";
        else if (path.endsWith(".aac")) ext = ".aac";
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(url.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) sb.append(String.format("%02x", h[i]));
            return sb + ext;
        } catch (Exception e) {
            return Integer.toHexString(url.hashCode()) + ext;
        }
    }

    static File file(Context c, String url) {
        File dir = c.getExternalFilesDir("episodes");
        if (dir == null) dir = new File(c.getFilesDir(), "episodes");
        return new File(dir, name(url));
    }

    static void start(Context c, Podcasts.Episode e) {
        delete(c, e.url);
        File f = file(c, e.url);
        DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request r = new DownloadManager.Request(Uri.parse(e.url))
                .setTitle(e.title)
                .setDescription(e.podcast.name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(c, "episodes", f.getName())
                .addRequestHeader("User-Agent", "KosherRadio/1.0");
        long id = dm.enqueue(r);
        prefs(c).edit()
                .putLong("id:" + e.url, id)
                .putString("meta:" + e.url, e.podcast.id + "\n" + e.date + "\n" + e.seconds + "\n" + e.title)
                .apply();
    }

    static void delete(Context c, String url) {
        SharedPreferences p = prefs(c);
        long id = p.getLong("id:" + url, -1);
        if (id >= 0) {
            DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
            dm.remove(id);
        }
        //noinspection ResultOfMethodCallIgnored
        file(c, url).delete();
        p.edit().remove("id:" + url).remove("meta:" + url).remove("done:" + url).apply();
    }

    static boolean isDone(Context c, String url) {
        return status(c, url).state == State.DONE;
    }

    static Status status(Context c, String url) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("done:" + url, false)) {
            if (file(c, url).length() > 0) return new Status(State.DONE, 100);
            p.edit().remove("done:" + url).apply();
            return new Status(State.FAILED, 0);
        }
        long id = p.getLong("id:" + url, -1);
        if (id < 0) return new Status(State.NONE, 0);
        DownloadManager dm = (DownloadManager) c.getSystemService(Context.DOWNLOAD_SERVICE);
        try (Cursor cur = dm.query(new DownloadManager.Query().setFilterById(id))) {
            if (cur == null || !cur.moveToFirst()) return new Status(State.FAILED, 0);
            int st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long done = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            int pct = total > 0 ? (int) (done * 100 / total) : 0;
            switch (st) {
                case DownloadManager.STATUS_SUCCESSFUL:
                    p.edit().putBoolean("done:" + url, true).apply();
                    return new Status(State.DONE, 100);
                case DownloadManager.STATUS_FAILED:
                    return new Status(State.FAILED, 0);
                case DownloadManager.STATUS_RUNNING:
                    return new Status(State.RUNNING, pct);
                default:
                    return new Status(State.WAITING, pct);
            }
        } catch (Exception e) {
            return new Status(State.FAILED, 0);
        }
    }

    /** An episode that was (or is being) downloaded, from what was kept about it. */
    static Podcasts.Episode episode(Context c, String url) {
        String meta = prefs(c).getString("meta:" + url, null);
        if (meta == null) return null;
        String[] m = meta.split("\n", 4);
        if (m.length < 4) return null;
        Podcasts.Podcast p = Podcasts.byId(m[0]);
        if (p == null) return null;
        try {
            return new Podcasts.Episode(p, m[3], url, Long.parseLong(m[1]), Integer.parseInt(m[2]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Every downloaded or downloading episode, newest first. */
    static List<Podcasts.Episode> all(Context c) {
        List<Podcasts.Episode> out = new ArrayList<>();
        for (Map.Entry<String, ?> en : prefs(c).getAll().entrySet()) {
            if (!en.getKey().startsWith("meta:")) continue;
            Podcasts.Episode e = episode(c, en.getKey().substring(5));
            if (e != null) out.add(e);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.date, a.date));
        return out;
    }

    private Downloads() {}
}
