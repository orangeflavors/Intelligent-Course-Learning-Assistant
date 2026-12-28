package cn.icla.parser;

/** Result of synchronous upload inspection; never contains a storage path. */
public record UploadInspect(String originalFilename, FileKind kind, long sizeBytes, String sha256,
                            Integer pageCount, Integer slideCount, String mimeType) {
}
