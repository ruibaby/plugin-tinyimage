package cc.ryanc.tinyimage.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/**
 * Stores and retrieves original image backups in the plugin's recycle bin directory so compressed attachments can be
 * restored later.
 */
public interface OriginalBackupStore {

    Mono<StoredBackup> save(String recordName, Path originalFile);

    default Mono<StoredBackup> inspectForRecord(String recordName) {
        return Mono.empty();
    }

    default Mono<List<StoredBackup>> listBackups() {
        return Mono.just(List.of());
    }

    Mono<Path> resolveReadableBackup(String backupFileName);

    Mono<Boolean> exists(@Nullable String backupFileName);

    Mono<Void> delete(@Nullable String backupFileName);

    Mono<Void> deleteAll();

    record StoredBackup(String fileName, long size, Instant createdAt, boolean newlyCreated) {
        public StoredBackup(String fileName, long size, Instant createdAt) {
            this(fileName, size, createdAt, true);
        }
    }
}
