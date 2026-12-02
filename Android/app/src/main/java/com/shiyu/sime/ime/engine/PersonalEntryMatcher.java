package com.shiyu.sime.ime.engine;

/**
 * Decides whether a learned record (sentence, contextual choice, ranking rule)
 * involves a personal-dictionary entry, so it can be cancelled together with
 * the entry. A record involves an entry when its text contains the entry's
 * text and its pinyin contains the entry's reading (apostrophes ignored).
 */
public final class PersonalEntryMatcher {
    private PersonalEntryMatcher() {}

    public static boolean involves(String text, String pinyin,
                                   String entryText, String entryPinyin) {
        if (text == null || entryText == null || entryText.isEmpty()
                || entryPinyin == null || entryPinyin.isEmpty()) return false;
        if (!text.contains(entryText)) return false;
        return compact(pinyin).contains(compact(entryPinyin));
    }

    private static String compact(String pinyin) {
        if (pinyin == null) return "";
        return pinyin.toLowerCase(java.util.Locale.ROOT).replace("'", "").replace(" ", "");
    }
}
