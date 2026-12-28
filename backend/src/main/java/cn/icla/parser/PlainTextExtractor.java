package cn.icla.parser;

import cn.icla.common.ApiException;
import cn.icla.common.Text;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TXT and Markdown extraction: line-based locators and heading paths for Markdown. */
final class PlainTextExtractor {
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})[ \\t]+(.+)$");
    private static final Pattern FENCE = Pattern.compile("^(`{3,}|~{3,}).*$");

    private PlainTextExtractor() {}

    /** Strict decoding: UTF-8 (optional BOM), UTF-16 LE/BE with BOM. Invalid bytes are rejected. */
    static String decode(byte[] bytes) {
        try {
            if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                    && (bytes[2] & 0xFF) == 0xBF) {
                return strictDecode(bytes, 3, StandardCharsets.UTF_8);
            }
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
                return strictDecode(bytes, 2, StandardCharsets.UTF_16LE);
            }
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
                return strictDecode(bytes, 2, StandardCharsets.UTF_16BE);
            }
            return strictDecode(bytes, 0, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw ParserException.decodeFailed("text is not decodable");
        }
    }

    private static String strictDecode(byte[] bytes, int offset, Charset charset) throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer chars = decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset));
        return chars.toString();
    }

    /** Synchronous pre-check used by upload inspection. */
    static void inspectText(byte[] bytes, int maxChars) {
        String decoded;
        try {
            decoded = decode(bytes);
        } catch (ParserException e) {
            throw ApiException.unprocessable("FILE_DECODE_FAILED", "文件文本无法按支持的编码解码，请转换编码后重新上传。");
        }
        String normalized = TextSupport.normalize(decoded).strip();
        if (looksBinary(normalized)) {
            throw ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文本文件包含二进制内容，实际格式与扩展名不符。");
        }
        if (normalized.isEmpty()) {
            throw ApiException.unprocessable("FILE_EMPTY", "文件内容为空或仅包含空白。");
        }
        if (Text.cpLength(normalized) > maxChars) {
            throw ApiException.unprocessable("FILE_CONTENT_TOO_LARGE", "文本内容超过可解析长度上限。");
        }
    }

    static boolean looksBinary(String text) {
        if (text == null || text.isEmpty()) return false;
        int control = 0;
        int total = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            total++;
            if (cp == 0) return true;
            if (Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t' && cp != '\f') control++;
        }
        return control > Math.max(4, total / 100);
    }

    static ExtractedDocument extract(FileKind kind, byte[] bytes) {
        String text = TextSupport.normalize(decode(bytes));
        if (looksBinary(text)) throw ParserException.decodeFailed("binary content in text file");
        return kind == FileKind.TXT ? extractTxt(text) : extractMarkdown(text);
    }

    private static ExtractedDocument extractTxt(String text) {
        String[] lines = text.split("\n", -1);
        List<ParsedBlock> blocks = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty()) continue;
            blocks.add(new ParsedBlock(line, Locator.lines(Locator.TXT, i + 1, List.of())));
        }
        if (blocks.isEmpty()) throw ParserException.notExtractable();
        return ExtractedDocument.assemble(blocks, List.of(), null, null);
    }

    private static ExtractedDocument extractMarkdown(String text) {
        String[] lines = text.split("\n", -1);
        List<ParsedBlock> blocks = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        boolean inFence = false;
        String fence = null;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].strip();
            if (trimmed.isEmpty()) continue;
            if (inFence) {
                if (trimmed.startsWith(fence)) {
                    inFence = false;
                    fence = null;
                }
                blocks.add(new ParsedBlock(trimmed, Locator.lines(Locator.MARKDOWN, i + 1, List.copyOf(headings))));
                continue;
            }
            Matcher fm = FENCE.matcher(trimmed);
            if (fm.matches()) {
                inFence = true;
                fence = fm.group(1);
                blocks.add(new ParsedBlock(trimmed, Locator.lines(Locator.MARKDOWN, i + 1, List.copyOf(headings))));
                continue;
            }
            Matcher hm = HEADING.matcher(trimmed);
            if (hm.matches()) {
                int level = hm.group(1).length();
                String title = hm.group(2).strip();
                title = title.replaceAll("[ \\t]+#+[ \\t]*$", "").strip();
                if (!title.isEmpty()) {
                    while (headings.size() >= level) headings.remove(headings.size() - 1);
                    headings.add(title);
                    blocks.add(new ParsedBlock(trimmed, Locator.lines(Locator.MARKDOWN, i + 1, List.copyOf(headings))));
                    continue;
                }
            }
            blocks.add(new ParsedBlock(trimmed, Locator.lines(Locator.MARKDOWN, i + 1, List.copyOf(headings))));
        }
        if (blocks.isEmpty()) throw ParserException.notExtractable();
        return ExtractedDocument.assemble(blocks, List.of(), null, null);
    }
}
