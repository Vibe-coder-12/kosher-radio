package org.kosherradio;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionResult;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Plays in the background (with the screen off), with the usual media notification.
 * Only what is in the app's own lists can be played: a request carries just an id, and the
 * address is looked up here (a station in {@link Stations}, or an episode in a saved feed of a
 * podcast in {@link Podcasts}). Nothing else can ever be opened.
 *
 * <p>BBC stations keep the last 6 hours, so they can be paused, rewound, and started from the
 * beginning of the programme (the BBC's programme times, {@link Schedule}). Podcasts remember
 * where you stopped.
 *
 * <p>If an address fails, the next one is tried; after all of them it waits and tries again
 * a few times (a live stream that drops usually comes back).
 */
@OptIn(markerClass = UnstableApi.class)
public class RadioService extends MediaSessionService {

    static final String CMD_START = "org.kosherradio.START";    // start of the programme / episode
    static final String CMD_HOUR = "org.kosherradio.HOUR";      // start of the hour
    static final String CMD_LIVE = "org.kosherradio.LIVE";      // back to live
    static final String CMD_INFO = "org.kosherradio.INFO";      // programme title and clock time
    static final String CMD_SKIP = "org.kosherradio.SKIP";      // back / forward by args "ms"
    static final String CMD_SEEK = "org.kosherradio.SEEK";      // a recorded station: to args "ms"

    private static final int MAX_ROUNDS = 4;
    private static final long RETRY_DELAY_MS = 5000;
    private static final long SEEK_MS = 30_000;
    /**
     * The BBC streams' clock (EXT-X-PROGRAM-DATE-TIME) runs ahead of what is heard: the pips
     * of 10:00 are stamped about 10:00:27.
     */
    private static final long BBC_CLOCK_AHEAD_MS = 27_000;

    private ExoPlayer player;
    private MediaSession session;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;

    // what is loaded: a station, or an episode
    private Stations.Station station;
    private Podcasts.Episode episode;
    private String[] addresses = new String[0];
    private int addressIndex;
    private int round;
    private long recStartByte;          // a recorded station: where in the recording this item starts

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("radio", MODE_PRIVATE);
        // No video renderer at all: a stream that also carries pictures (i24NEWS) plays its sound only.
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this) {
            @Override
            protected void buildVideoRenderers(Context context, int mode, MediaCodecSelector selector,
                    boolean fallback, Handler handler, VideoRendererEventListener listener,
                    long joining, ArrayList<Renderer> out) {
            }
        };
        player = new ExoPlayer.Builder(this, renderers)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(), /* handleAudioFocus= */ true)
                .setHandleAudioBecomingNoisy(true)          // pause when headphones are pulled out
                .setWakeMode(C.WAKE_MODE_NETWORK)           // keep Wi-Fi and the CPU on with the screen off
                .setSeekBackIncrementMs(SEEK_MS)
                .setSeekForwardIncrementMs(SEEK_MS)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new RecordingDataSource.Factory(this)))
                .build();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_IMAGE, true)
                .build());
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                tryNextAddress();
            }

            @Override
            public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                setCurrent(item == null ? null : item.mediaId);
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (isPlaying) round = 0;
                else savePosition();
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED && episode != null) {
                    prefs.edit().remove("pos:" + episode.url).putBoolean("done:" + episode.url, true).apply();
                }
                if (state == Player.STATE_ENDED && station != null && station.recorded()) {
                    restartRecording();         // the recording reached its limit: start again, live
                }
            }
        });

        Intent open = new Intent(this, RadioActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        session = new MediaSession.Builder(this, player)
                .setSessionActivity(pi)
                .setCallback(new Callback())
                .build();
        handler.postDelayed(saver, 10_000);
    }

    private class Callback implements MediaSession.Callback {
        @NonNull
        @Override
        public MediaSession.ConnectionResult onConnect(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo c) {
            MediaSession.ConnectionResult r = MediaSession.Callback.super.onConnect(s, c);
            SessionCommands cmds = r.availableSessionCommands.buildUpon()
                    .add(new SessionCommand(CMD_START, Bundle.EMPTY))
                    .add(new SessionCommand(CMD_HOUR, Bundle.EMPTY))
                    .add(new SessionCommand(CMD_LIVE, Bundle.EMPTY))
                    .add(new SessionCommand(CMD_INFO, Bundle.EMPTY))
                    .add(new SessionCommand(CMD_SKIP, Bundle.EMPTY))
                    .add(new SessionCommand(CMD_SEEK, Bundle.EMPTY))
                    .build();
            return MediaSession.ConnectionResult.accept(cmds, r.availablePlayerCommands);
        }

        @NonNull
        @Override
        public ListenableFuture<SessionResult> onCustomCommand(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo c,
                                                               @NonNull SessionCommand command, @NonNull Bundle args) {
            switch (command.customAction) {
                case CMD_START:
                    startOfProgramme();
                    break;
                case CMD_HOUR:
                    startOfHour();
                    break;
                case CMD_LIVE:
                    if (station != null && station.recorded()) {
                        Recorder r = Recorder.get(station.id);
                        if (r != null) recSeek(r.lengthMs());
                        player.play();
                    } else if (station != null) {
                        player.seekToDefaultPosition();
                        player.play();
                    }
                    break;
                case CMD_SKIP: {
                    long ms = args.getLong("ms", 0);
                    if (station != null && station.recorded()) recSeek(recPos() + ms);
                    else if (ms < 0) player.seekBack();
                    else player.seekForward();
                    break;
                }
                case CMD_SEEK:
                    if (station != null && station.recorded()) recSeek(args.getLong("ms", 0));
                    break;
                case CMD_INFO:
                    return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS, info()));
            }
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
        }

        @NonNull
        @Override
        public ListenableFuture<List<MediaItem>> onAddMediaItems(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo c,
                                                                 @NonNull List<MediaItem> items) {
            return Futures.immediateFuture(resolve(items));
        }

        @NonNull
        @Override
        public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onSetMediaItems(
                @NonNull MediaSession s, @NonNull MediaSession.ControllerInfo c, @NonNull List<MediaItem> items,
                int startIndex, long startPositionMs) {
            List<MediaItem> out = resolve(items);
            long pos = C.TIME_UNSET;
            if (!out.isEmpty()) {
                Podcasts.Episode e = Podcasts.find(RadioService.this, out.get(0).mediaId);
                if (e != null) pos = prefs.getLong("pos:" + e.url, C.TIME_UNSET);
            }
            return Futures.immediateFuture(new MediaSession.MediaItemsWithStartPosition(out, 0, pos));
        }
    }

    /** Only known stations and saved episodes; whatever address a request carries is ignored. */
    private List<MediaItem> resolve(List<MediaItem> items) {
        List<MediaItem> out = new ArrayList<>();
        for (MediaItem it : items) {
            Stations.Station st = Stations.byId(it.mediaId);
            if (st != null && st.recorded()) {
                // played from the phone's own recording of it, starting live
                Recorder r = Recorder.start(st, getCacheDir());
                recStartByte = r.bytes();
                out.add(item(st.id, RecordingDataSource.address(st.id, recStartByte), st.name, st.group));
                continue;
            }
            if (st != null) {
                Recorder.stopAll();
                out.add(item(st.id, st.addresses[0], st.name, st.group));
                continue;
            }
            Podcasts.Episode e = Podcasts.find(this, it.mediaId);
            if (e != null) out.add(item(e.mediaId(), episodeAddresses(e)[0], e.title, e.podcast.name));
        }
        return out;
    }

    private static MediaItem item(String id, String address, String title, String artist) {
        MediaItem.Builder b = new MediaItem.Builder()
                .setMediaId(id)
                .setUri(address)
                .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .build());
        if (!id.startsWith("ep\n") && !address.startsWith(RecordingDataSource.SCHEME + ":")) {
            b.setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build());
        }
        return b.build();
    }

    private void setCurrent(String mediaId) {
        Stations.Station s = Stations.byId(mediaId);
        Podcasts.Episode e = s == null ? Podcasts.find(this, mediaId) : null;
        boolean same = (s != null && s == station) || (e != null && episode != null && e.url.equals(episode.url));
        if (same) return;               // a retry of the same thing
        savePosition();
        if (s == null || !s.recorded()) Recorder.stopAll();    // only the station on is recorded
        station = s;
        episode = e;
        addresses = s != null ? s.addresses : e != null ? episodeAddresses(e) : new String[0];
        player.setPlaybackSpeed(e != null ? prefs.getFloat("speed", 1f) : 1f);
        addressIndex = 0;
        round = 0;
    }

    /** A downloaded episode plays from the phone; if that fails, from the internet. */
    private String[] episodeAddresses(Podcasts.Episode e) {
        if (Downloads.isDone(this, e.url)) {
            return new String[]{android.net.Uri.fromFile(Downloads.file(this, e.url)).toString(), e.url};
        }
        return new String[]{e.url};
    }

    private void tryNextAddress() {
        if (station != null && station.recorded()) {
            round++;
            if (round >= MAX_ROUNDS) {
                round = 0;
                return;                      // give up; the error stays on the screen
            }
            final Stations.Station s = station;
            handler.postDelayed(() -> {
                if (player != null && s == station) restartRecording();
            }, 3000);
            return;
        }
        if (addresses.length == 0) return;
        addressIndex++;
        long delay = 0;
        if (addressIndex >= addresses.length) {
            addressIndex = 0;
            round++;
            if (round >= MAX_ROUNDS) {
                round = 0;
                return;                      // give up; the error stays on the screen
            }
            delay = RETRY_DELAY_MS;
        }
        final Stations.Station s = station;
        final Podcasts.Episode e = episode;
        final int a = addressIndex;
        handler.postDelayed(() -> {
            if (player == null || s != station || e != episode) return;
            if (s != null) {
                player.setMediaItem(item(s.id, s.addresses[a], s.name, s.group));
            } else if (e != null) {
                long pos = prefs.getLong("pos:" + e.url, 0);
                player.setMediaItem(item(e.mediaId(), addresses[a], e.title, e.podcast.name), pos);
            } else {
                return;
            }
            player.prepare();
            player.play();
        }, delay);
    }

    // --- start of the programme ---

    /** The clock time (ms) of what is being heard now, or 0 if the stream doesn't say. */
    private long clockNow() {
        Timeline t = player.getCurrentTimeline();
        if (t.isEmpty()) return 0;
        Timeline.Window w = t.getWindow(player.getCurrentMediaItemIndex(), new Timeline.Window());
        if (w.windowStartTimeMs == C.TIME_UNSET) return 0;
        return w.windowStartTimeMs - BBC_CLOCK_AHEAD_MS + player.getCurrentPosition();
    }

    private long windowStart() {
        Timeline t = player.getCurrentTimeline();
        if (t.isEmpty()) return C.TIME_UNSET;
        long w = t.getWindow(player.getCurrentMediaItemIndex(), new Timeline.Window()).windowStartTimeMs;
        return w == C.TIME_UNSET ? C.TIME_UNSET : w - BBC_CLOCK_AHEAD_MS;
    }

    private void startOfProgramme() {
        if (episode != null) {
            player.seekTo(0);
            player.play();
            return;
        }
        if (station != null && station.recorded()) {
            recStartOfHour();                // no programme times for these: the hour
            return;
        }
        final Stations.Station s = station;
        if (s == null || !s.canRewind()) return;
        background.execute(() -> {
            final List<Schedule.Programme> list = Schedule.get(s.bbcService);
            handler.post(() -> {
                if (player == null || s != station) return;
                long now = clockNow();
                long start = windowStart();
                if (now == 0 || start == C.TIME_UNSET) return;
                Schedule.Programme p = Schedule.at(list, now);
                long target = p != null ? p.start : topOfHour(now);
                if (now - target < 20_000) {             // already at the start: the one before
                    Schedule.Programme before = Schedule.at(list, target - 1000);
                    target = before != null ? before.start : topOfHour(target - 1000);
                }
                long pos = Math.max(0, target - 3000 - start);   // 3 s early, so nothing is missed
                player.seekTo(pos);
                player.play();
            });
        });
    }

    /** The start of the hour being heard (pressed again right at it: the hour before). */
    private void startOfHour() {
        if (station != null && station.recorded()) {
            recStartOfHour();
            return;
        }
        if (station == null || !station.canRewind()) return;
        long now = clockNow();
        long start = windowStart();
        if (now == 0 || start == C.TIME_UNSET) return;
        long target = topOfHour(now);
        if (now - target < 20_000) target -= 3_600_000L;
        player.seekTo(Math.max(0, target - 3000 - start));
        player.play();
    }

    // --- a recorded station (everything but the BBC) ---

    /** Where in the recording is being heard (ms). */
    private long recPos() {
        Recorder r = station == null ? null : Recorder.get(station.id);
        if (r == null) return 0;
        return r.toMs(recStartByte) + Math.max(0, player.getCurrentPosition());
    }

    /** Plays the recording from this point (ms); past its end means live. */
    private void recSeek(long ms) {
        Recorder r = station == null ? null : Recorder.get(station.id);
        if (r == null || !r.timed()) return;
        long len = r.lengthMs();
        ms = Math.max(0, Math.min(ms, len));
        recStartByte = len - ms < 2000 ? r.bytes() : r.toBytes(ms);
        boolean play = player.getPlayWhenReady();
        Stations.Station s = station;
        player.setMediaItem(item(s.id, RecordingDataSource.address(s.id, recStartByte), s.name, s.group));
        player.prepare();
        if (play) player.play();
    }

    private void restartRecording() {
        Stations.Station s = station;
        if (s == null) return;
        Recorder r = Recorder.start(s, getCacheDir());
        recStartByte = r.bytes();
        player.setMediaItem(item(s.id, RecordingDataSource.address(s.id, recStartByte), s.name, s.group));
        player.prepare();
        player.play();
    }

    /** Back to the start of the hour, or to when the recording began if that is later. */
    private void recStartOfHour() {
        Recorder r = Recorder.get(station.id);
        if (r == null || !r.timed()) return;
        long now = r.startClock + recPos();
        long target = topOfHour(now);
        if (now - target < 20_000) target -= 3_600_000L;
        recSeek(target - 3000 - r.startClock);
        player.play();
    }

    private static long topOfHour(long ms) {
        return ms - ms % 3_600_000L;
    }

    /** For the screen: the programme being heard and its clock time. */
    private Bundle info() {
        Bundle b = new Bundle();
        if (station != null && station.recorded()) {
            Recorder r = Recorder.get(station.id);
            if (r != null && r.timed()) {
                long pos = recPos();
                b.putLong("recPos", pos);
                b.putLong("recLen", r.lengthMs());
                b.putLong("recStart", r.startClock);
                b.putLong("clock", r.startClock + pos);
            }
            return b;
        }
        if (station != null && station.canRewind()) {
            long now = clockNow();
            b.putLong("clock", now);
            if (now != 0) {
                final Stations.Station s = station;
                List<Schedule.Programme> cached = cachedSchedule(s);
                Schedule.Programme p = Schedule.at(cached, now);
                if (p != null) {
                    b.putString("programme", p.title);
                    b.putLong("programmeStart", p.start);
                }
            }
        }
        return b;
    }

    private final java.util.Map<String, List<Schedule.Programme>> shown = new java.util.HashMap<>();
    private final java.util.Map<String, Long> shownAt = new java.util.HashMap<>();

    /** Returns what is known now, and fetches in the background when it is old. */
    private List<Schedule.Programme> cachedSchedule(Stations.Station s) {
        Long at = shownAt.get(s.bbcService);
        if (at == null || System.currentTimeMillis() - at > 120_000) {
            shownAt.put(s.bbcService, System.currentTimeMillis());
            background.execute(() -> {
                List<Schedule.Programme> l = Schedule.get(s.bbcService);
                handler.post(() -> shown.put(s.bbcService, l));
            });
        }
        return shown.get(s.bbcService);
    }

    // --- podcast positions ---

    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            if (player != null && player.isPlaying()) savePosition();
            handler.postDelayed(this, 10_000);
        }
    };

    private void savePosition() {
        if (player == null || episode == null) return;
        long pos = player.getCurrentPosition();
        long len = player.getDuration();
        SharedPreferences.Editor ed = prefs.edit();
        if (len > 0 && pos > len - 30_000) {
            ed.remove("pos:" + episode.url).putBoolean("done:" + episode.url, true);
        } else if (pos > 5_000) {
            ed.putLong("pos:" + episode.url, pos);
        }
        ed.apply();
    }

    @Nullable
    @Override
    public MediaSession onGetSession(@NonNull MediaSession.ControllerInfo controllerInfo) {
        return session;
    }

    @Override
    public void onTaskRemoved(@Nullable Intent rootIntent) {
        // Swiping the app away while nothing plays closes everything
        if (player == null || !player.getPlayWhenReady() || player.getMediaItemCount() == 0) {
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        savePosition();
        Recorder.stopAll();
        handler.removeCallbacksAndMessages(null);
        background.shutdownNow();
        if (session != null) {
            session.getPlayer().release();
            session.release();
            session = null;
        }
        player = null;
        super.onDestroy();
    }
}
