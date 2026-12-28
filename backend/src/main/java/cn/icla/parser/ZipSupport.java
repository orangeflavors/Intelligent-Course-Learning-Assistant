package cn.icla.parser;

import cn.icla.common.ApiException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * Bounded, in-memory OOXML package reader (never extracts to disk, never follows links).
 * Enforces entry count / uncompressed-size caps and rejects path-traversal entry names.
 */
final class ZipSupport {
    static final int MAX_ENTRIES = 5000;
    /** A single kept XML part may not exceed this many uncompressed bytes. */
    static final int MAX_KEPT_ENTRY_BYTES = 48 * 1024 * 1024;

    private ZipSupport() {}

    record Scan(Map<String, byte[]> kept, List<String> names) {
        boolean has(String name) {
            return names.contains(name);
        }

        byte[] bytes(String name) {
            return kept.get(name);
        }

        int countUnder(String prefix) {
            int c = 0;
            for (String n : names) {
                if (n.startsWith(prefix) && !n.endsWith("/")) c++;
            }
            return c;
        }

        boolean hasMacro() {
            for (String n : names) {
                if (n.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin")) return true;
            }
            return false;
        }

        boolean hasEncryptionMarker() {
            for (String n : names) {
                if (n.equals("EncryptionInfo") || n.equals("EncryptedPackage")) return true;
            }
            return false;
        }
    }

    static Scan scan(byte[] bytes, long maxUncompressed, Predicate<String> keep) {
        Map<String, byte[]> kept = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        long total = 0;
        int count = 0;
        byte[] buf = new byte[8192];
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                count++;
                if (count > MAX_ENTRIES) throw contentTooLarge();
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                validateName(name);
                names.add(name);
                if (entry.isDirectory()) continue;
                boolean keepEntry = keep.test(name);
                ByteArrayOutputStream out = keepEntry ? new ByteArrayOutputStream() : null;
                long entryBytes = 0;
                int n;
                while ((n = zin.read(buf)) > 0) {
                    entryBytes += n;
                    total += n;
                    if (total > maxUncompressed) throw contentTooLarge();
                    if (keepEntry) {
                        if (entryBytes > MAX_KEPT_ENTRY_BYTES) throw contentTooLarge();
                        out.write(buf, 0, n);
                    }
                }
                if (keepEntry) kept.put(name, out.toByteArray());
                zin.closeEntry();
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (ZipException ex) {
            throw ApiException.unprocessable("FILE_CORRUPTED", "压缩文档已损坏或无法打开。");
        } catch (IOException ex) {
            throw ApiException.unprocessable("FILE_CORRUPTED", "压缩文档已损坏或无法打开。");
        }
        return new Scan(kept, names);
    }

    private static void validateName(String name) {
        if (name.startsWith("/") || name.startsWith("\\") || name.indexOf('\\') >= 0
                || name.indexOf('\u0000') >= 0) {
            throw unsafePackage();
        }
        for (String seg : name.split("/")) {
            if (seg.equals("..")) throw unsafePackage();
        }
    }

    private static ApiException unsafePackage() {
        return ApiException.unprocessable("FILE_FORMAT_MISMATCH", "文档包含不安全的压缩包结构，无法解析。");
    }

    private static ApiException contentTooLarge() {
        return ApiException.unprocessable("FILE_CONTENT_TOO_LARGE", "文档内容过大，超出可解析上限。");
    }
}
