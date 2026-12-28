package cn.icla.parser;

import cn.icla.common.ApiException;
import cn.icla.common.Json;
import cn.icla.common.Text;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Synchronous, bounded upload inspection: extension whitelist, size, real format / magic,
 * encryption, page or slide limits and text decodability. Produces no chunks and writes nothing.
 */
public final class DocumentInspector {
    private static final byte[] OLE_MAGIC = {
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private DocumentInspector() {}

    public static UploadInspect inspect(String originalFilename, byte[] bytes,
                                        long maxBytes, int maxPages, int maxChars) {
        String safeName = Text.stripPathAndControl(originalFilename);
        FileKind kind = FileKind.fromFilename(safeName);
        if (kind == null) {
            throw ApiException.unsupportedMedia("FILE_TYPE_UNSUPPORTED",
                    "仅支持上传 PDF、DOCX、PPTX、TXT 与 Markdown 文件。");
        }
        byte[] data = bytes == null ? new byte[0] : bytes;
        if (data.length == 0) {
            throw ApiException.unprocessable("FILE_EMPTY", "文件内容为空，无法上传。");
        }
        if (data.length > maxBytes) {
            throw ApiException.tooLarge("FILE_TOO_LARGE", "文件超过 50 MiB 限制。");
        }
        String sha256 = Json.sha256Hex(data);
        Integer pageCount = null;
        Integer slideCount = null;
        switch (kind) {
            case PDF -> {
                if (!startsWith(data, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
                    throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文件实际格式与扩展名不符。");
                }
                try (PDDocument doc = Loader.loadPDF(data)) {
                    if (doc.isEncrypted()) {
                        throw ApiException.unprocessable("FILE_ENCRYPTED", "不支持加密或受密码保护的 PDF 文件。");
                    }
                    int pages = doc.getNumberOfPages();
                    if (pages <= 0) {
                        throw ApiException.unprocessable("FILE_CORRUPTED", "PDF 文件已损坏或不包含页面。");
                    }
                    if (pages > maxPages) {
                        throw ApiException.unprocessable("FILE_PAGE_LIMIT_EXCEEDED",
                                "PDF 页数超过 " + maxPages + " 页上限。");
                    }
                    pageCount = pages;
                } catch (InvalidPasswordException e) {
                    throw ApiException.unprocessable("FILE_ENCRYPTED", "不支持加密或受密码保护的 PDF 文件。");
                } catch (ApiException e) {
                    throw e;
                } catch (IOException | RuntimeException e) {
                    throw ApiException.unprocessable("FILE_CORRUPTED", "PDF 文件已损坏或无法打开。");
                }
            }
            case DOCX, PPTX -> {
                if (startsWith(data, OLE_MAGIC)) {
                    throw ApiException.unprocessable("FILE_ENCRYPTED", "不支持加密或受密码保护的 Office 文档。");
                }
                if (!isZipMagic(data)) {
                    throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文件实际格式与扩展名不符。");
                }
                long maxUncompressed = Math.max(64L * 1024 * 1024, maxBytes * 4);
                ZipSupport.Scan scan = ZipSupport.scan(data, maxUncompressed,
                        name -> name.equals("[Content_Types].xml") || name.equals("word/document.xml")
                                || name.equals("ppt/presentation.xml"));
                if (scan.hasMacro()) {
                    throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "不支持包含宏的 Office 文档。");
                }
                if (scan.hasEncryptionMarker()) {
                    throw ApiException.unprocessable("FILE_ENCRYPTED", "不支持加密或受密码保护的 Office 文档。");
                }
                if (scan.bytes("[Content_Types].xml") == null) {
                    throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文件不是有效的 OOXML 文档。");
                }
                if (kind == FileKind.DOCX) {
                    if (scan.bytes("word/document.xml") == null) {
                        throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文件实际格式与扩展名不符。");
                    }
                } else {
                    byte[] presentation = scan.bytes("ppt/presentation.xml");
                    if (presentation == null) {
                        throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文件实际格式与扩展名不符。");
                    }
                    int slides;
                    try {
                        slides = countSlides(presentation);
                    } catch (ParserException e) {
                        throw ApiException.unprocessable("FILE_CORRUPTED", "演示文稿结构已损坏或无法解析。");
                    }
                    if (slides <= 0) {
                        throw ApiException.unprocessable("FILE_EMPTY", "演示文稿不包含幻灯片。");
                    }
                    if (slides > maxPages) {
                        throw ApiException.unprocessable("FILE_PAGE_LIMIT_EXCEEDED",
                                "幻灯片数量超过 " + maxPages + " 张上限。");
                    }
                    slideCount = slides;
                }
            }
            case TXT, MARKDOWN -> PlainTextExtractor.inspectText(data, maxChars);
            default -> throw ApiException.unsupportedMedia("FILE_TYPE_UNSUPPORTED", "不支持的文件类型。");
        }
        return new UploadInspect(safeName, kind, data.length, sha256, pageCount, slideCount, kind.mimeType());
    }

    private static int countSlides(byte[] presentationXml) {
        Document xml = XmlSupport.parse(presentationXml);
        Element list = XmlSupport.firstDescendant(xml.getDocumentElement(), XmlSupport.P, "sldIdLst");
        if (list == null) return 0;
        int count = 0;
        for (Element e : XmlSupport.childElements(list)) {
            if ("sldId".equals(XmlSupport.localName(e))) count++;
        }
        return count;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }

    private static boolean isZipMagic(byte[] data) {
        if (data.length < 4 || data[0] != 'P' || data[1] != 'K') return false;
        int a = data[2] & 0xFF;
        int b = data[3] & 0xFF;
        return (a == 3 && b == 4) || (a == 5 && b == 6) || (a == 7 && b == 8);
    }
}
