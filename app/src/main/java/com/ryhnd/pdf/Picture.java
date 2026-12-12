package com.ryhnd.pdf;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Gambar JPEG atau PNG yang bisa ditempel ke PDF apa adanya, tanpa menurunkan kualitas. */
final class Picture {
    final int width;
    final int height;
    /** Bagian kamus gambar PDF: ruang warna dan cara membuka datanya. */
    final String dictionary;
    final byte[] data;

    private Picture(int width, int height, String dictionary, byte[] data) {
        this.width = width;
        this.height = height;
        this.dictionary = dictionary;
        this.data = data;
    }

    /** Mengembalikan null kalau gambarnya harus dikonversi dulu. */
    static Picture read(byte[] bytes) {
        if (bytes == null || bytes.length < 32) {
            return null;
        }
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            return jpeg(bytes);
        }
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return png(bytes);
        }
        return null;
    }

    private static Picture jpeg(byte[] b) {
        int at = 2;
        while (at + 9 < b.length) {
            if ((b[at] & 0xFF) != 0xFF) {
                at++;
                continue;
            }
            int marker = b[at + 1] & 0xFF;
            if (marker == 0xFF) {
                at++;
                continue;
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                at += 2;
                continue;
            }
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                int bits = b[at + 4] & 0xFF;
                int height = u16(b, at + 5);
                int width = u16(b, at + 7);
                int components = b[at + 9] & 0xFF;
                if (bits != 8 || (components != 1 && components != 3) || width == 0 || height == 0) {
                    return null;
                }
                String space = components == 1 ? "/DeviceGray" : "/DeviceRGB";
                return new Picture(width, height,
                        "/ColorSpace " + space + " /BitsPerComponent 8 /Filter /DCTDecode", b);
            }
            at += 2 + u16(b, at + 2);
        }
        return null;
    }

    private static Picture png(byte[] b) {
        int width = 0;
        int height = 0;
        int depth = 0;
        int type = -1;
        byte[] palette = null;
        ByteArrayOutputStream pixels = new ByteArrayOutputStream();
        int at = 8;
        while (at + 8 <= b.length) {
            int length = (u16(b, at) << 16) | u16(b, at + 2);
            String name = new String(b, at + 4, 4, StandardCharsets.US_ASCII);
            int start = at + 8;
            if (length < 0 || start + length > b.length) {
                return null;
            }
            if (name.equals("IHDR")) {
                width = (u16(b, start) << 16) | u16(b, start + 2);
                height = (u16(b, start + 4) << 16) | u16(b, start + 6);
                depth = b[start + 8];
                type = b[start + 9];
                if (b[start + 12] != 0) {
                    return null; // interlace
                }
            } else if (name.equals("PLTE")) {
                palette = new byte[length];
                System.arraycopy(b, start, palette, 0, length);
            } else if (name.equals("tRNS")) {
                return null; // ada transparansi
            } else if (name.equals("IDAT")) {
                pixels.write(b, start, length);
            } else if (name.equals("IEND")) {
                break;
            }
            at = start + length + 4;
        }

        int colors;
        String space;
        if (type == 0 && depth == 8) {
            colors = 1;
            space = "/DeviceGray";
        } else if (type == 2 && depth == 8) {
            colors = 3;
            space = "/DeviceRGB";
        } else if (type == 3 && depth <= 8 && palette != null) {
            colors = 1;
            StringBuilder hex = new StringBuilder();
            for (byte value : palette) {
                hex.append(String.format("%02X", value & 0xFF));
            }
            space = "[/Indexed /DeviceRGB " + (palette.length / 3 - 1) + " <" + hex + ">]";
        } else {
            return null;
        }
        String dictionary = "/ColorSpace " + space + " /BitsPerComponent " + depth
                + " /Filter /FlateDecode /DecodeParms << /Predictor 15 /Colors " + colors
                + " /BitsPerComponent " + depth + " /Columns " + width + " >>";
        return new Picture(width, height, dictionary, pixels.toByteArray());
    }

    private static int u16(byte[] b, int at) {
        return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }
}
