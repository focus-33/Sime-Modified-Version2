package com.shiyu.sime.ime.data;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Simplified-to-traditional Chinese converter backed by a parallel vocab
 * file ({@code sime.ft.dict.txt}) where line {@code i} holds the traditional
 * form of token {@code i+1} (TokenID 1-based).
 */
public class TraditionalConverter {

    private volatile String[] table;
    private volatile File sourceFile;
    private final Object loadLock = new Object();
    private boolean loading;
    private final List<Runnable> loadCallbacks = new ArrayList<>();

    /** Configure the extracted asset location without reading it. */
    public void setSource(File ftDict) {
        sourceFile = ftDict;
    }

    /**
     * Load the table on demand. Calls made while a load is in progress are
     * coalesced; callbacks run after the load attempt finishes. The small
     * wait loop allows the native engine's background asset extraction to
     * finish without blocking the IME or decoder thread.
     */
    public void loadAsync(Runnable onLoaded) {
        boolean alreadyLoaded;
        synchronized (loadLock) {
            alreadyLoaded = table != null;
            if (!alreadyLoaded && onLoaded != null) loadCallbacks.add(onLoaded);
            if (!alreadyLoaded && loading) return;
            if (!alreadyLoaded) loading = true;
        }
        if (alreadyLoaded) {
            if (onLoaded != null) onLoaded.run();
            return;
        }
        Thread worker = new Thread(() -> {
            File file = sourceFile;
            for (int i = 0; i < 100 && (file == null || !file.exists()); i++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                file = sourceFile;
            }
            if (file != null && file.exists()) load(file);

            List<Runnable> callbacks;
            synchronized (loadLock) {
                loading = false;
                callbacks = new ArrayList<>(loadCallbacks);
                loadCallbacks.clear();
            }
            for (Runnable callback : callbacks) {
                try { callback.run(); } catch (RuntimeException ignored) { }
            }
        }, "sime-trad-table-load");
        worker.setDaemon(true);
        worker.start();
    }

    public boolean isLoaded() {
        return table != null;
    }

    public void load(File ftDict) {
        if (ftDict == null || !ftDict.exists()) return;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(ftDict), "UTF-8"))) {
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = br.readLine()) != null) {
                lines.add(line);
            }
            table = lines.toArray(new String[0]);
        } catch (Exception e) {
            // Silently fall back to no conversion.
        }
    }

    /**
     * Convert a decoded text string to traditional using per-token lookup.
     *
     * @param tokenIds token IDs from the decoder (1-based)
     * @param text     the simplified text to convert
     * @return traditional form, or the original text if no table is loaded
     */
    public String convert(int[] tokenIds, String text) {
        String[] t = table;
        if (t == null || tokenIds == null || tokenIds.length == 0) return text;
        StringBuilder sb = new StringBuilder();
        for (int id : tokenIds) {
            int idx = id - 1;
            if (idx >= 0 && idx < t.length) {
                sb.append(t[idx]);
            }
        }
        return sb.length() > 0 ? sb.toString() : text;
    }
}
