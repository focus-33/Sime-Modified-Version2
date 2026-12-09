package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Regression tests for long-term learning freshness and bounded storage. */
public class LearningLongTermQualityTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sentenceCapacityEvictionUsesDecayedEvidence() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "sentences.txt"));
        long now = System.currentTimeMillis();
        long stale = now - 10L * LearningWeight.HALF_LIFE_MS;
        store.beginImportBatch();
        for (int i = 0; i < 2000; i++) {
            store.mergeImported("T9", "old" + i, "ni'hao", "旧记录" + i, 1000, stale);
        }
        store.mergeImported("T9", "fresh-code", "ni'hao", "新记录", 2, now);
        store.endImportBatch();

        List<LearnedSentenceStore.Entry> all = store.entries();
        assertEquals(2000, all.size());
        assertTrue(all.stream().anyMatch(e -> e.code.equals("fresh-code")));
        assertFalse(all.stream().anyMatch(e -> e.code.equals("old0")));
    }

    @Test public void contextualCapacityEvictionUsesDecayedEvidence() {
        ContextualSelectionMemory memory = new ContextualSelectionMemory(
                new File(temp.getRoot(), "contexts.txt"));
        long now = System.currentTimeMillis();
        long stale = now - 10L * LearningWeight.HALF_LIFE_MS;
        memory.beginImportBatch();
        for (int i = 0; i < 3000; i++) {
            memory.mergeImported("py" + i, "旧记录" + i,
                    new int[]{i, i + 1}, new int[0], new int[0], 1000, stale);
        }
        memory.mergeImported("fresh-py", "新记录",
                new int[]{9001, 9002}, new int[0], new int[0], 2, now);
        memory.endImportBatch();

        List<ContextualSelectionMemory.Entry> all = memory.entries();
        assertEquals(3000, all.size());
        assertTrue(all.stream().anyMatch(e -> e.pinyin.equals("fresh-py")));
        assertFalse(all.stream().anyMatch(e -> e.pinyin.equals("py0")));
    }

    @Test public void staleContextEvidenceHasLessInfluenceThanFreshEvidence() {
        long now = System.currentTimeMillis();
        DecodeResult candidate = new DecodeResult("你好", "ni'hao", 5,
                new int[0], 0f);
        ContextualSelectionMemory stale = new ContextualSelectionMemory(
                new File(temp.getRoot(), "stale.txt"));
        stale.mergeImported("ni'hao", "你好", new int[]{11, 22},
                new int[0], new int[0], 2,
                now - 3L * LearningWeight.HALF_LIFE_MS);
        ContextualSelectionMemory fresh = new ContextualSelectionMemory(
                new File(temp.getRoot(), "fresh.txt"));
        fresh.mergeImported("ni'hao", "你好", new int[]{11, 22},
                new int[0], new int[0], 2, now);

        float staleScore = stale.apply(java.util.Collections.singletonList(candidate),
                new int[]{11, 22}).get(0).score;
        float freshScore = fresh.apply(java.util.Collections.singletonList(candidate),
                new int[]{11, 22}).get(0).score;
        assertTrue(freshScore > staleScore);
        assertTrue(staleScore > candidate.score);
    }
}
