package com.heartsoul.recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Point;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * What the launcher opens: the start screen (StartScreenView), then the game.
 * If the game is already running, it goes straight back to it, since its
 * choices only apply when the game starts.
 *
 * EXPORT SAVE and IMPORT SAVE go through Android's file picker, so a save
 * outlives an uninstall and moves between devices without adb. They only
 * work from here, before the game starts, so the game never has the save
 * open while it is replaced.
 */
public class StartActivity extends Activity implements StartScreenView.Listener {
    private static final String TAG = "HeartSoul";
    private static final int REQUEST_EXPORT = 1;
    private static final int REQUEST_IMPORT = 2;

    private StartScreenView view;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (HeartSoulActivity.isRunning()) {
            launchGame();
            return;
        }
        Display display = getWindowManager().getDefaultDisplay();
        Point size = new Point();
        display.getRealSize(size);
        Settings settings = Settings.load(this, size.x, size.y);
        boolean hasSecondScreen = SecondScreen.find(this, display.getDisplayId()) != null;
        view = new StartScreenView(this, settings, size.x, size.y, hasSecondScreen,
                "v" + versionName(), this);
        setContentView(view);
        hideSystemBars();
        view.requestFocus();
    }

    @Override
    public void onStartGame(Settings settings) {
        settings.save(this);
        launchGame();
    }

    @Override
    public void onExportSave() {
        try {
            if (SaveFiles.current(this) == null) {
                report("There is no save yet to export.");
                return;
            }
        } catch (IOException e) {
            report("Cannot read the save: " + e.getMessage());
            return;
        }
        String name = "heartsoul-" + new SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(new Date()) + ".sav";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, name);
        pick(intent, REQUEST_EXPORT);
    }

    @Override
    public void onImportSave() {
        List<File> backups = SaveFiles.backups(this);
        if (backups.isEmpty()) {
            pickImportFile();
            return;
        }
        // From a file, or from one of the game's own backups (which the file
        // picker cannot reach inside Android/data).
        SimpleDateFormat when = new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault());
        String[] items = new String[backups.size() + 1];
        items[0] = "Choose a file…";
        for (int i = 0; i < backups.size(); i++) {
            items[i + 1] = "Backup saved " + when.format(new Date(backups.get(i).lastModified()));
        }
        new AlertDialog.Builder(this)
                .setTitle("Import a save from")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        pickImportFile();
                        return;
                    }
                    File file = backups.get(which - 1);
                    try {
                        confirmImport(SaveFiles.read(file), items[which].toLowerCase(Locale.getDefault()));
                    } catch (IOException e) {
                        report("Cannot read that backup: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickImportFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        pick(intent, REQUEST_IMPORT);
    }

    private void pick(Intent intent, int request) {
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException e) {
            report("This device has no file picker.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = data != null ? data.getData() : null;
        if (resultCode != RESULT_OK || uri == null) {
            return;
        }
        if (requestCode == REQUEST_EXPORT) {
            exportTo(uri);
        } else if (requestCode == REQUEST_IMPORT) {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IOException("the file cannot be opened");
                }
                confirmImport(SaveFiles.read(in), displayName(uri));
            } catch (IOException e) {
                report("Cannot read that file: " + e.getMessage());
            }
        }
    }

    private void exportTo(Uri uri) {
        try {
            byte[] save = SaveFiles.current(this);
            if (save == null) {
                report("There is no save yet to export.");
                return;
            }
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) {
                    throw new IOException("the file cannot be opened");
                }
                out.write(save);
            }
            report("Exported to " + displayName(uri) + ".");
        } catch (IOException | SecurityException e) {
            Log.e(TAG, "export failed", e);
            report("Export failed: " + e.getMessage());
        }
    }

    /** Checks the file is a save, then asks before replacing the current one. */
    private void confirmImport(byte[] data, String name) {
        try {
            SaveFiles.check(data);
        } catch (SaveFiles.NotASaveException e) {
            report(e.getMessage());
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Replace your save?")
                .setMessage("Your save will be replaced with " + name
                        + ".\n\nYour current save is kept as a backup, so IMPORT SAVE can bring it back.")
                .setPositiveButton("Replace", (dialog, which) -> {
                    try {
                        SaveFiles.replace(this, data);
                        report("Imported " + name + ".");
                    } catch (IOException | SaveFiles.NotASaveException e) {
                        Log.e(TAG, "import failed", e);
                        report("Import failed: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME },
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getString(0);
            }
        } catch (RuntimeException e) {
            // Fall through to a plain name.
        }
        return "the chosen file";
    }

    /** Says what happened under the save buttons, and in a toast in case the cursor has moved. */
    private void report(String message) {
        Log.i(TAG, message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        if (view != null) {
            view.showSaveMessage(message);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // The file picker and dialogs can bring the system bars back.
        if (hasFocus && view != null) {
            hideSystemBars();
            view.requestFocus();
        }
    }

    private void launchGame() {
        startActivity(new Intent(this, HeartSoulActivity.class));
        overridePendingTransition(0, 0);
        finish();
    }

    private String versionName() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
}
