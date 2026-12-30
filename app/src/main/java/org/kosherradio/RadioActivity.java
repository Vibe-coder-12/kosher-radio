package org.kosherradio;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.Toast;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionResult;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The one screen: what is playing, the controls, Radio / Podcasts, and the list.
 * Keys (keypad phones): up/down or 2/8 move, 1/3 previous/next group, OK or 5 plays,
 * 0 pause/play, 7 / 9 back / forward 30 s, * start of the programme, # back to live,
 * 4 / 6 volume (or the phone's volume keys), Back goes up a level, then leaves it playing. The slider moves through a podcast
 * or the last 6 hours of a BBC station; Speed (podcasts) 1× to 2×. Choosing an episode offers
 * Play, Download, Delete download.
 */
public class RadioActivity extends Activity {

    private static final int BG = Color.rgb(0x12, 0x1A, 0x26);
    private static final int CARD = Color.rgb(0x1F, 0x2B, 0x3D);
    private static final int ACCENT = Color.rgb(0x3D, 0x8B, 0xFD);
    private static final int TEXT = Color.WHITE;
    private static final int DIM = Color.rgb(0xA8, 0xB4, 0xC4);
    private static final int OFF = Color.rgb(0x5A, 0x66, 0x78);

    private enum Mode { RADIO, PODCASTS, EPISODES, EDIT }

    private MediaController controller;
    private ListenableFuture<MediaController> controllerFuture;

    private TextView nowName, nowTitle, nowState;
    private Button playPause, back30, fwd30, startBtn, liveBtn, speedBtn, radioTab, podTab;
    private LinearLayout seekRow;
    private SeekBar seek;
    private TextView seekFrom, seekTo;
    private boolean dragging;
    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 1.75f, 2f};
    private ListView list;
    private final List<Object> rows = new ArrayList<>();   // String heading, Station, Podcast, Episode
    private final ListAdapter adapter = new ListAdapter();
    private AudioManager audio;
    private SharedPreferences prefs;
    private String errorText;
    private String programme;           // the BBC programme being heard
    private long clock;                 // its clock time, 0 if unknown
    private long programmeStart;        // when that programme began, 0 if unknown
    private long recPos = -1, recLen = -1, recStart;   // a station recorded on the phone

    private Mode mode = Mode.RADIO;
    private Podcasts.Podcast openPodcast;
    private String loadingNote;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        prefs = getSharedPreferences("radio", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(6);
        root.setPadding(pad, pad, pad, 0);

        // Radio / Podcasts
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackground(round(CARD, dp(18)));
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        radioTab = tab("Radio", v -> show(Mode.RADIO, null));
        podTab = tab("Podcasts", v -> show(Mode.PODCASTS, null));
        tabs.addView(radioTab, new LinearLayout.LayoutParams(0, dp(32), 1f));
        tabs.addView(podTab, new LinearLayout.LayoutParams(0, dp(32), 1f));
        root.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        // The player: what is playing, where you're up to, the buttons
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, dp(12)));
        card.setPadding(dp(12), dp(8), dp(12), dp(6));
        nowName = text(17, TEXT, true);
        nowName.setSingleLine(true);
        nowName.setEllipsize(TextUtils.TruncateAt.END);
        nowTitle = text(13, TEXT, false);
        nowTitle.setMaxLines(2);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowState = text(12, ACCENT, false);
        nowState.setSingleLine(true);
        nowState.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(nowName);
        card.addView(nowTitle);
        card.addView(nowState);

        seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekFrom = text(11, DIM, false);
        seekTo = text(11, DIM, false);
        seek = new SeekBar(this);
        seek.setPadding(dp(10), dp(2), dp(10), dp(2));
        seek.setKeyProgressIncrement(30_000);
        seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(TEXT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(OFF));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) seekFrom.setText(time(progress));
                if (fromUser && !dragging) seekToMs(progress);   // keys
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                seekToMs(bar.getProgress());
            }
        });
        seekRow.addView(seekFrom, new LinearLayout.LayoutParams(-2, -2));
        seekRow.addView(seek, new LinearLayout.LayoutParams(0, dp(28), 1f));
        seekRow.addView(seekTo, new LinearLayout.LayoutParams(-2, -2));
        card.addView(seekRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        startBtn = iconButton(R.drawable.ic_start, "Start", v -> startMenu());
        back30 = iconButton(R.drawable.ic_back, "30 s", v -> skip(-30_000));
        playPause = new Button(this);
        playPause.setOnClickListener(v -> togglePlay());
        playPause.setBackground(playBackground());
        playPause.setStateListAnimator(null);
        playPause.setPadding(0, 0, 0, 0);
        playPause.setMinWidth(0);
        playPause.setMinimumWidth(0);
        fwd30 = iconButton(R.drawable.ic_fwd, "30 s", v -> skip(30_000));
        liveBtn = iconButton(R.drawable.ic_live, "Live", v -> command(RadioService.CMD_LIVE));
        speedBtn = iconButton(R.drawable.ic_speed, speedLabel(), v -> nextSpeed());
        controls.addView(startBtn, new LinearLayout.LayoutParams(0, dp(50), 1f));
        controls.addView(back30, new LinearLayout.LayoutParams(0, dp(50), 1f));
        LinearLayout.LayoutParams big = new LinearLayout.LayoutParams(dp(54), dp(54));
        big.leftMargin = dp(4);
        big.rightMargin = dp(4);
        controls.addView(playPause, big);
        controls.addView(fwd30, new LinearLayout.LayoutParams(0, dp(50), 1f));
        controls.addView(liveBtn, new LinearLayout.LayoutParams(0, dp(50), 1f));
        controls.addView(speedBtn, new LinearLayout.LayoutParams(0, dp(50), 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(2);
        card.addView(controls, clp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.topMargin = dp(6);
        cardLp.bottomMargin = dp(2);
        root.addView(card, cardLp);

        // The list
        list = new ListView(this);
        list.setDivider(new ColorDrawable(BG));
        list.setDividerHeight(dp(4));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setItemsCanFocus(false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> choose(rows.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        // On keypad phones the system navigation bar wastes space: the physical keys do the same thing
        if (getResources().getConfiguration().keyboard == Configuration.KEYBOARD_12KEY) {
            getWindow().getDecorView().setSystemUiVisibility(
                getWindow().getDecorView().getSystemUiVisibility()
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }

        show(Mode.RADIO, null);
        Stations.Station last = Stations.byId(prefs.getString("last", ""));
        if (last != null && rows.contains(last)) list.setSelection(rows.indexOf(last));
        list.requestFocus();
        refresh();

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        SessionToken token = new SessionToken(this, new ComponentName(this, RadioService.class));
        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                controller = controllerFuture.get();
            } catch (Exception e) {
                nowState.setText("The player could not start");
                return;
            }
            controller.addListener(new Player.Listener() {
                @Override
                public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
                    if (controller != null && controller.isPlaying()) errorText = null;
                    refresh();
                }

                @Override
                public void onPlayerError(@NonNull PlaybackException error) {
                    errorText = "Can't reach it, trying again…";
                    refresh();
                }
            });
            refresh();
        }, MoreExecutors.directExecutor());
        handler.post(ticker);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(ticker);
        if (controllerFuture != null) MediaController.releaseFuture(controllerFuture);
        controller = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }

    /** Once a second: the time line; every 3 s, the BBC programme being heard. */
    private final Runnable ticker = new Runnable() {
        private int n;

        @Override
        public void run() {
            Stations.Station s = playingStation();
            boolean recorded = s != null && s.recorded();
            if (controller != null && s != null && (s.canRewind() || recorded) && (recorded || n++ % 3 == 0)) {
                ListenableFuture<SessionResult> f = controller.sendCustomCommand(
                        new SessionCommand(RadioService.CMD_INFO, Bundle.EMPTY), Bundle.EMPTY);
                f.addListener(() -> {
                    try {
                        Bundle b = f.get().extras;
                        programme = b.getString("programme");
                        clock = b.getLong("clock", 0);
                        programmeStart = b.getLong("programmeStart", 0);
                        recPos = b.getLong("recPos", -1);
                        recLen = b.getLong("recLen", -1);
                        recStart = b.getLong("recStart", 0);
                    } catch (Exception ignored) {
                    }
                    refresh();
                }, MoreExecutors.directExecutor());
            } else {
                refresh();
            }
            handler.postDelayed(this, 1000);
        }
    };

    // --- lists ---

    private void show(Mode m, Podcasts.Podcast p) {
        mode = m;
        openPodcast = p;
        rows.clear();
        if (m == Mode.RADIO) {
            List<String> hidden = hiddenIds();
            boolean custom = !prefs.getString("order", "").isEmpty();
            String group = null;
            for (Stations.Station s : orderedStations()) {
                if (hidden.contains(s.id)) continue;
                String g = custom ? "Stations" : s.group;
                if (!g.equals(group)) {
                    group = g;
                    rows.add(group);
                }
                rows.add(s);
            }
            rows.add("");
            rows.add(new Action("Hide or move stations…", () -> show(Mode.EDIT, null)));
        } else if (m == Mode.EDIT) {
            rows.add("Choose a station to show, hide or move it");
            List<String> hidden = hiddenIds();
            for (Stations.Station s : orderedStations()) rows.add(new EditRow(s, hidden.contains(s.id)));
            rows.add("");
            rows.add(new Action("Done", () -> show(Mode.RADIO, null)));
            rows.add(new Action("Back to the usual order, show all", () -> {
                prefs.edit().remove("order").remove("hidden").apply();
                show(Mode.EDIT, null);
            }));
        } else if (m == Mode.PODCASTS) {
            List<Podcasts.Episode> saved = Downloads.all(this);
            if (!saved.isEmpty()) {
                rows.add("Downloaded");
                rows.addAll(saved);
            }
            String group = null;
            for (Podcasts.Podcast pod : Podcasts.ALL) {
                if (!pod.group.equals(group)) {
                    group = pod.group;
                    rows.add(group);
                }
                rows.add(pod);
            }
        } else {
            rows.add(p.name + (loadingNote != null ? " · " + loadingNote : ""));
            rows.addAll(Podcasts.saved(this, p));
        }
        selectTab(radioTab, m == Mode.RADIO || m == Mode.EDIT);
        selectTab(podTab, m == Mode.PODCASTS || m == Mode.EPISODES);
        adapter.notifyDataSetChanged();
        list.setSelection(firstEnabled());
    }

    private int firstEnabled() {
        for (int i = 0; i < rows.size(); i++) if (!(rows.get(i) instanceof String)) return i;
        return 0;
    }

    private void choose(Object r) {
        if (r instanceof Action) {
            ((Action) r).run.run();
        } else if (r instanceof EditRow) {
            editMenu(((EditRow) r).station);
        } else if (r instanceof Stations.Station) {
            Stations.Station s = (Stations.Station) r;
            if (Stations.HEAVY.contains(s.id) && !s.id.equals(playingId())) {
                heavyWarning(s);
                return;
            }
            prefs.edit().putString("last", s.id).apply();
            play(s.id);
        } else if (r instanceof Podcasts.Podcast) {
            openPodcast((Podcasts.Podcast) r);
        } else if (r instanceof Podcasts.Episode) {
            episodeMenu((Podcasts.Episode) r);
        }
    }

    /** i24NEWS comes with its TV picture (never shown), so it uses about 300 MB an hour. */
    private void heavyWarning(Stations.Station s) {
        boolean mobile = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            mobile = cm != null && cm.isActiveNetworkMetered();
        } catch (Exception ignored) {
        }
        String msg = "This station is sent together with its TV picture. The app plays only the sound, "
                + "but the phone still downloads the picture: up to about 300 MB an hour, "
                + "about 5 times more than other stations.\n\nBest used on Wi-Fi only."
                + (mobile ? "\n\nYou are not on Wi-Fi now." : "");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(s.name + ": uses a lot of data")
                .setMessage(msg)
                .setPositiveButton("Play", (d, w) -> {
                    prefs.edit().putString("last", s.id).apply();
                    play(s.id);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void playEpisode(Podcasts.Episode e) {
        prefs.edit().putString("last", e.mediaId()).apply();
        play(e.mediaId());
    }

    /** Play, download or delete an episode. */
    private void episodeMenu(Podcasts.Episode e) {
        Downloads.State st = Downloads.status(this, e.url).state;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Play");
        actions.add(() -> playEpisode(e));
        if (st == Downloads.State.NONE || st == Downloads.State.FAILED) {
            labels.add(st == Downloads.State.FAILED ? "Download again" : "Download");
            actions.add(() -> {
                Downloads.start(this, e);
                Toast.makeText(this, "Downloading…", Toast.LENGTH_SHORT).show();
                refresh();
            });
        }
        if (st != Downloads.State.NONE) {
            labels.add(st == Downloads.State.DONE ? "Delete download" : "Stop download");
            actions.add(() -> {
                Downloads.delete(this, e.url);
                if (mode == Mode.PODCASTS) show(Mode.PODCASTS, null);
                refresh();
            });
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(e.title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    /** Back / forward: stations through the player service (recorded ones too), podcasts directly. */
    private void skip(long ms) {
        if (controller == null) return;
        if (playingStation() != null) {
            Bundle b = new Bundle();
            b.putLong("ms", ms);
            controller.sendCustomCommand(new SessionCommand(RadioService.CMD_SKIP, Bundle.EMPTY), b);
        } else if (ms < 0) {
            controller.seekBack();
        } else {
            controller.seekForward();
        }
    }

    /** The slider: a recorded station's place in its recording, else the player's position. */
    private void seekToMs(long ms) {
        if (controller == null) return;
        Stations.Station s = playingStation();
        if (s != null && s.recorded()) {
            Bundle b = new Bundle();
            b.putLong("ms", ms);
            controller.sendCustomCommand(new SessionCommand(RadioService.CMD_SEEK, Bundle.EMPTY), b);
            recPos = ms;
        } else {
            controller.seekTo(ms);
        }
    }

    // --- hiding and ordering stations (prefs "order" and "hidden": ids with commas) ---

    private static final class Action {
        final String label;
        final Runnable run;
        Action(String label, Runnable run) { this.label = label; this.run = run; }
    }

    private static final class EditRow {
        final Stations.Station station;
        final boolean hidden;
        EditRow(Stations.Station station, boolean hidden) { this.station = station; this.hidden = hidden; }
    }

    private List<String> idList(String key) {
        List<String> out = new ArrayList<>();
        for (String id : prefs.getString(key, "").split(",")) if (!id.isEmpty()) out.add(id);
        return out;
    }

    private List<String> hiddenIds() { return idList("hidden"); }

    /** The stations in the listener's order; stations not in it (new ones) keep their place at the end. */
    private List<Stations.Station> orderedStations() {
        List<Stations.Station> out = new ArrayList<>();
        for (String id : idList("order")) {
            Stations.Station s = Stations.byId(id);
            if (s != null && !out.contains(s)) out.add(s);
        }
        for (Stations.Station s : Stations.ALL) if (!out.contains(s)) out.add(s);
        return out;
    }

    private void saveOrder(List<Stations.Station> order) {
        StringBuilder sb = new StringBuilder();
        for (Stations.Station s : order) sb.append(sb.length() > 0 ? "," : "").append(s.id);
        prefs.edit().putString("order", sb.toString()).apply();
    }

    private void toggleHidden(Stations.Station s) {
        List<String> hidden = hiddenIds();
        if (!hidden.remove(s.id)) hidden.add(s.id);
        prefs.edit().putString("hidden", android.text.TextUtils.join(",", hidden)).apply();
        reshowEdit(s);
    }

    /** Moves a station: -1 up, +1 down, -99 to the top, +99 to the bottom. */
    private void move(Stations.Station s, int by) {
        List<Stations.Station> order = orderedStations();
        int i = order.indexOf(s);
        int to = Math.max(0, Math.min(order.size() - 1, i + by));
        if (i < 0 || to == i) return;
        order.remove(i);
        order.add(to, s);
        saveOrder(order);
        reshowEdit(s);
    }

    private void reshowEdit(Stations.Station s) {
        show(Mode.EDIT, null);
        for (int i = 0; i < rows.size(); i++)
            if (rows.get(i) instanceof EditRow && ((EditRow) rows.get(i)).station == s) list.setSelection(i);
    }

    private void editMenu(Stations.Station s) {
        boolean hidden = hiddenIds().contains(s.id);
        String[] labels = {hidden ? "Show" : "Hide", "Move up", "Move down", "Move to the top", "Move to the bottom"};
        int[] by = {0, -1, 1, -99, 99};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(s.name)
                .setItems(labels, (d, which) -> {
                    if (which == 0) toggleHidden(s);
                    else move(s, by[which]);
                })
                .show();
    }

    private EditRow selectedEditRow() {
        Object sel = list.getSelectedItem();
        return sel instanceof EditRow ? (EditRow) sel : null;
    }

    /** Start: of the programme or of the hour (BBC); of the hour (recorded); of the episode (podcasts). */
    private void startMenu() {
        Stations.Station st = Stations.byId(playingId());
        if (st == null) {
            command(RadioService.CMD_START);
            return;
        }
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.UK);
        if (st.recorded()) {
            long hourStart = clock > 0 ? clock - clock % 3_600_000L : 0;
            String only = hourStart > 0 && hourStart >= recStart
                    ? "Start of the hour (" + hm.format(new Date(hourStart)) + ")"
                    : "When you started listening" + (recStart > 0 ? " (" + hm.format(new Date(recStart)) + ")" : "");
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Go back to")
                    .setItems(new String[]{only}, (d, which) -> command(RadioService.CMD_HOUR))
                    .show();
            return;
        }
        String prog = programme != null ? "Start of " + programme : "Start of the programme";
        if (programmeStart > 0) prog += " (" + hm.format(new Date(programmeStart)) + ")";
        String hour = "Start of the hour";
        if (clock > 0) hour += " (" + hm.format(new Date(clock - clock % 3_600_000L)) + ")";
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Go back to")
                .setItems(new String[]{prog, hour}, (d, which) ->
                        command(which == 0 ? RadioService.CMD_START : RadioService.CMD_HOUR))
                .show();
    }

    private String speedLabel() {
        float sp = prefs.getFloat("speed", 1f);
        String n = sp == (int) sp ? String.valueOf((int) sp) : String.valueOf(sp);
        return n + "×";
    }

    /** Podcasts: 1×, 1.25×, 1.5×, 1.75×, 2×, then 1× again. Kept for next time. */
    private void nextSpeed() {
        float sp = prefs.getFloat("speed", 1f);
        int i = 0;
        while (i < SPEEDS.length && SPEEDS[i] != sp) i++;
        float next = SPEEDS[(i + 1) % SPEEDS.length];
        prefs.edit().putFloat("speed", next).apply();
        speedBtn.setText(speedLabel());
        if (controller != null && Podcasts.find(this, playingId()) != null) controller.setPlaybackSpeed(next);
    }

    private void openPodcast(Podcasts.Podcast p) {
        boolean old = System.currentTimeMillis() - Podcasts.savedAt(this, p) > 20 * 60 * 1000;
        loadingNote = old ? "loading…" : null;
        show(Mode.EPISODES, p);
        if (!old) return;
        background.execute(() -> {
            String note;
            try {
                Podcasts.refresh(this, p);
                note = null;
            } catch (Exception e) {
                note = Podcasts.saved(this, p).isEmpty() ? "can't load it, try again later" : "offline, saved list";
            }
            final String n = note;
            handler.post(() -> {
                if (mode == Mode.EPISODES && openPodcast == p) {
                    int sel = list.getSelectedItemPosition();
                    loadingNote = n;
                    show(Mode.EPISODES, p);
                    if (sel > 0 && sel < rows.size()) list.setSelection(sel);
                }
            });
        });
    }

    private void play(String mediaId) {
        errorText = null;
        programme = null;
        clock = 0;
        programmeStart = 0;
        recPos = recLen = -1;
        recStart = 0;
        if (controller == null) return;
        // Only the id matters: the player looks the address up in its own lists
        controller.setMediaItem(new MediaItem.Builder().setMediaId(mediaId).build());
        controller.prepare();
        controller.play();
        refresh();
    }

    private void togglePlay() {
        if (controller == null) return;
        if (controller.getMediaItemCount() > 0) {
            if (controller.getPlayWhenReady()) {
                controller.pause();
            } else {
                if (controller.getPlaybackState() == Player.STATE_IDLE) controller.prepare();
                controller.play();
            }
        } else {
            String last = prefs.getString("last", "");
            Object sel = list.getSelectedItem();
            if (Stations.byId(last) == null && Podcasts.find(this, last) == null) {
                last = sel instanceof Stations.Station ? ((Stations.Station) sel).id : Stations.ALL.get(0).id;
            }
            play(last);
        }
        refresh();
    }

    private void command(String action) {
        if (controller == null) return;
        controller.sendCustomCommand(new SessionCommand(action, Bundle.EMPTY), Bundle.EMPTY);
    }

    private void volume(int dir) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
    }

    private String playingId() {
        if (controller == null || controller.getMediaItemCount() == 0) return null;
        MediaItem it = controller.getCurrentMediaItem();
        return it == null ? null : it.mediaId;
    }

    private Stations.Station playingStation() {
        return Stations.byId(playingId());
    }

    // --- the top of the screen ---

    private void refresh() {
        String id = playingId();
        Stations.Station s = Stations.byId(id);
        Podcasts.Episode e = s == null ? Podcasts.find(this, id) : null;
        boolean loaded = s != null || e != null;
        boolean rewind = loaded && (e != null || s.canRewind() || (s.recorded() && recLen > 0));

        if (!loaded) {
            String last = prefs.getString("last", "");
            Stations.Station ls = Stations.byId(last);
            Podcasts.Episode le = ls == null ? Podcasts.find(this, last) : null;
            nowName.setText(ls != null ? ls.name : le != null ? le.podcast.name : "Kosher Radio");
            nowTitle.setText(le != null ? le.title : "");
            nowTitle.setVisibility(le != null ? View.VISIBLE : View.GONE);
            nowState.setText(ls != null || le != null ? "Stopped · press ▶ to listen" : "Choose a station below");
            setPlayIcon(false);
        } else {
            nowName.setText(s != null ? s.name : e.podcast.name);
            String title = e != null ? e.title : programme;
            nowTitle.setText(title == null ? "" : title);
            nowTitle.setVisibility(title == null ? View.GONE : View.VISIBLE);
            nowState.setText(state(s, e));
            setPlayIcon(controller.getPlayWhenReady());
        }
        enable(back30, rewind);
        enable(fwd30, rewind);
        enable(speedBtn, e != null);
        speedBtn.setVisibility(e != null ? View.VISIBLE : View.GONE);      // podcasts: speed
        liveBtn.setVisibility(e != null ? View.GONE : View.VISIBLE);       // radio: back to live
        updateSeek(loaded && rewind);
        enable(startBtn, rewind);
        enable(liveBtn, s != null && (s.canRewind() || (s.recorded() && recLen > 0)));
        adapter.notifyDataSetChanged();
    }

    private void updateSeek(boolean on) {
        Stations.Station rs = on ? playingStation() : null;
        if (rs != null && rs.recorded()) {
            if (recLen <= 0) {
                seekRow.setVisibility(View.GONE);
                return;
            }
            seekRow.setVisibility(View.VISIBLE);
            seek.setMax((int) Math.min(Integer.MAX_VALUE, recLen));
            if (!dragging) {
                long pos = Math.min(recPos, recLen);
                seek.setProgress((int) pos);
                seekFrom.setText("-" + time(recLen - pos));
            }
            seekTo.setText("Live");
            return;
        }
        long len = on ? controller.getDuration() : C.TIME_UNSET;
        if (len == C.TIME_UNSET || len <= 0) {
            seekRow.setVisibility(View.GONE);
            return;
        }
        seekRow.setVisibility(View.VISIBLE);
        boolean live = Stations.byId(playingId()) != null;
        seek.setMax((int) Math.min(Integer.MAX_VALUE, len));
        if (!dragging) {
            long pos = controller.getCurrentPosition();
            seek.setProgress((int) Math.min(Integer.MAX_VALUE, pos));
            seekFrom.setText(live ? "-" + time(len - pos) : time(pos));
        }
        seekTo.setText(live ? "Live" : time(len));
    }

    private String state(Stations.Station s, Podcasts.Episode e) {
        int st = controller.getPlaybackState();
        String where;
        if (e != null) {
            long len = controller.getDuration();
            where = time(controller.getCurrentPosition()) + (len > 0 ? " of " + time(len) : "");
        } else if (s.canRewind() || s.recorded()) {
            long len = s.recorded() ? recLen : controller.getDuration();
            long pos = s.recorded() ? recPos : controller.getCurrentPosition();
            long behind = len > 0 ? len - pos : 0;
            String at = clock > 0 ? new SimpleDateFormat("HH:mm", Locale.UK).format(new Date(clock)) + " · " : "";
            where = behind > 60_000 ? at + time(behind) + " behind live" : "● Live";
        } else {
            where = "● Live";
        }
        if (controller.isPlaying()) return where;
        if (errorText != null && controller.getPlayerError() != null && st == Player.STATE_IDLE) {
            return "Couldn't connect. Press Play to try again.";
        }
        if (errorText != null) return errorText;
        if (controller.getPlayWhenReady()) return "Connecting…";
        return "Paused · " + where;
    }

    private static String time(long ms) {
        if (ms == C.TIME_UNSET || ms < 0) return "0:00";
        long sec = ms / 1000, h = sec / 3600, m = sec / 60 % 60, s = sec % 60;
        return h > 0 ? String.format(Locale.UK, "%d:%02d:%02d", h, m, s) : String.format(Locale.UK, "%d:%02d", m, s);
    }

    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setFocusable(on);
    }

    // --- keys ---

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_5: {
                Object sel = list.getSelectedItem();
                if (sel != null) choose(sel);
                return true;
            }
            case KeyEvent.KEYCODE_0:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                togglePlay();
                return true;
            case KeyEvent.KEYCODE_4:
                volume(-1);
                return true;
            case KeyEvent.KEYCODE_6:
                volume(+1);
                return true;
            case KeyEvent.KEYCODE_7:
                if (back30.isEnabled()) skip(-30_000);
                return true;
            case KeyEvent.KEYCODE_9:
                if (fwd30.isEnabled()) skip(30_000);
                return true;
            case KeyEvent.KEYCODE_STAR:
                if (startBtn.isEnabled()) startMenu();
                return true;
            case KeyEvent.KEYCODE_POUND:
                if (liveBtn.isEnabled()) command(RadioService.CMD_LIVE);
                return true;
            case KeyEvent.KEYCODE_2:
                return list.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
            case KeyEvent.KEYCODE_8:
                return list.onKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_3: {
                int dir = keyCode == KeyEvent.KEYCODE_1 ? -1 : 1;
                EditRow er = mode == Mode.EDIT ? selectedEditRow() : null;
                if (er != null) move(er.station, dir);
                else if (mode != Mode.EDIT) jumpGroup(dir);
                return true;
            }
            case KeyEvent.KEYCODE_BACK:
                if (mode == Mode.EDIT) {
                    show(Mode.RADIO, null);
                } else if (mode == Mode.EPISODES) {
                    Podcasts.Podcast p = openPodcast;
                    show(Mode.PODCASTS, null);
                    list.setSelection(rows.indexOf(p));
                } else {
                    moveTaskToBack(true);       // keeps playing
                }
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** 1 / 3: the first item of the previous / next group (or the top / bottom of a list). */
    private void jumpGroup(int dir) {
        int pos = Math.max(0, list.getSelectedItemPosition());
        int start = pos;
        while (start > 0 && !(rows.get(start - 1) instanceof String)) start--;
        if (dir > 0) {
            int i = pos + 1;
            while (i < rows.size() && !(rows.get(i) instanceof String)) i++;
            list.setSelection(i >= rows.size() ? rows.size() - 1 : i + 1);
        } else {
            if (pos != start) {
                list.setSelection(start);
                return;
            }
            int i = start - 2;
            while (i > 0 && !(rows.get(i) instanceof String)) i--;
            list.setSelection(Math.max(firstEnabled(), i + 1));
        }
    }

    // --- the list's rows ---

    private class ListAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i) instanceof String ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int i) { return !(rows.get(i) instanceof String); }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Object r = rows.get(i);
            if (r instanceof String) {
                TextView h = v instanceof TextView ? (TextView) v : text(12, DIM, true);
                h.setText(((String) r).toUpperCase(Locale.UK));
                h.setPadding(dp(4), dp(8), dp(4), 0);
                return h;
            }
            TextView t = v instanceof TextView ? (TextView) v : itemRow();
            String id = playingId();
            boolean on;
            CharSequence label;
            if (r instanceof Action) {
                t.setText(((Action) r).label);
                t.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
                t.setTextColor(ACCENT);
                return t;
            } else if (r instanceof EditRow) {
                EditRow er = (EditRow) r;
                SpannableStringBuilder sb = new SpannableStringBuilder(er.hidden ? "✗  " : "✓  ");
                sb.append(er.station.name);
                if (er.hidden) {
                    int from = sb.length();
                    sb.append("  (hidden)");
                    sb.setSpan(new RelativeSizeSpan(0.8f), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                t.setText(sb);
                t.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
                t.setTextColor(er.hidden ? DIM : TEXT);
                return t;
            } else if (r instanceof Stations.Station) {
                Stations.Station s = (Stations.Station) r;
                on = s.id.equals(id);
                label = s.name;
            } else if (r instanceof Podcasts.Podcast) {
                Podcasts.Podcast p = (Podcasts.Podcast) r;
                on = id != null && id.startsWith("ep\n" + p.id + "\n");
                label = p.name;
            } else {
                Podcasts.Episode e = (Podcasts.Episode) r;
                on = e.mediaId().equals(id);
                SpannableStringBuilder sb = new SpannableStringBuilder(e.title);
                String line = episodeLine(e);
                if (mode == Mode.PODCASTS) line = e.podcast.name + (line.isEmpty() ? "" : " · " + line);
                if (!line.isEmpty()) {
                    int from = sb.length();
                    sb.append("\n").append(line);
                    sb.setSpan(new RelativeSizeSpan(0.78f), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(DIM), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                label = sb;
            }
            t.setText(on ? new SpannableStringBuilder("▶  ").append(label) : label);
            t.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            t.setTextColor(on ? ACCENT : TEXT);
            return t;
        }
    }

    private String episodeLine(Podcasts.Episode e) {
        List<String> parts = new ArrayList<>();
        if (e.date > 0) parts.add(new SimpleDateFormat("EEE d MMM", Locale.UK).format(new Date(e.date)));
        if (e.seconds > 0) parts.add(Math.max(1, Math.round(e.seconds / 60f)) + " min");
        long pos = prefs.getLong("pos:" + e.url, 0);
        if (prefs.getBoolean("done:" + e.url, false)) parts.add("heard");
        else if (pos > 0) parts.add("stopped at " + time(pos));
        Downloads.Status d = Downloads.status(this, e.url);
        switch (d.state) {
            case DONE: parts.add("downloaded"); break;
            case RUNNING: parts.add("downloading " + d.percent + "%"); break;
            case WAITING: parts.add("waiting to download"); break;
            case FAILED: parts.add("download failed"); break;
            default: break;
        }
        return TextUtils.join(" · ", parts);
    }

    private TextView itemRow() {
        TextView t = text(17, TEXT, false);
        t.setMinHeight(dp(44));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable sel = round(CARD, dp(8));
        sel.setStroke(dp(3), ACCENT);
        bg.addState(new int[]{android.R.attr.state_selected}, sel);
        bg.addState(new int[]{android.R.attr.state_pressed}, sel);
        bg.addState(new int[]{}, round(CARD, dp(8)));
        t.setBackground(bg);
        return t;
    }

    // --- small helpers ---

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(0, dp(5), 0, 0);
        return l;
    }

    private void add(LinearLayout row, View v, float weight, boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), weight);
        if (gap) lp.leftMargin = dp(4);
        row.addView(v, lp);
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setSingleLine(true);
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focus = round(ACCENT, dp(8));
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[]{android.R.attr.state_pressed}, focus);
        bg.addState(new int[]{}, round(CARD, dp(8)));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    /** A tab: filled when it is the one showing. */
    private Button tab(String label, View.OnClickListener click) {
        Button b = button(label, click);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        return b;
    }

    private void selectTab(Button b, boolean on) {
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focus = round(on ? ACCENT : CARD, dp(16));
        focus.setStroke(dp(2), TEXT);
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[]{}, round(on ? ACCENT : CARD, dp(16)));
        b.setBackground(bg);
        b.setTextColor(on ? TEXT : DIM);
        b.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
    }

    /** A small button: an icon with a word under it; grey when it can't be used. */
    private Button iconButton(int icon, String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setSingleLine(true);
        b.setPadding(0, dp(4), 0, dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0);
        b.setCompoundDrawablePadding(0);
        ColorStateList colors = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_enabled}, new int[]{}}, new int[]{TEXT, OFF});
        b.setTextColor(colors);
        b.setCompoundDrawableTintList(colors);
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focus = round(BG, dp(10));
        focus.setStroke(dp(2), ACCENT);
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[]{android.R.attr.state_pressed}, round(BG, dp(10)));
        bg.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    /** The round Play / Pause button. */
    private StateListDrawable playBackground() {
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focus = new GradientDrawable();
        focus.setShape(GradientDrawable.OVAL);
        focus.setColor(ACCENT);
        focus.setStroke(dp(3), TEXT);
        GradientDrawable plain = new GradientDrawable();
        plain.setShape(GradientDrawable.OVAL);
        plain.setColor(ACCENT);
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[]{android.R.attr.state_pressed}, focus);
        bg.addState(new int[]{}, plain);
        return bg;
    }

    private void setPlayIcon(boolean playing) {
        android.graphics.drawable.Drawable d = getDrawable(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        if (d == null) return;
        int size = dp(30);
        d.setBounds(0, 0, size, size);
        playPause.setCompoundDrawables(null, d, null, null);
        playPause.setPadding(0, (dp(54) - size) / 2, 0, 0);
        playPause.setContentDescription(playing ? "Pause" : "Play");
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
