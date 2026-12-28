package cn.icla.parser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX extraction from word/document.xml: every w:p is numbered (1-based) in document order,
 * text comes from w:t / w:tab / w:br, heading levels are derived from paragraph styles
 * (w:pStyle + styles.xml, w:outlineLvl) and maintained as a heading path stack.
 */
final class DocxTextExtractor {
    private static final Pattern HEADING_NAME = Pattern.compile("^(?:heading|标题)\\s*([1-9])$");
    private static final Pattern TRAILING_DIGIT = Pattern.compile("([1-9])$");

    private record StyleInfo(String name, Integer outlineLvl) {}

    private DocxTextExtractor() {}

    static ExtractedDocument extract(byte[] bytes, long maxUncompressed) {
        ZipSupport.Scan scan = ZipSupport.scan(bytes, maxUncompressed,
                name -> name.equals("word/document.xml") || name.equals("word/styles.xml"));
        byte[] documentXml = scan.bytes("word/document.xml");
        if (documentXml == null) throw ParserException.parseFailed("missing word/document.xml");
        Map<String, StyleInfo> styles = parseStyles(scan.bytes("word/styles.xml"));

        Document xml = XmlSupport.parse(documentXml);
        Element root = xml.getDocumentElement();
        Element body = XmlSupport.firstChild(root, XmlSupport.W, "body");
        if (body == null) body = root;

        List<Element> paragraphs = XmlSupport.descendants(body, XmlSupport.W, "p");
        List<ParsedBlock> blocks = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        int paragraphNo = 0;
        for (Element paragraph : paragraphs) {
            paragraphNo++;
            String text = TextSupport.normalize(paragraphText(paragraph)).strip();
            if (text.isEmpty()) continue;
            Integer level = headingLevel(paragraph, styles);
            if (level != null) {
                while (headings.size() >= level) headings.remove(headings.size() - 1);
                String headingText = text.replaceAll("\\s+", " ").strip();
                if (!headingText.isEmpty()) headings.add(headingText);
            }
            blocks.add(new ParsedBlock(text, Locator.docx(paragraphNo, new ArrayList<>(headings))));
        }
        if (blocks.isEmpty()) throw ParserException.notExtractable();

        List<ParseWarning> warnings = new ArrayList<>();
        int embedded = scan.countUnder("word/embeddings/");
        if (embedded > 0) {
            warnings.add(new ParseWarning("EMBEDDED_OBJECT_SKIPPED",
                    "文档包含 " + embedded + " 个嵌入对象，其内容未纳入文本提取，请核对原始文件。",
                    null, null, embedded));
        }
        return ExtractedDocument.assemble(blocks, warnings, null, null);
    }

    private static Map<String, StyleInfo> parseStyles(byte[] stylesXml) {
        Map<String, StyleInfo> styles = new HashMap<>();
        if (stylesXml == null) return styles;
        try {
            Document xml = XmlSupport.parse(stylesXml);
            for (Element style : XmlSupport.descendants(xml.getDocumentElement(), XmlSupport.W, "style")) {
                String id = XmlSupport.attr(style, XmlSupport.W, "styleId");
                if (id == null) continue;
                Element nameEl = XmlSupport.firstChild(style, XmlSupport.W, "name");
                String name = nameEl == null ? null : XmlSupport.attr(nameEl, XmlSupport.W, "val");
                Integer outline = null;
                Element pPr = XmlSupport.firstChild(style, XmlSupport.W, "pPr");
                if (pPr != null) {
                    Element ol = XmlSupport.firstChild(pPr, XmlSupport.W, "outlineLvl");
                    if (ol != null) {
                        try {
                            outline = Integer.parseInt(XmlSupport.attr(ol, XmlSupport.W, "val"));
                        } catch (Exception ignored) {
                            outline = null;
                        }
                    }
                }
                styles.put(id, new StyleInfo(name, outline));
            }
        } catch (ParserException ignored) {
            // styles.xml is optional metadata; document.xml still decides the text.
        }
        return styles;
    }

    private static Integer headingLevel(Element paragraph, Map<String, StyleInfo> styles) {
        Element pPr = XmlSupport.firstChild(paragraph, XmlSupport.W, "pPr");
        String styleId = null;
        Integer outlineLvl = null;
        if (pPr != null) {
            Element pStyle = XmlSupport.firstChild(pPr, XmlSupport.W, "pStyle");
            if (pStyle != null) styleId = XmlSupport.attr(pStyle, XmlSupport.W, "val");
            Element ol = XmlSupport.firstChild(pPr, XmlSupport.W, "outlineLvl");
            if (ol != null) {
                try {
                    outlineLvl = Integer.parseInt(XmlSupport.attr(ol, XmlSupport.W, "val"));
                } catch (Exception ignored) {
                    outlineLvl = null;
                }
            }
        }
        StyleInfo info = styleId == null ? null : styles.get(styleId);
        Integer level = info == null ? null : parseHeadingName(info.name());
        if (level == null && styleId != null) level = parseHeadingName(styleId);
        if (level != null) return level;
        if (info != null && info.outlineLvl() != null && info.outlineLvl() >= 0 && info.outlineLvl() <= 8) {
            return info.outlineLvl() + 1;
        }
        if (outlineLvl != null && outlineLvl >= 0 && outlineLvl <= 8) return outlineLvl + 1;
        return null;
    }

    private static Integer parseHeadingName(String value) {
        if (value == null) return null;
        String v = value.strip().toLowerCase(Locale.ROOT);
        Matcher m = HEADING_NAME.matcher(v);
        if (m.matches()) return Integer.parseInt(m.group(1));
        if (v.startsWith("heading") || v.startsWith("标题")) {
            Matcher digit = TRAILING_DIGIT.matcher(v);
            if (digit.find()) return Integer.parseInt(digit.group(1));
            return 1;
        }
        return null;
    }

    private static String paragraphText(Element paragraph) {
        StringBuilder sb = new StringBuilder();
        collectInline(paragraph, sb);
        return sb.toString();
    }

    private static void collectInline(Node node, StringBuilder sb) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!(child instanceof Element e)) continue;
            String ns = e.getNamespaceURI();
            String local = XmlSupport.localName(e);
            if (XmlSupport.W.equals(ns)) {
                switch (local) {
                    case "pPr", "rPr", "del", "moveFrom", "instrText", "delText", "sdtPr", "tblPr", "p" -> {
                        continue;
                    }
                    case "t" -> {
                        sb.append(e.getTextContent());
                        continue;
                    }
                    case "tab" -> {
                        sb.append('\t');
                        continue;
                    }
                    case "br", "cr" -> {
                        sb.append('\n');
                        continue;
                    }
                    case "noBreakHyphen" -> {
                        sb.append('-');
                        continue;
                    }
                    case "softHyphen" -> {
                        continue;
                    }
                    default -> {
                        // Fall through to recursive traversal of containers (runs, hyperlinks, etc.).
                    }
                }
            }
            collectInline(e, sb);
        }
    }
}
