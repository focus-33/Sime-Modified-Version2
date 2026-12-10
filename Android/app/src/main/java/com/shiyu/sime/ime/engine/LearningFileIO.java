package com.shiyu.sime.ime.engine;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Crash-recoverable replacement for small UTF-8 learning stores.
 * The previous file is retained as .bak until the new file is installed.
 */
public final class LearningFileIO {
    private LearningFileIO() {}

    private static final ThreadLocal<Boolean> DEFER_WRITES =
            ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Sime-Learning-IO");
        thread.setDaemon(true);
        return thread;
    });

    /** Run in-memory learning updates immediately while queueing their disk writes. */
    public static void runWithDeferredWrites(Runnable task) {
        boolean previous = DEFER_WRITES.get();
        DEFER_WRITES.set(Boolean.TRUE);
        try {
            task.run();
        } finally {
            DEFER_WRITES.set(previous);
        }
    }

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

    public static boolean writeAtomically(File file, String content) {
        if (file == null || content == null) return false;
        if (Boolean.TRUE.equals(DEFER_WRITES.get())) {
            final File target = file;
            final String snapshot = content;
            try {
                WRITER.execute(() -> writeAtomicallyNow(target, snapshot));
                return true;
            } catch (RuntimeException rejected) {
                return false;
            }
        }
        flushPendingWrites();
        return writeAtomicallyNow(file, content);
    }

    /** Wait until all queued learning snapshots have reached stable storage. */
    public static void flushPendingWrites() {
        CountDownLatch barrier = new CountDownLatch(1);
        try {
            WRITER.execute(barrier::countDown);
            barrier.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // The writer is shutting down; already queued work is best-effort.
        }
    }

    private static synchronized boolean writeAtomicallyNow(File file, String content) {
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
