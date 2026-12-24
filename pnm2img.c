/* Streaming PNM (P5/P6, maxval 255) -> JPEG or PNG converter for minimal rootfs.
 * Usage: pnm2img <in.pnm> <out.jpg|out.png> <jpeg_quality_1_100>
 * Memory use: one image row regardless of resolution. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <setjmp.h>
#include <jpeglib.h>
#include <png.h>

static int next_token(FILE *f, char *buf, int cap) {
    int c, n = 0;
    for (;;) {
        c = fgetc(f);
        if (c == EOF) return 0;
        if (c == '#') { while (c != '\n' && c != EOF) c = fgetc(f); continue; }
        if (c != ' ' && c != '\n' && c != '\r' && c != '\t') break;
    }
    for (;;) {
        if (n < cap - 1) buf[n++] = (char)c;
        c = fgetc(f);
        if (c == EOF || c == ' ' || c == '\n' || c == '\r' || c == '\t') break;
        if (c == '#') { while (c != '\n' && c != EOF) c = fgetc(f); break; }
    }
    buf[n] = 0;
    return n > 0;
}

int main(int argc, char **argv) {
    if (argc < 4) { fprintf(stderr, "usage: pnm2img in.pnm out.(jpg|png) quality\n"); return 2; }
    FILE *in = fopen(argv[1], "rb");
    if (!in) { perror("open input"); return 3; }
    char tok[64];
    if (!next_token(in, tok, sizeof tok) || (strcmp(tok, "P6") && strcmp(tok, "P5"))) {
        fprintf(stderr, "not a P5/P6 pnm\n"); return 4;
    }
    int channels = (strcmp(tok, "P6") == 0) ? 3 : 1;
    if (!next_token(in, tok, sizeof tok)) return 4; long w = atol(tok);
    if (!next_token(in, tok, sizeof tok)) return 4; long h = atol(tok);
    if (!next_token(in, tok, sizeof tok)) return 4; long maxv = atol(tok);
    if (w < 1 || h < 1 || maxv != 255) { fprintf(stderr, "bad header %ldx%ld max=%ld\n", w, h, maxv); return 4; }
    /* next_token consumed the single delimiter byte after maxval. */

    unsigned char *row = (unsigned char *)malloc((size_t)w * channels);
    if (!row) { fclose(in); return 5; }
    size_t is_png = (strlen(argv[2]) >= 4 && strcmp(argv[2] + strlen(argv[2]) - 4, ".png") == 0);

    if (!is_png) {
        FILE *out = fopen(argv[2], "wb");
        if (!out) { perror("open output"); return 3; }
        struct jpeg_compress_struct cinfo;
        struct jpeg_error_mgr jerr;
        cinfo.err = jpeg_std_error(&jerr);
        jpeg_create_compress(&cinfo);
        jpeg_stdio_dest(&cinfo, out);
        cinfo.image_width = (JDIMENSION)w;
        cinfo.image_height = (JDIMENSION)h;
        cinfo.input_components = channels;
        cinfo.in_color_space = (channels == 3) ? JCS_RGB : JCS_GRAYSCALE;
        jpeg_set_defaults(&cinfo);
        int q = atoi(argv[3]); if (q < 1) q = 1; if (q > 100) q = 100;
        jpeg_set_quality(&cinfo, q, TRUE);
        if (q >= 95 && channels == 3 && cinfo.num_components > 0) {
            cinfo.comp_info[0].h_samp_factor = 1;
            cinfo.comp_info[0].v_samp_factor = 1;
        }
        jpeg_start_compress(&cinfo, TRUE);
        while (cinfo.next_scanline < cinfo.image_height) {
            size_t got = fread(row, 1, (size_t)w * channels, in);
            if (got != (size_t)w * channels) { fprintf(stderr, "short row at %u\n", cinfo.next_scanline); jpeg_destroy_compress(&cinfo); fclose(out); free(row); fclose(in); return 6; }
            JSAMPROW rp[1] = { row };
            jpeg_write_scanlines(&cinfo, rp, 1);
        }
        jpeg_finish_compress(&cinfo);
        jpeg_destroy_compress(&cinfo);
        fclose(out);
    } else {
        FILE *out = fopen(argv[2], "wb");
        if (!out) { perror("open output"); return 3; }
        png_structp png = png_create_write_struct(PNG_LIBPNG_VER_STRING, NULL, NULL, NULL);
        png_infop info = png ? png_create_info_struct(png) : NULL;
        if (!png || !info || setjmp(png_jmpbuf(png))) {
            fprintf(stderr, "png encode error\n");
            if (png) png_destroy_write_struct(&png, &info);
            fclose(out); free(row); fclose(in); return 7;
        }
        png_init_io(png, out);
        png_set_IHDR(png, info, (png_uint_32)w, (png_uint_32)h, 8,
                     (channels == 3) ? PNG_COLOR_TYPE_RGB : PNG_COLOR_TYPE_GRAY,
                     PNG_INTERLACE_NONE, PNG_COMPRESSION_TYPE_DEFAULT, PNG_FILTER_TYPE_DEFAULT);
        png_write_info(png, info);
        for (long y = 0; y < h; y++) {
            if (fread(row, 1, (size_t)w * channels, in) != (size_t)w * channels) {
                png_destroy_write_struct(&png, &info); fclose(out); free(row); fclose(in); return 6;
            }
            png_write_row(png, row);
        }
        png_write_end(png, NULL);
        png_destroy_write_struct(&png, &info);
        fclose(out);
    }
    free(row); fclose(in);
    printf("pnm2img ok: %ldx%ld channels=%d -> %s\n", w, h, channels, argv[2]);
    fflush(stdout);
    return 0;
}
