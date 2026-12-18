package com.heartsoul.recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

/**
 * The choices made on the start screen, kept between launches, and how they
 * reach the game: as environment variables that src/platform/sdl2.c reads
 * when the game starts (HNS_WIDESCREEN, HNS_TALL, HNS_SCALE, HNS_FAST_FORWARD). They are set in
 * this process before SDL starts the game, so a change applies from the next
 * start of the game.
 */
final class Settings {
    private static final String TAG = "HeartSoul";
    private static final String PREFS = "settings";

    /** The size of the game's picture. */
    static final int PICTURE_ORIGINAL = 0;   // 240x160, as on a GBA
    static final int PICTURE_WIDESCREEN = 1; // 288x160
    static final int PICTURE_ZOOMED_OUT = 2; // 288x216, 4:3
    static final int PICTURE_COUNT = 3;

    /** How the picture fills the screen. */
    static final int SCALE_FIT = 0;
    static final int SCALE_INTEGER = 1;
    static final int SCALE_STRETCH = 2;
    static final int SCALE_COUNT = 3;

    private static final String KEY_PICTURE = "picture";
    private static final String KEY_SCALE = "scale";
    private static final String KEY_BOTTOM_SCREEN = "bottom_screen";
    private static final String KEY_FAST_FORWARD_TOGGLE = "fast_forward_toggle"; // 0.4 test builds
    private static final String KEY_FAST_FORWARD = "fast_forward";
    private static final String KEY_POPUP_SIZE = "popup_size";

    /** On a device with one screen, how big the bottom screen's pop-up is. */
    static final int POPUP_FIT = 0;  // the bottom screen's own shape, full height
    static final int POPUP_FULL = 1; // the whole screen
    static final int POPUP_COUNT = 2;

    /** What R2 does. */
    static final int FAST_FORWARD_HOLD = 0;   // fast while held
    static final int FAST_FORWARD_TOGGLE = 1; // a pull turns it on, the next off
    static final int FAST_FORWARD_SMART = 2;  // as TOGGLE, but menus run at normal speed
    static final int FAST_FORWARD_COUNT = 3;

    int picture;
    int scale;
    boolean bottomScreen;
    int fastForward;
    int popupSize;

    /** Game pixels across and down for a picture choice. */
    static int frameWidth(int picture) {
        return picture == PICTURE_ORIGINAL ? 240 : 288;
    }

    static int frameHeight(int picture) {
        return picture == PICTURE_ZOOMED_OUT ? 216 : 160;
    }

    /**
     * Before anything is chosen: widescreen on a screen at least 16:10 (the
     * Thor), the zoomed out 4:3 picture on anything squarer (the RG DS).
     */
    static int defaultPicture(int screenWidth, int screenHeight) {
        int longSide = Math.max(screenWidth, screenHeight);
        int shortSide = Math.min(screenWidth, screenHeight);
        if (shortSide <= 0 || longSide * 10 >= shortSide * 16) {
            return PICTURE_WIDESCREEN;
        }
        return PICTURE_ZOOMED_OUT;
    }

    static Settings load(Context context, int screenWidth, int screenHeight) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Settings settings = new Settings();
        settings.picture = clamp(prefs.getInt(KEY_PICTURE, defaultPicture(screenWidth, screenHeight)),
                PICTURE_COUNT, PICTURE_WIDESCREEN);
        settings.scale = clamp(prefs.getInt(KEY_SCALE, SCALE_FIT), SCALE_COUNT, SCALE_FIT);
        settings.bottomScreen = prefs.getBoolean(KEY_BOTTOM_SCREEN, true);
        int oldDefault = prefs.getBoolean(KEY_FAST_FORWARD_TOGGLE, true) ? FAST_FORWARD_TOGGLE : FAST_FORWARD_HOLD;
        settings.fastForward = clamp(prefs.getInt(KEY_FAST_FORWARD, oldDefault), FAST_FORWARD_COUNT,
                FAST_FORWARD_TOGGLE);
        settings.popupSize = clamp(prefs.getInt(KEY_POPUP_SIZE, POPUP_FIT), POPUP_COUNT, POPUP_FIT);
        return settings;
    }

    void save(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_PICTURE, picture)
                .putInt(KEY_SCALE, scale)
                .putBoolean(KEY_BOTTOM_SCREEN, bottomScreen)
                .putInt(KEY_FAST_FORWARD, fastForward)
                .putInt(KEY_POPUP_SIZE, popupSize)
                .apply();
    }

    /**
     * One choice changed during the game (the bottom screen's OPTION tab),
     * saved alone so the others, the picture above all, stay as they are.
     */
    static void saveScale(Context context, int value) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_SCALE, value).apply();
    }

    static void saveFastForward(Context context, int value) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_FAST_FORWARD, value).apply();
    }

    static void savePopupSize(Context context, int value) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_POPUP_SIZE, value).apply();
    }

    /** Hands the choices to the game. Call before SDL starts it. */
    void applyToEnvironment() {
        setenv("HNS_WIDESCREEN", picture == PICTURE_ORIGINAL ? "0" : "1");
        setenv("HNS_TALL", picture == PICTURE_ZOOMED_OUT ? "1" : "0");
        setenv("HNS_SCALE", scale == SCALE_INTEGER ? "integer" : scale == SCALE_STRETCH ? "stretch" : "fit");
        setenv("HNS_FAST_FORWARD", fastForward == FAST_FORWARD_SMART ? "smart"
                : fastForward == FAST_FORWARD_TOGGLE ? "toggle" : "hold");
    }

    private static void setenv(String name, String value) {
        try {
            Os.setenv(name, value, true);
        } catch (ErrnoException e) {
            Log.w(TAG, "could not set " + name, e);
        }
    }

    private static int clamp(int value, int count, int fallback) {
        return value >= 0 && value < count ? value : fallback;
    }
}
