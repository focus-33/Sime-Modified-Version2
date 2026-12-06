package com.shiyu.sime.ime.data;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class EmojiStoreTest {

    @Test
    public void parsesBundledEmojiGroupsInSourceOrder() throws Exception {
        String source =
                "# group: 表情\n😀\n😂\n" +
                "# group: 人物\n👋\n" +
                "# group: 符号\n❤️\n";
        Map<String, List<String>> groups = EmojiStore.parseGroups(
                new BufferedReader(new StringReader(source)));

        assertEquals(Arrays.asList("表情", "人物", "符号"),
                new ArrayList<>(groups.keySet()));
        assertEquals(Arrays.asList("😀", "😂"), groups.get("表情"));
        assertEquals(Arrays.asList("👋"), groups.get("人物"));
        assertEquals(Arrays.asList("❤️"), groups.get("符号"));
    }

    @Test
    public void ignoresBlankLinesAndDuplicateEmoji() throws Exception {
        String source = "# group: 表情\n😀\n\n😀\n# ignored comment\n😂\n";
        Map<String, List<String>> groups = EmojiStore.parseGroups(
                new BufferedReader(new StringReader(source)));

        assertEquals(Arrays.asList("😀", "😂"), groups.get("表情"));
        assertTrue(groups.get("表情").contains("😀"));
    }
}
