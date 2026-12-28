package cn.icla.parser;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Hardened XML parsing for OOXML parts: DTDs and external entities are disabled, XInclude is
 * off, and entity expansion is not performed. Any XML problem becomes DOCUMENT_PARSE_FAILED.
 */
final class XmlSupport {
    static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    static final String P = "http://schemas.openxmlformats.org/presentationml/2006/main";
    static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String REL = "http://schemas.openxmlformats.org/package/2006/relationships";

    private XmlSupport() {}

    static Document parse(byte[] xml) {
        if (xml == null || xml.length == 0) throw ParserException.parseFailed("missing xml part");
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            try {
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            } catch (IllegalArgumentException ignored) {
                // Attribute is optional on some JAXP implementations; the features above still apply.
            }
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> {
                throw new SAXException("external entities are disabled");
            });
            builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    // Ignore non-fatal validation warnings.
                }

                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return builder.parse(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw ParserException.parseFailed("xml parse failed");
        }
    }

    static String attr(Element e, String ns, String local) {
        if (e == null) return null;
        if (e.hasAttributeNS(ns, local)) {
            String v = e.getAttributeNS(ns, local);
            return v == null || v.isEmpty() ? null : v;
        }
        return null;
    }

    static String attrLocal(Element e, String local) {
        if (e == null) return null;
        if (e.hasAttribute(local)) {
            String v = e.getAttribute(local);
            return v == null || v.isEmpty() ? null : v;
        }
        return null;
    }

    static String localName(Node node) {
        String ln = node.getLocalName();
        if (ln != null) return ln;
        String n = node.getNodeName();
        int colon = n == null ? -1 : n.indexOf(':');
        return colon >= 0 ? n.substring(colon + 1) : n;
    }

    static Element firstChild(Element parent, String ns, String local) {
        if (parent == null) return null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(localName(e))
                    && (ns == null || ns.equals(e.getNamespaceURI()))) {
                return e;
            }
        }
        return null;
    }

    static List<Element> childElements(Element parent) {
        List<Element> out = new ArrayList<>();
        if (parent == null) return out;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) out.add(e);
        }
        return out;
    }

    static Element firstDescendant(Element root, String ns, String local) {
        if (root == null) return null;
        NodeList nl = root.getElementsByTagNameNS(ns, local);
        return nl.getLength() == 0 ? null : (Element) nl.item(0);
    }

    static List<Element> descendants(Element root, String ns, String local) {
        List<Element> out = new ArrayList<>();
        if (root == null) return out;
        NodeList nl = root.getElementsByTagNameNS(ns, local);
        for (int i = 0; i < nl.getLength(); i++) out.add((Element) nl.item(i));
        return out;
    }
}
