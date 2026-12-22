package com.auras.orbit.ui;

import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.List;

/** TV-only directional navigation: vertical moves preserve the last intentional horizontal anchor. */
final class TvDirectionalFocusController {
    private ViewGroup root, sidebar, content;
    private View page;
    private float anchor = Float.NaN;
    private long generation;
    private int pendingDirection;
    private View lastFocus;
    private View lastContentFocus;
    private RecyclerView pendingViewport;

    void mount(ViewGroup root, ViewGroup sidebar, ViewGroup content, View page) {
        generation++;
        this.root = root;
        this.sidebar = sidebar;
        this.content = content;
        this.page = page;
        anchor = Float.NaN;
        lastFocus = null;
        lastContentFocus = null;
        pendingViewport = null;
        pendingDirection = 0;
    }

    long generation() { return generation; }

    boolean handle(KeyEvent event, View focused) {
        int key = event.getKeyCode();
        boolean horizontal = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean vertical = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN;
        if ((!horizontal && !vertical) || root == null || !root.isAttachedToWindow()
                || focused == null || !within(root, focused)) return false;
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        // Let editors handle caret movement. At an edge, navigate within the pane.
        if (focused instanceof EditText) {
            EditText editor = (EditText) focused;
            android.text.Layout layout = editor.getLayout();
            int selection = editor.getSelectionEnd();
            if (horizontal) {
                if (layout == null || selection < 0 || selection > editor.length()
                        || editor.getSelectionStart() != selection || editor.getMaxLines() != 1) return false;
                int line = layout.getLineForOffset(selection);
                float cursor = layout.getPrimaryHorizontal(selection);
                if ((key == KeyEvent.KEYCODE_DPAD_LEFT && cursor > layout.getLineLeft(line) + 1)
                        || (key == KeyEvent.KEYCODE_DPAD_RIGHT && cursor < layout.getLineRight(line) - 1)) {
                    return false;
                }
            }
            if (layout != null && selection >= 0 && selection <= editor.length()) {
                int line = layout.getLineForOffset(selection);
                if ((key == KeyEvent.KEYCODE_DPAD_UP && line > 0)
                        || (key == KeyEvent.KEYCODE_DPAD_DOWN && line < layout.getLineCount() - 1)) {
                    return false;
                }
            }
        }
        int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                : key == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
        if (pendingViewport != null && vertical && pendingDirection == direction) return true;
        generation++;
        pendingViewport = null;
        pendingDirection = 0;
        if (horizontal || focused != lastFocus || Float.isNaN(anchor)) anchor = centerX(focused);
        if (within(content, focused)) lastContentFocus = focused;
        if (within(sidebar, focused)) {
            if (vertical) {
                View target = alignedVertical(sidebar, focused, direction, anchor);
                if (target != null) move(target, false);
            } else if (direction == towardContentDirection()) {
                if (within(content, lastContentFocus) && lastContentFocus.isAttachedToWindow()
                        && lastContentFocus.isShown() && lastContentFocus.getGlobalVisibleRect(new Rect())
                        && move(lastContentFocus, true)) return true;
                List<View> visible = new ArrayList<>();
                Rect visibleBounds = new Rect();
                for (View candidate : focusables(content)) {
                    if (candidate.getGlobalVisibleRect(visibleBounds) && !visibleBounds.isEmpty()) {
                        visible.add(candidate);
                    }
                }
                View target = closestY(visible, focused);
                if (target != null) move(target, true);
            }
            return true;
        }
        if (!within(content, focused)) return false;
        int nextId = direction == View.FOCUS_LEFT ? focused.getNextFocusLeftId()
                : direction == View.FOCUS_RIGHT ? focused.getNextFocusRightId()
                : direction == View.FOCUS_UP ? focused.getNextFocusUpId() : focused.getNextFocusDownId();
        View explicit = nextId == View.NO_ID ? null : root.findViewById(nextId);
        if (explicit != focused && within(content, explicit) && explicit.isShown()
                && explicit.isEnabled() && explicit.isFocusable() && move(explicit, horizontal)) return true;
        RecyclerView outer = page instanceof RecyclerView ? (RecyclerView) page : null;
        if (outer != null && outer.getLayoutManager() instanceof LinearLayoutManager
                && ((LinearLayoutManager) outer.getLayoutManager()).getOrientation() == RecyclerView.VERTICAL) {
            View row = outer.findContainingItemView(focused);
            if (vertical) {
                if (row == null) {
                    if (direction == View.FOCUS_DOWN) {
                        LinearLayoutManager layout = (LinearLayoutManager) outer.getLayoutManager();
                        int first = layout.findFirstVisibleItemPosition();
                        seekRow(outer, Math.max(0, first), 1, generation, 12);
                    }
                    else moveWithin(content, focused, direction, true);
                } else {
                    RecyclerView rail = horizontalRailOf(focused, row);
                    if (rail == null || direction == View.FOCUS_UP) {
                        View aligned = alignedVertical(row, focused, direction, anchor);
                        if (aligned != null) { move(aligned, false); return true; }
                    }
                    int position = outer.getChildAdapterPosition(row);
                    if (position != RecyclerView.NO_POSITION) {
                        int step = direction == View.FOCUS_DOWN ? 1 : -1;
                        seekRow(outer, position + step, step, generation, 12);
                    }
                }
                return true;
            }
            if (row != null) {
                RecyclerView rail = horizontalRailOf(focused, row);
                if (rail != null) {
                    View target = focused.focusSearch(direction);
                    if (target != focused && within(rail, target)) move(target, true);
                    else if (atRailStart(rail, focused)
                            && direction == logicalStartDirection(rail)) {
                        // Rail layout managers own their logical start/end semantics.
                        // Honor their explicit sidebar destination in either direction.
                        View nav = within(sidebar, target) && target.isShown()
                                && target.isEnabled() && target.isFocusable()
                                ? target : sidebarDestination(focused);
                        if (nav != null) move(nav, true);
                    } else lastFocus = focused;
                    return true;
                }
                moveWithin(row, focused, direction, false);
                return true;
            }
        }
        // Keep ordinary page navigation inside content, with a logical start exit.
        moveWithin(content, focused, direction, vertical);
        return true;
    }

    private void moveWithin(View scope, View focused, int direction, boolean vertical) {
        List<View> candidates;
        if (scope == content) {
            boolean inPage = within(page, focused);
            candidates = inPage ? focusables(page) : focusablesOutsidePage(content);
            if (vertical && !inPage && direction == View.FOCUS_DOWN) {
                Rect visible = new Rect();
                for (View candidate : focusables(page)) {
                    if (candidate.getGlobalVisibleRect(visible) && !visible.isEmpty()) {
                        candidates.add(candidate);
                    }
                }
            }
        } else {
            candidates = focusables(scope);
        }
        if (vertical) {
            View target = alignedVertical(candidates, focused, direction, anchor);
            if (target == null && scope == content && within(page, focused)
                    && direction == View.FOCUS_UP) {
                target = alignedVertical(focusablesOutsidePage(content), focused, direction, anchor);
            }
            if (target != null) move(target, false);
            else lastFocus = focused;
            return;
        }
        View best = null;
        float distance = Float.MAX_VALUE;
        float x = centerX(focused);
        for (View candidate : candidates) {
            if (candidate == focused || !sameVisualRow(focused, candidate)) continue;
            float delta = centerX(candidate) - x;
            if (direction == View.FOCUS_LEFT ? delta >= 0 : delta <= 0) continue;
            if (Math.abs(delta) < distance) { best = candidate; distance = Math.abs(delta); }
        }
        if (best != null) move(best, true);
        else if (direction == logicalStartDirection(root)) {
            View target = sidebarDestination(focused);
            if (target != null) move(target, true);
            else lastFocus = focused;
        } else lastFocus = focused;
    }

    private void seekRow(RecyclerView viewport, int position, int step, long token, int frames) {
        if (generation != token || root == null || !within(root, viewport)
                || !viewport.isAttachedToWindow() || frames <= 0 || viewport.getAdapter() == null) {
            if (generation == token) { pendingViewport = null; pendingDirection = 0; }
            return;
        }
        int count = viewport.getAdapter().getItemCount();
        if (position < 0 || position >= count) {
            pendingViewport = null;
            pendingDirection = 0;
            if (position < 0) {
                View top = closestX(focusablesOutsidePage(content), anchor);
                if (top != null) move(top, false);
            }
            return;
        }
        RecyclerView.ViewHolder holder = viewport.findViewHolderForAdapterPosition(position);
        if (holder != null) {
            View row = holder.itemView;
            RecyclerView rail = firstHorizontalRail(row);
            List<View> candidates = rail == null ? focusables(row) : focusables(rail);
            if (rail != null) {
                // Prefer actual cards, rather than a clipped offscreen child or Clear All.
                ArrayList<View> visible = new ArrayList<>();
                Rect r = bounds(rail);
                for (View view : candidates) {
                    Rect b = bounds(view);
                    if (b.centerX() >= r.left && b.centerX() <= r.right
                            && !"home_continue_clear_all".equals(view.getTag())) visible.add(view);
                }
                if (!visible.isEmpty()) candidates = visible;
            }
            View target = closestX(candidates, anchor);
            if (target != null) {
                pendingViewport = null;
                pendingDirection = 0;
                if (move(target, false)) return;
            }
            if (rail == null || rail.getAdapter() == null || rail.getAdapter().getItemCount() == 0) {
                seekRow(viewport, position + step, step, token, frames);
                return;
            }
        }
        pendingViewport = viewport;
        pendingDirection = step > 0 ? View.FOCUS_DOWN : View.FOCUS_UP;
        viewport.scrollToPosition(position);
        final long rowId = viewport.getAdapter().hasStableIds()
                ? viewport.getAdapter().getItemId(position) : RecyclerView.NO_ID;
        viewport.postOnAnimation(() -> {
            int next = position;
            RecyclerView.Adapter<?> adapter = viewport.getAdapter();
            if (adapter == null || generation != token) return;
            if (rowId != RecyclerView.NO_ID && (next >= adapter.getItemCount()
                    || adapter.getItemId(next) != rowId)) {
                next = -1;
                for (int i = 0; i < adapter.getItemCount(); i++) {
                    if (adapter.getItemId(i) == rowId) { next = i; break; }
                }
                if (next < 0) { pendingViewport = null; pendingDirection = 0; return; }
            }
            seekRow(viewport, next, step, token, frames - 1);
        });
    }

    private List<View> focusablesOutsidePage(View scope) {
        ArrayList<View> result = new ArrayList<>();
        for (View v : focusables(scope)) if (!within(page, v)) result.add(v);
        return result;
    }

    private boolean move(View target, boolean horizontal) {
        if (target == null || !target.requestFocus()) return false;
        lastFocus = target;
        if (horizontal) anchor = centerX(target);
        return true;
    }

    private static View alignedVertical(View scope, View current, int direction, float anchor) {
        return alignedVertical(focusables(scope), current, direction, anchor);
    }

    private static View alignedVertical(List<View> candidates, View current, int direction, float anchor) {
        Rect from = bounds(current);
        Rect nearestRow = null;
        int bestGap = Integer.MAX_VALUE;
        for (View v : candidates) {
            if (v == current) continue;
            Rect b = bounds(v);
            int dy = b.centerY() - from.centerY();
            if (direction == View.FOCUS_UP ? dy >= 0 : dy <= 0) continue;
            if (b.bottom > from.top && b.top < from.bottom) continue;
            int gap = direction == View.FOCUS_UP ? from.top - b.bottom : b.top - from.bottom;
            if (gap < bestGap) {
                nearestRow = b;
                bestGap = gap;
            }
        }
        if (nearestRow == null) return null;
        View best = null;
        float bestX = Float.MAX_VALUE;
        for (View v : candidates) {
            if (v == current) continue;
            Rect b = bounds(v);
            int dy = b.centerY() - from.centerY();
            if (direction == View.FOCUS_UP ? dy >= 0 : dy <= 0) continue;
            if (b.bottom > from.top && b.top < from.bottom) continue;
            int overlap = Math.min(b.bottom, nearestRow.bottom) - Math.max(b.top, nearestRow.top);
            if (overlap * 2 < Math.min(b.height(), nearestRow.height())) continue;
            float dx = Math.abs(b.centerX() - anchor);
            if (dx < bestX) { best = v; bestX = dx; }
        }
        return best;
    }

    private static View closestY(List<View> candidates, View current) {
        int y = bounds(current).centerY();
        View best = null;
        int distance = Integer.MAX_VALUE;
        for (View candidate : candidates) {
            int d = Math.abs(bounds(candidate).centerY() - y);
            if (d < distance) { best = candidate; distance = d; }
        }
        return best;
    }

    private int towardContentDirection() {
        return logicalStartDirection(root) == View.FOCUS_LEFT
                ? View.FOCUS_RIGHT : View.FOCUS_LEFT;
    }

    private static int logicalStartDirection(View view) {
        return view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                ? View.FOCUS_RIGHT : View.FOCUS_LEFT;
    }

    private View sidebarDestination(View current) {
        List<View> items = focusables(sidebar);
        for (View item : items) if (item.isSelected()) return item;
        return closestY(items, current);
    }

    private static boolean atRailStart(RecyclerView rail, View focused) {
        View item = rail.findContainingItemView(focused);
        return item != null && rail.getChildAdapterPosition(item) == 0;
    }

    private static View closestX(List<View> candidates, float anchor) {
        View best = null;
        float distance = Float.MAX_VALUE;
        for (View v : candidates) {
            float d = Math.abs(centerX(v) - anchor);
            if (d < distance) { best = v; distance = d; }
        }
        return best;
    }

    private static List<View> focusables(View scope) {
        ArrayList<View> result = new ArrayList<>();
        collect(scope, result);
        return result;
    }

    private static void collect(View v, List<View> output) {
        if (v == null || v.getVisibility() != View.VISIBLE || !v.isShown() || !v.isEnabled()) return;
        if (!(v instanceof RecyclerView) && !(v instanceof android.widget.ScrollView)
                && !(v instanceof android.widget.HorizontalScrollView) && v.isFocusable()
                && (v.isClickable() || v instanceof android.widget.LinearLayout)
                && v.getWidth() > 0 && v.getHeight() > 0) {
            output.add(v);
            if (!(v instanceof ViewGroup)) return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), output);
        }
    }

    private static RecyclerView firstHorizontalRail(View view) {
        if (view instanceof RecyclerView && isHorizontal((RecyclerView) view)) return (RecyclerView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                RecyclerView r = firstHorizontalRail(group.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static RecyclerView horizontalRailOf(View child, View boundary) {
        for (View v = child; v != null && v != boundary; v = parent(v)) {
            if (v instanceof RecyclerView && isHorizontal((RecyclerView) v)) return (RecyclerView) v;
        }
        return null;
    }

    private static boolean isHorizontal(RecyclerView rv) {
        return rv.getLayoutManager() instanceof LinearLayoutManager
                && ((LinearLayoutManager) rv.getLayoutManager()).getOrientation() == RecyclerView.HORIZONTAL;
    }

    private static boolean sameVisualRow(View a, View b) {
        Rect x = bounds(a), y = bounds(b);
        return x.top < y.bottom && y.top < x.bottom;
    }

    private static Rect bounds(View v) {
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        return new Rect(xy[0], xy[1], xy[0] + v.getWidth(), xy[1] + v.getHeight());
    }

    private static float centerX(View view) { return bounds(view).centerX(); }

    private static boolean within(View root, View child) {
        if (root == null) return false;
        for (View v = child; v != null; v = parent(v)) if (v == root) return true;
        return false;
    }

    private static View parent(View view) {
        return view.getParent() instanceof View ? (View) view.getParent() : null;
    }
}
