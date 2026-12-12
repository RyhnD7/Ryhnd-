package com.ryhnd.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Deflater;

/** Penulis PDF kecil: halaman, gambar, dan font TrueType yang ditanam di dalam file. */
final class PdfWriter {
    private final OutputStream out;
    /** Posisi byte tiap objek; indeks 0 = objek nomor 1. */
    private final List<Long> offsets = new ArrayList<>();
    private final List<Integer> pages = new ArrayList<>();
    private final Map<TtfFont, int[]> fonts = new LinkedHashMap<>();
    private final int catalog;
    private final int pageTree;
    private final int fontList;
    private long position;

    PdfWriter(OutputStream out) throws IOException {
        this.out = out;
        write("%PDF-1.5\n%âãÏÓ\n");
        catalog = reserve();
        pageTree = reserve();
        fontList = reserve();
    }

    int pageCount() {
        return pages.size();
    }

    /** Nama font di dalam isi halaman (F1, F2, ...). */
    String font(TtfFont font) {
        int[] entry = fonts.get(font);
        if (entry == null) {
            entry = new int[] {fonts.size() + 1, reserve()};
            fonts.put(font, entry);
        }
        return "F" + entry[0];
    }

    /** Menyimpan gambar sekali; dipanggil di halaman dengan nama Im + nomornya. */
    int image(Picture picture) throws IOException {
        int id = reserve();
        stream(id, "/Type /XObject /Subtype /Image /Width " + picture.width + " /Height "
                + picture.height + " " + picture.dictionary, picture.data);
        return id;
    }

    void page(float width, float height, CharSequence content, Iterable<Integer> images)
            throws IOException {
        int contents = reserve();
        stream(contents, "/Filter /FlateDecode",
                deflate(content.toString().getBytes(StandardCharsets.ISO_8859_1)));
        StringBuilder used = new StringBuilder();
        for (int image : images) {
            used.append("/Im").append(image).append(' ').append(image).append(" 0 R ");
        }
        int page = reserve();
        begin(page);
        write("<< /Type /Page /Parent " + pageTree + " 0 R /MediaBox [0 0 " + number(width) + " "
                + number(height) + "] /Resources << /Font " + fontList + " 0 R /XObject << " + used
                + ">> >> /Contents " + contents + " 0 R >>");
        end();
        pages.add(page);
    }

    void finish() throws IOException {
        StringBuilder names = new StringBuilder("<< ");
        for (Map.Entry<TtfFont, int[]> entry : fonts.entrySet()) {
            writeFont(entry.getKey(), entry.getValue()[1]);
            names.append("/F").append(entry.getValue()[0]).append(' ')
                    .append(entry.getValue()[1]).append(" 0 R ");
        }
        begin(fontList);
        write(names + ">>");
        end();

        StringBuilder kids = new StringBuilder();
        for (int page : pages) {
            kids.append(page).append(" 0 R ");
        }
        begin(pageTree);
        write("<< /Type /Pages /Count " + pages.size() + " /Kids [ " + kids + "] >>");
        end();
        begin(catalog);
        write("<< /Type /Catalog /Pages " + pageTree + " 0 R >>");
        end();

        long xref = position;
        int size = offsets.size() + 1;
        write("xref\n0 " + size + "\n0000000000 65535 f \n");
        for (long offset : offsets) {
            write(String.format(Locale.US, "%010d 00000 n \n", offset));
        }
        write("trailer\n<< /Size " + size + " /Root " + catalog + " 0 R >>\nstartxref\n" + xref
                + "\n%%EOF\n");
        out.flush();
    }

    private void writeFont(TtfFont font, int id) throws IOException {
        int child = reserve();
        int descriptor = reserve();
        int file = reserve();
        int unicode = reserve();
        String base = "/" + font.name;

        begin(id);
        write("<< /Type /Font /Subtype /Type0 /BaseFont " + base + " /Encoding /Identity-H"
                + " /DescendantFonts [" + child + " 0 R] /ToUnicode " + unicode + " 0 R >>");
        end();

        StringBuilder widths = new StringBuilder();
        for (int glyph : font.used.keySet()) {
            widths.append(glyph).append(" [").append(font.width(glyph)).append("] ");
        }
        begin(child);
        write("<< /Type /Font /Subtype /CIDFontType2 /BaseFont " + base
                + " /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >>"
                + " /FontDescriptor " + descriptor + " 0 R /CIDToGIDMap /Identity /W [ " + widths + "] >>");
        end();

        begin(descriptor);
        write("<< /Type /FontDescriptor /FontName " + base + " /Flags 4 /FontBBox ["
                + font.scaled(font.box[0]) + " " + font.scaled(font.box[1]) + " "
                + font.scaled(font.box[2]) + " " + font.scaled(font.box[3]) + "] /ItalicAngle 0 /Ascent "
                + font.scaled(font.ascender) + " /Descent " + font.scaled(font.descender)
                + " /CapHeight " + font.scaled(font.ascender) + " /StemV 80 /FontFile2 " + file + " 0 R >>");
        end();

        stream(file, "/Length1 " + font.data.length + " /Filter /FlateDecode", deflate(font.data));

        // Peta glyph ke Unicode, supaya teks di PDF bisa dicari dan disalin.
        StringBuilder map = new StringBuilder("/CIDInit /ProcSet findresource begin\n12 dict begin\n"
                + "begincmap\n/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
                + "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
                + "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        List<Map.Entry<Integer, Integer>> entries = new ArrayList<>(font.used.entrySet());
        for (int from = 0; from < entries.size(); from += 100) {
            int to = Math.min(from + 100, entries.size());
            map.append(to - from).append(" beginbfchar\n");
            for (Map.Entry<Integer, Integer> entry : entries.subList(from, to)) {
                map.append(String.format("<%04X> <", entry.getKey()));
                for (char unit : Character.toChars(entry.getValue())) {
                    map.append(String.format("%04X", (int) unit));
                }
                map.append(">\n");
            }
            map.append("endbfchar\n");
        }
        map.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n");
        stream(unicode, "/Filter /FlateDecode",
                deflate(map.toString().getBytes(StandardCharsets.US_ASCII)));
    }

    static String number(float value) {
        return String.format(Locale.US, "%.2f", value);
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater();
        deflater.setInput(input);
        deflater.finish();
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            result.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return result.toByteArray();
    }

    private int reserve() {
        offsets.add(0L);
        return offsets.size();
    }

    private void begin(int id) throws IOException {
        offsets.set(id - 1, position);
        write(id + " 0 obj\n");
    }

    private void end() throws IOException {
        write("\nendobj\n");
    }

    private void stream(int id, String dictionary, byte[] data) throws IOException {
        begin(id);
        write("<< " + dictionary + " /Length " + data.length + " >>\nstream\n");
        write(data);
        write("\nendstream");
        end();
    }

    private void write(String text) throws IOException {
        write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private void write(byte[] bytes) throws IOException {
        out.write(bytes);
        position += bytes.length;
    }
}
