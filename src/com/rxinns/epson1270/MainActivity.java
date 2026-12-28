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
    private static final int REQ_STORAGE_PERM = 4101;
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
    private static UsbDeviceConnection sConn;
    private static final Object sLock = new Object();
    private static int sJobCounter = 0;
    private static final int ST_IDLE = 0, ST_RUNNING = 1, ST_CANCELLING = 2, ST_DELETING = 3;
    private static volatile int sTaskState = ST_IDLE;
    private static volatile Job sJob;

    static class Job {
        final int id;
        final File dir;
        volatile boolean cancelled;
        volatile boolean cleanedUp;
        volatile Process proc;
        volatile UsbFdServer fdServer;
        volatile boolean savedPartial;
        volatile String partialInfo = "";
        Job(int id, File dir) { this.id = id; this.dir = dir; }
    }

    private static volatile MainActivity sUi;
    private static String sStateLine;
    private static String sDeviceLine = "";
    private static boolean usbPresent;
    private static final StringBuilder sLogs = new StringBuilder();
    private static File sLogFile;
    private boolean switchingMode;
    private ProotEnv prootEnv;
    private boolean receiverRegistered;

    private static boolean isBusy() { return sTaskState != ST_IDLE; }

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
        sUi = this;
        if (sLogFile == null) sLogFile = new File(getFilesDir(), "app_debug.log");
        if (sStateLine == null) sStateLine = getString(R.string.st_default);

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
        if (sLogs.length() > 0) logText.setText(tailLines(sLogs.toString(), 6));
        new Thread(new Runnable(){ public void run(){
            try { if (sTaskState == ST_IDLE) cleanupOrphans(); prootEnv.prepare(new ProotEnv.Progress(){ public void log(String m){ MainActivity.this.log(m); }});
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
        sUi = this;
        if (sStateLine != null) { try { renderStatusNow(ST_BLUE); } catch (Exception ignored) {} }
        refreshButtons();
        if (sTaskState == ST_IDLE && RamImageCache.INSTANCE.hasData() && !previewView.hasImage()) {
            restoreRamPreviewIfPresent();
        } else if (!RamImageCache.INSTANCE.hasData()) {
        }
    }

    @Override protected void onDestroy() {
        if (receiverRegistered) { try { unregisterReceiver(permReceiver); } catch (Exception ignored) {} receiverRegistered = false; }
        if (sUi == this) sUi = null;
        super.onDestroy();
    }

    private void refreshButtons() {
        final MainActivity u = sUi;
        if (u == null) return;
        u.runOnUiThread(new Runnable(){ public void run(){
            if (sUi != u) return;
            int ts = sTaskState;
            boolean hasData = RamImageCache.INSTANCE.hasData();
            u.btnScan.setEnabled(ts == ST_IDLE && sConn != null);
            u.btnDetect.setEnabled(ts == ST_IDLE);
            u.btnReconnect.setEnabled(ts == ST_IDLE && (usbPresent || sConn != null));
            u.btnCancel.setEnabled(ts == ST_RUNNING);
            u.btnOpen.setEnabled(ts == ST_IDLE && hasData && !RamImageCache.INSTANCE.deletedUiState);
            u.btnOpen.setText(RamImageCache.INSTANCE.deletedUiState ? getString(R.string.original_deleted_btn) : getString(R.string.btn_open_external));
            u.btnDelete.setEnabled(ts == ST_IDLE && hasData);
            if (u.btnFullscreen != null) u.btnFullscreen.setEnabled(hasData);
            u.spRes.setEnabled(ts == ST_IDLE);
            u.spMode.setEnabled(ts == ST_IDLE);
            u.spFmt.setEnabled(ts == ST_IDLE);
            u.etX.setEnabled(ts == ST_IDLE);
            u.etY.setEnabled(ts == ST_IDLE);
            u.progress.setVisibility(ts == ST_RUNNING || ts == ST_CANCELLING ? View.VISIBLE : View.GONE);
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
        String st = sStateLine != null ? sStateLine : "";
        statusChip.setText(st + (sDeviceLine.length() > 0 ? "\n" + sDeviceLine : ""));
    }

    private void setStatus(final int kind, final String s) {
        sStateLine = s;
        final MainActivity u = sUi;
        if (u != null) u.runOnUiThread(new Runnable(){ public void run(){ u.renderStatusNow(kind); }});
    }

    private void setDeviceLine(final String s) {
        sDeviceLine = s;
        final MainActivity u = sUi;
        if (u != null) u.runOnUiThread(new Runnable(){ public void run(){ u.renderStatusNow(ST_BLUE); }});
    }

    private void log(String s) {
        synchronized (sLogs) {
            sLogs.append(s).append('\n');
            if (sLogs.length() > 26000) sLogs.delete(0, sLogs.length() - 18000);
            if (sLogFile != null) {
                try {
                    FileOutputStream fo = new FileOutputStream(sLogFile, true);
                    fo.write((s + "\n").getBytes("UTF-8")); fo.close();
                } catch (Exception ignored) {}
            }
            final String copy = tailLines(sLogs.toString(), 6);
            final MainActivity u = sUi;
            if (u != null) u.runOnUiThread(new Runnable(){ public void run(){ if (sUi == u) u.logText.setText(copy); }});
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
        if (sTaskState != ST_IDLE) return;
        UsbDevice d = findScanner();
        usbPresent = (d != null);
        if (d == null) {
            if (sConn != null) closeUsbConnection();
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
        sConn = c;
        sDeviceLine = String.format(Locale.US, "%04x:%04x  %s  fd=%d", d.getVendorId(), d.getProductId(), d.getDeviceName(), c.getFileDescriptor());
        setStatus(ST_BLUE, getString(R.string.st_open_ready));
        if (!previewView.hasImage() && !RamImageCache.INSTANCE.hasData())
            previewView.showPlaceholder(getString(R.string.preview_placeholder));
        refreshButtons();
    }

    private void closeUsbConnection() {
        if (sConn != null) { try { sConn.close(); } catch (Exception ignored) {} sConn = null; }
    }

    private void reconnectUsb() {
        if (sTaskState != ST_IDLE) return;
        closeUsbConnection();
        setStatus(ST_BLUE, getString(R.string.st_reconnecting));
        detectDevices();
        refreshButtons();
    }

    private void cancelScan() {
        final Job job;
        synchronized (sLock) {
            if (sTaskState != ST_RUNNING || sJob == null) return;
            sTaskState = ST_CANCELLING;
            job = sJob;
            job.cancelled = true;
        }
        setStatus(ST_BUSY, getString(R.string.st_stopping));
        log("用户请求停止任务 #" + job.id);
        refreshButtons();
        // Interrupt process group immediately (SIGINT lets scanimage call sane_cancel).
        new Thread(new Runnable(){ public void run(){
            int pid = (job.proc != null) ? NativeOps.processPid(job.proc) : -1;
            if (pid > 1) NativeOps.killGroup(pid, 2);
            // Watchdog: after 6s force-kill group so orphan scanimage cannot keep driving the motor.
            for (int i = 0; i < 30; i++) {
                if (job.cleanedUp) return;
                Thread.yield();
                try { Thread.sleep(200); } catch (Exception ignored) {}
            }
            if (!job.cleanedUp) {
                log("软取消超时，强制结束整个扫描进程组");
                if (pid > 1) NativeOps.killGroup(pid, 9);
                Process p = job.proc;
                if (p != null) try { p.destroyForcibly(); } catch (Exception ignored) {}
            }
        }}, "cancel-watchdog").start();
    }

    // ---------- Scan + live preview + format conversion ----------

    private void startScan() {
        synchronized (sLock) { if (sTaskState != ST_IDLE) return; }
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE_PERM);
            toast("请先允许存储权限，授权后会自动开始扫描");
            return;
        }
        if (sConn == null) { detectDevices(); toast(getString(R.string.toast_connect)); return; }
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

        final Job job;
        synchronized (sLock) {
            if (sTaskState != ST_IDLE) return;
            File dir = new File(prootEnv.getWorkDir(), "job_" + (System.currentTimeMillis() % 100000000L) + "_" + (++sJobCounter));
            if (!dir.exists() && !dir.mkdirs()) { toast("无法创建任务目录"); return; }
            job = new Job(sJobCounter, dir);
            sJob = job;
            sTaskState = ST_RUNNING;
        }
        setStatus(ST_BUSY, getString(R.string.st_scanning));
        refreshButtons();
        new Thread(new Runnable(){ public void run(){ runScanWorker(job, res, mode, fmtExt, mime, quality, xs, ys); }}, "scan-job-" + job.id).start();
    }

    private void runScanWorker(final Job job, final String res, final String mode, final String ext, final String mime, final String quality, final String xs, final String ys) {
        boolean okDone = false;
        String lastErr = "";
        for (int pass = 0; pass < 2; pass++) {
            if (job.cancelled) break;
            if (pass > 0) {
                log("首次扫描未完成，自动执行 USB 复位恢复后重试一次");
                setStatus(ST_BUSY, "正在复位恢复 USB 设备…");
                boolean rec = recoverUsbAfterStop();
                if (!rec || sConn == null) { lastErr = "USB 恢复失败"; break; }
                setStatus(ST_BUSY, getString(R.string.st_scanning));
            }
            lastErr = doScanPass(job, res, mode, ext, mime, quality, xs, ys);
            if (lastErr == null) { okDone = true; break; }
            if (job.cancelled || "cancelled".equals(lastErr)) break;
        }
        try {
            job.dir.delete();
            if (job.cancelled) {
                setStatus(ST_BUSY, "正在恢复 USB 连接…");
                boolean rec = recoverUsbAfterStop();
                if (job.savedPartial) setStatus(ST_OK, "已提前结束，已保存部分图像（" + job.partialInfo + "）到相册");
                else setStatus(rec ? ST_BLUE : ST_ERR, rec ? getString(R.string.st_open_ready) : "USB 恢复失败，请点重连 USB");
            } else if (!okDone) {
                setStatus(ST_ERR, getString(R.string.st_not_done, lastErr == null ? "unknown" : lastErr));
            }
        } finally {
            job.cleanedUp = true;
            synchronized (sLock) { if (sJob == job) sJob = null; sTaskState = ST_IDLE; }
            refreshButtons();
        }
    }

    /** @return null on success, error message on failure (job state / USB recovery handled by caller). */
    private String doScanPass(Job job, String res, String mode, String ext, String mime, String quality, String xs, String ys) {
        UsbFdServer fdServer = null;
        LivePnmPreview live = null;
        File pnmFile = new File(job.dir, "stream.pnm");
        File convFile = new File(job.dir, "out." + ext);
        final boolean[] loggedHalf = {false};
        pnmFile.delete(); convFile.delete();
        try {
            log("scan #" + job.id + " " + res + " " + mode + " " + ext + " q=" + quality + " " + xs + "x" + ys);
            prootEnv.prepare(new ProotEnv.Progress(){ public void log(String m){ MainActivity.this.log(m); }});
            if (job.cancelled) return "cancelled";
            if (sConn == null) throw new Exception("USB disconnected");

            String sockName = "epson1270_fd_" + (System.currentTimeMillis() % 10000000L) + "_" + job.id;
            fdServer = new UsbFdServer(sockName, sConn, new UsbFdServer.Log(){
                public void log(String msg){ MainActivity.this.log(msg); }
            });
            job.fdServer = fdServer;
            String[] inner = new String[]{
                    "/usr/bin/scanimage", "-d", "snapscan",
                    "--format=pnm", "--resolution", res, "--mode", mode,
                    "--quality-cal=no", "-l", "0", "-t", "0", "-x", xs, "-y", ys,
                    "-o", "/workspace/stream.pnm"
            };
            live = new LivePnmPreview(pnmFile, new LivePnmPreview.Listener(){
                public void onLiveBitmap(final Bitmap b){
                    if (b == null) return;
                    final MainActivity u = sUi;
                    if (u != null) u.runOnUiThread(new Runnable(){ public void run(){ if (sUi == u && sJob == job) u.previewView.setLiveBitmap(b); }});
                }
                public void onProgress(int rows, int total, boolean first){
                    if (!loggedHalf[0] && total > 200 && rows * 2 >= total) { loggedHalf[0] = true; log("live preview >=50% rows"); }
                    int pct = total > 0 ? (int)(rows * 100L / total) : 0;
                    if (sJob == job) setStatus(ST_BUSY, getString(R.string.st_live_progress, rows, total, pct));
                }
            });
            live.start();
            int code = runProcess(prootEnv.buildProot(sockName, inner, job.dir), 420, job);
            live.finishAndFlush(); live = null;
            if (job.cancelled || code == -999) {
                return savePartialImage(job, pnmFile, ext, mime, quality) ? null : "cancelled";
            }
            if (code != 0 || !validPnm(pnmFile)) return "scanimage exit=" + code;

            setStatus(ST_BUSY, getString(R.string.st_encoding));
            int convCode = runProcess(prootEnv.buildLocalProot(new String[]{
                    "/usr/bin/pnm2img", "/workspace/stream.pnm", "/workspace/out." + ext, quality
            }, job.dir), 240, job);
            if (job.cancelled || convCode == -999) return "cancelled";
            if (convCode != 0 || !validCompressed(convFile, ext)) return "encode exit=" + convCode;

            if (!publishResult(job, convFile, ext, mime, false)) return "save image failed";
            setStatus(ST_OK, getString(R.string.st_done));
            log("scan #" + job.id + " completed and saved");
            return null;
        } catch (Throwable t) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            if (job.cancelled) return "cancelled";
            log("scan failed: " + msg);
            StackTraceElement[] st = t.getStackTrace();
            if (st != null) for (int i = 0; i < Math.min(6, st.length); i++) log("  at " + st[i]);
            return msg;
        } finally {
            if (live != null) live.finishAndFlush();
            if (fdServer != null) fdServer.stop();
            job.fdServer = null;
            Process lp = job.proc;
            if (lp != null) { try { NativeOps.killGroup(NativeOps.processPid(lp), 9); } catch (Throwable ignored) {} try { lp.destroyForcibly(); } catch (Exception ignored) {} }
            File[] kids = job.dir.listFiles();
            if (kids != null) for (File k : kids) k.delete();
            try { Thread.sleep(300); } catch (Exception ignored) {}
        }
    }

    private boolean publishResult(Job job, File srcImage, String ext, String mime, boolean partial) {
        try {
            File cacheDir = new File(getFilesDir(), "master_cache");
            if (!cacheDir.exists()) cacheDir.mkdirs();
            final File masterDst = new File(cacheDir, "current." + ext);
            File tmpMaster = new File(cacheDir, "current.tmp");
            copyFileStream(srcImage, tmpMaster);
            if (masterDst.exists()) masterDst.delete();
            if (!tmpMaster.renameTo(masterDst)) throw new Exception("master cache rename failed");

            BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(masterDst.getAbsolutePath(), bo);
            int fullW = bo.outWidth, fullH = bo.outHeight;
            Bitmap small = decodeFileSampled(masterDst, 1200);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (small != null) small.compress(Bitmap.CompressFormat.JPEG, 85, bos);
            byte[] thumbBytes = bos.toByteArray();
            if (small != null) small.recycle();

            String fname = partial ? makePartName(ext) : makeScanName(ext);
            String uriStr = writeStreamToMediaStore(new FileInputStream(masterDst), fname, mime).toString();
            RamImageCache.INSTANCE.storeMaster(masterDst, thumbBytes, fullW, fullH, ext, mime, uriStr);
            final Bitmap dispThumb = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length);
            final MainActivity u = sUi;
            if (u != null) u.runOnUiThread(new Runnable(){ public void run(){
                if (sUi != u) return;
                u.previewView.showThumbnail(dispThumb);
                u.setPixelInfo(false);
            }});
            if (partial) {
                job.savedPartial = true;
                job.partialInfo = fullW + "×" + fullH + " px";
                log("partial image saved to album as " + fname + " (" + fullW + "x" + fullH + ")");
            }
            return true;
        } catch (Throwable t) {
            log("publishResult error: " + t);
            return false;
        }
    }

    private String makePartName(String ext) {
        return "SCAN-PART-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + "." + ext;
    }

    /** Truncate cancelled PNM to its actually written full rows and encode as a standalone valid image. */
    private boolean savePartialImage(Job job, File pnmFile, String ext, String mime, String quality) {
        try {
            // Wait until file size stops changing (guest processes already stopped).
            long prev = -1, len = pnmFile.length();
            for (int i = 0; i < 15 && prev != len; i++) { prev = len; Thread.sleep(200); len = pnmFile.length(); }

            String magic; int w, h, channels; long offset;
            FileInputStream fin = new FileInputStream(pnmFile);
            long[] pos = {0};
            java.util.List<String> tokens = new java.util.ArrayList<String>();
            while (tokens.size() < 4) {
                String tk = nextPnmToken(fin, pos);
                if (tk == null) { fin.close(); return false; }
                tokens.add(tk);
            }
            fin.close();
            magic = tokens.get(0);
            if (!"P6".equals(magic) && !"P5".equals(magic)) return false;
            channels = "P6".equals(magic) ? 3 : 1;
            w = Integer.parseInt(tokens.get(1));
            h = Integer.parseInt(tokens.get(2));
            offset = pos[0]; // delimiter after maxval already consumed by nextPnmToken
            if (w < 1 || h < 1) return false;

            long rowBytes = (long) w * channels;
            long rows = (len - offset > 0) ? Math.min((long) h, (len - offset) / rowBytes) : 0;
            log("partial pnm check: expected h=" + h + " written full rows=" + rows);
            if (rows < 10) { log("已扫描行数太少，不生成部分图像"); return false; }

            File partPnm = new File(job.dir, "part.pnm");
            File partImg = new File(job.dir, "part." + ext);
            OutputStream out = new FileOutputStream(partPnm);
            out.write((magic + "\n" + w + " " + rows + "\n255\n").getBytes("US-ASCII"));
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(pnmFile, "r");
            raf.seek(offset);
            long remain = rows * rowBytes;
            byte[] buf = new byte[131072];
            while (remain > 0) {
                int want = (int) Math.min((long) buf.length, remain);
                int r = raf.read(buf, 0, want);
                if (r <= 0) break;
                out.write(buf, 0, r);
                remain -= r;
            }
            raf.close(); out.close();

            int code = runProcess(prootEnv.buildLocalProot(new String[]{
                    "/usr/bin/pnm2img", "/workspace/part.pnm", "/workspace/part." + ext, quality
            }, job.dir), 180, job, true);
            if (code != 0 || !validCompressed(partImg, ext)) {
                log("partial pnm2img failed exit=" + code);
                return false;
            }
            return publishResult(job, partImg, ext, mime, true);
        } catch (Throwable t) {
            log("savePartialImage err: " + t);
            return false;
        }
    }

    private static String nextPnmToken(InputStream in, long[] pos) throws Exception {
        int c;
        for (;;) {
            c = in.read(); if (c < 0) return null; pos[0]++;
            if (c == '#') { while (c != '\n' && c != -1) { c = in.read(); pos[0]++; } continue; }
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') break;
        }
        StringBuilder sb = new StringBuilder();
        for (;;) {
            sb.append((char) c);
            c = in.read(); if (c >= 0) pos[0]++;
            if (c < 0 || c == ' ' || c == '\n' || c == '\r' || c == '\t') break;
        }
        return sb.toString();
    }

    private int runProcess(ProcessBuilder pb, long timeoutSec, Job job) throws Exception { return runProcess(pb, timeoutSec, job, false); }

    private int runProcess(ProcessBuilder pb, long timeoutSec, Job job, boolean ignoreCancel) throws Exception {
        if (!ignoreCancel && job.cancelled) throw new Exception("cancelled");
        final Process p = pb.start();
        job.proc = p;
        final int pid = NativeOps.processPid(p);
        final java.util.concurrent.atomic.AtomicBoolean readerDone = new java.util.concurrent.atomic.AtomicBoolean(false);
        Thread reader = new Thread(new Runnable(){ public void run(){
            try {
                BufferedReader br = new BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                String line;
                while ((line = br.readLine()) != null) { if (line.trim().length() > 0) log(line); }
            } catch (Exception ignored) {}
            readerDone.set(true);
        }}, "proc-reader-" + job.id);
        reader.setDaemon(true);
        reader.start();

        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        try {
            while (true) {
                if (!ignoreCancel && job.cancelled) return -999;
                try { int c = p.exitValue(); reader.join(2000); return c; }
                catch (IllegalThreadStateException notYet) {}
                if (System.currentTimeMillis() > deadline) {
                    if (pid > 1) NativeOps.killGroup(pid, 9);
                    try { p.destroyForcibly(); } catch (Exception ignored) {}
                    throw new Exception("process timeout " + timeoutSec + "s");
                }
                Thread.sleep(300);
            }
        } finally {
            job.proc = null;
            try { p.getInputStream().close(); } catch (Exception ignored) {}
            try { p.destroy(); } catch (Exception ignored) {}
        }
    }

    /** Kill leftover proot/scanimage processes of this app UID only, never touching other apps. */
    private void cleanupOrphans() {
        if (sTaskState == ST_IDLE && prootEnv != null) {
            File wd = prootEnv.getWorkDir();
            File[] dirs = wd.listFiles();
            if (dirs != null) for (File f : dirs) {
                if (f.isDirectory() && f.getName().startsWith("job_")) {
                    File[] ks = f.listFiles();
                    if (ks != null) for (File k : ks) k.delete();
                    f.delete();
                }
            }
        }
        try {
            File[] procs = new File("/proc").listFiles();
            if (procs == null) return;
            int selfPid = android.os.Process.myPid();
            int myUid = android.os.Process.myUid();
            java.util.ArrayList<Integer> pids = new java.util.ArrayList<Integer>();
            for (File d : procs) {
                if (!d.getName().matches("\\d+")) continue;
                int pid = Integer.parseInt(d.getName());
                if (pid == selfPid || pid <= 1) continue;
                String cmd = readSmallText(new File(d, "cmdline")).replace('\0', ' ').trim();
                if (cmd.length() == 0) continue;
                boolean ours = (cmd.contains("libproot_exec.so") && cmd.contains("epsonroot"))
                        || (cmd.contains("/usr/bin/scanimage") && cmd.contains("snapscan"))
                        || cmd.contains("epson1270_fd_");
                if (!ours) continue;
                String status = readSmallText(new File(d, "status"));
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("Uid:\\s+(\\d+)").matcher(status);
                if (!m.find() || Integer.parseInt(m.group(1)) != myUid) continue;
                pids.add(pid);
            }
            if (pids.isEmpty()) return;
            for (Integer pid : pids) try { android.system.Os.kill(pid, 15); } catch (Throwable ignored) {}
            try { Thread.sleep(1500); } catch (Exception ignored) {}
            for (Integer pid : pids) if (new File("/proc/" + pid).exists()) {
                try { android.system.Os.kill(pid, 9); } catch (Throwable ignored) {}
            }
            log("清理残留扫描进程 " + pids.size() + " 个");
        } catch (Throwable t) { log("cleanupOrphans err: " + t); }
    }

    private static String readSmallText(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[4096]; int n = in.read(b); in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (Exception e) { return ""; }
    }

    private boolean recoverUsbAfterStop() {
        cleanupOrphans();
        closeUsbConnection();
        try { Thread.sleep(800); } catch (Exception ignored) {}
        boolean resetDone = false;
        for (int attempt = 0; attempt < 15; attempt++) {
            UsbDevice d = findScanner();
            if (d != null) {
                usbPresent = true;
                if (um.hasPermission(d)) {
                    UsbDeviceConnection c = um.openDevice(d);
                    if (c != null) {
                        if (!resetDone) {
                            int r = NativeOps.usbResetFd(c.getFileDescriptor());
                            log("USB reset ioctl result=" + r);
                            if (r == 0) {
                                resetDone = true;
                                try { c.close(); } catch (Exception ignored) {}
                                try { Thread.sleep(2500); } catch (Exception ignored) {}
                                continue; // device re-enumerated; loop to reopen it fresh
                            }
                        }
                        // Clear possible endpoint HALT on bulk endpoints.
                        try { c.controlTransfer(0x02, 0x01, 0, 0x81, null, 0, 300); } catch (Throwable ignored) {}
                        try { c.controlTransfer(0x02, 0x01, 0, 0x02, null, 0, 300); } catch (Throwable ignored) {}
                        sConn = c;
                        sDeviceLine = String.format(Locale.US, "%04x:%04x  %s  fd=%d", d.getVendorId(), d.getProductId(), d.getDeviceName(), c.getFileDescriptor());
                        return true;
                    }
                }
            }
            try { Thread.sleep(1000); } catch (Exception ignored) {}
        }
        return false;
    }

    private static void copyFileStream(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[131072]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close(); in.close();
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
        return writeStreamToMediaStore(new java.io.ByteArrayInputStream(data), filename, mime);
    }

    private Uri writeStreamToMediaStore(InputStream data, String filename, String mime) throws Exception {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "EPSON PERFECTION 1270");
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("mkdir failed: " + dir);
                final File dst = new File(dir, filename);
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Images.Media.DATA, dst.getAbsolutePath());
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("MediaStore insert failed");
                try {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os == null) throw new Exception("openOutputStream returned null");
                    pumpStream(data, os); os.close();
                    android.media.MediaScannerConnection.scanFile(getApplicationContext(),
                            new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
                    return uri;
                } catch (Exception e) { getContentResolver().delete(uri, null, null); throw e; }
            }
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
            cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, REL_DIR);
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("MediaStore insert failed");
            try {
                OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("openOutputStream returned null");
                pumpStream(data, os); os.close();
                cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(uri, cv, null, null);
                return uri;
            } catch (Exception e) { getContentResolver().delete(uri, null, null); throw e; }
        } finally {
            try { data.close(); } catch (Exception ignored) {}
        }
    }

    private static void pumpStream(InputStream in, OutputStream os) throws Exception {
        byte[] buf = new byte[131072]; int n;
        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        os.flush();
    }

    private Uri saveToAlbum(File src, String ext, String mime) throws Exception {
        return writeStreamToMediaStore(new FileInputStream(src), makeScanName(ext), mime);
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
        if (switchingMode || sTaskState != ST_IDLE || !RamImageCache.INSTANCE.hasData()) return;
        final java.io.File mf = RamImageCache.INSTANCE.masterFile();
        if (mf == null) return;
        switchingMode = true;
        new Thread(new Runnable(){ public void run(){
            final Bitmap bm = decodeFileBounded(mf, 3400, 15000000L);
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

    private static Bitmap decodeFileBounded(java.io.File f, int maxDim, long maxPixels) {
        if (f == null) return null;
        try {
            BitmapFactory.Options bo = new BitmapFactory.Options(); bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bo);
            int s = 1;
            while ((long)(bo.outWidth / s) * (bo.outHeight / s) > maxPixels || bo.outWidth / s > maxDim || bo.outHeight / s > maxDim) s *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) { return null; }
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
                java.io.File mf = RamImageCache.INSTANCE.masterFile();
                Uri u = (mf != null) ? writeStreamToMediaStore(new FileInputStream(mf), makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime)
                        : writeBytesToMediaStore(RamImageCache.INSTANCE.originalBytes, makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime);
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
        java.io.File mf = RamImageCache.INSTANCE.masterFile();
        Uri u = (mf != null) ? writeStreamToMediaStore(new FileInputStream(mf), makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime)
                : writeBytesToMediaStore(RamImageCache.INSTANCE.originalBytes, makeScanName(RamImageCache.INSTANCE.ext), RamImageCache.INSTANCE.mime);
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
        synchronized (sLock) {
            if (sTaskState != ST_IDLE || !RamImageCache.INSTANCE.hasData()) return;
            sTaskState = ST_DELETING;
        }
        refreshButtons();
        new Thread(new Runnable(){ public void run(){
            int deleted = 0;
            for (String s : RamImageCache.INSTANCE.uriList()) {
                try { deleted += getContentResolver().delete(Uri.parse(s), null, null); } catch (Exception e) { log("delete uri err: " + e); }
            }
            java.io.File mf = RamImageCache.INSTANCE.masterFile();
            if (mf != null) try { mf.delete(); } catch (Exception ignored) {}
            File cacheDir = new File(getFilesDir(), "master_cache");
            File[] olds = cacheDir.listFiles();
            if (olds != null) for (File f : olds) f.delete();
            RamImageCache.INSTANCE.clear();
            final MainActivity u = sUi;
            if (u != null) u.runOnUiThread(new Runnable(){ public void run(){
                if (sUi != u) return;
                u.previewView.releaseAllVisuals();
                u.previewView.showPlaceholder(getString(R.string.preview_placeholder));
                u.setResultEmpty();
            }});
            synchronized (sLock) { sTaskState = ST_IDLE; }
            setStatus(ST_BLUE, getString(R.string.st_deleted));
            refreshButtons();
            log("deleted media rows=" + deleted);
        }}, "delete-result").start();
    }

    private void setPixelInfo(final boolean orig) {
        runOnUiThread(new Runnable(){ public void run(){
            RamImageCache c = RamImageCache.INSTANCE;
            if (!c.hasData()) return;
            int w = c.fullW;
            int h = c.fullH;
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
