package com.shiyu.sime.ime.engine;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Crash-recoverable replacement for small UTF-8 learning stores.
 * The previous file is retained as .bak until the new file is installed.
 */
public final class LearningFileIO {
    private LearningFileIO() {}

    public static synchronized void recover(File file) {
        if (file == null) return;
        File backup = new File(file.getPath() + ".bak");
        File temp = new File(file.getPath() + ".tmp");
        if (backup.exists()) {
            if (!file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backup.renameTo(file);
            } else {
                //noinspection ResultOfMethodCallIgnored
                backup.delete();
            }
        }
        if (temp.exists()) {
            // A temp file is never considered committed without a successful rename.
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        }
    }

    public static synchronized boolean writeAtomically(File file, String content) {
        if (file == null || content == null) return false;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        recover(file);
        File temp = new File(file.getPath() + ".tmp");
        File backup = new File(file.getPath() + ".bak");
        try (FileOutputStream out = new FileOutputStream(temp, false)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        } catch (IOException error) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return false;
        }

        boolean hadOriginal = file.exists();
        if (hadOriginal && !file.renameTo(backup)) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return false;
        }
        if (temp.renameTo(file)) {
            if (backup.exists()) {
                //noinspection ResultOfMethodCallIgnored
                backup.delete();
            }
            return true;
        }
        if (hadOriginal && backup.exists()) {
            //noinspection ResultOfMethodCallIgnored
            backup.renameTo(file);
        }
        return false;
    }
}
