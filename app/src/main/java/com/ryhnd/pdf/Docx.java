package com.ryhnd.pdf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

/** Isi file DOCX: ukuran halaman, paragraf, gaya huruf, dan gambar. Semua ukuran dalam poin. */
final class Docx {
    static final int LEFT = 0;
    static final int CENTER = 1;
    static final int RIGHT = 2;
    static final int JUSTIFY = 3;

    static final class Style {
        String font = "Times New Roman";
        float size = 10;
        boolean bold;
        boolean italic;
        boolean underline;
        boolean hidden;
        int color;
        /** 1 = superscript, -1 = subscript. */
        int vertical;

        Style copy() {
            Style s = new Style();
            s.font = font;
            s.size = size;
            s.bold = bold;
            s.italic = italic;
            s.underline = underline;
            s.hidden = hidden;
            s.color = color;
            s.vertical = vertical;
            return s;
        }
    }

    static final class Image {
        byte[] data;
        float width;
        float height;
        /** Bagian yang dipotong di Word, sebagai pecahan 0..1. */
        float cropLeft;
        float cropTop;
        float cropRight;
        float cropBottom;
    }

    static final class Item {
        static final int TEXT = 0;
        static final int TAB = 1;
        static final int LINE_BREAK = 2;
        static final int PAGE_BREAK = 3;
        static final int IMAGE = 4;

        final int type;
        String text;
        Style style;
        Image image;

        Item(int type) {
            this.type = type;
        }
    }

    static final class Paragraph {
        final List<Item> items = new ArrayList<>();
        /** Gaya tanda paragraf; menentukan tinggi baris kosong. */
        Style mark;
        int align = LEFT;
        float before;
        float after;
        float line = 240;
        String lineRule = "auto";
        float indentLeft;
        float indentRight;
        float indentFirst;
        boolean keepNext;
        boolean pageBreakBefore;
        boolean widowControl;
        boolean sectionBreak;
    }

    float pageWidth = 595.3f;
    float pageHeight = 841.9f;
    float marginLeft = 72;
    float marginRight = 72;
    float marginTop = 72;
    float marginBottom = 72;
    final List<Paragraph> paragraphs = new ArrayList<>();
    int skippedImages;

    private final Map<String, byte[]> parts = new HashMap<>();
    private final Map<String, String> links = new HashMap<>();
    private final Map<String, Node> styles = new HashMap<>();
    private Node defaultRun;
    private Node defaultParagraph;
    private String defaultStyle;
    private String majorFont = "Calibri";
    private String minorFont = "Calibri";

    static Docx read(InputStream in) throws Exception {
        Docx docx = new Docx();
        docx.unzip(in);
        byte[] document = docx.parts.get("word/document.xml");
        if (document == null) {
            throw new IOException("File ini bukan DOCX");
        }
        docx.readRelations();
        docx.readTheme();
        docx.readStyles();
        Node body = parse(document).child("body");
        if (body == null) {
            throw new IOException("Isi DOCX tidak terbaca");
        }
        docx.readPageSetup(body.child("sectPr"));
        docx.readBlocks(body);
        return docx;
    }

    private void unzip(InputStream in) throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        byte[] buffer = new byte[65536];
        long total = 0;
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            if (!entry.getName().startsWith("word/")) {
                continue;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int read = zip.read(buffer); read > 0; read = zip.read(buffer)) {
                total += read;
                if (total > 250_000_000L) {
                    throw new IOException("DOCX terlalu besar");
                }
                bytes.write(buffer, 0, read);
            }
            parts.put(entry.getName(), bytes.toByteArray());
        }
    }

    private void readRelations() throws Exception {
        byte[] xml = parts.get("word/_rels/document.xml.rels");
        if (xml == null) {
            return;
        }
        for (Node link : parse(xml).children) {
            String target = link.get("Target");
            if (target != null && !"External".equals(link.get("TargetMode"))) {
                String path = target.startsWith("/") ? target.substring(1) : "word/" + target;
                links.put(link.get("Id"), path.replaceAll("[^/]+/\\.\\./", ""));
            }
        }
    }

    private void readTheme() throws Exception {
        byte[] xml = parts.get("word/theme/theme1.xml");
        if (xml == null) {
            return;
        }
        Node elements = parse(xml).child("themeElements");
        Node scheme = elements == null ? null : elements.child("fontScheme");
        if (scheme == null) {
            return;
        }
        majorFont = themeFont(scheme.child("majorFont"), majorFont);
        minorFont = themeFont(scheme.child("minorFont"), minorFont);
    }

    private static String themeFont(Node font, String fallback) {
        Node latin = font == null ? null : font.child("latin");
        String face = latin == null ? null : latin.get("typeface");
        return face == null || face.isEmpty() ? fallback : face;
    }

    private void readStyles() throws Exception {
        byte[] xml = parts.get("word/styles.xml");
        if (xml == null) {
            return;
        }
        for (Node node : parse(xml).children) {
            if (node.name.equals("docDefaults")) {
                Node run = node.child("rPrDefault");
                Node paragraph = node.child("pPrDefault");
                defaultRun = run == null ? null : run.child("rPr");
                defaultParagraph = paragraph == null ? null : paragraph.child("pPr");
            } else if (node.name.equals("style")) {
                styles.put(node.get("styleId"), node);
                if ("paragraph".equals(node.get("type")) && "1".equals(node.get("default"))) {
                    defaultStyle = node.get("styleId");
                }
            }
        }
    }

    /** Rantai gaya dari induk paling dasar sampai gaya itu sendiri. */
    private List<Node> chain(String id) {
        List<Node> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        while (id != null && styles.containsKey(id) && seen.add(id)) {
            Node style = styles.get(id);
            result.add(0, style);
            id = style.value("basedOn");
        }
        return result;
    }

    private void readPageSetup(Node section) {
        if (section == null) {
            return;
        }
        Node size = section.child("pgSz");
        if (size != null) {
            pageWidth = points(size.get("w"), pageWidth);
            pageHeight = points(size.get("h"), pageHeight);
        }
        Node margin = section.child("pgMar");
        if (margin != null) {
            marginLeft = points(margin.get("left"), marginLeft);
            marginRight = points(margin.get("right"), marginRight);
            marginTop = Math.abs(points(margin.get("top"), marginTop));
            marginBottom = Math.abs(points(margin.get("bottom"), marginBottom));
        }
    }

    private void readBlocks(Node parent) {
        for (Node node : parent.children) {
            switch (node.name) {
                case "p":
                    paragraphs.add(readParagraph(node));
                    break;
                case "tbl":
                case "tr":
                case "tc":
                case "sdt":
                case "sdtContent":
                case "customXml":
                case "ins":
                    readBlocks(node);
                    break;
                default:
                    break;
            }
        }
    }

    private Paragraph readParagraph(Node node) {
        Paragraph paragraph = new Paragraph();
        Node properties = node.child("pPr");
        String id = properties == null ? null : properties.value("pStyle");
        List<Node> chain = chain(id != null ? id : defaultStyle);

        applyParagraph(paragraph, defaultParagraph);
        Style base = new Style();
        applyRun(base, defaultRun);
        for (Node style : chain) {
            applyParagraph(paragraph, style.child("pPr"));
            applyRun(base, style.child("rPr"));
        }
        applyParagraph(paragraph, properties);

        paragraph.mark = base.copy();
        if (properties != null) {
            applyRun(paragraph.mark, properties.child("rPr"));
        }
        readContent(node, paragraph, base);
        return paragraph;
    }

    private void readContent(Node node, Paragraph paragraph, Style base) {
        for (Node child : node.children) {
            switch (child.name) {
                case "r":
                    Style style = base.copy();
                    Node properties = child.child("rPr");
                    if (properties != null) {
                        for (Node named : chain(properties.value("rStyle"))) {
                            applyRun(style, named.child("rPr"));
                        }
                        applyRun(style, properties);
                    }
                    if (!style.hidden) {
                        readRun(child, paragraph, style);
                    }
                    break;
                case "pPr":
                case "del":
                case "moveFrom":
                case "Fallback":
                    break;
                default:
                    readContent(child, paragraph, base);
                    break;
            }
        }
    }

    private void readRun(Node run, Paragraph paragraph, Style style) {
        for (Node child : run.children) {
            switch (child.name) {
                case "t":
                    addText(paragraph, child.text, style);
                    break;
                case "noBreakHyphen":
                    addText(paragraph, "-", style);
                    break;
                case "tab":
                    addItem(paragraph, Item.TAB, style);
                    break;
                case "cr":
                    addItem(paragraph, Item.LINE_BREAK, style);
                    break;
                case "br":
                    String type = child.get("type");
                    if ("page".equals(type)) {
                        addItem(paragraph, Item.PAGE_BREAK, style);
                    } else if (!"column".equals(type)) {
                        addItem(paragraph, Item.LINE_BREAK, style);
                    }
                    break;
                case "drawing":
                    readDrawing(child, paragraph);
                    break;
                case "AlternateContent":
                case "Choice":
                    readRun(child, paragraph, style);
                    break;
                default:
                    break;
            }
        }
    }

    private void addText(Paragraph paragraph, String text, Style style) {
        if (text != null && !text.isEmpty()) {
            Item item = addItem(paragraph, Item.TEXT, style);
            item.text = text;
        }
    }

    private static Item addItem(Paragraph paragraph, int type, Style style) {
        Item item = new Item(type);
        item.style = style;
        paragraph.items.add(item);
        return item;
    }

    private void readDrawing(Node drawing, Paragraph paragraph) {
        for (Node box : drawing.children) {
            Node extent = box.child("extent");
            Node blip = box.find("blip");
            if (extent == null || blip == null) {
                continue;
            }
            byte[] data = parts.get(links.get(blip.get("embed")));
            if (data == null) {
                skippedImages++;
                continue;
            }
            Image image = new Image();
            image.data = data;
            image.width = number(extent.get("cx"), 0) / 12700f;
            image.height = number(extent.get("cy"), 0) / 12700f;
            Node crop = box.find("srcRect");
            if (crop != null) {
                image.cropLeft = number(crop.get("l"), 0) / 100000f;
                image.cropTop = number(crop.get("t"), 0) / 100000f;
                image.cropRight = number(crop.get("r"), 0) / 100000f;
                image.cropBottom = number(crop.get("b"), 0) / 100000f;
            }
            addItem(paragraph, Item.IMAGE, null).image = image;
        }
    }

    private void applyParagraph(Paragraph paragraph, Node properties) {
        if (properties == null) {
            return;
        }
        for (Node node : properties.children) {
            switch (node.name) {
                case "jc":
                    String value = String.valueOf(node.get("val"));
                    paragraph.align = value.equals("center") ? CENTER
                            : value.equals("right") || value.equals("end") ? RIGHT
                            : value.equals("both") || value.equals("distribute") ? JUSTIFY : LEFT;
                    break;
                case "spacing":
                    paragraph.before = points(node.get("before"), paragraph.before);
                    paragraph.after = points(node.get("after"), paragraph.after);
                    if (node.get("line") != null) {
                        paragraph.line = number(node.get("line"), 240);
                        paragraph.lineRule = node.get("lineRule") == null ? "auto" : node.get("lineRule");
                    }
                    break;
                case "ind":
                    String left = node.get("left") != null ? node.get("left") : node.get("start");
                    String right = node.get("right") != null ? node.get("right") : node.get("end");
                    paragraph.indentLeft = points(left, paragraph.indentLeft);
                    paragraph.indentRight = points(right, paragraph.indentRight);
                    paragraph.indentFirst = points(node.get("firstLine"), paragraph.indentFirst);
                    if (node.get("hanging") != null) {
                        paragraph.indentFirst = -points(node.get("hanging"), 0);
                    }
                    break;
                case "keepNext":
                    paragraph.keepNext = on(node);
                    break;
                case "pageBreakBefore":
                    paragraph.pageBreakBefore = on(node);
                    break;
                case "widowControl":
                    paragraph.widowControl = on(node);
                    break;
                case "sectPr":
                    paragraph.sectionBreak = true;
                    break;
                default:
                    break;
            }
        }
    }

    private void applyRun(Style style, Node properties) {
        if (properties == null) {
            return;
        }
        for (Node node : properties.children) {
            switch (node.name) {
                case "rFonts":
                    String theme = node.get("asciiTheme");
                    String font = node.get("ascii") != null ? node.get("ascii") : node.get("hAnsi");
                    if (theme != null) {
                        font = theme.startsWith("major") ? majorFont : minorFont;
                    }
                    if (font != null) {
                        style.font = font;
                    }
                    break;
                case "sz":
                    style.size = number(node.get("val"), style.size * 2) / 2f;
                    break;
                case "b":
                    style.bold = on(node);
                    break;
                case "i":
                    style.italic = on(node);
                    break;
                case "u":
                    style.underline = on(node);
                    break;
                case "vanish":
                    style.hidden = on(node);
                    break;
                case "color":
                    String color = node.get("val");
                    if (color != null && color.matches("[0-9A-Fa-f]{6}")) {
                        style.color = Integer.parseInt(color, 16);
                    } else {
                        style.color = 0;
                    }
                    break;
                case "vertAlign":
                    String align = node.get("val");
                    style.vertical = "superscript".equals(align) ? 1 : "subscript".equals(align) ? -1 : 0;
                    break;
                default:
                    break;
            }
        }
    }

    private static boolean on(Node node) {
        String value = node.get("val");
        return value == null || !(value.equals("0") || value.equals("false")
                || value.equals("off") || value.equals("none"));
    }

    private static float number(String value, float fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Ukuran Word dalam twip (1/20 poin). */
    private static float points(String twips, float fallback) {
        float value = number(twips, Float.NaN);
        return Float.isNaN(value) ? fallback : value / 20f;
    }

    /** Pohon XML ringkas; nama dan atribut tanpa awalan namespace. */
    private static final class Node {
        final String name;
        final Map<String, String> attributes = new HashMap<>(4);
        final List<Node> children = new ArrayList<>(0);
        String text;

        Node(String name) {
            this.name = name;
        }

        String get(String attribute) {
            return attributes.get(attribute);
        }

        Node child(String childName) {
            for (Node node : children) {
                if (node.name.equals(childName)) {
                    return node;
                }
            }
            return null;
        }

        String value(String childName) {
            Node node = child(childName);
            return node == null ? null : node.get("val");
        }

        Node find(String descendant) {
            for (Node node : children) {
                if (node.name.equals(descendant)) {
                    return node;
                }
                Node inner = node.find(descendant);
                if (inner != null) {
                    return inner;
                }
            }
            return null;
        }
    }

    private static Node parse(byte[] xml) throws Exception {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        final Node root = new Node("root");
        factory.newSAXParser().parse(new ByteArrayInputStream(xml), new DefaultHandler() {
            private final ArrayDeque<Node> stack = new ArrayDeque<>();
            private final StringBuilder text = new StringBuilder();

            @Override
            public void startElement(String uri, String localName, String qName, Attributes attributes) {
                Node node = new Node(localName);
                for (int i = 0; i < attributes.getLength(); i++) {
                    node.attributes.put(attributes.getLocalName(i), attributes.getValue(i));
                }
                (stack.isEmpty() ? root : stack.peek()).children.add(node);
                stack.push(node);
                text.setLength(0);
            }

            @Override
            public void characters(char[] chars, int start, int length) {
                text.append(chars, start, length);
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                Node node = stack.pop();
                if (node.name.equals("t")) {
                    node.text = text.toString();
                }
                text.setLength(0);
            }
        });
        if (root.children.isEmpty()) {
            throw new IOException("XML kosong di dalam DOCX");
        }
        return root.children.get(0);
    }
}
