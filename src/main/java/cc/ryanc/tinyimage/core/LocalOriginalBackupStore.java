package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.infra.BackupRootGetter;
import run.halo.app.plugin.PluginsRootGetter;

@Slf4j
@Component
public class LocalOriginalBackupStore implements OriginalBackupStore {

    private static final String WORK_DIR_PROPERTY = "halo.work-dir";

    private static final String PLUGIN_DIR = "tinyimage";

    private static final String TRASH_DIR = "trash";

    private static final String BACKUP_SUFFIX = ".orig";

    private static final long MIN_FREE_DISK_HEADROOM_BYTES = 5L * 1024 * 1024;

    private static final Pattern SAFE_FILE_NAME = Pattern.compile("^[a-zA-Z0-9._-]+$");

    @Nullable
    private final Environment environment;

    @Nullable
    private final PluginsRootGetter pluginsRootGetter;

    @Nullable
    private final BackupRootGetter backupRootGetter;

    @Autowired
    public LocalOriginalBackupStore(
            Environment environment,
            ObjectProvider<PluginsRootGetter> pluginsRootGetterProvider,
            ObjectProvider<BackupRootGetter> backupRootGetterProvider) {
        this.environment = environment;
        this.pluginsRootGetter = pluginsRootGetterProvider.getIfAvailable();
        this.backupRootGetter = backupRootGetterProvider.getIfAvailable();
    }

    LocalOriginalBackupStore(
            @Nullable Environment environment,
            @Nullable PluginsRootGetter pluginsRootGetter,
            @Nullable BackupRootGetter backupRootGetter) {
        this.environment = environment;
        this.pluginsRootGetter = pluginsRootGetter;
        this.backupRootGetter = backupRootGetter;
    }

    LocalOriginalBackupStore(BackupRootGetter backupRootGetter) {
        this(null, null, backupRootGetter);
    }

    @Override
    public Mono<StoredBackup> save(String recordName, Path originalFile) {
        return Mono.fromCallable(() -> saveBlocking(recordName, originalFile)).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<StoredBackup> inspectForRecord(String recordName) {
        if (!StringUtils.hasText(recordName) || !isSafeFileName(recordName)) {
            return Mono.empty();
        }
        return Mono.fromCallable(() -> inspectForRecordBlocking(recordName))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(Mono::justOrEmpty);
    }

    @Nullable
    public StoredBackup inspectForRecordBlocking(String recordName) {
        if (!StringUtils.hasText(recordName) || !isSafeFileName(recordName)) {
            return null;
        }
        var fileName = toBackupFileName(recordName);
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return null;
        }
        try {
            Path realRoot = root.toRealPath();
            Path candidate = realRoot.resolve(fileName).normalize();
            if (!candidate.startsWith(realRoot) || !candidate.getParent().equals(realRoot)) {
                return null;
            }
            if (Files.isSymbolicLink(candidate) || !Files.isRegularFile(candidate)) {
                return null;
            }
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot)
                    || !realCandidate.getParent().equals(realRoot)) {
                return null;
            }
            long size = Files.size(realCandidate);
            Instant modifiedAt = Files.getLastModifiedTime(realCandidate).toInstant();
            return new StoredBackup(fileName, size, modifiedAt, false);
        } catch (IOException error) {
            return null;
        }
    }

    public StoredBackup saveBlocking(String recordName, Path originalFile) {
        var fileName = toBackupFileName(recordName);
        Path root = trashRoot();
        Path temp = null;
        try {
            Files.createDirectories(root);
            Path realRoot = root.toRealPath();
            Path target = realRoot.resolve(fileName).normalize();
            if (!target.startsWith(realRoot) || !target.getParent().equals(realRoot)) {
                throw unsafeBackupPath();
            }
            if (Files.isSymbolicLink(target)) {
                throw unsafeBackupPath();
            }
            if (Files.isRegularFile(target)) {
                log.warn(
                        "Preserving existing original backup {} instead of overwriting it during retry/recovery",
                        fileName);
                long existingSize = Files.size(target);
                Instant existingTime = Files.getLastModifiedTime(target).toInstant();
                return new StoredBackup(fileName, existingSize, existingTime, false);
            }
            ensureUsableSpace(realRoot, Files.size(originalFile));
            temp = Files.createTempFile(realRoot, ".tinyimage-trash-", ".tmp");
            Files.copy(originalFile, temp, StandardCopyOption.REPLACE_EXISTING);
            boolean created = linkWithoutReplacing(temp, target);
            if (created) {
                long size = Files.size(target);
                return new StoredBackup(fileName, size, Instant.now(), true);
            }
            log.warn(
                    "Preserving existing original backup {} instead of overwriting it during concurrent save",
                    fileName);
            long existingSize = Files.size(target);
            Instant existingTime = Files.getLastModifiedTime(target).toInstant();
            return new StoredBackup(fileName, existingSize, existingTime, false);
        } catch (CompressionException error) {
            throw error;
        } catch (IOException error) {
            throw new CompressionException(
                    CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法保存原图到回收站", error);
        } finally {
            deleteQuietly(temp);
        }
    }

    @Override
    public Mono<Path> resolveReadableBackup(String backupFileName) {
        return Mono.fromCallable(() -> resolveReadableBackupBlocking(backupFileName))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Path resolveReadableBackupBlocking(String backupFileName) {
        validateFileName(backupFileName);
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            throw backupNotFound(null);
        }
        Path candidate = root.resolve(backupFileName).normalize();
        if (!candidate.startsWith(root) || !candidate.getParent().equals(root)) {
            throw unsafeBackupPath();
        }
        try {
            Path realRoot = root.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot)
                    || !realCandidate.getParent().equals(realRoot)
                    || !Files.isRegularFile(realCandidate)) {
                throw unsafeBackupPath();
            }
            return realCandidate;
        } catch (NoSuchFileException error) {
            throw backupNotFound(error);
        } catch (IOException error) {
            throw new CompressionException(
                    CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法读取回收站中的原图备份", error);
        }
    }

    @Override
    public Mono<Boolean> exists(@Nullable String backupFileName) {
        if (!StringUtils.hasText(backupFileName)) {
            return Mono.just(false);
        }
        return Mono.fromCallable(() -> existsBlocking(backupFileName)).subscribeOn(Schedulers.boundedElastic());
    }

    public boolean existsBlocking(@Nullable String backupFileName) {
        if (!StringUtils.hasText(backupFileName) || !isSafeFileName(backupFileName)) {
            return false;
        }
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return false;
        }
        Path candidate = root.resolve(backupFileName).normalize();
        if (!candidate.startsWith(root) || !candidate.getParent().equals(root)) {
            return false;
        }
        try {
            Path realRoot = root.toRealPath();
            Path realCandidate = candidate.toRealPath();
            return realCandidate.startsWith(realRoot)
                    && realCandidate.getParent().equals(realRoot)
                    && Files.isRegularFile(realCandidate);
        } catch (IOException error) {
            return false;
        }
    }

    @Override
    public Mono<Void> delete(@Nullable String backupFileName) {
        if (!StringUtils.hasText(backupFileName)) {
            return Mono.empty();
        }
        return Mono.fromRunnable(() -> deleteBlocking(backupFileName))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public void deleteBlocking(@Nullable String backupFileName) {
        if (!StringUtils.hasText(backupFileName) || !isSafeFileName(backupFileName)) {
            return;
        }
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return;
        }
        try {
            Path realRoot = root.toRealPath();
            Path candidate = realRoot.resolve(backupFileName).normalize();
            if (!candidate.startsWith(realRoot) || !candidate.getParent().equals(realRoot)) {
                throw unsafeBackupPath();
            }
            if (Files.isSymbolicLink(candidate)) {
                throw unsafeBackupPath();
            }
            Files.deleteIfExists(candidate);
        } catch (CompressionException error) {
            throw error;
        } catch (IOException error) {
            log.warn("Failed to delete original backup file {}: {}", backupFileName, error.getMessage());
            throw new CompressionException(
                    CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法删除原图备份文件", error);
        }
    }

    @Override
    public Mono<List<StoredBackup>> listBackups() {
        return Mono.fromCallable(this::listBackupsBlocking).subscribeOn(Schedulers.boundedElastic());
    }

    public List<StoredBackup> listBackupsBlocking() {
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        var results = new ArrayList<StoredBackup>();
        try {
            Path realRoot = root.toRealPath();
            try (var stream = Files.list(realRoot)) {
                stream.forEach(entry -> {
                    var nameObj = entry.getFileName();
                    if (nameObj == null) {
                        return;
                    }
                    var fileName = nameObj.toString();
                    if (!fileName.endsWith(BACKUP_SUFFIX) || !isSafeFileName(fileName)) {
                        return;
                    }
                    if (Files.isSymbolicLink(entry) || !Files.isRegularFile(entry)) {
                        return;
                    }
                    try {
                        results.add(new StoredBackup(
                                fileName,
                                Files.size(entry),
                                Files.getLastModifiedTime(entry).toInstant(),
                                false));
                    } catch (IOException ignored) {
                        // File disappeared concurrently while listing.
                    }
                });
            }
        } catch (IOException error) {
            log.warn("Failed to list TinyImage trash directory: {}", error.getMessage());
        }
        return results;
    }

    @Override
    public Mono<Void> deleteAll() {
        return Mono.fromRunnable(this::deleteAllBlocking)
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public void deleteAllBlocking() {
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (var stream = Files.list(root)) {
            stream.filter(path -> !Files.isSymbolicLink(path) && Files.isRegularFile(path))
                    .forEach(this::deleteQuietly);
        } catch (IOException error) {
            log.warn("Failed to empty TinyImage trash directory: {}", error.getMessage());
        }
    }

    Path trashRoot() {
        if (pluginsRootGetter != null) {
            Path pluginsRoot = pluginsRootGetter.get();
            if (pluginsRoot != null) {
                return pluginsRoot
                        .toAbsolutePath()
                        .normalize()
                        .resolve(PLUGIN_DIR)
                        .resolve(TRASH_DIR);
            }
        }
        if (environment != null) {
            var configuredWorkDir = environment.getProperty(WORK_DIR_PROPERTY);
            if (StringUtils.hasText(configuredWorkDir)) {
                return Path.of(configuredWorkDir.trim())
                        .toAbsolutePath()
                        .normalize()
                        .resolve("plugins")
                        .resolve(PLUGIN_DIR)
                        .resolve(TRASH_DIR);
            }
        }
        if (backupRootGetter != null) {
            Path backupRoot = backupRootGetter.get();
            if (backupRoot != null && backupRoot.toAbsolutePath().normalize().getParent() != null) {
                return backupRoot
                        .toAbsolutePath()
                        .normalize()
                        .getParent()
                        .resolve("plugins")
                        .resolve(PLUGIN_DIR)
                        .resolve(TRASH_DIR);
            }
        }
        throw new IllegalStateException("Unable to resolve Halo plugin trash directory");
    }

    private static String toBackupFileName(String recordName) {
        if (!StringUtils.hasText(recordName) || !isSafeFileName(recordName)) {
            throw unsafeBackupPath();
        }
        return recordName + BACKUP_SUFFIX;
    }

    private static void validateFileName(String fileName) {
        if (!StringUtils.hasText(fileName) || !isSafeFileName(fileName)) {
            throw unsafeBackupPath();
        }
    }

    private static boolean isSafeFileName(String fileName) {
        return !fileName.contains("..") && SAFE_FILE_NAME.matcher(fileName).matches();
    }

    private void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    /**
     * Atomically publishes {@code source} at {@code target} without ever replacing an existing file. POSIX
     * {@code link(2)} (via {@link Files#createLink}) fails atomically with {@link FileAlreadyExistsException} when
     * {@code target} already exists, whereas {@code ATOMIC_MOVE} ({@code rename(2)}) silently overwrites. The caller's
     * {@code finally} block always removes {@code source}.
     */
    private static boolean linkWithoutReplacing(Path source, Path target) throws IOException {
        try {
            Files.createLink(target, source);
            return true;
        } catch (FileAlreadyExistsException error) {
            return false;
        } catch (UnsupportedOperationException error) {
            try {
                Files.move(source, target);
                return true;
            } catch (FileAlreadyExistsException existsError) {
                return false;
            }
        }
    }

    private static void ensureUsableSpace(Path directory, long fileSize) {
        try {
            long usable = Files.getFileStore(directory).getUsableSpace();
            long required = Math.max(0L, fileSize) * 2L + MIN_FREE_DISK_HEADROOM_BYTES;
            if (usable < required) {
                throw new CompressionException(
                        CompressionErrorCodes.DISK_SPACE_LOW,
                        CompressionException.ErrorScope.JOB,
                        "磁盘可用空间不足，无法保存原图到回收站");
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Virtual or unsupported filesystems skip the pre-check and rely on I/O errors.
        }
    }

    private static CompressionException unsafeBackupPath() {
        return new CompressionException(
                CompressionErrorCodes.PATH_UNSAFE, CompressionException.ErrorScope.ATTACHMENT, "原图备份路径不安全");
    }

    private static CompressionException backupNotFound(@Nullable Throwable cause) {
        return new CompressionException(
                CompressionErrorCodes.BACKUP_NOT_FOUND, CompressionException.ErrorScope.ATTACHMENT, "原图备份文件不存在", cause);
    }
}
