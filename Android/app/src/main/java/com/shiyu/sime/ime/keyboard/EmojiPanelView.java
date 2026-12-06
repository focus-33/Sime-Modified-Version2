package com.shiyu.sime.ime.keyboard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.shiyu.sime.ime.data.EmojiStore;
import com.shiyu.sime.ime.feedback.InputFeedbacks;
import com.shiyu.sime.ime.theme.Typography;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Full categorized emoji picker and compact frequently-used emoji picker. */
public final class EmojiPanelView extends KeyboardView {

    public interface Listener {
        void onPick(String emoji);
        void onBack();
    }

    private static final String COMMON = "常用";
    private static final int COLUMNS = 8;
    private final boolean commonOnly;
    private final Map<String, List<String>> groups;
    private final List<String> groupNames = new ArrayList<>();
    private LinearLayout tabs;
    private LinearLayout grid;
    private ScrollView emojiScroll;
    private String selectedGroup = COMMON;
    private Listener listener;

    public EmojiPanelView(Context context, boolean commonOnly) {
        super(context);
        this.commonOnly = commonOnly;
        this.groups = EmojiStore.getGroups(context);
        groupNames.add(COMMON);
        if (!commonOnly) groupNames.addAll(groups.keySet());
        build();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    private void build() {
        if (commonOnly) {
            buildQuickEmojiRow();
            return;
        }

        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), 0, dp(4), 0);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, dp(44)));

        HorizontalScrollView tabScroll = new HorizontalScrollView(getContext());
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        header.addView(tabScroll, new LinearLayout.LayoutParams(
                0, LayoutParams.MATCH_PARENT, 1f));
        tabs = new LinearLayout(getContext());
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabs, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        // Keep the back affordance outside the horizontal scroller so it is
        // pinned to the right edge and never moves with the category tabs.
        addBackButton(header, 54, 40, 27f); // [PD-V24] 1.5x of the original (was 2x)

        emojiScroll = new ScrollView(getContext());
        emojiScroll.setFillViewport(false);
        emojiScroll.setVerticalScrollBarEnabled(false);
        LayoutParams scrollLp = new LayoutParams(LayoutParams.MATCH_PARENT, 0);
        scrollLp.weight = 1f;
        addView(emojiScroll, scrollLp);

        grid = new LinearLayout(getContext());
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(3), dp(2), dp(3), dp(3));
        emojiScroll.addView(grid, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        rebuildTabs();
        renderGrid();
    }

    /** Compact one-row quick emoji strip; no category title is shown. */
    private void buildQuickEmojiRow() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), 0, dp(3), 0);
        addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, dp(46)));

        List<String> quick = EmojiStore.getQuickAccess(getContext());
        for (int i = 0; i < 7; i++) {
            final String emoji = i < quick.size() ? quick.get(i) : "";
            TextView cell = new TextView(getContext());
            cell.setText(emoji);
            cell.setTextSize(25);
            cell.setGravity(Gravity.CENTER);
            cell.setSingleLine(true);
            cell.setBackground(makeKeySelector(
                    Color.TRANSPARENT, theme.functionKeyBackgroundPressed));
            row.addView(cell, new LinearLayout.LayoutParams(
                    0, LayoutParams.MATCH_PARENT, 1f));
            if (!emoji.isEmpty()) {
                InputFeedbacks.wireClick(cell, () -> {
                    EmojiStore.recordUse(getContext(), emoji);
                    if (listener != null) listener.onPick(emoji);
                });
            }
        }
        addBackButton(row, 48, 42, 27f); // [PD-V24] 1.5x of the original (was 2x)
    }

    private void addBackButton(LinearLayout parent, int widthDp, int heightDp,
                               float textSizeSp) {
        // [PD-V24] Drawn by hand so the ink of the arrow, not the font's line box, is centred.
        CenteredGlyphView back = new CenteredGlyphView(getContext(), "←", textSizeSp, theme.keyText);
        back.setBackground(makeKeySelector(
                theme.functionKeyBackground, theme.functionKeyBackgroundPressed));
        parent.addView(back, new LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)));
        InputFeedbacks.wireClick(back, () -> {
            if (listener != null) listener.onBack();
        });
    }

    /** A single glyph centred exactly (horizontally and vertically) by its drawn bounds. */
    private static final class CenteredGlyphView extends View {
        private final String glyph;
        private final android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect bounds = new android.graphics.Rect();

        CenteredGlyphView(Context context, String glyph, float textSizeSp, int color) {
            super(context);
            this.glyph = glyph;
            paint.setColor(color);
            paint.setTextAlign(android.graphics.Paint.Align.LEFT);
            paint.setTextSize(android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp,
                    context.getResources().getDisplayMetrics()));
            setClickable(true);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            paint.getTextBounds(glyph, 0, glyph.length(), bounds);
            float x = getWidth() / 2f - bounds.exactCenterX();
            float y = getHeight() / 2f - bounds.exactCenterY();
            canvas.drawText(glyph, x, y, paint);
        }
    }

    private void rebuildTabs() {
        tabs.removeAllViews();
        for (String group : groupNames) {
            TextView tab = new TextView(getContext());
            tab.setText(group);
            tab.setTextSize(Typography.CAPTION * 1.5f); // [PD-V24] 1.5x (was 2x)
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setPadding(dp(9), 0, dp(9), 0);
            boolean selected = group.equals(selectedGroup);
            tab.setTextColor(selected ? theme.keyText : theme.hintLabelColor);
            tab.setBackground(selected
                    ? roundedRect(theme.keyBackground, dp(12))
                    : transparentSelector());
            if (!selected) {
                InputFeedbacks.wireClick(tab, () -> {
                    selectedGroup = group;
                    rebuildTabs();
                    renderGrid();
                });
            }
            tabs.addView(tab, new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, dp(40)));
        }
    }

    private void renderGrid() {
        grid.removeAllViews();
        if (emojiScroll != null) emojiScroll.scrollTo(0, 0);
        List<String> emojis;
        if (COMMON.equals(selectedGroup)) {
            emojis = EmojiStore.getRecent(getContext());
        } else {
            emojis = groups.get(selectedGroup);
        }
        if (emojis == null || emojis.isEmpty()) {
            TextView empty = new TextView(getContext());
            empty.setText("暂无表情");
            empty.setTextColor(theme.hintLabelColor);
            empty.setTextSize(Typography.CAPTION);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, new LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(72)));
            return;
        }

        for (int start = 0; start < emojis.size(); start += COLUMNS) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            grid.addView(row, new LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(42)));
            int end = Math.min(start + COLUMNS, emojis.size());
            for (int i = start; i < end; i++) {
                String emoji = emojis.get(i);
                TextView cell = new TextView(getContext());
                cell.setText(emoji);
                cell.setTextSize(25);
                cell.setGravity(Gravity.CENTER);
                cell.setSingleLine(true);
                cell.setBackground(makeKeySelector(
                        Color.TRANSPARENT, theme.functionKeyBackgroundPressed));
                row.addView(cell, new LinearLayout.LayoutParams(
                        0, LayoutParams.MATCH_PARENT, 1f));
                InputFeedbacks.wireClick(cell, () -> {
                    EmojiStore.recordUse(getContext(), emoji);
                    if (listener != null) listener.onPick(emoji);
                });
            }
        }
    }

    private StateListDrawable transparentSelector() {
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed},
                roundedRect(theme.functionKeyBackgroundPressed, dp(12)));
        selector.addState(new int[]{}, roundedRect(Color.TRANSPARENT, dp(12)));
        return selector;
    }

    private GradientDrawable roundedRect(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(radius);
        drawable.setColor(color);
        return drawable;
    }
}
