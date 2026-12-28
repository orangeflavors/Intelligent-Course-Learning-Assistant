package cn.icla.parser;

/**
 * Public entry point of the parser package used by the asynchronous ingest worker.
 * All failures are expressed as {@link ParserException} (or ApiException for a package that
 * violates the synchronous checks); the worker maps those to stable task failure codes.
 */
public final class DocumentParser {
    private DocumentParser() {}

    public static ExtractedDocument parse(FileKind kind, byte[] bytes, int maxChars, long maxUncompressed) {
        ExtractedDocument document = switch (kind) {
            case TXT, MARKDOWN -> PlainTextExtractor.extract(kind, bytes);
            case PDF -> PdfTextExtractor.extract(bytes);
            case DOCX -> DocxTextExtractor.extract(bytes, maxUncompressed);
            case PPTX -> PptxTextExtractor.extract(bytes, maxUncompressed);
            default -> throw ParserException.parseFailed("unsupported kind");
        };
        if (document.blocks().isEmpty()) throw ParserException.notExtractable();
        if (document.extractedCharCount() > maxChars) throw ParserException.parseFailed("content too large");
        return document;
    }
}
