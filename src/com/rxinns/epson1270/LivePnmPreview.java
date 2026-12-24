package com.rxinns.epson1270;

import android.graphics.Bitmap;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;

/** Polls a growing binary PNM (P5/P6) written by scanimage and draws completed rows into a small live bitmap. */
public class LivePnmPreview {
    public interface Listener {
        void onLiveBitmap(Bitmap b);
        void onProgress(int completeRows, int totalRows, boolean firstPixels);
    }

    private static class Header {
        int channels, w, h;
        long offset, rowBytes;
    }

    private final File file;
    private final Listener listener;
    private volatile boolean running = true;
    private Thread thread;
    private Header hdr;
    private Bitmap bm;
    private int tw, th, drawnTargetRows;
    private boolean everNotified;
    private boolean everHalfLogged;

    public LivePnmPreview(File file, Listener l) { this.file = file; this.listener = l; }

    public void start() {
        thread = new Thread(new Runnable() { public void run() { loop(); } }, "live-pnm-preview");
        thread.setDaemon(true);
        thread.start();
    }

    public void finishAndFlush() {
        running = false;
        if (thread != null) {
            try { thread.join(1500); } catch (InterruptedException ignored) {}
        }
        try { updateOnce(true); } catch (Exception ignored) {}
    }

    private void loop() {
        while (running) {
            try { updateOnce(false); } catch (Throwable ignored) {}
            try { Thread.sleep(220); } catch (InterruptedException ignored) { break; }
        }
    }

    private static class CountStream {
        final FileInputStream in;
        long pos;
        CountStream(File file) throws Exception { in = new FileInputStream(file); pos = 0; }
        int read() throws Exception { int c = in.read(); if (c >= 0) pos++; return c; }
        void close() throws Exception { in.close(); }
        String token() throws Exception {
            int c;
            for (;;) {
                c = read();
                if (c < 0) return null;
                if (c == '#') { while (c != '\n' && c != -1) c = read(); continue; }
                if (c != ' ' && c != '\n' && c != '\r' && c != '\t') break;
            }
            StringBuilder sb = new StringBuilder();
            for (;;) {
                sb.append((char)c);
                c = read();
                if (c < 0 || c == ' ' || c == '\n' || c == '\r' || c == '\t') break;
            }
            return sb.toString();
        }
    }

    private Header parseHeader() throws Exception {
        CountStream cs = new CountStream(file);
        try {
            String m = cs.token();
            if (m == null || (!m.equals("P6") && !m.equals("P5"))) return null;
            String sw = cs.token(), sh = cs.token(), sm = cs.token();
            if (sw == null || sh == null || sm == null) return null;
            Header h = new Header();
            h.channels = m.equals("P6") ? 3 : 1;
            h.w = Integer.parseInt(sw); h.h = Integer.parseInt(sh);
            long maxv = Long.parseLong(sm);
            if (h.w < 1 || h.h < 1 || maxv != 255) return null;
            h.offset = cs.pos; // token() already consumed the single whitespace delimiter after maxval
            h.rowBytes = (long) h.w * h.channels;
            return h;
        } finally { cs.close(); }
    }

    private synchronized void updateOnce(boolean force) throws Exception {
        if (!file.exists()) return;
        if (hdr == null) {
            if (file.length() < 16) return;
            Header p = parseHeader();
            if (p != null) hdr = p;
        }
        if (hdr == null) return;
        long len = file.length();
        long avail = len - hdr.offset;
        if (avail <= 0) return;
        long completeRows = Math.min((long) hdr.h, avail / hdr.rowBytes);
        if (completeRows < 1) return;

        if (bm == null) {
            float s = Math.min(1500f / hdr.w, 1500f / hdr.h);
            tw = Math.max(1, Math.round(hdr.w * s));
            th = Math.max(1, Math.round(hdr.h * s));
            bm = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        }
        int readyTargetRows = (int) Math.min((long) th, (completeRows * th) / hdr.h);
        boolean drew = false;
        if (readyTargetRows > drawnTargetRows) {
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            try {
                byte[] rowBuf = new byte[(int) hdr.rowBytes];
                int[] out = new int[tw];
                for (int ty = drawnTargetRows; ty < readyTargetRows; ty++) {
                    long sy = Math.min(hdr.h - 1, ((long) ty * hdr.h) / th);
                    raf.seek(hdr.offset + sy * hdr.rowBytes);
                    try { raf.readFully(rowBuf); } catch (java.io.EOFException eof) { break; }
                    for (int tx = 0; tx < tw; tx++) {
                        int sx = (int) Math.min(hdr.w - 1, ((long) tx * hdr.w) / tw);
                        int idx = sx * hdr.channels;
                        if (hdr.channels == 1) {
                            int g = rowBuf[idx] & 0xFF;
                            out[tx] = 0xFF000000 | (g << 16) | (g << 8) | g;
                        } else {
                            int r = rowBuf[idx] & 0xFF, g = rowBuf[idx + 1] & 0xFF, b = rowBuf[idx + 2] & 0xFF;
                            out[tx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                        }
                    }
                    synchronized (bm) { bm.setPixels(out, 0, tw, 0, ty, tw, 1); }
                    drawnTargetRows = ty + 1;
                    drew = true;
                }
            } finally { raf.close(); }
        }
        long now = System.currentTimeMillis();
        if (drew && (force || !everNotified || now - lastNotify >= 180)) {
            lastNotify = now;
            listener.onLiveBitmap(bm);
            boolean first = !everNotified;
            everNotified = true;
            if (completeRows * 2 >= hdr.h) everHalfLogged = true;
            listener.onProgress((int) completeRows, hdr.h, first);
        }
    }

    private long lastNotify;

    public boolean hasHeaderPublicCheck() {
        try {
            Header h = parseHeader();
            return h != null && file.length() >= h.offset + h.rowBytes;
        } catch (Exception e) { return false; }
    }
}
