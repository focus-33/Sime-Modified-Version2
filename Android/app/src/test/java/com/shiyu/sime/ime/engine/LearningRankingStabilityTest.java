package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Regression tests for ranking stability across the Java learning signals. */
public class LearningRankingStabilityTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static DecodeResult candidate(String text, float score) {
        return new DecodeResult(text, "ying", 4, new int[0], score);
    }

    @Test public void oneOffChoiceDoesNotChangeCandidateOrder() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "one-off.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", 0.20f), candidate("应该", 0.19f)),
                new int[] {11, 22});

        assertEquals("应当", ranked.get(0).text);
        assertEquals(0.19f, ranked.get(1).score, 0.0001f);
    }

    @Test public void repeatedChoiceRaisesCandidateGraduallyWithinTheSharedCap() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "repeated.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        float once = memory.apply(Arrays.asList(candidate("应该", 0f)),
                new int[] {11, 22}).get(0).score;
        memory.learn("ying", "应该", new int[] {11, 22});
        float twice = memory.apply(Arrays.asList(candidate("应该", 0f)),
                new int[] {11, 22}).get(0).score;
        memory.learn("ying", "应该", new int[] {11, 22});
        float thrice = memory.apply(Arrays.asList(candidate("应该", 0f)),
                new int[] {11, 22}).get(0).score;

        assertEquals(0f, once, 0.0001f);
        assertTrue(twice > once);
        assertTrue(thrice > twice);
        assertTrue(thrice <= LearningWeight.MAX_BOOST + 0.0001f);
    }

    @Test public void unrelatedContextDoesNotReceiveStrongContextualPromotion() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "context-isolation.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});

        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("应当", 0.30f), candidate("应该", 0.20f)),
                new int[] {33, 44});

        assertEquals("应当", ranked.get(0).text);
        assertEquals(0.20f, ranked.get(1).score, 0.0001f);
    }

    @Test public void nativeIndexedCandidateIsNeverDoubleBoosted() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "indexed.txt"));
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});
        memory.learn("ying", "应该", new int[] {11, 22});
        DecodeResult indexed = new DecodeResult("应该", "ying", 4,
                new int[] {7001}, 0.125f);

        List<DecodeResult> ranked = memory.apply(Arrays.asList(indexed),
                new int[] {11, 22});

        assertEquals(0.125f, ranked.get(0).score, 0.0001f);
        assertEquals(7001, ranked.get(0).tokenIds[0]);
    }

    @Test public void equalAdjustedScoresPreserveDecoderOrder() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "stable-tie.txt"));
        List<DecodeResult> ranked = memory.apply(Arrays.asList(
                candidate("甲", 0.5f), candidate("乙", 0.5f), candidate("丙", 0.5f)),
                new int[0]);

        assertEquals("甲", ranked.get(0).text);
        assertEquals("乙", ranked.get(1).text);
        assertEquals("丙", ranked.get(2).text);
    }

    @Test public void exactSentenceNeedsTwoConfirmationsAndKeepsLayoutIsolation() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "sentences.txt"));
        store.learn("T9", "98269464", "yuan'yin", "原因");
        assertTrue(store.find("T9", "98269464").isEmpty());
        assertTrue(store.find("QWERTY", "98269464").isEmpty());

        store.learn("T9", "98269464", "yuan'yin", "原因");
        assertEquals(1, store.find("T9", "98269464").size());
        assertEquals("原因", store.find("T9", "98269464").get(0).text);
    }

    @Test public void learnedSentenceEvidenceOrderingIsMonotonic() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "sentence-order.txt"));
        store.learn("T9", "111", "yi", "一");
        store.learn("T9", "111", "yi", "一");
        store.learn("T9", "111", "yi", "乙");
        store.learn("T9", "111", "yi", "乙");
        store.learn("T9", "111", "yi", "乙");

        List<LearnedSentenceStore.Entry> ranked = store.find("T9", "111");
        assertEquals(2, ranked.size());
        assertEquals("乙", ranked.get(0).text);
        assertEquals(3, ranked.get(0).uses);
        assertEquals("一", ranked.get(1).text);
        assertTrue(LearningWeight.boost(ranked.get(0).uses,
                ranked.get(0).updatedAt, System.currentTimeMillis())
                > LearningWeight.boost(ranked.get(1).uses,
                ranked.get(1).updatedAt, System.currentTimeMillis()));
    }
}
