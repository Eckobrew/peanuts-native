package com.plza.recomp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public final class GameActivity extends Activity implements SurfaceHolder.Callback, InputManager.InputDeviceListener {
    private static final String TAG = "plza";
    private static volatile GameActivity active;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private TouchOverlayView touchOverlay;
    private InGameMenuView menuView;
    private ShaderPrepOverlay prepOverlay;
    private View loadingOverlay;
    private TextView fpsPill;
    private TextView pausedBanner;

    private InputManager inputManager;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private AudioDeviceCallback routeCallback;
    private boolean routeReady;
    private final Set<Integer> externalPads = new HashSet<>();
    private final Map<Integer, SensorManager> padSensors = new HashMap<>();
    private final Map<Integer, SensorEventListener> padListeners = new HashMap<>();
    private final float[] fpsBuf = new float[6];
    private final float[] lastAcc = new float[3];

    private boolean hostStarted;
    private boolean firstFrameSeen;
    private boolean isPaused;
    private boolean selectDown, startDown;
    private long comboDownAt;
    private float edgeDownX = -1;
    private boolean edgeFromLeft;

    private final Runnable prewarmPoll = this::pollPrewarm;
    private final Runnable fpsPoll = this::pollFps;
    private final Runnable comboFire = () -> {
        if (selectDown && startDown && menuView != null && !menuView.isOpen()) {
            menuView.open();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        active = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        try {
            NativeHost.load();
        } catch (UnsatisfiedLinkError e) {
            Toast.makeText(this, "Native engine load failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
            openSettingsAndExit();
            return;
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        SurfaceView surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));

        touchOverlay = new TouchOverlayView(this);
        touchOverlay.setOnMenuPressed(() -> { if (!menuView.isOpen()) menuView.open(); });
        touchOverlay.setOnEditClosed(() -> { if (isPaused) setPaused(false); });
        root.addView(touchOverlay, new FrameLayout.LayoutParams(-1, -1));

        loadingOverlay = buildLoadingView();
        root.addView(loadingOverlay, new FrameLayout.LayoutParams(-1, -1));

        fpsPill = LumioseUi.text(this, "", 12f, LumioseUi.EMERALD, true);
        fpsPill.setBackground(LumioseUi.box(0xB3071018, LumioseUi.dp(this, 8), LumioseUi.STROKE, LumioseUi.dp(this, 1)));
        int fp = LumioseUi.dp(this, 6);
        fpsPill.setPadding(fp * 2, fp, fp * 2, fp);
        fpsPill.setVisibility(PlzaPrefs.showFps(this) ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        flp.topMargin = LumioseUi.dp(this, 10);
        flp.rightMargin = LumioseUi.dp(this, 12);
        root.addView(fpsPill, flp);

        pausedBanner = LumioseUi.text(this, "Paused\nTap to continue", 20f, LumioseUi.TEXT, true);
        pausedBanner.setGravity(Gravity.CENTER);
        pausedBanner.setBackgroundColor(0x99071018);
        pausedBanner.setVisibility(View.GONE);
        pausedBanner.setOnClickListener(v -> setPaused(false));
        root.addView(pausedBanner, new FrameLayout.LayoutParams(-1, -1));

        menuView = new InGameMenuView(this, new InGameMenuView.Callbacks() {
            @Override public boolean isPaused() { return isPaused; }
            @Override public void onResume() { if (isPaused) setPaused(false); }
            @Override public void onTogglePause() { setPaused(!isPaused); }
            @Override public void onFpsChanged(int fps) { NativeHost.fpsLimitSet(fps); }
            @Override public void onFgChanged(boolean on, int mult) {
                if (on) NativeHost.frameGenBackendSet(PlzaPrefs.fgBackend(GameActivity.this));
                NativeHost.frameGenSet(on, mult, 0, PlzaPrefs.fgFlow(GameActivity.this));
            }
            @Override public void onShowFpsChanged(boolean show) { fpsPill.setVisibility(show ? View.VISIBLE : View.GONE); }
            @Override public void onTouchModeChanged(int mode) { touchOverlay.reloadSettings(); }
            @Override public void onEditTouchLayout() {
                setPaused(true);
                touchOverlay.setEditMode(true);
            }
            @Override public void onOpenSettings() { openSettingsAndExit(); }
            @Override public void onExitGame() { exitCleanly(); }
        });
        root.addView(menuView, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        hideSystemBars();
        startHost();
        setupInputs();
        setupAudio();
    }

    private View buildLoadingView() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(LumioseUi.BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView crest = new ImageView(this);
        crest.setImageResource(R.drawable.ic_lumiose_crest);
        col.addView(crest, new LinearLayout.LayoutParams(LumioseUi.dp(this, 88), LumioseUi.dp(this, 88)));
        TextView title = LumioseUi.text(this, BuildConfig.GAME_NAME, 20f, LumioseUi.TEXT, true);
        LumioseUi.addTop(col, title, 14);
        TextView sub = LumioseUi.text(this, "Launching…", 13f, LumioseUi.EMERALD, false);
        LumioseUi.addTop(col, sub, 6);
        f.addView(col, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        return f;
    }

    private void startHost() {
        try {
            File ext = ObbInstaller.extRoot(this);
            File gameNup = ObbInstaller.gameNup(this);
            File packDir = ObbInstaller.packDir(this);
            if (!gameNup.isFile() || !new File(packDir, "pack.tsv").isFile()) {
                throw new IOException("Game data missing. Re-install OBB.");
            }

            PackInfo pack = parsePackTsv(new File(packDir, "pack.tsv"));
            File saveDir = mkdirs(new File(ext, "saves/" + BuildConfig.TITLE_ID));
            File tempDir = mkdirs(new File(ext, "temp/" + BuildConfig.TITLE_ID));
            File rootDir = mkdirs(new File(ext, "root"));
            File logsDir = mkdirs(new File(ext, "logs"));
            File aocDir = createAocLinks(gameNup, pack.aocIndices);

            File pairsFile = extractAsset("shaders/" + BuildConfig.TITLE_ID + ".pairs",
                    new File(getFilesDir(), "shaders/" + BuildConfig.TITLE_ID + ".pairs"));
            File fontDir = new File(getFilesDir(), "fonts");
            extractAsset("fonts/standard.ttf", new File(fontDir, "standard.ttf"));
            extractAsset("fonts/nintendo_ext.ttf", new File(fontDir, "nintendo_ext.ttf"));

            ObbInstaller.ensureFirmwareFonts(this);
            File fwFontsDir = new File(getFilesDir(), "firmware/fonts");
            File fwStd = new File(fwFontsDir, "standard.ttf");
            File fwExt = new File(fwFontsDir, "nintendo_ext.ttf");

            File exitRec = new File(getFilesDir(), "last-exit.txt");
            Files.write(exitRec.toPath(), "state=running\n".getBytes(StandardCharsets.UTF_8));

            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            File logFile = new File(logsDir, BuildConfig.TITLE_ID + "-" + ts + ".log");

            List<String> env = new ArrayList<>();
            env.add("DM_ROMFS=" + gameNup.getPath() + ":" + pack.romfsSelector);
            env.add("DM_SAVE=" + saveDir.getPath());
            env.add("DM_TEMP=" + tempDir.getPath());
            env.add("DM_ROOT=" + rootDir.getPath());
            env.add("DM_AOC_DIR=" + aocDir.getPath());
            env.add("HOME=" + ext.getPath());
            env.add("TMPDIR=" + getCacheDir().getPath());
            env.add("DM_PROFILE_PAIRS=" + pairsFile.getPath());
            env.add("DM_FONT_DIR=" + fontDir.getPath());
            if (fwStd.isFile()) env.add("DM_SHARED_FONT=" + fwStd.getPath());
            if (fwExt.isFile()) env.add("DM_SHARED_FONT_EXT=" + fwExt.getPath());
            env.add("DM_OVERLAY=0");
            env.add("NX_EXIT_RECORD=" + exitRec.getPath());

            if (!BuildConfig.FPSLOCKER.isEmpty()) {
                env.add("DM_FPSLOCKER_INTERVAL=1");
                env.add("DM_FPSLOCKER=" + BuildConfig.FPSLOCKER);
            }
            if (!BuildConfig.FPSLOCKER_PLAN.isEmpty()) {
                env.add("DM_FPSLOCKER_PLAN=" + BuildConfig.FPSLOCKER_PLAN);
            }

            int displayHz = maxDisplayHz();
            int cap = PlzaPrefs.fpsCap(this);
            env.add("DM_PRESENT_INTERVAL=display");
            env.add("DM_PRESENT_HZ=" + Math.max(60, Math.min(120, displayHz)));
            env.add("DM_VSYNC_HZ=" + Math.max(60, Math.min(120, displayHz)));
            env.add("DM_FPS_TARGET=0");
            env.add("DM_FPS_LIMIT=" + (cap <= 0 ? 0 : Math.min(cap, Math.max(60, displayHz))));

            DriverManager.Info drv = DriverManager.selected(this);
            if (drv != null) env.add("DM_VK_DRIVER=" + drv.dir.getPath());

            addUpscalerEnv(env, PlzaPrefs.upscaler(this));

            boolean fgOn = BuildConfig.LSFG_ENABLED && PlzaPrefs.frameGen(this);
            env.add("DM_LSFG=" + (fgOn ? 1 : 0));
            if (fgOn) env.add("DM_FG_BACKEND=" + PlzaPrefs.fgBackend(this));
            env.add("DM_LSFG_MULT=" + PlzaPrefs.fgMult(this));
            env.add("DM_LSFG_TARGET=0");
            env.add("DM_LSFG_FLOW=" + PlzaPrefs.fgFlow(this));

            env.add("DM_OPMODE=" + (PlzaPrefs.docked(this) ? 1 : 0));
            String rs = PlzaPrefs.resScale(this);
            if (!"1.0".equals(rs)) env.add("DM_RES_SCALE=" + rs);
            env.add("DM_VK_PSO_ASYNC=" + (PlzaPrefs.psoAsync(this) ? 2 : 0));
            if (PlzaPrefs.stretch(this)) env.add("DM_VK_STRETCH=1");
            if (PlzaPrefs.ramSaver(this)) {
                env.add("DM_MEM_FILEBACK=1");
                env.add("DM_MEM_FILEBACK_KINDS=shader,texture");
            }
            if (PlzaPrefs.instancedDraws(this)) env.add("DM_VK_INSTANCE=1");
            if (PlzaPrefs.classicPasses(this)) env.add("DM_VK_CLASSIC_RP=1");

            String lang = PlzaPrefs.gameLang(this);
            if (!"auto".equals(lang)) env.add("DM_LANG=" + lang);
            else env.add("DM_LANG=en-US");

            if (PlzaPrefs.swapAB(this)) {
                env.add("DM_PAD_MAP=BUTTON_A=A,BUTTON_B=B,BUTTON_X=X,BUTTON_Y=Y");
            }
            env.add("DM_MOTION_SENS=" + (PlzaPrefs.gyroSens(this) / 100f));
            env.add("DM_RUMBLE=" + (PlzaPrefs.rumble(this) ? 1 : 0));

            if (PlzaPrefs.rumble(this)) {
                NativeHost.setRumbleListener(this);
                NativeHost.rumbleRoute(0, true);
            }

            int rc = NativeHost.start(new String[]{"nxhost", packDir.getPath()},
                    env.toArray(new String[0]), logFile.getPath(), ext.getPath());
            if (rc != 0) throw new IOException("NativeHost.start failed with code " + rc);

            hostStarted = true;
            NativeHost.lifecycle(3);
            NativeHost.motionStart();
            NativeHost.motionRotation(getDisplay() != null ? getDisplay().getRotation() : 0);
            publishPresentationDeadline();
            touchOverlay.syncHostNow();
            ui.postDelayed(prewarmPoll, 150);
            ui.postDelayed(fpsPoll, 250);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to launch game: " + t.getMessage(), t);
            Toast.makeText(this, "Launch failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            openSettingsAndExit();
        }
    }

    private void pollPrewarm() {
        ui.removeCallbacks(prewarmPoll);
        if (!hostStarted || isFinishing() || isDestroyed()) return;
        long p = NativeHost.prewarmProgress();
        int done = (int) (p >>> 32);
        int total = (int) (p & 0xFFFFFFFFL);
        if (total <= 0) {
            if (prepOverlay != null) {
                root.removeView(prepOverlay);
                prepOverlay = null;
            }
        } else {
            if (prepOverlay == null) {
                prepOverlay = new ShaderPrepOverlay(this, DriverManager.selectedLabel(this),
                        NativeHost::prewarmSkip, this::exitCleanly);
                int idx = root.indexOfChild(pausedBanner);
                root.addView(prepOverlay, idx >= 0 ? idx : root.getChildCount(), new FrameLayout.LayoutParams(-1, -1));
            }
            prepOverlay.setProgress(done, total);
        }
        ui.postDelayed(prewarmPoll, 150);
    }

    private void pollFps() {
        ui.removeCallbacks(fpsPoll);
        if (!hostStarted || isFinishing() || isDestroyed()) return;
        boolean ok = NativeHost.fps(fpsBuf);
        if (ok && fpsBuf[0] > 0f) {
            if (!firstFrameSeen) {
                firstFrameSeen = true;
                loadingOverlay.animate().alpha(0f).setDuration(300)
                        .withEndAction(() -> loadingOverlay.setVisibility(View.GONE)).start();
            }
            if (PlzaPrefs.showFps(this)) {
                fpsPill.setVisibility(View.VISIBLE);
                String text = fpsBuf[4] > 1f
                        ? String.format(Locale.US, "%.0f / %.0f fps", fpsBuf[0], fpsBuf[1])
                        : String.format(Locale.US, "%.0f fps", fpsBuf[0]);
                fpsPill.setText(text);
            }
        }
        ui.postDelayed(fpsPoll, firstFrameSeen ? 500 : 200);
    }

    private void setPaused(boolean p) {
        isPaused = p;
        pausedBanner.setVisibility(p && !touchOverlay.isEditMode() ? View.VISIBLE : View.GONE);
        if (hostStarted) NativeHost.lifecycle(p ? 4 : 5);
    }

    private void setupInputs() {
        inputManager = getSystemService(InputManager.class);
        if (inputManager == null) return;
        inputManager.registerInputDeviceListener(this, ui);
        for (int id : inputManager.getInputDeviceIds()) {
            onInputDeviceAdded(id);
        }
    }

    private boolean isRealExternalGamepad(InputDevice d) {
        if (d == null || d.isVirtual() || !d.isExternal()) return false;
        int src = d.getSources();
        boolean isPad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
        boolean hasStick = d.getMotionRange(MotionEvent.AXIS_X) != null && d.getMotionRange(MotionEvent.AXIS_Y) != null;
        return isPad && hasStick;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        if (inputManager == null) return;
        InputDevice d = inputManager.getInputDevice(deviceId);
        if (!isRealExternalGamepad(d)) return;
        if (externalPads.add(deviceId)) {
            Log.i(TAG, "External controller connected: " + d.getName());
            touchOverlay.setExternalGamepadConnected(true);
            if (hostStarted) {
                float dz = PlzaPrefs.deadzone(this) / 100f;
                int inv = (PlzaPrefs.invertRX(this) ? 1 : 0) | (PlzaPrefs.invertRY(this) ? 2 : 0);
                String map = PlzaPrefs.swapAB(this) ? "BUTTON_A=A,BUTTON_B=B,BUTTON_X=X,BUTTON_Y=Y" : "";
                NativeHost.deviceSetup(deviceId, map, dz, dz, 1f, 1f, inv);
                int p = NativeHost.deviceAdded(deviceId, d.getName(), false);
                if (p >= 0 && PlzaPrefs.rumble(this)) NativeHost.rumbleRoute(p, true);
            }
            attachPadMotion(d);
        }
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        detachPadMotion(deviceId);
        if (externalPads.remove(deviceId)) {
            if (hostStarted) NativeHost.deviceRemoved(deviceId);
            touchOverlay.setExternalGamepadConnected(!externalPads.isEmpty());
            Log.i(TAG, "External controller disconnected: id=" + deviceId);
        }
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    private void attachPadMotion(InputDevice d) {
        SensorManager sm = d.getSensorManager();
        if (sm == null) return;
        Sensor acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (gyro == null) return;
        int devId = d.getId();
        SensorEventListener listener = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                    System.arraycopy(e.values, 0, lastAcc, 0, 3);
                } else if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE && hostStarted) {
                    NativeHost.padMotion(devId, lastAcc[0], lastAcc[1], lastAcc[2], e.values[0], e.values[1], e.values[2]);
                }
            }
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        if (acc != null) sm.registerListener(listener, acc, SensorManager.SENSOR_DELAY_GAME);
        sm.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME);
        padSensors.put(devId, sm);
        padListeners.put(devId, listener);
    }

    private void detachPadMotion(int deviceId) {
        SensorManager sm = padSensors.remove(deviceId);
        SensorEventListener l = padListeners.remove(deviceId);
        if (sm != null && l != null) sm.unregisterListener(l);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        int action = e.getAction();

        if (menuView != null && menuView.isOpen()) {
            if (code == KeyEvent.KEYCODE_BUTTON_MODE && action == KeyEvent.ACTION_UP) {
                menuView.close();
                return true;
            }
            return menuView.handleKey(e);
        }

        if (code == KeyEvent.KEYCODE_BACK && action == KeyEvent.ACTION_UP) {
            if (touchOverlay.isEditMode()) { touchOverlay.setEditMode(false); return true; }
            menuView.open();
            return true;
        }

        if (code == KeyEvent.KEYCODE_BUTTON_MODE && action == KeyEvent.ACTION_UP) {
            menuView.open();
            return true;
        }

        if (code == KeyEvent.KEYCODE_BUTTON_SELECT) {
            selectDown = action == KeyEvent.ACTION_DOWN;
            checkCombo();
        } else if (code == KeyEvent.KEYCODE_BUTTON_START) {
            startDown = action == KeyEvent.ACTION_DOWN;
            checkCombo();
        }

        if (hostStarted && isGamepadKey(e)) {
            if (!externalPads.contains(e.getDeviceId()) && isRealExternalGamepad(e.getDevice())) {
                onInputDeviceAdded(e.getDeviceId());
            }
            if (NativeHost.key(e.getDeviceId(), code, action == KeyEvent.ACTION_DOWN)) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void checkCombo() {
        ui.removeCallbacks(comboFire);
        if (selectDown && startDown) {
            comboDownAt = SystemClock.uptimeMillis();
            ui.postDelayed(comboFire, 500);
        }
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && hostStarted && !menuView.isOpen()) {
            InputDevice d = e.getDevice();
            if (d != null) {
                boolean hasZ = d.getMotionRange(MotionEvent.AXIS_Z) != null && d.getMotionRange(MotionEvent.AXIS_RZ) != null;
                int[] axes = hasZ
                        ? new int[]{MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER}
                        : new int[]{MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
                                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER};
                float[] vals = new float[axes.length];
                for (int i = 0; i < axes.length; i++) vals[i] = e.getAxisValue(axes[i]);
                if (NativeHost.axes(d.getId(), axes, vals)) return true;
            }
        }
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (!menuView.isOpen() && !touchOverlay.isEditMode()) {
            int w = root != null ? root.getWidth() : 0;
            int edge = LumioseUi.dp(this, 22);
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                float x = ev.getRawX();
                if (x <= edge) { edgeDownX = x; edgeFromLeft = true; }
                else if (w > 0 && x >= w - edge) { edgeDownX = x; edgeFromLeft = false; }
                else edgeDownX = -1;
            } else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE && edgeDownX >= 0) {
                float dx = ev.getRawX() - edgeDownX;
                if ((edgeFromLeft && dx > LumioseUi.dp(this, 42)) || (!edgeFromLeft && dx < -LumioseUi.dp(this, 42))) {
                    edgeDownX = -1;
                    menuView.open();
                    return true;
                }
            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                edgeDownX = -1;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    // Invoked by plza_jni.c via JNI when the host triggers rumble
    public void onRumble(int player, float intensity, float sharpness) {
        if (!PlzaPrefs.rumble(this)) return;
        try {
            Vibrator vib = null;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = getSystemService(VibratorManager.class);
                if (vm != null) vib = vm.getDefaultVibrator();
            } else {
                vib = getSystemService(Vibrator.class);
            }
            if (vib == null || !vib.hasVibrator()) return;
            if (intensity <= 0.01f) { vib.cancel(); return; }
            int amp = Math.max(1, Math.min(255, Math.round(intensity * 255f)));
            vib.vibrate(VibrationEffect.createOneShot(120, amp));
        } catch (RuntimeException ignored) {}
    }

    // Invoked by plza_jni.c on an attached thread when the game opens the Switch software keyboard applet
    public static byte[] askTextInput(byte[] title, byte[] sub, byte[] guide, byte[] initial, int maxChars, int minChars) {
        GameActivity act = active;
        if (act == null || act.isFinishing() || act.isDestroyed()) return null;
        String t = new String(title, StandardCharsets.UTF_8);
        String i = new String(initial, StandardCharsets.UTF_8);
        AtomicReference<byte[]> result = new AtomicReference<>();
        Object lock = new Object();
        boolean[] done = {false};
        act.runOnUiThread(() -> {
            EditText input = new EditText(act);
            input.setText(i);
            input.setTextColor(LumioseUi.TEXT);
            LumioseUi.dialog(act)
                    .setTitle(t.isEmpty() ? "Enter Text" : t)
                    .setView(input)
                    .setPositiveButton("OK", (d, w) -> {
                        String val = input.getText().toString();
                        if (maxChars > 0 && val.length() > maxChars) val = val.substring(0, maxChars);
                        result.set(val.getBytes(StandardCharsets.UTF_8));
                        synchronized (lock) { done[0] = true; lock.notifyAll(); }
                    })
                    .setNegativeButton("Cancel", (d, w) -> {
                        synchronized (lock) { done[0] = true; lock.notifyAll(); }
                    })
                    .setOnCancelListener(d -> {
                        synchronized (lock) { done[0] = true; lock.notifyAll(); }
                    })
                    .show();
        });
        synchronized (lock) {
            while (!done[0]) {
                try { lock.wait(); } catch (InterruptedException e) { break; }
            }
        }
        return result.get();
    }

    private void setupAudio() {
        audioManager = getSystemService(AudioManager.class);
        if (audioManager == null) return;
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN).build())
                .setOnAudioFocusChangeListener(f -> {
                    if (hostStarted) NativeHost.audioInterrupt(f == AudioManager.AUDIOFOCUS_LOSS
                            || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                            || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
                }, ui)
                .build();
        audioManager.requestAudioFocus(focusRequest);

        routeCallback = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { if (routeReady && hostStarted) NativeHost.audioRouteChanged(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { if (routeReady && hostStarted) NativeHost.audioRouteChanged(); }
        };
        AudioDeviceCallback cb = routeCallback;
        new Thread(() -> {
            audioManager.registerAudioDeviceCallback(cb, ui);
            ui.post(() -> routeReady = true);
        }, "plza-audio").start();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { NativeHost.setSurface(holder.getSurface()); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        NativeHost.setSurface(holder.getSurface());
        if (hostStarted && width > 0 && height > 0) NativeHost.touchLayout(width, height, 0f, 0f, 1f, 1f);
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { NativeHost.setSurface(null); }

    @Override protected void onResume() {
        super.onResume();
        hideSystemBars();
        if (hostStarted) {
            NativeHost.lifecycle(3);
            if (!isPaused) NativeHost.motionStart();
            NativeHost.motionRotation(getDisplay() != null ? getDisplay().getRotation() : 0);
        }
    }

    @Override protected void onPause() {
        if (hostStarted) {
            NativeHost.motionStop();
            NativeHost.lifecycle(0);
        }
        super.onPause();
    }

    @Override protected void onStop() {
        if (hostStarted) NativeHost.lifecycle(1);
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        if (hostStarted) NativeHost.lifecycle(2);
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (hostStarted && getDisplay() != null) NativeHost.motionRotation(getDisplay().getRotation());
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        for (int id : new ArrayList<>(padSensors.keySet())) detachPadMotion(id);
        if (inputManager != null) inputManager.unregisterInputDeviceListener(this);
        if (audioManager != null) {
            if (focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
            if (routeCallback != null) audioManager.unregisterAudioDeviceCallback(routeCallback);
        }
        if (active == this) active = null;
        super.onDestroy();
    }

    private void openSettingsAndExit() {
        writeStoppedReceipt();
        Intent i = new Intent(this, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        finish();
        Process.killProcess(Process.myPid());
    }

    private void exitCleanly() {
        writeStoppedReceipt();
        finish();
        Process.killProcess(Process.myPid());
    }

    private void writeStoppedReceipt() {
        try {
            Files.write(new File(getFilesDir(), "last-exit.txt").toPath(), "state=stopped\n".getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    private void hideSystemBars() {
        try {
            View decor = getWindow() != null ? getWindow().getDecorView() : null;
            WindowInsetsController c = decor != null ? decor.getWindowInsetsController() : null;
            if (c == null && getWindow() != null) c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } catch (RuntimeException ignored) {}
    }

    private void publishPresentationDeadline() {
        Display d = getDisplay();
        if (d != null && Build.VERSION.SDK_INT >= 31) {
            long ns = Math.round(1_000_000_000.0 / Math.max(60f, d.getRefreshRate()));
            NativeHost.presentationDeadlineSet(ns);
        }
    }

    private int maxDisplayHz() {
        Display d = getDisplay();
        if (d == null) return 60;
        float max = d.getRefreshRate();
        for (Display.Mode m : d.getSupportedModes()) {
            if (m.getRefreshRate() > max) max = m.getRefreshRate();
        }
        return Math.round(max);
    }

    private static void addUpscalerEnv(List<String> env, String mode) {
        int ndsr = 4, fsr = 0, nearest = 0, sgsr = 1;
        if ("fsr1".equals(mode)) { ndsr = 2; fsr = 1; nearest = 0; sgsr = 0; }
        else if ("bilinear".equals(mode)) { ndsr = 1; fsr = 0; nearest = 0; sgsr = 0; }
        else if ("nearest".equals(mode)) { ndsr = 3; fsr = 0; nearest = 1; sgsr = 0; }
        else if ("native".equals(mode)) { ndsr = 0; fsr = 0; nearest = 0; sgsr = 0; }
        env.add("DM_VK_NDSR=" + ndsr);
        env.add("DM_VK_NDSR_SHARP=0.25");
        env.add("DM_VK_FSR=" + fsr);
        env.add("DM_VK_FSR_SHARP=0.25");
        env.add("DM_VK_PRESENT_NEAREST=" + nearest);
        env.add("DM_VK_PRESENT_SGSR=" + sgsr);
    }

    private static boolean isGamepadKey(KeyEvent e) {
        int src = e.getSource();
        return (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
                || KeyEvent.isGamepadButton(e.getKeyCode());
    }

    private File createAocLinks(File gameNup, List<String> indices) throws IOException {
        File dir = mkdirs(new File(getFilesDir(), "aoc/" + BuildConfig.TITLE_ID));
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        for (String idx : indices) {
            File link = new File(dir, idx + ".nup");
            try {
                Os.symlink(gameNup.getPath(), link.getPath());
                Log.i(TAG, "DLC symlink: " + link + " -> " + gameNup);
            } catch (ErrnoException e) {
                Log.w(TAG, "DLC symlink failed for " + idx + ": " + e.getMessage());
            }
        }
        return dir;
    }

    private File extractAsset(String assetPath, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        if (dst.isFile() && dst.length() > 0) return dst;
        try (InputStream in = getAssets().open(assetPath); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return dst;
    }

    private static File mkdirs(File d) throws IOException {
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Cannot create " + d);
        return d;
    }

    private static final class PackInfo {
        String romfsSelector = "update/393216/romfs";
        final List<String> aocIndices = new ArrayList<>();
    }

    private static PackInfo parsePackTsv(File tsv) throws IOException {
        PackInfo info = new PackInfo();
        try (BufferedReader br = new BufferedReader(new FileReader(tsv))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] c = line.split("\t");
                if (c.length >= 2 && "romfs".equals(c[0])) {
                    int colon = c[1].indexOf(':');
                    if (colon >= 0 && colon + 1 < c[1].length()) {
                        info.romfsSelector = c[1].substring(colon + 1).trim();
                    }
                } else if (c.length >= 3 && "aoc".equals(c[0])) {
                    String idx = c[1].trim();
                    if (!idx.isEmpty()) info.aocIndices.add(idx);
                }
            }
        }
        return info;
    }
}
