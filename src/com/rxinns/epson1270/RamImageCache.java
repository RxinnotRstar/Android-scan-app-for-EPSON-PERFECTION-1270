package com.rxinns.epson1270;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Process-wide cache holding ONLY compressed byte arrays (thumbnail + full original), not raw full bitmaps. */
public final class RamImageCache {
    public static final RamImageCache INSTANCE = new RamImageCache();
    private RamImageCache() {}

    public byte[] thumbBytes;      // compressed small JPEG thumbnail
    public byte[] originalBytes;   // compressed full-resolution saved master
    public int fullW, fullH;
    public int thumbW, thumbH;
    public String ext = "jpg";
    public String primaryUri;
    public boolean deletedUiState;
    public String mime = "image/jpeg";
    public final Set<String> savedUris = new HashSet<String>();

    public synchronized void store(byte[] thumb, byte[] orig, int w, int h, String ext, String mime, String firstUri) {
        this.thumbBytes = thumb;
        this.originalBytes = orig;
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
        fullW = 0; fullH = 0;
        savedUris.clear();
        primaryUri = null;
        deletedUiState = false;
    }

    public synchronized boolean hasData() { return originalBytes != null && thumbBytes != null; }
}
