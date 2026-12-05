package com.auras.orbit.ui;

import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/** Shares one focus-change observer across the attached TV Home rail cards. */
final class HomeRailFocusIndicatorDispatcher {
    private final Map<View, WeakReference<View>> registrations = new WeakHashMap<>();
    private View root;
    private ViewTreeObserver observer;
    private ViewTreeObserver.OnGlobalFocusChangeListener listener;
    private boolean active;
    int globalObserverRegistrationCount;

    void start(View decor) {
        if (decor == null) return;
        if (root == decor && observer != null && observer.isAlive()
                && globalObserverRegistrationCount == 1) {
            onGlobalFocusChanged(null, decor.findFocus());
            return;
        }
        stop();
        root = decor;
        ViewTreeObserver nextObserver = decor.getViewTreeObserver();
        if (!nextObserver.isAlive()) return;
        ViewTreeObserver.OnGlobalFocusChangeListener nextListener = this::onGlobalFocusChanged;
        nextObserver.addOnGlobalFocusChangeListener(nextListener);
        observer = nextObserver;
        listener = nextListener;
        active = true;
        globalObserverRegistrationCount = 1;
        onGlobalFocusChanged(null, decor.findFocus());
    }

    void stop() {
        ViewTreeObserver currentObserver = observer;
        ViewTreeObserver.OnGlobalFocusChangeListener currentListener = listener;
        observer = null;
        listener = null;
        active = false;
        globalObserverRegistrationCount = 0;
        if (currentObserver != null && currentObserver.isAlive() && currentListener != null) {
            currentObserver.removeOnGlobalFocusChangeListener(currentListener);
        }
        for (WeakReference<View> indicatorReference : registrations.values()) {
            View indicator = indicatorReference.get();
            if (indicator != null) setIndicatorVisibility(indicator, false);
        }
    }

    void clear() {
        stop();
        registrations.clear();
        root = null;
    }

    void register(View card, View indicator) {
        if (card == null || indicator == null) return;
        registrations.put(card, new WeakReference<>(indicator));
        setIndicatorVisibility(indicator, false);
        View focused = !active || root == null ? null : root.findFocus();
        if (resolveCard(focused) == card) setIndicator(card, true);
    }

    void unregister(View card) {
        WeakReference<View> indicatorReference = registrations.remove(card);
        View indicator = indicatorReference == null ? null : indicatorReference.get();
        if (indicator != null) setIndicatorVisibility(indicator, false);
    }

    private void onGlobalFocusChanged(View oldFocus, View newFocus) {
        View oldCard = resolveCard(oldFocus);
        View newCard = resolveCard(newFocus);
        if (oldCard == newCard) return;
        setIndicator(oldCard, false);
        setIndicator(newCard, true);
    }

    private View resolveCard(View focusedView) {
        for (View current = focusedView; current != null; ) {
            if (registrations.containsKey(current)) return current;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private void setIndicator(View card, boolean visible) {
        WeakReference<View> indicatorReference = registrations.get(card);
        View indicator = indicatorReference == null ? null : indicatorReference.get();
        if (indicator == null) return;
        setIndicatorVisibility(indicator, visible);
    }

    private void setIndicatorVisibility(View indicator, boolean visible) {
        indicator.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }
}
