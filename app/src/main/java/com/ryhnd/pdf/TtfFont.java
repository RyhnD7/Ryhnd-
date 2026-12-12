package com.ryhnd.pdf;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** Pembaca font TrueType seperlunya: peta karakter, lebar huruf, dan ukuran dasar. */
final class TtfFont {
    final String name;
    final byte[] data;
    final int unitsPerEm;
    final int[] box = new int[4];
    final int ascender;
    final int descender;
    /** Glyph yang benar-benar dipakai beserta karakternya, untuk ditulis ke PDF. */
    final TreeMap<Integer, Integer> used = new TreeMap<>();

    private final int[] advances;
    private final Map<Integer, Integer> glyphs = new HashMap<>();

    TtfFont(String name, byte[] data) {
        this.name = name;
        this.data = data;
        Map<String, Integer> tables = new HashMap<>();
        for (int i = 0, count = u16(4); i < count; i++) {
            int record = 12 + 16 * i;
            tables.put(new String(data, record, 4, StandardCharsets.US_ASCII), (int) u32(record + 8));
        }
        int head = tables.get("head");
        unitsPerEm = u16(head + 18);
        for (int i = 0; i < 4; i++) {
            box[i] = s16(head + 36 + 2 * i);
        }
        int hhea = tables.get("hhea");
        ascender = s16(hhea + 4);
        descender = s16(hhea + 6);
        int metrics = u16(hhea + 34);
        int count = u16(tables.get("maxp") + 4);
        int hmtx = tables.get("hmtx");
        advances = new int[count];
        for (int glyph = 0; glyph < count; glyph++) {
            advances[glyph] = u16(hmtx + 4 * Math.min(glyph, metrics - 1));
        }
        readCharacterMap(tables.get("cmap"));
    }

    /** Nomor glyph untuk sebuah karakter, atau 0 kalau font ini tidak punya. */
    int glyph(int codePoint) {
        Integer glyph = glyphs.get(codePoint);
        return glyph == null ? 0 : glyph;
    }

    /** Lebar glyph dalam satuan 1/1000 em, satuan yang dipakai PDF. */
    int width(int glyph) {
        return glyph < advances.length ? scaled(advances[glyph]) : 1000;
    }

    int scaled(int value) {
        return Math.round(value * 1000f / unitsPerEm);
    }

    private void readCharacterMap(int cmap) {
        int best = -1;
        int bestFormat = 0;
        for (int i = 0, count = u16(cmap + 2); i < count; i++) {
            int record = cmap + 4 + 8 * i;
            int platform = u16(record);
            int table = cmap + (int) u32(record + 4);
            int format = u16(table);
            if ((platform == 0 || platform == 3) && (format == 4 || format == 12) && format > bestFormat) {
                best = table;
                bestFormat = format;
            }
        }
        if (bestFormat == 12) {
            for (long i = 0, count = u32(best + 12); i < count; i++) {
                int group = best + 16 + 12 * (int) i;
                int start = (int) u32(group);
                int end = (int) u32(group + 4);
                int first = (int) u32(group + 8);
                for (int c = start; c <= end; c++) {
                    glyphs.put(c, first + c - start);
                }
            }
        } else if (bestFormat == 4) {
            int bytes = u16(best + 6);
            int ends = best + 14;
            int starts = ends + bytes + 2;
            int deltas = starts + bytes;
            int offsets = deltas + bytes;
            for (int s = 0; s < bytes; s += 2) {
                int start = u16(starts + s);
                int end = u16(ends + s);
                int delta = s16(deltas + s);
                int offset = u16(offsets + s);
                for (int c = start; c <= end && c != 0xFFFF; c++) {
                    int glyph;
                    if (offset == 0) {
                        glyph = (c + delta) & 0xFFFF;
                    } else {
                        glyph = u16(offsets + s + offset + 2 * (c - start));
                        if (glyph != 0) {
                            glyph = (glyph + delta) & 0xFFFF;
                        }
                    }
                    if (glyph != 0) {
                        glyphs.put(c, glyph);
                    }
                }
            }
        }
    }

    private int u16(int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    private int s16(int at) {
        return (short) u16(at);
    }

    private long u32(int at) {
        return ((long) u16(at) << 16) | u16(at + 2);
    }
}
