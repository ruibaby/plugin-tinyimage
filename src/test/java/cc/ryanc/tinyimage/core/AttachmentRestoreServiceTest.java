package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.BackupRootGetter;

class AttachmentRestoreServiceTest {

    private static final String ATTACHMENT_NAME = "att-1";

    private static final String RECORD_NAME = "rec-1";

    @TempDir
    Path tempDir;

    private Path liveFile;

    private Path thumbnailFile;

    private ReactiveExtensionClient client;

    private CompressionJobService jobService;

    private CompressionRecordStore recordStore;

    private LocalOriginalBackupStore originalBackupStore;

    private AttachmentRestoreService service;

    private boolean updateFails;

    @BeforeEach
    void setUp() throws IOException {
        var workDir = tempDir.resolve("workdir");
        var backupRoot = workDir.resolve("backup");
        var attachmentsRoot = workDir.resolve("attachments");
        Files.createDirectories(backupRoot);
        Files.createDirectories(attachmentsRoot.resolve("images"));
        liveFile = attachmentsRoot.resolve("images/photo.png");
        Files.writeString(liveFile, "small");
        thumbnailFile = attachmentsRoot.resolve("thumbnails/w400/images/photo.png");
        Files.createDirectories(thumbnailFile.getParent());
        Files.writeString(thumbnailFile, "stale-thumb");

        var backupRootGetter = mock(BackupRootGetter.class);
        when(backupRootGetter.get()).thenReturn(backupRoot);
        var contentStore = new LocalAttachmentStore(backupRootGetter);
        originalBackupStore = new LocalOriginalBackupStore(backupRootGetter);

        client = mock(ReactiveExtensionClient.class);
        var updateHelper = new ExtensionUpdateHelper(client);
        jobService = mock(CompressionJobService.class);
        recordStore = mock(CompressionRecordStore.class);
        when(jobService.tryAcquireAttachment(ATTACHMENT_NAME)).thenReturn(true);
        when(client.fetch(Attachment.class, ATTACHMENT_NAME)).thenAnswer(inv -> Mono.just(compressedAttachment()));
        when(client.update(any(Attachment.class))).thenAnswer(inv -> {
            if (updateFails) {
                return Mono.error(new IllegalStateException("metadata update error"));
            }
            return Mono.just(inv.getArgument(0));
        });
        when(recordStore.markRestored(eq(RECORD_NAME), any(Instant.class)))
                .thenReturn(Mono.just(recordWithBackup("rec-1.orig", 22L)));
        when(recordStore.markRestoredKeepingBackup(eq(RECORD_NAME), any(Instant.class)))
                .thenReturn(Mono.just(recordWithBackup("rec-1.orig", 22L)));
        when(recordStore.clearBackup(any())).thenReturn(Mono.just(recordWithBackup(null, null)));
        when(recordStore.find(any())).thenReturn(Mono.empty());

        service = new AttachmentRestoreService(
                client, updateHelper, jobService, contentStore, recordStore, originalBackupStore);
    }

    @Test
    void restoresOriginalFileClearsAnnotationsInvalidatesThumbnailsAndDeletesBackup() throws IOException {
        var originalTemp = tempDir.resolve("orig.png");
        Files.writeString(originalTemp, "original-image-content");
        var stored = originalBackupStore.saveBlocking(RECORD_NAME, originalTemp);
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup(stored.fileName(), stored.size())));

        var summary = service.restoreRecords(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.succeeded()).isEqualTo(1);
        assertThat(summary.bytes()).isEqualTo(stored.size());
        assertThat(Files.readString(liveFile)).isEqualTo("original-image-content");
        assertThat(thumbnailFile).doesNotExist();
        assertThat(originalBackupStore.trashRoot().resolve(stored.fileName())).doesNotExist();

        var captor = ArgumentCaptor.forClass(Attachment.class);
        verify(client).update(captor.capture());
        var updated = captor.getValue();
        assertThat(updated.getSpec().getSize()).isEqualTo(stored.size());
        assertThat(AttachmentMetadata.status(updated)).isEqualTo(AttachmentMetadata.STATUS_RESTORED);
        assertThat(updated.getMetadata().getLabels())
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_RESTORED)
                .doesNotContainKeys(AttachmentMetadata.PROVIDER, AttachmentMetadata.RESIZED);
        assertThat(updated.getMetadata().getAnnotations())
                .containsEntry("storage.halo.run/local-relative-path", "images/photo.png")
                .doesNotContainKeys(
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT);
        verify(recordStore).markRestored(eq(RECORD_NAME), any(Instant.class));
        verify(jobService).releaseAttachment(ATTACHMENT_NAME);
    }

    @Test
    void rollsBackCompressedFileAndPreservesTrashBackupWhenRestoreIsCancelledBeforeCommit() throws Exception {
        var originalTemp = tempDir.resolve("orig.png");
        Files.writeString(originalTemp, "original-image-content");
        var stored = originalBackupStore.saveBlocking(RECORD_NAME, originalTemp);
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup(stored.fileName(), stored.size())));
        var updateEntered = new java.util.concurrent.CountDownLatch(1);
        when(client.update(any(Attachment.class))).thenAnswer(inv -> {
            updateEntered.countDown();
            return Mono.never();
        });

        var disposable = service.restoreRecords(List.of(RECORD_NAME)).subscribe();
        assertThat(updateEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                .isTrue();
        assertThat(Files.readString(liveFile)).isEqualTo("original-image-content");

        disposable.dispose();

        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline && !"small".equals(Files.readString(liveFile))) {
            Thread.sleep(25);
        }
        assertThat(Files.readString(liveFile)).isEqualTo("small");
        assertThat(originalBackupStore.trashRoot().resolve(stored.fileName())).exists();
    }

    @Test
    void rollsBackLiveFileAndKeepsTrashBackupWhenMetadataUpdateFails() throws IOException {
        updateFails = true;
        var originalTemp = tempDir.resolve("orig.png");
        Files.writeString(originalTemp, "original-image-content");
        var stored = originalBackupStore.saveBlocking(RECORD_NAME, originalTemp);
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup(stored.fileName(), stored.size())));

        var summary = service.restoreRecords(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.failed()).isEqualTo(1);
        assertThat(Files.readString(liveFile)).isEqualTo("small");
        assertThat(originalBackupStore.trashRoot().resolve(stored.fileName())).exists();
        verify(recordStore, never()).markRestored(any(), any());
        verify(jobService).releaseAttachment(ATTACHMENT_NAME);
    }

    @Test
    void clearsStaleRecordMetadataWhenBackupFileMissingOnDisk() {
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup("missing.orig", 100L)));

        var summary = service.restoreRecords(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.failed()).isEqualTo(1);
        verify(recordStore).clearBackup(RECORD_NAME);
    }

    @Test
    void deletesSingleBackupAndEmptiesTrashWithoutTouchingAttachment() throws IOException {
        var orig1 = tempDir.resolve("orig1.png");
        Files.writeString(orig1, "original-1");
        var stored1 = originalBackupStore.saveBlocking("rec-1", orig1);
        var stored2 = originalBackupStore.saveBlocking("rec-2", orig1);

        when(recordStore.find("rec-1")).thenReturn(Mono.just(recordWithBackup(stored1.fileName(), stored1.size())));

        var deleteSummary = service.deleteBackups(List.of("rec-1")).block();
        assertThat(deleteSummary).isNotNull();
        assertThat(deleteSummary.succeeded()).isEqualTo(1);
        assertThat(deleteSummary.bytes()).isEqualTo(stored1.size());
        assertThat(originalBackupStore.trashRoot().resolve(stored1.fileName())).doesNotExist();
        verify(recordStore).clearBackup("rec-1");
        assertThat(Files.readString(liveFile)).isEqualTo("small");

        var rec2 = recordWithBackup(stored2.fileName(), stored2.size());
        rec2.getMetadata().setName("rec-2");
        when(recordStore.listBackups()).thenReturn(Flux.just(rec2));

        var emptySummary = service.emptyTrash().block();
        assertThat(emptySummary).isNotNull();
        assertThat(emptySummary.deletedCount()).isEqualTo(1);
        assertThat(emptySummary.freedBytes()).isEqualTo(stored2.size());
        assertThat(originalBackupStore.trashRoot().resolve(stored2.fileName())).doesNotExist();
        verify(recordStore).clearBackup("rec-2");
    }

    @Test
    void emptyTrashSkipsBusyAndInFlightBackupsWhileCleaningOrphans() throws IOException {
        var orig = tempDir.resolve("orig-concurrent.png");
        Files.writeString(orig, "original-bytes");
        var busyBackup = originalBackupStore.saveBlocking("rec-busy", orig);
        var inFlightBackup = originalBackupStore.saveBlocking("rec-inflight", orig);
        var orphanBackup = originalBackupStore.saveBlocking("rec-orphan", orig);

        var busyRec = recordWithBackup(busyBackup.fileName(), busyBackup.size());
        busyRec.getMetadata().setName("rec-busy");
        busyRec.getSpec().setAttachmentName("att-busy");
        when(jobService.tryAcquireAttachment("att-busy")).thenReturn(false);

        var inFlightRec = recordWithBackup(null, null);
        inFlightRec.getMetadata().setName("rec-inflight");
        inFlightRec.getSpec().setAttachmentName("att-inflight");
        inFlightRec.getSpec().setStatus(CompressionStatus.RUNNING);
        when(recordStore.find("rec-inflight")).thenReturn(Mono.just(inFlightRec));
        when(recordStore.find("rec-orphan")).thenReturn(Mono.empty());
        when(recordStore.listBackups()).thenReturn(Flux.just(busyRec));

        var summary = service.emptyTrash().block();
        assertThat(summary).isNotNull();
        assertThat(summary.deletedCount()).isEqualTo(1);
        assertThat(summary.freedBytes()).isEqualTo(orphanBackup.size());
        // Busy and in-flight backups must NOT be deleted; genuine orphan IS deleted
        assertThat(originalBackupStore.trashRoot().resolve(busyBackup.fileName()))
                .exists();
        assertThat(originalBackupStore.trashRoot().resolve(inFlightBackup.fileName()))
                .exists();
        assertThat(originalBackupStore.trashRoot().resolve(orphanBackup.fileName()))
                .doesNotExist();
        verify(recordStore, never()).clearBackup("rec-busy");
    }

    @Test
    void keepsBackupReferenceWhenDeletingConsumedBackupFailsAfterRestore() throws IOException {
        var originalTemp = tempDir.resolve("orig.png");
        Files.writeString(originalTemp, "original-image-content");
        var stored = originalBackupStore.saveBlocking(RECORD_NAME, originalTemp);

        var backupPath = originalBackupStore.trashRoot().resolve(stored.fileName());
        var failingDeleteBackupStore = mock(OriginalBackupStore.class);
        when(failingDeleteBackupStore.resolveReadableBackup(stored.fileName())).thenReturn(Mono.just(backupPath));
        when(failingDeleteBackupStore.delete(stored.fileName()))
                .thenReturn(Mono.error(new RuntimeException("disk locked")));
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup(stored.fileName(), stored.size())));

        var backupRootGetter = mock(BackupRootGetter.class);
        when(backupRootGetter.get()).thenReturn(tempDir.resolve("workdir/backup"));
        var customService = new AttachmentRestoreService(
                client,
                new ExtensionUpdateHelper(client),
                jobService,
                new LocalAttachmentStore(backupRootGetter),
                recordStore,
                failingDeleteBackupStore);

        var summary = customService.restoreRecords(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.succeeded()).isEqualTo(1);
        verify(recordStore).markRestoredKeepingBackup(eq(RECORD_NAME), any(Instant.class));
        verify(recordStore, never()).markRestored(eq(RECORD_NAME), any(Instant.class));
    }

    @Test
    void deleteBackupFailsWithoutClearingRecordWhenFileDeletionFails() throws IOException {
        var stuckDir = originalBackupStore.trashRoot().resolve("stuck.orig");
        Files.createDirectories(stuckDir);
        Files.writeString(stuckDir.resolve("child"), "x");
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup("stuck.orig", 10L)));

        var summary = service.deleteBackups(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.failed()).isEqualTo(1);
        assertThat(summary.succeeded()).isEqualTo(0);
        verify(recordStore, never()).clearBackup(RECORD_NAME);
    }

    @Test
    void reportsRestoreSucceededWhenAttachmentCommittedEvenIfRecordUpdateFails() throws IOException {
        var originalTemp = tempDir.resolve("orig.png");
        Files.writeString(originalTemp, "original-image-content");
        var stored = originalBackupStore.saveBlocking(RECORD_NAME, originalTemp);
        when(recordStore.find(RECORD_NAME)).thenReturn(Mono.just(recordWithBackup(stored.fileName(), stored.size())));
        when(recordStore.markRestored(eq(RECORD_NAME), any(Instant.class)))
                .thenReturn(Mono.error(new IllegalStateException("record store transiently unavailable")));

        var summary = service.restoreRecords(List.of(RECORD_NAME)).block();

        assertThat(summary).isNotNull();
        assertThat(summary.succeeded()).isEqualTo(1);
        assertThat(summary.failed()).isEqualTo(0);
        assertThat(Files.readString(liveFile)).isEqualTo("original-image-content");
    }

    private static Attachment compressedAttachment() {
        var attachment = new Attachment();
        var metadata = new Metadata();
        metadata.setName(ATTACHMENT_NAME);
        var annotations = new HashMap<String, String>();
        annotations.put("storage.halo.run/local-relative-path", "images/photo.png");
        metadata.setAnnotations(annotations);
        attachment.setMetadata(metadata);
        AttachmentMetadata.markCompressed(attachment, "tinypng", 22L, 5L, Instant.now(), true);
        var spec = new Attachment.AttachmentSpec();
        spec.setDisplayName("photo.png");
        spec.setMediaType("image/png");
        spec.setSize(5L);
        attachment.setSpec(spec);
        return attachment;
    }

    private static CompressionRecord recordWithBackup(String backupFileName, Long backupSize) {
        var record = new CompressionRecord();
        var metadata = new Metadata();
        metadata.setName(RECORD_NAME);
        record.setMetadata(metadata);
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName(ATTACHMENT_NAME);
        spec.setDisplayName("photo.png");
        spec.setMediaType("image/png");
        spec.setProvider("tinypng");
        spec.setStatus(CompressionStatus.COMPRESSED);
        spec.setOriginalSize(22L);
        spec.setCompressedSize(5L);
        spec.setSavedBytes(17L);
        spec.setBackupFileName(backupFileName);
        spec.setBackupSize(backupSize);
        record.setSpec(spec);
        return record;
    }
}
