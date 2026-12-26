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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.attachment.ThumbnailSize;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.core.extension.attachment.Constant;
import run.halo.app.infra.BackupRootGetter;

@Slf4j
@Component
@RequiredArgsConstructor
public class LocalAttachmentStore {

    private final BackupRootGetter backupRootGetter;

    public boolean isLocal(Attachment attachment) {
        return StringUtils.hasText(AttachmentMetadata.annotation(attachment, Constant.LOCAL_REL_PATH_ANNO_KEY));
    }

    public Mono<Path> resolve(Attachment attachment) {
        return Mono.fromCallable(() -> resolveBlocking(attachment)).subscribeOn(Schedulers.boundedElastic());
    }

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
            throw unsafePath(attachment);
        }
        if (relative.isAbsolute()) {
            throw unsafePath(attachment);
        }
        Path root = attachmentsRoot();
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root)) {
            throw unsafePath(attachment);
        }
        try {
            Path realRoot = root.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot) || !Files.isRegularFile(realCandidate)) {
                throw unsafePath(attachment);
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

    public Path createBackup(Path target) {
        Path backup = null;
        try {
            backup = Files.createTempFile(target.getParent(), ".tinyimage-backup-", ".tmp");
            try {
                Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (UnsupportedOperationException error) {
                Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            return backup;
        } catch (IOException error) {
            deleteQuietly(backup);
            throw fileIo("无法备份附件原文件", error);
        }
    }

    public void install(Path target, Path compressedFile) {
        Path temp = null;
        try {
            temp = Files.createTempFile(target.getParent(), ".tinyimage-new-", ".tmp");
            Files.copy(compressedFile, temp, StandardCopyOption.REPLACE_EXISTING);
            copyPermissions(target, temp);
            moveReplacing(temp, target);
            temp = null;
        } catch (IOException error) {
            throw fileIo("无法替换附件原文件", error);
        } finally {
            deleteQuietly(temp);
        }
    }

    public void restore(Path target, Path backup) {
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

    public void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary files.
        }
    }

    private Path attachmentsRoot() {
        Path backupRoot = backupRootGetter.get().toAbsolutePath().normalize();
        Path workDir = backupRoot.getParent();
        if (workDir == null) {
            throw new IllegalStateException("Unable to resolve Halo work directory");
        }
        return workDir.resolve("attachments").normalize();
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

    private static CompressionException unsafePath(Attachment attachment) {
        return new CompressionException(
                CompressionErrorCodes.PATH_UNSAFE, CompressionException.ErrorScope.ATTACHMENT, "附件路径不安全");
    }

    private static CompressionException fileIo(String message, Throwable cause) {
        return new CompressionException(
                CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, message, cause);
    }
}
