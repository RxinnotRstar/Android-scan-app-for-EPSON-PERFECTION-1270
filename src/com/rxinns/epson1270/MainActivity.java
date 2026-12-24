package com.rxinns.epson1270;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.MenuItem;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERM = "com.rxinns.epson1270.USB_PERMISSION";
    private static final String REL_DIR = Environment.DIRECTORY_PICTURES + "/EPSON PERFECTION 1270";
    private static final String[] QUALITIES = {"100", "100", "95", "80", "50", "20"};

    private static final int ST_BLUE = 0, ST_BUSY = 1, ST_OK = 2, ST_ERR = 3;

    private TextView statusChip, resultInfo, logText, btnOverflow;
    private EditText etX, etY;
    private Spinner spRes, spMode, spFmt;
    private ProgressBar progress;
    private PreviewView previewView;
    private Button btnDetect, btnReconnect, btnScan, btnCancel, btnOpen, btnDelete;
    private ImageButton btnFullscreen;

    private UsbManager um;
    private UsbDeviceConnection connection;
    private volatile Process currentProc;
    private volatile boolean scanning;
    private volatile boolean cancelled;
    private boolean switchingMode;
    private String stateLine;
    private String deviceLine = "";
    private boolean usbPresent;
    private final StringBuilder logs = new StringBuilder();
    private ProotEnv prootEnv;
    private File debugLogFile;
    private boolean receiverRegistered;
    private volatile boolean loggedHalf;

    @Override protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleUtil.wrap(newBase));
    }

    private final BroadcastReceiver permReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERM.equals(intent.getAction())) return;
            UsbDevice d = intent.getParcelableExtra("device");
            if (intent.getBooleanExtra("permission", false) && d != null) openDevice(d);
            else {
                setStatus(ST_ERR, getString(R.string.st_perm_denied));
                previewView.showPlaceholder(getString(R.string.ph_perm_denied));
                refreshButtons();
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        um = (UsbManager) getSystemService(Context.USB_SERVICE);
        prootEnv = new ProotEnv(this);
        debugLogFile = new File(getFilesDir(), "app_debug.log");
        stateLine = getString(R.string.st_default);

        statusChip = findViewById(R.id.statusChip);
        resultInfo = findViewById(R.id.resultInfo);
        logText = findViewById(R.id.logText);
        etX = findViewById(R.id.etX);
        etY = findViewById(R.id.etY);
        spRes = findViewById(R.id.spRes);
        spMode = findViewById(R.id.spMode);
        spFmt = findViewById(R.id.spFmt);
        progress = findViewById(R.id.progress);
        previewView = findViewById(R.id.previewImage);
        btnOverflow = findViewById(R.id.btnOverflow);
        btnDetect = findViewById(R.id.btnDetect);
        btnReconnect = findViewById(R.id.btnReconnect);
        btnScan = findViewById(R.id.btnScan);
        btnCancel = findViewById(R.id.btnCancel);
        btnOpen = findViewById(R.id.btnOpen);
        btnDelete = findViewById(R.id.btnDelete);
        btnFullscreen = findViewById(R.id.btnFullscreen);
        btnFullscreen.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){
            if (!RamImageCache.INSTANCE.hasData()) { toast(getString(R.string.fullscreen_no_image)); return; }
            startActivity(new Intent(MainActivity.this, FullScreenPreviewActivity.class));
        }});

        spRes.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"75", "150", "300", "600", "1200"}));
        spRes.setSelection(4);
        spMode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Color", "Gray"}));
        spFmt.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                getResources().getStringArray(R.array.format_entries)));
        spFmt.setSelection(3); // 80% JPG default for default 1200 DPI

        btnDetect.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ detectDevices(); }});
        btnReconnect.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ reconnectUsb(); }});
        btnScan.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ startScan(); }});
        btnCancel.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ cancelScan(); }});
        btnOpen.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ openOriginal(); }});
        btnDelete.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ deleteCurrentResult(); }});

        btnOverflow.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ showTopMenu(v); }});
        previewView.setLongClickable(true);
        previewView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { showPreviewMenu(v); return true; }
        });
        previewView.setZoomListener(new PreviewView.ZoomListener() {
            @Override public void onThumbReachedMaxZoom() { switchToOriginal(); }
            @Override public void onOriginalReachedMinZoom() { switchToThumbnail(); }
        });

        IntentFilter f = new IntentFilter(ACTION_USB_PERM);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(permReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(permReceiver, f);
        receiverRegistered = true;

        renderStatusNow(ST_BLUE);
        refreshButtons();
        restoreRamPreviewIfPresent();

        log("免 Root USB 桥接已就绪");
        new Thread(new Runnable(){ public void run(){
            try { prootEnv.prepare(new ProotEnv.Progress(){ public void log(String m){ MainActivity.this.log(m); }});
                  log("rootfs ready"); }
            catch (Exception e) { log("rootfs error: " + e.getMessage()); setStatus(ST_ERR, getString(R.string.st_env_fail)); }
        }}, "rootfs-prepare").start();
        detectDevices();
    }

    private void restoreRamPreviewIfPresent() {
        if (!RamImageCache.INSTANCE.hasData()) return;
        new Thread(new Runnable(){ public void run(){
            final Bitmap bm = BitmapFactory.decodeByteArray(RamImageCache.INSTANCE.thumbBytes, 0, RamImageCache.INSTANCE.thumbBytes.length);
            runOnUiThread(new Runnable(){ public void run(){
                if (bm != null) previewView.showThumbnail(bm);
                setPixelInfo(false);
                refreshButtons();
            }});
        }}, "restore-thumb").start();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!scanning && RamImageCache.INSTANCE.hasData()) {
            new Thread(new Runnable(){ public void run(){
                String pu = RamImageCache.INSTANCE.primaryUri;
                boolean gone = (pu == null) || !uriReadable(Uri.parse(pu));
                RamImageCache.INSTANCE.deletedUiState = gone;
                refreshButtons();
            }}, "check-external-delete").start();
        } else {
            refreshButtons();
        }
    }

    @Override protected void onDestroy() {
        if (receiverRegistered) { try { unregisterReceiver(permReceiver); } catch (Exception ignored) {} receiverRegistered = false; }
        closeUsbConnection();
        if (scanning) cancelScan();
        super.onDestroy();
    }

    private void refreshButtons() {
        runOnUiThread(new Runnable(){ public void run(){
            boolean idle = !scanning;
            boolean hasData = RamImageCache.INSTANCE.hasData();
            btnScan.setEnabled(idle && connection != null);
            btnDetect.setEnabled(idle);
            btnReconnect.setEnabled(idle && (usbPresent || connection != null));
            btnCancel.setEnabled(scanning);
            btnOpen.setEnabled(!scanning && hasData && !RamImageCache.INSTANCE.deletedUiState);
            btnOpen.setText(RamImageCache.INSTANCE.deletedUiState ? getString(R.string.original_deleted_btn) : getString(R.string.btn_open_external));
            btnDelete.setEnabled(!scanning && hasData);
            if (btnFullscreen != null) btnFullscreen.setEnabled(hasData);
            spRes.setEnabled(idle);
            spMode.setEnabled(idle);
            spFmt.setEnabled(idle);
            etX.setEnabled(idle);
            etY.setEnabled(idle);
            progress.setVisibility(scanning ? View.VISIBLE : View.GONE);
        }});
    }

    private void renderStatusNow(int kind) {
        String bg = "#E3EEFB", fg = "#0D47A1";
        if (kind == ST_BUSY) { bg = "#FFF1D6"; fg = "#8A5300"; }
        else if (kind == ST_OK) { bg = "#E3F5E8"; fg = "#1B5E20"; }
        else if (kind == ST_ERR) { bg = "#FCE8E6"; fg = "#B71C1C"; }
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bg));
        gd.setCornerRadius(8 * getResources().getDisplayMetrics().density);
        statusChip.setBackground(gd);
        statusChip.setTextColor(Color.parseColor(fg));
        statusChip.setText(stateLine + (deviceLine.length() > 0 ? "\n" + deviceLine : ""));
    }

    private void setStatus(final int kind, final String s) {
        stateLine = s;
        runOnUiThread(new Runnable(){ public void run(){ renderStatusNow(kind); }});
    }
    private void setDeviceLine(final String s) {
        deviceLine = s;
        runOnUiThread(new Runnable(){ public void run(){ statusChip.setText(stateLine + (s.length() > 0 ? "\n" + s : "")); }});
    }

    private void log(String s) {
        synchronized (logs) {
            logs.append(s).append('\n');
            if (logs.length() > 26000) logs.delete(0, logs.length() - 18000);
            if (debugLogFile != null) {
                try {
                    FileOutputStream fo = new FileOutputStream(debugLogFile, true);
                    fo.write((s + "\n").getBytes("UTF-8")); fo.close();
                } catch (Exception ignored) {}
            }
            final String copy = tailLines(logs.toString(), 6);
            runOnUiThread(new Runnable(){ public void run(){ logText.setText(copy); }});
        }
    }

    // ---------- Top menu & language ----------

    private void showTopMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        String cur = getResources().getConfiguration().getLocales().get(0).getLanguage();
        String itemText = "zh".equals(cur) ? (getString(R.string.language_word) + " / Language") : "Language";
        pm.getMenu().add(0, 100, 0, itemText);
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(MenuItem item) {
                String curLang = getResources().getConfiguration().getLocales().get(0).getLanguage();
                SharedPreferences sp = getSharedPreferences("ui_prefs", Context.MODE_PRIVATE);
                sp.edit().putString("ui_lang", "zh".equals(curLang) ? "en" : "zh").apply();
                recreate();
                return true;
            }
        });
        pm.show();
    }

    // ---------- USB & status ----------

    private UsbDevice findScanner() {
        HashMap<String, UsbDevice> map = um.getDeviceList();
        UsbDevice fallback = null;
        for (UsbDevice d : map.values()) {
            if (d.getVendorId() == 0x04b8 && d.getProductId() == 0x0120) return d;
            if (d.getVendorId() == 0x04b8 && fallback == null) fallback = d;
        }
        return fallback;
    }

    private void detectDevices() {
        if (scanning) return;
        UsbDevice d = findScanner();
        usbPresent = (d != null);
        if (d == null) {
            if (connection != null) closeUsbConnection();
            setStatus(ST_ERR, getString(R.string.st_no_device));
            setDeviceLine("04b8:0120");
            if (!previewView.hasImage()) previewView.showPlaceholder(getString(R.string.ph_no_device));
            refreshButtons();
            return;
        }
        if (!um.hasPermission(d)) {
            setStatus(ST_BLUE, getString(R.string.st_req_perm));
            setDeviceLine("04b8:0120 · " + d.getDeviceName());
            Intent piIntent = new Intent(ACTION_USB_PERM).setPackage(getPackageName());
            int flags = Build.VERSION.SDK_INT >= 31 ? android.app.PendingIntent.FLAG_MUTABLE : 0;
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, 0, piIntent, flags);
            um.requestPermission(d, pi);
            refreshButtons();
            return;
        }
        openDevice(d);
    }

    private void openDevice(UsbDevice d) {
        closeUsbConnection();
        UsbDeviceConnection c = um.openDevice(d);
        if (c == null) {
            setStatus(ST_ERR, getString(R.string.st_open_fail));
            previewView.showPlaceholder(getString(R.string.ph_open_fail));
            refreshButtons();
            return;
        }
        connection = c;
        deviceLine = String.format(Locale.US, "%04x:%04x  %s  fd=%d", d.getVendorId(), d.getProductId(), d.getDeviceName(), c.getFileDescriptor());
        setStatus(ST_BLUE, getString(R.string.st_open_ready));
        if (!previewView.hasImage() && !RamImageCache.INSTANCE.hasData())
            previewView.showPlaceholder(getString(R.string.preview_placeholder));
        refreshButtons();
    }

    private void closeUsbConnection() {
        if (connection != null) { try { connection.close(); } catch (Exception ignored) {} connection = null; }
    }

    private void reconnectUsb() {
        if (scanning) return;
        closeUsbConnection();
        setStatus(ST_BLUE, getString(R.string.st_reconnecting));
        detectDevices();
        refreshButtons();
    }

    private void cancelScan() {
        cancelled = true;
        final Process p = currentProc;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
            new Thread(new Runnable(){ public void run(){
                try { Thread.sleep(1200); } catch (Exception ignored) {}
                try { p.destroyForcibly(); } catch (Exception ignored) {}
            }}).start();
        }
        if (scanning) setStatus(ST_BUSY, getString(R.string.st_stopping));
    }

    // ---------- Scan + live preview + format conversion ----------

    private void startScan() {
        if (scanning) return;
        if (connection == null) { detectDevices(); toast(getString(R.string.toast_connect)); return; }
        final String res = (String) spRes.getSelectedItem();
        final String mode = (String) spMode.getSelectedItem();
        int pos = Math.max(0, Math.min(5, spFmt.getSelectedItemPosition()));
        final String fmtExt = (pos == 0) ? "png" : "jpg";
        final String mime = (pos == 0) ? "image/png" : "image/jpeg";
        final String quality = QUALITIES[pos];
        float x = parseFloat(etX.getText().toString(), 210f);
        float y = parseFloat(etY.getText().toString(), 297f);
        if (x <= 0 || x > 210f) { toast(getString(R.string.toast_width)); previewView.showPlaceholder(getString(R.string.ph_width_err)); return; }
        if (y <= 0 || y > 297f) { toast(getString(R.string.toast_height)); previewView.showPlaceholder(getString(R.string.ph_height_err)); return; }
        final String xs = trimNum(x), ys = trimNum(y);

        scanning = true; cancelled = false; loggedHalf = false;
        setStatus(ST_BUSY, getString(R.string.st_scanning));
        refreshButtons();

        new Thread(new Runnable(){ public void run(){ runScanWorker(res, mode, fmtExt, mime, quality, xs, ys); }}, "scan-worker").start();
    }

    private void runScanWorker(String res, String mode, String ext, String mime, String quality, String xs, String ys) {
        UsbFdServer fdServer = null;
        LivePnmPreview live = null;
        File pnmFile = new File(prootEnv.getWorkDir(), "stream.pnm");
        File convFile = new File(prootEnv.getWorkDir(), "out." + ext);
        try {
            log("scan " + res + " " + mode + " " + ext + " q=" + quality + " " + xs + "x" + ys);
            prootEnv.prepare(new ProotEnv.Progress(){ public void log(String m){ MainActivity.this.log(m); }});
            if (cancelled) throw new Exception("cancelled");
            if (connection == null) throw new Exception("USB disconnected");
            pnmFile.delete(); convFile.delete();

            String sockName = "epson1270_fd_" + (System.currentTimeMillis() % 10000000);
            fdServer = new UsbFdServer(sockName, connection, new UsbFdServer.Log(){
                public void log(String msg){ MainActivity.this.log(msg); }
            });
            String[] inner = new String[]{
                    "/usr/bin/scanimage", "-d", "snapscan",
                    "--format=pnm", "--resolution", res, "--mode", mode,
                    "--quality-cal=no", "-l", "0", "-t", "0", "-x", xs, "-y", ys,
                    "-o", "/workspace/stream.pnm"
            };
            live = new LivePnmPreview(pnmFile, new LivePnmPreview.Listener(){
                public void onLiveBitmap(final Bitmap b){
                    if (b == null) return;
                    runOnUiThread(new Runnable(){ public void run(){ previewView.setLiveBitmap(b); }});
                }
                public void onProgress(int rows, int total, boolean first){
                    if (!loggedHalf && total > 200 && rows * 2 >= total) { loggedHalf = true; log("live preview >=50% rows"); }
                    int pct = total > 0 ? (int)(rows * 100L / total) : 0;
                    setStatus(ST_BUSY, getString(R.string.st_live_progress, rows, total, pct));
                }
            });
            live.start();
            int code = runProcess(prootEnv.buildProot(sockName, inner), 360);
            live.finishAndFlush(); live = null;
            if (cancelled) throw new Exception("cancelled by user");
            if (code != 0 || !validPnm(pnmFile)) throw new Exception("scanimage exit=" + code);

            setStatus(ST_BUSY, getString(R.string.st_encoding));
            int convCode = runProcess(prootEnv.buildLocalProot(new String[]{
                    "/usr/bin/pnm2img", "/workspace/stream.pnm", "/workspace/out." + ext, quality
            }), 180);
            if (convCode != 0 || !validCompressed(convFile, ext)) throw new Exception("encode exit=" + convCode);

            // Cache compressed originals + compressed thumbnail in RAM; keep no giant raw Bitmap resident.
            byte[] origBytes = readAllBytes(convFile);
            BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(convFile.getAbsolutePath(), bo);
            int fullW = bo.outWidth, fullH = bo.outHeight;
            Bitmap small = decodeFileSampled(convFile, 1200);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (small != null) small.compress(Bitmap.CompressFormat.JPEG, 85, bos);
            byte[] thumbBytes = bos.toByteArray();
            if (small != null) small.recycle();

            String uriStr = saveToAlbum(convFile, ext, mime).toString();
            RamImageCache.INSTANCE.store(thumbBytes, origBytes, fullW, fullH, ext, mime, uriStr);
            final Bitmap dispThumb = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length);
            try { pnmFile.delete(); convFile.delete(); } catch (Exception ignored) {}

            runOnUiThread(new Runnable(){ public void run(){
                previewView.showThumbnail(dispThumb);
                setPixelInfo(false);
            }});
            setStatus(ST_OK, getString(R.string.st_done));
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            log("scan failed: " + msg);
            setStatus(ST_ERR, getString(R.string.st_not_done, msg));
            previewView.showPlaceholder(shortText(msg, 90));
            try { pnmFile.delete(); convFile.delete(); } catch (Exception ignored) {}
        } finally {
            if (live != null) live.finishAndFlush();
            if (fdServer != null) fdServer.stop();
            currentProc = null; scanning = false;
            refreshButtons();
        }
    }

    private int runProcess(ProcessBuilder pb, long timeoutSec) throws Exception {
        if (cancelled) throw new Exception("stopped");
        final Process p = pb.start();
        currentProc = p;
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledExecutorService killer = Executors.newSingleThreadScheduledExecutor();
        killer.schedule(new Runnable(){ public void run(){
            if (p.isAlive()) { timedOut.set(true); try { p.destroyForcibly(); } catch (Exception ignored) {} }
        }}, timeoutSec, TimeUnit.SECONDS);
        try {
            BufferedReader br = new BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) { if (line.trim().length() > 0) log(line); }
            int c = p.waitFor();
            if (cancelled) return -999;
            if (timedOut.get()) throw new Exception("process timeout " + timeoutSec + "s");
            return c;
        } finally { killer.shutdownNow(); currentProc = null; }
    }

    private boolean validPnm(File f) { return f.exists() && f.length() > 100 && new LivePnmPreview(f, null).hasHeaderPublicCheck(); }

    private boolean validCompressed(File f, String ext) {
        if (!f.exists() || f.length() < 1000) return false;
        try {
            FileInputStream in = new FileInputStream(f);
            if ("png".equals(ext)) {
                long len = f.length(); if (len > 12) in.skip(len - 12);
                byte[] tail = new byte[12]; int r = in.read(tail); in.close();
                return r == 12 && new String(tail, "US-ASCII").contains("IEND");
            }
            long len = f.length(); in.skip(len - 2);
            int a = in.read(), b = in.read(); in.close();
            return a == 0xFF && b == 0xD9;
        } catch (Exception e) { return false; }
    }

    private String makeScanName(String ext) {
        return new SimpleDateFormat("'SCAN'-yyyyMMdd-HHmmss", Locale.US).format(new Date()) + "." + ext;
    }

    private Uri writeBytesToMediaStore(byte[] data, String filename, String mime) throws Exception {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
        cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, REL_DIR);
        cv.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new Exception("MediaStore insert failed");
        try {
            OutputStream os = getContentResolver().openOutputStream(uri);
            os.write(data); os.close();
            cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0);
            getContentResolver().update(uri, cv, null, null);
            return uri;
        } catch (Exception e) { getContentResolver().delete(uri, null, null); throw e; }
    }

    private Uri saveToAlbum(File src, String ext, String mime) throws Exception {
        return writeBytesToMediaStore(readAllBytes(src), makeScanName(ext), mime);
    }

    private static byte[] readAllBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) bos.write(b, 0, n);
        in.close(); return bos.toByteArray();
    }

    private static Bitmap decodeFileSampled(File f, int maxDim) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int s = 1; while (o.outWidth / s > maxDim || o.outHeight / s > maxDim) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options(); o2.inSampleSize = s;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
    }

    // ---------- Original <-> thumbnail switching ----------

    private void switchToOriginal() {
        if (switchingMode || scanning || !RamImageCache.INSTANCE.hasData()) return;
        switchingMode = true;
        final byte[] bytes = RamImageCache.INSTANCE.originalBytes;
        final int fw = RamImageCache.INSTANCE.fullW, fh = RamImageCache.INSTANCE.fullH;
        new Thread(new Runnable(){ public void run(){
            // Bounded full-image decode from compressed original master (no giant 139MP raw allocation).
            final Bitmap bm = decodeBytesBounded(bytes, 3200, 14000000L);
            runOnUiThread(new Runnable(){ public void run(){
                if (bm != null && RamImageCache.INSTANCE.hasData()) {
                    previewView.showOriginalKeepPos(bm);
                    setPixelInfo(true);
                }
                switchingMode = false;
            }});
        }}, "decode-full-master").start();
    }

    private void switchToThumbnail() {
        if (switchingMode || !RamImageCache.INSTANCE.hasData()) return;
        switchingMode = true;
        new Thread(new Runnable(){ public void run(){
            final byte[] tb = RamImageCache.INSTANCE.thumbBytes;
            final Bitmap bm = (tb != null) ? BitmapFactory.decodeByteArray(tb, 0, tb.length) : null;
            runOnUiThread(new Runnable(){ public void run(){
                if (bm != null && RamImageCache.INSTANCE.hasData()) {
                    previewView.showThumbnailKeepPos(bm);
                    setPixelInfo(false);
                }
                switchingMode = false;
            }});
        }}, "decode-thumb").start();
    }

    private static Bitmap decodeBytesBounded(byte[] bytes, int maxDim, long maxPixels) {
        if (bytes == null) return null;
        try {
            BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bo);
            int s = 1;
            while ((long)(bo.outWidth / s) * (bo.outHeight / s) > maxPixels || bo.outWidth / s > maxDim) s *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = s;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        } catch (Throwable t) { return null; }
    }

    // ---------- Long-press menu: resave / share; Open external; Delete ----------

    private void showPreviewMenu(View anchor) {
        if (!RamImageCache.INSTANCE.hasData()) return;
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, getString(R.string.menu_resave));
        pm.getMenu().add(0, 2, 1, getString(R.string.menu_share));
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(MenuItem item) {
                if (item.getItemId() == 1) resaveOriginal();
                else if (item.getItemId() == 2) shareOriginal();
                return true;
            }
        });
        pm.show();
    }

    private void resaveOriginal() {
        if (!RamImageCache.INSTANCE.hasData()) return;
        setStatus(ST_BLUE, getString(R.string.st_encoding));
        new Thread(new Runnable(){ public void run(){
            try {
                Uri u = writeBytesToMediaStore(RamImageCache.INSTANCE.originalBytes,
                        makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime);
                RamImageCache.INSTANCE.addUri(u.toString());
                RamImageCache.INSTANCE.primaryUri = u.toString();
                RamImageCache.INSTANCE.deletedUiState = false;
                refreshButtons();
                setStatus(ST_OK, getString(R.string.st_resaved));
            } catch (Exception e) { setStatus(ST_ERR, getString(R.string.st_not_done, e.getMessage())); }
        }}, "resave").start();
    }

    private boolean uriReadable(Uri u) {
        try { InputStream in = getContentResolver().openInputStream(u); if (in != null) { in.close(); return true; } } catch (Exception ignored) {}
        return false;
    }

    private Uri findOrWriteShareUri() throws Exception {
        List<String> us = RamImageCache.INSTANCE.uriList();
        for (String s : us) { Uri u = Uri.parse(s); if (uriReadable(u)) return u; }
        Uri u = writeBytesToMediaStore(RamImageCache.INSTANCE.originalBytes, makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime);
        RamImageCache.INSTANCE.addUri(u.toString());
        return u;
    }

    private void shareOriginal() {
        if (!RamImageCache.INSTANCE.hasData()) return;
        new Thread(new Runnable(){ public void run(){
            try {
                final Uri u = findOrWriteShareUri();
                runOnUiThread(new Runnable(){ public void run(){
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(RamImageCache.INSTANCE.mime);
                    i.putExtra(Intent.EXTRA_STREAM, u);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, getString(R.string.share_title)));
                }});
            } catch (Exception e) { setStatus(ST_ERR, getString(R.string.st_not_done, e.getMessage())); }
        }}, "share-orig").start();
    }

    private void openOriginal() {
        if (!RamImageCache.INSTANCE.hasData()) return;
        new Thread(new Runnable(){ public void run(){
            try {
                final Uri u = findOrWriteShareUri();
                runOnUiThread(new Runnable(){ public void run(){
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, RamImageCache.INSTANCE.mime);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, getString(R.string.view_title)));
                    } catch (Exception e) { toast(getString(R.string.toast_no_app)); }
                }});
            } catch (Exception e) { setStatus(ST_ERR, getString(R.string.st_not_done, e.getMessage())); }
        }}, "open-orig").start();
    }

    private void deleteCurrentResult() {
        if (scanning || !RamImageCache.INSTANCE.hasData()) return;
        new Thread(new Runnable(){ public void run(){
            int deleted = 0;
            for (String s : RamImageCache.INSTANCE.uriList()) {
                try { deleted += getContentResolver().delete(Uri.parse(s), null, null); } catch (Exception e) { log("delete uri err: " + e); }
            }
            File[] temps = prootEnv.getWorkDir().listFiles();
            if (temps != null) for (File f : temps) f.delete();
            RamImageCache.INSTANCE.clear();
            RamImageCache.INSTANCE.deletedUiState = true;
            runOnUiThread(new Runnable(){ public void run(){
                previewView.releaseAllVisuals();
                previewView.showPlaceholder(getString(R.string.preview_placeholder));
            }});
            setResultEmpty();
            setStatus(ST_BLUE, getString(R.string.st_deleted));
            refreshButtons();
            log("deleted media rows=" + deleted);
        }}, "delete-result").start();
    }

    private void setPixelInfo(final boolean orig) {
        runOnUiThread(new Runnable(){ public void run(){
            RamImageCache c = RamImageCache.INSTANCE;
            if (!c.hasData()) return;
            int w = orig ? c.fullW : c.thumbW;
            int h = orig ? c.fullH : c.thumbH;
            int pct = orig ? 100 : (c.fullW > 0 ? Math.max(1, Math.round(100f * c.thumbW / c.fullW)) : 100);
            resultInfo.setText(getString(R.string.pixel_size_info, w, h, pct));
        }});
    }

    private void setResultEmpty() { runOnUiThread(new Runnable(){ public void run(){ resultInfo.setText(""); }}); }

    private static String tailLines(String s, int n) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\n') end--;
        int start = end;
        for (int i = 0; i < n && start > 0; i++) { int k = s.lastIndexOf('\n', start - 1); start = (k < 0) ? 0 : k + 1; }
        return s.substring(start, end);
    }
    private static String shortText(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "…"; }
    private static float parseFloat(String s, float d) { try { return Float.parseFloat(s.trim()); } catch (Exception e) { return d; } }
    private static String trimNum(float f) { String s = String.format(Locale.US, "%.2f", f); while (s.endsWith("0")) s = s.substring(0, s.length() - 1); if (s.endsWith(".")) s = s.substring(0, s.length() - 1); return s; }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
