package cc.ryanc.tinyimage.core;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import java.time.Duration;
import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

class AttachmentAutoCompressionTriggerTest {

    private ReactiveExtensionClient client;

    private CompressionJobService jobService;

    private AttachmentContentStore contentStore;

    private CompressionRecordStore recordStore;

    private OriginalBackupStore originalBackupStore;

    private AttachmentAutoCompressionTrigger trigger;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        jobService = mock(CompressionJobService.class);
        contentStore = mock(AttachmentContentStore.class);
        recordStore = mock(CompressionRecordStore.class);
        originalBackupStore = mock(OriginalBackupStore.class);
        trigger = new AttachmentAutoCompressionTrigger(
                client, jobService, contentStore, recordStore, originalBackupStore, Duration.ZERO);
    }

    @Test
    void enqueuesNewLocalUnprocessedAttachmentAndInvalidatesCache() {
        var att = attachment("att-1", "image/png");
        when(contentStore.supports(att)).thenReturn(true);
        when(jobService.enqueueAuto(att)).thenReturn(Mono.just(EnqueueSummary.single(EnqueueOutcome.QUEUED)));

        trigger.onAdd(att);

        verify(jobService).invalidateLibraryCoverageCache();
        verify(jobService).enqueueAuto(att);
    }

    @Test
    void skipsAlreadyCompressedAttachmentOnAdd() {
        var att = attachment("att-2", "image/png");
        att.getMetadata().setLabels(new HashMap<>());
        att.getMetadata().getLabels().put(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_COMPRESSED);
        when(contentStore.supports(att)).thenReturn(true);

        trigger.onAdd(att);

        verify(jobService).invalidateLibraryCoverageCache();
        verify(jobService, never()).enqueueAuto(any());
    }

    @Test
    void cleansUpRecycleBinBackupsAndRecordsOnAttachmentDelete() {
        var att = attachment("att-3", "image/png");
        var rec = new CompressionRecord();
        var meta = new Metadata();
        meta.setName("rec-3");
        rec.setMetadata(meta);
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName("att-3");
        spec.setBackupFileName("rec-3.orig");
        rec.setSpec(spec);

        when(jobService.tryAcquireAttachment("att-3")).thenReturn(true);
        when(recordStore.listByAttachmentName("att-3")).thenReturn(Flux.just(rec));
        when(originalBackupStore.delete("rec-3.orig")).thenReturn(Mono.empty());
        when(recordStore.deleteByName("rec-3")).thenReturn(Mono.empty());

        trigger.onDelete(att);

        verify(jobService).invalidateLibraryCoverageCache();
        verify(jobService).tryAcquireAttachment("att-3");
        verify(originalBackupStore).delete("rec-3.orig");
        verify(recordStore).deleteByName("rec-3");
        verify(jobService).releaseAttachment("att-3");
    }

    @Test
    void keepsRecordWhenBackupDeletionFailsOnAttachmentDelete() {
        var att = attachment("att-4", "image/png");
        var rec = new CompressionRecord();
        var meta = new Metadata();
        meta.setName("rec-4");
        rec.setMetadata(meta);
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName("att-4");
        spec.setBackupFileName("rec-4.orig");
        rec.setSpec(spec);

        when(jobService.tryAcquireAttachment("att-4")).thenReturn(true);
        when(recordStore.listByAttachmentName("att-4")).thenReturn(Flux.just(rec));
        when(originalBackupStore.delete("rec-4.orig")).thenReturn(Mono.error(new RuntimeException("io failure")));

        trigger.onDelete(att);

        verify(originalBackupStore).delete("rec-4.orig");
        verify(recordStore, never()).deleteByName("rec-4");
        verify(jobService).releaseAttachment("att-4");
    }

    @Test
    void doesNotBypassAttachmentLockWhenAttachmentIsInFlightOnDelete() {
        var att = attachment("att-busy", "image/png");
        when(jobService.tryAcquireAttachment("att-busy")).thenReturn(false);

        trigger.onDelete(att);
        trigger.dispose();

        verify(jobService).invalidateLibraryCoverageCache();
        verify(recordStore, never()).listByAttachmentName("att-busy");
        verify(originalBackupStore, never()).delete(any());
        verify(recordStore, never()).deleteByName(any());
    }

    private static Attachment attachment(String name, String mediaType) {
        var att = new Attachment();
        var meta = new Metadata();
        meta.setName(name);
        meta.setAnnotations(new HashMap<>());
        att.setMetadata(meta);
        var spec = new Attachment.AttachmentSpec();
        spec.setMediaType(mediaType);
        spec.setDisplayName(name + ".png");
        att.setSpec(spec);
        return att;
    }
}
