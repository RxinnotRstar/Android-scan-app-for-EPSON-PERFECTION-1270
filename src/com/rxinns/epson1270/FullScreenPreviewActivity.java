package com.rxinns.epson1270;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Full-screen preview ALWAYS showing the complete full image (decoded from original compressed master). */
public class FullScreenPreviewActivity extends Activity {
    private PreviewView previewView;
    private FrameLayout safeContainer;
    private TextView loadingView;
    private volatile boolean destroyed;

    @Override protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(LocaleUtil.wrap(newBase));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        destroyed = false;
        Window w = getWindow();
        w.setBackgroundDrawableResource(android.R.color.black);
        w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }

        safeContainer = new FrameLayout(this);
        safeContainer.setBackgroundColor(0xFF000000);
        previewView = new PreviewView(this);
        previewView.setCanvasBackgroundColor(0xFF000000);
        safeContainer.addView(previewView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        loadingView = new TextView(this);
        loadingView.setText(getString(R.string.loading_fullscreen));
        loadingView.setTextColor(0xFFD0D8E0);
        loadingView.setTextSize(16);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setVisibility(View.VISIBLE);
        safeContainer.addView(loadingView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        setContentView(safeContainer);
        safeContainer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int l = Math.max(0, insets.getSystemWindowInsetLeft());
                int t = Math.max(0, insets.getSystemWindowInsetTop());
                int r = Math.max(0, insets.getSystemWindowInsetRight());
                int b = Math.max(0, insets.getSystemWindowInsetBottom());
                if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                    android.view.DisplayCutout dc = insets.getDisplayCutout();
                    l = Math.max(l, dc.getSafeInsetLeft());
                    t = Math.max(t, dc.getSafeInsetTop());
                    r = Math.max(r, dc.getSafeInsetRight());
                    b = Math.max(b, dc.getSafeInsetBottom());
                }
                safeContainer.setPadding(l, t, r, b);
                previewView.refit();
                return insets;
            }
        });

        applyImmersive();
        loadFullImageWithLoadingPrompt();
    }

    private void applyImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ic = getWindow().getInsetsController();
            if (ic != null) {
                ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                ic.hide(WindowInsets.Type.systemBars());
            }
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }

    private void loadFullImageWithLoadingPrompt() {
        final RamImageCache c = RamImageCache.INSTANCE;
        // Back-exit toast appears immediately on entering full screen.
        Toast.makeText(this, getString(R.string.fullscreen_back_hint), Toast.LENGTH_LONG).show();
        final java.io.File master = c.masterFile();
        if (!c.hasData() || master == null) {
            loadingView.setVisibility(View.GONE);
            previewView.showPlaceholder(getString(R.string.fullscreen_no_image));
            return;
        }
        loadingView.setVisibility(View.VISIBLE);
        previewView.setSmoothMode(true);
        new Thread(new Runnable(){ public void run(){
            Bitmap full = decodeFileOverview(master, 3600, 15000000L);
            runOnUiThread(new Runnable(){ public void run(){
                if (destroyed) { if (full != null) full.recycle(); return; }
                loadingView.setVisibility(View.GONE);
                if (full != null) { previewView.showOriginalKeepPos(full); }
                else previewView.showPlaceholder(getString(R.string.fullscreen_no_image));
            }});
        }}, "fs-full-decode").start();
    }

    private static Bitmap decodeFileOverview(java.io.File f, int maxDim, long maxPixels) {
        try {
            BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bo);
            int s = 1;
            while ((long)(bo.outWidth / s) * (bo.outHeight / s) > maxPixels || bo.outWidth / s > maxDim || bo.outHeight / s > maxDim) s *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) { return null; }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    @Override public void onBackPressed() { super.onBackPressed(); }

    @Override protected void onDestroy() {
        destroyed = true;
        previewView.releaseAllVisuals();
        super.onDestroy();
    }
}
