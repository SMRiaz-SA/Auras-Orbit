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
    private RecyclerView pendingViewport;

    void mount(ViewGroup root, ViewGroup sidebar, ViewGroup content, View page) {
        generation++;
        this.root = root;
        this.sidebar = sidebar;
        this.content = content;
        this.page = page;
        anchor = Float.NaN;
        lastFocus = null;
        pendingViewport = null;
        pendingDirection = 0;
    }

    long generation() { return generation; }

    boolean handle(KeyEvent event, View focused) {
        int key = event.getKeyCode();
        boolean horizontal = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean vertical = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN;
        if ((!horizontal && !vertical) || root == null || !root.isAttachedToWindow()
                || focused == null || !within(root, focused) || focused instanceof EditText) return false;
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                : key == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : key == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
        if (pendingViewport != null && vertical && pendingDirection == direction) return true;
        generation++;
        pendingViewport = null;
        pendingDirection = 0;
        if (horizontal || focused != lastFocus || Float.isNaN(anchor)) anchor = centerX(focused);
        if (within(sidebar, focused)) {
            View target = focused.focusSearch(direction);
            if (horizontal && within(content, target)) move(target, true);
            else if (vertical && within(sidebar, target)) move(target, false);
            else lastFocus = focused;
            return true;
        }
        if (!within(content, focused)) return false;
        RecyclerView outer = page instanceof RecyclerView ? (RecyclerView) page : null;
        if (outer != null && outer.getLayoutManager() instanceof LinearLayoutManager
                && ((LinearLayoutManager) outer.getLayoutManager()).getOrientation() == RecyclerView.VERTICAL) {
            View row = outer.findContainingItemView(focused);
            if (vertical) {
                if (row == null) {
                    if (direction == View.FOCUS_DOWN) seekRow(outer, 0, 1, generation, 12);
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
                    if (within(rail, target)) move(target, true);
                    else if (within(sidebar, target) && horizontal) move(target, true);
                    // The heading action is deliberately reachable from the right edge,
                    // not selected accidentally by a vertical move.
                    else if (direction == View.FOCUS_RIGHT && target == focused) {
                        lastFocus = focused;
                    }
                    else lastFocus = focused;
                    return true;
                }
                moveWithin(row, focused, direction, false);
                return true;
            }
        }
        // Keep ordinary page navigation inside the content region; preserve existing
        // RecyclerView virtual-child attachment and only permit an explicit left exit.
        View target = focused.focusSearch(direction);
        if (within(content, target)) {
            if (!horizontal || sameVisualRow(focused, target)
                    || horizontalRailOf(focused, content) != null) move(target, horizontal);
            else lastFocus = focused;
        } else if (direction == View.FOCUS_LEFT && within(sidebar, target)) move(target, true);
        else lastFocus = focused;
        return true;
    }

    private void moveWithin(View scope, View focused, int direction, boolean vertical) {
        if (vertical) {
            View target = alignedVertical(scope, focused, direction, anchor);
            if (target != null) move(target, false);
            else lastFocus = focused;
            return;
        }
        List<View> candidates = focusables(scope);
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
        else if (direction == View.FOCUS_LEFT) {
            View target = focused.focusSearch(direction);
            if (within(sidebar, target)) move(target, true);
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
        Rect from = bounds(current);
        View best = null;
        float bestY = Float.MAX_VALUE, bestX = Float.MAX_VALUE;
        for (View v : focusables(scope)) {
            if (v == current) continue;
            Rect b = bounds(v);
            int dy = b.centerY() - from.centerY();
            if (direction == View.FOCUS_UP ? dy >= 0 : dy <= 0) continue;
            if (b.bottom > from.top && b.top < from.bottom) continue;
            if (anchor < b.left || anchor > b.right) continue;
            float dx = Math.abs(b.centerX() - anchor);
            if (Math.abs(dy) < bestY || (Math.abs(dy) == bestY && dx < bestX)) {
                best = v; bestY = Math.abs(dy); bestX = dx;
            }
        }
        return best;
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
        if (!(v instanceof RecyclerView) && v.isFocusable() && v.isClickable()
                && v.getWidth() > 0 && v.getHeight() > 0) {
            output.add(v);
            return;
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
