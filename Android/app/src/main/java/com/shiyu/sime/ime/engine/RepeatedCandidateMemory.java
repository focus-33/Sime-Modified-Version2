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
 * Persistent per-T9-code selection evidence. A single pick is recorded but
 * has no ranking effect; repeated picks receive a bounded score that decays
 * with the shared learning half-life.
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

    /**
     * Bounded, time-decaying preference. One explicit selection is evidence
     * only and must not change candidate order; promotion begins after the
     * second confirmation, using the shared 180-day decay curve.
     */
    public synchronized float selectionScore(String code, String text) {
        Entry e = entries.get(key(normalizeCode(code), text));
        if (e == null || e.score < 2) return 0f;
        return LearningWeight.boost(e.score, e.updatedAt, System.currentTimeMillis());
    }

    /** Remove only the exact T9-code/text preference attached to a deleted entry. */
    public synchronized void removeInvolving(String code, String text) {
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty() || empty(text)) return;
        boolean changed = false;
        Entry removed = entries.remove(key(normalizedCode, text));
        if (removed != null) changed = true;
        if (text.equals(lastSelected.get(normalizedCode))) {
            lastSelected.remove(normalizedCode);
            changed = true;
        }
        if (changed) save();
    }

    public synchronized void clear() {
        LearningFileIO.flushPendingWrites();
        entries.clear();
        lastSelected.clear();
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private void load() {
        if (file == null) return;
        LearningFileIO.recover(file);
        if (!file.isFile()) return;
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
        StringBuilder data = new StringBuilder();
        for (Entry e : entries.values()) {
            data.append("C").append((char) 9).append(enc(e.code)).append((char) 9)
                    .append(enc(e.text)).append((char) 9).append(e.score).append((char) 9)
                    .append(e.updatedAt).append('\n');
        }
        for (Map.Entry<String, String> e : lastSelected.entrySet()) {
            data.append("L").append((char) 9).append(enc(e.getKey())).append((char) 9)
                    .append(enc(e.getValue())).append('\n');
        }
        LearningFileIO.writeAtomically(file, data.toString());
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
