package com.shiyu.sime.ime.engine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Small persistent counters for diagnosing the learning pipeline without logging typed text. */
public final class LearningDiagnostics {
    private static final Map<String, Long> COUNTERS = new LinkedHashMap<>();
    private static File file;
    private static String lastError = "";

    private LearningDiagnostics() {}

    public static synchronized void initialize(File target) {
        if (target == null) return;
        if (file != null && file.equals(target)) return;
        file = target;
        COUNTERS.clear();
        lastError = "";
        if (!file.isFile()) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int split = line.indexOf('=');
                if (split <= 0) continue;
                String key = line.substring(0, split);
                String value = line.substring(split + 1);
                if ("last_error".equals(key)) lastError = value;
                else {
                    try { COUNTERS.put(key, Long.parseLong(value)); }
                    catch (NumberFormatException ignored) { }
                }
            }
        } catch (IOException e) {
            lastError = "diagnostics_read:" + e.getClass().getSimpleName();
        }
    }

    public static synchronized void record(String event) {
        if (event == null || event.isEmpty()) return;
        Long old = COUNTERS.get(event);
        COUNTERS.put(event, old == null ? 1L : old + 1L);
        persist();
    }

    public static synchronized void error(String event, Throwable error) {
        record(event);
        lastError = event + ":" + (error == null ? "unknown" :
                error.getClass().getSimpleName() + ":" + safe(error.getMessage()));
        persist();
    }

    public static synchronized String snapshot() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Long> entry : COUNTERS.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        out.append("last_error=").append(lastError.isEmpty() ? "none" : lastError).append('\n');
        return out.toString();
    }

    private static void persist() {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        File temp = new File(file.getPath() + ".tmp");
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(temp), StandardCharsets.UTF_8))) {
            for (Map.Entry<String, Long> entry : COUNTERS.entrySet()) {
                writer.write(entry.getKey() + "=" + entry.getValue());
                writer.newLine();
            }
            writer.write("last_error=" + lastError);
            writer.newLine();
        } catch (IOException e) {
            lastError = "diagnostics_write:" + e.getClass().getSimpleName();
            return;
        }
        if (temp.renameTo(file)) return;
        try (FileInputStream in = new FileInputStream(temp);
             FileOutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) >= 0) out.write(buffer, 0, count);
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        } catch (IOException e) {
            lastError = "diagnostics_replace:" + e.getClass().getSimpleName();
        }
    }

    private static String safe(String value) {
        if (value == null) return "";
        return value.replace('=', ':').replace('\n', ' ').replace('\r', ' ');
    }
}
