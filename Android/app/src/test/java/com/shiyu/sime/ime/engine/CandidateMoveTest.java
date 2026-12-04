package com.shiyu.sime.ime.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** [PD-V18] Drag-and-drop ordering rules. */
public class CandidateMoveTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static List<DecodeResult> list(String... texts) {
        List<DecodeResult> out = new ArrayList<>();
        for (String t : texts) out.add(new DecodeResult(t, "x", 1));
        return out;
    }

    private static String order(List<DecodeResult> l) {
        StringBuilder sb = new StringBuilder();
        for (DecodeResult r : l) sb.append(r.text);
        return sb.toString();
    }

    @Test public void movingBackwardPutsTheCandidateAtTheTargetPosition() throws Exception {
        CandidateTuning t = new CandidateTuning(new File(temp.getRoot(), "t.txt"));
        List<DecodeResult> view = list("a", "b", "c", "d");
        t.moveTo(view, 3, 1);
        assertEquals("adbc", order(t.apply(view)));
    }

    @Test public void movingForwardPutsTheCandidateAtTheTargetPosition() throws Exception {
        CandidateTuning t = new CandidateTuning(new File(temp.getRoot(), "t.txt"));
        List<DecodeResult> view = list("a", "b", "c", "d");
        t.moveTo(view, 0, 2);
        assertEquals("bcad", order(t.apply(view)));
        t.moveTo(list("b", "c", "a", "d"), 2, 3);
        assertEquals("bcda", order(t.apply(list("a", "b", "c", "d"))));
    }

    @Test public void movingToTheSamePositionChangesNothing() throws Exception {
        CandidateTuning t = new CandidateTuning(new File(temp.getRoot(), "t.txt"));
        t.moveTo(list("a", "b"), 1, 1);
        assertEquals(false, t.hasRules());
    }
}
