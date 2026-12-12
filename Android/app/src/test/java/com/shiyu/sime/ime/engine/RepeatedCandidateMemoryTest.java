package com.shiyu.sime.ime.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

public class RepeatedCandidateMemoryTest {
    @Test
    public void everySelectionBecomesFirstAndPreviousChoicesKeepAccumulatedBoost() throws Exception {
        File file = File.createTempFile("sime-repeat-candidate", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        RepeatedCandidateMemory memory = new RepeatedCandidateMemory(file);

        assertTrue(memory.recordSelection("54244", "鸡翅"));
        assertEquals("鸡翅", memory.lastSelected("54244"));
        assertEquals(1, memory.selectionScore("54244", "鸡翅"));

        assertTrue(memory.recordSelection("54244", "疾驰"));
        assertEquals("疾驰", memory.lastSelected("54244"));
        assertEquals(1, memory.selectionScore("54244", "鸡翅"));
        assertEquals(1, memory.selectionScore("54244", "疾驰"));

        memory.recordSelection("54244", "鸡翅");
        memory.recordSelection("54244", "鸡翅");
        assertEquals("鸡翅", memory.lastSelected("54244"));
        assertEquals(3, memory.selectionScore("54244", "鸡翅"));
        assertEquals(1, memory.selectionScore("54244", "疾驰"));

        RepeatedCandidateMemory restored = new RepeatedCandidateMemory(file);
        assertEquals("鸡翅", restored.lastSelected("54244"));
        assertEquals(3, restored.selectionScore("54244", "鸡翅"));
        assertEquals(1, restored.selectionScore("54244", "疾驰"));
        assertNull(restored.lastSelected("544"));

        restored.recordSelection("74244", "鸡翅");
        restored.removeInvolving("54244", "鸡翅");
        assertNull(restored.lastSelected("54244"));
        assertEquals(0, restored.selectionScore("54244", "鸡翅"));
        assertEquals("鸡翅", restored.lastSelected("74244"));
        assertEquals(1, restored.selectionScore("74244", "鸡翅"));
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
