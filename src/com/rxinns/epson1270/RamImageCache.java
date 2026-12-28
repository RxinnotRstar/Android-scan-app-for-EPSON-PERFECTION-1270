package com.rxinns.epson1270;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Process-wide cache: thumbnail bytes in RAM, full-size master kept as a file on disk. */
public final class RamImageCache {
    public static final RamImageCache INSTANCE = new RamImageCache();
    private RamImageCache() {}

    public byte[] thumbBytes;
    public byte[] originalBytes;   // legacy small fallback; normally null in 2.1
    public String masterPath;
    public int fullW, fullH;
    public int thumbW, thumbH;
    public String ext = "jpg";
    public String primaryUri;
    public boolean deletedUiState;
    public String mime = "image/jpeg";
    public final Set<String> savedUris = new HashSet<String>();

    public synchronized void storeMaster(File master, byte[] thumb, int w, int h, String ext, String mime, String firstUri) {
        this.masterPath = (master != null) ? master.getAbsolutePath() : null;
        this.originalBytes = null;
        this.thumbBytes = thumb;
        this.fullW = w; this.fullH = h;
        try {
            android.graphics.BitmapFactory.Options bo = new android.graphics.BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(thumb, 0, thumb.length, bo);
            this.thumbW = bo.outWidth; this.thumbH = bo.outHeight;
        } catch (Exception ignored) { this.thumbW = 0; this.thumbH = 0; }
        this.ext = ext; this.mime = mime;
        this.savedUris.clear();
        this.primaryUri = firstUri;
        this.deletedUiState = false;
        if (firstUri != null) this.savedUris.add(firstUri);
    }

    public synchronized void addUri(String u) { if (u != null) savedUris.add(u); }
    public synchronized List<String> uriList() { return new ArrayList<String>(savedUris); }

    public synchronized void clear() {
        thumbBytes = null;
        originalBytes = null;
        masterPath = null;
        fullW = 0; fullH = 0;
        savedUris.clear();
        primaryUri = null;
        deletedUiState = false;
    }

    public synchronized File masterFile() {
        if (masterPath != null) { File f = new File(masterPath); if (f.isFile()) return f; }
        return null;
    }

    public synchronized boolean hasData() {
        return (masterPath != null && new File(masterPath).isFile()) || (originalBytes != null && thumbBytes != null);
    }
}
