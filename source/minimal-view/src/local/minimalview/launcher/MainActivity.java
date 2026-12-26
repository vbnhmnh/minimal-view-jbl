package local.minimalview.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

public class MainActivity extends Activity implements MediaHub.Listener, LyricsRepo.Callback, ArtLoader.Callback {
    private static final String DEFAULT_DOCK = "com.spotify.music,com.apple.android.music,org.smarttube.stable";
    private static final int DOCK_LIMIT = 6;

    private final Handler handler = new Handler();
    private SharedPreferences prefs;
    private MediaHub hub;
    private LyricsRepo repo;
    private final ArtLoader artLoader = new ArtLoader();
    private AudioManager audio;

    private FrameLayout root, player, idle, sheet;
    private AmbientView ambient;
    private ArtView art;
    private TextView title, artist, clock, date, bigClock, bigDate, notice, idleHint;
    private ProgressView progress;
    private Icon play, source;
    private LyricsView lyricsView;
    private LinearLayout bigDock;

    private Track track;
    private Bitmap shownArt;
    private String artOwner = "";   // key of the track whose cover is on screen
    private boolean clearPending;
    private boolean playing, resumed;
    private int retries, shownSource = -1;

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            updateClock();
            handler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 50);
        }
    };
    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            long position = hub.position();
            progress.set(position, track == null ? 0 : track.duration);
            if (playing) handler.postDelayed(this, 1000 - position % 1000 + 15);
        }
    };
    private final Runnable lyricTick = new Runnable() {
        @Override public void run() {
            // 180 ms early so the animation lands as the singer starts the line.
            long wait = lyricsView.sync(hub.position() + 180);
            if (playing && wait >= 0) handler.postDelayed(this, Math.max(30, Math.min(wait + 5, 5000)));
        }
    };
    private final Runnable clearArt = new Runnable() {
        @Override public void run() { showArt(null); }
    };
    private final Runnable retry = new Runnable() {
        @Override public void run() { if (track != null) repo.load(track, MainActivity.this); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("minimal_view", MODE_PRIVATE);
        Ui.light = prefs.getBoolean("light_mode", false);
        Ui.init(this);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        hub = new MediaHub(this, this);
        repo = new LyricsRepo(this);
        root = new FrameLayout(this);
        setContentView(root);
        ambient = new AmbientView(this);
        build();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Overlay.get(this).setLauncherVisible(true);
        hideBars();
        refreshDock();
        handler.removeCallbacks(clockTick);
        clockTick.run();
        hub.start();
    }

    @Override protected void onPause() {
        resumed = false;
        // Turning the screen off also calls onPause: do not show Back/Home then.
        if (((android.os.PowerManager) getSystemService(Context.POWER_SERVICE)).isInteractive()) Overlay.get(this).setLauncherVisible(false);
        super.onPause();
        hub.stop();
        clearPending = false;
        handler.removeCallbacksAndMessages(null); // nothing runs in the background while another app is open
    }

    @Override protected void onDestroy() {
        repo.close();
        artLoader.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() { closeSheet(); }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        closeSheet(); // Home pressed while already on Home
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) hideBars();
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // ---------- Build the interface ----------

    private void build() {
        root.removeAllViews();
        sheet = null;
        root.addView(ambient, new FrameLayout.LayoutParams(-1, -1));

        player = new FrameLayout(this);
        root.addView(player, new FrameLayout.LayoutParams(-1, -1));
        art = new ArtView(this);
        at(player, art, 64, 104, 400, 400);
        art.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launch(track == null ? "com.spotify.music" : track.app); }
        });
        title = label(Ui.bold, 28, Ui.primary());
        at(player, title, 64, 524, 400, 38);
        artist = label(Ui.medium, 21, Ui.secondary());
        at(player, artist, 64, 562, 400, 32);
        progress = new ProgressView(this, new ProgressView.OnSeek() {
            @Override public void seek(long ms) { seekTo(ms); }
        });
        at(player, progress, 64, 600, 400, 60);
        Icon previous = new Icon(this, Icon.PREV, 42, false, "Previous");
        play = new Icon(this, Icon.PLAY, 50, false, "Play or pause");
        Icon next = new Icon(this, Icon.NEXT, 42, false, "Next");
        at(player, previous, 84, 664, 100, 92);
        at(player, play, 214, 664, 100, 92);
        at(player, next, 344, 664, 100, 92);
        previous.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hub.previous(); } });
        play.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hub.toggle(); } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hub.next(); } });

        lyricsView = new LyricsView(this, new LyricsView.OnSeek() {
            @Override public void seek(long ms) { seekTo(ms); }
        });
        at(player, lyricsView, 548, 92, 668, 708);
        notice = label(Ui.semibold, 26, Ui.secondary());
        at(player, notice, 548, 400, 668, 40);

        idle = new FrameLayout(this);
        root.addView(idle, new FrameLayout.LayoutParams(-1, -1));
        bigClock = label(Ui.semibold, 208, Ui.primary());
        bigClock.setFontFeatureSettings("tnum");
        bigClock.setLetterSpacing(-0.045f);
        bigClock.setGravity(Gravity.CENTER);
        at(idle, bigClock, 0, 170, 1280, 230);
        bigDate = label(Ui.medium, 30, Ui.secondary());
        bigDate.setGravity(Gravity.CENTER);
        at(idle, bigDate, 0, 122, 1280, 44);
        bigDock = new LinearLayout(this);
        bigDock.setGravity(Gravity.CENTER);
        at(idle, bigDock, 0, 550, 1280, 160);
        idleHint = label(Ui.medium, 26, Ui.secondary());
        idleHint.setGravity(Gravity.CENTER);
        at(idle, idleHint, 0, 436, 1280, 40);

        clock = label(Ui.semibold, 24, Ui.primary());
        at(root, clock, 64, 34, 90, 36);
        date = label(Ui.medium, 20, Ui.secondary());
        at(root, date, 154, 34, 360, 36);
        Icon apps = new Icon(this, Icon.GRID, 24, true, "All apps");
        Icon controls = new Icon(this, Icon.SLIDERS, 26, true, "Controls");
        at(root, apps, 1092, 26, 52, 52);
        at(root, controls, 1164, 26, 52, 52);
        source = new Icon(this, Icon.BLUETOOTH, 26, false, ""); // a sign, not a button
        source.setClickable(false);
        source.setVisibility(View.GONE);
        at(player, source, 1034, 26, 52, 52);
        shownSource = -1;
        apps.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showApps(); } });
        controls.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showControls(); } });
        updateClock();
        showMode();
    }

    /** Places a view using 1280x800 design coordinates. */
    private static void at(FrameLayout parent, View v, float x, float y, float w, float h) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.px(w), Ui.px(h));
        p.leftMargin = Ui.px(x);
        p.topMargin = Ui.px(y);
        parent.addView(v, p);
    }

    private TextView label(android.graphics.Typeface face, float size, int color) {
        TextView v = new TextView(this);
        v.setTypeface(face);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.px(size));
        v.setTextColor(color);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setIncludeFontPadding(false);
        return v;
    }

    private void updateClock() {
        // The speaker defaults to UTC. If no time zone has been set, assume UTC+7; the installer copies the Mac's zone.
        TimeZone zone = TimeZone.getDefault();
        if (zone.getID().equals("UTC") || zone.getID().equals("GMT") || zone.getID().startsWith("Etc/")) {
            zone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh");
        }
        Calendar c = Calendar.getInstance(zone);
        String time = String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        String day = String.format(Locale.US, "%tA, %<tB %<te", c);
        clock.setText(time);
        date.setText(day);
        bigClock.setText(time);
        bigDate.setText(day);
    }

    private void showMode() {
        boolean on = track != null;
        View entering = on ? player : idle;
        if (entering.getVisibility() != View.VISIBLE) fadeIn(entering);
        int from = on ? hub.source() : -1;
        if (from != shownSource) {
            shownSource = from;
            source.setVisibility(from < 0 ? View.GONE : View.VISIBLE);
            if (from >= 0) {
                source.setType(from);
                source.setContentDescription(from == Icon.SPOTIFY ? "Playing from Spotify"
                        : from == Icon.AIRPLAY ? "Playing over AirPlay" : "Playing over Bluetooth");
                fadeIn(source);
            }
        }
        player.setVisibility(on ? View.VISIBLE : View.GONE);
        idle.setVisibility(on ? View.GONE : View.VISIBLE);
        clock.setVisibility(on ? View.VISIBLE : View.GONE);
        date.setVisibility(on ? View.VISIBLE : View.GONE);
        idleHint.setText(hub.denied ? "Can't read what's playing. Run the installer on your computer again."
                : "On Spotify or AirPlay, choose “" + SpeakerName.get(this) + "” to listen");
    }

    // ---------- Music and lyrics ----------

    @Override public void onMedia(Track next, boolean nowPlaying) {
        boolean changed = next == null ? track != null : track == null || !next.key().equals(track.key());
        track = next;
        playing = nowPlaying;
        if (nowPlaying) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        play.setType(nowPlaying ? Icon.PAUSE : Icon.PLAY);
        Bitmap picture = next == null ? null : next.art;
        if (picture == null && next != null && next.artUrl != null) {
            picture = artLoader.cached(next.artUrl);
            if (picture == null) artLoader.load(next.artUrl, this);
        }
        if (picture != null || next == null) {
            if (!same(picture, shownArt)) showArt(picture);
            else { artOwner = next == null ? "" : next.key(); keepArt(); }
        } else if (shownArt != null && !clearPending && !artOwner.equals(next.key())) {
            // The new cover usually arrives a moment after the title: keep the old one so the background fades once.
            clearPending = true;
            handler.postDelayed(clearArt, 2000);
        }
        if (changed) {
            handler.removeCallbacks(retry);
            retries = 0;
            lyricsView.setLyrics(null);
            if (next == null) {
                repo.cancel();
            } else {
                title.setText(next.title);
                artist.setText(next.artist);
                fadeIn(title);
                fadeIn(artist);
                notice.setText("Finding lyrics…");
                notice.setVisibility(View.VISIBLE);
                repo.load(next, this);
            }
        } else if (next != null && notice.getVisibility() == View.VISIBLE && retries > 0) {
            // Back on Home after losing the network: try loading the lyrics again.
            handler.removeCallbacks(retry);
            handler.postDelayed(retry, 1500);
        }
        showMode();
        startTicks();
    }

    @Override public void onArt(String url, Bitmap picture) {
        if (track == null || track.art != null || !url.equals(track.artUrl)) return;
        showArt(picture);
    }

    private void showArt(Bitmap picture) {
        keepArt();
        shownArt = picture;
        artOwner = track == null ? "" : track.key();
        art.setArt(picture);
        ambient.setArt(picture);
    }

    private void keepArt() {
        clearPending = false;
        handler.removeCallbacks(clearArt);
    }

    private static void fadeIn(View v) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(400);
    }

    private static boolean same(Bitmap a, Bitmap b) {
        return a == b || (a != null && b != null && a.sameAs(b));
    }

    private void startTicks() {
        handler.removeCallbacks(progressTick);
        handler.removeCallbacks(lyricTick);
        if (track == null) return;
        progressTick.run();
        lyricTick.run();
    }

    private void seekTo(long ms) { hub.seek(ms); }

    @Override public void onLyrics(Track from, Lyrics lyrics, boolean networkError) {
        if (track == null || !track.key().equals(from.key())) return;
        lyricsView.setLyrics(lyrics);
        if (lyrics != null) fadeIn(lyricsView);
        notice.setVisibility(lyrics == null ? View.VISIBLE : View.GONE);
        if (lyrics == null) {
            notice.setText(networkError ? "Couldn't load lyrics. Trying again…" : "No lyrics for this song");
            if (networkError && resumed) handler.postDelayed(retry, retries++ < 4 ? 8000 : 60000);
        } else if (resumed) {
            startTicks();
        }
    }

    // ---------- Apps ----------

    private void launch(String app) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(app);
        if (intent == null) intent = getPackageManager().getLeanbackLaunchIntentForPackage(app);
        if (intent == null) {
            Toast.makeText(this, "This app isn't installed", Toast.LENGTH_SHORT).show();
            return;
        }
        start(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void start(Intent intent) {
        try {
            startActivity(intent);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Couldn't open this", Toast.LENGTH_SHORT).show();
        }
    }

    private List<String> dock() {
        List<String> list = new ArrayList<>();
        for (String s : prefs.getString("dock", DEFAULT_DOCK).split(",")) if (!s.isEmpty()) list.add(s);
        return list;
    }

    private void refreshDock() {
        bigDock.removeAllViews();
        for (final String app : dock()) {
            Drawable icon;
            CharSequence name;
            try {
                PackageManager pm = getPackageManager();
                if (!pm.getApplicationInfo(app, 0).enabled) continue;
                icon = pm.getApplicationIcon(app);
                name = pm.getApplicationLabel(pm.getApplicationInfo(app, 0));
            } catch (PackageManager.NameNotFoundException e) {
                continue; // in the default dock but not installed
            }
            addDockIcon(app, icon, name);
        }
        idle.setTranslationY(bigDock.getChildCount() == 0 ? Ui.px(90) : 0); // no pinned apps: center the clock
    }

    private void addDockIcon(final String app, Drawable icon, CharSequence name) {
        ImageView v = new ImageView(this);
        v.setImageDrawable(icon);
        v.setContentDescription(name);
        v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { launch(app); } });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.px(112), Ui.px(112));
        p.leftMargin = p.rightMargin = Ui.px(26);
        bigDock.addView(v, p);
    }

    private void showApps() {
        final PackageManager pm = getPackageManager();
        final Map<String, ResolveInfo> apps = new LinkedHashMap<>();
        for (String category : new String[]{Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER}) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                if (!r.activityInfo.packageName.equals(getPackageName()) && !apps.containsKey(r.activityInfo.packageName))
                    apps.put(r.activityInfo.packageName, r);
            }
        }
        final Map<String, String> names = new LinkedHashMap<>();
        for (String app : apps.keySet()) names.put(app, apps.get(app).activityInfo.applicationInfo.loadLabel(pm).toString());
        List<String> order = new ArrayList<>(apps.keySet());
        final Collator collator = Collator.getInstance(Locale.ENGLISH);
        Collections.sort(order, new Comparator<String>() {
            @Override public int compare(String a, String b) { return collator.compare(names.get(a), names.get(b)); }
        });

        FrameLayout panel = openSheet(900, Gravity.CENTER, 680);
        TextView head = label(Ui.bold, 30, Ui.primary());
        head.setText("Apps");
        at(panel, head, 40, 30, 400, 44);
        TextView hint = label(Ui.medium, 17, Ui.secondary());
        hint.setText("Touch and hold to pin or unpin");
        hint.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        at(panel, hint, 460, 32, 400, 44);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        at(panel, scroll, 30, 92, 840, 572);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(5);
        scroll.addView(grid);
        final List<String> pinned = dock();
        for (final String app : order) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(0, Ui.px(16), 0, Ui.px(12));
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(apps.get(app).activityInfo.applicationInfo.loadIcon(pm));
            cell.addView(icon, new LinearLayout.LayoutParams(Ui.px(84), Ui.px(84)));
            final TextView name = label(Ui.medium, 17, Ui.primary());
            name.setGravity(Gravity.CENTER);
            name.setText((pinned.contains(app) ? "• " : "") + names.get(app));
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(Ui.px(152), Ui.px(30));
            np.topMargin = Ui.px(8);
            cell.addView(name, np);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { closeSheet(); launch(app); }
            });
            cell.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    name.setText((togglePin(app) ? "• " : "") + names.get(app));
                    return true;
                }
            });
            grid.addView(cell, new ViewGroup.LayoutParams(Ui.px(168), Ui.px(156)));
        }
    }

    private boolean togglePin(String app) {
        List<String> list = dock();
        boolean pin = !list.contains(app);
        if (pin) {
            int shown = bigDock.getChildCount();
            if (shown >= DOCK_LIMIT) {
                Toast.makeText(this, "You can pin up to " + DOCK_LIMIT + " apps", Toast.LENGTH_SHORT).show();
                return false;
            }
            list.add(app);
        } else {
            list.remove(app);
        }
        prefs.edit().putString("dock", TextUtils.join(",", list)).apply();
        refreshDock();
        return pin;
    }

    // ---------- Control panel ----------

    private void showControls() {
        FrameLayout panel = openSheet(400, Gravity.RIGHT | Gravity.TOP, 528);
        final int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        SliderView volume = new SliderView(this, Icon.VOLUME, "Volume", new SliderView.OnValue() {
            @Override public void changed(float v) {
                Overlay.quietUntil = SystemClock.elapsedRealtime() + 1000;
                int level = Math.round(v * max);
                if (level != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
            }
        });
        volume.setValue(audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, max));
        at(panel, volume, 24, 24, 352, 76);
        SliderView light = new SliderView(this, Icon.SUN, "Brightness", new SliderView.OnValue() {
            @Override public void changed(float v) { setBrightness(v); }
        });
        int level = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
        light.setValue((float) Math.sqrt(level / 255f));
        at(panel, light, 24, 116, 352, 76);
        tile(panel, 24, 208, Icon.WIFI, "Wi-Fi", new Runnable() {
            @Override public void run() { closeSheet(); start(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
        });
        tile(panel, 208, 208, Icon.BLUETOOTH, "Bluetooth", new Runnable() {
            @Override public void run() { closeSheet(); start(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
        });
        tile(panel, 24, 312, Ui.light ? Icon.MOON : Icon.SUN, Ui.light ? "Dark" : "Light", new Runnable() {
            @Override public void run() { toggleTheme(); }
        });
        tile(panel, 208, 312, Icon.GEAR, "Settings", new Runnable() {
            @Override public void run() { closeSheet(); start(new Intent(Settings.ACTION_SETTINGS)); }
        });
        tile(panel, 24, 416, 352, Icon.POWER, "Turn Off Screen", new Runnable() {
            @Override public void run() {
                closeSheet();
                // Spotify Speaker owns the black overlay, so music keeps playing and a touch lights the screen.
                sendBroadcast(new Intent("local.loaspotify.SCREEN_OFF").setPackage("local.loaspotify"));
            }
        });
    }

    private void tile(FrameLayout panel, float x, float y, int icon, String text, Runnable action) {
        tile(panel, x, y, 168, icon, text, action);
    }

    private void tile(FrameLayout panel, float x, float y, float width, int icon, String text, final Runnable action) {
        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(rounded(Ui.light ? 0xFFFFFFFF : 0xFF3A3A40, 20));
        Icon image = new Icon(this, icon, 26, false, null);
        image.setClickable(false);
        at(tile, image, 14, 24, 40, 40);
        TextView name = label(Ui.semibold, 18, Ui.primary());
        name.setText(text);
        at(tile, name, 62, 24, width - 66, 40);
        tile.setContentDescription(text);
        tile.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { action.run(); } });
        at(panel, tile, x, y, width, 88);
    }

    private void setBrightness(float v) {
        if (!Settings.System.canWrite(this)) {
            closeSheet();
            start(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName())));
            return;
        }
        Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.max(6, Math.round(v * v * 255)));
    }

    private void toggleTheme() {
        Ui.light = !Ui.light;
        prefs.edit().putBoolean("light_mode", Ui.light).apply();
        ambient.refreshTheme();
        Track again = track;
        build();
        refreshDock();
        track = null;       // rebuild everything with the new colors
        shownArt = null;
        onMedia(again, playing);
    }

    private FrameLayout openSheet(float w, int gravity, float h) {
        closeSheet();
        sheet = new FrameLayout(this);
        sheet.setBackgroundColor(0x73000000);
        sheet.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeSheet(); } });
        FrameLayout panel = new FrameLayout(this);
        panel.setClickable(true);
        panel.setBackground(rounded(Ui.panel(), 32));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.px(w), Ui.px(h), gravity);
        if (gravity != Gravity.CENTER) { p.rightMargin = Ui.px(48); p.topMargin = Ui.px(92); }
        sheet.addView(panel, p);
        root.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
        sheet.setAlpha(0);
        sheet.animate().alpha(1).setDuration(140);
        return panel;
    }

    private void closeSheet() {
        if (sheet == null) return;
        root.removeView(sheet);
        sheet = null;
    }

    private static GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(Ui.px(radius));
        return d;
    }
}
