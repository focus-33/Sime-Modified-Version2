package com.shiyu.sime;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.assertEquals;

public class NativeLearningMergerTest {
    @Test public void identicalNativeBackupImportIsIdempotent() {
        List<String> backup = Arrays.asList("SIME_USER_SENTENCE_V4", "VOCAB abc",
                "1 2\\t你好", "", "3 4\\t世界", "");
        List<String> merged = NativeLearningMerger.merge(backup, backup);
        assertEquals(6, merged.size());
        assertEquals("1 2\\t你好", merged.get(2));
        assertEquals("3 4\\t世界", merged.get(4));
    }

    @Test public void repeatedSelectionsInsideBackupRemainRepeated() {
        List<String> backup = Arrays.asList("SIME_USER_SENTENCE_V4", "VOCAB abc",
                "1 2\\t你好", "", "1 2\\t你好", "");
        List<String> merged = NativeLearningMerger.merge(backup, backup);
        assertEquals(6, merged.size());
        assertEquals("1 2\\t你好", merged.get(2));
        assertEquals("1 2\\t你好", merged.get(4));
    }

    @Test public void newerNativeBackupAddsOnlyAdditionalOccurrences() {
        List<String> old = Arrays.asList("SIME_USER_SENTENCE_V4", "VOCAB abc",
                "1 2\\t你好", "");
        List<String> incoming = Arrays.asList("SIME_USER_SENTENCE_V4", "VOCAB abc",
                "1 2\\t你好", "", "1 2\\t你好", "", "5 6\\t再见", "");
        List<String> merged = NativeLearningMerger.merge(old, incoming);
        assertEquals(Arrays.asList("SIME_USER_SENTENCE_V4", "VOCAB abc",
                "1 2\\t你好", "", "1 2\\t你好", "", "5 6\\t再见", ""), merged);
    }
}
