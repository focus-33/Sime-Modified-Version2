package com.shiyu.sime.ime.engine;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent positive/negative evidence for personal dictionary entries.
 *
 * <p>A new entry starts at E=2, N=0. Explicitly choosing a candidate that
 * contains the entry adds 1.0 positive evidence. Choosing a competing
 * candidate while the personal-word alternative was visible adds 0.25
 * negative evidence, capped at 3.0. Merely decoding or displaying a
 * candidate never changes its evidence.
 */
public final class PersonalWordEvidenceStore {
    public static final float INITIAL_EVIDENCE = 2.0f;
    public static final float INITIAL_NEGATIVE = 0.0f;
    public static final float POSITIVE_STEP = 1.0f;
    public static final float NEGATIVE_STEP = 0.25f;
    public static final float MAX_NEGATIVE = 3.0f;

    public static final class Entry {
        public final String text;
        public final String pinyin;
        public final float evidence;
        public final float negative;

        Entry(String text, String pinyin, float evidence, float negative) {
            this.text = text;
            this.pinyin = pinyin;
            this.evidence = evidence;
            this.negative = negative;
        }
    }

    private final File file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public PersonalWordEvidenceStore(File file) {
        this.file = file;
        load();
    }

    public synchronized Entry get(String text, String pinyin) {
        String normalized = normalize(pinyin);
        Entry entry = entries.get(key(text, normalized));
        return entry != null ? entry : new Entry(text, normalized,
                INITIAL_EVIDENCE, INITIAL_NEGATIVE);
    }

    public synchronized Entry recordPositive(String text, String pinyin) {
        Entry old = get(text, pinyin);
        Entry updated = new Entry(old.text, old.pinyin,
                old.evidence + POSITIVE_STEP, old.negative);
        entries.put(key(updated.text, updated.pinyin), updated);
        save();
        return updated;
    }

    public synchronized Entry recordNegative(String text, String pinyin) {
        Entry old = get(text, pinyin);
        Entry updated = new Entry(old.text, old.pinyin, old.evidence,
                Math.min(MAX_NEGATIVE, old.negative + NEGATIVE_STEP));
        entries.put(key(updated.text, updated.pinyin), updated);
        save();
        return updated;
    }

    /** Remove evidence only for the exact dictionary entry being deleted. */
    public synchronized boolean remove(String text, String pinyin) {
        boolean removed = entries.remove(key(text, normalize(pinyin))) != null;
        if (removed) save();
        return removed;
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    public synchronized void clear() {
        entries.clear();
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
                String[] parts = line.split("\\t", -1);
                if (parts.length != 4) continue;
                String pinyin = normalize(decode(parts[0]));
                String text = decode(parts[1]);
                if (pinyin.isEmpty() || text.isEmpty()) continue;
                float evidence = parse(parts[2], INITIAL_EVIDENCE);
                // Older builds persisted global negative evidence. Ignore it: a
                // choice in one context must not suppress this word everywhere.
                float negative = INITIAL_NEGATIVE;
                entries.put(key(text, pinyin),
                        new Entry(text, pinyin, Math.max(0f, evidence), negative));
            }
        } catch (IOException ignored) {
            entries.clear();
        }
    }

    private void save() {
        if (file == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return;
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(file, false), StandardCharsets.UTF_8))) {
            for (Entry entry : entries.values()) {
                writer.write(encode(entry.pinyin));
                writer.write('\t');
                writer.write(encode(entry.text));
                writer.write('\t');
                writer.write(Float.toString(entry.evidence));
                writer.write('\t');
                writer.write(Float.toString(entry.negative));
                writer.newLine();
            }
        } catch (IOException ignored) {
            // Keep the in-memory evidence; a later mutation can retry persistence.
        }
    }

    private static String key(String text, String pinyin) {
        return normalize(pinyin) + "\u0001" + (text == null ? "" : text);
    }

    private static String normalize(String pinyin) {
        return com.shiyu.sime.ime.data.QuickPhraseStore.normalizePinyin(pinyin);
    }

    private static float parse(String value, float fallback) {
        try {
            float parsed = Float.parseFloat(value);
            return Float.isNaN(parsed) || Float.isInfinite(parsed) ? fallback : parsed;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }
}
