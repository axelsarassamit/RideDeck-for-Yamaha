package com.axelsarassamit.gx12;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.text.InputType;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends android.app.Activity {
    private static String pendingSharedDestination;
    public static synchronized void offerSharedDestination(String value) {
        if (value == null) return;
        String safe=value.trim();
        if(safe.length()>=3 && safe.length()<=500 && !safe.contains("://") && safe.chars().noneMatch(Character::isISOControl)) pendingSharedDestination=safe;
    }
    private static synchronized String takeSharedDestination() { String value=pendingSharedDestination;pendingSharedDestination=null;return value; }
    private static final String REPOSITORY = "axelsarassamit/RideDeck-for-Yamaha";
    private static final int REQUEST_BLUETOOTH = 12;
    private String autoMapSession;
    private boolean activityResumed;
    private boolean phoneMapPending;
    private TextView castStatus;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView deviceStatus;
    private TextView updateStatus;
    private TextView trackStatus, trackArtist, musicSource;
    private PlaybackTimelineView playbackTimeline;
    private TextView phoneGuidance;
    private SpeedLimitIcon phoneSpeedLimit;
    private TextView messagePreview;
    private TextView messageSource;
    private Button playPauseButton;
    private Button previousButton;
    private Button nextButton;
    private Button dashRideButton;
    private TextView dashSessionClock;
    private TextView dashSessionToggle;
    private final Runnable dashStatusRefresh = new Runnable() {
        @Override public void run() {
            if (!activityResumed) return;
            if (!setupVisible) { DashRecordingConnection.refreshStatus();refreshDashRideControl(); }
            handler.postDelayed(this,1000);
        }
    };
    private android.widget.ImageView albumArt;
    private boolean externalVoiceDeparted;
    private HeadsetMicRoute headsetMic;
    private volatile boolean voiceSetupPending;
    private boolean voiceDashResume;
    private long voiceDashGeneration;
    private Runnable pendingHeadsetVoice;
    private android.speech.tts.TextToSpeech speech;
    private boolean speechReady;
    private String messageApp;
    private GX12NotificationListener.NotificationPreview voiceReplyTarget;
    private android.app.Dialog voiceReplyReview;
    private GX12NotificationListener.NotificationPreview voiceReviewTarget;
    private EditText voiceReviewDraft;
    private static final class RetainedReply {
        final GX12NotificationListener.NotificationPreview pending, recipient;
        final String draft;
        RetainedReply(GX12NotificationListener.NotificationPreview pending, GX12NotificationListener.NotificationPreview recipient, String draft) {
            this.pending=pending; this.recipient=recipient; this.draft=draft;
        }
    }
    private GX12NotificationListener.NotificationPreview newestSeen;
    private boolean setupVisible;
    private boolean cockpitVisible;
    private static long nextAutomaticBikeAttempt;
    private boolean activityVisible;
    private volatile File downloadedApk;
    private volatile HttpURLConnection activeUpdateConnection;
    private volatile long updateDeadline;
    private MediaController mediaController;
    private BluetoothProfile a2dpProfile;
    private BluetoothProfile headsetProfile;
    private boolean a2dpRequested;
    private boolean headsetRequested;
    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (isFinishing() || isDestroyed()) { try { BluetoothAdapter.getDefaultAdapter().closeProfileProxy(profile, proxy); } catch (RuntimeException ignored) { } return; }
            if (profile == BluetoothProfile.A2DP) { a2dpProfile = proxy; a2dpRequested = true; }
            if (profile == BluetoothProfile.HEADSET) { headsetProfile = proxy; headsetRequested = true; }
            showBluetoothConnection();
        }
        @Override public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) { a2dpProfile = null; a2dpRequested = false; }
            if (profile == BluetoothProfile.HEADSET) { headsetProfile = null; headsetRequested = false; }
            showBluetoothConnection();
        }
    };
    private final Runnable trackRefresh = new Runnable() {
        @Override public void run() {
            GX12NotificationListener.recover(MainActivity.this);
            refreshMediaSession();
            refreshWhatsAppPreview();
            if (castStatus != null) castStatus.setText(YamahaCastService.status);
            if (phoneGuidance != null) {
                phoneGuidance.setText(NativeNavigation.phoneGuidance());
                ((View) phoneGuidance.getParent()).setVisibility(
                    NativeNavigation.INSTANCE.getRoute() == null ? View.GONE : View.VISIBLE);
            }
            if (phoneSpeedLimit != null) phoneSpeedLimit.setLimit(NativeNavigation.currentSpeedLimitKph());
            if (!setupVisible && RidePreferences.automaticMap(MainActivity.this) && YamahaCastService.automaticFallbackPending && !YamahaCastService.active) {
                YamahaCastService.automaticFallbackPending = false;
                autoMapSession = null;
                handler.postDelayed(() -> {
                    if (!RidePreferences.automaticMap(MainActivity.this)) return;
                    phoneMapPending = true; if (activityResumed) openPhoneMap();
                }, 1500);
            }
            handler.postDelayed(this, 2500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        RideAppearance.prepare(this); super.onCreate(state);
        setupState = state;
        headsetMic = new HeadsetMicRoute(this);
        if(state!=null) {
            voiceDashResume=state.getBoolean("voice_dash_resume",false);
            voiceDashGeneration=state.getLong("voice_dash_generation",-1);
        }
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof GX12NotificationListener.NotificationPreview) voiceReplyTarget = (GX12NotificationListener.NotificationPreview) retained;
        if (retained instanceof RetainedReply) {
            RetainedReply reply=(RetainedReply)retained; voiceReplyTarget=reply.pending;
            if (reply.recipient != null) handler.post(() -> { if (!isFinishing() && !isDestroyed()) confirmVoiceReply(reply.recipient,reply.draft); });
        }
        if (state != null) autoMapSession = state.getString("auto_map_session");
        if (state != null) phoneMapPending = state.getBoolean("phone_map_pending", false);
        if (this instanceof SetupActivity) buildSetupScreen();
        else if (state != null && state.getBoolean("setup_visible", false)) buildSetupScreen();
        else if ("android.app.action.AUTOMATIC_ZEN_RULE".equals(getIntent().getAction())) buildSetupScreen();
        else buildScreen();
        refreshDeviceStatus();
        if (!(this instanceof SetupActivity)) StartupReveal.show(this,state,"Yamaha",RideStyle.BACKGROUND,RideTheme.accent(this),RideStyle.TEXT,()->GX12NotificationListener.activeCall!=null || getSystemService(android.media.AudioManager.class).getMode()!=android.media.AudioManager.MODE_NORMAL);
        if (state == null && RidePreferences.automaticMap(this) && RidePreferences.prefs(this).getBoolean("map_startup", true)) {
            handler.postDelayed(() -> {
                if (activityResumed && !setupVisible && !YamahaCastService.active && autoMapSession == null) startAutomaticMap();
            }, 1000);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        BikeDiagnostics.record(this, "Riding UI visible split=" + isInMultiWindowMode() + " orientation=" + getResources().getConfiguration().orientation);
        activityVisible = true;
        GX12NotificationListener.activityVisible(true); RideQuietMode.visibility(this, true);
        handler.post(callRefresh);
        String shared = BuildConfig.YAMAHA && !setupVisible ? takeSharedDestination() : null;
        if (shared != null) pendingSharedQuery=shared;
        if (pendingSharedQuery != null) { handler.removeCallbacks(openSharedQuery);handler.postDelayed(openSharedQuery,400); }
    }
    @Override protected void onStop() {
        HttpURLConnection update = activeUpdateConnection;
        if (update != null) update.disconnect();
        BikeDiagnostics.record(this, "Riding UI hidden");
        activityVisible = false;
        handler.removeCallbacks(callRefresh);
        handler.removeCallbacks(openSharedQuery);
        GX12NotificationListener.activityVisible(false); RideQuietMode.visibility(this, false);
        super.onStop();
    }
    private String pendingSharedQuery;
    private final Runnable openSharedQuery = () -> {
        String query=pendingSharedQuery;
        if(query!=null && !isFinishing() && !isDestroyed() && !setupVisible) { pendingSharedQuery=null;NavigationUi.search(this,query); }
    };
    private final Runnable callRefresh = new Runnable() {
        @Override public void run() {
            if (BuildConfig.YAMAHA && !setupVisible && !RidePreferences.prefs(MainActivity.this).getString("phone_panel", "music").equals(renderedPanel)) buildScreen();
            refreshCallPanel(); reconnectSavedBike(); handler.postDelayed(this, 500);
        }
    };
    private String renderedPanel = "music";
    private void reconnectSavedBike() {
        if (!BuildConfig.YAMAHA || !activityVisible || setupVisible || this instanceof SetupActivity || YamahaCastService.active
            || YamahaCastService.autoReconnectPaused || !RidePreferences.automaticMap(this)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < nextAutomaticBikeAttempt) return;
        nextAutomaticBikeAttempt = now + 45000;
        String address = getSharedPreferences("bike_display", MODE_PRIVATE).getString("dash_address", "");
        boolean permitted = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        boolean displayBike = RidePreferences.prefs(this).getInt("bike_profile", 1) != RidePreferences.BIKE_NAMES.length - 1;
        if (!MapDisplayPolicy.tryBike(permitted, permitted && adapter != null && adapter.isEnabled(),
            displayBike && !address.isEmpty(), true)) return;
        startAutomaticMap();
    }
    private LinearLayout callPanel;
    private LinearLayout musicPanel;
    private LinearLayout messagePanel;
    private boolean compactCall;
    private GX12NotificationListener.NotificationPreview renderedCall;
    private void refreshCallPanel() {
        GX12NotificationListener.refreshCallsIfDue();
        if (callPanel == null) return;
        GX12NotificationListener.NotificationPreview call = GX12NotificationListener.activeCall;
        if (messagePanel != null) messagePanel.setVisibility(call == null ? View.VISIBLE : View.GONE);
        if (call == renderedCall) return;
        renderedCall = call;
        callPanel.removeAllViews();
        callPanel.setVisibility(call == null ? View.GONE : View.VISIBLE);
        if (call == null) return;
        if (headsetMic != null) headsetMic.release();
        if (speech != null) speech.stop();
        TextView caller = text(IncomingCallPolicy.heading(call.incoming,call.callType) + " · " + call.appName + "\n" + (call.callerName.isEmpty()?call.title:call.callerName), compactCall ? 18 : 24, RideStyle.TEXT, true);
        caller.setMaxLines(compactCall ? 2 : 4);
        caller.setEllipsize(android.text.TextUtils.TruncateAt.END);
        callPanel.addView(caller, compactCall ? new LinearLayout.LayoutParams(0, -2, 1)
            : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        if (call.callActions != null) for (android.app.Notification.Action action : call.callActions) {
            if (action == null || action.actionIntent == null || action.getRemoteInputs() != null) continue;
            Button control = rideAction(action.title == null ? "Call control" : action.title.toString(), false);
            control.setOnClickListener(v -> {
                if (GX12NotificationListener.activeCall != call) return;
                try { action.actionIntent.send(); }
                catch (android.app.PendingIntent.CanceledException error) {
                    android.widget.Toast.makeText(this, "Call control expired. Open the call screen.", android.widget.Toast.LENGTH_LONG).show();
                }
            });
            actions.addView(control, rideWeight(56));
        }
        if (call.open != null) {
            Button open = rideAction("Open call", true);
            open.setOnClickListener(v -> {
                if (GX12NotificationListener.activeCall != call) return;
                try { call.open.send(); } catch (android.app.PendingIntent.CanceledException ignored) { }
            });
            actions.addView(open, rideWeight(56));
        }
        callPanel.addView(actions, compactCall ? new LinearLayout.LayoutParams(dp(200), -2) : new LinearLayout.LayoutParams(-1, -2));
    }

    @Override protected void onResume() {
        super.onResume();
        activityResumed = true;
        refreshDashRideControl();
        handler.removeCallbacks(dashStatusRefresh);handler.post(dashStatusRefresh);
        if (refreshAfterSetup && !(this instanceof SetupActivity)) { refreshAfterSetup = false; buildScreen(); }
        RideQuietMode.refresh(this);
        if (phoneMapPending && !setupVisible) { phoneMapPending = false; handler.postDelayed(this::openPhoneMap, 400); }
        if (externalVoiceDeparted) { headsetMic.release(); externalVoiceDeparted = false; }
        if(voiceDashResume && !voiceSetupPending) resumeDashAfterVoice();
        if (deviceStatus != null) refreshDeviceStatus();
        refreshWhatsAppPreview();
        if (downloadedApk != null && canInstallPackages()) openInstaller(downloadedApk);
        handler.removeCallbacks(trackRefresh);
        handler.post(trackRefresh);
    }

    @Override protected void onPause() {
        activityResumed = false;
        handler.removeCallbacks(dashStatusRefresh);DashRecordingConnection.stopStatusPolling();
        if (headsetMic != null) { externalVoiceDeparted = headsetMic.listening(); headsetMic.cancelPending(); }
        handler.removeCallbacks(trackRefresh);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        HttpURLConnection update = activeUpdateConnection;
        if (update != null) update.disconnect();
        if (voiceReplyReview != null) voiceReplyReview.dismiss();
        if (headsetMic != null) headsetMic.release();
        pendingHeadsetVoice = null;
        if (speech != null) { speech.stop(); speech.shutdown(); }
        worker.shutdownNow();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            try { if (a2dpProfile != null) adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProfile); } catch (Exception ignored) { }
            try { if (headsetProfile != null) adapter.closeProfileProxy(BluetoothProfile.HEADSET, headsetProfile); } catch (Exception ignored) { }
        }
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) ScreenChrome.apply(getWindow(), !setupVisible);
    }

    private SetupMenu setupMenu;
    private Bundle setupState;
    private boolean refreshAfterSetup;
    private void buildSetupScreen() {
        if (!(this instanceof SetupActivity)) {
            refreshAfterSetup = true;
            startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        setupVisible = true; cockpitVisible = false;
        albumArt = null; messagePreview = null; messageSource = null;
        trackArtist = null; musicSource = null; playbackTimeline = null;
        phoneGuidance = null; phoneSpeedLimit = null; trackStatus = null; previousButton = null; playPauseButton = null; nextButton = null;
        if (setupMenu != null) { setupState = new Bundle(); setupMenu.save(setupState); }
        setupMenu = new SetupMenu(this, "RideDeck Yamaha", RideTheme.accent(this), true, setupState, this::finish);
        LinearLayout sections = new LinearLayout(this); sections.setOrientation(LinearLayout.VERTICAL);
        setupMenu.add("screen", "General", "Screen & layout", "Light or dark, colours and control placement");
        setupMenu.add("audio", "General", "Headset & sound", "Bluetooth connection and music player");
        setupMenu.add("power", "General", "Background & power", "Screen awake and background access");
        setupMenu.add("help", "General", "Help & app", "Permissions, app information and updates");
        setupMenu.add("calls", "Ride", "Calls & messages", "Caller announcements, messages and read-only email");
        setupMenu.add("bike", "Yamaha", "Bike connection", "Saved Yamaha bike and automatic connection");
        setupMenu.add("navigation", "Yamaha", "Bike display & maps", "Built-in navigation, destinations and map display");
        setupMenu.add("data", "Yamaha", "Bike data & ride book", "Live readings, ride history and fuel");
        setupMenu.add("tests", "Yamaha", "Yamaha tests & logs", "Parked tests, optional audio and connection logs");
        LinearLayout page = setupGroup(sections, "Navigation", "Maps, destinations and display panels", false);
        page.addView(MapPanelSettings.create(this));
        setupAction(page, "Home and Work destinations", () -> choosePersonalization(6));
        setupAction(page, "Favourites", () -> showBikeFavorites());
        page = setupGroup(sections, "Cockpit appearance", "Music player, colours, messages and control placement", false);
        setupAction(page, "Appearance and colour theme", () -> RideAppearance.show(this));
        setupAction(page, "Phone mount", () -> choosePersonalization(0));
        setupAction(page, "Panel placement", () -> showLayoutChoice());
        page = setupGroup(sections, "Keep running", "Screen awake and navigation in the background", false);
        page.addView(text("RideDeck keeps the screen on while open. Navigation and the bike connection continue when you use another app or remove RideDeck from Recent apps. Use their Stop buttons to end the session.", 14, RideStyle.MUTED, false));
        android.os.PowerManager ridePower = getSystemService(android.os.PowerManager.class);
        boolean backgroundAllowed = ridePower.isIgnoringBatteryOptimizations(getPackageName());
        Button battery = button(backgroundAllowed ? "BACKGROUND BATTERY ACCESS ALLOWED" : "ALLOW BACKGROUND BATTERY ACCESS");
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(backgroundAllowed ? Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS : Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    backgroundAllowed ? null : Uri.parse("package:" + getPackageName())));
            } catch (Exception error) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        });
        page.addView(battery, buttonParams());
        page.addView(text("If your phone still limits background use, choose No restrictions or Unrestricted in its app battery settings. On Xiaomi phones, also allow Background autostart.", 14, RideStyle.MUTED, false));
        Button appBackground = button("PHONE APP SETTINGS");
        appBackground.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        page.addView(appBackground, buttonParams());
        page = setupGroup(sections, "Permissions & quiet mode", "Music and messages, notifications and interruption control", false);
        CheckBox announceCallers = new CheckBox(this); announceCallers.setText("Announce incoming caller names"); announceCallers.setTextColor(RideStyle.TEXT); announceCallers.setTextSize(16);
        announceCallers.setChecked(RidePreferences.prefs(this).getBoolean("announce_callers",true));
        announceCallers.setOnCheckedChangeListener((button,checked)->RidePreferences.prefs(this).edit().putBoolean("announce_callers",checked).apply());
        page.addView(announceCallers,buttonParams());
        page.addView(text("Names only, never phone numbers. Uses the current audio output and volume. RideDeck quiet mode pauses during calls. Email previews are read only.",14,RideStyle.MUTED,false));
        setupAction(page, "Messages and read-only email", () -> chooseMessageApps());
        setupAction(page, "Reply method", () -> choosePersonalization(2));
        page = setupGroup(sections, "App & updates", "Permissions and app information", false);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            Button quiet = button(nm.isNotificationPolicyAccessGranted() ? "QUIET MODE ENABLED" : "ENABLE QUIET MODE");
            quiet.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Quiet mode while RideDeck is open")
                .setMessage("Allow Do Not Disturb access for RideDeck. It suppresses notification sounds and pop-ups while this app is visible, including split view. Calls, music and alarms remain allowed. Messages still appear here. Leaving RideDeck disables its quiet mode.")
                .setPositiveButton("Open settings", (dialog, which) -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)))
                .setNegativeButton("Close", null).show());
            page.addView(quiet, buttonParams());
        }
        Button access = button("MUSIC + MESSAGE ACCESS"); access.setOnClickListener(v -> openNotificationAccess());
        page.addView(access, buttonParams());
        LinearLayout permissionPage = page;
        page = setupGroup(sections, "Bluetooth & headset", "Pair devices and check your audio connection", false);
        setupAction(page, "Music player", () -> chooseMusicPlayer());
        deviceStatus = text("Checking headset...", 14, RideStyle.TEXT, false);
        addCockpitCard(page, "CONNECTIONS", deviceStatus);
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            Button nearby = button("ALLOW NEARBY DEVICES");
            nearby.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH));
            page.addView(nearby, buttonParams());
        }
        Button bluetooth = button("BLUETOOTH SETTINGS"); bluetooth.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        page.addView(bluetooth, buttonParams());
        if (BuildConfig.YAMAHA) {
            page = setupGroup(sections, "Yamaha bike display", "Connect or disconnect your saved bike", false);
            CheckBox connect = new CheckBox(this); connect.setText("Connect to saved bike automatically"); connect.setTextColor(RideStyle.TEXT);
            connect.setChecked(RidePreferences.automaticMap(this));
            connect.setOnCheckedChangeListener((b, value) -> RidePreferences.prefs(this).edit().putBoolean("map_auto", value).apply());
            page.addView(connect);
            castStatus = text(YamahaCastService.status, 14, RideStyle.TEXT, false);
            addCockpitCard(page, "BIKE DISPLAY", castStatus);
            Button cast = button(YamahaCastService.active ? "DISCONNECT BIKE" : "CONNECT BIKE");
            cast.setOnClickListener(v -> { if (YamahaCastService.active) startService(new Intent(this, YamahaCastService.class).setAction(YamahaCastService.STOP)); else chooseDash(); });
            page.addView(cast, buttonParams());
            Button marker = button("BIKE POSITION ICON"); marker.setOnClickListener(v -> YamahaPositionMarker.showPicker(this));
            page.addView(marker, buttonParams());
        }
        page = setupGroup(sections, "Bike data & ride book", "Live readings, ride history and fuel", false);
        setupAction(page, "Bike data and fuel range", () -> BikeDataActivity.open(this));
        setupAction(page, "Ride book", () -> startActivity(new Intent(this, RideBookActivity.class)));
        page = setupGroup(sections, "Help & diagnostics", "View connection details and share a log file", false);
        setupAction(page, "Yamaha Bluetooth Lab", () -> YamahaLabLauncher.open(this));
        Button diagnostics = button("View and share diagnostic log");
        diagnostics.setOnClickListener(v -> worker.execute(() -> {
            final String report;
            try { report = BikeDiagnostics.report(this); }
            catch (Exception error) { runOnUiThread(() -> displayError("Could not prepare diagnostics. " + safeMessage(error))); return; }
            final String copy = report;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new android.app.AlertDialog.Builder(this).setTitle("Bike connection diagnostics").setMessage(report.length() > 12000 ? "Showing recent entries. Share log file includes the full report.\n" + report.substring(report.length() - 12000) : report)
                .setPositiveButton("Share log file", (d, w) -> worker.execute(() -> {
                    final Intent chooser;
                    try {
                        File folder = new File(getCacheDir(), "diagnostics"); folder.mkdirs();
                        File[] prior = folder.listFiles();
                        if (prior != null) for (File old : prior) if (old.getName().startsWith("RideDeck-diagnostics-") && old.getName().endsWith(".txt")) old.delete();
                        File log = new File(folder, "RideDeck-diagnostics-" + System.currentTimeMillis() + ".txt");
                        java.nio.file.Files.write(log.toPath(), copy.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        Uri file = FileProvider.getUriForFile(this, getPackageName() + ".apkprovider", log);
                        Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_STREAM, file).putExtra(Intent.EXTRA_SUBJECT, "RideDeck diagnostic report")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        share.setClipData(android.content.ClipData.newRawUri("RideDeck diagnostics", file));
                        chooser = Intent.createChooser(share, "Share log or save it to attach in this chat");
                    } catch (Exception error) { runOnUiThread(() -> displayError("Could not export log. " + safeMessage(error))); return; }
                    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) try { startActivity(chooser); } catch (RuntimeException error) { displayError("Could not open a share target."); } });
                })).setNegativeButton("Close", null).setNeutralButton("Copy", (d, w) -> {
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("RideDeck bike diagnostics", copy));
                }).show();
            });
        })); page.addView(diagnostics, buttonParams());
        Button notifications = button("Allow app notifications"); notifications.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 24);
            else android.widget.Toast.makeText(this, "Available when casting starts", android.widget.Toast.LENGTH_SHORT).show();
        }); permissionPage.addView(notifications, buttonParams());
        page = setupGroup(sections, "App & updates", "Installed version, updates and app information", false);
        updateStatus = text("Installed " + appVersion(), 14, RideStyle.TEXT, false);
        addCockpitCard(page, "APP UPDATES", updateStatus);
        Button update = button("CHECK FOR UPDATES"); update.setOnClickListener(v -> checkForUpdate()); page.addView(update, buttonParams());
        page.addView(text("Install updates while parked. Android may show an installation confirmation and a Google Play Protect scan. These screens are controlled by Android.", 14, RideStyle.MUTED, false));
        Button about = button("ABOUT"); about.setOnClickListener(v -> showAbout()); page.addView(about, buttonParams());
        styleSetupActions(sections);
        setContentView(setupMenu.view()); ScreenChrome.apply(getWindow(), false); setupMenu.show();
    }

    @Override public void onBackPressed() {
        if (RainLock.active(this)) return;
        if (setupVisible && setupMenu != null && setupMenu.back()) return;
        if (!isTaskRoot()) { super.onBackPressed(); return; }
        RideAppExit.stop(this);
        finishAndRemoveTask();
    }

    private void setupAction(LinearLayout page, String label, Runnable action) {
        Button button = button(label); button.setOnClickListener(v -> action.run()); page.addView(button, buttonParams());
    }

    private LinearLayout setupGroup(LinearLayout parent, String title, String summary, boolean expanded) {
        String id;
        switch (title) {
            case "Cockpit appearance": id="screen"; break;
            case "Bluetooth & headset": id="audio"; break;
            case "Keep running": id="power"; break;
            case "Permissions & quiet mode": id="calls"; break;
            case "Navigation": id="navigation"; break;
            case "Yamaha bike display": id="bike"; break;
            case "Bike data & ride book": id="data"; break;
            case "Help & diagnostics": id="tests"; break;
            case "RideDeck Dash": id="dash"; break;
            default: id="help";
        }
        String section = id.equals("navigation") ? "Yamaha" : id.equals("bike") || id.equals("data") || id.equals("tests") ? "Yamaha" : id.equals("calls") || id.equals("dash") ? "Ride" : "General";
        LinearLayout content=setupMenu.add(id,section,title,summary);
        if (content.getParent() == null) parent.addView(content);
        return content;
    }

    private void styleSetupActions(android.view.ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof android.widget.CompoundButton) {
                android.widget.CompoundButton choice = (android.widget.CompoundButton) child;
                choice.setTextColor(RideStyle.TEXT); choice.setTextSize(16);
                choice.setButtonTintList(android.content.res.ColorStateList.valueOf(RideTheme.accent(this)));
            } else if (child instanceof Button) {
                Button action = (Button) child; action.setAllCaps(false); action.setTextSize(16);
                String original = action.getText().toString();
                String label = original.toLowerCase(Locale.ROOT);
                if (!label.isEmpty() && original.equals(original.toUpperCase(Locale.ROOT))) action.setText(Character.toUpperCase(label.charAt(0)) + label.substring(1));
                RideStyle.action(action, true);
            } else if (child instanceof android.view.ViewGroup) styleSetupActions((android.view.ViewGroup) child);
        }
    }

    private void chooseDash() {
        if (!BuildConfig.YAMAHA) return;
        NativeNavigation.start(this);
        if (YamahaCastService.active) { castStatus.setText("Already sharing. Stop before starting another session."); return; }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
            castStatus.setText("Allow nearby devices, then tap Cast again."); return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) { castStatus.setText("Turn on Bluetooth before casting."); return; }
        java.util.ArrayList<BluetoothDevice> devices = new java.util.ArrayList<>();
        for (BluetoothDevice device : adapter.getBondedDevices()) {
            String name = device.getName();
            if (name != null && (name.toUpperCase(Locale.ROOT).contains("CCU") || name.toUpperCase(Locale.ROOT).contains("YAMAHA"))) devices.add(device);
        }
        if (devices.isEmpty()) { castStatus.setText("No paired Yamaha CCU found. Pair your dash using the bike's normal setup first. A headset is separate from the bike display."); return; }
        String savedDash = getSharedPreferences("bike_display", MODE_PRIVATE).getString("dash_address", "");
        devices.sort((a, b) -> Boolean.compare(b.getAddress().equals(savedDash), a.getAddress().equals(savedDash)));
        if (devices.get(0).getAddress().equals(savedDash)) {
            startSavedDash(savedDash); return;
        }
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) names[i] = devices.get(i).getName() + "\n" + devices.get(i).getAddress();
        new android.app.AlertDialog.Builder(this).setTitle("Choose your Yamaha dash")
            .setItems(names, (dialog, which) -> {
                String address = devices.get(which).getAddress();
                getSharedPreferences("bike_display", MODE_PRIVATE).edit().putString("dash_address", address).apply();
                startSavedDash(address);
            }).setNegativeButton("Cancel", null).show();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        // Keep the recipient and its exact reply handle through rotation during dictation.
        // Message contents and reply drafts are never written to saved state or storage.
        boolean reviewing=voiceReplyReview != null && voiceReplyReview.isShowing();
        return new RetainedReply(voiceReplyTarget,reviewing ? voiceReviewTarget : null,
            reviewing && voiceReviewDraft != null ? voiceReviewDraft.getText().toString() : "");
    }

    @Override protected void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        if (state.getBoolean("rain_lock")) RainLock.engage(this);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("rain_lock", RainLock.active(this));
        state.putBoolean("voice_dash_resume",voiceDashResume);
        state.putLong("voice_dash_generation",voiceDashGeneration);
        state.putString("auto_map_session", autoMapSession);
        if (setupMenu != null) setupMenu.save(state);
        state.putBoolean("setup_visible", setupVisible);
        state.putBoolean("phone_map_pending", phoneMapPending);
        super.onSaveInstanceState(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 83) { headsetMic.release(); resumeDashAfterVoice(); return; }
        if (request == 82) {
            headsetMic.release();
            resumeDashAfterVoice();
            GX12NotificationListener.NotificationPreview target = voiceReplyTarget; voiceReplyTarget = null;
            java.util.ArrayList<String> words = data == null ? null : data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (result == RESULT_OK && target != null && words != null && !words.isEmpty() && !words.get(0).trim().isEmpty()) confirmVoiceReply(target, words.get(0));
            return;
        }
    }

    private void showAbout() {
        String notice = "MapLibre renders the map. MapTiler supplies map data and search. Optional TomTom supplies search, motorcycle routes and traffic; otherwise Valhalla supplies routes through the public FOSSGIS server. Provider terms, quotas and attribution apply.\n\nYamaha navigation protocol adapted from Pillion, revision 29497f4. Required Notice: Copyright 2026 the Pillion authors. PolyForm Noncommercial 1.0.0. Personal and hobby use. Independent of Yamaha, Garmin and Pillion.";
        new android.app.AlertDialog.Builder(this).setTitle("RideDeck for Yamaha").setMessage(notice).setPositiveButton("Close", null).show();
    }

    private void displayError(String message) {
        new android.app.AlertDialog.Builder(this).setTitle("RideDeck")
            .setMessage(message).setPositiveButton("Close", null).show();
    }

    private void startAutomaticMap() {
        if (!BuildConfig.YAMAHA || YamahaCastService.active) return;
        YamahaCastService.autoReconnectPaused = false;
        nextAutomaticBikeAttempt = android.os.SystemClock.elapsedRealtime() + 45000;
        String address = getSharedPreferences("bike_display", MODE_PRIVATE).getString("dash_address", "");
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        boolean permitted = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        boolean displayBike = RidePreferences.prefs(this).getInt("bike_profile", 1) != RidePreferences.BIKE_NAMES.length - 1;
        if (!MapDisplayPolicy.tryBike(permitted, permitted && adapter != null && adapter.isEnabled(), displayBike && !address.isEmpty(), true)) {
            openPhoneMap(); return;
        }
        showRideMessage("Trying saved bike display...");
        try {
            autoMapSession = java.util.UUID.randomUUID().toString();
            startForegroundService(new Intent(this, YamahaCastService.class).putExtra("device", address)
                .putExtra("session", autoMapSession).putExtra("automatic", true));
        } catch (RuntimeException e) { autoMapSession = null; openPhoneMap(); }
    }

    private void openPhoneMap() { NativeNavigation.start(this); buildScreen(); }

    private void startSavedDash(String address) {
        startForegroundService(new Intent(this, YamahaCastService.class).putExtra("device", address).putExtra("dedicated", true));
        buildScreen();
    }

    private void buildScreen() {
        if (this instanceof SetupActivity) { buildSetupScreen(); return; }
        setupVisible = false; cockpitVisible = true;
        renderedPanel = RidePreferences.prefs(this).getString("phone_panel", "music");
        if (phoneMapPending) { phoneMapPending = false; handler.postDelayed(this::openPhoneMap, 400); }
        messagePreview = null; messageSource = null; albumArt = null;
        trackArtist = null; musicSource = null; playbackTimeline = null;
        phoneGuidance = null; phoneSpeedLimit = null;
        deviceStatus = text("", 12, RideStyle.MUTED, false);
        updateStatus = text("", 12, RideStyle.MUTED, false);
        boolean portrait = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        boolean compact = isInMultiWindowMode();
        boolean stacked = compact || portrait;
        boolean shortMusic = !portrait && getResources().getConfiguration().screenHeightDp < 500 && "music".equals(renderedPanel);
        boolean shortHeight = !portrait && getResources().getConfiguration().screenHeightDp < 500;
        boolean controlsRight = controlsOnRight();
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(RideStyle.BACKGROUND); root.setPadding(dp(12), dp(8), dp(12), dp(8));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + dp(12), bars.top + dp(compact ? 4 : 8), bars.right + dp(12), bars.bottom + dp(compact ? 4 : 8));
            return insets;
        });
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        VelocityBrandView logo = new VelocityBrandView(this);
        logo.setContentDescription("RideDeck for Yamaha");
        header.addView(logo,new LinearLayout.LayoutParams(dp(88),dp(48)));
        CockpitClockView clock=new CockpitClockView(this);
        ((TextView)clock.getChildAt(0)).setTextSize(9);
        ((TextView)clock.getChildAt(1)).setAutoSizeTextTypeUniformWithConfiguration(12,18,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        header.addView(clock,new LinearLayout.LayoutParams(0,dp(48),1));
        if (!compact) root.addView(header,new LinearLayout.LayoutParams(-1,dp(52)));
        castStatus = text(YamahaCastService.status, 11, RideStyle.MUTED, false);
        if (BuildConfig.YAMAHA && "music".equals(renderedPanel)) {
            phoneGuidance = text(NativeNavigation.phoneGuidance(), compact ? 22 : portrait ? 30 : 26, RideStyle.TEXT, true);
            final int guidanceHeight = compact || shortHeight ? 64 : 88;
            phoneGuidance.setMaxLines(compact || shortHeight ? 2 : 3);
            phoneGuidance.setAutoSizeTextTypeUniformWithConfiguration(12, portrait && !compact ? 30 : 26, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            phoneGuidance.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            phoneGuidance.setIncludeFontPadding(false);
            phoneGuidance.setPadding(dp(12), dp(8), dp(12), dp(8));
            phoneGuidance.setBackground(RideStyle.surface(this, RideStyle.PANEL, 8, true));
            phoneGuidance.setTag("ride_navigation_instruction");
            phoneGuidance.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle("Navigation instruction")
                .setMessage(NativeNavigation.phoneGuidance()).setPositiveButton("Close", null).show());
            phoneGuidance.setOnLongClickListener(v -> {
                new android.app.AlertDialog.Builder(this).setTitle("Navigation instruction")
                    .setMessage(NativeNavigation.phoneGuidance()).setPositiveButton("Close", null).show();
                return true;
            });
            LinearLayout guidanceRow = new LinearLayout(this); guidanceRow.setGravity(Gravity.CENTER_VERTICAL);
            guidanceRow.setVisibility(NativeNavigation.INSTANCE.getRoute() == null ? View.GONE : View.VISIBLE);
            guidanceRow.addView(phoneGuidance, new LinearLayout.LayoutParams(0, -1, 1));
            phoneSpeedLimit = new SpeedLimitIcon(this);
            phoneSpeedLimit.setLimit(NativeNavigation.currentSpeedLimitKph());
            LinearLayout.LayoutParams limitParams = new LinearLayout.LayoutParams(dp(compact || shortHeight ? 48 : 64), dp(compact || shortHeight ? 48 : 64));
            // Reserve this slot even when the sign is unavailable, so guidance
            // width never changes as speed-limit data arrives or disappears.
            android.widget.FrameLayout limitSlot = new android.widget.FrameLayout(this);
            limitSlot.addView(phoneSpeedLimit, new android.widget.FrameLayout.LayoutParams(-1, -1));
            limitParams.leftMargin = dp(8); guidanceRow.addView(limitSlot, limitParams);
            LinearLayout.LayoutParams guidanceParams = new LinearLayout.LayoutParams(-1, dp(guidanceHeight));
            guidanceParams.topMargin = dp(8); root.addView(guidanceRow, guidanceParams);
        }

        if (BuildConfig.YAMAHA) root.addView(NavigationUi.quickActions(this), new LinearLayout.LayoutParams(-1, dp(64)));

        LinearLayout workspace = new LinearLayout(this);
        workspace.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout controls = new LinearLayout(this); controls.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        // Navigation guidance shares the short landscape height with music.
        boolean compactMusic = compact || shortMusic;
        LinearLayout music = rideCard("MUSIC");
        if (compactMusic) {
            music.removeAllViews(); music.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            music.setGravity(Gravity.CENTER_VERTICAL); music.setPadding(dp(8), dp(4), dp(8), dp(4));
        }
        LinearLayout details = new LinearLayout(this); details.setGravity(Gravity.CENTER_VERTICAL);
        if (!compactMusic) {
            albumArt = new android.widget.ImageView(this); albumArt.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            albumArt.setImageDrawable(new MusicArtworkDrawable());
            albumArt.setContentDescription("Album artwork");
            albumArt.setBackground(RideStyle.surface(this, RideStyle.RAISED, 8, false));
            albumArt.setClipToOutline(true);
            LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(dp(portrait ? 88 : 64), dp(portrait ? 88 : 64)); art.rightMargin = dp(12);
            details.addView(albumArt, art);
        }
        LinearLayout metadataColumn = new LinearLayout(this); metadataColumn.setOrientation(LinearLayout.VERTICAL);
        musicSource = text(RidePreferences.musicName(this), 12, RideTheme.accent(this), true);
        musicSource.setSingleLine(true); metadataColumn.addView(musicSource);
        if (compactMusic) musicSource.setVisibility(View.GONE);
        trackStatus = text("Open " + RidePreferences.musicName(this), compactMusic ? 16 : portrait ? 22 : 20, RideStyle.TEXT, true);
        trackStatus.setMaxLines(compactMusic ? 1 : 2); trackStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        trackStatus.setPadding(0, dp(2), 0, dp(2)); metadataColumn.addView(trackStatus);
        trackArtist = text("Start a track to show its details", compactMusic ? 12 : 15, RideStyle.MUTED, false);
        trackArtist.setMaxLines(1); trackArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        metadataColumn.addView(trackArtist);
        final TextView titleView = trackStatus, artistView = trackArtist, sourceView = musicSource;
        details.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int remaining = bottom - top - artistView.getMeasuredHeight()
                - (compactMusic ? 0 : sourceView.getMeasuredHeight()) - titleView.getCompoundPaddingTop() - titleView.getCompoundPaddingBottom();
            int lines = compactMusic ? 1 : Math.max(1, Math.min(2, remaining / Math.max(1, titleView.getLineHeight())));
            if (titleView.getMaxLines() != lines) titleView.setMaxLines(lines);
        });
        details.setOnClickListener(v -> openPreferredMusic());
        music.setOnClickListener(v -> openPreferredMusic());
        details.addView(metadataColumn, new LinearLayout.LayoutParams(0, -2, 1));
        music.addView(details, compact ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        if (!compactMusic) {
            playbackTimeline = new PlaybackTimelineView(this);
            LinearLayout.LayoutParams timelineParams = new LinearLayout.LayoutParams(-1, dp(26));
            timelineParams.bottomMargin = dp(6);
            music.addView(playbackTimeline, timelineParams);
        }
        LinearLayout transport = new LinearLayout(this);
        previousButton = rideAction("|◀", false); previousButton.setContentDescription("Previous track");
        previousButton.setOnClickListener(v -> sendMedia(MediaAction.PREVIOUS));
        playPauseButton = rideAction("▶", true); playPauseButton.setContentDescription("Play or pause music");
        playPauseButton.setOnClickListener(v -> sendMedia(MediaAction.TOGGLE));
        nextButton = rideAction("▶|", false); nextButton.setContentDescription("Next track");
        nextButton.setOnClickListener(v -> sendMedia(MediaAction.NEXT));
        transport.setGravity(Gravity.CENTER_VERTICAL);
        transport.setBaselineAligned(false);
        LinearLayout.LayoutParams previousParams = rideWeight(compactMusic ? 56 : 64);
        previousParams.topMargin = 0;
        transport.addView(previousButton, previousParams);
        LinearLayout.LayoutParams playParams = rideWeight(compactMusic ? 56 : portrait ? 72 : 64);
        playParams.weight = compactMusic ? 1 : 1.3f;
        playParams.topMargin = 0;
        transport.addView(playPauseButton, playParams);
        LinearLayout.LayoutParams nextParams = rideWeight(compactMusic ? 56 : 64);
        nextParams.topMargin = 0;
        transport.addView(nextButton, nextParams); music.addView(transport, compact ? new LinearLayout.LayoutParams(dp(186), -2) : new LinearLayout.LayoutParams(-1, -2));
        if (!compact) RoadlineUi.transport(transport,previousButton,playPauseButton,nextButton);
        LinearLayout.LayoutParams musicParams = compact
            ? new LinearLayout.LayoutParams(-1, dp(72))
            : portrait ? new LinearLayout.LayoutParams(-1, 0, 0.9f)
            : new LinearLayout.LayoutParams(0, -1, 0.8f);
        if (stacked) musicParams.bottomMargin = dp(8); else musicParams.rightMargin = dp(10);
        musicPanel = music;
        android.widget.FrameLayout mediaSlot = new android.widget.FrameLayout(this); mediaSlot.setTag("ride_media_pane");
        mediaSlot.addView(music, new android.widget.FrameLayout.LayoutParams(-1, -1));
        callPanel = rideCard("");
        callPanel.removeAllViews();
        callPanel.setBackground(RideStyle.surface(this, RideStyle.RAISED, 8, true));
        compactCall = compact;
        if (compact) callPanel.setPadding(dp(8), dp(4), dp(8), dp(4));
        callPanel.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        callPanel.setGravity(Gravity.CENTER_VERTICAL);
        callPanel.setVisibility(View.GONE); renderedCall = null;
        if (BuildConfig.YAMAHA && !"music".equals(RidePreferences.prefs(this).getString("phone_panel", "music"))) {
            mediaSlot.removeView(music);
            mediaSlot.addView(NavigationUi.panel(this), new android.widget.FrameLayout.LayoutParams(-1, -1));
        }
        if (BuildConfig.YAMAHA && !"music".equals(renderedPanel)) {
            musicParams = stacked ? new LinearLayout.LayoutParams(-1, 0, 1f)
                : new LinearLayout.LayoutParams(0, -1, 1.4f);
        }
        controls.addView(mediaSlot, musicParams);

        LinearLayout messages = rideCard("MESSAGES");
        messages.setTag("ride_message_box");
        messages.setBackground(RideStyle.surface(this, RideStyle.PANEL, 10, false));
        messages.getChildAt(0).setVisibility(View.GONE);
        if (shortMusic) messages.setPadding(dp(16), dp(8), dp(16), dp(8));
        messageSource = text("LATEST MESSAGE", compact ? 13 : 14, RideTheme.accent(this), true);
        messageSource.setMaxLines(1); messageSource.setEllipsize(android.text.TextUtils.TruncateAt.END);
        messages.addView(messageSource);
        messagePreview = text("No new messages", compact ? 14 : 16, RideStyle.MUTED, false);
        messagePreview.setTextSize(compact ? 16 : portrait ? 20 : 18);
        messagePreview.setLineSpacing(dp(3), 1f);
        messagePreview.setPadding(0, dp(8), 0, dp(8));
        messagePreview.setMaxLines(portrait ? 7 : 4); messagePreview.setEllipsize(android.text.TextUtils.TruncateAt.END);
        messagePreview.setOnClickListener(v -> showFullMessage());
        messageSource.setOnClickListener(v -> showFullMessage());
        messages.setOnClickListener(v -> showFullMessage());
        messages.addView(messagePreview, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout messageActions = new LinearLayout(this);
        Button listen = rideAction("Read aloud", false); listen.setOnClickListener(v -> readMessageAloud());
        messageActions.addView(listen, rideWeight(56));
        Button seenNext = rideAction("Seen / next", false);
        seenNext.setOnClickListener(v -> acknowledgeMessage(displayedMessage()));
        messageActions.addView(seenNext, rideWeight(56));
        RoadlineUi.messageAction(listen); RoadlineUi.messageAction(seenNext);
        messages.addView(messageActions);
        messagePanel = messages;
        android.widget.FrameLayout messageSlot = new android.widget.FrameLayout(this); messageSlot.setTag("ride_message_pane");
        messageSlot.addView(messages, new android.widget.FrameLayout.LayoutParams(-1, -1));
        messageSlot.addView(callPanel, new android.widget.FrameLayout.LayoutParams(-1, -1));
        controls.addView(messageSlot, stacked ? new LinearLayout.LayoutParams(-1, 0, 1)
            : new LinearLayout.LayoutParams(0, -1, 1));
        if (!stacked && controlsRight) {
            controls.removeView(mediaSlot); controls.addView(mediaSlot);
            musicParams.rightMargin = 0; musicParams.leftMargin = dp(10); mediaSlot.setLayoutParams(musicParams);
        }
        workspace.addView(controls, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-1, 0, 1); wp.topMargin = dp(8);
        root.addView(workspace, wp);

        LinearLayout dock = new LinearLayout(this);
        Button settings = rideAction("Setup", false);
        settings.setOnClickListener(v -> buildSetupScreen());
        RoadlineUi.setup(settings);
        if (!compact) header.addView(settings, new LinearLayout.LayoutParams(dp(72), dp(48)));
        String[] labels = new String[]{"Yamaha", "Camera", "Voice", "Ride"};
        for (String label : labels) {
            if (label.equals("Ride")) { addDashRideDock(dock,compact,false);continue; }
            Button action = rideAction(label, false);
            if (label.equals("Yamaha")) {
                action.setContentDescription("Yamaha bike connection and screen options");
                action.setOnLongClickListener(v -> { RideAppExit.stop(this); finishAndRemoveTask(); return true; });
            }
            action.setOnClickListener(v -> {
                switch (label) {
                    case "Yamaha": showBikeScreenMenu(); break;
                    case "Camera": showQuickCamera(); break;
                    case "Voice": startGoogleVoice(); break;
                }
            }); dock.addView(action, rideWeight(compact || shortHeight ? 56 : 64));
        }
        if (compact) {
            settings.setContentDescription("Setup - use while parked");
            LinearLayout.LayoutParams gear = new LinearLayout.LayoutParams(dp(56), dp(56));
            gear.setMargins(dp(3), dp(4), dp(3), 0);
            dock.addView(settings, gear);
        }
        RoadlineUi.dock(dock);
        Button rainLock = rideAction(compact ? "Lock" : "Rain lock", false);
        rainLock.setMaxLines(2);
        rainLock.setContentDescription("Rain lock: prevent accidental touches");
        rainLock.setOnClickListener(v -> RainLock.engage(this));
        dock.addView(rainLock, rideWeight(compact ? 56 : 64));
        RideStyle.mirrorActions(dock,controlsRight);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2); dp.topMargin = dp(8);
        root.addView(dock, dp);
        setContentView(root);
        ScreenChrome.apply(getWindow(), true);
        androidx.core.view.ViewCompat.requestApplyInsets(root);
        refreshMediaSession(); refreshWhatsAppPreview();
    }

    private void addDashRideDock(LinearLayout dock, boolean compact, boolean reversed) {
        dashSessionClock = new TextView(this);dashSessionToggle = new TextView(this);
        LinearLayout rideTile = DashDockControls.rideTile(this,dashSessionClock,dashSessionToggle,compact);
        dashSessionToggle.setOnClickListener(v -> { DashRideUi.toggle(this);refreshDashRideControl(); });
        dashSessionToggle.setOnLongClickListener(v -> {
            new android.app.AlertDialog.Builder(this).setTitle("End ride?")
                .setMessage("Stop the ride timer and Dash recording session?")
                .setNegativeButton("Cancel",null).setPositiveButton("End ride",(d,w) -> { DashRideService.end(this);refreshDashRideControl(); }).show();return true;
        });
        dashRideButton = DashDockControls.dashButton(this);dashRideButton.setOnClickListener(v -> DashRideUi.show(this));
        if (reversed) { dock.addView(dashRideButton,DashDockControls.tileParams(this,compact));dock.addView(rideTile,DashDockControls.tileParams(this,compact)); }
        else { dock.addView(rideTile,DashDockControls.tileParams(this,compact));dock.addView(dashRideButton,DashDockControls.tileParams(this,compact)); }
        refreshDashRideControl();
    }

    private void refreshDashRideControl() {
        if (dashRideButton == null) return;
        boolean available = DashCompanion.installed(this);
        dashRideButton.setVisibility(available ? View.VISIBLE : View.GONE);
        long elapsed = DashRideService.elapsed();boolean active = DashRideService.active();
        if (dashSessionClock != null) dashSessionClock.setText(DashDockControls.elapsedLabel(elapsed));
        if (dashSessionToggle != null) { dashSessionToggle.setText(active ? "Pause" : elapsed > 0 ? "Resume" : "Start");dashSessionToggle.setContentDescription(active ? "Pause ride and Dash recording" : "Start or resume ride"); }
        DashRecordingStatus.State recording = DashRecordingConnection.STATUS.state(android.os.SystemClock.elapsedRealtime());
        String label = DashDockPresentation.label(available,recording == DashRecordingStatus.State.RECORDING,
            recording == DashRecordingStatus.State.STARTING,active && recording != DashRecordingStatus.State.IDLE,DashRecordingConnection.connected(),
            DashRecordingConnection.STATUS.fresh(android.os.SystemClock.elapsedRealtime()));
        dashRideButton.setText(label);
        dashRideButton.setTextColor(available && recording == DashRecordingStatus.State.RECORDING ? RideStyle.DANGER : RideStyle.TEXT);
        dashRideButton.setContentDescription(available ? "RideDeck Dash. " + DashRecordingConnection.STATUS.label(android.os.SystemClock.elapsedRealtime()) + ". Open ride controls." : "Ride session");
    }

    private LinearLayout rideCard(String label) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10)); card.setBackground(RideStyle.surface(this, RideStyle.PANEL, 10, false));
        TextView title = text(label, 11, RideStyle.MUTED, true); title.setLetterSpacing(0.12f);
        card.addView(title, new LinearLayout.LayoutParams(-1, dp(18))); return card;
    }

    private android.graphics.drawable.GradientDrawable rideBackground(int color, int radius) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(radius)); return shape;
    }

    private Button rideAction(String label, boolean primary) {
        boolean icon = java.util.Arrays.asList("Yamaha", "Map", "Camera", "Voice", "Setup", "|◀", "▶", "▶|").contains(label);
        Button action = icon ? new ControlIconButton(this, label, primary) : button(label); action.setAllCaps(false); action.setTextSize(16);
        action.setTypeface(Typeface.DEFAULT, Typeface.BOLD); action.setMinWidth(0); action.setMinimumWidth(0);
        action.setMinHeight(dp(56)); action.setMinimumHeight(dp(56));
        action.setPadding(dp(4), dp(4), dp(4), dp(4)); action.setMaxLines(1);
        action.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{0xff8191a1, primary ? AppearancePalette.onAccent(RideAppearance.isDark(this)) : RideStyle.TEXT}));
        action.setBackgroundTintList(null);
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, RideStyle.surface(this, RideStyle.PANEL, 8, true));
        states.addState(new int[]{android.R.attr.state_pressed}, rideBackground(RideStyle.LINE, 8));
        states.addState(new int[]{}, RideStyle.surface(this, primary ? RideTheme.accent(this) : RideStyle.RAISED, 8, !primary));
        action.setBackground(states);
        if (label.equals("Read aloud") || label.equals("Seen / next")) {
            android.graphics.drawable.Drawable mark = getDrawable(label.equals("Read aloud") ? R.drawable.control_speaker : R.drawable.control_seen);
            mark.setTint(primary ? AppearancePalette.onAccent(RideAppearance.isDark(this)) : RideTheme.accent(this));
            mark.setBounds(0, 0, dp(22), dp(22));
            action.setCompoundDrawables(mark, null, null, null); action.setCompoundDrawablePadding(dp(6));
            action.setPadding(dp(10), dp(4), dp(10), dp(4));
        }
        return action;
    }

    private LinearLayout.LayoutParams rideWeight(int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(height), 1);
        p.setMargins(dp(3), dp(4), dp(3), 0); return p;
    }

    private void showBikeScreenMenu() {
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
            .setTitle("Yamaha bike screen")
            .setItems(new String[]{YamahaCastService.active ? "Disconnect bike" : "Connect bike",
                "Bike navigation views"},
                (d, choice) -> {
                    if (choice == 0) { castOrStop(); return; }
                    new android.app.AlertDialog.Builder(this).setTitle("Bike navigation views")
                        .setMessage("Use Navigation > Change view on the bike to choose Default view, Turn-by-turn or Turn list. Music controls stay on the phone. The bike's built-in music player uses its Yamaha connection.")
                        .setPositiveButton("Close", null).show();
                }).setNegativeButton("Close", null).create();
        dialog.show();
    }

    private void castOrStop() {
        if (YamahaCastService.active) {
            YamahaCastService.stop(this);
            android.widget.Toast.makeText(this, "Casting stopped", android.widget.Toast.LENGTH_SHORT).show();
        } else {
            if (castStatus == null) castStatus = text("", 14, RideStyle.TEXT, false);
            chooseDash();
        }
    }

    private GX12NotificationListener.NotificationPreview displayedMessage() {
        List<GX12NotificationListener.NotificationPreview> messages = GX12NotificationListener.selectedPreviews(this);
        if (messages.isEmpty()) return null;
        if (messages.get(0) != newestSeen) { newestSeen = messages.get(0); messageApp = null; }
        return messages.get(0);
    }

    private void acknowledgeMessage(GX12NotificationListener.NotificationPreview item) {
        BikeDiagnostics.record(this, "Message seen/next requested available=" + (item != null));
        if (item == null) return;
        GX12NotificationListener.acknowledge(item);
        if (item.markRead != null) try { item.markRead.send(); }
        catch (android.app.PendingIntent.CanceledException ignored) { }
        refreshWhatsAppPreview();
    }

    private void showFullMessage() {
        GX12NotificationListener.NotificationPreview item = displayedMessage();
        android.app.Dialog reader = new android.app.Dialog(this);
        reader.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(RideStyle.BACKGROUND);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page, (view, insets) -> {
            androidx.core.graphics.Insets edges = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(edges.left + dp(16), edges.top + dp(16), edges.right + dp(16), edges.bottom + dp(16)); return insets;
        });
        TextView source = text(item == null ? "Messages" : item.appName + " - " + item.title, 24, RideTheme.accent(this), true);
        page.addView(source);
        TextView body = text(item == null ? "No message available yet. Enable music + message access in Setup and check notification previews in the selected messaging apps." : item.text, 26, RideStyle.TEXT, false);
        body.setPadding(0, dp(16), 0, dp(16));
        ScrollView scroll = new ScrollView(this); scroll.addView(body); page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        Button close = rideAction("Close", false); close.setOnClickListener(v -> reader.dismiss()); actions.addView(close, rideWeight(72));
        Button read = rideAction("Seen / next", false);
        read.setEnabled(item != null);
        read.setOnClickListener(v -> {
            acknowledgeMessage(item); reader.dismiss();
            if (displayedMessage() != null) showFullMessage();
        });
        Button reply = rideAction("Reply", true); reply.setEnabled(item != null && !RidePreferences.readOnlyEmail(item.packageName));
        reply.setVisibility(item != null && RidePreferences.readOnlyEmail(item.packageName) ? View.GONE : View.VISIBLE);
        reply.setOnClickListener(v -> { reader.dismiss(); replyByVoice(item); }); if(item==null || !RidePreferences.readOnlyEmail(item.packageName)) actions.addView(reply, rideWeight(72));
        Button aloud = rideAction("Read aloud", false); aloud.setEnabled(item != null);
        aloud.setOnClickListener(v -> readMessageAloud(item)); actions.addView(aloud, rideWeight(72)); actions.addView(read, rideWeight(72));
        if (getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            LinearLayout rows = new LinearLayout(this); rows.setOrientation(LinearLayout.VERTICAL);
            while (actions.getChildCount()>0) {
                LinearLayout pair = new LinearLayout(this);
                for (int column = 0; column < 2 && actions.getChildCount()>0; column++) {
                    android.view.View action = actions.getChildAt(0); actions.removeViewAt(0); pair.addView(action, rideWeight(72));
                } rows.addView(pair);
            } page.addView(rows);
        } else page.addView(actions);
        body.setOnClickListener(v -> reader.dismiss());
        reader.setContentView(page); reader.show();
        if (reader.getWindow() != null) {
            reader.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(RideStyle.BACKGROUND));
            reader.getWindow().setLayout(-1, -1);
            ScreenChrome.apply(reader.getWindow(), true);
            androidx.core.view.ViewCompat.requestApplyInsets(page);
        }
    }

    private boolean openReplyConversation(GX12NotificationListener.NotificationPreview target) {
        try {
            if (target.open != null) target.open.send();
            else {
                Intent launch = getPackageManager().getLaunchIntentForPackage(target.packageName);
                if (launch == null) { showRideMessage("Messaging app is not available."); return false; }
                startActivity(launch);
            }
            return true;
        } catch (android.app.PendingIntent.CanceledException | RuntimeException error) {
            showRideMessage("Conversation is no longer available. Try a newer message."); return false;
        }
    }

    private void replyByVoice(GX12NotificationListener.NotificationPreview target) {
        if (target == null || RidePreferences.readOnlyEmail(target.packageName)) return;
        GX12NotificationListener.reloadSelected();
        if (RidePreferences.prefs(this).getInt("reply_mode", 0) == 1) {
            new android.app.AlertDialog.Builder(this).setTitle("Voice message in " + target.appName)
                .setMessage("Record a voice message in the conversation. To dictate a text reply here, choose Voice to text in Reply method.")
                .setNegativeButton("Cancel", null).setPositiveButton("Open conversation", (d, w) -> openReplyConversation(target))
                .show(); return;
        }
        // Text dictation never changes to voice-message mode because an action is missing.
        Intent speechIntent = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Reply to " + target.title + " in " + target.appName);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        speechIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, VoiceLanguage.tag(this));
        voiceReplyTarget = target;
        BikeDiagnostics.record(this, "Text reply dictation requested app=" + target.packageName + " inline=" + (target.reply != null));
        withHeadsetMicrophone(() -> {
            try { startActivityForResult(speechIntent, 82); }
            catch (RuntimeException e) {
                headsetMic.release(); voiceReplyTarget = null;
                resumeDashAfterVoice();
                confirmVoiceReply(target, "");
                android.widget.Toast.makeText(this, "Speech recognition is unavailable. You can type your reply.", android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    private Button replyControl(String label, boolean primary) {
        Button action = rideAction(label, primary);
        action.setTextSize(primary ? 26 : 22);
        action.setMinHeight(dp(88)); action.setMinimumHeight(dp(88));
        action.setPadding(dp(16), dp(12), dp(16), dp(12)); action.setMaxLines(2);
        return action;
    }

    private void confirmVoiceReply(GX12NotificationListener.NotificationPreview target, String words) {
        if (target == null || RidePreferences.readOnlyEmail(target.packageName)) return;
        GX12NotificationListener.reloadSelected();
        if (voiceReplyReview != null) voiceReplyReview.dismiss();
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            && getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout root = new LinearLayout(this); root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setBackgroundColor(RideStyle.BACKGROUND); root.setFocusableInTouchMode(true);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL);
        TextView heading = text("Reply · " + target.appName, 20, RideTheme.accent(this), true); page.addView(heading);
        TextView recipient = text("To: " + target.title, 26, RideStyle.TEXT, true);
        recipient.setMaxLines(2); recipient.setEllipsize(android.text.TextUtils.TruncateAt.END);
        recipient.setPadding(0, dp(8), 0, dp(12)); page.addView(recipient);
        TextView status = text("Check your words, then send.", 18, RideStyle.MUTED, false);
        status.setPadding(0, 0, 0, dp(16)); page.addView(status);
        TextView caption = text("YOUR REPLY", 16, RideTheme.accent(this), true);
        caption.setPadding(0, 0, 0, dp(8)); page.addView(caption);
        EditText draft = new EditText(this); draft.setHint("Your reply"); draft.setText(words);
        draft.setTag("reply_review_draft");
        draft.setTextSize(28); draft.setTextColor(RideStyle.TEXT); draft.setHintTextColor(RideStyle.MUTED);
        draft.setMinLines(3); draft.setMaxLines(10); draft.setGravity(Gravity.TOP);
        draft.setPadding(dp(20), dp(16), dp(20), dp(16)); draft.setBackground(RideStyle.surface(this, RideStyle.PANEL, 12, true));
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        draft.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        draft.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(draft.getWindowToken(), 0);
            root.requestFocus(); return true;
        });
        page.addView(draft, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout fallback = new LinearLayout(this);
        Button copy = replyControl("Copy text", false); Button open = replyControl("Open conversation", false);
        LinearLayout.LayoutParams copySize = new LinearLayout.LayoutParams(0, dp(88), 1); copySize.setMargins(0, dp(16), dp(6), 0);
        LinearLayout.LayoutParams openSize = new LinearLayout.LayoutParams(0, dp(88), 1); openSize.setMargins(dp(6), dp(16), 0, 0);
        fallback.addView(copy, copySize); fallback.addView(open, openSize); page.addView(fallback);
        ScrollView content = new ScrollView(this); content.setFillViewport(false); content.addView(page);
        root.addView(content, wide ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout controls = new LinearLayout(this); controls.setOrientation(LinearLayout.VERTICAL);
        Button send = replyControl("Send reply", true); Button again = replyControl("Speak again", false); Button cancel = replyControl("Cancel", false);
        if (wide) {
            LinearLayout.LayoutParams controlSize = new LinearLayout.LayoutParams(dp(232), -1); controlSize.leftMargin = dp(24); root.addView(controls, controlSize);
            for (Button action : new Button[]{send, again, cancel}) {
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(88)); size.bottomMargin = dp(12); controls.addView(action, size);
            }
        } else {
            LinearLayout.LayoutParams controlSize = new LinearLayout.LayoutParams(-1, -2); controlSize.topMargin = dp(20); root.addView(controls, controlSize);
            controls.addView(send, new LinearLayout.LayoutParams(-1, dp(88)));
            LinearLayout secondary = new LinearLayout(this);
            LinearLayout.LayoutParams againSize = new LinearLayout.LayoutParams(0, dp(88), 1); againSize.setMargins(0, dp(12), dp(6), 0);
            LinearLayout.LayoutParams cancelSize = new LinearLayout.LayoutParams(0, dp(88), 1); cancelSize.setMargins(dp(6), dp(12), 0, 0);
            secondary.addView(again, againSize); secondary.addView(cancel, cancelSize); controls.addView(secondary);
        }
        Runnable updateAvailability = () -> {
            boolean selected = RidePreferences.selectedMessages(this).contains(target.packageName);
            boolean available = selected && target.reply != null;
            send.setEnabled(available);
            fallback.setVisibility(available ? View.GONE : View.VISIBLE);
            status.setText(available ? "Check your words, then send." : !selected
                ? "This app is no longer selected in Messaging apps. Your draft is still here."
                : "Direct reply is unavailable for this message. Copy your words, then open " + target.appName + " to paste and send.");
        };
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Reply draft", draft.getText().toString()));
            android.widget.Toast.makeText(this, "Reply text copied", android.widget.Toast.LENGTH_SHORT).show();
        });
        open.setOnClickListener(v -> openReplyConversation(target));
        cancel.setOnClickListener(v -> dialog.dismiss());
        // Keep the review open behind dictation, so cancellation preserves edits.
        again.setOnClickListener(v -> replyByVoice(target));
        send.setOnClickListener(v -> {
            String replyText = draft.getText().toString().trim();
            if (replyText.isEmpty()) { draft.setError("Enter or dictate a reply first"); return; }
            GX12NotificationListener.reloadSelected();
            GX12NotificationListener.ReplyAction action = target.reply;
            if (!RidePreferences.selectedMessages(this).contains(target.packageName) || action == null) {
                updateAvailability.run(); return;
            }
            android.os.Bundle results = new android.os.Bundle(); results.putCharSequence(action.input.getResultKey(), replyText);
            Intent response = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            android.app.RemoteInput.addResultsToIntent(action.inputs, response, results);
            if (Build.VERSION.SDK_INT >= 28) android.app.RemoteInput.setResultsSource(response, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT);
            try {
                action.intent.send(this, 0, response);
                BikeDiagnostics.record(this, "Text reply handed to app=" + target.packageName);
                dialog.dismiss(); android.widget.Toast.makeText(this, "Reply handed to " + target.appName, android.widget.Toast.LENGTH_SHORT).show();
            } catch (android.app.PendingIntent.CanceledException | RuntimeException error) {
                if (target.reply == action) target.reply = null;
                BikeDiagnostics.record(this, "Text reply rejected app=" + target.packageName + " reason=" + error.getClass().getSimpleName());
                updateAvailability.run();
                status.setText("The reply control expired or was rejected. Your draft is still here. Copy your words, then open the conversation to paste and send.");
            }
        });
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets edges = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            int keyboard = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom;
            view.setPadding(edges.left + dp(20), edges.top + dp(20), edges.right + dp(20), Math.max(edges.bottom, keyboard) + dp(20)); return insets;
        });
        dialog.setContentView(root); voiceReplyReview = dialog; voiceReviewTarget=target; voiceReviewDraft=draft;
        dialog.setOnDismissListener(d -> { if (voiceReplyReview == dialog) { voiceReplyReview = null; voiceReviewTarget=null; voiceReviewDraft=null; } });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(RideStyle.BACKGROUND));
            dialog.getWindow().setLayout(-1, -1);
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            ScreenChrome.apply(dialog.getWindow(), true);
        }
        root.requestFocus(); androidx.core.view.ViewCompat.requestApplyInsets(root); updateAvailability.run();
    }

    private void showQuickCamera() {
        LinearLayout choices = new LinearLayout(this); choices.setOrientation(LinearLayout.VERTICAL);
        choices.setPadding(dp(16), dp(8), dp(16), dp(8));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this).setTitle("Quick camera")
            .setView(choices).setNegativeButton("Cancel", null).create();
        for (boolean video : new boolean[]{false, true}) {
            LinearLayout row = new LinearLayout(this);
            for (boolean front : new boolean[]{false, true}) {
                Button action = rideAction((front ? "Front" : "Rear") + (video ? " video" : " photo"), false);
                action.setOnClickListener(v -> {
                    dialog.dismiss();
                    startActivity(new Intent(this, QuickCameraActivity.class).putExtra("front", front).putExtra("video", video));
                }); row.addView(action, rideWeight(72));
            } choices.addView(row);
        } dialog.show();
    }

    private void choosePersonalization(int which) {
                if (which == 10 || which == 4) RideAppearance.show(this);
            else if (which == 0) new android.app.AlertDialog.Builder(this).setTitle("Phone mount position")
                    .setSingleChoiceItems(new String[]{"Left: music controls on left", "Centre: controls on left", "Right: music controls on right"}, RidePreferences.prefs(this).getInt("mount", 1), (d, selected) -> {
                        RidePreferences.prefs(this).edit().putInt("mount", selected).apply(); d.dismiss(); buildSetupScreen();
                    }).setNegativeButton("Cancel", null).show();
                else if (which == 1) chooseMessageApps();
                else if (which == 3) showLayoutChoice();
                else if (which == 5) chooseMusicPlayer();
                else if (which == 7) showBikeFavorites();
                else if (which == 8) prepareFuelStations();
                else if (which == 9) YamahaPositionMarker.showPicker(this);
                else if (which == 6) {
                    LinearLayout fields = new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(24), dp(12), dp(24), 0);
                    EditText home = new EditText(this); home.setHint("Home: latitude,longitude"); home.setText(RidePreferences.prefs(this).getString("bike_home", ""));
                    EditText work = new EditText(this); work.setHint("Work: latitude,longitude"); work.setText(RidePreferences.prefs(this).getString("bike_work", "")); fields.addView(home); fields.addView(work);
                    android.app.AlertDialog destinations = new android.app.AlertDialog.Builder(this).setTitle("Bike destinations")
                        .setMessage("Enter latitude,longitude, or use destination search > Save place > Home or Work. Leave a field blank to clear it. Saved only on this phone. Reconnect the bike after changes.")
                        .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
                    destinations.setOnShowListener(d -> destinations.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                            boolean valid = true;
                            for (EditText field : new EditText[]{home, work}) {
                                String coordinate = field.getText().toString().trim();
                                if (!coordinate.isEmpty() && !validBikeCoordinate(coordinate)) {
                                    field.setError("Use latitude,longitude or save a destination search result"); valid = false;
                                }
                            }
                            if (!valid) return;
                            RidePreferences.prefs(this).edit().putString("bike_home", home.getText().toString().trim()).putString("bike_work", work.getText().toString().trim()).apply();
                            destinations.dismiss();
                            buildSetupScreen();
                        })); destinations.show();
                }
                else if (which == 2) new android.app.AlertDialog.Builder(this).setTitle("Reply method")
                    .setSingleChoiceItems(new String[]{"Voice to text - confirm before sending", "Voice message - open original app"}, RidePreferences.prefs(this).getInt("reply_mode", 0), (d, choice) -> {
                        RidePreferences.prefs(this).edit().putInt("reply_mode", choice).apply(); d.dismiss(); buildSetupScreen();
                    }).setNegativeButton("Cancel", null).show();
    }

    private void showBikeFavorites() { FavoritePlacesActivity.open(this); }
    private boolean validBikeCoordinate(String coordinate) {
        try { return NavigationApi.INSTANCE.coordinate(coordinate) != null; }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private void prepareFuelStations() { FuelStationsActivity.open(this); }

    private void chooseMusicPlayer() {
        java.util.LinkedHashMap<String, String> choices = new java.util.LinkedHashMap<>();
        for (int i = 0; i < RidePreferences.MUSIC_PACKAGES.length; i++) {
            String pkg = RidePreferences.MUSIC_PACKAGES[i];
            if (getPackageManager().getLaunchIntentForPackage(pkg) != null) choices.put(pkg, RidePreferences.MUSIC_NAMES[i]);
        }
        Intent category = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC);
        for (android.content.pm.ResolveInfo app : getPackageManager().queryIntentActivities(category, 0)) {
            choices.putIfAbsent(app.activityInfo.packageName, app.loadLabel(getPackageManager()).toString());
        }
        if (choices.isEmpty()) { displayError("No supported music player is installed. Install your music app first."); return; }
        java.util.List<String> packages = new java.util.ArrayList<>(choices.keySet());
        new android.app.AlertDialog.Builder(this).setTitle("Music player")
            .setSingleChoiceItems(choices.values().toArray(new String[0]), packages.indexOf(RidePreferences.selectedMusic(this)), (dialog, which) -> {
                RidePreferences.prefs(this).edit().putString("music_app", packages.get(which)).apply();
                mediaController = null; dialog.dismiss(); buildSetupScreen();
            }).setNegativeButton("Cancel", null).show();
    }
    private void openPreferredMusic() {
        refreshMediaSession();
        if (mediaController != null) {
            PlaybackState state = mediaController.getPlaybackState();
            if (state != null && state.getState() != PlaybackState.STATE_PLAYING) mediaController.getTransportControls().play();
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(RidePreferences.selectedMusic(this));
        if (launch == null) { showRideMessage("Your selected music player is not installed. Choose a player in Setup > General > Headset & sound."); return; }
        try {
            android.content.pm.ActivityInfo info = getPackageManager().resolveActivity(launch, 0).activityInfo;
            if (info.launchMode == android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK || info.launchMode == android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE) {
                showRideMessage("Opening " + RidePreferences.musicName(this) + ". Start a track, then return to RideDeck.");
                startActivity(launch);
            } else {
                launch.setFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                startActivity(launch, android.app.ActivityOptions.makeTaskLaunchBehind().toBundle());
                showRideMessage("Opened " + RidePreferences.musicName(this) + " behind RideDeck. You may need to start a track in that app first.");
            }
        } catch (Exception error) { showRideMessage("Could not open your music player."); }
    }

    private boolean controlsOnRight() {
        int layout = RidePreferences.prefs(this).getInt("controls_side", 0);
        return layout == 2 || (layout == 0 && RidePreferences.prefs(this).getInt("mount", 1) == 2);
    }

    private void showLayoutChoice() {
        new android.app.AlertDialog.Builder(this).setTitle("Phone panel placement")
            .setSingleChoiceItems(new String[]{"Automatic based on phone mount", "Map / music left, messages right", "Messages left, map / music right"},
                RidePreferences.prefs(this).getInt("controls_side", 0), (dialog, choice) -> {
                    RidePreferences.prefs(this).edit().putInt("controls_side", choice).apply();
                    dialog.dismiss(); buildScreen();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseMessageApps() {
        String[] packages = RidePreferences.messagePackages(this);
        java.util.Set<String> selected = RidePreferences.selectedMessages(this);
        boolean[] checked = new boolean[packages.length];
        for (int i = 0; i < packages.length; i++) checked[i] = selected.contains(packages[i]);
        new android.app.AlertDialog.Builder(this).setTitle("Choose messages and read-only email")
            .setMultiChoiceItems(RidePreferences.MESSAGE_NAMES, checked, (dialog, which, enabled) -> checked[which] = enabled)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                java.util.Set<String> enabled = new java.util.HashSet<>();
                for (int i = 0; i < packages.length; i++) if (checked[i] && !packages[i].isEmpty()) enabled.add(packages[i]);
                RidePreferences.prefs(this).edit().putStringSet("message_apps", enabled).commit();
                GX12NotificationListener.reloadSelected(); messageApp = null; buildScreen();
                android.widget.Toast.makeText(this, "Saved. New notifications from selected apps will appear after access is enabled.", android.widget.Toast.LENGTH_LONG).show();
            }).show();
    }

    private void readMessageAloud() {
        if (!hasNotificationAccess(new ComponentName(this, GX12NotificationListener.class))) { openNotificationAccess(); return; }
        readMessageAloud(displayedMessage());
    }

    private void readMessageAloud(GX12NotificationListener.NotificationPreview preview) {
        if (preview == null) { android.widget.Toast.makeText(this, "No new message to read", android.widget.Toast.LENGTH_SHORT).show(); return; }
        if (speech == null) {
            speech = new android.speech.tts.TextToSpeech(this, result -> {
                speechReady = result == android.speech.tts.TextToSpeech.SUCCESS && speech.setLanguage(VoiceLanguage.locale(this)) >= 0;
                if (speechReady) readMessageAloud(preview);
                else android.widget.Toast.makeText(this, "Speech is unavailable on this phone", android.widget.Toast.LENGTH_SHORT).show();
            });
        } else if (speechReady) {
            String content = preview.appName + ". " + preview.title + ". " + preview.text;
            int limit = android.speech.tts.TextToSpeech.getMaxSpeechInputLength() - 1;
            int chunkIndex = 0;
            for (String chunk : SpeechChunks.split(content, limit)) {
                int result = speech.speak(chunk, chunkIndex == 0 ? android.speech.tts.TextToSpeech.QUEUE_FLUSH : android.speech.tts.TextToSpeech.QUEUE_ADD,
                    null, "message-preview-" + chunkIndex++);
                if (result == android.speech.tts.TextToSpeech.ERROR) { showRideMessage("Could not read this message aloud. Check Android speech settings."); break; }
            }
        }
    }

    private void addCockpitCard(LinearLayout parent, String heading, View content) {
        LinearLayout card = new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackgroundColor(RideStyle.PANEL);
        TextView label = text(heading, 11, RideTheme.accent(this), true); card.addView(label);
        LinearLayout.LayoutParams cp = params(); cp.topMargin = dp(5); card.addView(content, cp);
        LinearLayout.LayoutParams p = params(); p.topMargin = dp(10); parent.addView(card, p);
    }

    private enum MediaAction { PREVIOUS, TOGGLE, NEXT }

    private void refreshMediaSession() {
        if (trackStatus == null) return;
        ComponentName listener = new ComponentName(this, GX12NotificationListener.class);
        if (!hasNotificationAccess(listener)) {
            mediaController = null;
            showMusicEmpty("Connect music in Setup", "Allow music access to show playback details");
            updateMediaButtons(false, false, false);
            return;
        }
        try {
            MediaSessionManager manager = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> sessions = manager.getActiveSessions(listener);
            mediaController = null;
            for (MediaController session : sessions) {
                if (RidePreferences.selectedMusic(this).equals(session.getPackageName())) {
                    mediaController = session;
                    break;
                }
            }
            if (mediaController == null) {
                showMusicEmpty("Open " + RidePreferences.musicName(this), "Start a track to show its details");
                if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl("▶");
                playPauseButton.setContentDescription("Open " + RidePreferences.musicName(this));
                updateMediaButtons(false, false, false);
                return;
            }
            MediaMetadata metadata = mediaController.getMetadata();
            String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            PlaybackState state = mediaController.getPlaybackState();
            boolean playing = state != null && state.getState() == PlaybackState.STATE_PLAYING;
            String label = title == null || title.isBlank() ? "Active media player" : title;
            if (trackArtist == null && artist != null && !artist.isBlank()) label += "\n" + artist;
            if (trackArtist != null) trackArtist.setText(artist == null || artist.isBlank() ? (playing ? "Playing" : "Paused") : artist);
            if (musicSource != null) musicSource.setText(RidePreferences.musicName(this) + (playing ? " · Playing" : ""));
            if (playbackTimeline != null) {
                long duration = metadata == null ? 0 : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
                long position = state == null ? -1 : state.getPosition();
                if (playing && position >= 0 && state.getLastPositionUpdateTime() > 0)
                    position += (long) ((android.os.SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
                playbackTimeline.update(position, position < 0 ? 0 : duration);
            }
            trackStatus.setText(label + (cockpitVisible ? "" : (playing ? "\nPlaying" : "\nNot playing")));
            if (albumArt != null) {
                android.graphics.Bitmap image = metadata == null ? null : metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (image == null && metadata != null) image = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (image != null) albumArt.setImageBitmap(image);
                else albumArt.setImageDrawable(new MusicArtworkDrawable());
            }
            long actions = state == null ? 0 : state.getActions();
            updateMediaButtons(true, (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0,
                    (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0);
            if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl(playing ? "Ⅱ" : "▶");
            else playPauseButton.setText(playing ? "Pause" : "Play");
            playPauseButton.setContentDescription(playing ? "Pause music" : "Play music");
        } catch (SecurityException | IllegalStateException error) {
            mediaController = null;
            showMusicEmpty("Connect music in Setup", "Enable RideDeck under Notification access");
            updateMediaButtons(false, false, false);
        }
    }

    private void showMusicEmpty(String title, String hint) {
        trackStatus.setText(title);
        if (trackArtist != null) trackArtist.setText(hint);
        if (musicSource != null) musicSource.setText(RidePreferences.musicName(this));
        if (albumArt != null) albumArt.setImageDrawable(new MusicArtworkDrawable());
        if (playbackTimeline != null) playbackTimeline.update(0, 0);
        if (playPauseButton instanceof ControlIconButton) ((ControlIconButton) playPauseButton).setControl("▶");
        if (playPauseButton != null) playPauseButton.setContentDescription("Open " + RidePreferences.musicName(this));
    }

    private void updateMediaButtons(boolean active, boolean previous, boolean next) {
        if (previousButton == null) return;
        previousButton.setEnabled(active && previous);
        playPauseButton.setEnabled(true);
        nextButton.setEnabled(active && next);
    }

    private void sendMedia(MediaAction action) {
        BikeDiagnostics.record(this, "Music control requested action=" + action);
        refreshMediaSession();
        if (mediaController == null) { if (action == MediaAction.TOGGLE) openPreferredMusic(); return; }
        try {
            MediaController.TransportControls controls = mediaController.getTransportControls();
            if (action == MediaAction.PREVIOUS) controls.skipToPrevious();
            else if (action == MediaAction.NEXT) controls.skipToNext();
            else {
                PlaybackState state = mediaController.getPlaybackState();
                if (state != null && state.getState() == PlaybackState.STATE_PLAYING) controls.pause();
                else controls.play();
            }
            handler.removeCallbacks(trackRefresh); handler.postDelayed(trackRefresh, 500);
        } catch (SecurityException ignored) {
            trackStatus.setText("This media player did not accept that command.");
        }
    }

    private void openNotificationAccess() {
        ComponentName listener = new ComponentName(this, GX12NotificationListener.class);
        if (hasNotificationAccess(listener)) {
            android.service.notification.NotificationListenerService.requestRebind(listener);
            GX12NotificationListener.reloadSelected();
            openNotificationSettings(listener); return;
        }
        new android.app.AlertDialog.Builder(this)
        .setTitle("Music controls and selected messages")
                .setMessage("Android Notification access is a broad, sensitive permission. If enabled, this app reads playback details from your selected music player, new notifications from your selected messaging and email apps, and call notifications from calling apps so it can show their call controls. Notifications may include alerts beyond chats. It ignores unselected apps' notification text except call notifications, keeps the preview temporarily on this phone, and never uploads it. You can revoke access in Android Settings. On some phones, first open App info, tap ⋮, and choose Allow restricted settings.")
                .setNegativeButton("Not now", null)
                .setNeutralButton("App info", (dialog, which) -> {
                    Intent appInfo = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                    startActivity(appInfo);
                })
                .setPositiveButton("Notification access", (dialog, which) -> openNotificationSettings(listener))
                .show();
    }

    private void openNotificationSettings(ComponentName listener) {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            detail.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener.flattenToString());
            try { startActivity(detail); return; } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
        }
        try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
        catch (android.content.ActivityNotFoundException | SecurityException e) {
            new android.app.AlertDialog.Builder(this).setTitle("Open notification access manually")
                .setMessage("In Android Settings, search for Notification access and enable RideDeck. If access is restricted, open RideDeck App info and choose Allow restricted settings from its menu when available.")
                .setNegativeButton("Close", null).setPositiveButton("Open Settings", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
                    catch (android.content.ActivityNotFoundException ignored) { android.widget.Toast.makeText(this, "Open Android Settings manually", android.widget.Toast.LENGTH_LONG).show(); }
                }).show();
        }
    }

    private boolean hasNotificationAccess(ComponentName listener) {
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        for (String entry : enabled.split(":")) if (listener.equals(ComponentName.unflattenFromString(entry))) return true;
        return false;
    }

    private void refreshWhatsAppPreview() {
        refreshCallPanel();
        if (messagePreview == null) return;
        if (!hasNotificationAccess(new ComponentName(this, GX12NotificationListener.class))) {
            if (messageSource != null) messageSource.setText("Messages paused");
            if (messagePreview != null) messagePreview.setText("Allow message access in Setup");
            return;
        }
        GX12NotificationListener.NotificationPreview preview = displayedMessage();
        if (messageSource != null) messageSource.setText(preview == null
            ? (messageApp == null ? "LATEST MESSAGE" : RidePreferences.appName(this, messageApp).toUpperCase(java.util.Locale.ROOT))
            : preview.appName.toUpperCase(java.util.Locale.ROOT) + (preview.acknowledged ? " - SEEN" : ""));
        String label = preview == null ? "No message received yet." : preview.appName + " • " + preview.title + (preview.text.isEmpty() ? "" : "\n" + preview.text);
        if (messagePreview != null) messagePreview.setText(label);
    }

    private void withHeadsetMicrophone(Runnable listen) {
        if(voiceSetupPending) return;
        java.util.ArrayList<String> permissions = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) permissions.add(Manifest.permission.RECORD_AUDIO);
        if (!permissions.isEmpty()) {
            pendingHeadsetVoice = listen; requestPermissions(permissions.toArray(new String[0]), 84); return;
        }
        android.widget.Toast.makeText(this, "Preparing voice input.", android.widget.Toast.LENGTH_SHORT).show();
        voiceSetupPending=true;
        final long generation=DashRideService.generation();
        DashCompanion.pauseForVoice(this,()->voiceSetupPending && activityResumed && !isFinishing() && !isDestroyed(), result->handler.post(()->{
            voiceSetupPending=false;
            voiceDashResume=result.getBoolean("resumeAllowed",false);voiceDashGeneration=generation;
            if(!activityResumed || isFinishing() || isDestroyed()) return;
            if(!result.getBoolean("accepted",false)) { showRideMessage(result.getString("message","Voice preparation cancelled."));return; }
            if(result.getBoolean("paused",false)) {
                DashRideService.recordingStatus="Dash paused for voice input";
                android.widget.Toast.makeText(this,"Dash paused for voice. Your clip is saved.",android.widget.Toast.LENGTH_SHORT).show();
            }
            headsetMic.start(listen, message -> {
                finishActivity(82); finishActivity(83); voiceReplyTarget = null; resumeDashAfterVoice();showRideMessage(message);
            });
        }));
    }

    private void resumeDashAfterVoice() {
        if(!voiceDashResume || !activityResumed) return;
        voiceDashResume=false;
        if(VoiceResumePolicy.allow(true,activityResumed,DashRideService.active(),voiceDashGeneration,DashRideService.generation()))
            DashRecordingConnection.start(this,voiceDashGeneration,()->activityResumed && !isFinishing() && !isDestroyed());
    }

    private void startGoogleVoice() {
        withHeadsetMicrophone(() -> {
            Intent voice = new Intent(android.speech.RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE);
            voice.putExtra(android.speech.RecognizerIntent.EXTRA_SECURE, getSystemService(android.app.KeyguardManager.class).isKeyguardLocked());
            try { startActivityForResult(voice, 83); }
            catch (android.content.ActivityNotFoundException first) {
                try { startActivityForResult(new Intent("android.intent.action.VOICE_COMMAND"), 83); }
                catch (RuntimeException ignored) {
                    headsetMic.release(); resumeDashAfterVoice();showRideMessage("No hands-free assistant is configured. Set your digital assistant in Android Settings.");
                }
            }
            catch (RuntimeException error) {
                headsetMic.release();resumeDashAfterVoice();showRideMessage("Assistant could not open. Try again from RideDeck.");
            }
        });
    }

    private void showRideMessage(String message) {
        if (trackStatus != null) trackStatus.setText(message);
        else android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private void refreshDeviceStatus() {
        if (deviceStatus == null) return;
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            deviceStatus.setText("Allow nearby-device access to show the connected headset. Voice input can use the phone microphone."); return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            deviceStatus.setText("No Bluetooth headset connected. Voice input uses the phone microphone."); return;
        }
        try {
            if (!a2dpRequested) a2dpRequested = adapter.getProfileProxy(this, profileListener, BluetoothProfile.A2DP);
            if (!headsetRequested) headsetRequested = adapter.getProfileProxy(this, profileListener, BluetoothProfile.HEADSET);
            showBluetoothConnection();
        } catch (SecurityException error) {
            deviceStatus.setText("Nearby-device permission is needed for headset status. Voice input can use the phone microphone.");
        }
    }

    private void showBluetoothConnection() {
        if (deviceStatus == null) return;
        try {
            java.util.LinkedHashSet<BluetoothDevice> devices = new java.util.LinkedHashSet<>();
            if (headsetProfile != null) devices.addAll(headsetProfile.getConnectedDevices());
            if (a2dpProfile != null) devices.addAll(a2dpProfile.getConnectedDevices());
            if (devices.isEmpty()) {
                deviceStatus.setText("No Bluetooth headset connected. Voice input uses the phone microphone."); return;
            }
            StringBuilder status = new StringBuilder();
            for (BluetoothDevice device : devices) {
                if (status.length() > 0) status.append("\n\n");
                String name = device.getName();
                status.append("Connected: ").append(name == null ? "Bluetooth audio device" : name);
                status.append("\nMusic audio: ").append(a2dpProfile == null ? "checking" : connectionLabel(a2dpProfile.getConnectionState(device)));
                status.append("\nCall audio: ").append(headsetProfile == null ? "checking" : connectionLabel(headsetProfile.getConnectionState(device)));
            }
            deviceStatus.setText(status.toString());
        } catch (SecurityException error) {
            deviceStatus.setText("Nearby-device permission is needed for headset status. Voice input can use the phone microphone.");
        }
    }

    private String connectionLabel(int state) {
        if (state == BluetoothProfile.STATE_CONNECTED) return "connected";
        if (state == BluetoothProfile.STATE_CONNECTING) return "connecting";
        if (state == BluetoothProfile.STATE_DISCONNECTING) return "disconnecting";
        return "not connected";
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 74) MapPanelSettings.refreshPermission(this);
        if (requestCode == 84) {
            Runnable next = pendingHeadsetVoice; pendingHeadsetVoice = null;
            boolean granted = results.length > 0;
            for (int value : results) granted &= value == PackageManager.PERMISSION_GRANTED;
            if (granted && next != null) withHeadsetMicrophone(next);
            else { voiceReplyTarget = null; showRideMessage("Allow microphone access to use voice input."); }
        }
        if (requestCode == REQUEST_BLUETOOTH) refreshDeviceStatus();
    }

    private void checkForUpdate() {
        updateStatus.setText("Checking the latest public GitHub release…");
        updateDeadline = android.os.SystemClock.elapsedRealtime() + 120000L;
        worker.execute(() -> {
            try {
                JSONObject release = getJson("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
                String tag = release.getString("tag_name"); int localCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; int releaseCode = UpdatePolicy.versionCode(tag);
                if (releaseCode <= localCode) { showUpdateMessage("No newer stable version is available."); return; }
                JSONArray assets = release.getJSONArray("assets"); String apkUrl = null, sumsUrl = null;
                for (int i = 0; i < assets.length(); i++) { JSONObject asset = assets.getJSONObject(i); if (BuildConfig.UPDATE_ASSET.equals(asset.getString("name"))) apkUrl = asset.getString("browser_download_url"); if ("checksums.txt".equals(asset.getString("name"))) sumsUrl = asset.getString("browser_download_url"); }
                if (apkUrl == null || sumsUrl == null) throw new IllegalStateException("The latest release is missing its APK or checksum file.");
                String expectedHash = findHash(downloadText(sumsUrl), BuildConfig.UPDATE_ASSET);
                File updateDir = new File(getCacheDir(), "updates"); if (!updateDir.exists() && !updateDir.mkdirs()) throw new IllegalStateException("Could not prepare the update folder.");
                File partial = new File(updateDir, BuildConfig.UPDATE_ASSET + ".part"); File apk = new File(updateDir, BuildConfig.UPDATE_ASSET); partial.delete();
                try {
                    downloadFile(apkUrl, partial);
                    String actualHash = sha256(partial); if (!actualHash.equalsIgnoreCase(expectedHash)) throw new SecurityException("The downloaded APK failed its SHA-256 check.");
                    verifyUpdateArchive(partial, localCode, releaseCode);
                    java.nio.file.Files.move(partial.toPath(), apk.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } finally { partial.delete(); }

                downloadedApk = apk; showUpdateMessage("Version " + tag + " is ready. Android will ask you to approve installation.");
                runOnUiThread(() -> { if (canInstallPackages()) openInstaller(apk); else startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); });
            } catch (Exception error) { showUpdateMessage("Update check failed: " + safeMessage(error)); }
        });
    }

    private JSONObject getJson(String address) throws Exception { HttpURLConnection c = openConnection(address); try (InputStream in = c.getInputStream()) { return new JSONObject(readText(in)); } finally { c.disconnect(); } }
    private String downloadText(String address) throws Exception { HttpURLConnection c = openConnection(address); try (InputStream in = c.getInputStream()) { return readText(in); } finally { c.disconnect(); } }
    private HttpURLConnection openConnection(String address) throws Exception {
        for (int redirects=0; redirects<=5; redirects++) {
            checkUpdateTransfer(); URL url=ReleaseUrlPolicy.validate(address, REPOSITORY); HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setInstanceFollowRedirects(false); c.setRequestProperty("User-Agent", "RideDeck-Android");
            if ("api.github.com".equalsIgnoreCase(url.getHost())) c.setRequestProperty("Accept", "application/vnd.github+json");
            activeUpdateConnection=c; int code=c.getResponseCode();
            if (code==301||code==302||code==303||code==307||code==308) { String location=c.getHeaderField("Location"); c.disconnect(); activeUpdateConnection=null; if(location==null)throw new java.io.IOException("Update redirect did not include a destination."); address=new URL(url,location).toString(); continue; }
            if(code!=200){ c.disconnect(); activeUpdateConnection=null; throw new java.io.IOException("GitHub update returned HTTP "+code+"."); }
            return c;
        }
        throw new java.io.IOException("Too many update redirects.");
    }
    private void checkUpdateTransfer() throws java.io.IOException { if (Thread.currentThread().isInterrupted() || android.os.SystemClock.elapsedRealtime() > updateDeadline) throw new java.io.IOException("Update cancelled or timed out."); }
    private String readText(InputStream input) throws Exception { java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream(); byte[] b=new byte[4096]; int n; while((n=input.read(b))!=-1){checkUpdateTransfer();if(out.size()+n>UpdatePolicy.MAX_TEXT_BYTES)throw new java.io.IOException("Update response is too large.");out.write(b,0,n);}return out.toString("UTF-8"); }
    private String findHash(String checksums, String filename) { for (String line : checksums.split("\\r?\\n")) { String[] f = line.trim().split("\\s+"); if (f.length == 2 && f[1].replaceFirst("^\\*", "").equals(filename) && f[0].matches("[a-fA-F0-9]{64}")) return f[0]; } throw new IllegalStateException("No valid SHA-256 checksum was published for the APK."); }
    private void downloadFile(String address, File target) throws Exception { HttpURLConnection c=openConnection(address); try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(target)){byte[] b=new byte[8192];int n;long total=0;while((n=in.read(b))!=-1){checkUpdateTransfer();total+=n;if(total>UpdatePolicy.MAX_APK_BYTES)throw new java.io.IOException("Update APK is too large.");out.write(b,0,n);}}finally{c.disconnect();if(activeUpdateConnection==c)activeUpdateConnection=null;} }
    private String sha256(File file) throws Exception { MessageDigest d = MessageDigest.getInstance("SHA-256"); try (InputStream in = new java.io.FileInputStream(file)) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) != -1) d.update(b, 0, n); } StringBuilder s = new StringBuilder(); for (byte v : d.digest()) s.append(String.format(Locale.ROOT, "%02x", v & 0xff)); return s.toString(); }
    private boolean canInstallPackages() { return Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls(); }
    private Set<String> updateSigners(PackageInfo info) throws Exception {
        android.content.pm.Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28) {
            android.content.pm.SigningInfo signing=info.signingInfo;
            if(signing==null) return java.util.Collections.emptySet();
            signatures=signing.hasMultipleSigners()?signing.getApkContentsSigners():signing.getSigningCertificateHistory();
        } else signatures=info.signatures;
        Set<String> result=new HashSet<>();
        if(signatures!=null)for(android.content.pm.Signature signature:signatures)result.add(android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()),android.util.Base64.NO_WRAP));
        return result;
    }
    private void verifyUpdateArchive(File archive,int localVersion,int releaseVersion)throws Exception {
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo candidate=getPackageManager().getPackageArchiveInfo(archive.getPath(),flags),installed=getPackageManager().getPackageInfo(getPackageName(),flags);
        if(candidate==null||!UpdatePolicy.candidate(getPackageName(),candidate.packageName,localVersion,candidate.versionCode,releaseVersion,updateSigners(installed),updateSigners(candidate)))throw new SecurityException("Update package, version or signing identity does not match RideDeck Yamaha.");
    }
    private void openInstaller(File apk) { try { Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".apkprovider", apk); Intent i = new Intent(Intent.ACTION_VIEW); i.setDataAndType(uri, "application/vnd.android.package-archive"); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); if (downloadedApk != null && downloadedApk.equals(apk)) downloadedApk = null; startActivity(i); } catch (Exception e) { showUpdateMessage("Could not open Android’s installer: " + safeMessage(e)); } }
    private void showUpdateMessage(String message) { runOnUiThread(() -> { if (updateStatus != null) updateStatus.setText(message); }); }
    private String safeMessage(Exception error) { String m = error.getMessage(); return m == null || m.isBlank() ? error.getClass().getSimpleName() : m; }
    private String appVersion() { try { PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0); return info.versionName + " (" + info.versionCode + ")"; } catch (Exception ignored) { return "unknown"; } }
    private TextView text(String value, int size, int color, boolean bold) { TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); v.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL)); return v; }
    private Button button(String label) { Button b = new Button(this); b.setText(label); RideStyle.action(b, false); return b; }
    private LinearLayout.LayoutParams params() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); }
    private LinearLayout.LayoutParams buttonParams() { LinearLayout.LayoutParams p = params(); p.topMargin = dp(8); return p; }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

}
