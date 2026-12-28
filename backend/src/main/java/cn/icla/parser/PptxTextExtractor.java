package cn.icla.parser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PPTX extraction: slide order comes from ppt/presentation.xml + its relationships part,
 * text from drawing paragraphs (a:p / a:t) of each slide. Hidden slides are skipped with a
 * warning; speaker notes are not extracted and are reported as a warning.
 */
final class PptxTextExtractor {
    private PptxTextExtractor() {}

    static ExtractedDocument extract(byte[] bytes, long maxUncompressed) {
        ZipSupport.Scan scan = ZipSupport.scan(bytes, maxUncompressed,
                name -> name.equals("ppt/presentation.xml") || name.equals("ppt/_rels/presentation.xml.rels")
                        || (name.startsWith("ppt/slides/") && name.endsWith(".xml")));
        byte[] presentationXml = scan.bytes("ppt/presentation.xml");
        if (presentationXml == null) throw ParserException.parseFailed("missing ppt/presentation.xml");
        Map<String, String> relationships = parseRelationships(scan.bytes("ppt/_rels/presentation.xml.rels"));

        Document presentation = XmlSupport.parse(presentationXml);
        Element list = XmlSupport.firstDescendant(presentation.getDocumentElement(), XmlSupport.P, "sldIdLst");
        List<Element> slideRefs = list == null ? List.of() : XmlSupport.childElements(list);

        List<ParsedBlock> blocks = new ArrayList<>();
        List<ParseWarning> warnings = new ArrayList<>();
        int slideNo = 0;
        for (Element slideRef : slideRefs) {
            if (!"sldId".equals(XmlSupport.localName(slideRef))) continue;
            slideNo++;
            String relId = XmlSupport.attr(slideRef, XmlSupport.R, "id");
            String target = relId == null ? null : relationships.get(relId);
            String partName = target == null ? null : resolveTarget("ppt", target);
            byte[] slideXml = partName == null ? null : scan.bytes(partName);
            if (slideXml == null) throw ParserException.parseFailed("slide part missing");
            Document slideDoc;
            try {
                slideDoc = XmlSupport.parse(slideXml);
            } catch (ParserException e) {
                throw ParserException.parseFailed("slide xml invalid");
            }
            Element slideRoot = slideDoc.getDocumentElement();
            Locator locator = Locator.pptx(slideNo);
            String show = XmlSupport.attrLocal(slideRoot, "show");
            boolean hidden = "0".equals(show) || "false".equalsIgnoreCase(show);
            if (hidden) {
                warnings.add(new ParseWarning("HIDDEN_SLIDE_SKIPPED",
                        "第 " + slideNo + " 张幻灯片为隐藏幻灯片，未纳入内容提取。",
                        locator, locator.label(), 1));
                continue;
            }
            List<String> paragraphs = new ArrayList<>();
            collectParagraphs(slideRoot, paragraphs);
            boolean any = false;
            for (String raw : paragraphs) {
                String text = TextSupport.normalize(raw).strip();
                if (text.isEmpty()) continue;
                any = true;
                blocks.add(new ParsedBlock(text, locator));
            }
            if (!any) {
                warnings.add(new ParseWarning("EMPTY_PAGE_OR_SLIDE",
                        "第 " + slideNo + " 张幻灯片未提取到文本，可能为空白或仅含图片，其内容未被入库。",
                        locator, locator.label(), 1));
            }
        }
        if (blocks.isEmpty()) throw ParserException.notExtractable();

        int notes = 0;
        for (String name : scan.names()) {
            if (name.startsWith("ppt/notesSlides/") && name.endsWith(".xml") && !name.contains("/_rels/")) notes++;
        }
        if (notes > 0) {
            warnings.add(new ParseWarning("SPEAKER_NOTES_EXCLUDED",
                    "演讲者备注共 " + notes + " 处，未纳入内容提取。", null, null, notes));
        }
        int embedded = scan.countUnder("ppt/embeddings/");
        if (embedded > 0) {
            warnings.add(new ParseWarning("EMBEDDED_OBJECT_SKIPPED",
                    "演示文稿包含 " + embedded + " 个嵌入对象，其内容未纳入文本提取，请核对原始文件。",
                    null, null, embedded));
        }
        return ExtractedDocument.assemble(blocks, warnings, null, slideNo);
    }

    private static Map<String, String> parseRelationships(byte[] relsXml) {
        Map<String, String> out = new LinkedHashMap<>();
        if (relsXml == null) return out;
        try {
            Document xml = XmlSupport.parse(relsXml);
            Element root = xml.getDocumentElement();
            List<Element> rels = XmlSupport.descendants(root, XmlSupport.REL, "Relationship");
            if (rels.isEmpty()) rels = XmlSupport.descendants(root, null, "Relationship");
            for (Element rel : rels) {
                String id = XmlSupport.attrLocal(rel, "Id");
                String target = XmlSupport.attrLocal(rel, "Target");
                if (id != null && target != null) out.put(id, target);
            }
        } catch (ParserException ignored) {
            // A missing/invalid rels part is reported later as a missing slide part.
        }
        return out;
    }

    private static String resolveTarget(String baseDir, String target) {
        String t = target.replace('\\', '/');
        if (t.startsWith("/")) return t.substring(1);
        Deque<String> segments = new ArrayDeque<>();
        for (String s : baseDir.split("/")) if (!s.isEmpty()) segments.addLast(s);
        for (String s : t.split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) {
                if (!segments.isEmpty()) segments.removeLast();
            } else {
                segments.addLast(s);
            }
        }
        return String.join("/", segments);
    }

    private static void collectParagraphs(Element root, List<String> out) {
        for (Element child : XmlSupport.childElements(root)) {
            String ns = child.getNamespaceURI();
            String local = XmlSupport.localName(child);
            if (XmlSupport.A.equals(ns) && "p".equals(local)) {
                out.add(drawingParagraphText(child));
            } else {
                collectParagraphs(child, out);
            }
        }
    }

    private static String drawingParagraphText(Element paragraph) {
        StringBuilder sb = new StringBuilder();
        collectDrawingInline(paragraph, sb);
        return sb.toString();
    }

    private static void collectDrawingInline(Node node, StringBuilder sb) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!(child instanceof Element e)) continue;
            if (XmlSupport.A.equals(e.getNamespaceURI())) {
                String local = XmlSupport.localName(e);
                switch (local) {
                    case "t" -> {
                        sb.append(e.getTextContent());
                        continue;
                    }
                    case "br" -> {
                        sb.append('\n');
                        continue;
                    }
                    case "tab" -> {
                        sb.append('\t');
                        continue;
                    }
                    case "pPr", "rPr", "endParaRPr", "p" -> {
                        continue;
                    }
                    default -> {
                        // Containers such as a:r / a:fld are traversed below.
                    }
                }
            }
            collectDrawingInline(e, sb);
        }
    }
}
