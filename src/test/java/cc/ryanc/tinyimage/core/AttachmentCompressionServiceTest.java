package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.CompressionResult;
import cc.ryanc.tinyimage.provider.ProviderQuota;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.OptimisticLockingFailureException;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.BackupRootGetter;

class AttachmentCompressionServiceTest {

    private static final String ATTACHMENT_NAME = "attachment-1";

    private static final String RECORD_NAME = "record-1";

    private static final String PROVIDER_ID = "tinypng";

    @TempDir
    Path tempDir;

    private Path sourceFile;

    private ReactiveExtensionClient client;

    private CompressionProvider provider;

    private CompressionRecordStore recordStore;

    private LocalOriginalBackupStore originalBackupStore;

    private AttachmentCompressionService service;

    private boolean updateFails;

    private AtomicInteger conflictFailures;

    @BeforeEach
    void setUp() throws IOException {
        var workDir = tempDir.resolve("workdir");
        var backupRoot = workDir.resolve("backup");
        var attachmentsRoot = workDir.resolve("attachments");
        Files.createDirectories(backupRoot);
        Files.createDirectories(attachmentsRoot.resolve("images"));
        sourceFile = attachmentsRoot.resolve("images/original.png");
        Files.writeString(sourceFile, "original-image-content");
        var backupRootGetter = mock(BackupRootGetter.class);
        when(backupRootGetter.get()).thenReturn(backupRoot);
        var localStore = new LocalAttachmentStore(backupRootGetter);
        originalBackupStore = new LocalOriginalBackupStore(backupRootGetter);

        client = mock(ReactiveExtensionClient.class);
        var updateHelper = new ExtensionUpdateHelper(client);
        provider = mock(CompressionProvider.class);
        recordStore = mock(CompressionRecordStore.class);
        var registry = mock(CompressionProviderRegistry.class);
        when(registry.find(PROVIDER_ID)).thenReturn(Optional.of(provider));
        when(provider.supports("image/png")).thenReturn(true);
        when(provider.displayName()).thenReturn("TinyPNG");
        when(provider.maxInputSizeBytes()).thenReturn(500L * 1024 * 1024);
        conflictFailures = new AtomicInteger(0);
        when(client.fetch(Attachment.class, ATTACHMENT_NAME)).thenAnswer(invocation -> Mono.just(copyAttachment()));
        when(client.update(any(Attachment.class))).thenAnswer(invocation -> {
            if (updateFails) {
                return Mono.error(new IllegalStateException("update failed"));
            }
            if (conflictFailures.getAndDecrement() > 0) {
                return Mono.error(new OptimisticLockingFailureException("version mismatch"));
            }
            return Mono.just(invocation.getArgument(0));
        });
        when(recordStore.markRunning(eq(RECORD_NAME), any(Instant.class))).thenReturn(Mono.just(record()));
        when(recordStore.markCompressed(
                        anyString(),
                        anyString(),
                        anyLong(),
                        anyLong(),
                        any(),
                        any(),
                        any(),
                        any(),
                        anyBoolean(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any()))
                .thenReturn(Mono.just(record()));
        when(recordStore.markSkipped(
                        anyString(),
                        anyString(),
                        anyLong(),
                        anyLong(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any()))
                .thenReturn(Mono.just(record()));
        when(recordStore.markFailed(anyString(), anyString(), anyString())).thenReturn(Mono.just(record()));
        when(recordStore.requeueForRecovery(anyString())).thenReturn(Mono.just(record()));
        when(recordStore.markCompressedFromAttachment(anyString(), anyString(), any(Attachment.class)))
                .thenReturn(Mono.just(record()));
        when(recordStore.markCompressedFromAttachment(anyString(), anyString(), any(Attachment.class), any()))
                .thenReturn(Mono.just(record()));

        service = new AttachmentCompressionService(
                client, updateHelper, registry, recordStore, localStore, originalBackupStore);
    }

    @Test
    void replacesFileUpdatesSizeLabelsAndAnnotationsWhenSmaller() throws IOException {
        var compressed = Files.createTempFile("tinyimage-result-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID,
                        compressed,
                        "image/png",
                        22,
                        5,
                        2000,
                        1000,
                        1000,
                        500,
                        new ProviderQuota(12, "2026-12", 500),
                        true)));

        var outcome = service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome).isNotNull();
        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.COMPLETED);
        assertThat(Files.readString(sourceFile)).isEqualTo("small");
        var captor = ArgumentCaptor.forClass(Attachment.class);
        verify(client).update(captor.capture());
        var updated = captor.getValue();
        assertThat(updated.getSpec().getSize()).isEqualTo(5);
        assertThat(updated.getMetadata().getLabels())
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_COMPRESSED)
                .containsEntry(AttachmentMetadata.PROVIDER, PROVIDER_ID)
                .containsEntry(AttachmentMetadata.RESIZED, "true");
        assertThat(updated.getMetadata().getAnnotations())
                .containsEntry(AttachmentMetadata.ORIGINAL_SIZE, "22")
                .containsEntry(AttachmentMetadata.SAVED_BYTES, "17")
                .doesNotContainKeys(AttachmentMetadata.STATUS, AttachmentMetadata.PROVIDER, AttachmentMetadata.RESIZED);
        var backupCaptor = ArgumentCaptor.forClass(OriginalBackupStore.StoredBackup.class);
        verify(recordStore)
                .markCompressed(
                        eq(RECORD_NAME),
                        eq(PROVIDER_ID),
                        eq(22L),
                        eq(5L),
                        eq(2000),
                        eq(1000),
                        eq(1000),
                        eq(500),
                        eq(true),
                        eq(12),
                        eq("2026-12"),
                        any(Instant.class),
                        any(Instant.class),
                        backupCaptor.capture());
        var storedBackup = backupCaptor.getValue();
        assertThat(storedBackup).isNotNull();
        assertThat(storedBackup.size()).isEqualTo(22L);
        assertThat(Files.readString(originalBackupStore.resolveReadableBackupBlocking(storedBackup.fileName())))
                .isEqualTo("original-image-content");
    }

    @Test
    void skipsSavingOriginalBackupWhenBackupOptionIsDisabled() throws IOException {
        var compressed = Files.createTempFile("tinyimage-result-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, compressed, "image/png", 22, 5, 100, 80, 100, 80, 12, "2026-12")));

        var outcome = service.process(
                        RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID, CompressionOptions.defaults(), false, false)
                .block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.COMPLETED);
        var backupCaptor = ArgumentCaptor.forClass(OriginalBackupStore.StoredBackup.class);
        verify(recordStore)
                .markCompressed(
                        eq(RECORD_NAME),
                        eq(PROVIDER_ID),
                        eq(22L),
                        eq(5L),
                        any(),
                        any(),
                        any(),
                        any(),
                        eq(false),
                        eq(12),
                        eq("2026-12"),
                        any(Instant.class),
                        any(Instant.class),
                        backupCaptor.capture());
        assertThat(backupCaptor.getValue()).isNull();
    }

    @Test
    void retriesOnOptimisticLockConflictWithoutRollingBack() throws IOException {
        conflictFailures.set(2);
        var compressed = Files.createTempFile("tinyimage-result-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, compressed, "image/png", 22, 5, 100, 80, 100, 80, 12, "2026-12")));

        var outcome = service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.COMPLETED);
        assertThat(Files.readString(sourceFile)).isEqualTo("small");
        verify(client, times(3)).update(any(Attachment.class));
    }

    @Test
    void keepsOriginalFileAndMarksSkippedWhenNotImproved() throws IOException {
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, null, "image/png", 22, 30, 100, 80, 100, 80, 12, "2026-12")));

        service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(Files.readString(sourceFile)).isEqualTo("original-image-content");
        var captor = ArgumentCaptor.forClass(Attachment.class);
        verify(client).update(captor.capture());
        assertThat(captor.getValue().getSpec().getSize()).isEqualTo(22);
        assertThat(captor.getValue().getMetadata().getLabels())
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_SKIPPED)
                .containsEntry(AttachmentMetadata.PROVIDER, PROVIDER_ID);
        assertThat(captor.getValue().getMetadata().getAnnotations())
                .containsEntry(AttachmentMetadata.SAVED_BYTES, "0")
                .doesNotContainKey(AttachmentMetadata.STATUS);
    }

    @Test
    void rollsBackLiveFileAndDeletesTrashBackupWhenCancelledBeforeMetadataCommit() throws Exception {
        var updateStarted = new CountDownLatch(1);
        var stalledUpdate = Sinks.<Attachment>one();
        when(client.update(any(Attachment.class))).thenAnswer(inv -> {
            updateStarted.countDown();
            return stalledUpdate.asMono();
        });

        var compressed = Files.createTempFile("tinyimage-cancel-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, compressed, "image/png", 22, 5, 100, 80, 100, 80, 12, "2026-12")));

        var subscription =
                service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).subscribe();
        assertThat(updateStarted.await(5, TimeUnit.SECONDS)).isTrue();
        // Live file has already been replaced before Attachment commit completes
        assertThat(Files.readString(sourceFile)).isEqualTo("small");

        // Cancel downstream before Attachment update commits
        subscription.dispose();

        // Rollback executes asynchronously on boundedElastic (restore live file, then delete newly created trash
        // backup)
        var trashBackup = originalBackupStore.trashRoot().resolve(RECORD_NAME + ".orig");
        long deadline = System.currentTimeMillis() + 5_000;
        while ((!"original-image-content".equals(Files.readString(sourceFile)) || Files.exists(trashBackup))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertThat(Files.readString(sourceFile)).isEqualTo("original-image-content");
        assertThat(trashBackup).doesNotExist();
    }

    @Test
    void rollsBackFileWhenAttachmentUpdateFails() throws IOException {
        updateFails = true;
        var compressed = Files.createTempFile("tinyimage-result-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, compressed, "image/png", 22, 5, 100, 80, 100, 80, 12, "2026-12")));

        var outcome = service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.FAILED);
        assertThat(Files.readString(sourceFile)).isEqualTo("original-image-content");
        verify(recordStore).markFailed(eq(RECORD_NAME), eq("unknown"), anyString());
        verify(recordStore, never())
                .markCompressed(
                        anyString(),
                        anyString(),
                        anyLong(),
                        anyLong(),
                        any(),
                        any(),
                        any(),
                        any(),
                        anyBoolean(),
                        any(),
                        any(),
                        any(),
                        any(),
                        any());
        assertThat(compressed).doesNotExist();
        assertThat(originalBackupStore.trashRoot().resolve(RECORD_NAME + ".orig"))
                .doesNotExist();
    }

    @Test
    void returnsCircuitBrokenOutcomeOnQuotaExhaustedAndRateLimitedOnRetry() {
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.error(new CompressionException(
                        CompressionErrorCodes.QUOTA_EXHAUSTED, CompressionException.ErrorScope.JOB, "额度已用完")));

        var quotaOutcome =
                service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();
        assertThat(quotaOutcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.CIRCUIT_BROKEN);

        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.error(new CompressionException(
                        CompressionErrorCodes.RATE_LIMITED, CompressionException.ErrorScope.JOB, "限流")));

        var rateOutcome = service.process(
                        RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID, CompressionOptions.defaults(), true)
                .block();
        assertThat(rateOutcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.RATE_LIMITED);
        verify(recordStore).requeueForRecovery(RECORD_NAME);
    }

    @Test
    void enforcesProviderMaxInputSizeGenerically() {
        when(provider.maxInputSizeBytes()).thenReturn(10L);

        var outcome = service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.FAILED);
        assertThat(outcome.errorCode()).isEqualTo(CompressionErrorCodes.FILE_TOO_LARGE);
        verify(provider, never()).compress(any());
    }

    @Test
    void skipsCompressionWhenAttachmentIsAlreadyCompressedAndRelinksExistingBackup() throws IOException {
        var existing = copyAttachment();
        AttachmentMetadata.markCompressed(existing, PROVIDER_ID, 22, 5, Instant.now());
        when(client.fetch(Attachment.class, ATTACHMENT_NAME)).thenReturn(Mono.just(existing));

        // Without existing backup on disk
        service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();
        verify(provider, never()).compress(any());
        verify(recordStore).markCompressedFromAttachment(RECORD_NAME, PROVIDER_ID, existing);

        // With pre-existing backup on disk (e.g. crash right before markCompressed)
        var orig = tempDir.resolve("orig-before-crash.png");
        Files.writeString(orig, "original-image-content");
        originalBackupStore.saveBlocking(RECORD_NAME, orig);

        service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();
        var backupCaptor = ArgumentCaptor.forClass(OriginalBackupStore.StoredBackup.class);
        verify(recordStore)
                .markCompressedFromAttachment(eq(RECORD_NAME), eq(PROVIDER_ID), eq(existing), backupCaptor.capture());
        assertThat(backupCaptor.getValue()).isNotNull();
        assertThat(backupCaptor.getValue().fileName()).isEqualTo(RECORD_NAME + ".orig");
        assertThat(backupCaptor.getValue().size()).isEqualTo(22L);
    }

    @Test
    void restoresPreExistingBackupBeforeRetryingAfterCrashWithoutOverwritingOriginal() throws IOException {
        // Simulate a crash after replaceFile() wrote "already-compressed" but before Attachment metadata updated
        var genuineOriginal = tempDir.resolve("genuine.png");
        Files.writeString(genuineOriginal, "genuine-original-content");
        originalBackupStore.saveBlocking(RECORD_NAME, genuineOriginal);
        Files.writeString(sourceFile, "already-compressed");

        var compressed = Files.createTempFile("tinyimage-retry-", ".png");
        Files.writeString(compressed, "tiny");
        when(provider.compress(any(CompressionRequest.class))).thenAnswer(inv -> {
            CompressionRequest req = inv.getArgument(0);
            // Provider must see the restored genuine original, NOT the already-compressed bytes!
            assertThat(Files.readString(req.sourceFile())).isEqualTo("genuine-original-content");
            assertThat(req.originalSize()).isEqualTo("genuine-original-content".length());
            return Mono.just(new CompressionResult(
                    PROVIDER_ID, compressed, "image/png", req.originalSize(), 4, 100, 80, 100, 80, 12, "2026-12"));
        });

        var outcome = service.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.COMPLETED);
        assertThat(Files.readString(sourceFile)).isEqualTo("tiny");
        assertThat(Files.readString(originalBackupStore.resolveReadableBackupBlocking(RECORD_NAME + ".orig")))
                .isEqualTo("genuine-original-content");
    }

    @Test
    void preservesBothBackupsWhenRollbackRestoreFails() throws IOException {
        var failingContentStore = mock(AttachmentContentStore.class);
        var tempBackup = tempDir.resolve("temp-backup.bak");
        Files.writeString(tempBackup, "original-image-content");
        when(failingContentStore.supports(any(Attachment.class))).thenReturn(true);
        when(failingContentStore.resolveReadableFile(any(Attachment.class))).thenReturn(Mono.just(sourceFile));
        when(failingContentStore.createBackup(sourceFile)).thenReturn(Mono.just(tempBackup));
        when(failingContentStore.replaceFile(eq(sourceFile), any(Path.class))).thenReturn(Mono.empty());
        when(failingContentStore.restoreBackup(sourceFile, tempBackup))
                .thenReturn(Mono.error(new IOException("disk full during rollback")));

        var registry = mock(CompressionProviderRegistry.class);
        when(registry.find(PROVIDER_ID)).thenReturn(Optional.of(provider));
        updateFails = true;
        var compressed = Files.createTempFile("tinyimage-rb-", ".png");
        Files.writeString(compressed, "small");
        when(provider.compress(any(CompressionRequest.class)))
                .thenReturn(Mono.just(new CompressionResult(
                        PROVIDER_ID, compressed, "image/png", 22, 5, 100, 80, 100, 80, 12, "2026-12")));

        var svc = new AttachmentCompressionService(
                client,
                new ExtensionUpdateHelper(client),
                registry,
                recordStore,
                failingContentStore,
                originalBackupStore);

        var outcome = svc.process(RECORD_NAME, ATTACHMENT_NAME, PROVIDER_ID).block();

        assertThat(outcome.status()).isEqualTo(AttachmentCompressionService.ProcessOutcome.Status.FAILED);
        // Both recycle bin backup and temp backup must remain intact when rollback fails!
        assertThat(originalBackupStore.trashRoot().resolve(RECORD_NAME + ".orig"))
                .exists();
        assertThat(tempBackup).exists();
        verify(failingContentStore, never()).deleteQuietly(tempBackup);
    }

    private Attachment copyAttachment() {
        var attachment = new Attachment();
        var metadata = new Metadata();
        metadata.setName(ATTACHMENT_NAME);
        var annotations = new HashMap<String, String>();
        annotations.put("storage.halo.run/local-relative-path", "images/original.png");
        metadata.setAnnotations(annotations);
        attachment.setMetadata(metadata);
        var spec = new Attachment.AttachmentSpec();
        spec.setDisplayName("original.png");
        spec.setMediaType("image/png");
        spec.setSize(22L);
        attachment.setSpec(spec);
        return attachment;
    }

    private static CompressionRecord record() {
        var record = new CompressionRecord();
        var metadata = new Metadata();
        metadata.setName(RECORD_NAME);
        record.setMetadata(metadata);
        record.setSpec(new CompressionRecord.CompressionRecordSpec());
        return record;
    }
}
