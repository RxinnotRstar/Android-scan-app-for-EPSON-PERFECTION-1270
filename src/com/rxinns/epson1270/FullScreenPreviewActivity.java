package com.rxinns.epson1270;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.Toast;

/** Immersive full-screen preview of cached original with display-cutout safe insets and Back-to-exit toast. */
public class FullScreenPreviewActivity extends Activity {
    private PreviewView previewView;
    private FrameLayout safeContainer;
    private Bitmap tempThumb;

    @Override protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleUtil.wrap(newBase));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        loadImageAndToast();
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
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }

    private void loadImageAndToast() {
        final RamImageCache c = RamImageCache.INSTANCE;
        if (!c.hasData()) {
            Toast.makeText(this, getString(R.string.fullscreen_no_image), Toast.LENGTH_LONG).show();
            previewView.showPlaceholder(getString(R.string.preview_placeholder));
            return;
        }
        final byte[] orig = c.originalBytes;
        final int fw = c.fullW, fh = c.fullH;
        tempThumb = BitmapFactory.decodeByteArray(c.thumbBytes, 0, c.thumbBytes.length);
        previewView.showThumbnail(tempThumb);
        try {
            previewView.enterOriginal(orig, fw, fh);
        } catch (Exception ignored) { /* keep thumbnail preview if region decoder unavailable */ }
        safeContainer.requestApplyInsets();
        previewView.post(new Runnable(){ public void run(){
            Toast.makeText(FullScreenPreviewActivity.this, getString(R.string.fullscreen_back_hint), Toast.LENGTH_LONG).show();
        }});
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    @Override public void onBackPressed() {
        super.onBackPressed(); // Back exits full-screen cleanly
    }

    @Override protected void onDestroy() {
        previewView.releaseAllVisuals();
        super.onDestroy();
    }
}
