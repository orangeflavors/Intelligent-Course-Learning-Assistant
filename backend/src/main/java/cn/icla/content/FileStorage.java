package cn.icla.content;

import cn.icla.common.ApiException;
import cn.icla.common.Ids;
import cn.icla.config.IclaProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Private original-file storage under ${icla.data-dir}/files. Storage keys are
 * "{versionId}/{random}" and are never returned to clients or written to logs.
 */
@Component
public class FileStorage {
    private final Path base;

    public FileStorage(IclaProperties props) {
        this.base = Path.of(props.dataDir, "files").toAbsolutePath().normalize();
    }

    public Path baseDir() {
        return base;
    }

    /** Writes a new private file and returns its relative storage key. */
    public String write(String versionId, byte[] data) {
        String key = versionId + "/" + Ids.newId();
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, data, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return key;
        } catch (IOException e) {
            throw ApiException.unavailable("SERVICE_UNAVAILABLE", "文件存储暂时不可用，请稍后重试。", 3);
        }
    }

    public byte[] read(String storageKey) throws IOException {
        return Files.readAllBytes(resolve(storageKey));
    }

    public void deleteQuietly(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) return;
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (Exception ignored) {
            // Best-effort immediate cleanup; the purge job retries and verifies.
        }
    }

    public void delete(String storageKey) throws IOException {
        if (storageKey == null || storageKey.isBlank()) return;
        Files.deleteIfExists(resolve(storageKey));
    }

    private Path resolve(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) throw new IllegalArgumentException("storage key missing");
        Path p = base.resolve(storageKey).normalize();
        if (!p.startsWith(base)) throw new IllegalArgumentException("invalid storage key");
        return p;
    }
}
