package com.shiyu.sime.ime.candidates;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.PopupWindow;
import android.widget.TextView;

import com.shiyu.sime.ime.keyboard.framework.KeyView;
import com.shiyu.sime.ime.theme.SimeTheme;

/**
 * [PD-V18] Drag a candidate to any other candidate position.
 *
 * <p>Hold a candidate for {@link KeyView#LONG_PRESS_DELAY_MS}, then move the finger: the candidate
 * follows the finger as a floating chip. Release over another candidate to move it there.
 * Dragging onto the bar's ∨ button opens the "more candidates" panel; holding the dragged chip
 * near the top/bottom edge of that panel turns its pages. If the finger stays still the usual
 * long-press menu still opens after {@link CandidateMenu#LONG_PRESS_MS}.
 */
public final class CandidateDrag {
    /** What the drag needs from the surrounding input view. */
    public interface Host {
        /** Whether candidate tuning is currently possible. */
        boolean canDrag();
        /** Candidate index under a screen point, or -1. */
        int indexAt(float rawX, float rawY);
        /** True when the point is over the (closed) bar's ∨ button. */
        boolean overExpandButton(float rawX, float rawY);
        /** Open the "more candidates" panel. */
        void expandPanel();
        /** -1 / +1 when the point is in the top / bottom edge zone of the open panel, else 0. */
        int edgeDirection(float rawX, float rawY);
        /** Turn the open panel one page (direction -1 = up, +1 = down). */
        void pageScroll(int direction);
        /** Move the candidate at {@code from} to position {@code to}. */
        void onMove(int from, int to);
    }

    private static volatile Host host;

    public static void setHost(Host h) { host = h; }

    /** Clear the host only if it is still {@code h} (a newer view may have replaced it). */
    public static void clearHost(Host h) { if (host == h) host = null; }

    private static final long AUTO_PAGE_FIRST_MS = 400;
    private static final long AUTO_PAGE_REPEAT_MS = 700;

    private CandidateDrag() {}

    /** True if the screen point lies inside {@code v}. */
    public static boolean containsRaw(View v, float x, float y) {
        if (v == null || v.getWidth() <= 0) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return x >= loc[0] && x < loc[0] + v.getWidth()
                && y >= loc[1] && y < loc[1] + v.getHeight();
    }

    /** Replace the plain long-press of a candidate cell by hold-to-drag plus the long-press menu. */
    public static void attach(View v, int idx, Runnable onMenu) {
        v.setOnTouchListener(new DragTouch(v, idx, onMenu));
    }

    private static final class DragTouch implements View.OnTouchListener {
        private final View v;
        private final int idx;
        private final Runnable onMenu;
        private final int slop;
        private boolean armed, dragging, menuFired, expandRequested, pageScheduled;
        private float downX, downY, lastX, lastY;
        private PopupWindow ghost;
        private TextView ghostText;

        private final Runnable armTask = new Runnable() {
            @Override public void run() {
                Host h = host;
                if (h == null || !h.canDrag()) return;
                armed = true;
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                // From now on scroll containers must not steal the gesture.
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
            }
        };

        private final Runnable menuTask = new Runnable() {
            @Override public void run() {
                if (dragging) return;
                menuFired = true;
                v.setPressed(false);
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                onMenu.run();
            }
        };

        private final Runnable pageTask = new Runnable() {
            @Override public void run() {
                Host h = host;
                int dir = (dragging && h != null) ? h.edgeDirection(lastX, lastY) : 0;
                if (dir == 0) { pageScheduled = false; return; }
                h.pageScroll(dir);
                v.postDelayed(this, AUTO_PAGE_REPEAT_MS);
            }
        };

        DragTouch(View v, int idx, Runnable onMenu) {
            this.v = v;
            this.idx = idx;
            this.onMenu = onMenu;
            this.slop = ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        }

        @Override
        public boolean onTouch(View view, MotionEvent e) {
            lastX = e.getRawX();
            lastY = e.getRawY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    armed = dragging = menuFired = expandRequested = pageScheduled = false;
                    downX = lastX;
                    downY = lastY;
                    view.postDelayed(armTask, KeyView.LONG_PRESS_DELAY_MS);
                    view.postDelayed(menuTask, CandidateMenu.LONG_PRESS_MS);
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) { updateDrag(); return true; }
                    if (menuFired) return true;
                    if (Math.abs(lastX - downX) > slop || Math.abs(lastY - downY) > slop) {
                        if (armed) { startDrag(); return true; }
                        cancelTimers(); // an ordinary swipe: let the parent scroll
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                    cancelTimers();
                    if (dragging) { finishDrag(true); return true; }
                    if (menuFired) { menuFired = false; return true; }
                    armed = false;
                    return false;
                case MotionEvent.ACTION_CANCEL:
                    cancelTimers();
                    if (dragging) finishDrag(false);
                    menuFired = false;
                    armed = false;
                    return false;
                default:
                    return dragging || menuFired;
            }
        }

        private void cancelTimers() {
            v.removeCallbacks(armTask);
            v.removeCallbacks(menuTask);
        }

        private void startDrag() {
            dragging = true;
            v.removeCallbacks(menuTask);
            v.setPressed(false);
            showGhost();
            updateDrag();
        }

        private void updateDrag() {
            Host h = host;
            moveGhost();
            if (h == null) return;
            if (!expandRequested && h.overExpandButton(lastX, lastY)) {
                expandRequested = true;
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                h.expandPanel();
            }
            if (!pageScheduled && h.edgeDirection(lastX, lastY) != 0) {
                pageScheduled = true;
                v.postDelayed(pageTask, AUTO_PAGE_FIRST_MS);
            }
        }

        private void finishDrag(boolean drop) {
            dragging = false;
            armed = false;
            v.removeCallbacks(pageTask);
            pageScheduled = false;
            hideGhost();
            Host h = host;
            if (!drop || h == null) return;
            int to = h.indexAt(lastX, lastY);
            if (to >= 0 && to != idx) h.onMove(idx, to);
        }

        // ----- floating chip that shows what is being dragged -----

        private void showGhost() {
            Context ctx = v.getContext();
            SimeTheme theme = SimeTheme.fromContext(ctx);
            float density = ctx.getResources().getDisplayMetrics().density;
            ghostText = new TextView(ctx);
            ghostText.setText(v instanceof TextView ? ((TextView) v).getText() : "");
            ghostText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
            ghostText.setTextColor(theme.candidateHighlight);
            ghostText.setPadding(Math.round(16 * density), Math.round(8 * density),
                    Math.round(16 * density), Math.round(8 * density));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(theme.keyBackground);
            bg.setCornerRadius(10 * density);
            bg.setStroke(Math.round(2 * density), theme.candidateHighlight);
            ghostText.setBackground(bg);
            ghostText.setElevation(8 * density);
            ghostText.setAlpha(0.95f);
            ghostText.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            ghost = new PopupWindow(ghostText, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, false);
            ghost.setTouchable(false);
            ghost.setClippingEnabled(false);
            try {
                int[] off = ghostOffsets();
                ghost.showAsDropDown(v, off[0], off[1]);
            } catch (RuntimeException ex) {
                ghost = null; // window token gone; drag still works without the chip
            }
        }

        /** Offsets from the anchor's bottom-left so the chip sits above the finger. */
        private int[] ghostOffsets() {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            float density = v.getResources().getDisplayMetrics().density;
            int w = ghostText.getMeasuredWidth();
            int hgt = ghostText.getMeasuredHeight();
            int x = Math.round(lastX - loc[0] - w / 2f);
            int y = Math.round(lastY - hgt - 24 * density - (loc[1] + v.getHeight()));
            return new int[] {x, y};
        }

        private void moveGhost() {
            if (ghost == null || !ghost.isShowing()) return;
            try {
                int[] off = ghostOffsets();
                ghost.update(v, off[0], off[1], -1, -1);
            } catch (RuntimeException ignored) { }
        }

        private void hideGhost() {
            if (ghost != null) {
                try { ghost.dismiss(); } catch (RuntimeException ignored) { }
                ghost = null;
            }
        }
    }
}
