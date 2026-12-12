package com.shiyu.sime.ime.engine;

import com.shiyu.sime.ime.InputState;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LearnedSentenceStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void persistsSentenceAndIncreasesItsUseCount() throws Exception {
        File file = new File(temp.newFolder(), "learned_sentences.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9", "98269464", "yuan'yin", "原因是");
        store.learn("T9", "98269464", "yuan'yin", "原因是");

        LearnedSentenceStore reloaded = new LearnedSentenceStore(file);
        List<LearnedSentenceStore.Entry> found = reloaded.find("T9", "98269464");
        assertEquals(1, found.size());
        assertEquals("原因是", found.get(0).text);
        assertEquals("yuan'yin", found.get(0).pinyin);
        assertEquals(2, found.get(0).uses);
    }

    @Test public void completedSentenceIsTopPriorityAfterOneSelectionAndPersists() throws Exception {
        File file = new File(temp.newFolder(), "completed_sentence_top.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learnCompletedSentence("T9", "5424464", "ji'chi'ni", "屐齿你");

        List<LearnedSentenceStore.Entry> found = store.find("T9", "5424464");
        assertEquals(1, found.size());
        assertEquals("屐齿你", found.get(0).text);
        assertTrue(found.get(0).topPriority);
        assertEquals(1, found.get(0).uses);

        LearnedSentenceStore restored = new LearnedSentenceStore(file);
        List<LearnedSentenceStore.Entry> restoredFound = restored.find("T9", "5424464");
        assertEquals(1, restoredFound.size());
        assertEquals("屐齿你", restoredFound.get(0).text);
        assertTrue(restoredFound.get(0).topPriority);
    }

    @Test public void keepsDifferentPinyinReadingsForTheSameT9CodeSeparate() throws Exception {
        File file = new File(temp.newFolder(), "learned_sentences.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9", "98269464", "yuan'ying", "原型");
        store.learn("T9", "98269464", "yuan'ying", "原型");
        store.learn("T9", "98269464", "yuan'yin", "原因");
        store.learn("T9", "98269464", "yuan'yin", "原因");

        List<LearnedSentenceStore.Entry> found = store.find("T9", "98269464");
        assertEquals(2, found.size());
        assertTrue(found.stream().anyMatch(e -> e.pinyin.equals("yuan'ying") && e.text.equals("原型")));
        assertTrue(found.stream().anyMatch(e -> e.pinyin.equals("yuan'yin") && e.text.equals("原因")));
    }


    @Test public void learnedPhraseIsAvailableAfterOneConfirmationForExactCodeAndPinyin() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "learned_sentences.txt"));
        store.learn("T9", "98269464", "yuan'yin", "原因");
        assertEquals(1, store.find("T9", "98269464").size());
        assertEquals(1, store.findByPinyin("T9", "yuanyin").size());

        store.learn("T9", "98269464", "yuan'yin", "原因");
        assertEquals(1, store.find("T9", "98269464").size());
        assertEquals(1, store.findByPinyin("T9", "yuanyin").size());
        assertFalse(store.find("T9", "98269465").stream()
                .anyMatch(e -> "原因".equals(e.text)));
    }

    @Test public void oneConfirmationIsEnoughForPrefixAndSuffixRecall() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "one_use_partial_recall.txt"));
        store.learn("T9", "244", "chi", "齿");

        assertEquals(1, store.findPrefixes("T9", "24455", 1, 3).size());
        assertEquals("齿", store.findPrefixes("T9", "24455", 1, 3).get(0).text);
        assertEquals(1, store.findSuffixes("T9", "55244", 1, 3).size());
        assertEquals("齿", store.findSuffixes("T9", "55244", 1, 3).get(0).text);
    }

    @Test public void findsOnlyLearnedCodesContainedInLongerInput() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "contained_codes.txt"));
        store.learn("T9", "244", "chi", "齿");
        store.learn("T9", "5424464", "ji'chi'ni", "屐齿你");
        store.learn("QWERTY", "244", "chi", "齿");

        List<LearnedSentenceStore.Entry> found =
                store.findContainedCodes("T9", "5424464");

        assertEquals(1, found.size());
        assertEquals("齿", found.get(0).text);
    }

    @Test public void containedCodeIndexPreservesOriginalEntryOrderAndDeduplicates() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "contained_code_order.txt"));
        store.mergeImported("T9", "464", "shi", "先加入", 1, 1L);
        store.mergeImported("T9", "244", "chi", "后加入", 1, 2L);
        store.mergeImported("T9", "44", "shi", "最后加入", 1, 3L);

        List<LearnedSentenceStore.Entry> found =
                store.findContainedCodes("T9", "464244");

        assertEquals(3, found.size());
        assertEquals("先加入", found.get(0).text);
        assertEquals("后加入", found.get(1).text);
        assertEquals("最后加入", found.get(2).text);
    }

    @Test public void restoresOriginalT9DigitsAfterSeveralSyllablePicks() {
        InputState state = new InputState();
        state.buffer = "98269464";
        state.applyLetterPick("9826", "yuan", false);
        state.applyLetterPick("9464", "ying", false);
        state.select("原因", "yuan'yin", 7);
        state.select("是", "shi", 2);

        assertEquals("98269464", LearnedSentenceStore.originalInputCode(state));
        assertEquals("yuan'yin'shi", LearnedSentenceStore.selectedPinyin(state));
    }
    @Test public void ranksSentenceMemoryByDecayedSharedConfidence() {
        LearnedSentenceStore store = new LearnedSentenceStore(
                new File(temp.getRoot(), "learned_sentences.txt"));
        long now = 10L * LearningWeight.HALF_LIFE_MS;
        store.mergeImported("T9", "98269464", "yuan'yin", "旧候选", 8,
                now - 4L * LearningWeight.HALF_LIFE_MS);
        store.mergeImported("T9", "98269464", "yuan'yin", "新候选", 2, now);
        List<LearnedSentenceStore.Entry> found = store.find("T9", "98269464");
        assertEquals(2, found.size());
        assertEquals("新候选", found.get(0).text);
    }

}
