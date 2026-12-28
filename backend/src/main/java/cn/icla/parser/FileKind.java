package cn.icla.parser;

import java.util.Locale;

/** Supported original-document kinds and their MIME types. */
public enum FileKind {
    PDF("application/pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    TXT("text/plain"),
    MARKDOWN("text/markdown");

    private final String mimeType;

    FileKind(String mimeType) {
        this.mimeType = mimeType;
    }

    public String mimeType() {
        return mimeType;
    }

    /** Case-insensitive whitelist lookup; returns null for anything that is not one of the five kinds. */
    public static FileKind fromFilename(String filename) {
        if (filename == null) return null;
        String name = filename;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return null;
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "pdf" -> PDF;
            case "docx" -> DOCX;
            case "pptx" -> PPTX;
            case "txt" -> TXT;
            case "md" -> MARKDOWN;
            default -> null;
        };
    }
}
