package com.heartsoul.recomp;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The save and its backups, for EXPORT SAVE and IMPORT SAVE on the start
 * screen. The game (src/platform/sdl2.c) keeps them in the app's external
 * files folder: pokeemerald.sav, and the last few saves in
 * backups/pokeemerald-1.sav (the newest) to pokeemerald-5.sav. These names
 * and the way a file is written must stay the same as there.
 *
 * Only used while the game is not running, so nothing else has the files open.
 */
final class SaveFiles {
    /** A save is the GBA's 128 KiB of flash. */
    static final int SAVE_SIZE = 131072;
    static final int BACKUP_COUNT = 5;

    private static final String SAVE_NAME = "pokeemerald.sav";
    private static final String BACKUP_DIR = "backups";
    private static final int SECTOR_SIZE = 0x1000;
    private static final int SIGNATURE_OFFSET = 0xFF8;
    private static final int SIGNATURE = 0x08012025;

    private SaveFiles() {}

    /** Thrown when a file is not a save; the message says why, for the player. */
    static final class NotASaveException extends Exception {
        NotASaveException(String message) {
            super(message);
        }
    }

    private static File folder(Context context) throws IOException {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) {
            throw new IOException("The app's storage is not available.");
        }
        return dir;
    }

    static File save(Context context) throws IOException {
        return new File(folder(context), SAVE_NAME);
    }

    private static File backup(Context context, int number) throws IOException {
        return new File(new File(folder(context), BACKUP_DIR), "pokeemerald-" + number + ".sav");
    }

    /** The backups there are, newest first. */
    static List<File> backups(Context context) {
        List<File> list = new ArrayList<>();
        try {
            for (int i = 1; i <= BACKUP_COUNT; i++) {
                File file = backup(context, i);
                if (file.isFile() && file.length() == SAVE_SIZE) {
                    list.add(file);
                }
            }
        } catch (IOException e) {
            // No storage: no backups.
        }
        return list;
    }

    /** Reads at most one byte more than a save, so a bigger file shows up as too big. */
    static byte[] read(InputStream in) throws IOException {
        byte[] buffer = new byte[SAVE_SIZE + 1];
        int length = 0;
        while (length < buffer.length) {
            int n = in.read(buffer, length, buffer.length - length);
            if (n < 0) {
                break;
            }
            length += n;
        }
        byte[] data = new byte[length];
        System.arraycopy(buffer, 0, data, 0, length);
        return data;
    }

    static byte[] read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return read(in);
        }
    }

    /** The current save, or null if there is none with anything in it. */
    static byte[] current(Context context) throws IOException {
        File file = save(context);
        if (!file.isFile()) {
            return null;
        }
        byte[] data = read(file);
        return data.length == SAVE_SIZE && hasData(data) ? data : null;
    }

    /** At least one sector carries the game's save signature. */
    static boolean hasData(byte[] data) {
        for (int i = 0; i + SECTOR_SIZE <= data.length; i += SECTOR_SIZE) {
            int at = i + SIGNATURE_OFFSET;
            int signature = (data[at] & 0xFF) | (data[at + 1] & 0xFF) << 8
                    | (data[at + 2] & 0xFF) << 16 | (data[at + 3] & 0xFF) << 24;
            if (signature == SIGNATURE) {
                return true;
            }
        }
        return false;
    }

    static void check(byte[] data) throws NotASaveException {
        if (data.length != SAVE_SIZE) {
            throw new NotASaveException("That file is not a save: it should be 128 KB.");
        }
        if (!hasData(data)) {
            throw new NotASaveException("That file is the right size but has no save in it.");
        }
    }

    /**
     * Makes data the save. The current save goes into the backups first, as
     * the game does when it saves, so an import can be undone from IMPORT SAVE.
     */
    static void replace(Context context, byte[] data) throws IOException, NotASaveException {
        check(data);
        byte[] old = current(context);
        if (old != null) {
            pushBackup(context, old);
        }
        write(save(context), data);
    }

    private static void pushBackup(Context context, byte[] data) throws IOException {
        File dir = backup(context, 1).getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Cannot make the backups folder.");
        }
        File newest = backup(context, 1);
        if (newest.isFile() && Arrays.equals(read(newest), data)) {
            return;
        }
        File oldest = backup(context, BACKUP_COUNT);
        if (oldest.exists() && !oldest.delete()) {
            throw new IOException("Cannot make room for a backup.");
        }
        for (int i = BACKUP_COUNT - 1; i >= 1; i--) {
            File from = backup(context, i);
            if (from.exists() && !from.renameTo(backup(context, i + 1))) {
                throw new IOException("Cannot move the backups along.");
            }
        }
        write(newest, data);
    }

    /** As WriteSaveTo in sdl2.c: to a .tmp file, onto the disk, then renamed over. */
    private static void write(File file, byte[] data) throws IOException {
        File temp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(data);
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (!temp.renameTo(file)) {
            temp.delete();
            throw new IOException("Cannot replace " + file.getName() + ".");
        }
    }
}
