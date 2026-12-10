package com.shiyu.sime.ime.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

public class RepeatedCandidateMemoryTest {
    @Test
    public void thirdLowerRankedSelectionPromotesAndPersistsPerInput() throws Exception {
        File file = File.createTempFile("sime-repeat-candidate", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        RepeatedCandidateMemory memory = new RepeatedCandidateMemory(file);

        assertFalse(memory.recordSelection("54244", "疾驰", true));
        assertFalse(memory.recordSelection("54244", "疾驰", true));
        assertEquals(2, memory.selectionCount("54244", "疾驰"));
        assertTrue(memory.recordSelection("54244", "疾驰", true));
        assertEquals("疾驰", memory.forcedFirst("54244"));

        // The promotion is isolated to this exact code.
        assertNull(memory.forcedFirst("544"));
        assertFalse(memory.recordSelection("54244", "屐齿", false));

        RepeatedCandidateMemory restored = new RepeatedCandidateMemory(file);
        assertEquals("疾驰", restored.forcedFirst("54244"));
        assertEquals(3, restored.selectionCount("54244", "疾驰"));

        // A different candidate takes over after its own third lower-ranked choice.
        restored.recordSelection("54244", "屐齿", true);
        restored.recordSelection("54244", "屐齿", true);
        assertTrue(restored.recordSelection("54244", "屐齿", true));
        assertEquals("屐齿", restored.forcedFirst("54244"));

        restored.removeInvolving("屐齿");
        assertNull(restored.forcedFirst("54244"));
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
