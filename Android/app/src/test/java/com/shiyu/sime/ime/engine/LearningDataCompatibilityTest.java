package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Regression tests for learning-store persistence, legacy migration and bounded workloads. */
public class LearningDataCompatibilityTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sentenceStoreLoadsLegacyRowsAndSkipsDamagedRows() throws Exception {
        File file = new File(temp.getRoot(), "learned_sentences.txt");
        try (FileWriter w = new FileWriter(file)) {
            w.write("S\tT9\t9826\tyuan%27yin\t%E5%8E%9F%E5%9B%A0\t3,12345\n");
            w.write("damaged\trow\n");
            w.write("S\tT9\tbad%ZZ\tying\t%E5%BA%94%E8%AF%A5\t2,12346\n");
        }
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        List<LearnedSentenceStore.Entry> found = store.find("T9", "9826");
        assertEquals(1, found.size());
        assertEquals("原因", found.get(0).text);
        assertEquals(3, found.get(0).uses);
        assertEquals(12345L, found.get(0).updatedAt);
    }

    @Test public void contextualStoreMigratesLegacyRightContextAndKeepsGoodRows() throws Exception {
        File file = new File(temp.getRoot(), "context.txt");
        try (FileWriter w = new FileWriter(file)) {
            w.write("C\t ying \t%E5%BA%94%E8%AF%A5\t11,22\t\t31\t2\t12345\n");
            w.write("C\tying\tbad%ZZ\t11\t\t\t2\t12346\n");
            w.write("C\tying\t%E5%BA%94%E5%BD%93\t11,22\t\t32\t3\t12347\n");
        }
        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        assertEquals(2, memory.entries().size());
        for (ContextualSelectionMemory.Entry e : memory.entries()) {
            assertEquals(0, e.rightContext.length);
            assertEquals(0, e.targetTokenIds.length);
        }
        ContextualSelectionMemory reloaded = new ContextualSelectionMemory(file);
        assertEquals(2, reloaded.entries().size());
    }

    @Test public void contextualStoreCapsLegacyFileAtThreeThousandEntries() throws Exception {
        File file = new File(temp.getRoot(), "large-context.txt");
        try (FileWriter w = new FileWriter(file)) {
            for (int i = 0; i < 3050; i++) {
                w.write("C\tying\t" + enc("词" + i) + "\t" + i
                        + "\t\t\t2\t" + (1000L + i) + "\n");
            }
        }
        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        assertEquals(3000, memory.entries().size());
    }

    @Test public void contextualRankingHandlesMaximumStoreAndCandidateBatch() throws Exception {
        File file = new File(temp.getRoot(), "stress-context.txt");
        try (FileWriter w = new FileWriter(file)) {
            for (int i = 0; i < 3000; i++) {
                String pinyin = i % 2 == 0 ? "ying" : "yuan";
                w.write("C\t" + pinyin + "\t" + enc("候选" + i)
                        + "\t11,22\t\t\t3\t" + System.currentTimeMillis() + "\n");
            }
        }
        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        List<DecodeResult> candidates = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            candidates.add(new DecodeResult("候选" + i, "ying", 1,
                    new int[0], i / 100f, 0, 0f));
        }
        long started = System.nanoTime();
        List<DecodeResult> ranked = memory.apply(candidates, new int[] {11, 22});
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertEquals(80, ranked.size());
        assertTrue("ranking must finish for a full store", elapsedMs < 5000L);
    }

    @Test public void sentenceImportBatchWritesOnlyWhenBatchEnds() throws Exception {
        File file = new File(temp.getRoot(), "sentence-batch.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.beginImportBatch();
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 2, 100L);
        store.mergeImported("T9", "9826", "yuan'yin", "原因是", 2, 101L);
        assertTrue(!file.exists());
        store.endImportBatch();
        assertTrue(file.isFile());
        assertEquals(2, new LearnedSentenceStore(file).entries().size());
    }

    @Test public void contextualImportBatchTrimsOnceAtTheEnd() throws Exception {
        File file = new File(temp.getRoot(), "context-batch.txt");
        ContextualSelectionMemory store = new ContextualSelectionMemory(file);
        store.beginImportBatch();
        for (int i = 0; i < 3010; i++) {
            store.mergeImported("ying", "候选" + i, new int[] {i}, new int[0],
                    new int[0], 2, 1000L + i);
        }
        assertTrue(!file.exists());
        store.endImportBatch();
        assertTrue(file.isFile());
        assertEquals(3000, new ContextualSelectionMemory(file).entries().size());
    }

    @Test public void sentenceStoreExportSnapshotAndReloadPreserveFields() throws Exception {
        File file = new File(temp.getRoot(), "sentences.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9", "9826", "yuan'yin", "原因\t成立");
        store.learn("T9", "9826", "yuan'yin", "原因\t成立");
        List<LearnedSentenceStore.Entry> snapshot = store.entries();
        assertEquals(1, snapshot.size());
        LearnedSentenceStore restored = new LearnedSentenceStore(file);
        assertEquals(1, restored.entries().size());
        assertEquals("原因\t成立", restored.entries().get(0).text);
        assertEquals(2, restored.entries().get(0).uses);
        assertTrue(Files.size(file.toPath()) > 0L);
    }


    @Test public void repeatedSentenceBackupImportDoesNotInflateUses() throws Exception {
        File file = new File(temp.getRoot(), "sentence-idempotent.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 7, 100L);
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 7, 100L);
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 5, 90L);
        assertEquals(7, store.entries().get(0).uses);
        assertEquals(100L, store.entries().get(0).updatedAt);
    }

    @Test public void sentenceBackupMergeKeepsIndependentEntriesAndNewerEvidence() throws Exception {
        File file = new File(temp.getRoot(), "sentence-cross-device.txt");
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 4, 100L);
        store.mergeImported("T9", "9826", "yuan'yin", "原因", 9, 200L);
        store.mergeImported("T9", "9826", "yuan'yin", "原因是", 3, 150L);
        assertEquals(2, store.entries().size());
        for (LearnedSentenceStore.Entry e : store.entries()) {
            if (e.text.equals("原因")) {
                assertEquals(9, e.uses);
                assertEquals(200L, e.updatedAt);
            }
        }
    }

    @Test public void repeatedContextBackupImportDoesNotInflateUses() throws Exception {
        File file = new File(temp.getRoot(), "context-idempotent.txt");
        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        memory.mergeImported("ying", "应该", new int[] {11, 22}, new int[0],
                new int[0], 6, 100L);
        memory.mergeImported("ying", "应该", new int[] {11, 22}, new int[0],
                new int[0], 6, 100L);
        memory.mergeImported("ying", "应该", new int[] {11, 22}, new int[0],
                new int[0], 4, 90L);
        assertEquals(1, memory.entries().size());
        assertEquals(6, memory.entries().get(0).uses);
    }

    @Test public void conflictingContextImportsKeepStrongerChoiceRegardlessOfOrder() throws Exception {
        File firstFile = new File(temp.getRoot(), "context-merge-a.txt");
        ContextualSelectionMemory first = new ContextualSelectionMemory(firstFile);
        first.mergeImported("ying", "应当", new int[] {11}, new int[0],
                new int[0], 3, 100L);
        first.mergeImported("ying", "应该", new int[] {11}, new int[0],
                new int[0], 5, 90L);

        File secondFile = new File(temp.getRoot(), "context-merge-b.txt");
        ContextualSelectionMemory second = new ContextualSelectionMemory(secondFile);
        second.mergeImported("ying", "应该", new int[] {11}, new int[0],
                new int[0], 5, 90L);
        second.mergeImported("ying", "应当", new int[] {11}, new int[0],
                new int[0], 3, 100L);
        assertEquals(first.entries().get(0).text, second.entries().get(0).text);
        assertEquals("应该", first.entries().get(0).text);
    }


    @Test public void mergeChoosesOneCompleteConfidenceSnapshot() throws Exception {
        File sentenceFile = new File(temp.getRoot(), "sentence-snapshot.txt");
        LearnedSentenceStore sentences = new LearnedSentenceStore(sentenceFile);
        long now = System.currentTimeMillis();
        long stale = now - 2L * LearningWeight.HALF_LIFE_MS;
        sentences.mergeImported("T9", "9826", "yuan'yin", "原因", 8, stale);
        sentences.mergeImported("T9", "9826", "yuan'yin", "原因", 4, now);
        assertEquals(4, sentences.entries().get(0).uses);
        assertEquals(now, sentences.entries().get(0).updatedAt);

        File contextFile = new File(temp.getRoot(), "context-snapshot.txt");
        ContextualSelectionMemory contexts = new ContextualSelectionMemory(contextFile);
        contexts.mergeImported("ying", "应该", new int[] {11}, new int[0],
                new int[0], 8, stale);
        contexts.mergeImported("ying", "应该", new int[] {11}, new int[0],
                new int[0], 4, now);
        assertEquals(4, contexts.entries().get(0).uses);
        assertEquals(now, contexts.entries().get(0).updatedAt);
    }

    @Test public void atomicLearningWriteReplacesExistingFile() throws Exception {
        File file = new File(temp.getRoot(), "atomic-learning.txt");
        Files.write(file.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        assertTrue(LearningFileIO.writeAtomically(file, "new"));
        assertEquals("new", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        assertTrue(!new File(file.getPath() + ".bak").exists());
        assertTrue(!new File(file.getPath() + ".tmp").exists());
    }

    @Test public void recoveryRestoresBackupWhenInterruptedBeforeReplacement() throws Exception {
        File file = new File(temp.getRoot(), "recover-learning.txt");
        File backup = new File(file.getPath() + ".bak");
        File partial = new File(file.getPath() + ".tmp");
        Files.write(backup.toPath(), "last-good".getBytes(StandardCharsets.UTF_8));
        Files.write(partial.toPath(), "partial-new".getBytes(StandardCharsets.UTF_8));
        LearningFileIO.recover(file);
        assertEquals("last-good", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        assertTrue(!backup.exists());
        assertTrue(!partial.exists());
    }

    @Test public void recoveryKeepsCommittedFileAndRemovesStaleBackup() throws Exception {
        File file = new File(temp.getRoot(), "committed-learning.txt");
        File backup = new File(file.getPath() + ".bak");
        Files.write(file.toPath(), "committed".getBytes(StandardCharsets.UTF_8));
        Files.write(backup.toPath(), "previous".getBytes(StandardCharsets.UTF_8));
        LearningFileIO.recover(file);
        assertEquals("committed", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        assertTrue(!backup.exists());
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }
}
