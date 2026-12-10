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
 * Remembers exact decoder combinations that the user rejected by choosing a
 * different candidate. A rejection is scoped to the complete input code,
 * pronunciation and output text; it never blocks the personal word globally.
 */
public final class PersonalCombinationMemory {
    private static final int MAX_ENTRIES = 2000;

    public static final class Entry {
        public final String code;
        public final String pinyin;
        public final String text;
        public final int uses;
        public final long updatedAt;

        Entry(String code, String pinyin, String text, int uses, long updatedAt) {
            this.code = code;
            this.pinyin = pinyin;
            this.text = text;
            this.uses = uses;
            this.updatedAt = updatedAt;
        }
    }

    private final File file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public PersonalCombinationMemory(File file) {
        this.file = file;
        load();
    }

    public synchronized void reject(String code, String pinyin, String text) {
        String c = normalizeCode(code);
        String p = normalizePinyin(pinyin);
        if (c.isEmpty() || p.isEmpty() || empty(text)) return;
        String key = key(c, p, text);
        Entry old = entries.get(key);
        entries.put(key, new Entry(c, p, text, old == null ? 1 : old.uses + 1,
                System.currentTimeMillis()));
        trim();
        save();
    }

    public synchronized boolean isRejected(String code, String pinyin, String text) {
        if (empty(text)) return false;
        return entries.containsKey(key(normalizeCode(code), normalizePinyin(pinyin), text));
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    /** Remove rejections that depended on a personal-dictionary entry being deleted. */
    public synchronized int removeInvolving(String entryText, String entryPinyin) {
        int removed = 0;
        java.util.Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (PersonalEntryMatcher.involves(
                    e.text, e.pinyin, entryText, entryPinyin)) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) save();
        return removed;
    }

    private static String normalizeCode(String code) {
        return code == null ? "" : code.replace("'", "").replace(" ", "")
                .toLowerCase(java.util.Locale.ROOT);
    }

    private static String normalizePinyin(String pinyin) {
        if (pinyin == null) return "";
        String value = pinyin.replace(" ", "").toLowerCase(java.util.Locale.ROOT);
        while (value.startsWith("'")) value = value.substring(1);
        while (value.endsWith("'")) value = value.substring(0, value.length() - 1);
        while (value.contains("''")) value = value.replace("''", "'");
        return value;
    }

    private static String key(String code, String pinyin, String text) {
        return code + '\u0000' + pinyin + '\u0000' + text;
    }

    private static boolean empty(String value) {
        return value == null || value.trim().isEmpty();
    }

    private void trim() {
        while (entries.size() > MAX_ENTRIES) {
            String oldestKey = null;
            long oldest = Long.MAX_VALUE;
            for (Map.Entry<String, Entry> item : entries.entrySet()) {
                if (item.getValue().updatedAt < oldest) {
                    oldest = item.getValue().updatedAt;
                    oldestKey = item.getKey();
                }
            }
            if (oldestKey == null) break;
            entries.remove(oldestKey);
        }
    }

    private void load() {
        if (file == null || !file.isFile()) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\\t", -1);
                if (fields.length != 6 || !"R".equals(fields[0])) continue;
                try {
                    String code = dec(fields[1]);
                    String pinyin = dec(fields[2]);
                    String text = dec(fields[3]);
                    int uses = Math.max(1, Integer.parseInt(fields[4]));
                    long updated = Long.parseLong(fields[5]);
                    Entry entry = new Entry(code, pinyin, text, uses, updated);
                    entries.put(key(code, pinyin, text), entry);
                } catch (RuntimeException ignored) {
                    // Ignore one malformed row; retain the rest of the file.
                }
            }
        } catch (IOException ignored) {
            // An unreadable file starts with an empty in-memory store.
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
            for (Entry entry : entries.values()) {
                writer.write("R\\t" + enc(entry.code) + "\\t" + enc(entry.pinyin)
                        + "\\t" + enc(entry.text) + "\\t" + entry.uses
                        + "\\t" + entry.updatedAt);
                writer.newLine();
            }
        } catch (IOException ignored) {
            return;
        }
        if (temp.renameTo(file)) return;
        if (file.exists() && file.delete() && temp.renameTo(file)) return;
        try (FileInputStream in = new FileInputStream(temp);
             FileOutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) >= 0) out.write(buffer, 0, count);
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        } catch (IOException ignored) {
            // Keep the in-memory correction active if persistence fails.
        }
    }

    private static String enc(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            return value;
        }
    }

    private static String dec(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            return value;
        }
    }
}
