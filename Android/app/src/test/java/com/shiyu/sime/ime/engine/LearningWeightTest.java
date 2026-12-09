package com.shiyu.sime.ime.engine;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LearningWeightTest {
    @Test public void oneSelectionHasSmallBoundedInfluence() {
        float boost = LearningWeight.boost(1, 1_000_000L, 1_000_000L);
        assertEquals(0.03f, boost, 0.0001f);
    }

    @Test public void repeatedSelectionsIncreaseInfluenceGradually() {
        float one = LearningWeight.boost(1, 1_000_000L, 1_000_000L);
        float two = LearningWeight.boost(2, 1_000_000L, 1_000_000L);
        float five = LearningWeight.boost(5, 1_000_000L, 1_000_000L);
        assertTrue(two > one);
        assertTrue(five > two);
        assertTrue(five < LearningWeight.MAX_BOOST);
    }

    @Test public void evidenceDecaysByHalfLife() {
        long then = 1_000_000L;
        long later = then + LearningWeight.HALF_LIFE_MS;
        assertEquals(1.0f, LearningWeight.effectiveEvidence(2, then, later), 0.0001f);
    }

    @Test public void unknownLegacyTimestampDoesNotEraseEvidence() {
        assertEquals(3.0f, LearningWeight.effectiveEvidence(3, 0L, 10_000L), 0.0001f);
    }
}
