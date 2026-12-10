package com.shiyu.sime.ime.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

public class PersonalWordEvidenceStoreTest {
    @Test
    public void evidenceDefaultsPersistsAndCanBeRemoved() throws Exception {
        File file = File.createTempFile("sime-personal-evidence", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();

        PersonalWordEvidenceStore store = new PersonalWordEvidenceStore(file);
        PersonalWordEvidenceStore.Entry initial = store.get("屐齿", "ji'chi");
        assertEquals(2.0f, initial.evidence, 0.0f);
        assertEquals(0.0f, initial.negative, 0.0f);

        store.recordPositive("屐齿", "jichi");
        store.recordNegative("屐齿", "ji'chi");
        PersonalWordEvidenceStore reloaded = new PersonalWordEvidenceStore(file);
        PersonalWordEvidenceStore.Entry learned = reloaded.get("屐齿", "ji chi");
        assertEquals(3.0f, learned.evidence, 0.0f);
        assertEquals(0.25f, learned.negative, 0.0f);

        for (int i = 0; i < 20; i++) reloaded.recordNegative("屐齿", "jichi");
        assertEquals(PersonalWordEvidenceStore.MAX_NEGATIVE,
                reloaded.get("屐齿", "jichi").negative, 0.0f);
        assertTrue(reloaded.remove("屐齿", "jichi"));
        assertFalse(reloaded.remove("屐齿", "jichi"));
        assertEquals(2.0f, reloaded.get("屐齿", "jichi").evidence, 0.0f);

        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
