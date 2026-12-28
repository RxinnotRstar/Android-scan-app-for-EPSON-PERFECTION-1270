package com.rxinns.epson1270;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Nearest-neighbor preview using explicit pure scale+translate parameters (no pre/post matrix ambiguity).
 * Bitmap swaps preserve normalized view-center (u,v) and relative zoom so position never jumps.
 */
public class PreviewView extends View {
    public interface ZoomListener {
        void onThumbReachedMaxZoom();
        void onOriginalReachedMinZoom();
    }

    private static final float MAX_THUMB_REL = 4.0f;
    private static final float MAX_ORIG_REL = 64.0f;

    private final Paint nearestPaint = new Paint();
    private final Paint smoothPaint = new Paint();
    private volatile boolean smoothMode = false;
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint layoutPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    private volatile Bitmap bitmap;
    private boolean originalMode;
    private float scale = 1f, offX, offY;
    private boolean hasTransform;
    private String placeholder = "预览图片";
    private int canvasColor = Color.WHITE;
    private ZoomListener listener;
    private float lastX, lastY;
    private boolean suppressNextPan;

    public PreviewView(Context ctx) { this(ctx, null); }

    public PreviewView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        nearestPaint.setFilterBitmap(false); // strict nearest neighbor
        nearestPaint.setDither(false);
        smoothPaint.setFilterBitmap(true);
        smoothPaint.setDither(true);
        smoothPaint.setAntiAlias(true);
        hintPaint.setColor(0xFFC2C9D1);
        hintPaint.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        layoutPaint.setColor(0xFFB8C0C8);
        layoutPaint.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);

        scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { suppressNextPan = true; return true; }
            @Override public boolean onScale(ScaleGestureDetector d) {
                applyScale(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                suppressNextPan = true;
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector d) { suppressNextPan = true; }
        });
        gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (bitmap == null) return false;
                float fit = fitScale();
                float target = (scale > fit * 1.8f) ? fit : fit * 2.5f;
                float[] p = imagePointAt(e.getX(), e.getY());
                scale = target;
                offX = getWidth() / 2f - p[0] * scale;
                offY = getHeight() / 2f - p[1] * scale;
                syncMatrix(); invalidate();
                return true;
            }
        });
    }

    public void setZoomListener(ZoomListener l) { listener = l; }
    public void setCanvasBackgroundColor(int c) { canvasColor = c; postInvalidate(); }

    private float fitScale() {
        if (bitmap == null || bitmap.getWidth() == 0 || getWidth() <= 0 || getHeight() <= 0) return 1f;
        return Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
    }

    private void syncMatrix() {
        float[] v = {scale, 0f, offX, 0f, scale, offY, 0f, 0f, 1f};
        matrix.setValues(v);
    }

    private void fitNow() {
        scale = fitScale();
        offX = (getWidth() - (bitmap != null ? bitmap.getWidth() : 0) * scale) / 2f;
        offY = (getHeight() - (bitmap != null ? bitmap.getHeight() : 0) * scale) / 2f;
        hasTransform = true;
        syncMatrix();
    }

    private float[] imagePointAt(float sx, float sy) {
        return new float[]{(sx - offX) / scale, (sy - offY) / scale};
    }

    /** Swap bitmap and keep the exact normalized image point currently at view center + relative zoom. */
    private void swapPreservingPosition(Bitmap next, boolean nextOriginalMode) {
        if (next == null) return;
        Bitmap old = bitmap;
        if (old == null || !hasTransform) {
            bitmap = next; originalMode = nextOriginalMode; fitNow(); postInvalidate(); return;
        }
        float oldW = old.getWidth(), oldH = old.getHeight();
        float oldFit = fitScale();
        float rel = oldFit > 0 ? scale / oldFit : 1f;
        float[] c = imagePointAt(getWidth() / 2f, getHeight() / 2f);
        float u = oldW > 0 ? c[0] / oldW : 0.5f;
        float v = oldH > 0 ? c[1] / oldH : 0.5f;

        bitmap = next; originalMode = nextOriginalMode;
        float newFit = fitScale();
        float newScale = (nextOriginalMode && listener == null) ? Math.min(newFit * rel, newFit * 16f) : newFit * rel;
        scale = newScale;
        offX = getWidth() / 2f - u * next.getWidth() * scale;
        offY = getHeight() / 2f - v * next.getHeight() * scale;
        hasTransform = true;
        syncMatrix();
        postInvalidate();
        if (old != next) old.recycle();
    }

    private void applyScale(float factor, float px, float py) {
        if (bitmap == null) return;
        float fit = fitScale();
        float curRel = scale / fit;
        float targetRel = curRel * factor;
        boolean fireMax = false;

        if (!originalMode) {
            float maxAllowed = (listener == null) ? 16f : MAX_THUMB_REL;
            if (targetRel < 1.0f) targetRel = 1.0f;
            if (targetRel >= maxAllowed) { targetRel = maxAllowed; if (listener != null && !maxFired) fireMax = true; }
        } else {
            if (targetRel <= 1.01f) {
                // Clamp exactly at minimum fit and notify swap back; keep position.
                float newScale = fit;
                float ratio = (scale > 0) ? newScale / scale : 1f;
                offX = px - (px - offX) * ratio; offY = py - (py - offY) * ratio;
                scale = newScale; syncMatrix(); invalidate();
                if (listener != null) listener.onOriginalReachedMinZoom();
                return;
            }
            if (targetRel > MAX_ORIG_REL) targetRel = MAX_ORIG_REL;
        }
        float newScale = fit * targetRel;
        float ratio = (scale > 0) ? newScale / scale : factor;
        // Exact pivot around (px,py): pure scale+translate formula, no drift.
        offX = px - (px - offX) * ratio;
        offY = py - (py - offY) * ratio;
        scale = newScale;
        syncMatrix();
        invalidate();
        if (fireMax) { maxFired = true; listener.onThumbReachedMaxZoom(); }
        if (!originalMode && targetRel < (listener != null ? MAX_THUMB_REL : 16f) * 0.8f) maxFired = false;
    }

    private boolean maxFired;

    private void panBy(float dx, float dy) {
        offX += dx; offY += dy;
        syncMatrix(); invalidate();
    }

    public void refit() { fitNow(); postInvalidate(); }

    public void setLiveBitmap(Bitmap b) {
        if (b == null) return;
        boolean first = !hasTransform || bitmap != b || originalMode;
        bitmap = b; originalMode = false;
        if (first) fitNow();
        postInvalidate();
    }

    public void showThumbnail(Bitmap b) {
        if (b == null) return;
        Bitmap old = bitmap;
        bitmap = b; originalMode = false; maxFired = false;
        fitNow(); postInvalidate();
        if (old != null && old != b) old.recycle();
    }

    public void setSmoothMode(boolean v) { smoothMode = v; }

    public void showThumbnailKeepPos(Bitmap b) { swapPreservingPosition(b, false); }

    public void showOriginalKeepPos(Bitmap b) { swapPreservingPosition(b, true); }

    public void showPlaceholder(String text) {
        Bitmap old = bitmap;
        bitmap = null; originalMode = false; hasTransform = false; maxFired = false;
        placeholder = (text == null || text.length() == 0) ? "预览图片" : text;
        postInvalidate();
        if (old != null) old.recycle();
    }

    public void releaseAllVisuals() { showPlaceholder(placeholder); }
    public boolean hasImage() { return bitmap != null; }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (bitmap != null && (!hasTransform || w != oldw || h != oldh)) fitNow();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(canvasColor);
        if (bitmap != null) {
            canvas.drawBitmap(bitmap, matrix, smoothMode ? smoothPaint : nearestPaint);
            return;
        }
        String s = placeholder;
        if (s.length() <= 16) {
            canvas.drawText(s, getWidth() / 2f, getHeight() / 2f, hintPaint);
        } else {
            StaticLayout sl = new StaticLayout(s, layoutPaint, Math.max(1, getWidth() - dp(32)),
                    Layout.Alignment.ALIGN_CENTER, 1.2f, 0f, false);
            canvas.save();
            canvas.translate(dp(16), Math.max(dp(12), (getHeight() - sl.getHeight()) / 2f));
            sl.draw(canvas);
            canvas.restore();
        }
    }

    private int dp(int v) { return (int)(v * getResources().getDisplayMetrics().density + 0.5f); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        gestureDetector.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX(); lastY = e.getY(); suppressNextPan = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                // Second finger touches: never apply single-finger pan from stale baseline.
                lastX = e.getX(e.getActionIndex()); lastY = e.getY(e.getActionIndex());
                suppressNextPan = true;
                break;
            case MotionEvent.ACTION_POINTER_UP:
                // One finger lifts: baseline moves to a REMAINING finger, and skip one pan delta so no teleport.
                int liftIdx = e.getActionIndex();
                int remainIdx = (liftIdx == 0) ? 1 : 0;
                if (remainIdx < e.getPointerCount()) {
                    lastX = e.getX(remainIdx); lastY = e.getY(remainIdx);
                }
                suppressNextPan = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() == 1) {
                    float x = e.getX(0), y = e.getY(0);
                    if (suppressNextPan || scaleDetector.isInProgress()) {
                        lastX = x; lastY = y; suppressNextPan = false;
                    } else if (bitmap != null) {
                        float dx = x - lastX, dy = y - lastY;
                        lastX = x; lastY = y;
                        if (Math.abs(dx) > 0.2f || Math.abs(dy) > 0.2f) panBy(dx, dy);
                    }
                } else {
                    suppressNextPan = true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                suppressNextPan = false;
                break;
        }
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL && bitmap != null) {
            float axis = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (axis != 0f) { applyScale((float) Math.pow(1.2, axis), e.getX(), e.getY()); return true; }
        }
        return super.onGenericMotionEvent(e);
    }
}
