package asia.byond.companion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.net.http.SslError;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * HoloMe Companion: a full-screen kiosk for /companion (Mariam, Rashid, Dr. Alan and Helen).
 * Built from Avatar Kiosk 1.4, with the camera allowed: the page's "How I feel" check-in and
 * "Take a photo" use the front camera. Being its own app means it can be switched on in DuerOS's
 * 智能跟随 → 更多支持智能跟随的应用 list, so the base follows faces whenever it is on screen.
 *
 * Hold the top-left corner for 3 seconds to open the menu (address, log, exit).
 *
 * Follow, as in Avatar Kiosk: the launcher only checks follow mode when a listed app comes to the
 * front, so the app watches the launcher's follow status and, when it says "ready but idle" while
 * the app is in front, flicks through the invisible helper app (kiosk-helper/) to make the
 * launcher check again. See "follow watch" below and FINDINGS.md.
 *
 * The camera: the launcher tracks faces with camera 1 and stops when anyone closes it. While the
 * page has the camera, the app never bounces (that would disturb the check-in); as soon as the
 * page lets go, it nudges the launcher to start following again.
 */
public class MainActivity extends Activity {
    static final String APP_NAME = "HoloMe Companion";
    static final String DEFAULT_URL = "https://omar.byond.asia/companion";
    static final String DEFAULT_LOG_HOST = "192.168.0.11:8000";
    static final String LOG_FILE = "companion-kiosk-log.txt";
    static final int REQ_PERMISSIONS = 1;
    static final int REQ_FILE = 2;
    static final long CAMERA_EVENT_GRACE_MS = 3000;     // camera blips while the page's camera opens
    static final long CAMERA_HOLD_MAX_MS = 180_000;     // forget a page camera that never reported closing
    static final long FOLLOW_AFTER_CAMERA_MS = 2500;    // then nudge follow back on
    static final int MAX_LOG_LINES = 500;
    static final long CORNER_HOLD_MS = 3000;
    static final long UNLOAD_AFTER_HIDDEN_MS = 60_000;
    static final long RETRY_MS = 10_000;

    // The launcher's follow state, in Settings.Global (decompiled SysSettingManager/SettingsUtil).
    static final String KEY_FOLLOW_SWITCH = "duerFollowedQuickStatusBarState"; // 1 = 智能跟随 on
    static final String KEY_FOLLOW_STATUS = "duerFollowedStatusBarState";      // STATUS_* below
    static final int STATUS_OFF = 0;       // 智能跟随 switched off
    static final int STATUS_BLOCKED = 1;   // base not ready, no light reading / too dark, or paused
    static final int STATUS_FOLLOWING = 2;
    static final int STATUS_IDLE = 3;      // ready, but no follow scene running
    static final String HELPER_PACKAGE = "com.avatarkiosk.helper";
    static final String HELPER_ACTIVITY = HELPER_PACKAGE + ".BounceActivity";
    static final long FOLLOW_SETTLE_MS = 3000;     // let the launcher finish starting on its own
    static final long FOLLOW_POLL_MS = 10_000;     // backup in case a change notification is missed
    static final long BOUNCE_MIN_GAP_MS = 60_000;
    static final int MAX_BOUNCES_WITHOUT_FOLLOW = 3;
    static final String CRASH_FILE = "last-crash.txt";
    static final String PREF_BOUNCE_STARTED = "bounceStartedAt";      // set just before a bounce
    static final String PREF_BOUNCE_OFF_VERSION = "bounceOffForVersion";
    static final String PREF_LAST_VERSION = "lastVersionCode";
    // Self-update from GitHub releases (Updater.java).
    static final long UPDATE_FIRST_CHECK_MS = 30_000;
    static final long UPDATE_EVERY_MS = 60_000;          // every minute (user, 30 Nov 2026)
    static final long UPDATE_IDLE_POLL_MS = 60_000;
    static final long UPDATE_QUIET_MS = 5 * 60_000;      // no touch this long counts as idle
    static final long UPDATE_DECLINED_MS = 2 * 3600_000; // after Cancel, ask again this much later
    static boolean crashLoggerInstalled;

    final Handler main = new Handler(Looper.getMainLooper());
    final ArrayDeque<String> log = new ArrayDeque<>();
    final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);

    SharedPreferences prefs;
    FrameLayout root;
    WebView web;
    boolean unloaded;
    boolean sendScheduled;
    PermissionRequest pendingRequest;
    String[] pendingResources;
    ValueCallback<Uri[]> fileCallback;

    // The page's use of the camera: from a granted video request (or the page saying so) until the
    // camera is free again, the page says so, or CAMERA_HOLD_MAX_MS passes.
    boolean pageCamera;
    long pageCameraSince;   // SystemClock.elapsedRealtime()

    boolean resumed;
    int lastFollowSwitch = Integer.MIN_VALUE;
    int lastFollowStatus = Integer.MIN_VALUE;
    boolean followReadRefused;
    long lastBounceAt = Long.MIN_VALUE / 2;   // SystemClock.elapsedRealtime()
    int bouncesWithoutFollow;
    boolean gaveUpLogged;
    boolean bounceInFlight;
    boolean bounceOff;
    ContentObserver followObserver;
    CameraManager.AvailabilityCallback cameraCallback;
    BroadcastReceiver watchReceiver;
    BluetoothAdapter btAdapter;
    BluetoothProfile a2dp;

    Updater updater;
    Updater.Ready updateReady;
    volatile int installSession = -1;   // the PackageInstaller session in progress, 0 starting, -1 none
    long updateDeclinedAt = Long.MIN_VALUE / 2;
    long lastTouchAt;          // SystemClock.elapsedRealtime()

    final Runnable retryLoad = () -> {
        if (web != null) {
            addLog("retrying");
            web.loadUrl(url());
        }
    };

    // Frees the avatar session (shared with Byond's other kiosks) once the app has been out of
    // sight for a minute, without reloading for short interruptions such as the voice assistant.
    final Runnable unload = () -> {
        if (web != null) {
            addLog("hidden for a minute: unloading the page");
            web.loadUrl("about:blank");
            unloaded = true;
        }
    };

    final Runnable openMenuFromCorner = this::showMenu;

    final Runnable checkFollow = this::checkFollow;

    final Runnable pageCameraTimeout = () -> {
        if (pageCamera) {
            addLog("camera: the page has held it for " + (CAMERA_HOLD_MAX_MS / 1000) + " s without closing; treating it as closed");
            pageCameraReleased();
        }
    };

    final Runnable followAfterCamera = this::followAfterCamera;

    final Runnable installWhenIdle = this::installWhenIdle;

    final Runnable checkForUpdate = new Runnable() {
        @Override
        public void run() {
            updater.check(false);
            main.postDelayed(this, UPDATE_EVERY_MS);
        }
    };

    final Runnable pollFollow = new Runnable() {
        @Override
        public void run() {
            onFollowChanged();
            main.postDelayed(this, FOLLOW_POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("kiosk", MODE_PRIVATE);
        installCrashLogger();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        addLog("start: " + describeVersions() + ", " + (SystemClock.elapsedRealtime() / 1000) + " s since the tablet started"
                + (getIntent() != null && getIntent().getAction() != null && !Intent.ACTION_MAIN.equals(getIntent().getAction())
                        ? ", opened by " + getIntent().getAction() : ""));
        reportPreviousCrash();
        checkLastBounce();
        createWebView();
        showVersionBadge();
        startFollowWatch();
        startUpdater();

        // Ask for both at the first start, so the first check-in doesn't stop at a prompt.
        List<String> ask = new ArrayList<>();
        if (!hasMic()) ask.add(Manifest.permission.RECORD_AUDIO);
        if (!hasCamera()) ask.add(Manifest.permission.CAMERA);
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), REQ_PERMISSIONS);
        web.loadUrl(url());
        handleInstallStatus(getIntent());
    }

    // ---------- web view ----------

    void createWebView() {
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) return false; // stay in the kiosk
                addLog("blocked link " + request.getUrl());
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String u, Bitmap favicon) {
                if (!"about:blank".equals(u)) addLog("loading " + u);
                if (pageCamera) pageCameraReleased(); // a new page has no camera open
            }

            @Override
            public void onPageFinished(WebView view, String u) {
                if ("about:blank".equals(u)) return;
                addLog("loaded " + u);
                scheduleSend();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                addLog("load error " + error.getErrorCode() + " " + error.getDescription() + " " + request.getUrl());
                if (request.isForMainFrame()) {
                    main.removeCallbacks(retryLoad);
                    main.postDelayed(retryLoad, RETRY_MS);
                }
                scheduleSend();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                addLog("http " + response.getStatusCode() + " " + request.getUrl());
                scheduleSend();
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                addLog("certificate error " + error.getPrimaryError() + " " + error.getUrl());
                handler.cancel();
                scheduleSend();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                addLog("web engine stopped (crashed=" + detail.didCrash() + "), restarting it");
                root.removeView(web);
                web.destroy();
                createWebView();
                web.loadUrl(url());
                scheduleSend();
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                main.post(() -> handlePagePermission(request));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingRequest == request) pendingRequest = null;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                ConsoleMessage.MessageLevel level = m.messageLevel();
                // Errors and warnings only: ordinary page logs can include what visitors said.
                if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                    addLog("page " + level.name().toLowerCase(Locale.US) + ": " + m.message()
                            + " (" + m.sourceId() + ":" + m.lineNumber() + ")");
                    scheduleSend();
                }
                return true;
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                // Hides the grey "play" placeholder Android draws before the avatar video starts.
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }

            // "Take a photo" falls back to picking a picture when the camera can't be opened.
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(Intent.createChooser(params.createIntent(), "Choose a photo"), REQ_FILE);
                    addLog("photo picker opened");
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    addLog("photo picker unavailable: " + e);
                    scheduleSend();
                    return false;
                }
            }
        });

        // Lets the page say when it opens and closes the camera (window.HoloMeKiosk.camera(true|false)).
        // The page also works without it: the app then follows the camera grant and the camera's
        // free/busy events.
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void camera(final boolean open) {
                main.post(() -> {
                    // Only the configured site's pages can say so.
                    if (web == null || web.getUrl() == null || !isSameSite(Uri.parse(web.getUrl()), Uri.parse(url()))) return;
                    if (open) pageCameraOpened("the page"); else if (pageCamera) pageCameraReleased();
                });
            }

            @JavascriptInterface
            public String followStatus() {
                return describeFollowNow();
            }
        }, "HoloMeKiosk");

        root.addView(web, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * Gives the microphone and the camera, and nothing else, to pages on the same site as the
     * configured address: for omar.byond.asia that is byond.asia and all its subdomains.
     */
    void handlePagePermission(PermissionRequest request) {
        Uri origin = request.getOrigin();
        boolean sameSite = isSameSite(origin, Uri.parse(url()));

        List<String> grant = new ArrayList<>();
        List<String> needed = new ArrayList<>();
        for (String r : request.getResources()) {
            if (sameSite && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                grant.add(r);
                if (!hasMic()) needed.add(Manifest.permission.RECORD_AUDIO);
            } else if (sameSite && PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                grant.add(r);
                if (!hasCamera()) needed.add(Manifest.permission.CAMERA);
            } else {
                addLog("refused page request " + r + " from " + origin);
            }
        }
        if (grant.isEmpty()) {
            request.deny();
            scheduleSend();
            return;
        }
        String[] resources = grant.toArray(new String[0]);
        if (needed.isEmpty()) {
            grantToPage(request, resources);
        } else {
            if (pendingRequest != null) pendingRequest.deny();
            pendingRequest = request;
            pendingResources = resources;
            requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
        }
    }

    void grantToPage(PermissionRequest request, String[] resources) {
        request.grant(resources);
        boolean video = false;
        for (String r : resources) video |= PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r);
        addLog((video ? "camera" : "microphone") + " given to the page");
        if (video) pageCameraOpened("a camera grant");
        scheduleSend();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_PERMISSIONS) return;
        addLog("permissions: microphone " + (hasMic() ? "allowed" : "not allowed") + ", camera " + (hasCamera() ? "allowed" : "not allowed"));
        if (pendingRequest != null) {
            List<String> allowed = new ArrayList<>();
            for (String r : pendingResources) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) ? hasMic() : hasCamera()) allowed.add(r);
            }
            if (allowed.isEmpty()) pendingRequest.deny();
            else grantToPage(pendingRequest, allowed.toArray(new String[0]));
            pendingRequest = null;
            pendingResources = null;
        }
        scheduleSend();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || fileCallback == null) return;
        fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
        fileCallback = null;
        addLog("photo picker " + (resultCode == RESULT_OK ? "returned a picture" : "closed"));
    }

    boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    boolean hasCamera() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------- the page's camera and follow ----------

    void pageCameraOpened(String how) {
        boolean wasOpen = pageCamera;
        pageCamera = true;
        pageCameraSince = SystemClock.elapsedRealtime();
        main.removeCallbacks(followAfterCamera);
        main.removeCallbacks(checkFollow);
        main.removeCallbacks(pageCameraTimeout);
        main.postDelayed(pageCameraTimeout, CAMERA_HOLD_MAX_MS);
        if (!wasOpen) addLog("camera: the page is using it (" + how + "); follow bounces paused. Follow now: " + describeFollowNow());
    }

    void pageCameraReleased() {
        pageCamera = false;
        main.removeCallbacks(pageCameraTimeout);
        addLog("camera: the page let go; follow now: " + describeFollowNow());
        // The launcher stops tracking when camera 1 closes, and a stopped follow doesn't always
        // restart by itself. Give it a moment, then nudge it once.
        bouncesWithoutFollow = 0;
        gaveUpLogged = false;
        main.removeCallbacks(followAfterCamera);
        main.postDelayed(followAfterCamera, FOLLOW_AFTER_CAMERA_MS);
        scheduleSend();
    }

    /** After the page's camera use: one bounce if follow is on but not running, whatever the status. */
    void followAfterCamera() {
        if (!resumed || pageCamera) return;
        int sw = readGlobal(KEY_FOLLOW_SWITCH);
        int st = readGlobal(KEY_FOLLOW_STATUS);
        addLog("follow after the camera: " + describeFollow(sw, st));
        if (sw != 1 || st == STATUS_FOLLOWING || bounceOff) return;
        bounce();
    }

    /**
     * True when origin is https (or the configured scheme) and its host is the configured
     * host's site or a subdomain of it. "Site" here is the last two labels of the host name
     * (byond.asia), which is right for this deployment but too broad for two-part endings such
     * as .co.uk; an IP address only matches itself.
     */
    static boolean isSameSite(Uri origin, Uri wanted) {
        if (origin == null || wanted == null) return false;
        String host = origin.getHost();
        String site = siteOf(wanted.getHost());
        if (host == null || site == null) return false;
        host = host.toLowerCase(Locale.US);
        String scheme = origin.getScheme();
        boolean schemeOk = "https".equalsIgnoreCase(scheme) || (scheme != null && scheme.equalsIgnoreCase(wanted.getScheme()));
        return schemeOk && (host.equals(site) || host.endsWith("." + site));
    }

    static String siteOf(String host) {
        if (host == null || host.isEmpty()) return null;
        host = host.toLowerCase(Locale.US);
        if (host.matches("[0-9.]+") || host.contains(":")) return host;
        String[] labels = host.split("\\.");
        if (labels.length <= 2) return host;
        return labels[labels.length - 2] + "." + labels[labels.length - 1];
    }

    // ---------- lifecycle ----------

    @Override
    protected void onStart() {
        super.onStart();
        main.removeCallbacks(unload);
        if (unloaded && web != null) {
            unloaded = false;
            web.loadUrl(url());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        resumed = true;
        if (bounceInFlight) {
            bounceInFlight = false;
            prefs.edit().remove(PREF_BOUNCE_STARTED).apply();
            addLog("follow: back from the helper");
        }
        main.removeCallbacks(pollFollow);
        main.post(pollFollow);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(pollFollow);
        main.removeCallbacks(checkFollow);
    }

    @Override
    protected void onStop() {
        super.onStop();
        main.removeCallbacks(unload);
        main.postDelayed(unload, UNLOAD_AFTER_HIDDEN_MS);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        stopFollowWatch();
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    public void onBackPressed() {
        // A kiosk: Back only goes back inside the page. Leave with Home, or Exit in the menu.
        if (web != null && web.canGoBack()) web.goBack();
    }

    @SuppressWarnings("deprecation")
    void hideSystemBars() {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    // ---------- follow watch ----------
    // Passive only: reads the launcher's published follow state, the base's Bluetooth link,
    // the dock's power and whether a camera is busy. The app itself never opens a camera (the page
    // uses it, and says so); the launcher stops face tracking whenever someone closes camera 1.

    void startFollowWatch() {
        followObserver = new ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                onFollowChanged();
            }
        };
        try {
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(KEY_FOLLOW_SWITCH), false, followObserver);
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(KEY_FOLLOW_STATUS), false, followObserver);
        } catch (Exception e) {
            addLog("follow: can't watch the launcher's follow state: " + e);
        }
        onFollowChanged();

        try {
            CameraManager cameras = getSystemService(CameraManager.class);
            cameraCallback = new CameraManager.AvailabilityCallback() {
                @Override
                public void onCameraAvailable(String id) {
                    addLog("camera " + id + " free");
                    // The page's camera closed (ignoring the blips while it was opening).
                    if (pageCamera && SystemClock.elapsedRealtime() - pageCameraSince > CAMERA_EVENT_GRACE_MS) pageCameraReleased();
                    scheduleSend();
                }

                @Override
                public void onCameraUnavailable(String id) {
                    addLog("camera " + id + " in use (the launcher's face tracking or light check)");
                    scheduleSend();
                }
            };
            cameras.registerAvailabilityCallback(cameraCallback, main);
        } catch (Exception e) {
            addLog("camera watch failed: " + e);
        }

        watchReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                    addLog("base: " + deviceName(d) + " " + describeBtState(state));
                } else {
                    boolean on = Intent.ACTION_POWER_CONNECTED.equals(action);
                    addLog("power: " + (on ? "connected, " : "disconnected, ") + describePower());
                }
                scheduleSend();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        registerReceiver(watchReceiver, f);
        addLog("power: " + describePower());

        try {
            BluetoothManager bm = getSystemService(BluetoothManager.class);
            btAdapter = bm == null ? null : bm.getAdapter();
            if (btAdapter == null) {
                addLog("base: this tablet reports no Bluetooth");
            } else if (!btAdapter.isEnabled()) {
                addLog("base: Bluetooth is off");
            } else {
                btAdapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                    @Override
                    public void onServiceConnected(int profile, BluetoothProfile proxy) {
                        a2dp = proxy;
                        List<BluetoothDevice> connected = proxy.getConnectedDevices();
                        StringBuilder names = new StringBuilder();
                        for (BluetoothDevice d : connected) names.append(names.length() == 0 ? "" : ", ").append(deviceName(d));
                        addLog("base: Bluetooth speakers connected now: " + (connected.isEmpty() ? "none" : names));
                        scheduleSend();
                    }

                    @Override
                    public void onServiceDisconnected(int profile) {
                        a2dp = null;
                    }
                }, BluetoothProfile.A2DP);
            }
        } catch (Exception e) {
            addLog("base: Bluetooth check failed: " + e);
        }
    }

    void stopFollowWatch() {
        if (followObserver != null) getContentResolver().unregisterContentObserver(followObserver);
        if (cameraCallback != null) {
            try {
                getSystemService(CameraManager.class).unregisterAvailabilityCallback(cameraCallback);
            } catch (Exception ignored) {
            }
        }
        if (watchReceiver != null) unregisterReceiver(watchReceiver);
        if (btAdapter != null && a2dp != null) btAdapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
        followObserver = null;
        cameraCallback = null;
        watchReceiver = null;
        a2dp = null;
    }

    /** Logs every change of the launcher's follow state and, while in front, rechecks it soon. */
    void onFollowChanged() {
        int sw = readGlobal(KEY_FOLLOW_SWITCH);
        int st = readGlobal(KEY_FOLLOW_STATUS);
        if (sw != lastFollowSwitch || st != lastFollowStatus) {
            if (st != lastFollowStatus && st != STATUS_IDLE) {
                // Following, or a new reason to wait: any earlier failed bounces no longer count.
                bouncesWithoutFollow = 0;
                gaveUpLogged = false;
            }
            lastFollowSwitch = sw;
            lastFollowStatus = st;
            addLog("follow: " + describeFollow(sw, st) + (resumed ? "" : " (kiosk not in front)"));
            scheduleSend();
        }
        main.removeCallbacks(checkFollow);
        if (resumed) main.postDelayed(checkFollow, FOLLOW_SETTLE_MS);
    }

    /**
     * The launcher says it is ready but not following, while the kiosk (on the follow list) is
     * in front: it missed the kiosk coming to the front, so make it look again.
     */
    void checkFollow() {
        // Never while the page has the camera: a bounce would disturb the check-in or the photo.
        if (!resumed || pageCamera) return;
        int sw = readGlobal(KEY_FOLLOW_SWITCH);
        int st = readGlobal(KEY_FOLLOW_STATUS);
        // Off, blocked (a bounce would fail the same check), following, or unreadable: nothing to do.
        if (sw != 1 || st != STATUS_IDLE || bounceOff) return;
        if (bouncesWithoutFollow >= MAX_BOUNCES_WITHOUT_FOLLOW) {
            if (!gaveUpLogged) {
                addLog("follow: still idle after " + bouncesWithoutFollow + " bounces, waiting for the launcher's state to change");
                gaveUpLogged = true;
                scheduleSend();
            }
            return;
        }
        long wait = lastBounceAt + BOUNCE_MIN_GAP_MS - SystemClock.elapsedRealtime();
        if (wait > 0) {
            main.removeCallbacks(checkFollow);
            main.postDelayed(checkFollow, wait);
            return;
        }
        bounce();
    }

    void bounce() {
        lastBounceAt = SystemClock.elapsedRealtime();
        bouncesWithoutFollow++;
        // Written synchronously so the next start knows if this bounce closed the kiosk.
        prefs.edit().putLong(PREF_BOUNCE_STARTED, System.currentTimeMillis()).commit();
        bounceInFlight = true;
        try {
            startActivity(new Intent()
                    .setClassName(HELPER_PACKAGE, HELPER_ACTIVITY)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            overridePendingTransition(0, 0);
            addLog("follow: launcher is ready but idle with the kiosk in front: bounce " + bouncesWithoutFollow
                    + " through the helper to restart follow");
        } catch (ActivityNotFoundException e) {
            bounceInFlight = false;
            prefs.edit().remove(PREF_BOUNCE_STARTED).apply();
            addLog("follow: launcher is idle but the helper app (Avatar Kiosk Helper) isn't installed, so follow can't be restarted");
        } catch (Exception e) {
            bounceInFlight = false;
            prefs.edit().remove(PREF_BOUNCE_STARTED).apply();
            addLog("follow: bounce failed: " + e);
        }
        scheduleSend();
    }

    /**
     * A bounce that never came back means the kiosk closed during it (1.1 did, see FINDINGS.md).
     * Then bouncing stays off for this kiosk version so the kiosk at least stays open.
     */
    void checkLastBounce() {
        int version = versionCode();
        long started = prefs.getLong(PREF_BOUNCE_STARTED, 0);
        if (started != 0) {
            prefs.edit().remove(PREF_BOUNCE_STARTED).putInt(PREF_BOUNCE_OFF_VERSION, version).commit();
            addLog("follow: the kiosk closed during its last bounce (" + clock.format(new Date(started))
                    + "), so bouncing is off until the next kiosk update");
        } else if (prefs.getInt(PREF_BOUNCE_OFF_VERSION, -1) == version) {
            addLog("follow: bouncing is off (a bounce closed this kiosk version before)");
        }
        bounceOff = prefs.getInt(PREF_BOUNCE_OFF_VERSION, -1) == version;
    }

    int versionCode() {
        try {
            return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return -1;
        }
    }

    // ---------- self-update (see Updater.java) ----------

    void startUpdater() {
        int now = versionCode();
        int before = prefs.getInt(PREF_LAST_VERSION, now);
        if (before != now) addLog("update: now running " + versionName() + " (" + now + "), was " + before);
        prefs.edit().putInt(PREF_LAST_VERSION, now).apply();

        updater = new Updater(this, new Updater.Listener() {
            @Override
            public void log(String line) {
                main.post(() -> {
                    addLog(line);
                    scheduleSend();
                });
            }

            @Override
            public void onReady(Updater.Ready ready) {
                main.post(() -> {
                    boolean fresh = updateReady == null || updateReady.versionCode != ready.versionCode;
                    updateReady = ready;
                    if (SystemClock.elapsedRealtime() - updateDeclinedAt < UPDATE_DECLINED_MS) {
                        if (fresh) addLog("update: " + ready.versionName + " is ready; Cancel was tapped recently, so waiting (menu → Install update)");
                        return;
                    }
                    installWhenIdle();
                });
            }

            @Override
            public void onNothingNew(String message) {
                main.post(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
            }
        });
        main.postDelayed(checkForUpdate, UPDATE_FIRST_CHECK_MS);
    }

    /** Installs only while nobody is using the page: its attract screen, or no touch for 5 minutes. */
    void installWhenIdle() {
        main.removeCallbacks(installWhenIdle);
        if (updateReady == null || installSession != -1) return;
        if (!resumed || web == null) {
            main.postDelayed(installWhenIdle, UPDATE_IDLE_POLL_MS);
            return;
        }
        web.evaluateJavascript("document.body ? (document.body.dataset.view || '') : ''", value -> {
            String view = value == null ? "" : value.replace("\"", "");
            boolean quiet = SystemClock.elapsedRealtime() - lastTouchAt > UPDATE_QUIET_MS;
            boolean idle = "attract".equals(view) || (quiet && !"talk".equals(view));
            if (idle && resumed && updateReady != null && installSession == -1) startInstall(updateReady);
            else main.postDelayed(installWhenIdle, UPDATE_IDLE_POLL_MS);
        });
    }

    void startInstall(final Updater.Ready ready) {
        if (installSession != -1) return;
        installSession = 0; // starting
        addLog("update: installing " + ready.versionName + " (" + ready.versionCode + ")"
                + (getPackageManager().canRequestPackageInstalls() ? "" : "; Android will first ask to allow installs from this app"));
        sendLog(false); // the update restarts the app, and the log lives in memory
        new Thread(() -> {
            try {
                updater.install(ready, id -> installSession = id);
            } catch (Exception e) {
                main.post(() -> {
                    installSession = -1;
                    addLog("update: couldn't start the install: " + e);
                    scheduleSend();
                });
            }
        }).start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleInstallStatus(intent);
    }

    /** Android's answers to the install started by startInstall (the PendingIntent in Updater). */
    void handleInstallStatus(Intent intent) {
        if (intent == null || !Updater.ACTION_INSTALL_STATUS.equals(intent.getAction())) return;
        setIntent(new Intent(this, MainActivity.class));
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        int session = intent.getIntExtra(Updater.EXTRA_OUR_SESSION, -2);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Only for our own session, and only into the system's installer screen.
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null || installSession <= 0 || session != installSession
                    || !(isSystemActivity(confirm) || "android.content.pm.action.CONFIRM_INSTALL".equals(confirm.getAction()))) {
                addLog("update: ignored an install prompt that wasn't ours");
                return;
            }
            confirm.setFlags(confirm.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
            addLog("update: Android is asking to confirm (更新 / Update)");
            try {
                startActivity(confirm);
            } catch (Exception e) {
                installSession = -1;
                addLog("update: couldn't show Android's update prompt: " + e);
            }
            scheduleSend();
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            addLog("update: installed");
        } else {
            if (status == PackageInstaller.STATUS_FAILURE_ABORTED) updateDeclinedAt = SystemClock.elapsedRealtime();
            addLog("update: not installed (status " + status + (message == null ? "" : ": " + message) + ")");
        }
        installSession = -1;
        scheduleSend();
    }

    boolean isSystemActivity(Intent intent) {
        ResolveInfo info = getPackageManager().resolveActivity(intent, 0);
        return info != null && info.activityInfo != null
                && (info.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    // ---------- crash report: written on a crash, logged and sent on the next start ----------

    void installCrashLogger() {
        if (crashLoggerInstalled) return;
        crashLoggerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        final File file = new File(getFilesDir(), CRASH_FILE);
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try (PrintWriter w = new PrintWriter(new FileWriter(file))) {
                w.println(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " in thread " + thread.getName());
                e.printStackTrace(w);
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, e);
        });
    }

    void reportPreviousCrash() {
        File file = new File(getFilesDir(), CRASH_FILE);
        if (!file.exists()) return;
        addLog("previous run crashed:");
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null && n++ < 30) addLog("  " + line.trim());
        } catch (Exception e) {
            addLog("crash report unreadable: " + e);
        }
        file.delete();
        scheduleSend();
    }

    /** -1 when the key is unset, -2 when Android won't let us read it. */
    int readGlobal(String key) {
        try {
            return Settings.Global.getInt(getContentResolver(), key, -1);
        } catch (SecurityException e) {
            if (!followReadRefused) {
                followReadRefused = true;
                addLog("follow: Android refused to read " + key + ": " + e.getMessage());
            }
            return -2;
        }
    }

    static String describeFollow(int sw, int st) {
        String s = sw == 1 ? "switch on" : sw == 0 ? "switch OFF" : "switch " + sw;
        switch (st) {
            case STATUS_OFF: return s + ", status off";
            case STATUS_BLOCKED: return s + ", status BLOCKED (base not ready, no light reading or too dark, or paused)";
            case STATUS_FOLLOWING: return s + ", status FOLLOWING";
            case STATUS_IDLE: return s + ", status idle (ready, not following)";
            default: return s + ", status " + st;
        }
    }

    String describeFollowNow() {
        return describeFollow(readGlobal(KEY_FOLLOW_SWITCH), readGlobal(KEY_FOLLOW_STATUS));
    }

    String deviceName(BluetoothDevice d) {
        if (d == null) return "?";
        try {
            String name = d.getName();
            return (name == null ? "" : name + " ") + d.getAddress();
        } catch (SecurityException e) {
            return d.getAddress();
        }
    }

    static String describeBtState(int state) {
        switch (state) {
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            case BluetoothProfile.STATE_DISCONNECTED: return "disconnected";
            default: return "state " + state;
        }
    }

    /** The dock charges the tablet wirelessly; the launcher only follows while it's docked. */
    String describePower() {
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int plugged = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
        switch (plugged) {
            case 0: return "on battery (not docked?)";
            case BatteryManager.BATTERY_PLUGGED_AC: return "charging from mains";
            case BatteryManager.BATTERY_PLUGGED_USB: return "charging from USB";
            case BatteryManager.BATTERY_PLUGGED_WIRELESS: return "charging wirelessly (docked)";
            default: return "plugged " + plugged;
        }
    }

    // ---------- hidden menu: hold the top-left corner ----------

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        float corner = 90 * getResources().getDisplayMetrics().density;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchAt = SystemClock.elapsedRealtime();
                main.removeCallbacks(openMenuFromCorner);
                if (ev.getX() < corner && ev.getY() < corner) main.postDelayed(openMenuFromCorner, CORNER_HOLD_MS);
                break;
            case MotionEvent.ACTION_MOVE:
                if (ev.getX() > corner * 1.5f || ev.getY() > corner * 1.5f) main.removeCallbacks(openMenuFromCorner);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(openMenuFromCorner);
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(ev); // the page still gets every touch
    }

    void showMenu() {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        TextView info = new TextView(this);
        info.setText(describeVersions() + "\nMicrophone: " + (hasMic() ? "allowed" : "not allowed") + ", camera: " + (hasCamera() ? "allowed" : "not allowed") + (pageCamera ? " (the page is using it)" : "")
                + "\nFollow (智能跟随): " + describeFollowNow());
        box.addView(info);

        box.addView(label("Companion page address"));
        final EditText urlField = field(url(), InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(urlField);

        box.addView(label("Send the log to this Mac (address:port, empty = off)"));
        final EditText hostField = field(logHost(), InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(hostField);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(APP_NAME)
                .setView(scroll)
                .setPositiveButton("Save and reload", (d, w) -> {
                    String u = urlField.getText().toString().trim();
                    if (!u.isEmpty() && !u.contains("://")) u = "https://" + u;
                    prefs.edit()
                            .putString("url", u.isEmpty() ? DEFAULT_URL : u)
                            .putString("logHost", hostField.getText().toString().trim())
                            .apply();
                    addLog("settings saved");
                    web.loadUrl(url());
                })
                .setNeutralButton("Show log", (d, w) -> showLog())
                .setNegativeButton("Cancel", null)
                .create();

        Button send = new Button(this);
        send.setText("Send log to Mac now");
        send.setOnClickListener(v -> sendLog(true));
        box.addView(send);

        Button update = new Button(this);
        update.setText(updateReady != null ? "Install update " + updateReady.versionName + " now" : "Check for updates");
        update.setOnClickListener(v -> {
            dialog.dismiss();
            if (updateReady != null) startInstall(updateReady);
            else {
                Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show();
                updater.check(true);
            }
        });
        box.addView(update);

        Button exit = new Button(this);
        exit.setText("Exit app");
        exit.setOnClickListener(v -> {
            dialog.dismiss();
            finishAndRemoveTask();
        });
        box.addView(exit);

        dialog.show();
    }

    void showLog() {
        TextView t = new TextView(this);
        t.setTextIsSelectable(true);
        t.setTextSize(12);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        t.setPadding(pad, pad, pad, pad);
        t.setText(logText());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(t);
        new AlertDialog.Builder(this)
                .setTitle("Log")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setPadding(0, (int) (12 * getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    EditText field(String value, int variation) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        e.setText(value);
        return e;
    }

    // ---------- settings ----------

    String url() {
        return prefs.getString("url", DEFAULT_URL);
    }

    String logHost() {
        return prefs.getString("logHost", DEFAULT_LOG_HOST);
    }

    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    /** Shows "HoloMe Companion 1.0" in the bottom corner for a few seconds after start. */
    void showVersionBadge() {
        final TextView badge = new TextView(this);
        badge.setText(APP_NAME + " " + versionName());
        badge.setTextColor(0xDDFFFFFF);
        badge.setTextSize(14);
        badge.setBackgroundColor(0x88000000);
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        badge.setPadding(pad, pad / 2, pad, pad / 2);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(pad, pad, pad, pad);
        root.addView(badge, lp);
        main.postDelayed(() -> root.removeView(badge), 6000);
    }

    String describeVersions() {
        String app = versionName();
        PackageInfo wv = WebView.getCurrentWebViewPackage();
        String engine = wv == null ? "unknown" : wv.packageName + " " + wv.versionName;
        return APP_NAME + " " + app + ", web engine " + engine + ", Android " + Build.VERSION.RELEASE;
    }

    // ---------- log ----------

    void addLog(String line) {
        if (line.length() > 600) line = line.substring(0, 600) + "…";
        log.addLast(clock.format(new Date()) + " " + line);
        while (log.size() > MAX_LOG_LINES) log.removeFirst();
    }

    String logText() {
        StringBuilder b = new StringBuilder();
        for (String l : log) b.append(l).append('\n');
        return b.toString();
    }

    /** Sends the log a few seconds after something happens, so a burst goes as one upload. */
    void scheduleSend() {
        if (sendScheduled || logHost().isEmpty()) return;
        sendScheduled = true;
        main.postDelayed(() -> {
            sendScheduled = false;
            sendLog(false);
        }, 3000);
    }

    void sendLog(final boolean tellUser) {
        final String host = logHost();
        if (host.isEmpty()) {
            if (tellUser) Toast.makeText(this, "No Mac address set", Toast.LENGTH_LONG).show();
            return;
        }
        final byte[] body = logText().getBytes(StandardCharsets.UTF_8);
        new Thread(() -> {
            String result;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL("http://" + host + "/upload/" + LOG_FILE).openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(5000);
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body);
                }
                result = c.getResponseCode() == 200 ? "Log sent" : "Mac answered " + c.getResponseCode();
            } catch (Exception e) {
                result = "Couldn't reach the Mac: " + e.getMessage();
            } finally {
                if (c != null) c.disconnect();
            }
            if (tellUser) {
                final String r = result;
                main.post(() -> Toast.makeText(MainActivity.this, r, Toast.LENGTH_LONG).show());
            }
        }).start();
    }
}
