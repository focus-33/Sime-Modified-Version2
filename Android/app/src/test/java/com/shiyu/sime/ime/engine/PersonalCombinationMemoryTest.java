package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PersonalCombinationMemoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void rejectionIsExactPersistentAndRemovedWithItsPersonalEntry() throws Exception {
        File file = new File(temp.newFolder(), "personal_combination_memory.txt");
        PersonalCombinationMemory memory = new PersonalCombinationMemory(file);
        String pinyin = "ji'chi'de'huo'che";
        memory.reject("jichidehuoche", "ji'chi", "屐齿");

        assertTrue(memory.isRejected("jichidehuoche", "ji'chi", "屐齿"));
        assertFalse(memory.isRejected("jichidehuoche", "ji'chi", "疾驰"));
        assertFalse(memory.isRejected("jichidehuoche", "ji'chi'de'huo'cha", "屐齿"));
        assertFalse(memory.isRejected("jichidehuo", "ji'chi", "屐齿"));

        PersonalCombinationMemory reloaded = new PersonalCombinationMemory(file);
        assertTrue(reloaded.isRejected("jichidehuoche", pinyin, "屐齿的火车"));
        assertEquals(1, reloaded.removeInvolving("屐齿", "jichi"));
        assertFalse(reloaded.isRejected("jichidehuoche", pinyin, "屐齿的火车"));
    }
}
