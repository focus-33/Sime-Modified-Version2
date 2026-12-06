package com.shiyu.sime.ime.data;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Loads the bundled emoji catalogue and keeps a small local recent-use list. */
public final class EmojiStore {
    private static final String PREFS = "sime_emoji_store";
    private static final String KEY_RECENT = "recent";
    public static final int MAX_RECENT = 48;
    private static volatile Map<String, List<String>> cachedGroups;

    private EmojiStore() {}

    public static Map<String, List<String>> getGroups(Context context) {
        Map<String, List<String>> cached = cachedGroups;
        if (cached != null) return cached;
        synchronized (EmojiStore.class) {
            if (cachedGroups != null) return cachedGroups;
            cachedGroups = loadGroups(context);
            return cachedGroups;
        }
    }

    private static Map<String, List<String>> loadGroups(Context context) {
        try (InputStream in = context.getAssets().open("emoji.txt");
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return parseGroups(reader);
        } catch (IOException ignored) {
            // Keep the panel usable with an empty catalogue if the asset is missing.
            return Collections.emptyMap();
        }
    }

    static Map<String, List<String>> parseGroups(BufferedReader reader) throws IOException {
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        String currentGroup = null;
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("# group:")) {
                currentGroup = line.substring("# group:".length()).trim();
                if (!currentGroup.isEmpty() && !groups.containsKey(currentGroup)) {
                    groups.put(currentGroup, new ArrayList<>());
                }
                continue;
            }
            if (line.startsWith("#") || currentGroup == null) continue;
            groups.get(currentGroup).add(line);
        }

        LinkedHashMap<String, List<String>> immutable = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            immutable.put(entry.getKey(), Collections.unmodifiableList(
                    new ArrayList<>(new LinkedHashSet<>(entry.getValue()))));
        }
        return Collections.unmodifiableMap(immutable);
    }

    public static List<String> getRecent(Context context) {
        String raw = prefs(context).getString(KEY_RECENT, "");
        ArrayList<String> result = new ArrayList<>();
        if (!raw.isEmpty()) {
            for (String value : raw.split("\\n")) {
                if (!value.isEmpty() && !result.contains(value)) result.add(value);
                if (result.size() >= MAX_RECENT) break;
            }
        }
        if (result.isEmpty()) return getDefaultCommon();
        return result;
    }

    public static void recordUse(Context context, String emoji) {
        if (emoji == null || emoji.isEmpty()) return;
        ArrayList<String> recent = new ArrayList<>();
        recent.add(emoji);
        for (String value : getRecent(context)) {
            if (!emoji.equals(value) && recent.size() < MAX_RECENT) recent.add(value);
        }
        StringBuilder encoded = new StringBuilder();
        for (String value : recent) {
            if (encoded.length() > 0) encoded.append('\n');
            encoded.append(value);
        }
        prefs(context).edit().putString(KEY_RECENT, encoded.toString()).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static List<String> getDefaultCommon() {
        String[] values = {
                "😀", "😂", "🥰", "😍", "😊", "😭", "😅", "🤔",
                "👍", "❤️", "🙏", "🎉", "😎", "🥳", "😘", "🤗",
                "🤣", "😁", "🥺", "😡", "😴", "🙄", "😱", "💪",
                "👏", "💕", "🔥", "💯", "🤩", "😇", "😋", "😉"
        };
        ArrayList<String> result = new ArrayList<>();
        Collections.addAll(result, values);
        return result;
    }
}
