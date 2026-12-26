package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.ProviderCapabilities;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

class CompressionJobServiceTest {

    private ReactiveExtensionClient client;

    private TinyImageSettingsService settingsService;

    private CompressionProvider provider;

    private AttachmentContentStore contentStore;

    private CompressionRecordStore recordStore;

    private AttachmentCompressionService compressionService;

    private OriginalBackupStore originalBackupStore;

    private CompressionJobService jobService;

    private TinyImageSettings settings;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        settingsService = mock(TinyImageSettingsService.class);
        provider = mock(CompressionProvider.class);
        contentStore = mock(AttachmentContentStore.class);
        recordStore = mock(CompressionRecordStore.class);
        compressionService = mock(AttachmentCompressionService.class);
        originalBackupStore = mock(OriginalBackupStore.class);
        when(recordStore.listBackups()).thenReturn(Flux.empty());

        when(provider.id()).thenReturn("local-mock");
        when(provider.displayName()).thenReturn("Local Mock");
        when(provider.capabilities())
                .thenReturn(
                        new ProviderCapabilities(Set.of("image/png", "image/jpeg"), 0L, false, false, false, false));
        when(provider.supports("image/png")).thenReturn(true);
        when(provider.supports("image/jpeg")).thenReturn(true);
        when(provider.checkConfiguration()).thenReturn(Mono.just(ProviderHealth.ready()));

        when(contentStore.supports(any(Attachment.class))).thenReturn(true);
        when(recordStore.markQueued(any(Attachment.class), anyString(), any())).thenAnswer(inv -> {
            Attachment att = inv.getArgument(0);
            var record = new CompressionRecord();
            var meta = new Metadata();
            meta.setName("rec-" + att.getMetadata().getName());
            record.setMetadata(meta);
            var spec = new CompressionRecord.CompressionRecordSpec();
            spec.setAttachmentName(att.getMetadata().getName());
            spec.setStatus(CompressionStatus.QUEUED);
            record.setSpec(spec);
            return Mono.just(record);
        });
        when(recordStore.deleteIfQueued(anyString())).thenReturn(Mono.empty());

        settings = new TinyImageSettings();
        settings.setProvider("local-mock");
        settings.setAutoCompress(true);
        settings.setMaxConcurrency(1);
        settings.setEnabledMediaTypes(List.of("image/png", "image/jpeg"));
        settings.setMinFileSizeKb(0);
        when(settingsService.getSettings()).thenReturn(Mono.just(settings));

        var registry = new CompressionProviderRegistry(List.of(provider));
        jobService = new CompressionJobService(
                client, settingsService, registry, contentStore, recordStore, compressionService, originalBackupStore);
    }

    @Test
    void worksWithProviderThatNeedsNoSecretAndRespectsMinSizeAndFormatFilter() {
        settings.setMinFileSizeKb(50);
        settings.setEnabledMediaTypes(List.of("image/png"));
        when(compressionService.process(anyString(), anyString(), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(Mono.just(AttachmentCompressionService.ProcessOutcome.completed()));

        var smallPng = attachment("small", "image/png", 10 * 1024L);
        var jpeg = attachment("photo", "image/jpeg", 200 * 1024L);
        var bigPng = attachment("big", "image/png", 200 * 1024L);

        assertThat(jobService.enqueueAuto(smallPng).block().skipped()).isEqualTo(1);
        assertThat(jobService.enqueueAuto(jpeg).block().unsupported()).isEqualTo(1);
        assertThat(jobService.enqueueAuto(bigPng).block().queued()).isEqualTo(1);
    }

    @Test
    void haltsRemainingQueueWhenCircuitBreakerErrorOccurs() {
        var firstSink = reactor.core.publisher.Sinks.<AttachmentCompressionService.ProcessOutcome>one();
        var processedCount = new AtomicInteger(0);
        when(compressionService.process(anyString(), anyString(), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenAnswer(inv -> {
                    processedCount.incrementAndGet();
                    return firstSink.asMono();
                });

        var att1 = attachment("a1", "image/png", 100_000L);
        var att2 = attachment("a2", "image/png", 100_000L);
        var att3 = attachment("a3", "image/png", 100_000L);
        when(client.fetch(Attachment.class, "a1")).thenReturn(Mono.just(att1));
        when(client.fetch(Attachment.class, "a2")).thenReturn(Mono.just(att2));
        when(client.fetch(Attachment.class, "a3")).thenReturn(Mono.just(att3));

        var summary = jobService.enqueueNames(List.of("a1", "a2", "a3")).block();
        assertThat(summary.queued()).isEqualTo(3);
        assertThat(processedCount.get()).isEqualTo(1);

        firstSink.tryEmitValue(AttachmentCompressionService.ProcessOutcome.circuitBroken(
                CompressionErrorCodes.QUOTA_EXHAUSTED, "额度已用完"));

        assertThat(jobService.currentHaltState()).isNotNull();
        assertThat(jobService.currentHaltState().code()).isEqualTo(CompressionErrorCodes.QUOTA_EXHAUSTED);
        assertThat(processedCount.get()).isEqualTo(1);
        verify(recordStore).deleteIfQueued("rec-a2");
        verify(recordStore).deleteIfQueued("rec-a3");
    }

    @Test
    void cancelsPendingQueuedJobsAndRetriesFailedRecords() {
        var gate = new CountDownLatch(1);
        when(compressionService.process(anyString(), eq("a1"), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(Mono.never());
        when(compressionService.process(anyString(), eq("a2"), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenAnswer(inv -> {
                    gate.countDown();
                    return Mono.just(AttachmentCompressionService.ProcessOutcome.completed());
                });

        var att1 = attachment("a1", "image/png", 100_000L);
        var att2 = attachment("a2", "image/png", 100_000L);
        when(client.fetch(Attachment.class, "a1")).thenReturn(Mono.just(att1));
        when(client.fetch(Attachment.class, "a2")).thenReturn(Mono.just(att2));

        jobService.enqueueNames(List.of("a1", "a2")).block();
        var cancel = jobService.cancelPending().block();
        assertThat(cancel).isNotNull();
        assertThat(cancel.cancelled()).isEqualTo(1);
        assertThat(cancel.running()).isEqualTo(1);
        verify(recordStore).deleteIfQueued("rec-a2");

        // Retry failed records
        var failedRecord = new CompressionRecord();
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName("a2");
        spec.setStatus(CompressionStatus.FAILED);
        failedRecord.setSpec(spec);
        when(recordStore.listByStatuses(any())).thenReturn(Flux.just(failedRecord));

        var retrySummary = jobService.enqueueFailed().block();
        assertThat(retrySummary.queued()).isEqualTo(1);
        verify(recordStore, times(2)).markQueued(eq(att2), eq("local-mock"), eq(100_000L));
        jobService.stop();
    }

    @Test
    void reconcilesMissingRecycleBinBackupsAndCachesLibraryCoverage() {
        var missingRec = new CompressionRecord();
        var missingMeta = new Metadata();
        missingMeta.setName("rec-missing");
        missingRec.setMetadata(missingMeta);
        var missingSpec = new CompressionRecord.CompressionRecordSpec();
        missingSpec.setBackupFileName("rec-missing.orig");
        missingRec.setSpec(missingSpec);

        var okRec = new CompressionRecord();
        var okMeta = new Metadata();
        okMeta.setName("rec-ok");
        okRec.setMetadata(okMeta);
        var okSpec = new CompressionRecord.CompressionRecordSpec();
        okSpec.setBackupFileName("rec-ok.orig");
        okRec.setSpec(okSpec);

        when(recordStore.listBackups()).thenReturn(Flux.just(missingRec, okRec));
        when(originalBackupStore.exists("rec-missing.orig")).thenReturn(Mono.just(false));
        when(originalBackupStore.exists("rec-ok.orig")).thenReturn(Mono.just(true));
        when(recordStore.clearBackup("rec-missing")).thenReturn(Mono.just(missingRec));

        jobService.reconcileMissingBackups().block();
        verify(recordStore).clearBackup("rec-missing");

        var att = attachment("a1", "image/png", 100_000L);
        when(client.listAll(eq(Attachment.class), any(), any())).thenReturn(Flux.just(att));

        var first = jobService.computeLibraryCoverage(settings, provider).block();
        var second = jobService.computeLibraryCoverage(settings, provider).block();
        assertThat(first).isEqualTo(new CompressionJobService.LibraryCoverage(1, 1));
        assertThat(second).isEqualTo(first);
        verify(client, times(1)).listAll(eq(Attachment.class), any(), any());

        jobService.invalidateLibraryCoverageCache();
        jobService.computeLibraryCoverage(settings, provider).block();
        verify(client, times(2)).listAll(eq(Attachment.class), any(), any());
    }

    private static Attachment attachment(String name, String mediaType, long size) {
        var att = new Attachment();
        var meta = new Metadata();
        meta.setName(name);
        meta.setAnnotations(new HashMap<>());
        att.setMetadata(meta);
        var spec = new Attachment.AttachmentSpec();
        spec.setDisplayName(name + ".png");
        spec.setMediaType(mediaType);
        spec.setSize(size);
        att.setSpec(spec);
        return att;
    }
}
