package com.shiyu.sime.ime.engine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent per-T9-code selection boosts. The most recently selected word
 * is placed first; previously selected words follow by accumulated boost.
 */
public final class RepeatedCandidateMemory {
    private static final class Entry {
        final String code;
        final String text;
        final int score;
        final long updatedAt;
        Entry(String code, String text, int score, long updatedAt) {
            this.code = code;
            this.text = text;
            this.score = score;
            this.updatedAt = updatedAt;
        }
    }

    private final File file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, String> lastSelected = new LinkedHashMap<>();

    public RepeatedCandidateMemory(File file) {
        this.file = file;
        load();
    }

    /** Every explicit selection adds one point and becomes the current first choice. */
    public synchronized boolean recordSelection(String code, String text) {
        String c = normalizeCode(code);
        if (c.isEmpty() || empty(text)) return false;
        String key = key(c, text);
        Entry old = entries.get(key);
        int score = old == null ? 1 : old.score + 1;
        entries.put(key, new Entry(c, text, score, System.currentTimeMillis()));
        lastSelected.put(c, text);
        trim();
        save();
        return true;
    }

    public synchronized String lastSelected(String code) {
        return lastSelected.get(normalizeCode(code));
    }

    /** Accumulated selection bonus; zero means the candidate has never been selected. */
    public synchronized int selectionScore(String code, String text) {
        Entry e = entries.get(key(normalizeCode(code), text));
        return e == null ? 0 : e.score;
    }

    /** Remove every preference attached to a personal-dictionary entry being deleted. */
    public synchronized void removeInvolving(String text) {
        if (empty(text)) return;
        boolean changed = false;
        Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (text.equals(it.next().getValue().text)) {
                it.remove();
                changed = true;
            }
        }
        Iterator<Map.Entry<String, String>> active = lastSelected.entrySet().iterator();
        while (active.hasNext()) {
            if (text.equals(active.next().getValue())) {
                active.remove();
                changed = true;
            }
        }
        if (changed) save();
    }

    public synchronized void clear() {
        entries.clear();
        lastSelected.clear();
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private void load() {
        if (file == null || !file.isFile()) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] p = line.split(String.valueOf((char) 9), -1);
                try {
                    if (p.length == 5 && "C".equals(p[0])) {
                        String code = dec(p[1]), text = dec(p[2]);
                        int score = Math.max(1, Integer.parseInt(p[3]));
                        long updated = Long.parseLong(p[4]);
                        if (!code.isEmpty() && !empty(text))
                            entries.put(key(code, text), new Entry(code, text, score, updated));
                    } else if (p.length == 3 && ("L".equals(p[0]) || "F".equals(p[0]))) {
                        String code = dec(p[1]), text = dec(p[2]);
                        if (!code.isEmpty() && !empty(text)) lastSelected.put(code, text);
                    }
                } catch (RuntimeException ignored) {
                    // Ignore malformed rows without losing valid records.
                }
            }
        } catch (Exception ignored) {
            entries.clear();
            lastSelected.clear();
        }
        trim();
    }

    private void save() {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return;
        File temp = new File(file.getPath() + ".tmp");
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(temp), StandardCharsets.UTF_8))) {
            for (Entry e : entries.values()) {
                writer.write("C" + (char) 9 + enc(e.code) + (char) 9 + enc(e.text) + (char) 9
                        + e.score + (char) 9 + e.updatedAt);
                writer.newLine();
            }
            for (Map.Entry<String, String> e : lastSelected.entrySet()) {
                writer.write("L" + (char) 9 + enc(e.getKey()) + (char) 9 + enc(e.getValue()));
                writer.newLine();
            }
        } catch (Exception ignored) {
            return;
        }
        if (temp.renameTo(file)) return;
        if (file.exists() && file.delete() && temp.renameTo(file)) return;
        try (FileInputStream in = new FileInputStream(temp);
             FileOutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        } catch (Exception ignored) {
            // In-memory learning remains active for this process.
        }
    }

    private void trim() {
        while (entries.size() > 3000) {
            String oldest = null;
            long time = Long.MAX_VALUE;
            for (Map.Entry<String, Entry> e : entries.entrySet()) {
                if (e.getValue().updatedAt < time) {
                    time = e.getValue().updatedAt;
                    oldest = e.getKey();
                }
            }
            if (oldest == null) break;
            Entry removed = entries.remove(oldest);
            if (removed != null && removed.text.equals(lastSelected.get(removed.code))) {
                boolean remains = false;
                for (Entry e : entries.values()) {
                    if (e.code.equals(removed.code) && e.text.equals(removed.text)) {
                        remains = true;
                        break;
                    }
                }
                if (!remains) lastSelected.remove(removed.code);
            }
        }
    }

    private static String normalizeCode(String code) {
        if (code == null) return "";
        StringBuilder out = new StringBuilder(code.length());
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c >= '2' && c <= '9') out.append(c);
        }
        return out.toString();
    }

    private static String key(String code, String text) {
        return code + Character.toString((char) 1) + (text == null ? "" : text);
    }

    private static boolean empty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    private static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }
}
