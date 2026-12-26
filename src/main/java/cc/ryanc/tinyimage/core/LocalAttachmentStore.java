package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.attachment.ThumbnailSize;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.core.extension.attachment.Constant;
import run.halo.app.infra.BackupRootGetter;
import run.halo.app.plugin.PluginsRootGetter;

@Slf4j
@Component
public class LocalAttachmentStore implements AttachmentContentStore {

    private static final String WORK_DIR_PROPERTY = "halo.work-dir";

    private static final long MIN_FREE_DISK_HEADROOM_BYTES = 5L * 1024 * 1024;

    @Nullable
    private final Environment environment;

    @Nullable
    private final PluginsRootGetter pluginsRootGetter;

    @Nullable
    private final BackupRootGetter backupRootGetter;

    @Autowired
    public LocalAttachmentStore(
            Environment environment,
            ObjectProvider<PluginsRootGetter> pluginsRootGetterProvider,
            ObjectProvider<BackupRootGetter> backupRootGetterProvider) {
        this.environment = environment;
        this.pluginsRootGetter = pluginsRootGetterProvider.getIfAvailable();
        this.backupRootGetter = backupRootGetterProvider.getIfAvailable();
    }

    LocalAttachmentStore(
            @Nullable Environment environment,
            @Nullable PluginsRootGetter pluginsRootGetter,
            @Nullable BackupRootGetter backupRootGetter) {
        this.environment = environment;
        this.pluginsRootGetter = pluginsRootGetter;
        this.backupRootGetter = backupRootGetter;
    }

    LocalAttachmentStore(BackupRootGetter backupRootGetter) {
        this(null, null, backupRootGetter);
    }

    @Override
    public boolean supports(Attachment attachment) {
        return isLocal(attachment);
    }

    public boolean isLocal(Attachment attachment) {
        return StringUtils.hasText(AttachmentMetadata.annotation(attachment, Constant.LOCAL_REL_PATH_ANNO_KEY));
    }

    @Override
    public Mono<Path> resolveReadableFile(Attachment attachment) {
        return Mono.fromCallable(() -> resolveBlocking(attachment)).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Path resolveBlocking(Attachment attachment) {
        var relativePath = AttachmentMetadata.annotation(attachment, Constant.LOCAL_REL_PATH_ANNO_KEY);
        if (!StringUtils.hasText(relativePath)) {
            throw new CompressionException(
                    CompressionErrorCodes.STORAGE_UNSUPPORTED,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "当前存储策略不支持直接压缩");
        }
        Path relative;
        try {
            relative = Path.of(relativePath);
        } catch (RuntimeException error) {
            throw unsafePath();
        }
        if (relative.isAbsolute()) {
            throw unsafePath();
        }
        Path root = attachmentsRoot();
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root)) {
            throw unsafePath();
        }
        try {
            Path realRoot = root.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot) || !Files.isRegularFile(realCandidate)) {
                throw unsafePath();
            }
            return realCandidate;
        } catch (NoSuchFileException error) {
            throw new CompressionException(
                    CompressionErrorCodes.FILE_NOT_FOUND,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "附件原文件不存在",
                    error);
        } catch (IOException error) {
            throw new CompressionException(
                    CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法读取附件原文件", error);
        }
    }

    @Override
    public Mono<Path> createBackup(Path target) {
        return Mono.fromCallable(() -> createBackupBlocking(target)).subscribeOn(Schedulers.boundedElastic());
    }

    public Path createBackupBlocking(Path target) {
        Path backup = null;
        try {
            ensureUsableSpace(target.getParent(), Files.size(target));
            backup = Files.createTempFile(target.getParent(), ".tinyimage-backup-", ".tmp");
            try {
                Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (UnsupportedOperationException error) {
                Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            return backup;
        } catch (CompressionException error) {
            deleteQuietly(backup);
            throw error;
        } catch (IOException error) {
            deleteQuietly(backup);
            throw fileIo("无法备份附件原文件", error);
        }
    }

    @Override
    public Mono<Void> replaceFile(Path target, Path replacement) {
        return Mono.fromRunnable(() -> installBlocking(target, replacement))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public void installBlocking(Path target, Path compressedFile) {
        Path temp = null;
        try {
            ensureUsableSpace(target.getParent(), Files.size(compressedFile));
            temp = Files.createTempFile(target.getParent(), ".tinyimage-new-", ".tmp");
            Files.copy(compressedFile, temp, StandardCopyOption.REPLACE_EXISTING);
            copyPermissions(target, temp);
            moveReplacing(temp, target);
            temp = null;
        } catch (CompressionException error) {
            throw error;
        } catch (IOException error) {
            throw fileIo("无法替换附件原文件", error);
        } finally {
            deleteQuietly(temp);
        }
    }

    @Override
    public Mono<Void> restoreBackup(Path target, Path backup) {
        return Mono.fromRunnable(() -> restoreBlocking(target, backup))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public void restoreBlocking(Path target, @Nullable Path backup) {
        if (backup == null || !Files.exists(backup)) {
            return;
        }
        try {
            moveReplacing(backup, target);
        } catch (IOException error) {
            log.error("Failed to restore original attachment file from backup");
            throw fileIo("无法恢复附件原文件", error);
        }
    }

    @Override
    public Mono<Void> invalidateDerivedAssets(Path target) {
        return Mono.fromRunnable(() -> deleteThumbnails(target))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    public void deleteThumbnails(Path attachmentPath) {
        try {
            Path root = attachmentsRoot().toRealPath();
            Path realPath = attachmentPath.toRealPath();
            if (!realPath.startsWith(root)) {
                return;
            }
            Path relative = root.relativize(realPath);
            Path thumbnailRoot = root.resolve("thumbnails");
            for (ThumbnailSize size : ThumbnailSize.values()) {
                Path thumbnail = thumbnailRoot
                        .resolve("w" + size.getWidth())
                        .resolve(relative)
                        .normalize();
                if (thumbnail.startsWith(thumbnailRoot)) {
                    Files.deleteIfExists(thumbnail);
                }
            }
        } catch (IOException error) {
            log.warn("Failed to remove stale thumbnails for compressed attachment: {}", error.getMessage());
        }
    }

    @Override
    public void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary files.
        }
    }

    Path attachmentsRoot() {
        Path workDir = resolveWorkDir();
        return workDir.resolve("attachments").normalize();
    }

    private Path resolveWorkDir() {
        if (environment != null) {
            var configuredWorkDir = environment.getProperty(WORK_DIR_PROPERTY);
            if (StringUtils.hasText(configuredWorkDir)) {
                return Path.of(configuredWorkDir.trim()).toAbsolutePath().normalize();
            }
        }
        if (pluginsRootGetter != null) {
            Path pluginsRoot = pluginsRootGetter.get();
            if (pluginsRoot != null && pluginsRoot.toAbsolutePath().normalize().getParent() != null) {
                return pluginsRoot.toAbsolutePath().normalize().getParent();
            }
        }
        if (backupRootGetter != null) {
            Path backupRoot = backupRootGetter.get();
            if (backupRoot != null && backupRoot.toAbsolutePath().normalize().getParent() != null) {
                return backupRoot.toAbsolutePath().normalize().getParent();
            }
        }
        throw new IllegalStateException("Unable to resolve Halo work directory");
    }

    private static void copyPermissions(Path source, Path target) {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(source);
            Files.setPosixFilePermissions(target, permissions);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystems keep the default permissions.
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException error) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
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
                        "磁盘可用空间不足，无法安全执行文件替换");
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Virtual or unsupported filesystems skip the pre-check and rely on I/O errors.
        }
    }

    private static CompressionException unsafePath() {
        return new CompressionException(
                CompressionErrorCodes.PATH_UNSAFE, CompressionException.ErrorScope.ATTACHMENT, "附件路径不安全");
    }

    private static CompressionException fileIo(String message, Throwable cause) {
        return new CompressionException(
                CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, message, cause);
    }
}
