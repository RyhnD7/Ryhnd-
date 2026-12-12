package com.ryhnd.pdf;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * DOCX jadi PDF "rapih": teks disusun per halaman seperti di Word, lalu tiap gambar besar
 * diberi satu halaman sendiri, penuh sampai tepi tanpa margin.
 */
final class Converter {
    interface Assets {
        byte[] font(String file) throws IOException;
    }

    /** Dipakai untuk gambar yang tidak bisa ditempel langsung (transparan, GIF, dll). */
    interface ImageConverter {
        byte[] toJpeg(byte[] original);
    }

    interface Progress {
        void step(String message);
    }

    static final class Report {
        int pages;
        int fullImages;
        int missingCharacters;
        int skippedImages;
    }

    private static final class Face {
        TtfFont font;
        float ascent;
        float height;
        boolean fakeBold;
    }

    /** Potongan teks dengan satu font dan satu gaya. */
    private static final class Piece {
        TtfFont font;
        Docx.Style style;
        boolean fakeBold;
        float size;
        float width;
        final StringBuilder glyphs = new StringBuilder();

        Piece copy() {
            Piece piece = new Piece();
            piece.font = font;
            piece.style = style;
            piece.fakeBold = fakeBold;
            piece.size = size;
            return piece;
        }
    }

    private static final class Word {
        final List<Piece> pieces = new ArrayList<>(1);
        boolean space;
        boolean closed;
        int spaces;
        float width;
        float ascent;
        float height;
    }

    private static final class Line {
        final List<Word> words = new ArrayList<>();
        Docx.Image image;
        Docx.Paragraph paragraph;
        boolean first;
        boolean justify;
        boolean breakAfter;
        float height;
        float ascent;
    }

    private static final float DEFAULT_TAB = 36;
    private static final float EPSILON = 0.5f;

    private final Docx docx;
    private final Assets assets;
    private final ImageConverter imageConverter;
    private final Map<String, TtfFont> fonts = new HashMap<>();
    private final Map<byte[], Picture> pictures = new HashMap<>();
    private final Map<byte[], Integer> imageIds = new HashMap<>();
    private final Map<Docx.Style, Face> faces = new IdentityHashMap<>();
    private final Report report = new Report();
    private final float textWidth;
    private final float textHeight;

    private Converter(Docx docx, Assets assets, ImageConverter imageConverter) {
        this.docx = docx;
        this.assets = assets;
        this.imageConverter = imageConverter;
        textWidth = docx.pageWidth - docx.marginLeft - docx.marginRight;
        textHeight = docx.pageHeight - docx.marginTop - docx.marginBottom;
    }

    static Report convert(InputStream in, OutputStream out, Assets assets,
            ImageConverter imageConverter, Progress progress) throws Exception {
        progress.step("Baca dokumen...");
        Converter converter = new Converter(Docx.read(in), assets, imageConverter);
        progress.step("Susun halaman...");
        List<List<Line>> pages = converter.paginate();

        PdfWriter pdf = new PdfWriter(out);
        for (int i = 0; i < pages.size(); i++) {
            if (i % 25 == 0) {
                progress.step("Nulis halaman " + (i + 1) + " dari " + pages.size() + "...");
            }
            converter.emit(pdf, pages.get(i));
        }
        converter.report.pages = pdf.pageCount();
        converter.report.skippedImages += converter.docx.skippedImages;
        pdf.finish();
        return converter.report;
    }

    // ---- Susun baris dan halaman seperti dokumen aslinya ----

    private List<List<Line>> paginate() throws IOException {
        List<List<Line>> laid = new ArrayList<>(docx.paragraphs.size());
        for (Docx.Paragraph paragraph : docx.paragraphs) {
            laid.add(breakLines(paragraph));
        }

        List<List<Line>> pages = new ArrayList<>();
        List<Line> page = new ArrayList<>();
        float y = 0;
        for (int i = 0; i < laid.size(); i++) {
            Docx.Paragraph paragraph = docx.paragraphs.get(i);
            List<Line> lines = laid.get(i);
            if (!page.isEmpty() && paragraph.pageBreakBefore) {
                pages.add(page);
                page = new ArrayList<>();
                y = 0;
            }
            if (!page.isEmpty()) {
                y += paragraph.before;
            }

            // Judul tidak boleh tertinggal sendirian di bawah halaman.
            if (paragraph.keepNext && !page.isEmpty()) {
                float needed = paragraph.after;
                int next = i;
                while (next < laid.size() && docx.paragraphs.get(next).keepNext) {
                    for (Line line : laid.get(next)) {
                        needed += line.height;
                    }
                    next++;
                }
                if (next < laid.size()) {
                    needed += laid.get(next).get(0).height;
                }
                if (y + needed > textHeight + EPSILON && needed <= textHeight) {
                    pages.add(page);
                    page = new ArrayList<>();
                    y = 0;
                }
            }

            int splitAt = -1;
            if (paragraph.widowControl && lines.size() > 1) {
                int fit = 0;
                float used = y;
                while (fit < lines.size() && used + lines.get(fit).height <= textHeight + EPSILON) {
                    used += lines.get(fit++).height;
                }
                if (fit < lines.size()) {
                    if (lines.size() - fit == 1) {
                        fit--;
                    }
                    splitAt = fit < 2 ? 0 : fit;
                }
            }

            for (int n = 0; n < lines.size(); n++) {
                Line line = lines.get(n);
                if (!page.isEmpty() && (n == splitAt || y + line.height > textHeight + EPSILON)) {
                    pages.add(page);
                    page = new ArrayList<>();
                    y = 0;
                }
                page.add(line);
                y += line.height;
                if (line.breakAfter) {
                    pages.add(page);
                    page = new ArrayList<>();
                    y = 0;
                }
            }
            y += paragraph.after;
            if (paragraph.sectionBreak && !page.isEmpty()) {
                pages.add(page);
                page = new ArrayList<>();
                y = 0;
            }
        }
        if (!page.isEmpty()) {
            pages.add(page);
        }
        // Halaman kosong di ekor dokumen dibuang.
        while (!pages.isEmpty() && isBlank(pages.get(pages.size() - 1))) {
            pages.remove(pages.size() - 1);
        }
        return pages;
    }

    private static boolean isBlank(List<Line> lines) {
        for (Line line : lines) {
            if (line.image != null) {
                return false;
            }
            for (Word word : line.words) {
                if (!word.space) {
                    return false;
                }
            }
        }
        return true;
    }

    private List<Line> breakLines(Docx.Paragraph paragraph) throws IOException {
        LineBuilder builder = new LineBuilder(paragraph);
        Word word = null;
        for (Docx.Item item : paragraph.items) {
            if (item.type == Docx.Item.TEXT) {
                String text = item.text;
                for (int at = 0; at < text.length(); at += Character.charCount(text.codePointAt(at))) {
                    int c = text.codePointAt(at);
                    if (c == 0x00AD || (c >= 0x200B && c <= 0x200D) || c == 0xFEFF
                            || (c >= 0xFE00 && c <= 0xFE0F)) {
                        continue; // karakter tak kelihatan
                    }
                    boolean space = c == ' ' || c == '\t' || c == 0x3000;
                    boolean wide = c >= 0x2E80 && !space; // huruf CJK boleh dipotong di mana saja
                    if (word != null && (word.space != space || word.closed || wide)) {
                        builder.add(word);
                        word = null;
                    }
                    if (word == null) {
                        word = new Word();
                        word.space = space;
                    }
                    append(word, c, item.style);
                    if (wide || c == '-' || c == 0x2010 || c == 0x2013 || c == 0x2014 || c == '/') {
                        word.closed = true;
                    }
                }
                continue;
            }

            if (word != null) {
                builder.add(word);
                word = null;
            }
            if (item.type == Docx.Item.TAB) {
                Word tab = new Word();
                tab.space = true;
                tab.width = DEFAULT_TAB - (builder.x % DEFAULT_TAB);
                builder.add(tab);
            } else if (item.type == Docx.Item.IMAGE) {
                if (!builder.line.words.isEmpty()) {
                    builder.next();
                }
                builder.line.image = item.image;
                builder.next();
            } else {
                builder.line.breakAfter = item.type == Docx.Item.PAGE_BREAK;
                builder.next();
            }
        }
        if (word != null) {
            builder.add(word);
        }

        List<Line> lines = builder.lines;
        boolean trailingEmpty = builder.line.words.isEmpty() && !lines.isEmpty()
                && lines.get(lines.size() - 1).image != null;
        if (!trailingEmpty) {
            lines.add(builder.line);
        }
        for (int i = 0; i < lines.size(); i++) {
            measure(lines.get(i), i == lines.size() - 1);
        }
        return lines;
    }

    /** Menyusun kata-kata satu paragraf jadi baris. */
    private final class LineBuilder {
        final Docx.Paragraph paragraph;
        final List<Line> lines = new ArrayList<>(1);
        Line line;
        float x;

        LineBuilder(Docx.Paragraph paragraph) {
            this.paragraph = paragraph;
            line = newLine(true);
        }

        private Line newLine(boolean first) {
            Line result = new Line();
            result.paragraph = paragraph;
            result.first = first;
            return result;
        }

        private float limit() {
            return textWidth - paragraph.indentLeft - paragraph.indentRight
                    - (line.first ? paragraph.indentFirst : 0);
        }

        void add(Word word) {
            if (!word.space && x + word.width > limit() + 0.01f) {
                if (hasText(line)) {
                    line.justify = true;
                    next();
                }
                // Satu kata yang lebih lebar dari halaman dipotong per huruf.
                while (word.width > limit() + 0.01f) {
                    Word rest = split(word, limit());
                    if (rest == null) {
                        break;
                    }
                    line.words.add(word);
                    next();
                    word = rest;
                }
            }
            line.words.add(word);
            x += word.width;
        }

        void next() {
            lines.add(line);
            line = newLine(false);
            x = 0;
        }
    }

    /** Memendekkan kata sampai muat di {@code limit}; sisanya dikembalikan sebagai kata baru. */
    private static Word split(Word word, float limit) {
        Word rest = new Word();
        rest.ascent = word.ascent;
        rest.height = word.height;
        float width = 0;
        int kept = 0;
        List<Piece> pieces = new ArrayList<>(word.pieces);
        word.pieces.clear();
        for (Piece piece : pieces) {
            Piece head = piece.copy();
            Piece tail = piece.copy();
            for (int at = 0; at < piece.glyphs.length(); at += 4) {
                String glyph = piece.glyphs.substring(at, at + 4);
                float advance = piece.font.width(Integer.parseInt(glyph, 16)) * piece.size / 1000f;
                boolean fits = rest.width == 0 && (kept == 0 || width + advance <= limit);
                Piece target = fits ? head : tail;
                target.glyphs.append(glyph);
                target.width += advance;
                if (fits) {
                    width += advance;
                    kept++;
                } else {
                    rest.width += advance;
                }
            }
            if (head.glyphs.length() > 0) {
                word.pieces.add(head);
            }
            if (tail.glyphs.length() > 0) {
                rest.pieces.add(tail);
            }
        }
        word.width = width;
        return rest.pieces.isEmpty() ? null : rest;
    }

    private static boolean hasText(Line line) {
        for (Word word : line.words) {
            if (!word.space) {
                return true;
            }
        }
        return false;
    }

    private void append(Word word, int c, Docx.Style style) throws IOException {
        Face face = face(style);
        TtfFont font = face.font;
        int code = c == '\t' || c == 0x3000 ? ' ' : c;
        int glyph = font.glyph(code);
        if (glyph == 0 && code == 0x00A0) {
            glyph = font.glyph(' ');
        }
        boolean fakeBold = face.fakeBold;
        if (glyph == 0) {
            TtfFont symbols = font("DejaVuSans");
            glyph = symbols.glyph(code);
            if (glyph != 0) {
                font = symbols;
                fakeBold = style.bold;
            } else {
                report.missingCharacters++;
                code = '?';
                glyph = font.glyph(code);
            }
        }
        font.used.put(glyph, code);

        float size = style.vertical == 0 ? style.size : style.size * 0.65f;
        Piece piece = word.pieces.isEmpty() ? null : word.pieces.get(word.pieces.size() - 1);
        if (piece == null || piece.font != font || piece.style != style) {
            piece = new Piece();
            piece.font = font;
            piece.style = style;
            piece.size = size;
            piece.fakeBold = fakeBold;
            word.pieces.add(piece);
        }
        float width = font.width(glyph) * size / 1000f;
        for (int shift = 12; shift >= 0; shift -= 4) {
            piece.glyphs.append(Character.toUpperCase(Character.forDigit((glyph >> shift) & 15, 16)));
        }
        piece.width += width;
        word.width += width;
        word.spaces += word.space ? 1 : 0;
        word.ascent = Math.max(word.ascent, face.ascent * style.size);
        word.height = Math.max(word.height, face.height * style.size);
    }

    private Face face(Docx.Style style) throws IOException {
        Face face = faces.get(style);
        if (face == null) {
            face = newFace(style);
            faces.put(style, face);
        }
        return face;
    }

    private Face newFace(Docx.Style style) throws IOException {
        String name = style.font.toLowerCase(Locale.ROOT);
        Face face = new Face();
        if (name.contains("comic")) {
            face.font = font(style.bold ? "ComicRelief-Bold" : "ComicRelief-Regular");
            face.ascent = 1.102f;
            face.height = 1.3936f;
        } else if (name.contains("times") || name.contains("gungsuh") || name.contains("batang")
                || name.contains("cambria") || name.contains("georgia") || name.contains("garamond")
                || name.contains("antiqua") || name.contains("palatino")
                || (name.contains("serif") && !name.contains("sans"))) {
            face.font = font("LiberationSerif-Regular");
            face.ascent = 0.933f;
            face.height = 1.149f;
            face.fakeBold = style.bold;
        } else {
            face.font = font("LiberationSans-Regular");
            face.ascent = 0.938f;
            face.height = 1.150f;
            face.fakeBold = style.bold;
        }
        return face;
    }

    private TtfFont font(String name) throws IOException {
        TtfFont font = fonts.get(name);
        if (font == null) {
            font = new TtfFont(name, assets.font(name + ".ttf"));
            fonts.put(name, font);
        }
        return font;
    }

    private void measure(Line line, boolean last) throws IOException {
        Docx.Paragraph paragraph = line.paragraph;
        if (last) {
            line.justify = false;
        }
        float height = 0;
        if (line.image != null) {
            height = line.image.height;
        } else {
            for (Word word : line.words) {
                line.ascent = Math.max(line.ascent, word.ascent);
                height = Math.max(height, word.height);
            }
            if (height == 0) {
                Face face = face(paragraph.mark);
                line.ascent = face.ascent * paragraph.mark.size;
                height = face.height * paragraph.mark.size;
            }
        }
        if (line.image != null) {
            line.height = height; // spasi baris tidak ikut meregangkan gambar
        } else if (paragraph.lineRule.equals("exact")) {
            line.height = paragraph.line / 20f;
        } else if (paragraph.lineRule.equals("atLeast")) {
            line.height = Math.max(height, paragraph.line / 20f);
        } else {
            line.height = height * paragraph.line / 240f;
        }
    }

    // ---- Tulis PDF ----

    /**
     * Gambar yang di dokumen sudah selebar (atau setinggi) area tulisan dibuat satu halaman penuh.
     * Gambar kecil, misalnya QR atau logo, tetap di tempatnya bersama teks.
     */
    private boolean isFullPage(Docx.Image image) {
        return image.width >= textWidth * 0.9f || image.height >= textHeight * 0.9f;
    }

    private void emit(PdfWriter pdf, List<Line> page) throws IOException {
        List<Line> text = new ArrayList<>();
        boolean split = false;
        for (Line line : page) {
            if (line.image != null && isFullPage(line.image)) {
                if (!isBlank(text)) {
                    textPage(pdf, text);
                }
                text.clear();
                imagePage(pdf, line.image);
                split = true;
            } else {
                text.add(line);
            }
        }
        if (!split || !isBlank(text)) {
            textPage(pdf, text);
        }
    }

    private Picture picture(Docx.Image image) {
        if (!pictures.containsKey(image.data)) {
            Picture picture = Picture.read(image.data);
            if (picture == null && imageConverter != null) {
                picture = Picture.read(imageConverter.toJpeg(image.data));
            }
            if (picture == null) {
                report.skippedImages++;
            }
            pictures.put(image.data, picture);
        }
        return pictures.get(image.data);
    }

    private int imageId(PdfWriter pdf, Docx.Image image, Picture picture) throws IOException {
        Integer id = imageIds.get(image.data);
        if (id == null) {
            id = pdf.image(picture);
            imageIds.put(image.data, id);
        }
        return id;
    }

    private void imagePage(PdfWriter pdf, Docx.Image image) throws IOException {
        Picture picture = picture(image);
        if (picture == null) {
            return;
        }
        fullPage(pdf, imageId(pdf, image, picture), picture, docx.pageWidth,
                image.cropLeft, image.cropTop, image.cropRight, image.cropBottom);
        report.fullImages++;
    }

    /** Satu halaman berisi satu gambar penuh; tinggi halaman mengikuti bentuk gambarnya. */
    static void fullPage(PdfWriter pdf, int id, Picture picture, float pageWidth,
            float left, float top, float right, float bottom) throws IOException {
        float visibleWidth = Math.max(0.05f, 1 - left - right);
        float visibleHeight = Math.max(0.05f, 1 - top - bottom);
        float pageHeight = pageWidth * (picture.height * visibleHeight) / (picture.width * visibleWidth);
        float width = pageWidth / visibleWidth;
        float height = pageHeight / visibleHeight;
        String content = "q " + PdfWriter.number(width) + " 0 0 " + PdfWriter.number(height) + " "
                + PdfWriter.number(-left * width) + " " + PdfWriter.number(-bottom * height)
                + " cm /Im" + id + " Do Q";
        pdf.page(pageWidth, pageHeight, content, Collections.singletonList(id));
    }

    private void textPage(PdfWriter pdf, List<Line> lines) throws IOException {
        StringBuilder content = new StringBuilder();
        Set<Integer> images = new LinkedHashSet<>();
        float y = docx.marginTop;
        for (Line line : lines) {
            if (line.image != null) {
                Picture picture = picture(line.image);
                if (picture != null) {
                    int id = imageId(pdf, line.image, picture);
                    images.add(id);
                    float x = docx.marginLeft + offset(line, line.image.width);
                    content.append("q ").append(PdfWriter.number(line.image.width)).append(" 0 0 ")
                            .append(PdfWriter.number(line.image.height)).append(' ')
                            .append(PdfWriter.number(x)).append(' ')
                            .append(PdfWriter.number(docx.pageHeight - y - line.image.height))
                            .append(" cm /Im").append(id).append(" Do Q\n");
                }
            } else {
                drawLine(pdf, content, line, docx.pageHeight - y - line.ascent);
            }
            y += line.height;
        }
        pdf.page(docx.pageWidth, docx.pageHeight, content, images);
    }

    private float offset(Line line, float width) {
        Docx.Paragraph paragraph = line.paragraph;
        float indent = paragraph.indentLeft + (line.first ? paragraph.indentFirst : 0);
        float free = textWidth - indent - paragraph.indentRight - width;
        if (paragraph.align == Docx.CENTER) {
            return indent + free / 2;
        }
        return paragraph.align == Docx.RIGHT ? indent + free : indent;
    }

    private void drawLine(PdfWriter pdf, StringBuilder content, Line line, float baseline) {
        int end = line.words.size();
        while (end > 0 && line.words.get(end - 1).space) {
            end--;
        }
        float width = 0;
        int spaces = 0;
        for (int i = 0; i < end; i++) {
            width += line.words.get(i).width;
            spaces += line.words.get(i).spaces;
        }
        float x = docx.marginLeft + offset(line, width);
        float extra = 0;
        if (line.paragraph.align == Docx.JUSTIFY && line.justify && spaces > 0) {
            float indent = line.paragraph.indentLeft + (line.first ? line.paragraph.indentFirst : 0);
            extra = (textWidth - indent - line.paragraph.indentRight - width) / spaces;
        }

        // Potongan bersebelahan dengan gaya sama digabung jadi satu perintah teks.
        Piece style = null;
        StringBuilder glyphs = new StringBuilder();
        float start = x;
        for (int i = 0; i < end; i++) {
            Word word = line.words.get(i);
            if (word.pieces.isEmpty()) { // tab
                flush(pdf, content, style, glyphs, start, x, baseline);
                x += word.width;
                start = x;
                continue;
            }
            for (Piece piece : word.pieces) {
                if (style != null && glyphs.length() > 0
                        && (piece.font != style.font || piece.style != style.style)) {
                    flush(pdf, content, style, glyphs, start, x, baseline);
                    start = x;
                }
                style = piece;
                glyphs.append(piece.glyphs);
                x += piece.width;
            }
            if (word.space && extra != 0) {
                flush(pdf, content, style, glyphs, start, x, baseline);
                x += extra * word.spaces;
                start = x;
            }
        }
        flush(pdf, content, style, glyphs, start, x, baseline);
    }

    private void flush(PdfWriter pdf, StringBuilder content, Piece piece, StringBuilder glyphs,
            float start, float stop, float baseline) {
        if (piece == null || glyphs.length() == 0) {
            return;
        }
        Docx.Style style = piece.style;
        float y = baseline;
        if (style.vertical != 0) {
            y += style.size * (style.vertical > 0 ? 0.33f : -0.1f);
        }
        String color = PdfWriter.number(((style.color >> 16) & 255) / 255f) + " "
                + PdfWriter.number(((style.color >> 8) & 255) / 255f) + " "
                + PdfWriter.number((style.color & 255) / 255f);
        content.append(color).append(" rg ");
        if (piece.fakeBold) {
            content.append(color).append(" RG ").append(PdfWriter.number(piece.size * 0.03f)).append(" w ");
        }
        content.append("BT /").append(pdf.font(piece.font)).append(' ')
                .append(PdfWriter.number(piece.size)).append(" Tf ")
                .append(piece.fakeBold ? "2 Tr " : "0 Tr ")
                .append(style.italic ? "1 0 0.21 1 " : "1 0 0 1 ")
                .append(PdfWriter.number(start)).append(' ').append(PdfWriter.number(y))
                .append(" Tm <").append(glyphs).append("> Tj ET\n");
        if (style.underline) {
            content.append(PdfWriter.number(start)).append(' ')
                    .append(PdfWriter.number(y - piece.size * 0.12f)).append(' ')
                    .append(PdfWriter.number(stop - start)).append(' ')
                    .append(PdfWriter.number(piece.size * 0.05f)).append(" re f\n");
        }
        glyphs.setLength(0);
    }
}
