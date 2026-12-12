package com.shiyu.sime.ime.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

public class RepeatedCandidateMemoryTest {
    @Test
    public void oneSelectionHasNoRankingEffectAndRepeatedSelectionsGainDecayingBoost() throws Exception {
        File file = File.createTempFile("sime-repeat-candidate", ".txt");
        // The first pick from position five or later jumps directly to fifth place.
        File promotionFile = File.createTempFile("sime-tail-promotion", ".txt");
        //noinspection ResultOfMethodCallIgnored
        promotionFile.delete();
        RepeatedCandidateMemory promotion = new RepeatedCandidateMemory(promotionFile);
        java.util.List<DecodeResult> ranked = new java.util.ArrayList<>();
        for (int i = 0; i < 7; i++) ranked.add(new DecodeResult("词" + i, "ci", 1));
        promotion.recordSelection("2424", "词5", 5);
        promotion.applyPromotions("2424", ranked);
        assertEquals("词0", ranked.get(0).text);
        assertEquals("词1", ranked.get(1).text);
        assertEquals("词2", ranked.get(2).text);
        assertEquals("词3", ranked.get(3).text);
        assertEquals("词5", ranked.get(4).text);
        assertEquals("词4", ranked.get(5).text);
        assertEquals("词6", ranked.get(6).text);
        // Re-selecting an automatically promoted tail candidate does not advance it again.
        promotion.recordSelection("2424", "词5", 4);
        ranked.clear();
        for (int i = 0; i < 7; i++) ranked.add(new DecodeResult("词" + i, "ci", 1));
        promotion.applyPromotions("2424", ranked);
        assertEquals("词5", ranked.get(4).text);
        // A different tail candidate also jumps to fifth, preserving tail order.
        promotion.recordSelection("2424", "词6", 6);
        ranked.clear();
        for (int i = 0; i < 7; i++) ranked.add(new DecodeResult("词" + i, "ci", 1));
        promotion.applyPromotions("2424", ranked);
        assertEquals("词0", ranked.get(0).text);
        assertEquals("词1", ranked.get(1).text);
        assertEquals("词2", ranked.get(2).text);
        assertEquals("词3", ranked.get(3).text);
        assertEquals("词6", ranked.get(4).text);
        assertEquals("词5", ranked.get(5).text);
        // Positions two through four still advance one place per selection.
        java.util.List<DecodeResult> advancing = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) advancing.add(new DecodeResult("项" + i, "xiang", 1));
        promotion.recordSelection("3333", "项3", 3);
        promotion.applyPromotions("3333", advancing);
        assertEquals("项3", advancing.get(2).text);
        promotion.recordSelection("3333", "项3", 2);
        advancing.clear();
        for (int i = 0; i < 6; i++) advancing.add(new DecodeResult("项" + i, "xiang", 1));
        promotion.applyPromotions("3333", advancing);
        assertEquals("项3", advancing.get(1).text);
        promotion.recordSelection("3333", "项3", 1);
        advancing.clear();
        for (int i = 0; i < 6; i++) advancing.add(new DecodeResult("项" + i, "xiang", 1));
        promotion.applyPromotions("3333", advancing);
        assertEquals("项3", advancing.get(0).text);
        // Selecting the second candidate moves it to first and displaces the old first.
        java.util.List<DecodeResult> topPair = new java.util.ArrayList<>();
        topPair.add(new DecodeResult("原第一", "yuan", 1));
        topPair.add(new DecodeResult("原第二", "yuan", 1));
        topPair.add(new DecodeResult("其他", "qi", 1));
        promotion.recordSelection("6666", "原第二", 1);
        promotion.applyPromotions("6666", topPair);
        assertEquals("原第二", topPair.get(0).text);
        assertEquals("原第一", topPair.get(1).text);
        RepeatedCandidateMemory restoredPromotion = new RepeatedCandidateMemory(promotionFile);
        ranked.clear();
        for (int i = 0; i < 7; i++) ranked.add(new DecodeResult("词" + i, "ci", 1));
        restoredPromotion.applyPromotions("2424", ranked);
        assertEquals("词0", ranked.get(0).text);
        assertEquals("词1", ranked.get(1).text);
        assertEquals("词2", ranked.get(2).text);
        assertEquals("词3", ranked.get(3).text);
        assertEquals("词6", ranked.get(4).text);
        assertEquals("词5", ranked.get(5).text);
        //noinspection ResultOfMethodCallIgnored
        promotionFile.delete();
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        RepeatedCandidateMemory memory = new RepeatedCandidateMemory(file);

        assertTrue(memory.recordSelection("54244", "鸡翅", 0));
        assertEquals("鸡翅", memory.lastSelected("54244"));
        assertEquals(0f, memory.selectionScore("54244", "鸡翅"), 0f);

        assertTrue(memory.recordSelection("54244", "疾驰", 1));
        assertEquals("疾驰", memory.lastSelected("54244"));
        assertEquals(0f, memory.selectionScore("54244", "鸡翅"), 0f);
        assertEquals(0f, memory.selectionScore("54244", "疾驰"), 0f);

        memory.recordSelection("54244", "鸡翅", 0);
        memory.recordSelection("54244", "鸡翅", 0);
        assertEquals("鸡翅", memory.lastSelected("54244"));
        assertTrue(memory.selectionScore("54244", "鸡翅") > 0f);
        assertEquals(0f, memory.selectionScore("54244", "疾驰"), 0f);

        RepeatedCandidateMemory restored = new RepeatedCandidateMemory(file);
        assertEquals("鸡翅", restored.lastSelected("54244"));
        assertTrue(restored.selectionScore("54244", "鸡翅") > 0f);
        assertEquals(0f, restored.selectionScore("54244", "疾驰"), 0f);
        assertNull(restored.lastSelected("544"));

        restored.recordSelection("74244", "鸡翅", 0);
        restored.removeInvolving("54244", "鸡翅");
        assertNull(restored.lastSelected("54244"));
        assertEquals(0f, restored.selectionScore("54244", "鸡翅"), 0f);
        assertEquals("鸡翅", restored.lastSelected("74244"));
        assertEquals(0f, restored.selectionScore("74244", "鸡翅"), 0f);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
