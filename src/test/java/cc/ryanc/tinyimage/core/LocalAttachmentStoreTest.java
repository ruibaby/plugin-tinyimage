package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.mock.env.MockEnvironment;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.infra.BackupRootGetter;
import run.halo.app.plugin.PluginsRootGetter;

class LocalAttachmentStoreTest {

    @TempDir
    Path tempDir;

    private Path attachmentsRoot;

    private LocalAttachmentStore store;

    @BeforeEach
    void setUp() throws IOException {
        var workDir = tempDir.resolve("workdir");
        var backupRoot = workDir.resolve("backup");
        attachmentsRoot = workDir.resolve("attachments");
        Files.createDirectories(backupRoot);
        Files.createDirectories(attachmentsRoot);
        var env = new MockEnvironment().withProperty("halo.work-dir", workDir.toString());
        var backupRootGetter = Mockito.mock(BackupRootGetter.class);
        when(backupRootGetter.get()).thenReturn(tempDir.resolve("custom-nas-backup"));
        store = new LocalAttachmentStore(env, null, backupRootGetter);
    }

    @Test
    void prefersHaloWorkDirOverBackupRoot() throws IOException {
        var file = attachmentsRoot.resolve("2026/12/photo.png");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "image");

        assertThat(store.resolveBlocking(attachment("2026/12/photo.png"))).isEqualTo(file.toRealPath());

        var altWorkDir = tempDir.resolve("alt-workdir");
        var pluginsRoot = altWorkDir.resolve("plugins");
        Files.createDirectories(pluginsRoot);
        var pluginsRootGetter = Mockito.mock(PluginsRootGetter.class);
        when(pluginsRootGetter.get()).thenReturn(pluginsRoot);
        var fallbackStore = new LocalAttachmentStore(new MockEnvironment(), pluginsRootGetter, null);
        assertThat(fallbackStore.attachmentsRoot())
                .isEqualTo(altWorkDir.resolve("attachments").toAbsolutePath().normalize());
    }

    @Test
    void resolvesLocalFilePathAndRejectsTraversal() throws IOException {
        var file = attachmentsRoot.resolve("2026/12/photo.png");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "image");

        assertThat(store.supports(attachment("2026/12/photo.png"))).isTrue();
        assertThat(store.supports(attachment(null))).isFalse();
        assertThat(store.resolveBlocking(attachment("2026/12/photo.png"))).isEqualTo(file.toRealPath());

        assertCompressionError(
                () -> store.resolveBlocking(attachment("../backup/secret.txt")), CompressionErrorCodes.PATH_UNSAFE);
        assertCompressionError(
                () -> store.resolveBlocking(attachment("/etc/passwd")), CompressionErrorCodes.PATH_UNSAFE);
        assertCompressionError(
                () -> store.resolveBlocking(attachment("missing.png")), CompressionErrorCodes.FILE_NOT_FOUND);
    }

    @Test
    void rejectsSymlinkEscapingAttachmentsRoot() throws IOException {
        var outside = tempDir.resolve("outside.txt");
        Files.writeString(outside, "secret");
        var link = attachmentsRoot.resolve("link.png");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException error) {
            return;
        }

        assertCompressionError(() -> store.resolveBlocking(attachment("link.png")), CompressionErrorCodes.PATH_UNSAFE);
    }

    @Test
    void backsUpInstallsAndRestoresAtomically() throws IOException {
        var target = attachmentsRoot.resolve("image.png");
        Files.writeString(target, "original");

        var backup = store.createBackupBlocking(target);
        var compressed = Files.createTempFile("tinyimage-compressed-", ".png");
        Files.writeString(compressed, "compressed");
        store.installBlocking(target, compressed);

        assertThat(Files.readString(target)).isEqualTo("compressed");
        assertThat(Files.readString(backup)).isEqualTo("original");

        store.restoreBlocking(target, backup);
        assertThat(Files.readString(target)).isEqualTo("original");
        assertThat(Files.exists(backup)).isFalse();
        store.deleteQuietly(compressed);
    }

    @Test
    void deletesAllGeneratedThumbnailSizes() throws IOException {
        var target = attachmentsRoot.resolve("folder/image.png");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "image");
        for (var width : new int[] {400, 800, 1200, 1600}) {
            var thumbnail = attachmentsRoot.resolve("thumbnails/w" + width + "/folder/image.png");
            Files.createDirectories(thumbnail.getParent());
            Files.writeString(thumbnail, "thumb");
        }

        store.deleteThumbnails(target);

        for (var width : new int[] {400, 800, 1200, 1600}) {
            assertThat(attachmentsRoot.resolve("thumbnails/w" + width + "/folder/image.png"))
                    .doesNotExist();
        }
        assertThat(target).exists();
    }

    private static Attachment attachment(String relativePath) {
        var attachment = new Attachment();
        var metadata = new run.halo.app.extension.Metadata();
        metadata.setName("image");
        var annotations = new HashMap<String, String>();
        if (relativePath != null) {
            annotations.put("storage.halo.run/local-relative-path", relativePath);
        }
        metadata.setAnnotations(annotations);
        attachment.setMetadata(metadata);
        return attachment;
    }

    private static void assertCompressionError(ThrowingRunnable action, String expectedCode) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        error -> assertThat(error.getCode()).isEqualTo(expectedCode));
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
