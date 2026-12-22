package org.kosherradio;

import android.content.Context;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The fixed list of podcasts and their episodes. Each podcast's feed comes from one fixed
 * address; only the episodes' titles, dates, lengths and sound files are kept (no pictures,
 * no descriptions, no links). A feed is saved so the list shows at once and offline, and the
 * player only plays a sound file that is in a saved feed.
 */
final class Podcasts {

    static final class Podcast {
        final String id, name, feed, group;

        Podcast(String id, String name, String feed, String group) {
            this.id = id;
            this.name = name;
            this.feed = feed;
            this.group = group;
        }
    }

    static final class Episode {
        final Podcast podcast;
        final String title, url;
        final long date;        // ms, 0 if unknown
        final int seconds;      // 0 if unknown

        Episode(Podcast podcast, String title, String url, long date, int seconds) {
            this.podcast = podcast;
            this.title = title;
            this.url = url;
            this.date = date;
            this.seconds = seconds;
        }

        String mediaId() {
            return "ep\n" + podcast.id + "\n" + url;
        }
    }

    private static final String UPDATES = "Latest news, a few minutes";
    private static final String BBC = "BBC";
    private static final String AMERICAN = "American";

    private static Podcast bbc(String id, String name, String pid) {
        return new Podcast(id, name, "https://podcasts.files.bbci.co.uk/" + pid + ".rss", BBC);
    }

    private static Podcast feed(String id, String name, String group, String feed) {
        return new Podcast(id, name, feed, group);
    }

    static final List<Podcast> ALL = Collections.unmodifiableList(Arrays.asList(
            feed("nprnewsnow", "NPR News Now (every hour)", UPDATES, "https://feeds.npr.org/500005/podcast.xml"),
            feed("abcupdate", "ABC News Update (every hour)", UPDATES, "https://feeds.megaphone.fm/ESP9792844572"),
            feed("timesbriefing", "Times Radio News Briefing", UPDATES,
                    "https://feeds.acast.com/public/shows/c5cdab6e-7ef4-4562-b081-71f44a5b9533"),
            feed("bloombergnow", "Bloomberg News Now", UPDATES,
                    "https://www.omnycontent.com/d/playlist/e73c998e-6e60-432f-8610-ae210140c5b1/d9566f78-0464-4367-9dcc-b05700aeec6f/7f880b3c-7f67-4b4b-b520-b05700af9172/podcast.rss"),

            bbc("newscast", "Newscast", "p05299nl"),
            bbc("globalnews", "Global News Podcast", "p02nq0gn"),
            bbc("globalstory", "The Global Story", "w13xtvsd"),
            bbc("sixoclock", "Six O'Clock News (Radio 4)", "b006qjxt"),
            bbc("worldtonight", "The World Tonight", "b006qtl3"),
            bbc("newshour", "Newshour", "p002vsnk"),
            bbc("bestoftoday", "Best of Today", "p02nrtvg"),
            bbc("politicalthinking", "Political Thinking with Nick Robinson", "b08qmsh6"),
            bbc("weekinwestminster", "The Week in Westminster", "b006qjfq"),
            bbc("todayinparliament", "Today in Parliament", "b006qtqd"),
            bbc("anyquestions", "Any Questions? and Any Answers?", "p02nrtn5"),
            bbc("briefingroom", "The Briefing Room", "b07cblx9"),
            bbc("fooc", "From Our Own Correspondent", "b006qjlq"),
            bbc("americast", "Americast", "p07h19zz"),
            bbc("ukrainecast", "Ukrainecast", "p0bqztzm"),

            feed("upfirst", "Up First (NPR)", AMERICAN, "https://feeds.npr.org/510318/podcast.xml"),
            feed("nprpolitics", "The NPR Politics Podcast", AMERICAN, "https://feeds.npr.org/510310/podcast.xml"),
            feed("foxrundown", "The Fox News Rundown", AMERICAN, "https://feeds.megaphone.fm/FOXM1880458659"),
            feed("reuters", "Reuters World News", AMERICAN, "https://feeds.megaphone.fm/reutersworldnews")
    ));

    static Podcast byId(String id) {
        for (Podcast p : ALL) if (p.id.equals(id)) return p;
        return null;
    }

    private static final int MAX_EPISODES = 100;
    private static final Map<String, List<Episode>> parsed = new HashMap<>();

    private static File file(Context c, Podcast p) {
        File dir = new File(c.getFilesDir(), "feeds");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, p.id + ".tsv");
    }

    /** When the saved feed was downloaded (ms), or 0. */
    static long savedAt(Context c, Podcast p) {
        return file(c, p).lastModified();
    }

    /** The saved episodes, newest first (empty if never downloaded). */
    static synchronized List<Episode> saved(Context c, Podcast p) {
        List<Episode> e = parsed.get(p.id);
        if (e != null) return e;
        File f = file(c, p);
        if (!f.exists()) return Collections.emptyList();
        try (InputStream in = new FileInputStream(f)) {
            e = readSaved(p, new String(readAll(in), "UTF-8"));
        } catch (Exception ex) {
            e = Collections.emptyList();
        }
        parsed.put(p.id, e);
        return e;
    }

    /** Downloads the feed again (blocking: call off the main thread). */
    static void refresh(Context c, Podcast p) throws IOException {
        List<Episode> e;
        HttpURLConnection conn = open(p.feed);
        try (InputStream in = conn.getInputStream()) {
            e = parse(p, in);                   // reads only as far as the newest episodes
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("Not a podcast feed");
        } finally {
            conn.disconnect();
        }
        if (e.isEmpty()) throw new IOException("No episodes");
        StringBuilder sb = new StringBuilder();
        for (Episode ep : e) {
            sb.append(ep.date).append('\t').append(ep.seconds).append('\t')
                    .append(ep.url.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(ep.title.replace('\t', ' ').replace('\n', ' ')).append('\n');
        }
        File f = file(c, p);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sb.toString().getBytes("UTF-8"));
        }
        if (!tmp.renameTo(f)) throw new IOException("Could not save");
        synchronized (Podcasts.class) {
            parsed.put(p.id, e);
        }
    }

    /** The episode with this media id, only if it is in its podcast's saved feed (or downloaded). */
    static Episode find(Context c, String mediaId) {
        if (mediaId == null || !mediaId.startsWith("ep\n")) return null;
        String[] parts = mediaId.split("\n", 3);
        if (parts.length != 3) return null;
        Podcast p = byId(parts[1]);
        if (p == null) return null;
        for (Episode e : saved(c, p)) if (e.url.equals(parts[2])) return e;
        Episode d = Downloads.episode(c, parts[2]);       // downloaded, no longer in the feed
        return d != null && d.podcast == p ? d : null;
    }

    /** The app's own saved list: date, seconds, sound file, title, one episode a line. */
    private static List<Episode> readSaved(Podcast p, String text) {
        List<Episode> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            String[] f = line.split("\t", 4);
            if (f.length < 4) continue;
            try {
                out.add(new Episode(p, f[3], f[2], Long.parseLong(f[0]), Integer.parseInt(f[1])));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // --- reading a feed ---

    static List<Episode> parse(Podcast p, InputStream in) throws Exception {
        XmlPullParser x = Xml.newPullParser();
        x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        x.setInput(in, null);
        List<Episode> out = new ArrayList<>();
        boolean inItem = false;
        String title = null, url = null, type = null, date = null, duration = null;
        int ev;
        while ((ev = x.next()) != XmlPullParser.END_DOCUMENT && out.size() < MAX_EPISODES) {
            if (ev == XmlPullParser.START_TAG) {
                String n = x.getName();
                if (n.equals("item")) {
                    inItem = true;
                    title = url = type = date = duration = null;
                } else if (inItem) {
                    switch (n) {
                        case "title": title = text(x); break;
                        case "pubDate": date = text(x); break;
                        case "itunes:duration": duration = text(x); break;
                        case "enclosure":
                            if (url == null) {
                                url = x.getAttributeValue(null, "url");
                                type = x.getAttributeValue(null, "type");
                            }
                            break;
                    }
                }
            } else if (ev == XmlPullParser.END_TAG && x.getName().equals("item")) {
                inItem = false;
                if (title != null && isAudio(url, type)) {
                    out.add(new Episode(p, clean(title), url.trim(), parseDate(date), parseDuration(duration)));
                }
            }
        }
        return out;
    }

    private static String text(XmlPullParser x) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = 1, ev;
        while (depth > 0) {
            ev = x.next();
            if (ev == XmlPullParser.TEXT || ev == XmlPullParser.CDSECT) sb.append(x.getText());
            else if (ev == XmlPullParser.START_TAG) depth++;
            else if (ev == XmlPullParser.END_TAG) depth--;
            else if (ev == XmlPullParser.END_DOCUMENT) break;
        }
        return sb.toString().trim();
    }

    private static boolean isAudio(String url, String type) {
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) return false;
        if (type != null && !type.isEmpty()) return type.startsWith("audio/");
        String path = url.toLowerCase(Locale.ROOT).split("\\?")[0];
        return path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac");
    }

    private static String clean(String s) {
        return s.replaceAll("<[^>]*>", "").replaceAll("\\s+", " ").trim();
    }

    static long parseDate(String s) {
        if (s == null) return 0;
        for (String pattern : new String[]{"EEE, dd MMM yyyy HH:mm:ss Z", "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z"}) {
            try {
                return new SimpleDateFormat(pattern, Locale.US).parse(s.trim()).getTime();
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    static int parseDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            int total = 0;
            for (String part : s.trim().split(":")) total = total * 60 + Integer.parseInt(part.trim());
            return total;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Opens the feed, following up to 5 redirects (http and https only). */
    private static HttpURLConnection open(String address) throws IOException {
        for (int hops = 0; hops < 5; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "KosherRadio/1.0");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null) break;
                address = new URL(new URL(address), next).toString();
                if (!address.startsWith("http")) break;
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

    private Podcasts() {}
}
