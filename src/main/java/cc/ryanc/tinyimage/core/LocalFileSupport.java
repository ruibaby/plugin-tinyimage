package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;
import run.halo.app.infra.BackupRootGetter;
import run.halo.app.plugin.PluginsRootGetter;

final class LocalFileSupport {

    private static final String WORK_DIR_PROPERTY = "halo.work-dir";

    private static final long MIN_FREE_DISK_HEADROOM_BYTES = 5L * 1024 * 1024;

    private LocalFileSupport() {}

    static Path resolveWorkDir(
            @Nullable Environment environment,
            @Nullable PluginsRootGetter pluginsRootGetter,
            @Nullable BackupRootGetter backupRootGetter) {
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

    static Path resolvePluginsRoot(
            @Nullable Environment environment,
            @Nullable PluginsRootGetter pluginsRootGetter,
            @Nullable BackupRootGetter backupRootGetter) {
        if (pluginsRootGetter != null) {
            Path pluginsRoot = pluginsRootGetter.get();
            if (pluginsRoot != null) {
                return pluginsRoot.toAbsolutePath().normalize();
            }
        }
        return resolveWorkDir(environment, null, backupRootGetter).resolve("plugins");
    }

    static void ensureUsableSpace(Path directory, long fileSize, String failureMessage) {
        try {
            long usable = Files.getFileStore(directory).getUsableSpace();
            long required = Math.max(0L, fileSize) * 2L + MIN_FREE_DISK_HEADROOM_BYTES;
            if (usable < required) {
                throw new CompressionException(
                        CompressionErrorCodes.DISK_SPACE_LOW, CompressionException.ErrorScope.JOB, failureMessage);
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Virtual or unsupported filesystems skip the pre-check and rely on I/O errors.
        }
    }

    static void deleteQuietly(@Nullable Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary files.
        }
    }
}
