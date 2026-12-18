package com.heartsoul.recomp;

import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Point;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;


/**
 * Runs the native game. SDL loads libmain.so and calls its SDL_main. On a
 * device with a second display, that display shows the companion screen. On
 * a device with one display it is a pop-up over the game (BottomScreenModal),
 * opened and closed with L2 or a left stick click.
 *
 * The companion screen is a Presentation where the display takes one (the
 * Thor). Where it does not, it is BottomScreenActivity, launched onto that
 * display. The start screen's choices are read here, before SDL starts the
 * game, so a game launched without the start screen still uses them.
 */
public class HeartSoulActivity extends SDLActivity {
    private static final String TAG = "HeartSoul";
    private static final long POLL_INTERVAL_MS = 100;
    private static final int DISPLAY_CHECK_TICKS = 10; // look for a display once a second

    private static boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BottomScreenPresentation presentation;
    private Object lastSink;
    private String lastJson;
    private boolean bridgeBroken;
    private int ticksUntilDisplayCheck;
    private boolean bottomScreenEnabled = true;
    // A display whose Presentation was refused: use the activity there.
    private int presentationRefusedDisplay = Display.INVALID_DISPLAY;
    // The activity was launched since the game last became visible. It is not
    // launched again until then, so a player who opens something else on that
    // screen keeps it.
    private boolean bottomActivityLaunched;
    private BottomScreenActivity focusReclaimedFor;
    private boolean resumed;

    private static final long[] RECLAIM_DELAYS_MS = { 300, 800, 1500, 3000 };

    // Single screen: the companion screen as a pop-up over the game.
    private static final String HINT_PREFS = "hints";
    private static final String KEY_MODAL_HINTS = "modal_hint_count";
    private static final int MODAL_HINT_LAUNCHES = 3;
    // Some controllers send L2 as a key and as an axis: one pull, one toggle.
    private static final long TOGGLE_DEBOUNCE_MS = 250;
    private static final float TRIGGER_PRESSED = 0.6f;
    private static final float TRIGGER_RELEASED = 0.3f;
    private static final float STICK_CENTRED = 0.2f;

    private BottomScreenModal modal;
    private boolean singleScreen;
    private boolean modalHintShown;
    private boolean leftTriggerDown;
    private long lastToggleTime;
    // The d-pad hat or the stick, as -1/0/1, to turn motion into presses.
    private int navX;
    private int navY;

    private final Runnable reclaimFocusLater = new Runnable() {
        @Override
        public void run() {
            if (!hasWindowFocus() && BottomScreenActivity.current() != null && resumed) {
                reclaimFocus();
            }
        }
    };

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            // The system can take the second display away and dismiss the
            // presentation (screen off, a system panel), so keep looking
            // instead of trying once.
            if (presentation != null && !presentation.isShowing()) {
                presentation = null;
            }
            BottomScreenActivity activity = BottomScreenActivity.current();
            if (bottomScreenEnabled && presentation == null && activity == null && !bottomActivityLaunched
                    && --ticksUntilDisplayCheck <= 0) {
                ticksUntilDisplayCheck = DISPLAY_CHECK_TICKS;
                showBottomScreen();
            }
            if (activity != null && focusReclaimedFor != activity) {
                // Launching it moved key focus to its display. Take it back,
                // after its launch has settled: done at once, the launch
                // finishes afterwards and moves focus over again.
                focusReclaimedFor = activity;
                for (long delay : RECLAIM_DELAYS_MS) {
                    handler.postDelayed(reclaimFocusLater, delay);
                }
            }
            Object sink = presentation != null ? presentation
                    : activity != null ? activity
                    : modal != null && modal.isOpen() ? modal : null;
            if (sink != lastSink) {
                lastSink = sink;
                lastJson = null;
            }
            if (sink != null && !bridgeBroken) {
                try {
                    String json = DebugFiles.text(HeartSoulActivity.this, "bottom_screen_preview.json");
                    if (json == null) {
                        json = DualScreenBridge.nativeGetStateJson();
                    }
                    if (json != null && !json.equals(lastJson)) {
                        lastJson = json;
                        BottomScreenState state = BottomScreenState.parse(json);
                        if (presentation != null) {
                            presentation.setState(state);
                        } else if (activity != null) {
                            activity.setState(state);
                        } else {
                            modal.setState(state);
                        }
                    }
                } catch (UnsatisfiedLinkError e) {
                    // The native library did not load. SDL reports that itself.
                    Log.e(TAG, "bottom screen bridge unavailable", e);
                    bridgeBroken = true;
                }
            }
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    /** True from the game's creation to its end, for StartActivity. */
    static boolean isRunning() {
        return running;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Before SDL starts the game, which reads them once.
        Display display = getWindowManager().getDefaultDisplay();
        Point size = new Point();
        display.getRealSize(size);
        Settings settings = Settings.load(this, size.x, size.y);
        settings.applyToEnvironment();
        bottomScreenEnabled = settings.bottomScreen;
        boolean fullPopup = settings.popupSize == Settings.POPUP_FULL;
        running = true;
        super.onCreate(savedInstanceState);
        if (bottomScreenEnabled) {
            clearSystemBarBackgrounds();
            modal = new BottomScreenModal(this, fullPopup);
            addContentView(modal, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2", "main" };
    }

    @Override
    protected void onStart() {
        super.onStart();
        bottomActivityLaunched = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        ticksUntilDisplayCheck = 0;
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(reclaimFocusLater);
        handler.removeCallbacks(poll);
        dismissPresentation();
        super.onPause();
    }

    @Override
    protected void onStop() {
        // The activity stays through a pause: on a device that pauses the
        // game while that activity is in front, finishing it on pause would
        // bring the game back and launch it again, over and over.
        BottomScreenActivity.finishCurrent();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(reclaimFocusLater);
        handler.removeCallbacks(poll);
        dismissPresentation();
        BottomScreenActivity.finishCurrent();
        running = false;
        super.onDestroy();
    }

    private void showBottomScreen() {
        Display target = SecondScreen.find(this, getWindowManager().getDefaultDisplay().getDisplayId());
        if (target == null) {
            singleScreen = true; // one screen: the pop-up stands in
            showModalHint();
            return;
        }
        singleScreen = false;
        if (modal != null) {
            modal.hide();
        }
        if (target.getDisplayId() != presentationRefusedDisplay && !DebugFiles.flag(this, "force_bottom_activity")) {
            try {
                BottomScreenPresentation created = new BottomScreenPresentation(this, target);
                created.show();
                presentation = created;
                return;
            } catch (RuntimeException e) {
                // InvalidDisplayException on a display that is not a
                // presentation display; anything else, same answer.
                Log.w(TAG, "display " + target.getDisplayId() + " refused a presentation", e);
                presentationRefusedDisplay = target.getDisplayId();
            }
        }
        launchBottomActivity(target);
    }

    private void launchBottomActivity(Display target) {
        bottomActivityLaunched = true;
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(target.getDisplayId());
        Intent intent = new Intent(this, BottomScreenActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            startActivity(intent, options.toBundle());
            Log.i(TAG, "bottom screen activity launched on display " + target.getDisplayId());
        } catch (SecurityException | ActivityNotFoundException e) {
            Log.w(TAG, "could not launch the bottom screen on display " + target.getDisplayId(), e);
        }
    }

    /**
     * Brings the game's display back in front, and key focus with it. Asking
     * for this activity again does that; moveTaskToFront does not, since the
     * task is already the front one on its own display.
     */
    private void reclaimFocus() {
        Intent intent = new Intent(this, HeartSoulActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            startActivity(intent);
        } catch (RuntimeException e) {
            Log.w(TAG, "could not take focus back from the bottom screen", e);
        }
    }

    /**
     * On the Mangmi Air X the window painted the hidden navigation bar's
     * black background over the bottom 114 px once the pop-up appeared,
     * covering the game and the panel's bottom. Without
     * FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS the window's frame draws that legacy
     * black background itself and ignores the colours below; with it, the
     * bars' backgrounds are these colours, transparent.
     */
    @SuppressWarnings("deprecation")
    private void clearSystemBarBackgrounds() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setStatusBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
    }

    /** Opening the pop-up lays the window out again: keep the bars away. */
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private boolean modalAvailable() {
        return modal != null && singleScreen && presentation == null && BottomScreenActivity.current() == null;
    }

    private void toggleModal() {
        long now = SystemClock.uptimeMillis();
        if (now - lastToggleTime < TOGGLE_DEBOUNCE_MS) {
            return;
        }
        lastToggleTime = now;
        modal.toggle();
        if (modal.isOpen()) {
            lastJson = null; // fill it at the next poll
            hideSystemBars();
        }
    }

    /** Tells a single-screen player about the pop-up, on the first few launches. */
    private void showModalHint() {
        if (modal == null || modalHintShown) {
            return;
        }
        modalHintShown = true;
        SharedPreferences prefs = getSharedPreferences(HINT_PREFS, MODE_PRIVATE);
        int count = prefs.getInt(KEY_MODAL_HINTS, 0);
        if (count >= MODAL_HINT_LAUNCHES) {
            return;
        }
        prefs.edit().putInt(KEY_MODAL_HINTS, count + 1).apply();
        Toast.makeText(this, "Pull L2 for the party, map, Pok\u00e9dex and guide", Toast.LENGTH_LONG).show();
    }

    private static boolean isToggleKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_BUTTON_L2 || keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL;
    }

    private static boolean isDpadKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    /** -1, 0 or 1 for an axis pair: a d-pad hat, or a stick pushed past halfway. */
    private static int direction(float hat, float stick) {
        float value = Math.abs(hat) > 0.5f ? hat : stick;
        return value > 0.5f ? 1 : value < -0.5f ? -1 : 0;
    }

    /** Turns d-pad hat and stick motion into single d-pad presses for the pop-up. */
    private void navigateModal(MotionEvent event) {
        int x = direction(event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_X));
        int y = direction(event.getAxisValue(MotionEvent.AXIS_HAT_Y), event.getAxisValue(MotionEvent.AXIS_Y));
        if (x != navX && x != 0) {
            modal.onControllerKey(x < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
        }
        if (y != navY && y != 0) {
            modal.onControllerKey(y < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
        }
        navX = x;
        navY = y;
    }

    private static boolean isCloseKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_ESCAPE;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (modalAvailable()) {
            int keyCode = event.getKeyCode();
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (isToggleKey(keyCode)) {
                // The game has no use for L2 or L3, so they never reach it.
                if (down && event.getRepeatCount() == 0) {
                    toggleModal();
                }
                return true;
            }
            if (modal.isOpen() && down) {
                // Presses go to the pop-up, not the game. Releases still
                // reach the game, so a button held while opening is not left
                // held. A held d-pad repeats; other buttons do not.
                if (event.getRepeatCount() == 0 || isDpadKey(keyCode)) {
                    if (!modal.onControllerKey(keyCode) && isCloseKey(keyCode)) {
                        modal.hide();
                    }
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (modalAvailable() && (event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float trigger = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                    event.getAxisValue(MotionEvent.AXIS_BRAKE));
            if (!leftTriggerDown && trigger > TRIGGER_PRESSED) {
                leftTriggerDown = true;
                toggleModal();
            } else if (leftTriggerDown && trigger < TRIGGER_RELEASED) {
                leftTriggerDown = false;
            }
            // Stick, d-pad hat and R2 stay out of the game while it is open,
            // except a return to centre, so nothing is left held.
            if (modal.isOpen()) {
                navigateModal(event);
                if (!isCentred(event)) {
                    return true;
                }
            }
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private static boolean isCentred(MotionEvent event) {
        return Math.abs(event.getAxisValue(MotionEvent.AXIS_X)) < STICK_CENTRED
                && Math.abs(event.getAxisValue(MotionEvent.AXIS_Y)) < STICK_CENTRED
                && Math.abs(event.getAxisValue(MotionEvent.AXIS_HAT_X)) < STICK_CENTRED
                && Math.abs(event.getAxisValue(MotionEvent.AXIS_HAT_Y)) < STICK_CENTRED
                && event.getAxisValue(MotionEvent.AXIS_RTRIGGER) < STICK_CENTRED
                && event.getAxisValue(MotionEvent.AXIS_GAS) < STICK_CENTRED;
    }

    private void dismissPresentation() {
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
    }
}
