package com.hanagan.sheli;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

/**
 * Two quick taps on the right part of a phone's screen go 10 seconds on, and on the left part 10 seconds back. Every further tap
 * right after them goes 10 more. One tap shows and hides the controls, as it always did.
 */
final class SideTaps extends GestureDetector.SimpleOnGestureListener implements View.OnTouchListener {
    interface Skipper {
        /** Whether there is somewhere to go to now: not in a live channel, and not before the film has opened. */
        boolean ready();

        /** side: 1 on, -1 back; seconds: how many since the first of these taps. */
        void skip(int side, int seconds);
    }

    static final int STEP = 10;
    private static final long MORE_MS = 750; // a tap this soon after a jump is one more jump
    private final View screen;
    private final Skipper skipper;
    private final GestureDetector taps;
    private int side, total;
    private long last = -10_000;

    SideTaps(Context context, View screen, Skipper skipper) {
        this.screen = screen;
        this.skipper = skipper;
        taps = new GestureDetector(context, this);
        taps.setIsLongpressEnabled(false);
    }

    private int sideOf(MotionEvent e) {
        float at = e.getX() / Math.max(1, screen.getWidth());
        return !skipper.ready() ? 0 : at < 0.4f ? -1 : at > 0.6f ? 1 : 0;
    }

    private boolean going(int now) {
        return now != 0 && now == side && SystemClock.uptimeMillis() - last < MORE_MS;
    }

    private void jump(int now) {
        total = going(now) ? total + STEP : STEP;
        side = now;
        last = SystemClock.uptimeMillis();
        skipper.skip(now, total);
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is called for a single tap
    @Override
    public boolean onTouch(View v, MotionEvent e) {
        taps.onTouchEvent(e);
        return true;
    }

    @Override
    public boolean onDown(MotionEvent e) {
        return true;
    }

    @Override
    public boolean onSingleTapUp(MotionEvent e) {
        int now = sideOf(e);
        if (going(now)) jump(now);
        else if (now == 0) screen.performClick(); // the middle answers at once
        return true;
    }

    @Override
    public boolean onDoubleTap(MotionEvent e) {
        int now = sideOf(e);
        if (now == 0) screen.performClick();
        else jump(now);
        return true;
    }

    @Override
    public boolean onSingleTapConfirmed(MotionEvent e) {
        int now = sideOf(e);
        if (now != 0 && !going(now)) screen.performClick();
        return true;
    }
}
