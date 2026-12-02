package com.shiyu.sime.ime.keyboard;

import com.shiyu.sime.ime.theme.Typography;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.shiyu.sime.QuickPhraseEditActivity;
import com.shiyu.sime.ime.data.ClipboardStore;
import com.shiyu.sime.ime.data.QuickPhraseStore;
import com.shiyu.sime.ime.feedback.InputFeedbacks;

import java.util.List;

/**
 * Unified picker panel with two tabs: 剪切板 (clipboard history) and
 * 个人字典 (quick phrases). Mirrors the reference UI layout —
 * <pre>
 *   [tabs (剪切板 | 个人字典)]                             [+]
 *   ┌───────────────────────────────────────┐  [✎]  [🗑]
 *   │  entry text                       ⋮   │
 *   └───────────────────────────────────────┘
 *   …more rows…
 * </pre>
 *
 * <p>Tap on the entry card → commit text + exit panel.
 * <p>"+" launches {@link QuickPhraseEditActivity} for adding a phrase
 * (only meaningful on the 个人字典 tab).
 * <p>"✎" launches the same activity in edit mode (个人字典 only).
 * <p>"🗑" removes the row from the active store.
 * <p>Switching tabs fires {@link Listener#onSwitchTab(Tab)} so the
 * host can swap the IME mode (which causes the panel to be rebuilt
 * with the new tab pre-selected).
 */
public class PickerPanelView extends KeyboardView {

    public enum Tab {
        QUICK_PHRASE,
        CLIPBOARD
    }

    public interface Listener {
        void onPick(String text);
        void onSwitchTab(Tab tab);
        /** "+" tapped on QUICK_PHRASE tab — open in-IME composer for new entry. */
        void onAddPhrase();
        /** "✎" tapped on a QUICK_PHRASE row — open composer in edit mode. */
        void onEditPhrase(int index, String currentText, String pinyin);
    }

    private final Tab activeTab;
    private final QuickPhraseStore phraseStore;
    private final ClipboardStore clipboardStore;
    private LinearLayout listContainer;
    private Listener listener;

    public PickerPanelView(Context context, Tab tab) {
        super(context);
        this.activeTab = tab;
        this.phraseStore = new QuickPhraseStore(context);
        this.clipboardStore = new ClipboardStore(context);
        build();
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    private void build() {
        // === Header row: import | tabs | export ===
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(2), dp(6), dp(2));
        LayoutParams headerLp = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(40));
        addView(header, headerLp);

        if (activeTab == Tab.QUICK_PHRASE) {
            TextView importBtn = new TextView(getContext());
            importBtn.setText("导入文件");
            importBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.CAPTION);
            importBtn.setTextColor(theme.accentColor);
            importBtn.setGravity(Gravity.CENTER);
            importBtn.setPadding(dp(4), 0, dp(4), 0);
            importBtn.setClickable(true);
            importBtn.setFocusable(true);
            importBtn.setSingleLine(true);
            InputFeedbacks.wireClick(importBtn, () -> {
                Intent intent = new Intent(getContext(), com.shiyu.sime.ImportLearningActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
            });
            header.addView(importBtn, new LinearLayout.LayoutParams(0,
                    LayoutParams.MATCH_PARENT, 1f));
        } else {
            View leftSpacer = new View(getContext());
            header.addView(leftSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        }

        // Tab pill remains centered between the two file actions.
        LinearLayout tabPill = new LinearLayout(getContext());
        tabPill.setOrientation(LinearLayout.HORIZONTAL);
        tabPill.setBackground(roundedRect(theme.functionKeyBackground, dp(16)));
        tabPill.setPadding(dp(2), dp(2), dp(2), dp(2));
        header.addView(tabPill, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        tabPill.addView(buildTab("剪切板", Tab.CLIPBOARD));
        tabPill.addView(buildTab("个人字典", Tab.QUICK_PHRASE));

        if (activeTab == Tab.QUICK_PHRASE) {
            TextView exportBtn = new TextView(getContext());
            exportBtn.setText("导出文件");
            exportBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.CAPTION);
            exportBtn.setTextColor(theme.accentColor);
            exportBtn.setGravity(Gravity.CENTER);
            exportBtn.setPadding(dp(4), 0, dp(4), 0);
            exportBtn.setClickable(true);
            exportBtn.setFocusable(true);
            exportBtn.setSingleLine(true);
            InputFeedbacks.wireClick(exportBtn, () -> {
                Intent intent = new Intent(getContext(), com.shiyu.sime.ExportLearningActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
            });
            header.addView(exportBtn, new LinearLayout.LayoutParams(0,
                    LayoutParams.MATCH_PARENT, 1f));
        } else {
            // Keep the right header slot the same width as the left spacer and
            // the import/export slots on the personal-dictionary tab. This
            // keeps the tab pill at exactly the same horizontal position in
            // both panels while the clear button itself remains 36dp wide.
            LinearLayout clearSlot = new LinearLayout(getContext());
            clearSlot.setGravity(Gravity.CENTER);
            header.addView(clearSlot, new LinearLayout.LayoutParams(0,
                    LayoutParams.MATCH_PARENT, 1f));

            TextView clearBtn = new TextView(getContext());
            clearBtn.setText("🗑");
            clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.CALLOUT);
            clearBtn.setTextColor(0xFFE53935);
            clearBtn.setGravity(Gravity.CENTER);
            clearBtn.setBackground(makeCircleBg(
                    theme.functionKeyBackground, theme.functionKeyBackgroundPressed));
            InputFeedbacks.wireClick(clearBtn, () -> {
                clipboardStore.clearAll();
                renderList();
            });
            clearSlot.addView(clearBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        }

        // Dedicated add-entry row below the tabs. It occupies normal layout
        // space, so its enlarged hit target never overlays the editable list.
        if (activeTab == Tab.QUICK_PHRASE) {
            LinearLayout addRow = new LinearLayout(getContext());
            addRow.setGravity(Gravity.CENTER);
            addRow.setOrientation(LinearLayout.HORIZONTAL);
            addView(addRow, new LayoutParams(LayoutParams.MATCH_PARENT, dp(50)));

            TextView addBtn = new TextView(getContext());
            addBtn.setText("+");
            addBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.DISPLAY);
            addBtn.setTextColor(theme.keyText);
            addBtn.setGravity(Gravity.CENTER);
            addBtn.setBackground(makeCircleBg(
                    theme.functionKeyBackground, theme.functionKeyBackgroundPressed));
            addRow.addView(addBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
            addBtn.setClickable(true);
            addBtn.setFocusable(true);
            InputFeedbacks.wireClick(addBtn, () -> {
                if (listener != null) listener.onAddPhrase();
            });
        }

        // === Body: scrollable list ===
        ScrollView scroll = new ScrollView(getContext());
        LayoutParams scrollLp = new LayoutParams(
                LayoutParams.MATCH_PARENT, 0);
        scrollLp.weight = 1f;
        addView(scroll, scrollLp);

        listContainer = new LinearLayout(getContext());
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(8), dp(4), dp(8), dp(8));
        scroll.addView(listContainer, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        renderList();
    }

    private View buildTab(String label, Tab tab) {
        boolean active = tab == activeTab;
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.SMALL);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), dp(4), dp(16), dp(4));
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        if (active) {
            tv.setTextColor(theme.keyText);
            tv.setBackground(roundedRect(theme.keyBackground, dp(14)));
        } else {
            tv.setTextColor(theme.hintLabelColor);
            tv.setBackgroundColor(Color.TRANSPARENT);
            InputFeedbacks.wireClick(tv, () -> {
                if (listener != null) listener.onSwitchTab(tab);
            });
        }
        return tv;
    }

    private void renderList() {
        listContainer.removeAllViews();
        List<String> items;
        List<QuickPhraseStore.Entry> phraseEntries = null;
        if (activeTab == Tab.QUICK_PHRASE) {
            phraseEntries = phraseStore.getEntries();
            items = new java.util.ArrayList<>();
            for (QuickPhraseStore.Entry entry : phraseEntries) items.add(entry.text);
        } else {
            items = clipboardStore.getAll();
        }
        if (items.isEmpty()) {
            TextView empty = new TextView(getContext());
            empty.setText(activeTab == Tab.QUICK_PHRASE
                    ? "暂无个人字典词条，点击 + 添加"
                    : "剪切板暂无记录\n复制文本后会自动保留最近 "
                            + ClipboardStore.MAX_ITEMS + " 条");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.CAPTION);
            empty.setTextColor(theme.hintLabelColor);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(20), dp(12), dp(20));
            listContainer.addView(empty);
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            QuickPhraseStore.Entry entry = phraseEntries == null ? null : phraseEntries.get(i);
            listContainer.addView(buildRow(i, items.get(i),
                    entry != null ? entry.pinyin : ""));
        }
    }

    private View buildRow(int idx, String text, String pinyin) {
        // Outer row holds: card (text) | edit button | delete button.
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(48));
        rowLp.bottomMargin = dp(6);
        row.setLayoutParams(rowLp);

        // Card body: tappable to commit.
        TextView body = new TextView(getContext());
        body.setText(pinyin.isEmpty() ? text : text + "   [" + pinyin + "]");
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.BODY);
        body.setTextColor(theme.keyText);
        body.setMaxLines(1);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.setPadding(dp(12), 0, dp(12), 0);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setBackground(makeRowBg(theme.keyBackground, theme.keyBackgroundPressed));
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                0, LayoutParams.MATCH_PARENT, 1f);
        body.setLayoutParams(bodyLp);
        body.setClickable(true);
        body.setFocusable(true);
        InputFeedbacks.wireClick(body, () -> {
            if (listener != null) listener.onPick(text);
        });
        row.addView(body);

        // Edit button (个人字典 only).
        if (activeTab == Tab.QUICK_PHRASE) {
            TextView edit = new TextView(getContext());
            edit.setText("✎");
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.TITLE);
            edit.setTextColor(theme.accentColor);
            edit.setGravity(Gravity.CENTER);
            edit.setBackground(makeCircleBg(
                    theme.functionKeyBackground, theme.functionKeyBackgroundPressed));
            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                    dp(36), dp(36));
            editLp.leftMargin = dp(6);
            edit.setLayoutParams(editLp);
            edit.setClickable(true);
            edit.setFocusable(true);
            InputFeedbacks.wireClick(edit, () -> {
                if (listener != null) listener.onEditPhrase(idx, text, pinyin);
            });
            row.addView(edit);
        }

        // Delete button.
        TextView del = new TextView(getContext());
        del.setText("🗑");
        del.setTextSize(TypedValue.COMPLEX_UNIT_SP, Typography.CALLOUT);
        del.setTextColor(0xFFE53935);  // red 600 — matches the reference
        del.setGravity(Gravity.CENTER);
        del.setBackground(makeCircleBg(
                theme.functionKeyBackground, theme.functionKeyBackgroundPressed));
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                dp(36), dp(36));
        delLp.leftMargin = dp(6);
        del.setLayoutParams(delLp);
        del.setClickable(true);
        del.setFocusable(true);
        InputFeedbacks.wireClick(del, () -> {
            if (activeTab == Tab.QUICK_PHRASE) {
                phraseStore.removeAt(idx);
                com.shiyu.sime.SimeService.notifyPersonalDictionaryChanged();
            } else {
                clipboardStore.removeAt(idx);
            }
            renderList();
        });
        row.addView(del);

        return row;
    }

    private void launchAddActivity() {
        Intent intent = new Intent(getContext(), QuickPhraseEditActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
    }

    private void launchEditActivity(int index, String currentText) {
        Intent intent = new Intent(getContext(), QuickPhraseEditActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(QuickPhraseEditActivity.EXTRA_EDIT_INDEX, index);
        intent.putExtra(QuickPhraseEditActivity.EXTRA_INITIAL_TEXT, currentText);
        getContext().startActivity(intent);
    }

    private StateListDrawable makeRowBg(int normal, int pressed) {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed},
                roundedRect(pressed, dp(10)));
        sl.addState(new int[]{}, roundedRect(normal, dp(10)));
        return sl;
    }

    private StateListDrawable makeCircleBg(int normal, int pressed) {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed},
                circle(pressed));
        sl.addState(new int[]{}, circle(normal));
        return sl;
    }

    private GradientDrawable roundedRect(int color, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radiusPx);
        d.setColor(color);
        return d;
    }

    private GradientDrawable circle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }
}
