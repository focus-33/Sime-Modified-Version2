package com.shiyu.sime.ime.data;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Persistent personal dictionary. Each entry stores the output phrase and
 * its user-defined full pinyin spelling. Legacy phrase-only entries remain
 * readable and can still be selected from the dictionary panel.
 */
public class QuickPhraseStore {
    private static final String PREFS_NAME = "sime_quick_phrases";
    private static final String KEY_COUNT = "count";
    private static final String KEY_PREFIX = "phrase_";
    private static final String KEY_PINYIN_PREFIX = "pinyin_";
    private static final String REMOVED_PREFS_NAME = "sime_quick_phrase_removed";
    private static final String KEY_REMOVED = "removed";

    public static final class Entry {
        public final String text;
        public final String pinyin;

        public Entry(String text, String pinyin) {
            this.text = text == null ? "" : text;
            this.pinyin = normalizePinyin(pinyin);
        }
    }

    private final SharedPreferences prefs;
    private final Context appContext;

    public QuickPhraseStore(Context context) {
        appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public List<Entry> getEntries() {
        int count = prefs.getInt(KEY_COUNT, 0);
        List<Entry> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String text = prefs.getString(KEY_PREFIX + i, null);
            if (text != null) {
                list.add(new Entry(text, prefs.getString(KEY_PINYIN_PREFIX + i, "")));
            }
        }
        return list;
    }

    /** Compatibility accessor for callers that only need displayed text. */
    public List<String> getAll() {
        List<String> list = new ArrayList<>();
        for (Entry entry : getEntries()) list.add(entry.text);
        return list;
    }

    public void add(String text) { add(text, ""); }

    public void add(String text, String pinyin) {
        List<Entry> all = getEntries();
        all.add(new Entry(text, pinyin));
        save(all);
    }

    public void updateAt(int index, String text) {
        List<Entry> all = getEntries();
        if (index >= 0 && index < all.size()) {
            Entry old = all.get(index);
            Entry fresh = new Entry(text, old.pinyin);
            all.set(index, fresh);
            save(all);
            if (!sameEntry(old, fresh)) markRemoved(old);
        }
    }

    public void updateAt(int index, String text, String pinyin) {
        List<Entry> all = getEntries();
        if (index >= 0 && index < all.size()) {
            Entry old = all.get(index);
            Entry fresh = new Entry(text, pinyin);
            all.set(index, fresh);
            save(all);
            if (!sameEntry(old, fresh)) markRemoved(old);
        }
    }

    public void removeAt(int index) {
        List<Entry> all = getEntries();
        if (index >= 0 && index < all.size()) {
            Entry old = all.remove(index);
            save(all);
            markRemoved(old);
        }
    }

    private static boolean sameEntry(Entry a, Entry b) {
        return a.text.equals(b.text) && a.pinyin.equals(b.pinyin);
    }

    /**
     * Deleted (or replaced) entries are remembered here until the input method
     * has cancelled what it learned from them; see {@link #drainRemoved()}.
     * Kept in a separate preferences file because {@link #save} clears the main one.
     */
    private void markRemoved(Entry entry) {
        if (entry == null || entry.text.isEmpty() || entry.pinyin.isEmpty()) return;
        SharedPreferences removedPrefs = removedPrefs();
        java.util.Set<String> set = new java.util.HashSet<>(
                removedPrefs.getStringSet(KEY_REMOVED, java.util.Collections.emptySet()));
        set.add(entry.pinyin + "\u0001" + entry.text);
        removedPrefs.edit().putStringSet(KEY_REMOVED, set).apply();
    }

    /** Entries removed since the last call; the pending list is cleared. */
    public List<Entry> drainRemoved() {
        SharedPreferences removedPrefs = removedPrefs();
        java.util.Set<String> set = removedPrefs.getStringSet(
                KEY_REMOVED, java.util.Collections.emptySet());
        List<Entry> list = new ArrayList<>();
        for (String item : set) {
            int sep = item.indexOf('\u0001');
            if (sep <= 0) continue;
            list.add(new Entry(item.substring(sep + 1), item.substring(0, sep)));
        }
        if (!set.isEmpty()) removedPrefs.edit().remove(KEY_REMOVED).apply();
        return list;
    }

    private SharedPreferences removedPrefs() {
        return appContext.getSharedPreferences(REMOVED_PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void save(List<Entry> list) {
        SharedPreferences.Editor ed = prefs.edit().clear();
        ed.putInt(KEY_COUNT, list.size());
        for (int i = 0; i < list.size(); i++) {
            ed.putString(KEY_PREFIX + i, list.get(i).text);
            ed.putString(KEY_PINYIN_PREFIX + i, list.get(i).pinyin);
        }
        ed.apply();
    }

    public static String normalizePinyin(String pinyin) {
        if (pinyin == null) return "";
        return pinyin.toLowerCase(java.util.Locale.ROOT)
                .replace("'", "").replace(" ", "").trim();
    }
}
