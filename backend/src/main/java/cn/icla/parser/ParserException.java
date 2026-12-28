package cn.icla.parser;

/** Asynchronous parse/decode failure carrying a stable failure code and retryability. */
public class ParserException extends RuntimeException {
    private final String code;
    private final boolean retryable;

    public ParserException(String code, String message, boolean retryable) {
        super(message, null, false, false);
        this.code = code;
        this.retryable = retryable;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }

    public static ParserException notExtractable() {
        return new ParserException("NO_EXTRACTABLE_TEXT", "no extractable text", false);
    }

    public static ParserException parseFailed(String detail) {
        return new ParserException("DOCUMENT_PARSE_FAILED", detail, false);
    }

    public static ParserException decodeFailed(String detail) {
        return new ParserException("FILE_DECODE_FAILED", detail, false);
    }
}
