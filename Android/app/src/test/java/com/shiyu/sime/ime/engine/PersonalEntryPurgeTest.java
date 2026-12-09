package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PersonalEntryPurgeTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void matcherNeedsBothTextAndReading() {
        assertTrue(PersonalEntryMatcher.involves("应怜屐齿印苍苔",
                "ying'lian'ji'chi'yin'cang'tai", "屐齿", "jichi"));
        assertFalse(PersonalEntryMatcher.involves("应怜屐齿印苍苔",
                "ying'lian'ji'chi'yin'cang'tai", "屐齿", "qichi"));
        assertFalse(PersonalEntryMatcher.involves("机池", "ji'chi", "屐齿", "jichi"));
    }

    @Test public void deletingAnEntryForgetsSentencesBuiltFromIt() {
        LearnedSentenceStore store = new LearnedSentenceStore(new File(temp.getRoot(), "s.txt"));
        store.learn("t9", "94645426542449466", "ying'lian'ji'chi'yin", "应怜屐齿印");
        store.learn("t9", "64426", "ni'hao", "你好");
        store.learn("t9", "64426", "ni'hao", "你好");

        assertEquals(1, store.removeInvolving("屐齿", "jichi"));

        assertEquals(0, store.find("t9", "94645426542449466").size());
        assertEquals(1, store.find("t9", "64426").size());
        // The deletion is persisted.
        LearnedSentenceStore reloaded = new LearnedSentenceStore(new File(temp.getRoot(), "s.txt"));
        assertEquals(0, reloaded.find("t9", "94645426542449466").size());
        assertEquals(1, reloaded.find("t9", "64426").size());
    }

    @Test public void deletingAnEntryForgetsContextualChoicesAndRankingRules() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "c.txt"));
        memory.learn("jichi", "屐齿", new int[] {1, 2});
        memory.learn("nihao", "你好", new int[] {1, 2});
        assertEquals(1, memory.removeInvolving("屐齿", "jichi"));
        assertEquals(0, memory.removeInvolving("屐齿", "jichi"));

        CandidateTuning tuning = new CandidateTuning(new File(temp.getRoot(), "t.txt"));
        DecodeResult a = new DecodeResult("屐齿", "ji'chi", 5);
        DecodeResult b = new DecodeResult("机池", "ji'chi", 5);
        tuning.moveUp(Arrays.asList(b, a), 1);
        assertTrue(tuning.hasRules());
        tuning.removeRulesInvolving("屐齿", "jichi");
        assertFalse(tuning.hasRules());
    }
}
