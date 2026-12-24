package com.rxinns.epson1270;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Nearest-neighbor preview.
 * Thumbnail mode zooms in [1x..4x] fit; pushing past max triggers original-region mode.
 * Original mode decodes ONLY visible source tiles via BitmapRegionDecoder and drops back to thumbnail at min fit zoom.
 */
public class PreviewView extends View {
    public interface ZoomListener {
        void onThumbReachedMaxZoom();
        void onOriginalReachedMinZoom();
    }

    private static final float MAX_THUMB_REL = 4.0f;
    private static final float MAX_ORIG_REL = 64.0f;
    private static final long MAX_TILE_PIXELS = 3_000_000L;

    private final Paint nearestPaint = new Paint();
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint layoutPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService decodeExec = Executors.newSingleThreadExecutor();

    private volatile Bitmap bitmap; // thumbnail bitmap in thumb mode
    private BitmapRegionDecoder regionDecoder;
    private Bitmap tileBitmap;
    private Rect tileRect;
    private boolean originalMode;
    private int fullW, fullH;
    private long decodeGen;
    private boolean maxNotified;
    private boolean fitPending = true;
    private String placeholder = "预览图片";
    private int canvasColor = Color.WHITE;
    public void setCanvasBackgroundColor(int c) { canvasColor = c; postInvalidate(); }
    private float lastX, lastY;
    private ZoomListener listener;

    public PreviewView(Context ctx) { this(ctx, null); }

    public PreviewView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        nearestPaint.setFilterBitmap(false);
        nearestPaint.setDither(false);
        hintPaint.setColor(0xFFC2C9D1);
        hintPaint.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        layoutPaint.setColor(0xFFB8C0C8);
        layoutPaint.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);

        scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { return true; }
            @Override public boolean onScale(ScaleGestureDetector d) {
                applyScale(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (bitmap == null && !originalMode) return false;
                float fit = fitScale();
                float[] v = new float[9]; matrix.getValues(v);
                float cur = v[Matrix.MSCALE_X];
                float target = (cur > fit * 2.5f) ? fit : fit * 2.0f; // toggle fit / 2x for inspecting
                if (originalMode) {
                    matrix.setScale(target, target);
                    centerOn(e.getX(), e.getY(), target);
                } else {
                    matrix.setScale(target, target);
                    centerOn(e.getX(), e.getY(), target);
                }
                invalidate();
                if (originalMode) scheduleTile();
                return true;
            }
        });
    }

    public void setZoomListener(ZoomListener l) { this.listener = l; }

    public void refit() {
        if (bitmap != null || originalMode) { fitMatrix(); postInvalidate(); if (originalMode) scheduleTile(); }
    }

    private float fitScale() {
        if (getWidth() <= 0 || getHeight() <= 0) return 1f;
        if (originalMode && fullW > 0) return Math.min(getWidth() / (float) fullW, getHeight() / (float) fullH);
        if (bitmap != null && bitmap.getWidth() > 0)
            return Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
        return 1f;
    }

    private float curMatrixScale() { float[] v = new float[9]; matrix.getValues(v); return v[Matrix.MSCALE_X]; }

    private void fitMatrix() {
        float s = fitScale();
        matrix.reset();
        matrix.setScale(s, s);
        float bw = originalMode ? fullW : (bitmap != null ? bitmap.getWidth() : fullW);
        float bh = originalMode ? fullH : (bitmap != null ? bitmap.getHeight() : fullH);
        matrix.postTranslate((getWidth() - bw * s) / 2f, (getHeight() - bh * s) / 2f);
        fitPending = false;
    }

    private void centerOn(float screenX, float screenY, float newScale) {
        Matrix inv = new Matrix(); matrix.invert(inv);
        float[] p = {screenX, screenY}; inv.mapPoints(p);
        matrix.setScale(newScale, newScale);
        matrix.postTranslate(getWidth() / 2f - p[0] * newScale, getHeight() / 2f - p[1] * newScale);
    }

    private void applyScale(float factor, float px, float py) {
        if (bitmap == null && !originalMode) return;
        float fit = fitScale();
        float curRel = curMatrixScale() / fit;
        float targetRel = curRel * factor;
        boolean fireMax = false;
        if (!originalMode) {
            if (targetRel < 1.0f) targetRel = 1.0f;
            if (targetRel >= MAX_THUMB_REL) { targetRel = MAX_THUMB_REL; if (!maxNotified) fireMax = true; }
        } else {
            if (targetRel <= 1.02f) {
                targetRel = 1.0f;
                float real = (curRel > 0) ? targetRel / curRel : factor;
                matrix.postScale(real, real, px, py);
                matrix.setScale(fit, fit);
                fitMatrix();
                invalidate();
                if (listener != null) listener.onOriginalReachedMinZoom();
                return;
            }
            if (targetRel > MAX_ORIG_REL) targetRel = MAX_ORIG_REL;
        }
        float curAbs = curMatrixScale();
        matrix.postScale((fit * targetRel) / curAbs, (fit * targetRel) / curAbs, px, py);
        invalidate();
        if (originalMode) scheduleTile();
        if (fireMax && listener != null) {
            maxNotified = true;
            listener.onThumbReachedMaxZoom();
        }
        if (!originalMode && targetRel < MAX_THUMB_REL * 0.85f) maxNotified = false;
    }

    public void setLiveBitmap(Bitmap b) {
        if (b == null) return;
        boolean isNew = (bitmap != b || originalMode);
        bitmap = b;
        originalMode = false;
        if (isNew || fitPending) fitMatrix();
        postInvalidate();
    }

    public synchronized void showThumbnail(Bitmap thumb) {
        cleanupOriginal();
        bitmap = thumb;
        fitPending = true;
        maxNotified = false;
        if (thumb != null && getWidth() > 0) fitMatrix();
        postInvalidate();
    }

    public synchronized void enterOriginal(byte[] origCompressed, int fw, int fh) throws Exception {
        if (originalMode || origCompressed == null || fw < 1 || fh < 1) return;
        float oldScale = curMatrixScale();
        float relZoom = oldScale / fitScale();
        Matrix inv = new Matrix(); matrix.invert(inv);
        float[] pThumb = {getWidth() / 2f, getHeight() / 2f}; inv.mapPoints(pThumb);
        float oldThumbW = bitmap != null ? bitmap.getWidth() : fw;
        float oldThumbH = bitmap != null ? bitmap.getHeight() : fh;
        float ox = pThumb[0] * (fw / oldThumbW), oy = pThumb[1] * (fh / oldThumbH);

        cleanupOriginal();
        regionDecoder = BitmapRegionDecoder.newInstance(origCompressed, 0, origCompressed.length, false);
        fullW = fw; fullH = fh;
        originalMode = true;
        /* keep thumbnail bitmap as underlay while original tiles decode */
        float newFit = fitScale();
        float finalScale = newFit * relZoom;
        matrix.reset(); matrix.setScale(finalScale, finalScale);
        matrix.postTranslate(getWidth() / 2f - ox * finalScale, getHeight() / 2f - oy * finalScale);
        fitPending = false;
        scheduleTile();
        invalidate();
    }

    private void releaseTileAndDecoder() {
        decodeGen++;
        uiHandler.removeCallbacks(tileTask);
        if (regionDecoder != null) { try { regionDecoder.recycle(); } catch (Exception ignored) {} regionDecoder = null; }
        if (tileBitmap != null) { tileBitmap.recycle(); tileBitmap = null; }
        tileRect = null;
    }

    private void cleanupOriginal() { releaseTileAndDecoder(); originalMode = false; }

    private final Runnable tileTask = new Runnable() { public void run() { enqueueTileDecode(); } };

    public void scheduleTile() {
        uiHandler.removeCallbacks(tileTask);
        uiHandler.postDelayed(tileTask, 110);
    }

    private void enqueueTileDecode() {
        if (!originalMode || regionDecoder == null || getWidth() == 0) return;
        final long myGen = ++decodeGen;
        final BitmapRegionDecoder dec = regionDecoder;
        Matrix inv = new Matrix(); matrix.invert(inv);
        RectF rf = new RectF(0, 0, getWidth(), getHeight());
        inv.mapRect(rf);
        final int l = Math.max(0, (int) Math.floor(rf.left));
        final int t = Math.max(0, (int) Math.floor(rf.top));
        final int r = Math.min(fullW, (int) Math.ceil(rf.right));
        final int b = Math.min(fullH, (int) Math.ceil(rf.bottom));
        if (r <= l || b <= t) return;
        int sample = 1;
        while (((double)(r - l) / sample) * ((double)(b - t) / sample) > MAX_TILE_PIXELS) sample *= 2;
        final int finalSample = sample;
        final Rect rect = new Rect(l, t, r, b);
        decodeExec.execute(new Runnable() { public void run() {
            Bitmap out = null;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = finalSample;
                synchronized (dec) {
                    if (originalMode && myGen == decodeGen) out = dec.decodeRegion(rect, o);
                }
            } catch (Throwable err) {
                android.util.Log.e("EPS1270_FS", "decodeRegion failed rect=" + rect + " sample=" + finalSample + " err=" + err);
            }
            if (out == null) { android.util.Log.e("EPS1270_FS", "decodeRegion returned null rect=" + rect + " sample=" + finalSample); return; }
            final Bitmap fb = out;
            uiHandler.post(new Runnable() { public void run() {
                if (!originalMode || myGen != decodeGen) { fb.recycle(); return; }
                Bitmap old = tileBitmap;
                tileBitmap = fb;
                tileRect = rect;
                if (old != null) old.recycle();
                invalidate();
            }});
        }});
    }

    public void releaseAllVisuals() {
        cleanupOriginal();
        if (bitmap != null) { bitmap.recycle(); bitmap = null; }
    }

    public void showPlaceholder(String text) {
        synchronized (this) { cleanupOriginal(); if (bitmap != null) { bitmap.recycle(); bitmap = null; } }
        placeholder = (text == null || text.length() == 0) ? "预览图片" : text;
        fitPending = true;
        postInvalidate();
    }

    public boolean hasImage() { return originalMode || bitmap != null; }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (fitPending && (bitmap != null || originalMode)) fitMatrix();
        if (originalMode) scheduleTile();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(canvasColor);
        if (originalMode) {
            if (bitmap != null) {
                android.graphics.RectF fullDst = new android.graphics.RectF();
                matrix.mapRect(fullDst, new android.graphics.RectF(0, 0, fullW, fullH));
                canvas.drawBitmap(bitmap, null, fullDst, nearestPaint);
            }
            if (tileBitmap != null && tileRect != null) {
                android.graphics.RectF dst = new android.graphics.RectF();
                matrix.mapRect(dst, new android.graphics.RectF(tileRect));
                canvas.drawBitmap(tileBitmap, tileRect, dst, nearestPaint);
            }
            return;
        } else if (bitmap != null) {
            canvas.drawBitmap(bitmap, matrix, nearestPaint);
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
        if (!hasImage()) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX(); lastY = e.getY();
                if (!originalMode) maxNotified = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && e.getPointerCount() == 1) {
                    float dx = e.getX() - lastX, dy = e.getY() - lastY;
                    if (Math.abs(dx) > 0.5f || Math.abs(dy) > 0.5f) {
                        matrix.postTranslate(dx, dy);
                        invalidate();
                        if (originalMode) scheduleTile();
                    }
                }
                lastX = e.getX(); lastY = e.getY();
                break;
        }
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL && hasImage()) {
            float axis = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (axis != 0f) { applyScale((float) Math.pow(1.2, axis), e.getX(), e.getY()); return true; }
        }
        return super.onGenericMotionEvent(e);
    }
}
