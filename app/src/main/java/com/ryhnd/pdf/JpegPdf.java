package com.ryhnd.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Penulis PDF kecil: satu foto JPEG per halaman A4, tanpa library tambahan.
 * Foto disimpan sebagai JPEG apa adanya supaya ukuran PDF tetap kecil.
 */
final class JpegPdf {
    private static final int A4_SHORT = 595;
    private static final int A4_LONG = 842;
    private static final float MARGIN = 20f;

    private final OutputStream out;
    /** Posisi byte tiap objek; indeks 0 = objek nomor 1. */
    private final List<Long> offsets = new ArrayList<>();
    private final List<Integer> pages = new ArrayList<>();
    private long position;

    JpegPdf(OutputStream out) throws IOException {
        this.out = out;
        offsets.add(0L); // objek 1: katalog, ditulis di finish()
        offsets.add(0L); // objek 2: daftar halaman, ditulis di finish()
        write("%PDF-1.4\n%âãÏÓ\n");
    }

    void addPage(byte[] jpeg, int width, int height) throws IOException {
        boolean landscape = width > height;
        int pageWidth = landscape ? A4_LONG : A4_SHORT;
        int pageHeight = landscape ? A4_SHORT : A4_LONG;

        float scale = Math.min((pageWidth - 2 * MARGIN) / width, (pageHeight - 2 * MARGIN) / height);
        float drawWidth = width * scale;
        float drawHeight = height * scale;
        float x = (pageWidth - drawWidth) / 2;
        float y = (pageHeight - drawHeight) / 2;

        int image = startObject();
        write("<< /Type /XObject /Subtype /Image /Width " + width + " /Height " + height
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length "
                + jpeg.length + " >>\nstream\n");
        write(jpeg);
        write("\nendstream\nendobj\n");

        String draw = String.format(Locale.US, "q %.2f 0 0 %.2f %.2f %.2f cm /Im0 Do Q",
                drawWidth, drawHeight, x, y);
        int content = startObject();
        write("<< /Length " + draw.length() + " >>\nstream\n" + draw + "\nendstream\nendobj\n");

        int page = startObject();
        write("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + pageWidth + " " + pageHeight + "]"
                + " /Resources << /XObject << /Im0 " + image + " 0 R >> >>"
                + " /Contents " + content + " 0 R >>\nendobj\n");
        pages.add(page);
    }

    void finish() throws IOException {
        offsets.set(0, position);
        write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        StringBuilder kids = new StringBuilder();
        for (int page : pages) {
            kids.append(page).append(" 0 R ");
        }
        offsets.set(1, position);
        write("2 0 obj\n<< /Type /Pages /Kids [ " + kids + "] /Count " + pages.size() + " >>\nendobj\n");

        long xref = position;
        int size = offsets.size() + 1;
        write("xref\n0 " + size + "\n0000000000 65535 f \n");
        for (long offset : offsets) {
            write(String.format(Locale.US, "%010d 00000 n \n", offset));
        }
        write("trailer\n<< /Size " + size + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
        out.flush();
    }

    private int startObject() throws IOException {
        offsets.add(position);
        int number = offsets.size();
        write(number + " 0 obj\n");
        return number;
    }

    private void write(String text) throws IOException {
        write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private void write(byte[] bytes) throws IOException {
        out.write(bytes);
        position += bytes.length;
    }
}
