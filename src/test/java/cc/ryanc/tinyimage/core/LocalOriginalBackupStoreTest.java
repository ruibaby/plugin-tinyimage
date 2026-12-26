package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import run.halo.app.plugin.PluginsRootGetter;

class LocalOriginalBackupStoreTest {

    @TempDir
    Path tempDir;

    private Path pluginsRoot;

    private LocalOriginalBackupStore store;

    @BeforeEach
    void setUp() throws IOException {
        pluginsRoot = tempDir.resolve("workdir/plugins");
        Files.createDirectories(pluginsRoot);
        var pluginsRootGetter = mock(PluginsRootGetter.class);
        when(pluginsRootGetter.get()).thenReturn(pluginsRoot);
        store = new LocalOriginalBackupStore(new MockEnvironment(), pluginsRootGetter, null);
    }

    @Test
    void savesResolvesDeletesAndEmptiesBackupsUnderPluginTrashDirectory() throws IOException {
        var source = tempDir.resolve("original.png");
        Files.writeString(source, "original-bytes");

        var stored = store.save("rec-1", source).block();
        assertThat(stored).isNotNull();
        assertThat(stored.fileName()).isEqualTo("rec-1.orig");
        assertThat(stored.size()).isEqualTo("original-bytes".length());

        var resolved = store.resolveReadableBackup(stored.fileName()).block();
        assertThat(resolved).isNotNull();
        assertThat(resolved).startsWith(pluginsRoot.resolve("tinyimage/trash").toRealPath());
        assertThat(Files.readString(resolved)).isEqualTo("original-bytes");
        assertThat(store.exists(stored.fileName()).block()).isTrue();

        var stored2 = store.save("rec-2", source).block();
        assertThat(stored2).isNotNull();

        store.delete(stored.fileName()).block();
        assertThat(store.exists(stored.fileName()).block()).isFalse();
        assertThat(store.exists("../secret.txt").block()).isFalse();
        assertThatThrownBy(() -> store.resolveReadableBackup(stored.fileName()).block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.BACKUP_NOT_FOUND));

        store.deleteAll().block();
        assertThatThrownBy(() -> store.resolveReadableBackup(stored2.fileName()).block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.BACKUP_NOT_FOUND));
    }

    @Test
    void rejectsPathTraversalAndSymlinkEscapes() throws IOException {
        var outside = tempDir.resolve("secret.txt");
        Files.writeString(outside, "top-secret");

        assertThatThrownBy(() -> store.resolveReadableBackup("../secret.txt").block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.PATH_UNSAFE));

        assertThatThrownBy(() -> store.save("../escape", outside).block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.PATH_UNSAFE));

        var trashDir = pluginsRoot.resolve("tinyimage/trash");
        Files.createDirectories(trashDir);
        var link = trashDir.resolve("escape.orig");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException error) {
            return;
        }
        assertThatThrownBy(() -> store.resolveReadableBackup("escape.orig").block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.PATH_UNSAFE));
    }

    @Test
    void preservesExistingBackupInsteadOfOverwritingDuringRecovery() throws IOException {
        var realOriginal = tempDir.resolve("real-original.png");
        Files.writeString(realOriginal, "genuine-original-bytes");
        var first = store.save("rec-crash", realOriginal).block();
        assertThat(first).isNotNull();
        assertThat(first.newlyCreated()).isTrue();

        var compressedOverwrite = tempDir.resolve("already-compressed.png");
        Files.writeString(compressedOverwrite, "small");
        var second = store.save("rec-crash", compressedOverwrite).block();
        assertThat(second).isNotNull();
        assertThat(second.newlyCreated()).isFalse();
        assertThat(second.size()).isEqualTo("genuine-original-bytes".length());

        var resolved = store.resolveReadableBackup("rec-crash.orig").block();
        assertThat(Files.readString(resolved)).isEqualTo("genuine-original-bytes");
        assertThat(store.inspectForRecord("rec-crash").block()).isNotNull();

        Files.writeString(pluginsRoot.resolve("tinyimage/trash/ignore.tmp"), "tmp");
        var backups = store.listBackups().block();
        assertThat(backups).hasSize(1);
        assertThat(backups.get(0).fileName()).isEqualTo("rec-crash.orig");
    }

    @Test
    void throwsFileIoWhenDeleteFailsInsteadOfSwallowing() throws IOException {
        var trashDir = pluginsRoot.resolve("tinyimage/trash");
        var nonEmptyDir = trashDir.resolve("stuck.orig");
        Files.createDirectories(nonEmptyDir);
        Files.writeString(nonEmptyDir.resolve("child"), "x");

        assertThatThrownBy(() -> store.delete("stuck.orig").block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.FILE_IO));
    }
}
