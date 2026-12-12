package com.shiyu.sime.ime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.shiyu.sime.ime.engine.DecodeResult;
import com.shiyu.sime.ime.engine.ContextualSelectionMemory;
import com.shiyu.sime.ime.engine.Decoder;
import com.shiyu.sime.ime.engine.LearnedSentenceStore;
import com.shiyu.sime.ime.engine.LearningFileIO;
import com.shiyu.sime.ime.engine.PersonalCombinationMemory;
import com.shiyu.sime.ime.engine.RepeatedCandidateMemory;
import com.shiyu.sime.ime.keyboard.SimeKey;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Unit tests for {@link InputKernel}. Uses a table-driven fake
 * {@link Decoder} so we don't depend on the native engine.
 */
public class InputKernelTest {

    /** Simple programmable decoder: exact string → canned results. */
    private static final class FakeDecoder implements Decoder {
        final Map<String, DecodeResult[]> sentenceMap = new HashMap<>();
        final Map<String, DecodeResult[]> numSentenceMap = new HashMap<>();
        final Map<String, String[]> t9PinyinMap = new HashMap<>();
        int sentenceCalls = 0;
        int numSentenceCalls = 0;
        int t9PinyinCalls = 0;
        int getTokensCalls = 0;
        final List<int[]> learnedContexts = new ArrayList<>();
        final List<int[]> learnedTokens = new ArrayList<>();
        String[] userWordTexts = new String[0];
        String[] userWordPieces = new String[0];
        float[] userWordEvidence = new float[0];
        float[] userWordNegative = new float[0];
        int setUserWordsCalls = 0;

        @Override
        public void setUserWords(String[] texts, String[] pieces,
                float[] evidence, float[] negative) {
            userWordTexts = texts.clone();
            userWordPieces = pieces.clone();
            userWordEvidence = evidence.clone();
            userWordNegative = negative.clone();
            setUserWordsCalls++;
        }

        @Override
        public void learnUserSentence(int[] context, int[] tokens) {
            learnedContexts.add(context == null ? new int[0] : context.clone());
            learnedTokens.add(tokens == null ? new int[0] : tokens.clone());
        }

        @Override
        public DecodeResult[] decodeSentence(String pinyin, int limit) {
            sentenceCalls++;
            DecodeResult[] r = sentenceMap.get(pinyin);
            return r != null ? r : new DecodeResult[0];
        }

        @Override
        public DecodeResult[] decodeNumSentence(String startLetters, String digits, int limit) {
            numSentenceCalls++;
            DecodeResult[] r = numSentenceMap.get(startLetters + "|" + digits);
            return r != null ? r : new DecodeResult[0];
        }

        void putSentence(String pinyin, DecodeResult... results) {
            sentenceMap.put(pinyin, results);
        }

        void putNumSentence(String startLetters, String digits, DecodeResult... results) {
            numSentenceMap.put(startLetters + "|" + digits, results);
        }

        void putT9PinyinSyllables(String digits, String... syllables) {
            t9PinyinMap.put(digits, syllables);
        }

        @Override
        public DecodeResult[] nextTokens(int[] contextIds, int limit, boolean enOnly) {
            return new DecodeResult[0];
        }

        @Override
        public DecodeResult[] getTokens(String prefix, int limit, boolean enOnly) {
            getTokensCalls++;
            return new DecodeResult[0];
        }

        @Override
        public String[] t9PinyinSyllables(String digits, int limit) {
            t9PinyinCalls++;
            String[] r = t9PinyinMap.get(digits);
            return r != null ? r : new String[0];
        }

        @Override
        public int contextSize() { return 2; }
    }

    private static class RecordingListener implements InputKernel.Listener {
        final List<String> committed = new ArrayList<>();
        int deleted = 0;
        int enters = 0;

        @Override public void onCommitText(String text)      { committed.add(text); }
        @Override public void onDeleteBefore(int count)      { deleted += count; }
        @Override public void onSendEnter()                  { enters += 1; }
        @Override public void onSetComposingText(String p)   { /* unused */ }
    }

    private static final class CommitOnlyListener extends RecordingListener {
        @Override
        public void onCommitText(String text, Runnable confirmLearning) {
            // Deliberately do not invoke the legacy confirmation callback.
            committed.add(text);
        }
    }

    private static final class RecordingObserver implements InputKernel.StateObserver {
        InputKernel.Snapshot last;

        @Override
        public void onStateChanged(InputKernel.Snapshot snapshot) {
            last = snapshot;
        }
    }

    private FakeDecoder decoder;
    private RecordingListener listener;
    private RecordingObserver observer;
    private InputKernel kernel;

    @Before
    public void setUp() {
        decoder = new FakeDecoder();
        listener = new RecordingListener();
        observer = new RecordingObserver();
        kernel = new InputKernel(decoder, true);
        kernel.attach(listener, observer);
    }

    private static DecodeResult r(String text, String units, int consumed) {
        return new DecodeResult(text, units, consumed);
    }

    private static DecodeResult rn(String text, String units, int consumed, int tokenId) {
        return new DecodeResult(text, units, consumed, new int[] {tokenId});
    }

    private InputKernel.Snapshot snap() {
        return observer.last != null
                ? observer.last
                : new InputKernel.Snapshot(
                        new InputState(),
                        Collections.emptyList(),
                        Collections.emptyList(),
                        "",
                        KeyboardMode.CHINESE,
                        ChineseLayout.QWERTY,
                        "");
    }

    private InputState state() {
        return snap().state;
    }

    private List<DecodeResult> candidates() {
        return snap().candidates;
    }

    private List<InputKernel.PinyinAlt> pinyinAlts() {
        return snap().pinyinAlts;
    }

    private KeyboardMode mode() {
        return snap().mode;
    }

    // ---------- QWERTY letter typing ----------

    @Test
    public void qwertyLetterAppendsAndDecodes() {
        decoder.putSentence("n", r("你", "ni", 1));
        kernel.onKey(SimeKey.letter('n'));

        assertEquals("n", state().buffer);
        assertEquals(1, state().lettersEnd);
        assertEquals(1, candidates().size());
        assertEquals("你", candidates().get(0).text);
    }

    @Test
    public void qwertyFullPickCommitsAndResets() {
        decoder.putSentence("nihao", r("你好", "ni'hao", 5));
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));

        kernel.onCandidatePick(0);

        assertEquals(Arrays.asList("你好"), listener.committed);
        assertEquals("", state().buffer);
        assertTrue(state().selections.isEmpty());
    }

    @Test
    public void remembersACompletedSentenceForTheNextIdenticalInput() throws Exception {
        File file = File.createTempFile("sime-learned", ".txt");
        // Start with an empty learning file.
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        kernel.setChineseLayout(ChineseLayout.QWERTY);
        kernel.setLearnedSentenceStore(store);
        decoder.putSentence("nihao", r("你好", "ni'hao", 5));

        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);
        assertTrue("one selection remains provisional",
                store.find("QWERTY_SIMPLIFIED", "nihao").isEmpty());

        // A second independent confirmation makes the exact sentence eligible.
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);
        assertEquals(1, store.find("QWERTY_SIMPLIFIED", "nihao").size());
        assertEquals(2, store.find("QWERTY_SIMPLIFIED", "nihao").get(0).uses);

        // If the decoder later omits it, the confirmed sentence remains available.
        decoder.sentenceMap.clear();
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        assertFalse(candidates().isEmpty());
        assertEquals("你好", candidates().get(0).text);
        assertEquals("ni'hao", candidates().get(0).units);

        kernel.onCandidatePick(0);
        assertEquals(3, store.find("QWERTY_SIMPLIFIED", "nihao").get(0).uses);
        LearningFileIO.flushPendingWrites();
        LearnedSentenceStore reloaded = new LearnedSentenceStore(file);
        assertEquals("learned data must survive a fresh store instance", 3,
                reloaded.find("QWERTY_SIMPLIFIED", "nihao").get(0).uses);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void oneManualSyllablePickMakesCompletedT9PhraseTopPriority() throws Exception {
        File file = File.createTempFile("sime-t9-manual-complete", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        // "ni" is manually confirmed from the left-side syllable strip;
        // the remaining "hao" completes the whole phrase with one candidate tap.
        decoder.putT9PinyinSyllables("6426", "ni");
        decoder.putNumSentence("ni", "26", r("你好", "ni'hao", 4));
        kernel.onKey(SimeKey.digit('6'));
        kernel.onKey(SimeKey.digit('4'));
        kernel.onKey(SimeKey.digit('2'));
        kernel.onKey(SimeKey.digit('6'));
        kernel.onPinyinAltPick(0);
        assertTrue("the complete phrase should be available after confirming ni",
                candidates().stream().anyMatch(c -> "你好".equals(c.text)));
        kernel.onCandidatePick(0);

        LearnedSentenceStore.Entry learned = store.find("T9_SIMPLIFIED", "6426").get(0);
        assertEquals("你好", learned.text);
        assertTrue("a complete manually confirmed phrase is top-priority after one tap",
                learned.topPriority);

        // A later ordinary T9 decode must recall the phrase at rank one.
        decoder.putNumSentence("", "6426", r("你饿", "ni'e", 4));
        kernel.onKey(SimeKey.digit('6'));
        kernel.onKey(SimeKey.digit('4'));
        kernel.onKey(SimeKey.digit('2'));
        kernel.onKey(SimeKey.digit('6'));
        assertEquals("你好", candidates().get(0).text);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void remembersT9WordSelectedFromManualSyllablesEvenWhenItIsOnlyAPrefix()
            throws Exception {
        File file = File.createTempFile("sime-t9-word-learning", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        File preferenceFile = new File(file.getParentFile(), "repeated_candidate_memory.txt");
        RepeatedCandidateMemory preferences = new RepeatedCandidateMemory(preferenceFile);
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);
        kernel.setRepeatedCandidateMemory(preferences);

        // 5424464 = ji'chi + ni. 屐齿 is selected as the first word, not the
        // entire composition; this used to bypass the exact sentence store.
        decoder.putNumSentence("", "5424464",
                r("屐齿你", "ji'chi'ni", 8));
        decoder.putNumSentence("ji", "24464",
                r("屐齿你", "ji'chi'ni", 8));
        decoder.putNumSentence("ji'chi", "64", r("屐齿你", "ji'chi'ni", 8));
        decoder.putNumSentence("ji'chi", "", rn("屐齿", "ji'chi", 6, 100));
        decoder.putSentence("ji", rn("屐", "ji", 2, 101));
        decoder.putSentence("chi", rn("齿", "chi", 3, 102));
        decoder.putT9PinyinSyllables("5424464", "ji");
        decoder.putT9PinyinSyllables("24464", "chi");

        for (char d : "5424464".toCharArray()) kernel.onKey(SimeKey.digit(d));
        assertEquals("ji", pinyinAlts().get(0).letters);
        kernel.onPinyinAltPick(0);
        assertEquals("chi", pinyinAlts().get(0).letters);
        kernel.onPinyinAltPick(0);

        int wordIndex = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("屐齿".equals(candidates().get(i).text)) wordIndex = i;
        }
        assertTrue("the tapped syllable run should expose the two-character word",
                wordIndex >= 0);
        // The remainder decoder result must be installed before the candidate tap,
        // because onCandidatePick immediately re-decodes the unconsumed input.
        decoder.putNumSentence("", "64", r("你", "ni", 2));
        kernel.onCandidatePick(wordIndex);

        // The first word is only a provisional prefix selection: it must not
        // be persisted until the remaining syllable is selected and the text commits.
        assertTrue("an uncommitted prefix must not be learned yet", store.entries().isEmpty());
        assertTrue("the remaining syllable should still have a candidate",
                candidates().stream().anyMatch(c -> "你".equals(c.text)));
        int remainderIndex = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("你".equals(candidates().get(i).text)) remainderIndex = i;
        }
        assertTrue(remainderIndex >= 0);
        kernel.onCandidatePick(remainderIndex);

        assertEquals("a phrase assembled after explicit ji + chi picks must not enter direct-code ranking",
                null, preferences.lastSelected("54244"));
        assertEquals("syllable-confirmed phrase learning must stay separate from direct T9 choices",
                0f, preferences.selectionScore("54244", "屐齿"), 0f);
        assertTrue("the committed prefix word must be stored as evidence",
                store.entries().stream()
                        .anyMatch(e -> "屐齿".equals(e.text) && e.uses == 1));
        assertEquals("one confirmation should immediately expose the learned phrase",
                1, store.find("T9_SIMPLIFIED", "54244").size());
        assertEquals(1, store.find("T9_SIMPLIFIED", "54244").get(0).uses);
        LearnedSentenceStore.Entry learnedPrefix = store.entries().stream()
                .filter(e -> "屐齿".equals(e.text)).findFirst().orElse(null);
        assertTrue(learnedPrefix != null);
        assertEquals("ji'chi", learnedPrefix.pinyin);
        LearningFileIO.flushPendingWrites();
        LearnedSentenceStore reloaded = new LearnedSentenceStore(file);
        assertTrue(reloaded.entries().stream()
                .anyMatch(e -> "屐齿".equals(e.text) && e.uses == 1));
        assertEquals(1, reloaded.find("T9_SIMPLIFIED", "54244").size());
        assertEquals(1, reloaded.find("T9_SIMPLIFIED", "54244").get(0).uses);

        // A second independent selection increments the existing memory record.
        kernel.onKey(SimeKey.clear());
        decoder.putNumSentence("", "54244", r("屐齿", "ji'chi", 6));
        decoder.putNumSentence("ji", "244", r("屐齿", "ji'chi", 6));
        decoder.putNumSentence("ji'chi", "", rn("屐齿", "ji'chi", 6, 100));
        decoder.putT9PinyinSyllables("54244", "ji");
        decoder.putT9PinyinSyllables("244", "chi");
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        kernel.onPinyinAltPick(0);
        kernel.onPinyinAltPick(0);
        assertTrue(candidates().stream().anyMatch(c -> "屐齿".equals(c.text)));
        kernel.onCandidatePick(0);
        assertEquals(2, store.find("T9_SIMPLIFIED", "54244").get(0).uses);
        assertEquals("ji'chi", store.find("T9_SIMPLIFIED", "54244").get(0).pinyin);

        // The ordinary full-code path must recall the learned word without any
        // manual syllable confirmation. This mirrors the device's standalone jichi test.
        decoder.numSentenceMap.clear();
        kernel.onKey(SimeKey.clear());
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        assertTrue("ordinary T9 input must put the twice-selected word first before tapping ji",
                !candidates().isEmpty() && "屐齿".equals(candidates().get(0).text)
                        && candidates().get(0).consumed == 5);

        // A direct, unsegmented whole-code choice belongs to the independent
        // repeated-candidate ranking lane and must outrank the manually learned phrase.
        decoder.putNumSentence("", "54244",
                r("屐齿", "ji'chi", 5), r("鸡翅", "ji'chi", 5));
        kernel.onKey(SimeKey.clear());
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        int chickenWingsIndex = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("鸡翅".equals(candidates().get(i).text)) chickenWingsIndex = i;
        }
        assertTrue("the alternative whole-code candidate should be selectable",
                chickenWingsIndex >= 0);
        kernel.onCandidatePick(chickenWingsIndex);
        assertEquals("a direct whole-code pick is still recorded",
                "鸡翅", preferences.lastSelected("54244"));
        assertEquals("one direct selection must not change candidate ranking",
                0f, preferences.selectionScore("54244", "鸡翅"), 0f);
        assertEquals("manual syllable learning must not leak into direct ranking",
                0f, preferences.selectionScore("54244", "屐齿"), 0f);

        kernel.onKey(SimeKey.clear());
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        assertTrue("the first selection of the second candidate moves it to first",
                candidates().size() >= 2
                        && "鸡翅".equals(candidates().get(0).text)
                        && "屐齿".equals(candidates().get(1).text));

        int secondChickenPick = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("鸡翅".equals(candidates().get(i).text)) secondChickenPick = i;
        }
        assertTrue(secondChickenPick >= 0);
        kernel.onCandidatePick(secondChickenPick);
        assertTrue("the second direct confirmation should create a bounded preference",
                preferences.selectionScore("54244", "鸡翅") > 0f);

        kernel.onKey(SimeKey.clear());
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        assertTrue("repeated confirmations should gradually promote the selected candidate",
                candidates().size() >= 2
                        && "鸡翅".equals(candidates().get(0).text)
                        && "屐齿".equals(candidates().get(1).text));

        // Then verify the same word remains available after manual syllable confirmation.

        // The native decoder still knows the single-character reading 屐, but no longer
        // contains the learned two-character word. This reproduces the real failure mode:
        // tappedSyllableCandidates() used to replace and discard Java-learned continuations.
        decoder.putNumSentence("ji", "", r("屐", "ji", 2));
        kernel.onKey(SimeKey.clear());
        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));
        kernel.onPinyinAltPick(0);
        assertTrue("after tapping only ji, the learned ji'chi continuation must remain visible",
                candidates().stream().anyMatch(c -> "屐齿".equals(c.text)));
        kernel.onPinyinAltPick(0);
        assertTrue("third identical input must recall the learned word without dictionary support",
                candidates().stream().anyMatch(c -> "屐齿".equals(c.text)));

        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

        @Test
    public void sharesOneT9SegmentationLookupBetweenProbeAndCandidateStrip()
            throws Exception {
        File file = File.createTempFile("sime-t9-segmentation-cache", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        // Any learned entry enables the speculative first-syllable probe.
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        for (char digit : "54244".toCharArray()) {
            kernel.onKey(SimeKey.digit(digit));
        }

        assertEquals("each non-empty T9 buffer should request segmentation once; "
                + "the probe and candidate strip must share the result",
                5, decoder.t9PinyinCalls);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void exactLearnedT9CandidateDoesNotOverrideNativeTopResult() throws Exception {
        File file = File.createTempFile("sime-t9-exact-rank", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9_SIMPLIFIED", "54", "li", "理");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);
        decoder.putNumSentence("", "54",
                r("里", "li", 2), r("厘", "li", 2));

        kernel.onKey(SimeKey.digit('5'));
        kernel.onKey(SimeKey.digit('4'));

        assertEquals("the native language-model winner must remain first",
                "里", candidates().get(0).text);
        assertTrue("one learned confirmation must not add an exact fallback candidate",
                candidates().stream().noneMatch(c -> "理".equals(c.text)));
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void learnedT9WordIsAvailableBeforeManuallyPickingItsFirstSyllable()
            throws Exception {
        File file = File.createTempFile("sime-t9-word-exact", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        for (char d : "54244".toCharArray()) kernel.onKey(SimeKey.digit(d));

        assertTrue("the exact learned word should not require a manual ji pick",
                candidates().stream().anyMatch(c -> "屐齿".equals(c.text)
                        && c.consumed == 5));
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void blockedLearnedT9WordDoesNotReturnAfterManualSyllablePick()
            throws Exception {
        File learnedFile = File.createTempFile("sime-t9-blocked-learned", ".txt");
        learnedFile.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(learnedFile);
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");

        File tuningFile = File.createTempFile("sime-t9-blocked-tuning", ".txt");
        tuningFile.delete();
        com.shiyu.sime.ime.engine.CandidateTuning tuning =
                new com.shiyu.sime.ime.engine.CandidateTuning(tuningFile);
        tuning.block("屐齿");

        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);
        kernel.setTuning(tuning);
        decoder.putT9PinyinSyllables("54244", "ji");

        for (char digit : "54244".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertFalse(candidates().stream().anyMatch(c -> "屐齿".equals(c.text)));

        kernel.onPinyinAltPick(0);
        assertFalse("a blocked Java-learned continuation must stay hidden after tapping ji",
                candidates().stream().anyMatch(c -> "屐齿".equals(c.text)));

        learnedFile.delete();
        tuningFile.delete();
    }

    @Test
    public void learnedT9WordInsideLongSentenceReplacesOnlyItsSyllableSpan()
            throws Exception {
        File file = File.createTempFile("sime-t9-word-interior", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "屐齿");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        String digits = "9464" + "5426" + "54" + "244" + "946" + "2264" + "824";
        // The decoder cannot decode the whole numeric buffer in one pass. It can
        // decode the sentence after the first syllable is fixed; the kernel must probe
        // that same path proactively, without requiring the user to tap "ying".
        decoder.putT9PinyinSyllables(digits, "ying");
        decoder.putNumSentence("ying", digits.substring(4),
                r("应怜鸡翅印苍苔", "ying'lian'ji'chi'yin'cang'tai", digits.length()));
        for (char d : digits.toCharArray()) kernel.onKey(SimeKey.digit(d));

        DecodeResult learnedSentence = null;
        for (DecodeResult candidate : candidates()) {
            if ("应怜屐齿印苍苔".equals(candidate.text)) {
                learnedSentence = candidate;
                break;
            }
        }
        assertTrue("the learned word should be composed into the full sentence",
                learnedSentence != null);
        assertEquals("the composed candidate must consume the complete input",
                digits.length(), learnedSentence.consumed);
        assertEquals("ying'lian'ji'chi'yin'cang'tai", learnedSentence.units);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void learnedInteriorCompositionDoesNotDuplicateNativeSentence() throws Exception {
        File file = File.createTempFile("sime-t9-interior-duplicate", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9_SIMPLIFIED", "54244", "ji'chi", "鸡翅");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        String digits = "9464" + "5426" + "54" + "244" + "946" + "2264" + "824";
        String nativeText = "应怜鸡翅印苍苔";
        String nativePinyin = "ying'lian'ji'chi'yin'cang'tai";
        decoder.putT9PinyinSyllables(digits, "ying");
        decoder.putNumSentence("ying", digits.substring(4),
                r(nativeText, nativePinyin, digits.length()));

        for (char d : digits.toCharArray()) kernel.onKey(SimeKey.digit(d));

        int matches = 0;
        for (DecodeResult candidate : candidates()) {
            if (nativeText.equals(candidate.text) && candidate.consumed == digits.length()) {
                matches++;
            }
        }
        assertEquals("the learned interior path must not duplicate the native candidate",
                1, matches);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void learningDoesNotDependOnHostCommitConfirmationCallback() throws Exception {
        File file = File.createTempFile("sime-callback", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        kernel.setChineseLayout(ChineseLayout.QWERTY);
        kernel.setLearnedSentenceStore(store);
        kernel.attach(new CommitOnlyListener(), observer);
        decoder.putSentence("nihao", r("你好", "ni'hao", 5));

        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);

        assertEquals(1, store.entries().size());
        assertEquals(1, store.entries().get(0).uses);
        assertEquals(1, new LearnedSentenceStore(file).entries().size());
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void recordsManualWordChoicesWithTheirSurroundingSelectedTokens() throws Exception {
        File file = File.createTempFile("sime-context", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        ContextualSelectionMemory memory = new ContextualSelectionMemory(file);
        kernel.setContextualSelectionMemory(memory);

        decoder.putSentence("nihao",
                new DecodeResult("你", "ni", 2, new int[] {11}, 0.0f),
                new DecodeResult("你好", "ni'hao", 5, new int[] {11, 22}, 0.0f));
        decoder.putSentence("hao",
                new DecodeResult("好", "hao", 3, new int[0], 0.0f));

        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0); // manually select 你; composition remains open
        assertTrue("choices are not learned before the text is committed", memory.entries().isEmpty());
        kernel.onCandidatePick(0); // manually select 好; now the sentence commits

        assertEquals("only the unindexed selection is kept", 1, memory.entries().size());
        ContextualSelectionMemory.Entry learned = memory.entries().get(0);
        assertEquals("hao", learned.pinyin);
        assertEquals("好", learned.text);
        assertTrue(Arrays.equals(new int[] {11}, learned.leftContext));
        assertEquals(0, learned.targetTokenIds.length);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void nativeLearningUsesEarlierSelectedTokensAsContext() {
        kernel.setChineseLayout(ChineseLayout.QWERTY);
        decoder.putSentence("nihao",
                new DecodeResult("你", "ni", 2, new int[] {11}, 0.0f));
        decoder.putSentence("hao",
                new DecodeResult("好", "hao", 3, new int[] {22}, 0.0f));

        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);
        kernel.onCandidatePick(0);

        assertEquals(2, decoder.learnedContexts.size());
        assertTrue(Arrays.equals(new int[0], decoder.learnedContexts.get(0)));
        assertTrue(Arrays.equals(new int[] {11}, decoder.learnedContexts.get(1)));
        assertTrue(Arrays.equals(new int[] {11}, decoder.learnedTokens.get(0)));
        assertTrue(Arrays.equals(new int[] {22}, decoder.learnedTokens.get(1)));
    }

    @Test
    public void contextualLearningCannotDisplaceAnExactRememberedSentence() throws Exception {
        File sentenceFile = File.createTempFile("sime-sentence", ".txt");
        //noinspection ResultOfMethodCallIgnored
        sentenceFile.delete();
        LearnedSentenceStore sentenceStore = new LearnedSentenceStore(sentenceFile);
        kernel.setChineseLayout(ChineseLayout.QWERTY);
        sentenceStore.learn("QWERTY_SIMPLIFIED", "nihao", "ni'hao", "你好");
        sentenceStore.learn("QWERTY_SIMPLIFIED", "nihao", "ni'hao", "你好");
        kernel.setLearnedSentenceStore(sentenceStore);

        File contextFile = File.createTempFile("sime-context", ".txt");
        //noinspection ResultOfMethodCallIgnored
        contextFile.delete();
        ContextualSelectionMemory memory = new ContextualSelectionMemory(contextFile);
        memory.learn("nihao", "你", new int[0]);
        memory.learn("nihao", "你", new int[0]);
        memory.learn("nihao", "你", new int[0]);
        kernel.setContextualSelectionMemory(memory);

        // Deliberately give the competing decoder candidate a higher raw score.
        decoder.putSentence("nihao",
                new DecodeResult("你", "nihao", 5, new int[] {11}, 2.0f));
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));

        assertFalse(candidates().isEmpty());
        assertEquals("你", candidates().get(0).text);
        assertTrue(candidates().stream().anyMatch(c -> "你好".equals(c.text)));
        //noinspection ResultOfMethodCallIgnored
        sentenceFile.delete();
        //noinspection ResultOfMethodCallIgnored
        contextFile.delete();
    }

    @Test
    public void qwertyPartialPickKeepsRemaining() {
        decoder.putSentence("nihao", r("你", "ni", 2));
        decoder.putSentence("hao",   r("好", "hao", 3));

        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);

        // Partial pick does not commit; it holds the selection and
        // updates state so remaining() points at the next segment.
        assertTrue("partial pick must not commit", listener.committed.isEmpty());
        assertEquals("你", state().committedText());
        assertEquals("hao", state().remaining());
    }

    // ---------- Backspace ----------

    @Test
    public void backspaceOnEmptyBufferPassesThrough() {
        kernel.onKey(SimeKey.backspace());
        assertEquals(1, listener.deleted);
    }

    @Test
    public void backspaceDeletesLastLetter() {
        decoder.putSentence("ni", r("你", "ni", 2));
        decoder.putSentence("n",  r("你", "ni", 1));
        kernel.onKey(SimeKey.letter('n'));
        kernel.onKey(SimeKey.letter('i'));

        kernel.onKey(SimeKey.backspace());

        assertEquals("n", state().buffer);
        assertEquals(1, state().lettersEnd);
    }

    @Test
    public void backspaceRestoresCachedCandidatesWithoutDecodingAgain() {
        kernel.switchChineseLayout(ChineseLayout.QWERTY);
        decoder.putSentence("a", r("啊", "a", 1));
        decoder.putSentence("ab", r("阿爸", "a'ba", 2));

        kernel.onKey(SimeKey.letter('a'));
        kernel.onKey(SimeKey.letter('b'));
        assertEquals(2, decoder.sentenceCalls);
        assertEquals("阿爸", candidates().get(0).text);

        kernel.onKey(SimeKey.backspace());

        assertEquals("a", state().buffer);
        assertEquals("啊", candidates().get(0).text);
        assertEquals("backspace should restore the cached 'a' snapshot",
                2, decoder.sentenceCalls);
    }

    @Test
    public void backspaceUndoesHanziPick() {
        decoder.putSentence("nihao", r("你", "ni", 2));
        decoder.putSentence("hao",   r("好", "hao", 3));
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);
        assertEquals("你", state().committedText());

        kernel.onKey(SimeKey.backspace());

        assertEquals("", state().committedText());
        assertEquals("nihao", state().remaining());
    }

    // ---------- Space / Enter ----------

    @Test
    public void spaceOnEmptyBufferCommitsSpace() {
        kernel.onKey(SimeKey.space());
        assertEquals(Collections.singletonList(" "), listener.committed);
    }

    @Test
    public void spaceOnActiveBufferPicksFirst() {
        decoder.putSentence("nihao", r("你好", "ni'hao", 5));
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onKey(SimeKey.space());
        assertEquals(Arrays.asList("你好"), listener.committed);
    }

    @Test
    public void enterOnEmptyBufferSendsEnter() {
        kernel.onKey(SimeKey.enter());
        assertEquals(1, listener.enters);
        assertTrue(listener.committed.isEmpty());
    }

    @Test
    public void enterOnActiveBufferCommitsRaw() {
        kernel.onKey(SimeKey.letter('n'));
        kernel.onKey(SimeKey.letter('i'));
        kernel.onKey(SimeKey.enter());
        assertEquals(Arrays.asList("ni"), listener.committed);
        assertTrue(state().buffer.isEmpty());
    }

    // ---------- English mode ----------

    @Test
    public void qwertyEnglishLetterCommitsImmediatelyWithoutCompletions() {
        kernel.switchMode(KeyboardMode.ENGLISH);
        kernel.onKey(SimeKey.letter('a'));
        assertEquals(Arrays.asList("a"), listener.committed);
        assertEquals("", snap().englishBuffer);
        assertTrue(candidates().isEmpty());
        assertEquals(0, decoder.getTokensCalls);
        assertTrue(state().buffer.isEmpty());
    }

    @Test
    public void qwertyEnglishSpaceAndEnterDoNotCreateWordCompositions() {
        kernel.switchMode(KeyboardMode.ENGLISH);
        for (char c : "hel".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onKey(SimeKey.space());
        for (char c : "hel".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onKey(SimeKey.enter());

        assertEquals(Arrays.asList("h", "e", "l", " ", "h", "e", "l"),
                listener.committed);
        assertEquals(1, listener.enters);
        assertEquals("", snap().englishBuffer);
    }

    @Test
    public void t9EnglishLetterCommitsImmediatelyWithoutPredictions() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.switchMode(KeyboardMode.ENGLISH);
        kernel.onKey(SimeKey.letter('a'));
        kernel.onKey(SimeKey.letter('b'));

        assertEquals(Arrays.asList("a", "b"), listener.committed);
        assertEquals("", snap().englishBuffer);
        assertTrue(candidates().isEmpty());
        assertEquals(0, decoder.getTokensCalls);
        assertTrue(state().buffer.isEmpty());
    }

    @Test
    public void t9EnglishPunctuationIsLiteralAndDoesNotStartPredictions() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.switchMode(KeyboardMode.ENGLISH);
        kernel.onKey(SimeKey.letter('i'));
        kernel.onKey(SimeKey.separator());
        kernel.onKey(SimeKey.letter('m'));

        assertEquals(Arrays.asList("i", "'", "m"), listener.committed);
        assertEquals("", snap().englishBuffer);
        assertTrue(candidates().isEmpty());
        assertEquals(0, decoder.getTokensCalls);
    }

    @Test
    public void toggleLangFlushesInFlight() {
        decoder.putSentence("ni", r("你", "ni", 2));
        kernel.onKey(SimeKey.letter('n'));
        kernel.onKey(SimeKey.letter('i'));

        kernel.onKey(SimeKey.toggleLang());

        assertEquals(Arrays.asList("你"), listener.committed);
        assertEquals(KeyboardMode.ENGLISH, mode());
        assertTrue(state().buffer.isEmpty());
    }

    // ---------- T9 ----------

    @Test
    public void longPhrase54674263363454TriggersRepeatedSpeculativeNativeDecodes()
            throws Exception {
        File file = File.createTempFile("sime-long-t9-latency", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        LearnedSentenceStore store = new LearnedSentenceStore(file);
        store.learn("T9_SIMPLIFIED", "54674263363454",
                "jin'qian'de'mei'li", "金钱的魅力");
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setLearnedSentenceStore(store);

        String code = "54674263363454";
        // The first syllable "jin" is a legal reading of the 546 prefix.
        // Keep it available at every longer prefix to exercise the fallback probe.
        for (int length = 4; length <= code.length(); length++) {
            decoder.putT9PinyinSyllables(code.substring(0, length), "jin");
        }
        for (char digit : code.toCharArray()) {
            kernel.onKey(SimeKey.digit(digit));
        }

        assertEquals(code, state().buffer);
        assertEquals("金钱的魅力", candidates().get(0).text);
        assertEquals("an exact learned full-code match must bypass speculative "
                        + "first-syllable decodes",
                code.length(), decoder.numSentenceCalls);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void t9DigitsInvokeDecodeNumSentence() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "6426", r("你好", "ni'hao", 4));

        kernel.onKey(SimeKey.digit('6'));
        kernel.onKey(SimeKey.digit('4'));
        kernel.onKey(SimeKey.digit('2'));
        kernel.onKey(SimeKey.digit('6'));

        assertEquals("6426", state().buffer);
        assertEquals(0, state().lettersEnd);
        assertEquals(1, candidates().size());
        assertEquals("你好", candidates().get(0).text);
    }

    @Test
    public void t9PinyinPickReplacesDigits() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "6426", r("你好", "ni'hao", 4));
        decoder.putNumSentence("ni", "26", r("你饿", "ni'e", 2));
        for (char c : "6426".toCharArray()) kernel.onKey(SimeKey.digit(c));

        kernel.onPinyinCandidatePick("64", "ni", false);

        assertEquals("ni26", state().buffer);
        assertEquals(2, state().lettersEnd);
        assertTrue(state().selections.isEmpty());
    }

    @Test
    public void t9PickHanziAfterPinyinPickFullyCommits() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "6426", r("你好", "ni'hao", 4));
        // After pinyin pick "ni" for digits "64", remaining digits are "26".
        // The engine sees decodeNumSentence("ni", "26", ...) and returns "你饿" with
        // cnt = letters.size() + digits.size() = 2 + 2 = 4 (total bytes).
        decoder.putNumSentence("ni", "26", r("你饿", "ni'e", 4));
        for (char c : "6426".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        // buffer = "ni26", lettersEnd = 2

        // Now pick the hanzi candidate. It should consume the WHOLE buffer
        // ("ni" + "26" = 4 bytes) and commit the text.
        kernel.onCandidatePick(0);

        assertEquals("hanzi pick should commit and clear",
                java.util.Collections.singletonList("你饿"), listener.committed);
        assertEquals("buffer should be empty after full pick",
                "", state().buffer);
        assertTrue("selections should be empty after commit",
                state().selections.isEmpty());
    }

    @Test
    public void t9PinyinPickAfterHanziPickThatCrossedLettersEnd() {
        // Scenario: pinyin pick → partial hanzi pick that consumes more than
        // just the letters → type more digits → pinyin pick again. The second
        // pinyin pick must write to the actual digit region, not the stale
        // bytes still under selectedLength.
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "64267", r("nihao", "ni'hao", 5));
        decoder.putNumSentence("ni", "267", r("你饿", "ni'e", 4));     // covers "ni"+"26"
        // After picking "你饿", remaining digits are "7", then user types "8".
        // We never decode that exact string in this test — only the pinyin
        // pick path matters.

        for (char c : "64267".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        // buffer = "ni267", lettersEnd = 2

        kernel.onCandidatePick(0);
        // selections = [{你饿, ni'e, 4}], selectedLength = 4
        // buffer = "ni267", lettersEnd = 2 (NOT updated)
        // remaining = "7"

        kernel.onKey(SimeKey.digit('8'));
        // buffer = "ni2678", selectedLength = 4, lettersEnd = 2
        // Actual digit region starts at selectedLength = 4 = "78"

        // Now pinyin pick "ba" for "78".
        kernel.onPinyinCandidatePick("78", "ba", false);

        // Expected: buffer should become "ni26ba" (positions 4-5 replaced),
        // OR semantically: remaining should now reflect the "ba" letters.
        String remaining = state().remaining();
        assertEquals("remaining must contain the picked letters 'ba'",
                "ba", remaining);
    }

    @Test
    public void punctuationFlushesPartialT9PickWithLettersTail() {
        // T9: type digits, pinyin pick, type more digits, then partial hanzi
        // pick that doesn't fully consume — punctuation should flush the
        // committed hanzi and reset state with the leftover digits.
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("ni", "26789", r("你饿", "ni'e", 4));  // covers ni+26
        decoder.putNumSentence("", "789", r("七八九", "qi'ba'jiu", 3));
        for (char c : "64".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        for (char c : "26789".toCharArray()) kernel.onKey(SimeKey.digit(c));
        // buffer = "ni26789", lettersEnd = 2

        // Now type a punctuation. handlePunctuation should commit first
        // candidate (你饿, consumed=4) inline and then output the punc.
        kernel.onKey(SimeKey.punctuation("，"));

        // Expected: commit "你饿" then ", " — but state should be reset
        // around the leftover "789".
        assertTrue("should have committed 你饿 + punctuation",
                listener.committed.size() >= 1);
        // After commitFirstCandidateInline, state.buffer should be the
        // leftover digits "789" (= remaining after consuming 4 bytes from
        // "ni26789")
        assertEquals("789", state().buffer);
        assertEquals("lettersEnd reset since the consumed pick crossed it",
                0, state().lettersEnd);
    }

    @Test
    public void t9UndoHanziPickRestoresLettersEnd() {
        // After a hanzi pick that crossed lettersEnd, backspace should
        // restore the original lettersEnd from the action.
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("ni", "267", r("你饿", "ni'e", 4)); // covers ni+26
        for (char c : "64267".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        // buffer = "ni267", lettersEnd = 2

        kernel.onCandidatePick(0);
        // selections=[{你饿,4}], selectedLength=4
        // lettersEnd should be bumped to 4 by the new invariant
        assertEquals(4, state().lettersEnd);
        assertEquals(4, state().selectedLength());

        // Undo the hanzi pick
        kernel.onKey(SimeKey.backspace());
        // Should revert to: selections empty, lettersEnd back to 2
        assertTrue(state().selections.isEmpty());
        assertEquals("lettersEnd should be restored to 2",
                2, state().lettersEnd);
        assertEquals("buffer unchanged", "ni267", state().buffer);
    }

    @Test
    public void t9BackspaceUndoesPinyinPickEvenAfterMoreDigits() {
        // Documented behavior: backspace always prefers action-level undo.
        // Even if the user typed more digits after a pinyin pick, the next
        // backspace reverts the pinyin pick (not the just-typed digit).
        kernel.setChineseLayout(ChineseLayout.T9);
        for (char c : "64".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        for (char c : "26".toCharArray()) kernel.onKey(SimeKey.digit(c));
        // buffer = "ni26", lettersEnd = 2, undoStack has PINYIN_PICK

        kernel.onKey(SimeKey.backspace());
        assertEquals("backspace reverts the pinyin pick",
                "6426", state().buffer);
        assertEquals(0, state().lettersEnd);
    }

    @Test
    public void t9PinyinPickCanBeUndoneByBackspace() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "6426", r("你好", "ni'hao", 4));
        decoder.putNumSentence("ni", "26", r("你饿", "ni'e", 2));
        for (char c : "6426".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);

        kernel.onKey(SimeKey.backspace());

        assertEquals("6426", state().buffer);
        assertEquals(0, state().lettersEnd);
    }

    // ---------- Separator ----------

    @Test
    public void separatorOnEmptyBufferNoop() {
        kernel.onKey(SimeKey.separator());
        assertTrue(state().buffer.isEmpty());
        assertTrue(listener.committed.isEmpty());
    }

    @Test
    public void separatorInsertsIntoBuffer() {
        decoder.putSentence("ni", r("你", "ni", 2));
        decoder.putSentence("ni'", r("你", "ni", 3));
        kernel.onKey(SimeKey.letter('n'));
        kernel.onKey(SimeKey.letter('i'));
        kernel.onKey(SimeKey.separator());
        assertEquals("ni'", state().buffer);
    }

    // ---------- Mode switching ----------

    @Test
    public void toNumberAndBackRestores() {
        kernel.onKey(SimeKey.toNumber());
        assertEquals(KeyboardMode.NUMBER, mode());
        kernel.onKey(SimeKey.toBack());
        assertEquals(KeyboardMode.CHINESE, mode());
    }

    @Test
    public void clearResetsEverything() {
        decoder.putSentence("ni", r("你", "ni", 2));
        kernel.onKey(SimeKey.letter('n'));
        kernel.onKey(SimeKey.letter('i'));
        kernel.onKey(SimeKey.clear());
        assertTrue(state().buffer.isEmpty());
        assertTrue(candidates().isEmpty());
    }

    @Test
    public void partialHanziPickDoesNotCommit() {
        // Guard the assumption used in qwertyPartialPickKeepsRemaining.
        decoder.putSentence("nihao", r("你", "ni", 2));
        decoder.putSentence("hao",   r("好", "hao", 3));
        for (char c : "nihao".toCharArray()) kernel.onKey(SimeKey.letter(c));
        kernel.onCandidatePick(0);
        assertFalse("partial pick must not commit",
                listener.committed.contains("你"));
    }

    // ---------- Pinyin alts (extracted from main DecodeNumSentence result) ----------

    @Test
    public void pinyinAltsExtractedFromMainDecodeWithoutLetterPrefix() {
        // Case 1: start="" (typical T9 start). For each raw entry, split
        // units by `'` and take element [0] (= first syllable) as the
        // next-position alt label. Order follows raw[] insertion order
        // with first-occurrence dedup.
        kernel.setChineseLayout(ChineseLayout.T9);
        // raw fixture (in order):
        //   你好 / ni'hao / 4   → first syllable "ni"
        //   米   / mi     / 2   → first syllable "mi"
        //   你   / ni     / 2   → "ni" already seen, dedup
        //   摸   / mo     / 2   → "mo"
        //   能   / n      / 1   → "n"
        decoder.putNumSentence("", "6426",
                r("你好", "ni'hao", 4),
                r("米",   "mi",     2),
                r("你",   "ni",     2),
                r("摸",   "mo",     2),
                r("能",   "n",      1));

        for (char c : "6426".toCharArray()) kernel.onKey(SimeKey.digit(c));

        // Sanity: candidates contain ALL raw entries (no kernel-side
        // filtering). 你好 is deduped against the implicit Layer 1 entry
        // only when shared dedup applies — here all 5 are distinct.
        assertEquals(5, candidates().size());

        List<InputKernel.PinyinAlt> alts = pinyinAlts();
        assertEquals(6, alts.size());
        assertEquals("ni", alts.get(0).letters);
        assertEquals(2,    alts.get(0).digitCount);
        assertEquals("mi", alts.get(1).letters);
        assertEquals("mo", alts.get(2).letters);
        assertEquals("n",  alts.get(3).letters);
        assertEquals(1,    alts.get(3).digitCount);
        assertEquals("m",  alts.get(4).letters);
        assertEquals("o",  alts.get(5).letters);

        // CRITICAL: still only one hanzi decoder call per keystroke; the
        // pinyin strip may use a separate lightweight syllable lookup.
        assertEquals("must not issue a second alt-only decode",
                4, decoder.numSentenceCalls);
    }

    @Test
    public void pinyinAltsExtractedFromMainDecodeWithLetterPrefix() {
        // Case 2: start="ni" (after a pinyin pick). startSyllables=1, so
        // strip 1 leading segment from each raw entry's units; the next
        // segment (index [1]) is the alt label. Layer 2 entries from the
        // C++ side now begin with "ni'" because they walk net[0].es and
        // the first column is fixed to "ni".
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("ni", "26",
                // Layer 1 sentence: split → ["ni", "e"] → next = "e"
                r("你饿", "ni'e",  4),
                // Layer 2 single token covering only "ni": split → ["ni"],
                // length 1 ≤ 1, no next syllable, skip.
                r("你",   "ni",    2),
                // Layer 2 multi-char compound: split → ["ni", "en"] → "en"
                r("你恩", "ni'en", 4));

        for (char c : "64".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("64", "ni", false);
        // buffer="ni", lettersEnd=2
        for (char c : "26".toCharArray()) kernel.onKey(SimeKey.digit(c));
        // buffer="ni26", lettersEnd=2 → triggers ("ni", "26") decode

        List<InputKernel.PinyinAlt> alts = pinyinAlts();
        assertEquals(5, alts.size());
        assertEquals("e",  alts.get(0).letters);
        assertEquals(1,    alts.get(0).digitCount);
        assertEquals("en", alts.get(1).letters);
        assertEquals(2,    alts.get(1).digitCount);
        assertEquals("a",  alts.get(2).letters);
        assertEquals("b",  alts.get(3).letters);
        assertEquals("c",  alts.get(4).letters);
    }

    @Test
    public void pinyinAltsFilledFromNativeSyllablesWhenRawIsSparse() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "466453",
                r("攻克", "gong'ke", 6));
        decoder.putT9PinyinSyllables("466453",
                "gong", "hong", "go", "in");

        for (char c : "466453".toCharArray()) kernel.onKey(SimeKey.digit(c));

        List<InputKernel.PinyinAlt> alts = pinyinAlts();
        assertEquals("gong", alts.get(0).letters);
        assertEquals("hong", alts.get(1).letters);
        assertEquals("go",   alts.get(2).letters);
        assertEquals("in",   alts.get(3).letters);
        assertEquals(4, alts.get(1).digitCount);
        assertEquals(2, alts.get(2).digitCount);
        assertTrue("native pinyin lookup should be used",
                decoder.t9PinyinCalls > 0);
    }

    @Test
    public void consecutivePinyinAltPicksDecodeWithJoinedStart() {
        // The user's reported scenario: T9 input, pick "hao" then "de"
        // from the left strip (no hanzi pick yet). The kernel must call
        // decodeNumSentence("hao'de", "985426", ...) so the LM has the
        // full context, not "haode" (which loses the syllable boundary).
        kernel.setChineseLayout(ChineseLayout.T9);
        // Fixture for the post-pick decode call. If start gets passed
        // wrong (e.g. "haode" instead of "hao'de"), this lookup misses
        // and the test sees an empty candidate list.
        decoder.putNumSentence("hao'de", "985426",
                r("好的组件", "hao'de'zu'jian", 12),
                r("组件", "zu'jian", 12),
                r("组",   "zu",      9));

        for (char c : "42633985426".toCharArray()) kernel.onKey(SimeKey.digit(c));
        kernel.onPinyinCandidatePick("426", "hao", false);
        kernel.onPinyinCandidatePick("33",  "de",  false);

        // Buffer should have the separator: "hao'de985426" (12 bytes).
        assertEquals("hao'de985426", state().buffer);
        assertEquals(6, state().lettersEnd);

        // Candidates are decoder.decodeNumSentence("hao'de", "985426", ...)
        // results, pass-through (with consumed normalized).
        java.util.List<DecodeResult> after = candidates();
        assertTrue("must produce candidates from the fixture",
                after.size() >= 1);
        assertEquals("好的组件", after.get(0).text);
        assertEquals(12, after.get(0).consumed);
    }

    @Test
    public void layer1AndLayer2DupesAreDeduped() {
        // Even without a prior selection, Layer 1 top sentence and a
        // Layer 2 multi-char word edge can return the exact same text +
        // consumed. Dedup should keep only the first.
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "98",
                r("组件", "zu'jian", 2),  // Layer 1
                r("组件", "zu'jian", 2),  // Layer 2 dup
                r("组",   "zu",      1)); // Layer 2 single
        kernel.onKey(SimeKey.digit('9'));
        kernel.onKey(SimeKey.digit('8'));
        java.util.List<DecodeResult> after = candidates();
        assertEquals(2, after.size());
        assertEquals("组件", after.get(0).text);
        assertEquals("组",   after.get(1).text);
    }

    @Test
    public void wordToCharPressSelectsNumberedCandidateThenCharacter() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "64",
                r("你好", "nihao", 2),
                r("你们", "nimen", 2));
        kernel.onKey(SimeKey.digit('6'));
        kernel.onKey(SimeKey.digit('4'));

        // A 1–9 press-hold chooses that candidate directly; there is no
        // intermediate mode in which another key must choose the phrase.
        kernel.onKey(SimeKey.wordToCharCandidate('2'));
        assertTrue(listener.committed.isEmpty());

        // The next short tap 1–4 selects the character position.
        kernel.onKey(SimeKey.digit('2'));
        assertEquals(Collections.singletonList("们"), listener.committed);
        assertEquals("", state().buffer);
    }

    @Test
    public void shortOneKeyNoLongerEntersWordToCharMode() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "64", r("你好", "nihao", 2));
        kernel.onKey(SimeKey.digit('6'));
        kernel.onKey(SimeKey.digit('4'));
        kernel.onKey(SimeKey.separator());
        assertEquals("64'", state().buffer);
        assertTrue(listener.committed.isEmpty());
    }

    @Test
    public void pinyinAltsRejectTailExpansionBeyondBuffer() {
        // Tail-expanded entries (a syllable longer than the available
        // remaining digits) cannot be picked because applyLetterPick
        // would need more digit chars than the buffer has. The kernel
        // filters them out of the alt strip even though they remain in
        // the raw[] (and thus in the candidate bar).
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "5",
                r("看", "kan", 1),   // 3 letters > 1 digit → reject
                r("拉", "la",  1));  // 2 letters > 1 digit → reject
        kernel.onKey(SimeKey.digit('5'));
        assertEquals(3, pinyinAlts().size());
        assertEquals("j", pinyinAlts().get(0).letters);
        assertEquals("k", pinyinAlts().get(1).letters);
        assertEquals("l", pinyinAlts().get(2).letters);
        // Both still appear in the candidate bar (no kernel-side filter
        // there).
        assertEquals(2, candidates().size());
    }


    @Test
    public void engineReadyReDecodesDigitsTypedDuringInitialization() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.onKey(SimeKey.digit('7'));
        kernel.onKey(SimeKey.digit('4'));
        assertTrue(candidates().isEmpty());

        decoder.putNumSentence("", "74", r("日", "ri", 2));
        kernel.onEngineReady();

        assertEquals("日", candidates().get(0).text);
        assertEquals("74", state().buffer);
    }

    @Test
    public void personalDictionaryPhraseIsFirstCandidateForItsPinyin() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("你好", "ni hao")));

        for (char digit : "64426".toCharArray()) {
            kernel.onKey(SimeKey.digit(digit));
        }

        assertFalse(candidates().isEmpty());
        assertEquals("你好", candidates().get(0).text);
        assertEquals(5, candidates().get(0).consumed);
    }


    @Test
    public void personalDictionarySnapshotIsPushedToDecoderAndEmptySnapshotClearsIt() {
        kernel.setPersonalDictionary(Arrays.asList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi"),
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("旧短语", "")));

        // The complete dictionary is stored in Java, but must not be injected
        // into native decoding while there is no qualifying input.
        assertEquals(0, decoder.userWordTexts.length);

        kernel.setPersonalDictionary(Collections.emptyList());
        assertEquals(0, decoder.userWordTexts.length);
        assertEquals(0, decoder.userWordPieces.length);
        assertEquals(0, decoder.userWordEvidence.length);
        assertEquals(0, decoder.userWordNegative.length);
        assertEquals(1, decoder.setUserWordsCalls);
    }


    @Test
    public void choosingAnotherCandidateDoesNotGloballyPenalizePersonalWord()
            throws Exception {
        File file = File.createTempFile("sime-personal-evidence-kernel", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        com.shiyu.sime.ime.engine.PersonalWordEvidenceStore evidence =
                new com.shiyu.sime.ime.engine.PersonalWordEvidenceStore(file);
        kernel.setPersonalWordEvidenceStore(evidence);
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi")));

        decoder.putNumSentence("", "54244",
                new DecodeResult("屐齿", "ji'chi", 5, new int[0], 0f, 0, 0f, true),
                new DecodeResult("疾驰", "ji'chi", 5, new int[0], 0f, 0, 0f, false));
        for (char digit : "54244".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertEquals(2.0f, decoder.userWordEvidence[0], 0.0f);
        assertEquals(0.0f, decoder.userWordNegative[0], 0.0f);

        kernel.onCandidatePick(1); // choosing 疾驰 must not penalize 屐齿 globally
        assertEquals(2.0f, decoder.userWordEvidence[0], 0.0f);
        assertEquals(0.0f, decoder.userWordNegative[0], 0.0f);

        for (char digit : "54244".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onCandidatePick(0); // explicitly choose 屐齿
        assertEquals(3.0f, decoder.userWordEvidence[0], 0.0f);
        assertEquals(0.0f, decoder.userWordNegative[0], 0.0f);

        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void engineReadyPushesTheLatestPersonalDictionarySnapshotAgain() {
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("旧词条", "jiuchi")));
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi")));

        kernel.onEngineReady();

        assertEquals(2, decoder.setUserWordsCalls);
        // Engine initialization must not re-inject every personal entry when
        // the current composition is empty.
        assertEquals(0, decoder.userWordTexts.length);
    }

    // [PD-V10]
    @Test
    public void tappedSyllableOffersOnlyThatSyllablesCharacters() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐", "ji")));
        decoder.putT9PinyinSyllables("54", "ji");
        decoder.putNumSentence("ji", "", rn("几", "ji", 2, 201),
                rn("机", "ji", 2, 202), rn("鸡", "ji", 2, 203));
        decoder.putSentence("ji", rn("几", "ji", 2, 201),
                rn("机", "ji", 2, 202), rn("鸡", "ji", 2, 203));
        decoder.putNumSentence("ji", "244", r("鸡翅", "ji'chi", 5));

        for (char d : "54".toCharArray()) kernel.onKey(SimeKey.digit(d));
        kernel.onPinyinAltPick(0);
        for (char d : "244".toCharArray()) kernel.onKey(SimeKey.digit(d));

        List<DecodeResult> list = candidates();
        assertEquals("屐", list.get(0).text);
        // [PD-V29] the engine's whole sentence that starts with the tapped syllable follows the
        // user's own entry, then every character of the tapped syllable
        assertEquals("鸡翅", list.get(1).text);
        assertTrue(list.stream().anyMatch(c -> "几".equals(c.text) && c.consumed == 2));
        assertTrue(list.stream().noneMatch(c -> "家".equals(c.text)));
    }

    // [PD-V30]
    @Test
    public void personalWordAtTheEndOfTheInputFinishesTheBestPrefixSentence() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("豆萁", "douqi")));
        decoder.putNumSentence("", "948368726", r("煮豆燃", "zhu'dou'ran", 9));
        decoder.putNumSentence("", "94836872636874",
                r("煮豆燃豆丝", "zhu'dou'ran'dou'si", 14));

        for (char d : "94836872636874".toCharArray()) kernel.onKey(SimeKey.digit(d));

        List<DecodeResult> list = candidates();
        // A partial personal-word match at the end is not eligible until a
        // left-panel syllable has been explicitly confirmed.
        assertEquals("煮豆燃豆丝", list.get(0).text);
        assertEquals(14, list.get(0).consumed);
        assertEquals("煮豆燃豆", list.get(1).text);
        assertEquals(12, list.get(1).consumed);
        assertEquals("煮豆燃", list.get(2).text);
        assertTrue(list.stream().noneMatch(c -> c.text.contains("豆萁")));
    }

    @Test
    public void personalDictionaryIsInjectedOnlyForExactInputOrConfirmedSyllable() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi")));

        for (char digit : "54".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertEquals("an unconfirmed prefix must not activate personal words",
                0, decoder.userWordTexts.length);

        for (char digit : "244".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertEquals(1, decoder.userWordTexts.length);
        assertEquals("屐齿", decoder.userWordTexts[0]);
        assertEquals("ji'chi", decoder.userWordPieces[0]);
        assertEquals(2.0f, decoder.userWordEvidence[0], 0.0f);
        assertEquals(0.0f, decoder.userWordNegative[0], 0.0f);
    }

    @Test
    public void personalDictionaryIsInjectedAfterLeftSyllableConfirmation() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi")));
        decoder.putT9PinyinSyllables("54", "ji");

        for (char digit : "54".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertEquals(0, decoder.userWordTexts.length);
        kernel.onPinyinAltPick(0);

        assertEquals(1, decoder.userWordTexts.length);
        assertEquals("屐齿", decoder.userWordTexts[0]);
        assertEquals("ji'chi", decoder.userWordPieces[0]);
    }

    @Test
    public void confirmedFuzzySyllableCanActivateMatchingPersonalWord() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("因", "yin")));
        decoder.putT9PinyinSyllables("9464", "ying");

        for (char digit : "9464".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onPinyinAltPick(0);

        assertEquals(1, decoder.userWordTexts.length);
        assertEquals("因", decoder.userWordTexts[0]);
    }

    // [PD-V5]
    @Test
    public void userTuningCanMoveAPersonalDictionaryCandidate() throws Exception {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐", "ji")));
        decoder.putNumSentence("", "54", r("里", "li", 2));
        File f = File.createTempFile("tuning", ".txt");
        f.deleteOnExit();
        kernel.setTuning(new com.shiyu.sime.ime.engine.CandidateTuning(f));

        for (char digit : "54".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        // The native candidate keeps its position; the personal-dictionary entry is a fallback.
        assertEquals("里", candidates().get(0).text);
        assertEquals("屐", candidates().get(1).text);

        kernel.onCandidateAction(1, InputKernel.CandidateAction.MOVE_UP);
        assertEquals("屐", candidates().get(0).text);

        kernel.onCandidateAction(0, InputKernel.CandidateAction.MOVE_DOWN);
        assertEquals("里", candidates().get(0).text);
    }

    // [PD-V5]
    @Test
    public void personalDictionaryDoesNotComposeAtPositionsTheDecoderNeverUses() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐", "ji")));
        // The decoder reads 5426 as "lian"; "ji" (54) would start inside it.
        decoder.putNumSentence("", "54265", r("连", "lian", 4));
        decoder.putNumSentence("", "9464", r("应", "ying", 4));
        decoder.putNumSentence("", "5426", r("怜", "lian", 4));

        for (char digit : "94645426".toCharArray()) kernel.onKey(SimeKey.digit(digit));

        assertTrue(candidates().stream().noneMatch(c -> c.text.contains("屐")));
    }



    @Test
    public void manualSyllableIsNotResegmentedWhenItsLongestReadingHasNativeEntry() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putT9PinyinSyllables("9426", "xian");
        decoder.putNumSentence("xian", "", rn("西安", "xi'an", 4, 301));
        decoder.putSentence("xian", rn("先", "xian", 4, 302));
        decoder.putSentence("xi", rn("西", "xi", 2, 303));
        decoder.putSentence("an", rn("安", "an", 2, 304));

        for (char digit : "9426".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onPinyinAltPick(0);

        assertFalse("a valid native xian syllable must not be split into xi'an",
                candidates().stream().anyMatch(c -> "西安".equals(c.text)));
    }

    @Test
    public void manualSyllableMaySplitOnlyWhenEveryPartAndWholeWordAreNative() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putT9PinyinSyllables("9426", "xian");
        decoder.putNumSentence("xian", "", rn("西安", "xi'an", 4, 311));
        decoder.putSentence("xi", rn("西", "xi", 2, 312));
        decoder.putSentence("an", rn("安", "an", 2, 313));

        for (char digit : "9426".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onPinyinAltPick(0);

        assertTrue("a complete xi'an split backed by two native syllable entries and one native word",
                candidates().stream().anyMatch(c -> "西安".equals(c.text)
                        && "xi'an".equals(c.units)));
    }

    @Test
    public void manualSyllableValidationAcceptsEnabledFuzzyPairs() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putT9PinyinSyllables("9464", "ying");
        decoder.putNumSentence("ying", "", rn("因", "yin", 4, 321));
        decoder.putSentence("ying", rn("因", "yin", 3, 322));

        for (char digit : "9464".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onPinyinAltPick(0);

        assertTrue("the enabled ing/in fuzzy pair must remain valid",
                candidates().stream().anyMatch(c -> "因".equals(c.text)));
    }

    @Test
    public void manuallyConfirmedSyllableCandidatesRankBeforeOrdinaryDecoderResults() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putNumSentence("", "64426", r("你好", "ni'hao", 5));
        decoder.putNumSentence("ni", "426",
                r("拟额", "na'e", 5), r("你饿", "ni'e", 5),
                r("你阿", "ni'a", 5));

        for (char digit : "64426".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertFalse(pinyinAlts().isEmpty());
        kernel.onPinyinAltPick(0);

        assertEquals("ni", state().buffer.substring(0, state().lettersEnd));
        assertEquals("你饿", candidates().get(0).text);
        assertEquals("你阿", candidates().get(1).text);
        assertEquals("拟额", candidates().get(2).text);
    }

    @Test
    public void tappedSingleSyllableCharactersAreRankedByNativeWordFrequency() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐", "ji")));
        decoder.putT9PinyinSyllables("54", "ji");
        decoder.putNumSentence("ji", "",
                new DecodeResult("几", "ji", 2, new int[] {1}, 1.0f),
                new DecodeResult("屐", "ji", 2, new int[] {2}, 3.0f),
                new DecodeResult("机", "ji", 2, new int[] {3}, 2.0f));

        for (char digit : "54".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        assertFalse(pinyinAlts().isEmpty());
        kernel.onPinyinAltPick(0);

        List<DecodeResult> result = candidates();
        assertEquals("屐", result.get(0).text);
        assertEquals("机", result.get(1).text);
        assertEquals("几", result.get(2).text);
    }

    @Test
    public void personalDictionaryPhraseIsFirstCandidateOnFullKeyboard() {
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("人工智能", "ren gong zhi neng")));

        for (char c : "rengongzhineng".toCharArray()) {
            kernel.onKey(SimeKey.letter(c));
        }

        assertFalse(candidates().isEmpty());
        assertEquals("人工智能", candidates().get(0).text);
    }

    @Test
    public void personalWordCombinationIsRejectedAfterChoosingCorrectPrefix() throws Exception {
        File file = File.createTempFile("sime-combination", ".txt");
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        PersonalCombinationMemory memory = new PersonalCombinationMemory(file);
        kernel.setChineseLayout(ChineseLayout.QWERTY);
        kernel.setPersonalCombinationMemory(memory);
        kernel.setPersonalDictionary(Collections.singletonList(
                new com.shiyu.sime.ime.data.QuickPhraseStore.Entry("屐齿", "jichi")));
        String pinyin = "ji'chi'de'huo'che";
        LearnedSentenceStore learned = new LearnedSentenceStore(
                new File(file.getParentFile(), "learned_sentences.txt"));
        learned.learn("QWERTY_SIMPLIFIED", "jichidehuoche", pinyin, "屐齿的火车");
        learned.learn("QWERTY_SIMPLIFIED", "jichidehuoche", pinyin, "屐齿的火车");
        kernel.setLearnedSentenceStore(learned);
        // The incorrect phrase was already learned on an earlier mistaken selection.
        // It no longer carries native personal-word provenance, so correction must
        // identify the personal word by its text + reading within the phrase.
        decoder.putSentence("jichidehuoche",
                new DecodeResult("疾驰的火车", pinyin, 13, new int[0],
                        -2.0f, 0, 0f, false));

        for (char c : "jichidehuoche".toCharArray()) kernel.onKey(SimeKey.letter(c));
        assertTrue(candidates().stream().anyMatch(c -> "屐齿的火车".equals(c.text)));
        int correctCandidateIndex = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("疾驰的火车".equals(candidates().get(i).text)) {
                correctCandidateIndex = i;
                break;
            }
        }
        assertTrue("Expected the native phrase candidate to remain available",
                correctCandidateIndex >= 0);
        kernel.onCandidatePick(correctCandidateIndex);

        assertTrue(memory.isRejected("jichidehuoche", "ji'chi", "屐齿"));
        for (char c : "jichidehuoche".toCharArray()) kernel.onKey(SimeKey.letter(c));
        assertFalse(candidates().stream().anyMatch(c -> "屐齿的火车".equals(c.text)));
        assertTrue(candidates().stream().anyMatch(c -> "疾驰的火车".equals(c.text)));
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void backspaceKeepsT9PunctuationPickerAvailableForSelection() {
        kernel.setChineseLayout(ChineseLayout.T9);
        kernel.onKey(SimeKey.numPunctuation());
        assertTrue(snap().inPunctuationPicker);
        assertFalse(candidates().isEmpty());

        kernel.onKey(SimeKey.backspace());

        assertTrue(snap().inPunctuationPicker);
        assertFalse(candidates().isEmpty());
        assertEquals(1, listener.deleted);
        kernel.onCandidatePick(4);
        assertEquals(Collections.singletonList("。"), listener.committed);
        assertFalse(snap().inPunctuationPicker);
    }


    @Test
    public void t9OneKeySeparatorsPreserveNativeWordGroupsAndUnsegmentedRanking() {
        kernel.setChineseLayout(ChineseLayout.T9);
        String input = "7426'924'74647426'568'924'568";
        String digits = input.replace("'", "");
        // The uninterrupted native decode ranks 山外... first. 潜在... is also
        // a legal homophone path, but explicit grouping must not reorder the LM.
        decoder.putNumSentence("", digits,
                rn("山外青山楼外楼", "shan'wai'qing'shan'lou'wai'lou",
                        digits.length(), 400),
                rn("潜在青山楼外楼", "qian'zai'qing'shan'lou'wai'lou",
                        digits.length(), 410));
        decoder.putNumSentence("", "7426",
                rn("山", "shan", 4, 401), rn("潜", "qian", 4, 405));
        decoder.putNumSentence("", "924",
                rn("外", "wai", 3, 402), rn("在", "zai", 3, 406));
        decoder.putNumSentence("", "74647426", rn("青山", "qing'shan", 8, 403));
        decoder.putNumSentence("", "568", rn("楼", "lou", 3, 404));
        decoder.putSentence("shan", rn("山", "shan", 2, 411));
        decoder.putSentence("wai", rn("外", "wai", 2, 412));
        decoder.putSentence("qing", rn("青", "qing", 2, 413));
        decoder.putSentence("lou", rn("楼", "lou", 2, 414));
        decoder.putSentence("qian", rn("潜", "qian", 2, 415));
        decoder.putSentence("zai", rn("在", "zai", 2, 416));

        String[] groups = input.split("'", -1);
        for (int i = 0; i < groups.length; i++) {
            for (char digit : groups[i].toCharArray()) kernel.onKey(SimeKey.digit(digit));
            if (i + 1 < groups.length) kernel.onKey(SimeKey.separator());
        }

        assertEquals("山外青山楼外楼", candidates().get(0).text);
        assertEquals(input.length(), candidates().get(0).consumed);
    }

    @Test
    public void t9SelectingCharacterAbsorbsGroupBoundaryAndDecodesNextGroup() {
        kernel.setChineseLayout(ChineseLayout.T9);
        decoder.putT9PinyinSyllables("7426", "shan");
        decoder.putNumSentence("", "7426924", rn("山外", "shan'wai", 7, 501));
        decoder.putNumSentence("shan", "924", rn("山外", "shan'wai", 7, 502));
        decoder.putNumSentence("shan", "", rn("山", "shan", 4, 503));
        decoder.putNumSentence("", "7426", rn("山", "shan", 4, 504));
        decoder.putNumSentence("", "924", rn("外", "wai", 3, 505));
        decoder.putSentence("shan", rn("山", "shan", 2, 506));
        decoder.putSentence("wai", rn("外", "wai", 2, 507));

        for (char digit : "7426".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onKey(SimeKey.separator());
        for (char digit : "924".toCharArray()) kernel.onKey(SimeKey.digit(digit));

        assertEquals("山外", candidates().get(0).text);
        assertFalse(pinyinAlts().isEmpty());
        kernel.onPinyinAltPick(0);
        int characterIndex = -1;
        for (int i = 0; i < candidates().size(); i++) {
            if ("山".equals(candidates().get(i).text)) {
                characterIndex = i;
                break;
            }
        }
        assertTrue("the manually confirmed first syllable must offer 山", characterIndex >= 0);
        kernel.onCandidatePick(characterIndex);

        assertEquals("924", state().remaining());
        assertEquals("外", candidates().get(0).text);
    }

    @Test
    public void t9OneKeyGroupRejectsAWordSynthesizedFromSeparateNativeSyllables() {
        kernel.setChineseLayout(ChineseLayout.T9);
        String input = "74647426'568";
        String digits = input.replace("'", "");
        decoder.putNumSentence("", digits,
                rn("青山楼", "qing'shan'lou", digits.length(), 420));
        // The two syllables exist independently, but the complete first group
        // has no single native dictionary token: synthesized 青山 must be rejected.
        decoder.putNumSentence("", "74647426",
                new DecodeResult("青山", "qing'shan", 8,
                        new int[] {422, 423}, 0f, 0, 0f, false));
        decoder.putNumSentence("", "568", rn("楼", "lou", 3, 426));
        decoder.putSentence("qing", rn("青", "qing", 4, 424));
        decoder.putSentence("shan", rn("山", "shan", 4, 425));
        decoder.putSentence("lou", rn("楼", "lou", 3, 427));

        for (char digit : "74647426".toCharArray()) kernel.onKey(SimeKey.digit(digit));
        kernel.onKey(SimeKey.separator());
        for (char digit : "568".toCharArray()) kernel.onKey(SimeKey.digit(digit));

        assertTrue(candidates().stream().noneMatch(c -> "青山楼".equals(c.text)));
    }

}
