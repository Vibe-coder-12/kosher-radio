package org.kosherradio;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The fixed list of stations: the BBC's national speech stations and
 * the main news and talk stations. These are the only addresses the app ever
 * opens. Each station has several addresses, tried in turn when one fails. Checked from GitHub with tools/probe_streams.py.
 */
public final class Stations {

    public static final class Station {
        public final String id, name, group;
        /** The BBC's id for the station (for its programme times), or null: no rewind. */
        public final String bbcService;
        public final String[] addresses;

        Station(String id, String name, String group, String bbcService, String... addresses) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.bbcService = bbcService;
            this.addresses = addresses;
        }

        /** The BBC keeps 6 hours itself. */
        public boolean canRewind() {
            return bbcService != null;
        }

        /** Other stations are recorded on the phone while on: needs a plain (non-HLS) stream. */
        public boolean recorded() {
            if (bbcService != null) return false;
            for (String a : addresses) if (!a.contains(".m3u8")) return true;
            return false;
        }
    }

    private static final String BBC = "BBC";
    private static final String TALK = "News and talk";
    private static final String US = "American news and talk";

    /**
     * A BBC station: the worldwide (ww) Akamai HLS addresses. The first keeps the last 6 hours
     * (pause, rewind, start of the programme); its playlist is big but comes gzipped (about 9 KB
     * every 6 s). The ".norewind" ones keep 30 s and are only a fallback. The UK-only (uk)
     * addresses refuse listeners outside the UK, so they are not used.
     */
    private static Station bbc(String id, String name, String group, String pool, String service, String... extra) {
        String path = "as-hls-ww-live.akamaized.net/pool_" + pool + "/live/ww/" + service + "/" + service
                + ".isml/" + service + "-audio%3d";
        String[] a = {
                "https://" + path + "128000.m3u8",
                "https://" + path + "128000.norewind.m3u8",
                "http://" + path + "96000.norewind.m3u8",
        };
        String[] all = Arrays.copyOf(a, a.length + extra.length);
        System.arraycopy(extra, 0, all, a.length, extra.length);
        return new Station(id, name, group, service, all);
    }

    /** Any other station: no rewind (a plain stream that only goes forward). */
    private static Station other(String id, String name, String group, String... addresses) {
        return new Station(id, name, group, null, addresses);
    }

    /** Stations that use a lot of data: a warning is shown each time one is chosen. */
    public static final List<String> HEAVY = Collections.singletonList("i24");

    public static final List<Station> ALL = Collections.unmodifiableList(Arrays.asList(
            bbc("bbcnews", "BBC News (live)", BBC, "53367543", "bbc_sounds_news"),
            bbc("bbc4", "BBC Radio 4", BBC, "55057080", "bbc_radio_fourfm"),
            bbc("bbc4x", "BBC Radio 4 Extra", BBC, "26173715", "bbc_radio_four_extra"),
            bbc("bbc5", "BBC Radio 5 Live", BBC, "89021708", "bbc_radio_five_live"),
            bbc("bbcws", "BBC World Service", BBC, "87948813", "bbc_world_service",
                    "https://stream.live.vc.bbcmedia.co.uk/bbc_world_service"),
            bbc("bbcwsnews", "BBC World Service News", BBC, "07364996", "bbc_world_service_news_internet",
                    "https://as-hls-ww.live.cf.md.bbci.co.uk/pool_07364996/live/ww/bbc_world_service_news_internet/bbc_world_service_news_internet.isml/bbc_world_service_news_internet-audio=128000.norewind.m3u8",
                    "http://as-hls-ww.live.cf.md.bbci.co.uk/pool_07364996/live/ww/bbc_world_service_news_internet/bbc_world_service_news_internet.isml/bbc_world_service_news_internet-audio=320000.norewind.m3u8"),

            other("lbc", "LBC", TALK,
                    "https://media-ssl.musicradio.com/LBCUK",
                    "http://media-ice.musicradio.com/LBCUKMP3Low",
                    "http://media-sov.musicradio.com/LBC973MP3Low"),
            other("lbclondon", "LBC London", TALK,
                    "https://media-ssl.musicradio.com/LBCLondon",
                    "http://media-sov.musicradio.com/LBCLondon",
                    "http://media-ice.musicradio.com/LBCLondonMP3Low"),
            other("lbcnews", "LBC News", TALK,
                    "https://media-ssl.musicradio.com/LBCNewsUK",
                    "http://media-ice.musicradio.com/LBC1152"),
            other("gbnews", "GB News", TALK,
                    "https://listen-gbnews.sharp-stream.com/gbnews.aac",
                    "http://listen-gbnews.sharp-stream.com/gbnews.aac",
                    "http://listen-gbnews.sharp-stream.com/gbnews.mp3"),
            other("times", "Times Radio", TALK,
                    "https://times.live.stream.broadcasting.news/stream"),
            other("talk", "Talk", TALK,
                    "https://talk.live.stream.broadcasting.news/stream",
                    "https://talk.live.stream.broadcasting.news/stream-mp3"),
            // i24NEWS English: its "radio" stream is the TV channel (H.264 + AAC); the player has no
            // video renderer and video tracks are switched off, so only the sound is heard. HLS: pause only.
            other("i24", "i24NEWS (English)", TALK,
                    "https://i24newsenglishradio-cdn.encoders.immergo.tv/master.m3u8"),

            other("npr", "NPR", US,
                    "https://npr-ice.streamguys1.com/live.mp3",
                    "http://npr-ice.streamguys1.com/live.mp3",
                    "http://npr-hls.streamguys1.com/npr/live.aac/playlist.m3u8"),
            other("wnyc", "WNYC (NPR New York)", US,
                    "https://fm939.wnyc.org/wnycfm.aac",
                    "http://fm939.wnyc.org/wnycfm.aac"),
            other("wtop", "WTOP News (Washington)", US,
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WTOPFM.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WTOPFM_SC"),
            other("foxnews", "Fox News Radio", US,
                    "https://live.amperwave.net/direct/foxnewsradio-foxnewsradioaac-imc"),
            other("bloomberg", "Bloomberg Radio", US,
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WBBRAMAAC.aac",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WRCAAMAAC.aac"),
            other("cspan", "C-SPAN Radio", US,
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/CSPANRADIO_SC",
                    "http://17813.live.streamtheworld.com/CSPANRADIO_SC"),
            other("wabc", "WABC 770 (New York)", US,
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WABCAM.mp3",
                    "https://playerservices.streamtheworld.com/api/livestream-redirect/WABCAMAAC_SC"),
            other("wgn", "WGN Radio (Chicago)", US,
                    "https://live.amperwave.net/manifest/wgnam-wgnamaac-hlsc2.m3u8"),
            other("kfi", "KFI AM 640 (Los Angeles)", US,
                    "https://stream.revma.ihrhls.com/zc177",
                    "https://stream.revma.ihrhls.com/zc177/hls.m3u8")
    ));

    public static Station byId(String id) {
        if (id == null) return null;
        for (Station s : ALL) if (s.id.equals(id)) return s;
        return null;
    }

    private Stations() {}
}
