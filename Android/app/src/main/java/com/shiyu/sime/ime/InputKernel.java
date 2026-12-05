package com.shiyu.sime.ime;

import com.shiyu.sime.ime.engine.DecodeResult;
import com.shiyu.sime.ime.engine.LearnedSentenceStore;
import com.shiyu.sime.ime.engine.ContextualSelectionMemory;
import com.shiyu.sime.ime.data.QuickPhraseStore;
import com.shiyu.sime.ime.engine.Decoder;
import com.shiyu.sime.ime.PinyinUtil;
import com.shiyu.sime.ime.keyboard.KeyType;
import com.shiyu.sime.ime.keyboard.SimeKey;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Input logic core. Owns the single {@link InputState} instance, dispatches
 * key and candidate events, calls into the {@link Decoder}, and notifies the
 * IME service via {@link Listener} and the UI via {@link StateObserver}.
 *
 * <p>The behaviour here is the source of truth for Android input semantics
 * and is intentionally aligned with {@code Linux/fcitx5/src/sime.cc}. See
 * {@code private/SimeAndroidRefactor.md} sections 4 and 5 for the rules.
 */
public class InputKernel {

    /**
     * Extra full-sentence alternatives to request from the decoder per
     * keystroke (Layer 1). Layer 2 single-syllable / single-char
     * alternatives are always returned in full. Mirrors Linux fcitx5
     * default {@code nbest=0}.
     */
    private static final int EXTRA_SENTENCES = 0;
    /** Upper bound of personal-dictionary candidates generated per decode. */
    private static final int PERSONAL_MAX = 64;
    /** [PD-V5] Upper bound for entry-in-long-sentence compositions (was effectively 32+). */
    private static final int PERSONAL_COMPOSE_MAX = 2;
    /**
     * [PD-V11] false = original (v5) learning: every pick is learned with its real context.
     * true = v9 behaviour: single characters and picks after a personal-dictionary gap are
     * learned without context (frequency only, no adjacency).
     */
    private static final boolean NATIVE_LEARNING_V9 = false;

    /** Number of predictions / completions to request. */
    private static final int PREDICTION_LIMIT = 10;

    /** Side effects requested by the kernel, forwarded to the IME service. */
    public interface Listener {
        /** Commit finalized text to the input connection. */
        void onCommitText(String text);

        /** Commit text and run its learning transaction after a successful host commit. */
        default void onCommitText(String text, Runnable confirmLearning) {
            onCommitText(text);
            if (confirmLearning != null) confirmLearning.run();
        }

        /** Delete {@code count} characters before the cursor (passthrough). */
        void onDeleteBefore(int count);

        /** Ask the host to execute the default enter action. */
        void onSendEnter();

        /** Optional composing text preview (may be empty). */
        void onSetComposingText(String preedit);

        /** Text-editing panel action: cursor move, select, cut/copy/paste... */
        default void onEditAction(String action) {}
    }

    /** UI subscribes to immutable snapshots. */
    public interface StateObserver {
        void onStateChanged(Snapshot snapshot);
    }

    /** Immutable snapshot of all UI-visible state. */
    public static final class Snapshot {
        public final InputState state;
        public final List<DecodeResult> candidates;
        public final List<PinyinAlt> pinyinAlts;
        public final String topUnits;
        public final KeyboardMode mode;
        public final ChineseLayout chineseLayout;
        public final String englishBuffer;
        /** True while the candidate strip is showing the T9 "1 key"
         *  punctuation picker. Treated by the UI like prediction mode
         *  (right-edge button becomes "×" to dismiss). */
        public final boolean inPunctuationPicker;
        /** Candidate temporarily selected by the 250ms T9 以词定字 gesture; -1 when inactive. */
        public final int wordToCharCandidateIndex;

        public Snapshot(InputState state, List<DecodeResult> candidates,
                 List<PinyinAlt> pinyinAlts, String topUnits,
                 KeyboardMode mode, ChineseLayout chineseLayout,
                 String englishBuffer) {
            this(state, candidates, pinyinAlts, topUnits, mode,
                    chineseLayout, englishBuffer, false, -1);
        }

        public Snapshot(InputState state, List<DecodeResult> candidates,
                 List<PinyinAlt> pinyinAlts, String topUnits,
                 KeyboardMode mode, ChineseLayout chineseLayout,
                 String englishBuffer, boolean inPunctuationPicker) {
            this(state, candidates, pinyinAlts, topUnits, mode, chineseLayout,
                    englishBuffer, inPunctuationPicker, -1);
        }

        public Snapshot(InputState state, List<DecodeResult> candidates,
                 List<PinyinAlt> pinyinAlts, String topUnits,
                 KeyboardMode mode, ChineseLayout chineseLayout,
                 String englishBuffer, boolean inPunctuationPicker,
                 int wordToCharCandidateIndex) {
            this.state = state;
            this.candidates = candidates;
            this.pinyinAlts = pinyinAlts;
            this.topUnits = topUnits;
            this.mode = mode;
            this.chineseLayout = chineseLayout;
            this.englishBuffer = englishBuffer;
            this.inPunctuationPicker = inPunctuationPicker;
            this.wordToCharCandidateIndex = wordToCharCandidateIndex;
        }
    }

    private final Decoder decoder;
    private final InputState state = new InputState();
    private final Runner engineRunner;
    private final Runner mainRunner;

    private interface Runner {
        void post(Runnable r);
        void quitSafely();
    }

    private static final class HandlerRunner implements Runner {
        private final Handler handler;
        private final HandlerThread thread;

        HandlerRunner(Handler handler, HandlerThread thread) {
            this.handler = handler;
            this.thread = thread;
        }

        @Override
        public void post(Runnable r) {
            handler.post(r);
        }

        @Override
        public void quitSafely() {
            if (thread != null) thread.quitSafely();
        }
    }

    private static final class DirectRunner implements Runner {
        @Override
        public void post(Runnable r) {
            r.run();
        }

        @Override
        public void quitSafely() {
            // no-op
        }
    }

    /** Persisted preference; the settings UI will expose it separately. */
    private boolean autoSpaceEnglishWords = true;
    /** Tracks the committed prediction context, not arbitrary host-app text. */
    private boolean previousCommitEndsWithAsciiWord = false;

    private KeyboardMode mode = KeyboardMode.CHINESE;
    private KeyboardMode previousMode = KeyboardMode.CHINESE;
    /** Return to Chinese T9 after the user picks a symbol from its 符号 key. */
    private boolean returnToT9ChineseAfterSymbol;

    /**
     * Helper that used to also include ADD_PHRASE; kept here so the
     * existing call sites stay terse. Compose-state is now tracked in
     * {@link com.shiyu.sime.ime.InputView#composing} independent of
     * kernel mode (so language toggle from CHINESE↔ENGLISH during
     * composing doesn't dismiss the overlay).
     */
    private boolean isChineseLike() {
        return mode == KeyboardMode.CHINESE;
    }
    private ChineseLayout chineseLayout = ChineseLayout.T9;
    private boolean predictionEnabled = false;
    private boolean traditionalEnabled = false;
    private com.shiyu.sime.ime.data.TraditionalConverter tradConverter;
    /** Set true while the user is in a password / OTP / "no personalized
     *  learning" field. Suppresses prediction without changing the user's
     *  saved pref — flips back automatically when the field changes. */
    private boolean privateField = false;

    private List<DecodeResult> candidates = Collections.emptyList();
    private List<QuickPhraseStore.Entry> personalDictionary = Collections.emptyList();

    /**
     * Recently decoded composition states. Backspace commonly returns to an
     * exact earlier buffer, so restore the complete candidate snapshot rather
     * than running the native lattice decoder again.
     */
    private static final int DECODE_CACHE_LIMIT = 32;
    private static final class DecodedSnapshot {
        final List<DecodeResult> candidates;
        final List<PinyinAlt> pinyinAlts;
        final String topUnits;

        DecodedSnapshot(List<DecodeResult> candidates,
                        List<PinyinAlt> pinyinAlts, String topUnits) {
            this.candidates = new ArrayList<>(candidates);
            this.pinyinAlts = new ArrayList<>(pinyinAlts);
            this.topUnits = topUnits;
        }
    }
    private final LinkedHashMap<String, DecodedSnapshot> decodeCache =
            new LinkedHashMap<String, DecodedSnapshot>(DECODE_CACHE_LIMIT, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, DecodedSnapshot> eldest) {
                    return size() > DECODE_CACHE_LIMIT;
                }
            };

    private void clearDecodeCache() {
        decodeCache.clear();
    }

    /** [PD-V7] Drop cached candidate lists after learned data was cleared. */
    public void clearCaches() {
        engineRunner.post(() -> { clearDecodeCache(); redecodeAndPublish(); });
    }

    /**
     * [PD-V10/V11] The first undecided syllable(s) were tapped in the left panel, so they are as
     * certain as full-keyboard input. Let k be the number of consecutive tapped syllables from
     * the start. Candidates, in this order: words the user learned for exactly that reading,
     * personal-dictionary entries with exactly that reading (or the first syllable alone),
     * engine words of exactly k syllables, then every character of the first syllable.
     * Returns null when the first undecided syllable was not tapped by the user.
     */
    private List<DecodeResult> tappedSyllableCandidates(String start, int startStripped) {
        String[] fixed = splitConfirmedPinyin(start);
        if (fixed.length == 0) return null;
        boolean[] manual = manualSyllableFlags(fixed.length);
        int k = 0;
        while (k < fixed.length && manual[k]) k++;
        if (k == 0) return null;
        String[] run = new String[k];
        StringBuilder compactBuilder = new StringBuilder();
        for (int i = 0; i < k; i++) {
            run[i] = fixed[i].toLowerCase(java.util.Locale.ROOT);
            if (run[i].isEmpty()) return null;
            compactBuilder.append(run[i]);
        }
        String compact = compactBuilder.toString();
        String joined = String.join("'", run);
        int consumedRun = consumedForLetters(compact.length());
        int consumedFirst = consumedForLetters(run[0].length());
        if (consumedRun <= 0 || consumedFirst <= 0) return null;

        List<DecodeResult> list = new ArrayList<>();
        java.util.HashSet<String> seenTexts = new java.util.HashSet<>();

        if (!privateField && learnedSentenceStore != null) {
            for (LearnedSentenceStore.Entry e
                    : learnedSentenceStore.findByPinyin(learnedLayoutId(), compact)) {
                if (tuning != null && tuning.isBlocked(e.text)) continue;
                if (seenTexts.add(e.text)) list.add(new DecodeResult(e.text, joined, consumedRun));
            }
            // [PD-V12] Also match by the typed key code, in case a word was learned with a
            // differently formatted reading: same keys, one character per tapped syllable.
            for (LearnedSentenceStore.Entry e : learnedSentenceStore.find(
                    learnedLayoutId(), encodeT9(compact))) {
                if (e.text == null || e.text.codePointCount(0, e.text.length()) != k) continue;
                if (tuning != null && tuning.isBlocked(e.text)) continue;
                String ep = e.pinyin == null ? "" : e.pinyin.replace("'", "").toLowerCase();
                if (!ep.isEmpty() && !ep.equals(compact)) continue;
                if (seenTexts.add(e.text)) list.add(new DecodeResult(e.text, joined, consumedRun));
            }
        }
        for (QuickPhraseStore.Entry entry : personalDictionary) {
            if (entry.text.isEmpty() || entry.pinyin.isEmpty()) continue;
            if (tuning != null && tuning.isBlocked(entry.text)) continue;
            if (entry.pinyin.equals(compact)) {
                if (seenTexts.add(entry.text)) list.add(new DecodeResult(entry.text, joined, consumedRun));
            } else if (k > 1 && entry.pinyin.equals(run[0])) {
                if (seenTexts.add(entry.text)) list.add(new DecodeResult(entry.text, run[0], consumedFirst));
            }
        }
        List<DecodeResult> words = new ArrayList<>();
        List<DecodeResult> chars = new ArrayList<>();
        for (DecodeResult r : decoder.decodeNumSentence(joined, "", 0)) {
            if (r == null || r.text == null || r.text.isEmpty()) continue;
            if (tuning != null && tuning.isBlocked(r.text)) continue;
            int count = r.text.codePointCount(0, r.text.length());
            if (count == k && r.consumed == joined.length()) {
                if (seenTexts.add(r.text)) {
                    words.add(new DecodeResult(r.text, joined, consumedRun, r.tokenIds,
                            r.score, r.fuzzyMatchCount, r.fuzzyPenalty));
                }
            } else if (count == 1 && r.consumed == run[0].length()) {
                if (seenTexts.add(r.text)) {
                    chars.add(new DecodeResult(r.text, run[0], consumedFirst, r.tokenIds,
                            r.score, r.fuzzyMatchCount, r.fuzzyPenalty));
                }
            }
        }
        list.addAll(words);
        list.addAll(chars);
        return list.isEmpty() ? null : list;
    }

    // [PD-V5] delete-entry cleanup: forget what was learned from a removed entry
    public void purgePersonalEntry(QuickPhraseStore.Entry removed) {
        if (removed == null || removed.text.isEmpty() || removed.pinyin.isEmpty()) return;
        final String text = removed.text;
        final String pinyin = removed.pinyin;
        engineRunner.post(() -> {
            if (learnedSentenceStore != null) learnedSentenceStore.removeInvolving(text, pinyin);
            if (contextualSelectionMemory != null) {
                contextualSelectionMemory.removeInvolving(text, pinyin);
            }
            if (tuning != null) tuning.removeRulesInvolving(text, pinyin);
            for (int i = pendingContextChoices.size() - 1; i >= 0; i--) {
                PendingContextChoice choice = pendingContextChoices.get(i);
                if (com.shiyu.sime.ime.engine.PersonalEntryMatcher.involves(
                        choice.text, choice.pinyin, text, pinyin)) {
                    pendingContextChoices.remove(i);
                }
            }
            clearDecodeCache();
        });
    }

    /** Replace the user dictionary snapshot without blocking the UI thread. */
    public void setPersonalDictionary(List<QuickPhraseStore.Entry> entries) {
        List<QuickPhraseStore.Entry> copy = entries == null
                ? Collections.emptyList() : new ArrayList<>(entries);
        engineRunner.post(() -> { personalDictionary = copy; clearDecodeCache(); });
    }
    /**
     * True when the candidate list is showing T9 "1 key" punctuation
     * options instead of decoded hanzi. Picking commits the punctuation
     * directly; any other key dismisses the picker first.
     */
    private boolean inPunctuationPicker = false;

    /** Two-stage T9 phrase-to-character selection: candidate first, character second. */
    private boolean inWordToCharMode = false;
    private boolean choosingWordToCharCharacter = false;
    private String wordToCharPhrase = "";
    private int wordToCharCandidateIndex = -1;

    /** Punctuation shown by the T9 "1 key" picker, in display order. */
    private static final String[] T9_NUM_PUNCTUATION = {
            "@", "#", "*", "～", "(", ")", "——", "“", "”", "……"
    };
    private List<PinyinAlt> pinyinAlts = Collections.emptyList();
    /** Segmented pinyin string of the current top candidate, for preedit. */
    private String topUnits = "";

    /** Token IDs of each selection, parallel with state.selections. */
    private final List<int[]> selectionTokenIds = new ArrayList<>();
    /** [PD-V9] Character count of each selection, parallel to selectionTokenIds. */
    private final List<Integer> selectionCharCounts = new ArrayList<>();

    /** English keyboard buffer (not yet committed). */
    private final StringBuilder englishBuffer = new StringBuilder();

    /**
     * A possible segmentation of the leading digits into pinyin letters.
     * Shown in the T9 left strip while input is active.
     */
    public static final class PinyinAlt {
        /** Display string without separators, e.g. {@code "ni"}. */
        public final String letters;
        /** Segmented string with {@code '} separators, e.g. {@code "ni'hao"}. */
        public final String units;
        /** How many digits this alternative consumes from the digit region. */
        public final int digitCount;

        public PinyinAlt(String letters, String units, int digitCount) {
            this.letters = letters;
            this.units = units;
            this.digitCount = digitCount;
        }
    }

    private Listener listener;
    private StateObserver observer;

    public InputKernel(Decoder decoder) {
        this.decoder = decoder;
        HandlerThread engineThread = new HandlerThread("sime-engine");
        engineThread.start();
        this.engineRunner = new HandlerRunner(
                new Handler(engineThread.getLooper()), engineThread);
        this.mainRunner = new HandlerRunner(
                new Handler(Looper.getMainLooper()), null);
        state.maxContextIds = decoder.contextSize();
    }

    InputKernel(Decoder decoder, boolean synchronous) {
        this.decoder = decoder;
        if (synchronous) {
            this.engineRunner = new DirectRunner();
            this.mainRunner = new DirectRunner();
        } else {
            HandlerThread engineThread = new HandlerThread("sime-engine");
            engineThread.start();
            this.engineRunner = new HandlerRunner(
                    new Handler(engineThread.getLooper()), engineThread);
            this.mainRunner = new HandlerRunner(
                    new Handler(Looper.getMainLooper()), null);
        }
        state.maxContextIds = decoder.contextSize();
    }

    // ===== Lifecycle =====

    public void attach(Listener l, StateObserver o) {
        this.listener = l;
        this.observer = o;
    }

    public void detach() {
        this.listener = null;
        this.observer = null;
        engineRunner.post(decoder::flushUserSentence);
        engineRunner.quitSafely();
    }

    public void onStartInput() {
        engineRunner.post(this::resetAll);
    }

    /** Reset every transient input mode after the IME window returns to foreground. */
    public void resetToDefault() {
        engineRunner.post(() -> {
            // Remove any unfinished preedit without committing it to the host.
            fireSetComposingText("");
            mode = KeyboardMode.CHINESE;
            previousMode = KeyboardMode.CHINESE;
            chineseLayout = ChineseLayout.T9;
            returnToT9ChineseAfterSymbol = false;
            state.clearContext();
            resetAll();
        });
    }

    public void onFinishInput() {
        engineRunner.post(() -> {
            resetAll();
            // Persist any pending learns at session end so we don't lose
            // them if the IME process is reaped without onDestroy.
            decoder.flushUserSentence();
        });
    }

    // ===== State accessors =====

    /** Only for creating initial snapshot before engine thread starts. */
    public ChineseLayout getInitialChineseLayout() { return chineseLayout; }

    public void setChineseLayout(ChineseLayout l) {
        engineRunner.post(() -> { this.chineseLayout = l; clearDecodeCache(); });
    }

    public void setPredictionEnabled(boolean enabled) {
        engineRunner.post(() -> {
            this.predictionEnabled = enabled;
            if (!enabled && state.predicting) {
                exitPrediction();
                publish();
            }
        });
    }

    public void setTraditionalEnabled(boolean enabled) {
        engineRunner.post(() -> {
            this.traditionalEnabled = enabled;
            clearDecodeCache();
            // Re-publish with trad-mapped candidate text (or simp if off).
            publish();
        });
    }

    /** Kept for compatibility; automatic English word spacing is removed. */
    public void setAutoSpaceEnglishWords(boolean enabled) {
        engineRunner.post(() -> this.autoSpaceEnglishWords = enabled);
    }

    /** Public hook for the candidates bar's "×" button: drop the
     *  current prediction strip without committing anything. */
    public void dismissPredictions() {
        engineRunner.post(() -> {
            if (state.predicting) {
                exitPrediction();
                publish();
            }
        });
    }

    /** Same idea for the T9 "1 key" punctuation strip. */
    public void dismissPunctuationPickerPublic() {
        engineRunner.post(() -> {
            if (inPunctuationPicker) {
                dismissPunctuationPicker(/*publish=*/true);
            }
        });
    }

    public void setPrivateField(boolean privateField) {
        engineRunner.post(() -> {
            if (this.privateField == privateField) return;
            this.privateField = privateField;
            clearDecodeCache();
            // Bail out of any active prediction when entering a sensitive
            // field; restore on the next non-sensitive focus naturally
            // (predictions are demand-shown).
            if (privateField && state.predicting) {
                exitPrediction();
                publish();
            }
        });
    }

    public void setTraditionalConverter(
            com.shiyu.sime.ime.data.TraditionalConverter c) {
        this.tradConverter = c;
    }

    /**
     * Commit raw text without changing the keyboard mode. Used by the
     * personal dictionary / clipboard panels and other panels
     * that emit literal characters.
     */
    public void commitTextRaw(String text) {
        if (text == null || text.isEmpty()) return;
        engineRunner.post(() -> fireCommitText(text));
    }

    /**
     * Commit text picked from a sub-panel (quick-phrase / clipboard /
     * other panels). Flushes any in-flight composition the same way a
     * language switch does, commits the picked text verbatim, and
     * returns to the mode the user came from.
     */
    public void commitPanelText(String text) {
        if (text == null || text.isEmpty()) return;
        engineRunner.post(() -> {
            // Flush any current Chinese composition to keep state clean.
            if (isChineseLike() && !state.buffer.isEmpty()) {
                String committed = state.committedText();
                String tail = !candidates.isEmpty()
                        ? tradTextOf(candidates.get(0))
                        : state.remaining();
                flushPendingContextChoices();
                fireCommitText(committed + tail);
                resetInput();
            }
            if (mode == KeyboardMode.ENGLISH && englishBuffer.length() > 0) {
                commitEnglishBuffer();
            }
            fireCommitText(text);
            switchModeInternal(previousMode);
        });
    }

    // ===== Key dispatch (posts to engine thread) =====

    public void onKey(SimeKey key) {
        if (key == null) return;
        pendingKeys.incrementAndGet();
        engineRunner.post(() -> {
            pendingKeys.decrementAndGet();
            onKeyInternal(key);
        });
    }

    /** Re-run decoding after the native engine finishes asynchronous startup. */
    public void onEngineReady() {
        engineRunner.post(() -> {
            state.maxContextIds = decoder.contextSize();
            clearDecodeCache();
            if (isChineseLike() && !state.buffer.isEmpty()) {
                redecodeAndPublish();
            }
        });
    }

    /** Unified candidate pick — routes by mode on the engine thread. */
    public void onCandidatePick(int index) {
        engineRunner.post(() -> {
            flushStaleDecode();
            if (mode == KeyboardMode.ENGLISH) {
                onEnglishCompletionPickInternal(index);
            } else {
                onHanziCandidatePickInternal(index);
            }
        });
    }

    /** Actions of the candidate long-press menu. */
    public enum CandidateAction { MOVE_UP, MOVE_DOWN, BLOCK, MOVE_FIRST, MOVE_LAST }

    private com.shiyu.sime.ime.engine.CandidateTuning tuning;
    private LearnedSentenceStore learnedSentenceStore;
    private ContextualSelectionMemory contextualSelectionMemory;

    /** A manually chosen segment held until the completed composition is committed. */
    private static final class PendingContextChoice {
        final String pinyin;
        final String text;
        final int[] context;
        final int[] tokenIds;
        PendingContextChoice(String pinyin, String text, int[] context, int[] tokenIds) {
            this.pinyin = pinyin;
            this.text = text;
            this.context = context;
            this.tokenIds = tokenIds == null ? new int[0] : tokenIds.clone();
        }
    }
    private final List<PendingContextChoice> pendingContextChoices = new ArrayList<>();
    /** Learning writes are attached to the next successful explicit text commit. */
    private final List<Runnable> pendingLearningActions = new ArrayList<>();

    // ===== Coalescing of rapid typing =====
    /**
     * Keys posted to the engine thread but not started yet. When more keys
     * are already queued behind the one being handled, decoding for it is
     * pointless (its candidates would be replaced a few milliseconds later),
     * so it is skipped; only the last key of a burst decodes and publishes.
     */
    private final java.util.concurrent.atomic.AtomicInteger pendingKeys =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Engine thread only: the state changed but its decode was skipped. */
    private boolean decodeStale = false;

    /** Make sure candidates match the state before anything reads them. */
    private void flushStaleDecode() {
        if (!decodeStale) return;
        decodeStale = false;
        redecodeAndPublish();
    }

    private void redecodeAndPublishCoalesced() {
        if (pendingKeys.get() > 0) {
            decodeStale = true;
            return;
        }
        decodeStale = false;
        redecodeAndPublish();
    }


    /** Rules store used by the long-press menu (null disables the menu). */
    public void setTuning(com.shiyu.sime.ime.engine.CandidateTuning t) {
        engineRunner.post(() -> { this.tuning = t; clearDecodeCache(); });
    }

    /** Install the persistent store for complete sentences selected by the user. */
    public void setLearnedSentenceStore(LearnedSentenceStore store) {
        engineRunner.post(() -> { this.learnedSentenceStore = store; clearDecodeCache(); });
    }

    /** Install the independent memory for manually selected words and context. */
    public void setContextualSelectionMemory(ContextualSelectionMemory memory) {
        engineRunner.post(() -> { this.contextualSelectionMemory = memory; clearDecodeCache(); });
    }

    /** Whether the candidate at the current strip can be reordered. */
    public boolean canTuneCandidates() {
        return tuning != null && mode == KeyboardMode.CHINESE
                && !state.predicting && !inPunctuationPicker
                && !state.buffer.isEmpty();
    }

    /** Candidate long-press menu entry point (升序/降序/屏蔽/首位/末尾). */
    public void onCandidateAction(int index, CandidateAction action) {
        engineRunner.post(() -> {
            flushStaleDecode();
            if (!canTuneCandidates()) return;
            if (index < 0 || index >= candidates.size()) return;
            List<DecodeResult> view = new ArrayList<>(candidates);
            switch (action) {
                case MOVE_UP:    tuning.moveUp(view, index); break;
                case MOVE_DOWN:  tuning.moveDown(view, index); break;
                case MOVE_FIRST: tuning.moveToFirst(view, index); break;
                case MOVE_LAST:  tuning.moveToLast(view, index); break;
                case BLOCK:      tuning.block(view.get(index).text); break;
            }
            clearDecodeCache();
            redecodeAndPublish();
        });
    }

    /** [PD-V18] Drag-and-drop: move the candidate at {@code from} to position {@code to}. */
    public void onCandidateMove(int from, int to) {
        engineRunner.post(() -> {
            flushStaleDecode();
            if (!canTuneCandidates()) return;
            if (from < 0 || to < 0 || from >= candidates.size() || to >= candidates.size()
                    || from == to) return;
            tuning.moveTo(new ArrayList<>(candidates), from, to);
            clearDecodeCache();
            redecodeAndPublish();
        });
    }

    /** English mode: tap on the highlighted "current word" cell —
     *  commit the buffer literally as if user pressed space. */
    public void onEnglishLiteralCommit() {
        engineRunner.post(() -> {
            flushStaleDecode();
            if (mode == KeyboardMode.ENGLISH && englishBuffer.length() > 0) {
                commitEnglishBuffer();
            }
        });
    }

    private void onKeyInternal(SimeKey key) {
        if (key.type == KeyType.WORD_TO_CHAR_CANDIDATE) {
            // The 250ms press gesture is only used to choose the phrase.
            // Once a phrase is selected, further holds cannot replace it.
            if (!inWordToCharMode && key.ch >= '1' && key.ch <= '9') {
                selectWordToCharCandidate(key.ch - '1');
            }
            return;
        }
        if (inWordToCharMode) {
            // Stage 2: ordinary short taps 1–4 select a character from
            // the phrase selected by the preceding 1–9 press gesture.
            if (key.type == KeyType.SEPARATOR) {
                pickWordCharacter(0);
                return;
            }
            if (key.type == KeyType.DIGIT && key.ch >= '2' && key.ch <= '4') {
                pickWordCharacter(key.ch - '1');
                return;
            }
            if (key.type == KeyType.DIGIT && key.ch >= '5' && key.ch <= '9') {
                return; // Unsupported character index; keep the second stage active.
            }
            // Non-selection keys leave the mode and continue with normal handling.
            inWordToCharMode = false;
            choosingWordToCharCharacter = false;
            wordToCharPhrase = "";
            wordToCharCandidateIndex = -1;
        }
        if (key.type != KeyType.LETTER && key.type != KeyType.DIGIT
                && key.type != KeyType.SEPARATOR) {
            flushStaleDecode();
        }
        if (inPunctuationPicker
                && key.type != KeyType.NUM_PUNCTUATION
                && key.type != KeyType.BACKSPACE) {
            // Backspace edits the host text but must leave the 1-key
            // punctuation candidates active so the user can still pick
            // a symbol immediately afterward.
            dismissPunctuationPicker(/*publish=*/true);
        }
        switch (key.type) {
            case LETTER:          handleLetter(key.ch); break;
            case DIRECT_LETTER:   fireCommitText(String.valueOf(key.ch)); break;
            case DIGIT:           handleDigit(key.ch); break;
            case WORD_TO_CHAR_CANDIDATE: break; // handled before normal dispatch
            case SEPARATOR:       handleSeparator(); break;
            case SPACE:           handleSpace(); break;
            case ENTER:           handleEnter(); break;
            case BACKSPACE:       handleBackspace(); break;
            case CLEAR:           resetAll(); break;
            case PUNCTUATION:     handlePunctuation(key.text); break;
            case NUM_PUNCTUATION: showPunctuationPicker(); break;
            case TO_NUMBER:
                returnToT9ChineseAfterSymbol = false;
                switchModeInternal(KeyboardMode.NUMBER);
                break;
            case TO_SYMBOL:
                returnToT9ChineseAfterSymbol = mode == KeyboardMode.CHINESE
                        && chineseLayout == ChineseLayout.T9;
                switchModeInternal(KeyboardMode.SYMBOL);
                break;
            case TO_BACK:
                returnToT9ChineseAfterSymbol = false;
                switchModeInternal(previousMode);
                break;
            case TOGGLE_LANG:     handleToggleLang(); break;
            case EDIT:            fireEditAction(key.text); break;
        }
    }

    // ===== Listener fire methods (post to main thread) =====

    private void fireEditAction(String action) {
        if (action == null) return;
        mainRunner.post(() -> { if (listener != null) listener.onEditAction(action); });
    }

    private void fireCommitText(String text) {
        clearDecodeCache();
        decoder.onUserCommit(text);
        final List<Runnable> actions = new ArrayList<>(pendingLearningActions);
        pendingLearningActions.clear();
        Runnable confirmLearning = actions.isEmpty() ? null : () -> engineRunner.post(() -> {
            for (Runnable action : actions) action.run();
            decoder.flushUserSentence();
            clearDecodeCache();
        });
        mainRunner.post(() -> {
            if (listener != null) listener.onCommitText(text, confirmLearning);
        });
    }
    private void fireDeleteBefore(int count) {
        mainRunner.post(() -> { if (listener != null) listener.onDeleteBefore(count); });
    }
    private void fireSendEnter() {
        mainRunner.post(() -> { if (listener != null) listener.onSendEnter(); });
    }
    private void fireSetComposingText(String text) {
        mainRunner.post(() -> { if (listener != null) listener.onSetComposingText(text); });
    }

    private void showPunctuationPicker() {
        // The T9 1-key picker is a toggle: tapping 1 again closes it.
        if (inPunctuationPicker) {
            dismissPunctuationPicker(/*publish=*/true);
            return;
        }
        if (!isChineseLike()) {
            fireCommitText(T9_NUM_PUNCTUATION[0]);
            return;
        }
        // T9: while composing, the 1 key inserts a separator instead
        // of opening the punctuation picker (mirrors Linux sime.cc).
        if (chineseLayout == ChineseLayout.T9 && !state.buffer.isEmpty()) {
            handleSeparator();
            return;
        }
        java.util.ArrayList<DecodeResult> out =
                new java.util.ArrayList<>(T9_NUM_PUNCTUATION.length);
        for (String p : T9_NUM_PUNCTUATION) {
            out.add(new DecodeResult(p, "", 0));
        }
        candidates = out;
        topUnits = "";
        pinyinAlts = Collections.emptyList();
        inPunctuationPicker = true;
        publish();
    }

    private void dismissPunctuationPicker(boolean publish) {
        if (!inPunctuationPicker) return;
        inPunctuationPicker = false;
        candidates = Collections.emptyList();
        if (publish) publish();
    }

    // ===== Letter / digit =====

    private void handleLetter(char c) {
        if (mode == KeyboardMode.ENGLISH) {
            // English mode is literal input on both QWERTY and T9 layouts:
            // commit each tapped letter immediately and never show predictions.
            exitPrediction();
            if (englishBuffer.length() > 0) commitEnglishBuffer();
            String literal = String.valueOf(c);
            fireCommitText(literal);
            previousCommitEndsWithAsciiWord = endsWithAsciiWord(literal);
            candidates = Collections.emptyList();
            publish();
            return;
        }
        if (!isChineseLike()) {
            fireCommitText(String.valueOf(c));
            return;
        }
        // QWERTY or T9 fallback letter: insert at lettersEnd, extend the
        // letter region. For QWERTY lettersEnd == buffer.length() so this
        // is equivalent to append.
        String buf = state.buffer;
        state.buffer = buf.substring(0, state.lettersEnd)
                + c
                + buf.substring(state.lettersEnd);
        state.lettersEnd += 1;
        state.cursor = state.lettersEnd;
        redecodeAndPublishCoalesced();
    }

    private void handleDigit(char c) {
        if (!isChineseLike() || chineseLayout != ChineseLayout.T9) {
            fireCommitText(String.valueOf(c));
            return;
        }
        // T9 digit: append to the end of the buffer (after any letters).
        state.buffer = state.buffer + c;
        state.cursor = state.buffer.length();
        redecodeAndPublishCoalesced();
    }

    private void handleSeparator() {
        if (mode == KeyboardMode.ENGLISH) {
            // Punctuation is literal in English mode on both layouts.
            if (englishBuffer.length() > 0) commitEnglishBuffer();
            fireCommitText("'");
            previousCommitEndsWithAsciiWord = false;
            candidates = Collections.emptyList();
            publish();
            return;
        }
        if (!isChineseLike()) {
            fireCommitText("'");
            return;
        }
        // Mirror Linux sime.cc L493: only respond when buffer is non-empty.
        if (state.buffer.isEmpty()) return;
        // Collapse consecutive separators — two '\'' in a row would just
        // grow the decoder net without changing any segmentation.
        if (state.buffer.charAt(state.buffer.length() - 1) == '\'') return;
        // T9: append '\'' to the digit tail as a hard syllable boundary.
        // It stays literal in the buffer and is honored by the C++
        // decoder (InitNumNet / DecodeNumSentence).
        // QWERTY: insert at lettersEnd (which equals buffer length for
        // pure letter input), keeping the old behavior.
        if (chineseLayout == ChineseLayout.T9
                && state.lettersEnd < state.buffer.length()) {
            state.buffer = state.buffer + '\'';
            state.cursor = state.buffer.length();
        } else {
            String buf = state.buffer;
            state.buffer = buf.substring(0, state.lettersEnd)
                    + '\''
                    + buf.substring(state.lettersEnd);
            state.lettersEnd += 1;
            state.cursor = state.lettersEnd;
        }
        redecodeAndPublishCoalesced();
    }

    // ===== Space / Enter =====

    private void handleSpace() {
        if (mode == KeyboardMode.ENGLISH) {
            if (englishBuffer.length() > 0) {
                // Commit the word only; no trailing space is added.
                commitEnglishBuffer();
            } else {
                fireCommitText(" ");
            }
            return;
        }
        if (state.predicting) {
            if (!candidates.isEmpty()) {
                onPredictionPickInternal(0);
            }
            return;
        }
        if (state.buffer.isEmpty()) {
            fireCommitText(" ");
            return;
        }
        if (!candidates.isEmpty()) {
            onHanziCandidatePickInternal(0);
        }
    }

    private void handleEnter() {
        if (mode == KeyboardMode.ENGLISH) {
            if (englishBuffer.length() > 0) {
                // Confirm the word only; no trailing space is added.
                commitEnglishBuffer();
            } else {
                fireSendEnter();
            }
            return;
        }
        if (state.predicting) {
            exitPrediction();
            publish();
            fireSendEnter();
            return;
        }
        if (state.buffer.isEmpty()) {
            fireSendEnter();
            return;
        }
        // Commit what the user actually sees in the preedit:
        //   already-picked hanzi + the decoded pinyin letters.
        // For T9 input "743663" this commits "shenme" (the displayed
        // letters) instead of the raw digits, but for "94'26" it
        // commits "xi'an" — the user-typed separator is preserved
        // while decoder-inserted separators are dropped.
        String tail;
        if (chineseLayout == ChineseLayout.T9
                && topUnits != null && !topUnits.isEmpty()) {
            tail = mergeUnitsWithRawSeparators(state.remaining(), topUnits);
        } else {
            tail = state.remaining();
        }
        String out = state.committedText() + tail;
        flushPendingContextChoices();
        fireCommitText(out);
        resetAll();
    }

    /**
     * Walk {@code units} (decoder-segmented pinyin, e.g. "shen'me" or
     * "xi'an") in lockstep with {@code raw} (the user's actual buffer
     * — digits + any user-typed separators). Letters from units are
     * always emitted, but a {@code '} from units is kept only when
     * the corresponding position in raw also has a {@code '}. Decoder-
     * inserted separators are dropped.
     */
    private static String mergeUnitsWithRawSeparators(String raw, String units) {
        StringBuilder sb = new StringBuilder(units.length());
        int bi = 0;
        for (int ui = 0; ui < units.length(); ui++) {
            char u = units.charAt(ui);
            if (u == '\'') {
                if (bi < raw.length() && raw.charAt(bi) == '\'') {
                    sb.append('\'');
                    bi++;
                }
            } else {
                sb.append(u);
                if (bi < raw.length() && raw.charAt(bi) != '\'') {
                    bi++;
                }
            }
        }
        return sb.toString();
    }

    // ===== Backspace =====

    private void handleBackspace() {
        if (mode == KeyboardMode.ENGLISH) {
            if (englishBuffer.length() > 0) {
                englishBuffer.deleteCharAt(englishBuffer.length() - 1);
                fireSetComposingText(englishBuffer.toString());
                if (englishBuffer.length() > 0) {
                    refreshEnglishCompletions();
                } else {
                    candidates = Collections.emptyList();
                    publish();
                }
            } else {
                fireDeleteBefore(1);
            }
            return;
        }
        if (state.predicting) {
            exitPrediction();
            publish();
            return;
        }
        if (state.buffer.isEmpty() && state.selections.isEmpty()) {
            fireDeleteBefore(1);
            return;
        }

        InputAction top = state.undoStack.peek();
        if (top != null) {
            // An action-level undo is always preferred to raw byte delete.
            state.cancel();
            if (top.type == InputAction.Type.HANZI_PICK) {
                removeLastPendingContextChoice();
                if (!selectionTokenIds.isEmpty()) {
                    selectionTokenIds.remove(selectionTokenIds.size() - 1);
                }
                if (!selectionCharCounts.isEmpty()) {
                    selectionCharCounts.remove(selectionCharCounts.size() - 1);
                }
            }
        } else if (!state.buffer.isEmpty()) {
            // No action on the stack — drop the last char of buffer. If
            // it was inside the letter region, shrink lettersEnd.
            int len = state.buffer.length();
            state.buffer = state.buffer.substring(0, len - 1);
            if (state.lettersEnd > state.buffer.length()) {
                state.lettersEnd = state.buffer.length();
            }
            if (state.cursor > state.buffer.length()) {
                state.cursor = state.buffer.length();
            }
        } else if (!state.selections.isEmpty()) {
            // Degenerate fallback: pop a selection.
            state.selections.remove(state.selections.size() - 1);
            removeLastPendingContextChoice();
            if (!selectionTokenIds.isEmpty()) {
                selectionTokenIds.remove(selectionTokenIds.size() - 1);
            }
            if (!selectionCharCounts.isEmpty()) {
                selectionCharCounts.remove(selectionCharCounts.size() - 1);
            }
        }

        if (state.isEmpty()) {
            resetAll();
        } else {
            redecodeAndPublish();
        }
    }

    // ===== Punctuation =====

    private void handlePunctuation(String text) {
        if (text == null || text.isEmpty()) return;
        if (mode == KeyboardMode.ENGLISH && englishBuffer.length() > 0) {
            commitEnglishBuffer();
        }
        if (isChineseLike() && !state.buffer.isEmpty()
                && !candidates.isEmpty()) {
            // Commit first candidate before the punctuation so the
            // in-flight composition isn't lost.
            commitFirstCandidateInline();
        }
        exitPrediction();
        state.clearContext();
        previousCommitEndsWithAsciiWord = false;
        fireCommitText(text);
        if (mode == KeyboardMode.SYMBOL && returnToT9ChineseAfterSymbol) {
            returnToT9ChineseAfterSymbol = false;
            switchModeInternal(KeyboardMode.CHINESE);
        } else {
            publish();
        }
    }

    private void commitFirstCandidateInline() {
        DecodeResult c = candidates.get(0);
        state.select(tradTextOf(c), c.units, c.consumed);
        if (state.fullySelected()) {
            String out = state.committedText();
            learnCompletedSentence(out);
            flushPendingContextChoices();
            queueNativeLearning(singleCharOrContext(c), c.tokenIds); // [PD-V9]
            fireCommitText(out);
            resetAll();
        } else {
            // Flush the committed portion so the app sees it immediately.
            flushPendingContextChoices();
            fireCommitText(state.committedText());
            // Keep only the remaining raw tail as a fresh state.
            String rem = state.remaining();
            int letterTail = Math.max(0, state.lettersEnd - state.selectedLength());
            state.reset();
            state.buffer = rem;
            state.lettersEnd = letterTail;
            state.cursor = rem.length();
            redecodeAndPublish();
        }
    }

    // ===== Candidate picks =====

    /**
     * Apply a pinyin letter substitution over the current digit region.
     * {@code letters} will replace a leading chunk of digits of length
     * {@code digits.length()} starting at {@link InputState#lettersEnd}.
     */
    public void onPinyinCandidatePick(String digits, String letters, boolean fallback) {
        if (digits == null || letters == null) return;
        engineRunner.post(() -> {
            if (!isChineseLike()) return;
            state.applyLetterPick(digits, letters, fallback);
            redecodeAndPublish();
        });
    }

    public void onPinyinAltPick(int index) {
        engineRunner.post(() -> {
            flushStaleDecode();
            if (index < 0 || index >= pinyinAlts.size()) return;
            if (!isChineseLike()) return;
            PinyinAlt alt = pinyinAlts.get(index);
            while (state.lettersEnd < state.buffer.length()
                    && state.buffer.charAt(state.lettersEnd) == '\'') {
                state.lettersEnd++;
            }
            int start = state.lettersEnd;
            int end = Math.min(start + alt.digitCount, state.buffer.length());
            if (end <= start) return;
            String digits = state.buffer.substring(start, end);
            state.applyManualPinyinPick(digits, alt.letters);
            redecodeAndPublish();
        });
    }

    public void onFallbackLetterPick(char letter) {
        engineRunner.post(() -> {
            if (!isChineseLike()) return;
            while (state.lettersEnd < state.buffer.length()
                    && state.buffer.charAt(state.lettersEnd) == '\'') {
                state.lettersEnd++;
            }
            int start = state.lettersEnd;
            if (start >= state.buffer.length()) return;
            String digits = state.buffer.substring(start, start + 1);
            state.applyLetterPick(digits, String.valueOf(letter), true);
            redecodeAndPublish();
        });
    }

    /**
     * A 250ms press-hold on T9 key 1–9 selects that numbered candidate
     * directly, then enters the character-selection stage.
     */
    private void selectWordToCharCandidate(int candidateIndex) {
        if (mode != KeyboardMode.CHINESE || chineseLayout != ChineseLayout.T9
                || state.predicting || inPunctuationPicker || inWordToCharMode
                || !state.selections.isEmpty() || candidates.isEmpty()
                || candidateIndex < 0 || candidateIndex >= candidates.size()) return;
        DecodeResult candidate = candidates.get(candidateIndex);
        if (candidate == null || candidate.text == null
                || candidate.consumed < state.buffer.length()) return;
        String phrase = tradTextOf(candidate);
        if (phrase == null || phrase.isEmpty()) return;
        int count = phrase.codePointCount(0, phrase.length());
        if (count < 2 || count > 4) return;
        inWordToCharMode = true;
        choosingWordToCharCharacter = true;
        wordToCharPhrase = phrase;
        wordToCharCandidateIndex = candidateIndex;
        publish();
    }

    /** Stage 2: select the 1st–4th Unicode character and commit it alone. */
    private void pickWordCharacter(int index) {
        if (!inWordToCharMode || wordToCharPhrase.isEmpty()) return;
        int count = wordToCharPhrase.codePointCount(0, wordToCharPhrase.length());
        if (index < 0 || index >= count || index >= 4) return;
        int start = wordToCharPhrase.offsetByCodePoints(0, index);
        int end = wordToCharPhrase.offsetByCodePoints(start, 1);
        String selected = wordToCharPhrase.substring(start, end);
        inWordToCharMode = false;
        choosingWordToCharCharacter = false;
        wordToCharPhrase = "";
        wordToCharCandidateIndex = -1;
        resetInput();
        candidates = Collections.emptyList();
        fireCommitText(selected);
        fireSetComposingText("");
        publish();
    }

    private void onHanziCandidatePickInternal(int index) {
        if (index < 0 || index >= candidates.size()) return;
        if (state.predicting) {
            onPredictionPickInternal(index);
            return;
        }
        DecodeResult c = candidates.get(index);
        if (inPunctuationPicker) {
            fireCommitText(c.text);
            dismissPunctuationPicker(/*publish=*/true);
            return;
        }
        // A manual candidate tap is a positive learning signal. Capture the
        // preceding token context before adding this selection, so the same
        // preference can be recognized when a later sentence reaches it.
        if (!privateField && contextualSelectionMemory != null) {
            pendingContextChoices.add(new PendingContextChoice(
                    c.units, c.text, currentLearningContext(), c.tokenIds));
        }
        state.select(tradTextOf(c), c.units, c.consumed);
        selectionTokenIds.add(c.tokenIds);
        selectionCharCounts.add(c.text == null ? 0 : c.text.codePointCount(0, c.text.length()));
        if (state.fullySelected()) {
            String out = state.committedText();
            learnCompletedSentence(out);
            flushPendingContextChoices();
            // Queue each selection in turn so the engine's per-call context
            // matches what the user actually saw at pick time.
            // [PD-V8] A selection without token ids (a personal-dictionary word such as 屐)
            // leaves a gap in the sentence. Pieces BEFORE the gap are learned as usual, but
            // pieces after it are not fed to the engine's user-history model: their context
            // would wrongly be the word before the gap (e.g. 齿 right after 怜), which later
            // makes the model glue learned fragments ("齿印苍苔") onto unrelated words.
            // [PD-V9] The engine's user-history model counts each learned token (unigram) and
            // the adjacency between consecutive picks (bigram). A single character picked on
            // its own, or anything after a personal-dictionary gap, is learned with an EMPTY
            // context: its use frequency is kept, but no false "previous word -> this word"
            // link is created, so chains of single characters no longer glue into new sentences.
            boolean afterGap = false;
            for (int i = 0; i < selectionTokenIds.size(); i++) {
                int[] selTokens = selectionTokenIds.get(i);
                int chars = i < selectionCharCounts.size() ? selectionCharCounts.get(i) : 2;
                if (selTokens == null || selTokens.length == 0) afterGap = true;
                int[] ctx = (NATIVE_LEARNING_V9 && (afterGap || chars < 2))
                        ? new int[0] : state.contextIdsArray();
                queueNativeLearning(ctx, selTokens);
                state.pushContext(selTokens);
            }
            fireCommitText(out);
            previousCommitEndsWithAsciiWord = endsWithAsciiWord(out);
            resetInput();
            showPredictions(false);
        } else {
            redecodeAndPublish();
        }
    }

    private void onPredictionPickInternal(int index) {
        if (index < 0 || index >= candidates.size()) return;
        DecodeResult c = candidates.get(index);
        queueNativeLearning(singleCharOrContext(c), c.tokenIds); // [PD-V9]
        state.pushContext(c.tokenIds);
        commitPredictionText(tradTextOf(c));
        showPredictions(false);
    }

    /**
     * Commit a picked prediction / completion exactly as it is. No space
     * is added before or after it (the old automatic English word spacing
     * was removed on request); the user types a space when they want one.
     */
    private void commitPredictionText(String text) {
        fireCommitText(text);
        previousCommitEndsWithAsciiWord = endsWithAsciiWord(text);
    }

    private void onEnglishCompletionPickInternal(int index) {
        if (index < 0 || index >= candidates.size()) return;
        DecodeResult c = candidates.get(index);
        state.pushContext(c.tokenIds);
        englishBuffer.setLength(0);
        // English completion is for English buffer — trad doesn't apply
        // (English text doesn't get converted), but call through anyway
        // for consistency.
        commitPredictionText(tradTextOf(c));
        fireSetComposingText("");
        showPredictions(true);
    }

    // ===== Mode switching =====

    public void switchMode(KeyboardMode next) {
        engineRunner.post(() -> switchModeInternal(next));
    }

    private void switchModeInternal(KeyboardMode next) {
        if (next == mode) return;
        // Only remember "real" input modes as previousMode, so TO_BACK from
        // NUMBER/SYMBOL/SETTINGS/QUICK_PHRASE/CLIPBOARD returns to CHINESE or ENGLISH.
        if (mode != KeyboardMode.NUMBER
                && mode != KeyboardMode.SYMBOL
                && mode != KeyboardMode.SETTINGS
                && mode != KeyboardMode.QUICK_PHRASE
                && mode != KeyboardMode.CLIPBOARD
                && mode != KeyboardMode.TEXT_EDIT) {
            this.previousMode = mode;
        }
        // Flush English buffer when leaving ENGLISH mode.
        if (mode == KeyboardMode.ENGLISH && englishBuffer.length() > 0) {
            commitEnglishBuffer();
        }
        this.mode = next;
        // Do not touch InputState — resuming CHINESE should continue the
        // in-flight input. ENGLISH / NUMBER / SYMBOL / SETTINGS don't run
        // the decoder.
        if (next == KeyboardMode.CHINESE) {
            redecodeAndPublish();
        } else {
            // Clear candidate list so the bar shows idle state.
            candidates = Collections.emptyList();
            topUnits = "";
            publish();
        }
    }

    public void switchChineseLayout(ChineseLayout layout) {
        engineRunner.post(() -> {
            if (layout == chineseLayout) return;
            this.chineseLayout = layout;
            clearDecodeCache();
            if (isChineseLike()) redecodeAndPublish();
        });
    }

    private void handleToggleLang() {
        KeyboardMode target = (mode == KeyboardMode.ENGLISH)
                ? KeyboardMode.CHINESE
                : KeyboardMode.ENGLISH;
        // Flush any in-flight composition when leaving CHINESE.
        if (isChineseLike() && !state.buffer.isEmpty()) {
            String committed = state.committedText();
            String tail;
            if (!candidates.isEmpty()) {
                // Commit first candidate's hanzi instead of raw digits/letters.
                tail = tradTextOf(candidates.get(0));
            } else if (chineseLayout == ChineseLayout.T9
                    && topUnits != null && !topUnits.isEmpty()) {
                tail = mergeUnitsWithRawSeparators(state.remaining(), topUnits);
            } else {
                tail = state.remaining();
            }
            flushPendingContextChoices();
            fireCommitText(committed + tail);
            resetInput();
        }
        // Flush English buffer when leaving ENGLISH.
        if (mode == KeyboardMode.ENGLISH && englishBuffer.length() > 0) {
            commitEnglishBuffer();
        }
        exitPrediction();
        switchModeInternal(target);
    }

    // ===== Decoding =====

    private void redecodeAndPublish() {
        exitPrediction();
        decode();
        publish();
    }

    /** Build a key from every mutable input/context field used by decode(). */
    private String decodeCacheKey() {
        StringBuilder key = new StringBuilder(96);
        key.append(chineseLayout.ordinal()).append('|')
                .append(privateField ? '1' : '0')
                .append(traditionalEnabled ? '1' : '0').append('|')
                .append(state.lettersEnd).append('|')
                .append(state.selectedLength()).append('|')
                .append(state.buffer.length()).append(':').append(state.buffer);
        for (InputState.Selection selection : state.selections) {
            appendCachePart(key, selection.text);
            appendCachePart(key, selection.pinyin);
            key.append(selection.consumed).append(';');
        }
        key.append('|');
        for (Integer id : state.contextIds) key.append(id).append(',');
        key.append('|');
        for (int[] ids : selectionTokenIds) {
            if (ids == null) { key.append("null;"); continue; }
            for (int id : ids) key.append(id).append(',');
            key.append(';');
        }
        // Identical visible buffers can arise from an ordinary pinyin pick or
        // an explicit left-panel confirmation; their candidate priority differs.
        for (InputAction action : state.undoStack) {
            if (action.type != InputAction.Type.MANUAL_PINYIN_PICK) continue;
            key.append("manual:").append(action.start).append(':');
            appendCachePart(key, action.pickedLetters);
        }
        return key.toString();
    }

    private static void appendCachePart(StringBuilder key, String value) {
        String safe = value == null ? "" : value;
        key.append(safe.length()).append(':').append(safe).append(';');
    }

    /** Synchronous decode on engine thread. */
    private void decode() {
        if (!isChineseLike() || state.buffer.isEmpty()) {
            candidates = Collections.emptyList();
            pinyinAlts = Collections.emptyList();
            topUnits = "";
            return;
        }

        String cacheKey = decodeCacheKey();
        DecodedSnapshot cached = decodeCache.get(cacheKey);
        if (cached != null) {
            candidates = cached.candidates;
            pinyinAlts = cached.pinyinAlts;
            topUnits = cached.topUnits;
            return;
        }

        int sel = state.selectedLength();
        int len = state.buffer.length();
        int letterStart = Math.min(sel, state.lettersEnd);
        int letterEnd = state.lettersEnd;
        String bufferLetters = (letterEnd > letterStart)
                ? state.buffer.substring(letterStart, letterEnd)
                : "";
        int digitStart = Math.max(sel, state.lettersEnd);
        String digits = (digitStart < len)
                ? state.buffer.substring(digitStart, len)
                : "";

        String start = bufferLetters;
        int startStripped = 0;
        while (start.startsWith("'")) {
            start = start.substring(1);
            startStripped++;
        }

        // [PD-V20] Input of more than four syllables that equals a sentence the user confirmed
        // before: that sentence is shown first (added below from the sentence memory) and the
        // engine is NOT asked to search the whole long input. It only decodes the first four
        // syllables, which supply the candidates behind the remembered sentence.
        DecodeResult[] raw = null;
        if (!privateField && learnedSentenceStore != null) {
            String fastLetters = state.buffer.substring(
                    Math.min(sel, state.lettersEnd), state.lettersEnd).replace("'", "");
            String fastDigits = state.buffer.substring(
                    Math.max(sel, state.lettersEnd)).replace("'", "");
            boolean t9Digits = chineseLayout == ChineseLayout.T9
                    && start.isEmpty() && !fastDigits.isEmpty();
            boolean typedLettersOnly = chineseLayout != ChineseLayout.T9
                    && !start.isEmpty() && fastDigits.isEmpty();
            if (t9Digits || typedLettersOnly) {
                String fastCode = t9Digits ? fastDigits : fastLetters;
                for (LearnedSentenceStore.Entry entry : learnedSentenceStore.find(
                        learnedLayoutId(), fastCode.toLowerCase())) {
                    if (tuning != null && tuning.isBlocked(entry.text)) continue;
                    if (!learnedEntryCoversCode(entry, fastCode)) continue; // [PD-V21]
                    java.util.List<String> syllables = new ArrayList<>();
                    for (String seg : entry.pinyin.split("'")) if (!seg.isEmpty()) syllables.add(seg);
                    if (syllables.size() <= 4) break;
                    int firstFour = 0;
                    for (int i = 0; i < 4; i++) firstFour += syllables.get(i).length();
                    if (firstFour <= 0 || firstFour >= fastCode.length()) break;
                    if (t9Digits) {
                        raw = decoder.decodeNumSentence("", fastDigits.substring(0, firstFour),
                                EXTRA_SENTENCES);
                    } else {
                        // keep the user's own apostrophes inside the first four syllables
                        int letters = 0, cut = 0;
                        while (cut < start.length() && letters < firstFour) {
                            if (start.charAt(cut) != '\'') letters++;
                            cut++;
                        }
                        raw = decoder.decodeSentence(start.substring(0, cut), EXTRA_SENTENCES);
                    }
                    break;
                }
            }
        }

        if (raw != null) {
            // already decoded: only the first four syllables
        } else if (chineseLayout == ChineseLayout.T9 && !digits.isEmpty()) {
            raw = decoder.decodeNumSentence(start, digits, EXTRA_SENTENCES);
        } else if (!start.isEmpty()) {
            raw = decoder.decodeSentence(start, EXTRA_SENTENCES);
        } else {
            raw = new DecodeResult[0];
        }

        List<DecodeResult> learnedCandidates = new ArrayList<>();
        // [PD-V15] words learned earlier, matched only at the start of longer input
        List<DecodeResult> learnedPrefixCandidates = new ArrayList<>();
        List<DecodeResult> manualCandidates = new ArrayList<>();
        List<DecodeResult> personalCandidates = new ArrayList<>();
        List<DecodeResult> decoded = new ArrayList<>(raw.length);
        java.util.HashSet<String> seenKeys = new java.util.HashSet<>();

        String typedLetters = state.buffer.substring(
                Math.min(sel, state.lettersEnd), state.lettersEnd).replace("'", "");
        String typedDigits = state.buffer.substring(
                Math.max(sel, state.lettersEnd)).replace("'", "");
        String typedCode = chineseLayout == ChineseLayout.T9
                ? encodeT9(typedLetters) + typedDigits
                : typedLetters + typedDigits;
        int consumedInput = state.buffer.length() - sel;

        // Previously confirmed complete sentences retain the highest user-memory priority.
        if (!typedCode.isEmpty() && !privateField && learnedSentenceStore != null) {
            String layoutId = learnedLayoutId();
            for (LearnedSentenceStore.Entry entry :
                    learnedSentenceStore.find(layoutId, typedCode.toLowerCase())) {
                if (tuning != null && tuning.isBlocked(entry.text)) continue;
                if (!learnedEntryCoversCode(entry, typedCode)) continue; // [PD-V21]
                DecodeResult learned = new DecodeResult(entry.text, entry.pinyin, consumedInput);
                String key = candidateKey(learned);
                if (seenKeys.add(key)) learnedCandidates.add(learned);
            }
            // [PD-V12] Words/phrases the user has confirmed at least twice are offered again at
            // the start of longer input (e.g. 屐齿 trained on "54244" inside a long sentence).
            // Only entries whose reading agrees with syllables already fixed are used.
            for (LearnedSentenceStore.Entry entry : learnedSentenceStore.findPrefixes(
                    layoutId, typedCode.toLowerCase(), 2, 3)) {
                if (tuning != null && tuning.isBlocked(entry.text)) continue;
                String entryLetters = entry.pinyin.replace("'", "");
                boolean agrees = true;
                for (int i = 0, n = Math.min(typedLetters.length(), entryLetters.length());
                        i < n; i++) {
                    if (Character.toLowerCase(typedLetters.charAt(i)) != entryLetters.charAt(i)) {
                        agrees = false;
                        break;
                    }
                }
                if (!agrees) continue;
                int consumed = consumedForLetters(entry.code.length());
                if (consumed <= 0 || consumed >= consumedInput) continue;
                DecodeResult learned = new DecodeResult(entry.text, entry.pinyin, consumed);
                if (seenKeys.add(candidateKey(learned))) learnedPrefixCandidates.add(learned); // [PD-V15]
            }
        }

        // Inject personal-dictionary phrases before native LM results so a duplicate
        // decoder candidate cannot mask the user's own entry or its priority. Search
        // both the already-confirmed pinyin prefix and the still-undecided T9 digits:
        // a phrase may begin/end inside the confirmed prefix or cross its boundary.
        if (chineseLayout == ChineseLayout.T9 && !typedCode.isEmpty()) {
            addConfirmedPersonalDictionaryCompositions(start, typedDigits,
                    consumedInput, personalCandidates, seenKeys);
            // [PD-V6] Entries join a long sentence only by replacing the same-reading
            // words of the decoder's own best whole-input sentence (no new word mixing).
            addPersonalReplacementInTopSentence(raw, startStripped, consumedInput,
                    personalCandidates, seenKeys);
        }
        if (!typedCode.isEmpty()) {
            for (QuickPhraseStore.Entry entry : personalDictionary) {
                String entryCode = chineseLayout == ChineseLayout.T9
                        ? encodeT9(entry.pinyin) : entry.pinyin;
                if (entryCode.isEmpty() || !entryCode.equals(typedCode)) continue;
                DecodeResult custom = new DecodeResult(entry.text,
                        segmentPersonalPinyin(entry.pinyin), consumedInput);
                if (tuning != null && tuning.isBlocked(custom.text)) continue;
                if (seenKeys.add(candidateKey(custom))) personalCandidates.add(custom);
            }
        }

        // Personal-dictionary words that cover only the beginning of the remaining
        // input (e.g. "ji" -> 屐, "jichi" -> 屐齿 inside a long sentence). Without
        // these the entries were visible only for whole-input matches.
        if (!typedCode.isEmpty()) {
            addPersonalPrefixCandidates(start, typedDigits, sel, personalCandidates, seenKeys);
        }

        // A personal-dictionary phrase that also matches a manually confirmed
        // syllable belongs to the manual-confirmation tier, not the generic dictionary tier.
        for (int i = personalCandidates.size() - 1; i >= 0; i--) {
            DecodeResult personal = personalCandidates.get(i);
            if (matchesManualPinyinPicks(personal.units)) {
                manualCandidates.add(0, personal);
                personalCandidates.remove(i);
            }
        }

        // Preserve native results and split manually confirmed syllables from ordinary LM results.
        DecodeResult lmFirst = null;
        for (DecodeResult r : raw) {
            String text = r.text != null ? r.text : "";
            if (text.isEmpty() || (tuning != null && tuning.isBlocked(text))) continue;
            int consumed = r.consumed + startStripped;
            if (consumed <= 0) continue;
            DecodeResult candidate = new DecodeResult(text,
                    r.units != null ? r.units : "", consumed, r.tokenIds,
                    r.score, r.fuzzyMatchCount, r.fuzzyPenalty);
            String key = candidateKey(candidate);
            if (!seenKeys.add(key)) continue;
            if (lmFirst == null) lmFirst = candidate;
            if (matchesManualPinyinPicks(candidate.units)) manualCandidates.add(candidate);
            else decoded.add(candidate);
        }

        // Contextual selection and explicit tuning affect ordinary decoder candidates only.
        if (!privateField && contextualSelectionMemory != null) {
            decoded = new ArrayList<>(contextualSelectionMemory.apply(
                    decoded, currentLearningContext()));
        }
        if (tuning != null) decoded = new ArrayList<>(tuning.apply(decoded));

        List<DecodeResult> out = new ArrayList<>(learnedCandidates.size()
                + manualCandidates.size() + personalCandidates.size() + decoded.size());
        out.addAll(learnedCandidates);
        if (lmFirst != null && hasPendingManualPicks() && manualCandidates.contains(lmFirst)) {
            // The language model's own first candidate stays first; every other
            // candidate that fixes the syllable the user tapped (personal-dictionary
            // words included) comes next, ahead of the remaining model candidates.
            out.add(lmFirst);
            for (DecodeResult r : manualCandidates) if (r != lmFirst) out.add(r);
        } else {
            out.addAll(manualCandidates);
        }
        out.addAll(personalCandidates);
        out.addAll(decoded);
        // [PD-V15] Earlier-learned words that only cover the start of the input (e.g. a trained
        // "和" while typing a whole sentence) must not push the engine's whole-input sentence
        // down: they go right behind it, or first when there is no whole-input sentence.
        if (!learnedPrefixCandidates.isEmpty()) {
            int pos = learnedCandidates.size();
            if (pos < out.size() && out.get(pos).consumed >= consumedInput) pos++;
            out.addAll(Math.min(pos, out.size()), learnedPrefixCandidates);
        }
        // [PD-V10] The first undecided syllable was tapped in the left panel: it is as
        // certain as full-keyboard input. Offer every character of that syllable (plus
        // matching single-syllable personal-dictionary words) and nothing else; the
        // engine's guesses wait until the user has chosen. Prediction of the following
        // syllables resumes after this one is picked.
        if (chineseLayout == ChineseLayout.T9 && !start.isEmpty()) {
            List<DecodeResult> syllableOnly = tappedSyllableCandidates(start, startStripped);
            if (syllableOnly != null) out = syllableOnly;
        }
        // [PD-V5] User ordering rules (升序/降序/移动到首位/末尾) apply to EVERY candidate,
        // including learned and personal-dictionary ones. They start with high priority
        // but are no longer immune to the user's own adjustments.
        if (tuning != null) out = new ArrayList<>(tuning.apply(out));
        DecodeResult topCandidate = out.isEmpty() ? null : out.get(0);
        candidates = out;

        String topU = topCandidate != null ? topCandidate.units : "";
        if (!topU.isEmpty()) {
            int rawLen = PinyinUtil.countRealChars(bufferLetters) + PinyinUtil.countRealChars(digits);
            topU = clipUnitsToLetterCount(topU, rawLen);
            if (chineseLayout == ChineseLayout.T9 && !digits.isEmpty()) {
                topU = extendUnitsForUncoveredDigits(topU, digits, rawLen);
            }
        }
        topUnits = topU;

        if (chineseLayout == ChineseLayout.T9 && !digits.isEmpty()) {
            pinyinAlts = computePinyinAltsFromRaw(
                    raw, countSyllables(start), digits.length(), digits,
                    decoder.t9PinyinSyllables(digits, MAX_PINYIN_ALTS));
        } else {
            pinyinAlts = Collections.emptyList();
        }
        decodeCache.put(cacheKey,
                new DecodedSnapshot(candidates, pinyinAlts, topUnits));
    }

    private static String candidateKey(DecodeResult result) {
        return result.text + "\u0001" + result.consumed;
    }

    /** True only when every explicitly selected syllable still matches at its original position. */
    private boolean matchesManualPinyinPicks(String units) {
        if (units == null || units.isEmpty()) return false;
        String[] syllables = units.toLowerCase(java.util.Locale.ROOT).split("'");
        boolean hasManual = false;
        for (InputAction action : state.undoStack) {
            if (action.type != InputAction.Type.MANUAL_PINYIN_PICK) continue;
            hasManual = true;
            int selected = state.selectedLength();
            if (action.start < selected) continue;
            int index = manualPickSyllableIndex(action); // [PD-V11]
            if (index >= syllables.length || !syllables[index].equals(
                    action.pickedLetters.toLowerCase(java.util.Locale.ROOT))) return false;
        }
        return hasManual;
    }

    /**
     * Compose personal-dictionary entries that overlap the literal pinyin already
     * confirmed in the T9 left syllable panel. The previous implementation searched
     * only at/after fixedCode.length(), which made an entry such as "ji" or "jichi"
     * invisible as soon as the user manually confirmed that syllable.
     */
    private void addConfirmedPersonalDictionaryCompositions(String start, String digits,
            int consumedInput, List<DecodeResult> output,
            java.util.Set<String> seenKeys) {
        if (start == null || start.isEmpty() || personalDictionary.isEmpty()) return;
        String[] fixed = splitConfirmedPinyin(start);
        if (fixed.length == 0) return;

        for (QuickPhraseStore.Entry entry : personalDictionary) {
            if (output.size() >= PERSONAL_MAX) return;
            if (entry.text.isEmpty() || entry.pinyin.isEmpty()) continue;
            String segmented = segmentPersonalPinyin(entry.pinyin);
            String[] phrase = segmented.split("'");
            if (phrase.length == 0) continue;

            // Case A: the entire dictionary reading is already in the confirmed
            // prefix. Decode the pinyin on either side and any remaining digits.
            for (int at = 0; at + phrase.length <= fixed.length; at++) {
                if (!matchesSyllables(fixed, at, phrase, 0, phrase.length)) continue;
                String prefixPinyin = joinSyllableRange(fixed, 0, at);
                String suffixPinyin = joinSyllableRange(
                        fixed, at + phrase.length, fixed.length);
                addComposedPersonalResult(entry, segmented, prefixPinyin,
                        suffixPinyin, digits, consumedInput, output, seenKeys);
                if (output.size() >= PERSONAL_MAX) return;
            }

            // Case B: the dictionary reading starts in the confirmed prefix and
            // continues into the digit tail (e.g. confirmed "ji" + digits for "chi").
            for (int at = 0; at < fixed.length; at++) {
                int fixedCount = fixed.length - at;
                if (fixedCount >= phrase.length) continue;
                if (!matchesSyllables(fixed, at, phrase, 0, fixedCount)) continue;
                String remainingReading = joinSyllableRange(
                        phrase, fixedCount, phrase.length);
                String remainingCode = encodeT9(remainingReading.replace("'", ""));
                if (remainingCode.isEmpty() || !digits.startsWith(remainingCode)) continue;
                String prefixPinyin = joinSyllableRange(fixed, 0, at);
                String suffixDigits = digits.substring(remainingCode.length());
                addComposedPersonalResult(entry, segmented, prefixPinyin,
                        "", suffixDigits, consumedInput, output, seenKeys);
                if (output.size() >= PERSONAL_MAX) return;
            }
        }
    }

    /**
     * [PD-V11] Syllable index (0 = first undecided syllable) of a left-panel pick. Orphan
     * separators right after the already selected text (left over from earlier picks) must
     * not be counted, otherwise a syllable tapped after choosing characters is attributed
     * to the wrong slot and the tap is ignored.
     */
    private int manualPickSyllableIndex(InputAction action) {
        int selected = state.selectedLength();
        int end = Math.min(action.start + (action.leadingSeparator ? 1 : 0), state.buffer.length());
        int i = selected;
        while (i < end && state.buffer.charAt(i) == '\'') i++;
        int index = 0;
        for (; i < end; i++) if (state.buffer.charAt(i) == '\'') index++;
        return index;
    }

    /**
     * [PD-V10] Which syllables of the confirmed prefix were tapped by the user in the
     * left syllable panel (as opposed to being guessed by the decoder).
     */
    private boolean[] manualSyllableFlags(int count) {
        boolean[] flags = new boolean[Math.max(0, count)];
        int selected = state.selectedLength();
        for (InputAction action : state.undoStack) {
            if (action.type != InputAction.Type.MANUAL_PINYIN_PICK) continue;
            if (action.start < selected) continue;
            int index = manualPickSyllableIndex(action); // [PD-V11]
            if (index < flags.length) flags[index] = true;
        }
        return flags;
    }

    /** True while a left-panel syllable the user tapped is still inside the undecided input. */
    private boolean hasPendingManualPicks() {
        int selected = state.selectedLength();
        for (InputAction action : state.undoStack) {
            if (action.type == InputAction.Type.MANUAL_PINYIN_PICK && action.start >= selected) {
                return true;
            }
        }
        return false;
    }

    /**
     * Number of buffer characters (counted from the first undecided character,
     * apostrophes included) that cover the first {@code letters} real letters;
     * -1 when the remaining input is shorter.
     */
    private int consumedForLetters(int letters) {
        if (letters <= 0) return -1;
        int sel = Math.min(state.selectedLength(), state.buffer.length());
        int count = 0;
        for (int i = sel; i < state.buffer.length(); i++) {
            if (state.buffer.charAt(i) == '\'') continue;
            if (++count == letters) return i + 1 - sel;
        }
        return -1;
    }

    /** True if {@code s} splits into complete syllables (the last may be unfinished). */
    private static boolean canSegmentPinyin(String s) {
        if (s.isEmpty()) return true;
        for (int len = Math.min(6, s.length()); len >= 1; len--) {
            String head = s.substring(0, len);
            String tail = s.substring(len);
            if (com.shiyu.sime.ime.engine.PinyinSyllables.isSyllable(head) && canSegmentPinyin(tail)) return true;
            if (tail.isEmpty() && com.shiyu.sime.ime.engine.PinyinSyllables.isSyllablePrefix(head)) return true;
        }
        return false;
    }

    /**
     * Personal-dictionary words that match only the beginning of the undecided
     * input. They get the consumed length of the word itself, exactly like the
     * words returned by the native decoder, so they can be picked in the middle
     * of a long sentence (full keyboard and nine-key).
     */
    private void addPersonalPrefixCandidates(String start, String digits, int sel,
            List<DecodeResult> output, java.util.Set<String> seenKeys) {
        if (personalDictionary.isEmpty()) return;
        boolean t9 = chineseLayout == ChineseLayout.T9;
        String[] fixed = (start == null || start.isEmpty())
                ? new String[0] : splitConfirmedPinyin(start);
        String typedLetters = start == null ? "" : start.replace("'", "");
        String typedDigits = digits == null ? "" : digits.replace("'", "");
        boolean explicitBoundaries = start != null && start.indexOf('\'') >= 0;
        List<DecodeResult> found = new ArrayList<>();
        for (QuickPhraseStore.Entry entry : personalDictionary) {
            if (entry.text.isEmpty() || entry.pinyin.isEmpty()) continue;
            if (tuning != null && tuning.isBlocked(entry.text)) continue;
            String segmented = segmentPersonalPinyin(entry.pinyin);
            String[] phrase = segmented.split("'");
            int letters = entry.pinyin.length();
            boolean ok;
            if (t9) {
                if (fixed.length > 0) {
                    if (phrase.length <= fixed.length) {
                        ok = matchesSyllables(fixed, 0, phrase, 0, phrase.length);
                    } else {
                        ok = matchesSyllables(fixed, 0, phrase, 0, fixed.length);
                        if (ok) {
                            String rest = encodeT9(joinSyllableRange(phrase, fixed.length,
                                    phrase.length).replace("'", ""));
                            ok = !rest.isEmpty() && typedDigits.startsWith(rest);
                        }
                    }
                } else {
                    String code = encodeT9(entry.pinyin);
                    ok = !code.isEmpty() && typedDigits.startsWith(code);
                }
            } else {
                ok = typedLetters.startsWith(entry.pinyin);
                if (ok && letters < typedLetters.length()) {
                    if (explicitBoundaries && fixed.length > 0) {
                        int sum = 0;
                        boolean boundary = false;
                        for (String f : fixed) { sum += f.length(); if (sum == letters) boundary = true; }
                        ok = boundary;
                    } else {
                        ok = canSegmentPinyin(typedLetters.substring(letters));
                    }
                }
            }
            if (!ok) continue;
            int consumed = consumedForLetters(letters);
            if (consumed <= 0) continue;
            DecodeResult r = new DecodeResult(entry.text, segmented, consumed);
            if (seenKeys.add(candidateKey(r))) found.add(r);
        }
        // Longer dictionary words first; equal lengths keep dictionary order.
        java.util.Collections.sort(found, (a, b) -> Integer.compare(b.consumed, a.consumed));
        for (DecodeResult r : found) {
            if (output.size() >= PERSONAL_MAX) return;
            output.add(r);
        }
    }

    private void addComposedPersonalResult(QuickPhraseStore.Entry entry, String entryPinyin,
            String prefixPinyin, String suffixPinyin, String suffixDigits,
            int consumedInput, List<DecodeResult> output,
            java.util.Set<String> seenKeys) {
        DecodeResult[] prefixes = prefixPinyin.isEmpty()
                ? new DecodeResult[]{new DecodeResult("", "", 0)}
                : decoder.decodeSentence(prefixPinyin, 8);
        DecodeResult[] suffixes;
        if (suffixPinyin.isEmpty() && suffixDigits.isEmpty()) {
            suffixes = new DecodeResult[]{new DecodeResult("", "", 0)};
        } else if (!suffixDigits.isEmpty()) {
            suffixes = decoder.decodeNumSentence(suffixPinyin, suffixDigits, 8);
        } else {
            suffixes = decoder.decodeSentence(suffixPinyin, 8);
        }

        int expectedPrefixLetters = PinyinUtil.countRealChars(prefixPinyin);
        int expectedSuffixLetters = PinyinUtil.countRealChars(suffixPinyin)
                + suffixDigits.length();
        for (DecodeResult prefix : prefixes) {
            if (expectedPrefixLetters > 0 && (prefix == null || prefix.text == null
                    || prefix.text.isEmpty() || prefix.units == null
                    || PinyinUtil.countRealChars(prefix.units) != expectedPrefixLetters)) continue;
            for (DecodeResult suffix : suffixes) {
                if (expectedSuffixLetters > 0 && (suffix == null || suffix.text == null
                        || suffix.text.isEmpty() || suffix.units == null
                        || PinyinUtil.countRealChars(suffix.units) != expectedSuffixLetters)) continue;
                String text = (prefix.text == null ? "" : prefix.text) + entry.text
                        + (suffix.text == null ? "" : suffix.text);
                if (text.isEmpty() || (tuning != null && tuning.isBlocked(text))) continue;
                String units = joinUnits(prefix.units, entryPinyin, suffix.units);
                DecodeResult composed = new DecodeResult(text, units, consumedInput);
                if (seenKeys.add(candidateKey(composed))) output.add(composed);
                if (output.size() >= PERSONAL_MAX) return;
            }
        }
    }

    private static String[] splitConfirmedPinyin(String pinyin) {
        if (pinyin == null || pinyin.isEmpty()) return new String[0];
        String[] explicit = pinyin.split("'", -1);
        for (String part : explicit) if (part.isEmpty()) {
            return segmentPersonalPinyin(pinyin).split("'");
        }
        return explicit;
    }

    private static boolean matchesSyllables(String[] input, int inputStart,
            String[] expected, int expectedStart, int count) {
        if (inputStart < 0 || expectedStart < 0 || count < 0
                || inputStart + count > input.length
                || expectedStart + count > expected.length) return false;
        for (int i = 0; i < count; i++) {
            if (!input[inputStart + i].equalsIgnoreCase(expected[expectedStart + i])) return false;
        }
        return true;
    }

    private static String joinSyllableRange(String[] syllables, int start, int end) {
        if (syllables == null || start >= end) return "";
        StringBuilder result = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (result.length() > 0) result.append('\'');
            result.append(syllables[i]);
        }
        return result.toString();
    }

    /**
     * [PD-V6] Take the decoder's best sentence that covers the whole input. If a
     * multi-character dictionary entry has exactly the reading of some run of its
     * syllables, offer the sentence with that run replaced by the entry
     * (ying'lian'ji'chi'yin'cang'tai -> 应怜屐齿印苍苔). Single-character entries are
     * not composed this way (they would produce nonsense such as 屐吃); they appear
     * as their own word, or after the user taps the syllable. At most one sentence
     * per entry and PERSONAL_COMPOSE_MAX in total.
     */
    private void addPersonalReplacementInTopSentence(DecodeResult[] raw, int startStripped,
            int consumedInput, List<DecodeResult> output, java.util.Set<String> seenKeys) {
        if (personalDictionary.isEmpty() || raw == null) return;
        DecodeResult top = null;
        for (DecodeResult r : raw) {
            if (r == null || r.text == null || r.text.isEmpty()
                    || r.units == null || r.units.isEmpty()) continue;
            if (r.consumed + startStripped < consumedInput) continue;
            top = r;
            break;
        }
        if (top == null) return;
        java.util.List<String> unitList = new ArrayList<>();
        for (String u : top.units.split("'")) if (!u.isEmpty()) unitList.add(u);
        int[] chars = new int[top.text.codePointCount(0, top.text.length())];
        for (int i = 0, off = 0; i < chars.length; i++) {
            chars[i] = top.text.codePointAt(off);
            off += Character.charCount(chars[i]);
        }
        if (chars.length != unitList.size()) return;
        String[] syllables = unitList.toArray(new String[0]);
        int added = 0;
        for (QuickPhraseStore.Entry entry : personalDictionary) {
            if (added >= PERSONAL_COMPOSE_MAX || output.size() >= PERSONAL_COMPOSE_MAX) return;
            if (entry.text.isEmpty() || entry.pinyin.isEmpty()) continue;
            int entryChars = entry.text.codePointCount(0, entry.text.length());
            String[] phrase = segmentPersonalPinyin(entry.pinyin).split("'");
            if (entryChars < 2 || entryChars != phrase.length) continue;
            for (int i = 0; i + phrase.length <= syllables.length; i++) {
                if (!matchesSyllables(syllables, i, phrase, 0, phrase.length)) continue;
                StringBuilder text = new StringBuilder();
                for (int k = 0; k < i; k++) text.appendCodePoint(chars[k]);
                text.append(entry.text);
                for (int k = i + phrase.length; k < chars.length; k++) text.appendCodePoint(chars[k]);
                String sentence = text.toString();
                if (sentence.equals(top.text)) break;
                if (tuning != null && tuning.isBlocked(sentence)) break;
                DecodeResult composed = new DecodeResult(sentence, top.units, consumedInput);
                if (seenKeys.add(candidateKey(composed))) { output.add(composed); added++; }
                break;
            }
        }
    }

    /** Restore syllable separators for dictionary readings stored in compact form. */
    private static String segmentPersonalPinyin(String pinyin) {
        String value = com.shiyu.sime.ime.data.QuickPhraseStore.normalizePinyin(pinyin);
        if (value.isEmpty()) return "";
        int n = value.length();
        String[] best = new String[n + 1];
        best[n] = "";
        for (int i = n - 1; i >= 0; i--) {
            for (int len = Math.min(6, n - i); len >= 1; len--) {
                String syllable = value.substring(i, i + len);
                if (!com.shiyu.sime.ime.engine.PinyinSyllables.isSyllable(syllable)
                        || best[i + len] == null) continue;
                best[i] = syllable + (best[i + len].isEmpty() ? "" : "'" + best[i + len]);
                break;
            }
            if (best[i] == null) {
                best[i] = value.substring(i, i + 1)
                        + (best[i + 1].isEmpty() ? "" : "'" + best[i + 1]);
            }
        }
        return best[0];
    }

    private static String joinUnits(String first, String middle, String last) {
        StringBuilder result = new StringBuilder();
        if (first != null && !first.isEmpty()) result.append(first);
        if (middle != null && !middle.isEmpty()) {
            if (result.length() > 0) result.append('\'');
            result.append(middle);
        }
        if (last != null && !last.isEmpty()) {
            if (result.length() > 0) result.append('\'');
            result.append(last);
        }
        return result.toString();
    }

    /**
     * Truncate a segmented pinyin string to at most {@code maxLetters}
     * real letters, preserving {@code '} separators but dropping any
     * trailing separator left behind by the clip.
     */
    private static String encodeT9(String pinyin) {
        if (pinyin == null || pinyin.isEmpty()) return "";
        StringBuilder digits = new StringBuilder(pinyin.length());
        for (int i = 0; i < pinyin.length(); i++) {
            char c = Character.toLowerCase(pinyin.charAt(i));
            if (c >= 'a' && c <= 'c') digits.append('2');
            else if (c >= 'd' && c <= 'f') digits.append('3');
            else if (c >= 'g' && c <= 'i') digits.append('4');
            else if (c >= 'j' && c <= 'l') digits.append('5');
            else if (c >= 'm' && c <= 'o') digits.append('6');
            else if (c >= 'p' && c <= 's') digits.append('7');
            else if (c >= 't' && c <= 'v') digits.append('8');
            else if (c >= 'w' && c <= 'z') digits.append('9');
            else return "";
        }
        return digits.toString();
    }

    /**
     * The top candidate often covers only the first syllables of a longer
     * nine-key input, so the preedit would show the rest as raw digits
     * (e.g. "pi57"). Fill the uncovered tail with the best-guess pinyin of
     * those digits so the hint stays readable while typing a phrase.
     */
    private String extendUnitsForUncoveredDigits(String units, String digits, int rawLen) {
        String dd = digits.replace("'", "");
        for (int i = 0; i < 3; i++) {
            int missing = rawLen - PinyinUtil.countRealChars(units);
            if (missing <= 0 || missing > dd.length()) break;
            // Guess the next few syllables only (cheap), then loop for the rest.
            String tail = dd.substring(dd.length() - missing);
            if (tail.length() > 10) tail = tail.substring(0, 10);
            String guess = decoder.bestNumUnits(tail);
            if (guess == null || guess.isEmpty()) break;
            guess = clipUnitsToLetterCount(guess, tail.length());
            if (guess.isEmpty()) break;
            units = units + "'" + guess;
        }
        return units;
    }

    private static String clipUnitsToLetterCount(String units, int maxLetters) {
        if (maxLetters <= 0) return "";
        int letters = 0;
        int end = 0;
        for (int i = 0; i < units.length(); i++) {
            char c = units.charAt(i);
            if (c == '\'') {
                end = i + 1;
                continue;
            }
            if (letters >= maxLetters) break;
            letters++;
            end = i + 1;
        }
        while (end > 0 && units.charAt(end - 1) == '\'') end--;
        return units.substring(0, end);
    }

    /** Max single-syllable alternatives to show in the T9 left strip. */
    private static final int MAX_PINYIN_ALTS = 12;

    /**
     * Extract pinyin alternatives for the next syllable position from a
     * {@code raw} array returned by {@code DecodeNumSentence}, then fill
     * recall gaps with native pinyin syllables derived directly from the
     * digit tail.
     *
     * <p>The decoder built its lattice with {@code start} syllables fixed
     * in columns {@code [0, p)}, so every result's {@code units} string
     * begins with the same {@code start.split("'")} sequence (the first
     * {@code startSyllables} segments). Stripping those by index gives
     * the next-position syllable directly — no value-level prefix match
     * is needed because the lattice already enforces it.
     *
     * <p>Each pinyin letter maps to exactly one T9 digit, so
     * {@code digitCount = nextSyllable.length()}. A syllable longer than
     * the available digits ({@code maxDigits}) is a tail-expanded
     * candidate (the lattice's {@code tail_expansion} pass invents
     * "what the user might be typing" syllables that span past the
     * existing buffer); the alt strip rejects these because picking
     * one would consume more digits than the buffer actually has.
     */
    private static final String[] T9_LETTERS = {
        null, null, "abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"
    };

    private static List<PinyinAlt> computePinyinAltsFromRaw(
            DecodeResult[] raw, int startSyllables, int maxDigits,
            String digits, String[] nativeSyllables) {
        java.util.LinkedHashMap<String, PinyinAlt> seen =
                new java.util.LinkedHashMap<>();
        for (DecodeResult r : raw) {
            if (r.units == null || r.units.isEmpty()) continue;
            String[] segs = r.units.split("'");
            if (segs.length <= startSyllables) continue;
            String nextSyl = segs[startSyllables];
            if (nextSyl.isEmpty()) continue;
            if (nextSyl.length() > maxDigits) continue;  // tail-expanded
            // If the segment appears literally in the decoded text, it
            // was committed as-is (English / brand name like "iPhone")
            // rather than as pinyin converted to hanzi — skip it.
            if (r.text != null && r.text.contains(nextSyl)) continue;
            if (seen.containsKey(nextSyl)) continue;
            seen.put(nextSyl, new PinyinAlt(nextSyl, nextSyl, nextSyl.length()));
            if (seen.size() >= MAX_PINYIN_ALTS) break;
        }
        if (nativeSyllables != null) {
            for (String syl : nativeSyllables) {
                if (seen.size() >= MAX_PINYIN_ALTS) break;
                if (syl == null || syl.isEmpty()) continue;
                if (syl.length() > maxDigits) continue;
                if (!seen.containsKey(syl)) {
                    seen.put(syl, new PinyinAlt(syl, syl, syl.length()));
                }
            }
        }
        // Always add the current digit's individual letters as fallback.
        char firstDigit = 0;
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c >= '2' && c <= '9') { firstDigit = c; break; }
        }
        if (firstDigit != 0) {
            String letters = T9_LETTERS[firstDigit - '0'];
            if (letters != null) {
                for (int i = 0; i < letters.length(); i++) {
                    if (seen.size() >= MAX_PINYIN_ALTS) break;
                    String l = String.valueOf(letters.charAt(i));
                    if (!seen.containsKey(l)) {
                        seen.put(l, new PinyinAlt(l, l, 1));
                    }
                }
            }
        }
        return new ArrayList<>(seen.values());
    }

    /** Number of non-empty pinyin syllables in a {@code '}-separated string. */
    private static int countSyllables(String s) {
        if (s == null || s.isEmpty()) return 0;
        int n = 0;
        for (String seg : s.split("'")) {
            if (!seg.isEmpty()) n++;
        }
        return n;
    }

    // ===== Prediction =====

    /**
     * Show prediction candidates (NextTokens) if context is available.
     *
     * @param enOnly true when in English mode
     */
    private void showPredictions(boolean enOnly) {
        if (!predictionEnabled || privateField || state.contextIds.isEmpty()) {
            exitPrediction();
            publish();
            return;
        }
        DecodeResult[] results = decoder.nextTokens(
                state.contextIdsArray(), PREDICTION_LIMIT, enOnly);
        if (results.length == 0) {
            exitPrediction();
            publish();
            return;
        }
        state.predicting = true;
        candidates = new ArrayList<>(results.length);
        for (DecodeResult r : results) candidates.add(r);
        topUnits = "";
        pinyinAlts = Collections.emptyList();
        publish();
    }

    private void exitPrediction() {
        state.predicting = false;
        candidates = Collections.emptyList();
        topUnits = "";
    }

    /** Include the output script in the key so traditional text is not replayed in simplified mode. */
    private String learnedLayoutId() {
        String layoutId = chineseLayout == ChineseLayout.T9 ? "T9" : "QWERTY";
        return layoutId + (traditionalEnabled ? "_TRAD" : "_SIMPLIFIED");
    }

    /** Queue native language-model learning in the same transaction as the visible text. */
    /**
     * [PD-V21] A remembered sentence only counts as a COMPLETE match when its reading covers
     * the whole typed code (letters of the reading == length of the code). An entry stored with
     * the full key code but only a shorter reading would otherwise swallow the whole input and
     * commit just its short text.
     */
    private static boolean learnedEntryCoversCode(LearnedSentenceStore.Entry entry, String code) {
        if (entry == null || entry.pinyin == null || code == null) return false;
        return entry.pinyin.replace("'", "").length() == code.replace("'", "").length();
    }

    /** [PD-V9] Empty context (frequency only) for a single character, else the real context. */
    private int[] singleCharOrContext(DecodeResult c) {
        int chars = c.text == null ? 0 : c.text.codePointCount(0, c.text.length());
        return (NATIVE_LEARNING_V9 && chars < 2) ? new int[0] : state.contextIdsArray();
    }

    private void queueNativeLearning(int[] context, int[] tokens) {
        if (privateField || context == null || tokens == null || tokens.length == 0) return;
        final int[] contextCopy = context.clone();
        final int[] tokenCopy = tokens.clone();
        pendingLearningActions.add(() -> decoder.learnUserSentence(contextCopy, tokenCopy));
    }

    /** Queue selected-word learning for the successful composition commit. */
    private void flushPendingContextChoices() {
        if (!privateField && contextualSelectionMemory != null
                && !pendingContextChoices.isEmpty()) {
            final List<PendingContextChoice> choices = new ArrayList<>(pendingContextChoices);
            final int[][] following = new int[choices.size()][];
            for (int i = 0; i < choices.size(); i++) {
                following[i] = followingTokenContext(i);
            }
            final ContextualSelectionMemory store = contextualSelectionMemory;
            pendingLearningActions.add(() -> {
                for (int i = 0; i < choices.size(); i++) {
                    PendingContextChoice choice = choices.get(i);
                    store.learn(choice.pinyin, choice.text, choice.context,
                            choice.tokenIds, following[i]);
                }
            });
        }
        pendingContextChoices.clear();
    }

    private void removeLastPendingContextChoice() {
        if (!pendingContextChoices.isEmpty()) {
            pendingContextChoices.remove(pendingContextChoices.size() - 1);
        }
    }

    /** Collect up to two token IDs selected after the given segment. */
    private int[] followingTokenContext(int choiceIndex) {
        int[] result = new int[2];
        int count = 0;
        for (int i = choiceIndex + 1;
                i < pendingContextChoices.size() && count < result.length; i++) {
            int[] tokens = pendingContextChoices.get(i).tokenIds;
            if (tokens == null || tokens.length == 0) break; // [PD-V8] gap ends the right context
            for (int token : tokens) {
                result[count++] = token;
                if (count == result.length) break;
            }
        }
        if (count == result.length) return result;
        int[] trimmed = new int[count];
        System.arraycopy(result, 0, trimmed, 0, count);
        return trimmed;
    }

    /**
     * Context visible at the current selection point: committed history plus
     * earlier manually selected segments in the current composition.
     */
    private int[] currentLearningContext() {
        List<Integer> ids = new ArrayList<>(state.contextIds);
        for (int[] selected : selectionTokenIds) {
            // [PD-V8] a selection without token ids breaks the context chain
            if (selected == null || selected.length == 0) { ids.clear(); continue; }
            for (int token : selected) ids.add(token);
        }
        int keep = Math.min(2, ids.size());
        int[] result = new int[keep];
        for (int i = 0; i < keep; i++) {
            result[i] = ids.get(ids.size() - keep + i);
        }
        return result;
    }

    /** Queue the exact input code and chosen pinyin for the successful commit callback. */
    private void learnCompletedSentence(String text) {
        if (privateField || learnedSentenceStore == null || state.selections.isEmpty()) return;
        String code = LearnedSentenceStore.originalInputCode(state);
        String pinyin = LearnedSentenceStore.selectedPinyin(state);
        if (code.isEmpty() || pinyin.length() == 0 || text == null || text.isEmpty()) return;
        String layoutId = learnedLayoutId();
        final LearnedSentenceStore store = learnedSentenceStore;
        final String learnedCode = code;
        final String learnedPinyin = pinyin;
        final String learnedText = text;
        pendingLearningActions.add(() -> store.learn(
                layoutId, learnedCode, learnedPinyin, learnedText));
    }

    /**
     * Reset input state but keep prediction context.
     */
    private void resetInput() {
        clearDecodeCache();
        state.reset();
        selectionTokenIds.clear();
        selectionCharCounts.clear();
        pendingContextChoices.clear();
        pinyinAlts = Collections.emptyList();
        topUnits = "";
        inPunctuationPicker = false;
        inWordToCharMode = false;
        choosingWordToCharCharacter = false;
        wordToCharPhrase = "";
        wordToCharCandidateIndex = -1;
    }

    // ===== English completion =====

    private void refreshEnglishCompletions() {
        DecodeResult[] results = decoder.getTokens(
                englishBuffer.toString(), PREDICTION_LIMIT, true);
        candidates = new ArrayList<>(results.length);
        for (DecodeResult r : results) candidates.add(r);
        topUnits = "";
        pinyinAlts = Collections.emptyList();
        publish();
    }

    /**
     * Commit the English buffer as-is (user pressed space without
     * picking a completion).
     */
    private void commitEnglishBuffer() {
        commitEnglishBuffer(false);
    }

    /** Commit the current English preedit; space is explicit when requested. */
    private void commitEnglishBuffer(boolean appendSpace) {
        String text = englishBuffer.toString();
        englishBuffer.setLength(0);
        fireCommitText(appendSpace ? text + " " : text);
        previousCommitEndsWithAsciiWord = endsWithAsciiWord(text);
        fireSetComposingText("");
        candidates = Collections.emptyList();
        // No context push for raw text (no token IDs)
        publish();
    }

    // ===== Helpers =====

    private static boolean startsWithAsciiWord(String text) {
        return text != null && !text.isEmpty() && isAsciiWordChar(text.charAt(0));
    }

    private static boolean endsWithAsciiWord(String text) {
        return text != null && !text.isEmpty()
                && isAsciiWordChar(text.charAt(text.length() - 1));
    }

    private static boolean isAsciiWordChar(char c) {
        return c <= 0x7f && (Character.isLetterOrDigit(c) || c == '_');
    }

    private void resetAll() {
        clearDecodeCache();
        state.reset();
        selectionTokenIds.clear();
        selectionCharCounts.clear();
        pendingContextChoices.clear();
        candidates = Collections.emptyList();
        pinyinAlts = Collections.emptyList();
        topUnits = "";
        inPunctuationPicker = false;
        inWordToCharMode = false;
        choosingWordToCharCharacter = false;
        wordToCharPhrase = "";
        wordToCharCandidateIndex = -1;
        returnToT9ChineseAfterSymbol = false;
        englishBuffer.setLength(0);
        previousCommitEndsWithAsciiWord = false;
        publish();
    }

    private void publish() {
        Snapshot snap = new Snapshot(
                state.copy(),
                tradTransform(candidates),
                new ArrayList<>(pinyinAlts),
                topUnits,
                mode,
                chineseLayout,
                englishBuffer.toString(),
                inPunctuationPicker,
                wordToCharCandidateIndex);
        mainRunner.post(() -> {
            if (observer != null) observer.onStateChanged(snap);
        });
    }

    /**
     * Apply traditional conversion to a candidate list (per-token via
     * {@link com.shiyu.sime.ime.data.TraditionalConverter}). Returns
     * a defensive copy regardless so the caller can mutate freely.
     */
    private List<DecodeResult> tradTransform(List<DecodeResult> in) {
        if (!traditionalEnabled || tradConverter == null || in.isEmpty()) {
            return new ArrayList<>(in);
        }
        List<DecodeResult> out = new ArrayList<>(in.size());
        for (DecodeResult r : in) {
            String trad = tradConverter.convert(r.tokenIds, r.text);
            if (trad.equals(r.text)) {
                out.add(r);
            } else {
                out.add(new DecodeResult(trad, r.units, r.consumed, r.tokenIds, r.score,
                        r.fuzzyMatchCount, r.fuzzyPenalty));
            }
        }
        return out;
    }

    /** Trad-aware text accessor for a single DecodeResult. */
    private String tradTextOf(DecodeResult r) {
        if (!traditionalEnabled || tradConverter == null) return r.text;
        return tradConverter.convert(r.tokenIds, r.text);
    }
}
