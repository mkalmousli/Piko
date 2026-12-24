package com.piko.launcher.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Scroller;

/**
 * Minimal, dependency-free page swiper (the platform has no ViewPager —
 * that lives in AndroidX). Children are laid out edge to edge; horizontal
 * drags page between them while vertical drags and taps fall through to
 * child views untouched.
 */
public final class HorizontalPager extends ViewGroup {

    public interface OnPageChangeListener {
        void onPageSelected(int index);
    }

    private final Scroller scroller;
    private final int touchSlop;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;

    private VelocityTracker velocityTracker;
    private int currentItem = 0;
    private float downX, downY, lastX;
    /** Sub-pixel part of the drag that scrollBy (whole pixels) has not applied yet. */
    private float scrollRemainder;
    private int activePointerId;
    private boolean dragging = false;
    /** The current drag grabbed a page that was still sliding. */
    private boolean caught;
    private int laidOutWidth;
    private OnPageChangeListener listener;
    private boolean tilt3d = true;

    public HorizontalPager(Context context) {
        super(context);
        scroller = new Scroller(context, new DecelerateInterpolator(1.6f));
        touchSlop = com.piko.launcher.util.Compat.touchSlop(context);
        minFlingVelocity = com.piko.launcher.util.Compat.minFling(context);
        maxFlingVelocity = com.piko.launcher.util.Compat.maxFling(context);
    }

    public void setOnPageChangeListener(OnPageChangeListener l) {
        this.listener = l;
    }

    public int getCurrentItem() {
        return currentItem;
    }

    public void setCurrentItem(int index, boolean smooth) {
        index = Math.max(0, Math.min(index, getChildCount() - 1));
        int targetX = index * getWidth();
        if (getWidth() == 0) {
            currentItem = index;
            return;
        }
        if (!scroller.isFinished()) scroller.abortAnimation();
        if (smooth && targetX != getScrollX()) {
            scroller.startScroll(getScrollX(), 0, targetX - getScrollX(), 0, 320);
            com.piko.launcher.util.Compat.postInvalidate(this);
        } else {
            scrollTo(targetX, 0);
        }
        if (currentItem != index) {
            currentItem = index;
            if (listener != null) listener.onPageSelected(currentItem);
        }
    }

    /** Pages swing like a door hinged on the page edge as they slide, giving the swipe real depth. */
    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        applySwing(l);
    }

    private void applySwing(int l) {
        int width = getWidth();
        if (width == 0) return;
        float density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            float offset = (i * width - l) / (float) width;
            if (!tilt3d || Math.abs(offset) >= 1f || offset == 0f) {
                setLayer(child, false);
                com.piko.launcher.util.Compat.setRotationY(child, 0f);
                com.piko.launcher.util.Compat.setAlpha(child, 1f);
                com.piko.launcher.util.Compat.setTranslationX(child, 0f);
                continue;
            }
            setLayer(child, true);
            com.piko.launcher.util.Compat.setCameraDistance(child, 10000 * density);
            com.piko.launcher.util.Compat.setPivot(child, offset > 0 ? 0f : width, getHeight() / 2f);
            com.piko.launcher.util.Compat.setRotationY(child, -offset * 28f);
            com.piko.launcher.util.Compat.setAlpha(child, 1f - Math.abs(offset) * 0.35f);
        }
    }

    /** While a page swings it is one GPU texture, so its icons and labels are not redrawn for every frame. */
    private void setLayer(View child, boolean on) {
        if (android.os.Build.VERSION.SDK_INT < 11) return;
        int type = on && isHardwareAccelerated() ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        if (child.getLayerType() != type) child.setLayerType(type, null);
    }

    /** Pages outside the viewport are not drawn at all. */
    @Override
    protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        int sx = getScrollX();
        if (child.getRight() <= sx || child.getLeft() >= sx + getWidth()) return false;
        return super.drawChild(canvas, child, drawingTime);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        setMeasuredDimension(width, height);
        int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            getChildAt(i).measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l;
        int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = getChildAt(i);
            int left = i * width;
            child.layout(left, 0, left + width, b - t);
        }
        currentItem = Math.max(0, Math.min(currentItem, childCount - 1));
        // A widget updating mid-swipe also lands here; only snap when nothing is moving or the width changed.
        if (width != laidOutWidth || (scroller.isFinished() && !dragging)) {
            laidOutWidth = width;
            if (!scroller.isFinished()) scroller.abortAnimation();
            scrollTo(currentItem * width, 0);
            applySwing(getScrollX());
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        recycleTracker();
        dragging = false;
        if (!scroller.isFinished()) {
            scroller.abortAnimation();
            scrollTo(currentItem * getWidth(), 0);
        }
    }

    private boolean swipeEnabled = true;

    public void setSwipeEnabled(boolean enabled) {
        swipeEnabled = enabled;
    }

    private static int pointerId(MotionEvent ev, int index) {
        return android.os.Build.VERSION.SDK_INT >= 5 ? ev.getPointerId(index) : 0;
    }

    private int activeIndex(MotionEvent ev) {
        return android.os.Build.VERSION.SDK_INT >= 5 ? Math.max(0, ev.findPointerIndex(activePointerId)) : 0;
    }

    private float activeX(MotionEvent ev) {
        return android.os.Build.VERSION.SDK_INT >= 5 ? ev.getX(activeIndex(ev)) : ev.getX();
    }

    private float activeY(MotionEvent ev) {
        return android.os.Build.VERSION.SDK_INT >= 5 ? ev.getY(activeIndex(ev)) : ev.getY();
    }

    /** The finger being followed was lifted while another stays down: follow the other one without a jump. */
    private void onPointerUp(MotionEvent ev) {
        if (android.os.Build.VERSION.SDK_INT < 5) return;
        int index = (ev.getAction() >> 8) & 0xff;
        if (ev.getPointerId(index) != activePointerId) return;
        int other = index == 0 ? 1 : 0;
        if (other >= ev.getPointerCount()) return;
        activePointerId = ev.getPointerId(other);
        downX = lastX = ev.getX(other);
        downY = ev.getY(other);
        scrollRemainder = 0f;
        if (velocityTracker != null) velocityTracker.clear();
    }

    private void track(MotionEvent ev) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(ev);
    }

    private void recycleTracker() {
        if (velocityTracker == null) return;
        velocityTracker.recycle();
        velocityTracker = null;
    }

    private void startGesture(MotionEvent ev) {
        recycleTracker();
        track(ev);
        activePointerId = pointerId(ev, 0);
        downX = lastX = ev.getX();
        downY = ev.getY();
        scrollRemainder = 0f;
        dragging = false;
        caught = false;
        if (scroller.isFinished()) return;
        // Touching a sliding page grabs it; in the last few pixels it just lands, so a quick tap still works.
        int target = scroller.getFinalX();
        boolean landing = Math.abs(target - getScrollX()) <= touchSlop;
        scroller.abortAnimation();
        if (landing) scrollTo(target, 0);
        else dragging = caught = true;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (!swipeEnabled) return false;
        int action = com.piko.launcher.util.Compat.actionMasked(ev);
        if (action == MotionEvent.ACTION_DOWN) {
            startGesture(ev);
            return dragging;
        }
        track(ev);
        switch (action) {
            case MotionEvent.ACTION_MOVE:
                float x = activeX(ev);
                float dx = x - downX;
                float dy = activeY(ev) - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
                    lastX = x;
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_POINTER_UP:
                onPointerUp(ev);
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                recycleTracker();
                return false;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = com.piko.launcher.util.Compat.actionMasked(ev);
        if (action == MotionEvent.ACTION_DOWN) {
            // onInterceptTouchEvent has already set the gesture up, unless swiping is disabled.
            if (!swipeEnabled) startGesture(ev);
            return true;
        }
        track(ev);
        switch (action) {
            case MotionEvent.ACTION_MOVE:
                float x = activeX(ev);
                if (!dragging && Math.abs(x - downX) > touchSlop) {
                    dragging = true;
                    lastX = x;
                }
                if (dragging) {
                    float delta = lastX - x;
                    lastX = x;
                    int max = (getChildCount() - 1) * getWidth();
                    int sx = getScrollX();
                    if (sx < 0 || sx > max) delta *= 0.35f;  // rubber-band past the first/last page
                    delta += scrollRemainder;
                    int whole = (int) delta;
                    scrollRemainder = delta - whole;
                    if (whole != 0) scrollBy(whole, 0);
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                onPointerUp(ev);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) settle(action == MotionEvent.ACTION_UP ? releaseVelocity() : 0f);
                dragging = false;
                recycleTracker();
                return true;
            default:
                return true;
        }
    }

    private float releaseVelocity() {
        if (android.os.Build.VERSION.SDK_INT >= 4) velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
        else velocityTracker.computeCurrentVelocity(1000);
        return android.os.Build.VERSION.SDK_INT >= 8
                ? velocityTracker.getXVelocity(activePointerId) : velocityTracker.getXVelocity();
    }

    private void settle(float velocityX) {
        int width = getWidth();
        if (width == 0) return;
        int page;
        // A fling back towards the page the drag started from returns to it instead of skipping past it.
        int past = getScrollX() - currentItem * width;
        if (velocityX < -minFlingVelocity) {
            page = caught || past >= 0 ? currentItem + 1 : currentItem;
        } else if (velocityX > minFlingVelocity) {
            page = caught || past <= 0 ? currentItem - 1 : currentItem;
        } else {
            page = Math.round(getScrollX() / (float) width);
        }
        setCurrentItem(page, true);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), scroller.getCurrY());
            com.piko.launcher.util.Compat.postInvalidate(this);
        }
    }
}
