package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class ContextualSelectionMemoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void exactLeftContextPromotesTheManuallySelectedCandidate() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", "ying", 0.20f),
                candidate("应该", "ying", 0.15f)), new int[] {11, 22});

        assertEquals("应该", ranked.get(0).text);
        assertTrue(ranked.get(0).score <= 0.15f + 0.1801f);
    }


    @Test public void oneOffContextualChoiceDoesNotChangeCandidateOrder() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", "ying", 0.20f),
                candidate("应该", "ying", 0.19f)), new int[] {11, 22});
        assertEquals("应当", ranked.get(0).text);
    }

    @Test public void unrelatedContextDoesNotOverrideDecoderRanking() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", "ying", 1.0f),
                candidate("应该", "ying", 0.2f)), new int[] {33, 44});

        assertEquals("应当", ranked.get(0).text);
    }

    @Test public void latestManualChoiceReplacesConflictingChoiceInSameContext() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应当", new int[] {11, 22});
        memory.learn("ying", "应当", new int[] {11, 22});

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应该", "ying", 0.2f),
                candidate("应当", "ying", 0.2f)), new int[] {11, 22});

        assertEquals("应当", ranked.get(0).text);
        assertNotEquals("应该", ranked.get(0).text);
    }

    @Test public void learnedContextSurvivesReload() {
        File file = new File(temp.getRoot(), "context.txt");
        ContextualSelectionMemory first = new ContextualSelectionMemory(file);
        first.learn("yuan'ying", "原因", new int[] {101, 202});
        first.learn("yuan'ying", "原因", new int[] {101, 202});
        first.learn("yuan'ying", "原因", new int[] {101, 202});

        ContextualSelectionMemory reloaded = new ContextualSelectionMemory(file);
        List<DecodeResult> ranked = reloaded.apply(Arrays.asList(
                candidate("原型", "yuan'ying", 0.10f),
                candidate("原因", "yuan'ying", 0.05f)), new int[] {101, 202});

        assertEquals("原因", ranked.get(0).text);
    }



    @Test public void rightContextDoesNotSplitLeftContextEvidence() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22}, new int[0], new int[] {31});
        memory.learn("ying", "应该", new int[] {11, 22}, new int[0], new int[] {32});
        assertEquals(1, memory.entries().size());
        assertEquals(2, memory.entries().get(0).uses);
        assertEquals(0, memory.entries().get(0).rightContext.length);
    }

    @Test public void indexedSelectionsAreNotStoredInContextualMemory() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("yuan'yin", "原因", new int[0],
                new int[] {100}, new int[] {200});

        assertTrue(memory.entries().isEmpty());
    }

    @Test public void globalPreferenceIsOnlyAWeakNudgeWithoutMatchingContext() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[0]);

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", "ying", 1.0f),
                candidate("应该", "ying", 0.9f)), new int[] {9, 8});

        assertEquals("应当", ranked.get(0).text);
    }


    @Test public void indexedDecoderCandidateIsNeverAdjusted() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});
        DecodeResult indexed = new DecodeResult("应该", "ying", 1,
                new int[] {77}, 0.10f);
        List<DecodeResult> ranked = memory.apply(Arrays.asList(indexed), new int[] {11, 22});
        assertEquals(0.10f, ranked.get(0).score, 0.0001f);
    }


    @Test public void migratesLegacyRightContextAndDropsIndexedRecords() throws Exception {
        File file = new File(temp.getRoot(), "legacy-context.txt");
        String pinyin = URLEncoder.encode("ying", "UTF-8");
        String text = URLEncoder.encode("应当", "UTF-8");
        String indexedText = URLEncoder.encode("应该", "UTF-8");
        String records = "C\t" + pinyin + "\t" + text
                + "\t11,22\t\t31\t1\t1000\n"
                + "C\t" + pinyin + "\t" + text
                + "\t11,22\t\t32\t1\t2000\n"
                + "C\t" + pinyin + "\t" + indexedText
                + "\t11,22\t77\t33\t99\t3000\n";
        Files.write(file.toPath(), records.getBytes(StandardCharsets.UTF_8));

        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        assertEquals(1, memory.entries().size());
        assertEquals("应当", memory.entries().get(0).text);
        assertEquals(2, memory.entries().get(0).uses);
        assertEquals(0, memory.entries().get(0).rightContext.length);
    }

    private static DecodeResult candidate(String text, String units, float score) {
        return new DecodeResult(text, units, units.length(), new int[0], score);
    }
}
