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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import run.halo.app.core.extension.attachment.Policy;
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
        when(provider.supportedMediaTypes()).thenReturn(Set.of("image/png", "image/jpeg"));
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

        var localPolicy = policy("default-policy", "local");
        var s3Policy = policy("s3-policy", "s3");
        when(client.listAll(eq(Policy.class), any(), any())).thenReturn(Flux.just(localPolicy, s3Policy));
        when(client.countBy(eq(Attachment.class), any())).thenReturn(Mono.just(10L), Mono.just(4L), Mono.just(5L));

        var first = jobService.computeLibraryCoverage(settings, provider).block();
        var second = jobService.computeLibraryCoverage(settings, provider).block();
        assertThat(first).isEqualTo(new CompressionJobService.LibraryCoverage(10, 4, 5));
        assertThat(second).isEqualTo(first);
        verify(client, times(1)).listAll(eq(Policy.class), any(), any());
        verify(client, times(3)).countBy(eq(Attachment.class), any());

        jobService.invalidateLibraryCoverageCache();
        when(client.countBy(eq(Attachment.class), any())).thenReturn(Mono.just(10L), Mono.just(4L), Mono.just(5L));
        jobService.computeLibraryCoverage(settings, provider).block();
        verify(client, times(2)).listAll(eq(Policy.class), any(), any());
        verify(client, times(6)).countBy(eq(Attachment.class), any());
    }

    @Test
    void respectsExcludedPoliciesAndGroupsAndRestoredStatusForAutoAndManual() {
        settings.setExcludedPolicyNames(List.of("local-excluded"));
        settings.setExcludedGroupNames(List.of("group-raw"));
        when(compressionService.process(anyString(), anyString(), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(Mono.just(AttachmentCompressionService.ProcessOutcome.completed()));

        var excludedPolicyAtt = attachment("att-excluded-policy", "image/png", 100_000L, "local-excluded", null);
        var excludedGroupAtt = attachment("att-excluded-group", "image/png", 100_000L, "default-policy", "group-raw");
        var ungroupedAtt = attachment("att-ungrouped", "image/png", 100_000L, "default-policy", null);
        var restoredAtt = attachment("att-restored", "image/png", 100_000L, "default-policy", null);
        AttachmentMetadata.markRestored(restoredAtt);

        assertThat(jobService.enqueueAuto(excludedPolicyAtt).block().skipped()).isEqualTo(1);
        assertThat(jobService.enqueueAuto(excludedGroupAtt).block().skipped()).isEqualTo(1);
        assertThat(jobService.enqueueAuto(restoredAtt).block().skipped()).isEqualTo(1);
        assertThat(jobService.enqueueAuto(ungroupedAtt).block().queued()).isEqualTo(1);

        // Manual compression still works for excluded or restored attachments
        when(client.fetch(Attachment.class, "att-excluded-group")).thenReturn(Mono.just(excludedGroupAtt));
        when(client.fetch(Attachment.class, "att-restored")).thenReturn(Mono.just(restoredAtt));
        var manualSummary = jobService
                .enqueueNames(List.of("att-excluded-group", "att-restored"))
                .block();
        assertThat(manualSummary.queued()).isEqualTo(2);
    }

    @Test
    void purgesOnlyExpiredBackupsBasedOnRetentionDays() {
        settings.setBackupRetentionDays(30);

        var oldRec = new CompressionRecord();
        var oldMeta = new Metadata();
        oldMeta.setName("rec-old");
        oldRec.setMetadata(oldMeta);
        var oldSpec = new CompressionRecord.CompressionRecordSpec();
        oldSpec.setBackupFileName("rec-old.orig");
        oldSpec.setBackupCreatedAt(Instant.now().minus(45, ChronoUnit.DAYS));
        oldRec.setSpec(oldSpec);

        var freshRec = new CompressionRecord();
        var freshMeta = new Metadata();
        freshMeta.setName("rec-fresh");
        freshRec.setMetadata(freshMeta);
        var freshSpec = new CompressionRecord.CompressionRecordSpec();
        freshSpec.setBackupFileName("rec-fresh.orig");
        freshSpec.setBackupCreatedAt(Instant.now().minus(5, ChronoUnit.DAYS));
        freshRec.setSpec(freshSpec);

        when(recordStore.listBackups()).thenReturn(Flux.just(oldRec, freshRec));
        when(originalBackupStore.delete("rec-old.orig")).thenReturn(Mono.empty());
        when(recordStore.clearBackup("rec-old")).thenReturn(Mono.just(oldRec));

        var purged = jobService.purgeExpiredBackups().block();
        assertThat(purged).isEqualTo(1L);
        verify(originalBackupStore).delete("rec-old.orig");
        verify(recordStore).clearBackup("rec-old");
    }

    @Test
    void disablesAllFormatsWhenEnabledMediaTypesIsExplicitlyEmpty() {
        settings.setEnabledMediaTypes(List.of());
        var png = attachment("png-1", "image/png", 100_000L);

        assertThat(settings.isMediaTypeEnabled("image/png")).isFalse();
        assertThat(jobService.enqueueAuto(png).block().unsupported()).isEqualTo(1);

        var localPolicy = policy("default-policy", "local");
        when(client.listAll(eq(run.halo.app.core.extension.attachment.Policy.class), any(), any()))
                .thenReturn(Flux.just(localPolicy));
        var coverage = jobService.computeLibraryCoverage(settings, provider).block();
        assertThat(coverage).isEqualTo(new CompressionJobService.LibraryCoverage(0, 0, 0));
    }

    @Test
    void reconcileMissingBackupsMarksRecordRestoredWhenAttachmentIsRestored() {
        var restoredRec = new CompressionRecord();
        var meta = new Metadata();
        meta.setName("rec-restored");
        restoredRec.setMetadata(meta);
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName("att-restored");
        spec.setBackupFileName("rec-restored.orig");
        restoredRec.setSpec(spec);

        var restoredAtt = attachment("att-restored", "image/png", 100_000L);
        AttachmentMetadata.markRestored(restoredAtt);

        when(recordStore.listBackups()).thenReturn(Flux.just(restoredRec));
        when(originalBackupStore.exists("rec-restored.orig")).thenReturn(Mono.just(false));
        when(client.fetch(Attachment.class, "att-restored")).thenReturn(Mono.just(restoredAtt));
        when(recordStore.markRestored(eq("rec-restored"), any(Instant.class))).thenReturn(Mono.just(restoredRec));

        jobService.reconcileMissingBackups().block();
        verify(recordStore).markRestored(eq("rec-restored"), any(Instant.class));
    }

    @Test
    void cancelPendingCancelsScheduledRateLimitRetryTimersAndReleasesInFlight() {
        when(compressionService.process(anyString(), eq("a1"), anyString(), any(), anyBoolean(), eq(true)))
                .thenReturn(Mono.just(AttachmentCompressionService.ProcessOutcome.rateLimited("rate_limited", "限流")));

        var att1 = attachment("a1", "image/png", 100_000L);
        when(client.fetch(Attachment.class, "a1")).thenReturn(Mono.just(att1));

        jobService.enqueueNames(List.of("a1")).block();
        // Job hit RATE_LIMITED and is now waiting on a pending retry timer (holding inFlight)
        assertThat(jobService.isAttachmentInFlight("a1")).isTrue();

        var cancel = jobService.cancelPending().block();
        assertThat(cancel).isNotNull();
        assertThat(cancel.cancelled()).isEqualTo(1);
        assertThat(cancel.running()).isEqualTo(0);
        assertThat(jobService.isAttachmentInFlight("a1")).isFalse();
        verify(recordStore).deleteIfQueued("rec-a1");
        jobService.stop();
    }

    @Test
    void enqueueOneReleasesInFlightWhenQueueHaltsBeforeMarkQueuedCompletes() {
        var markQueuedSink = reactor.core.publisher.Sinks.<CompressionRecord>one();
        var att1 = attachment("a1", "image/png", 100_000L);
        var att2 = attachment("a2", "image/png", 100_000L);
        when(client.fetch(Attachment.class, "a1")).thenReturn(Mono.just(att1));
        when(client.fetch(Attachment.class, "a2")).thenReturn(Mono.just(att2));
        when(recordStore.markQueued(eq(att1), anyString(), any())).thenReturn(markQueuedSink.asMono());
        when(compressionService.process(anyString(), eq("a2"), anyString(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(Mono.just(
                        AttachmentCompressionService.ProcessOutcome.circuitBroken("quota_exhausted", "额度已用完")));

        var enqueueMono = jobService.enqueueNames(List.of("a1")).cache();
        enqueueMono.subscribe();
        assertThat(jobService.isAttachmentInFlight("a1")).isTrue();

        // Meanwhile a2 trips the circuit breaker while a1's markQueued is still pending
        jobService.enqueueNames(List.of("a2")).block();
        assertThat(jobService.currentHaltState()).isNotNull();

        // Now a1's markQueued completes — must reject enqueue, release inFlight, and delete queued record
        var rec1 = new CompressionRecord();
        var meta1 = new Metadata();
        meta1.setName("rec-a1");
        rec1.setMetadata(meta1);
        markQueuedSink.tryEmitValue(rec1);

        var summary = enqueueMono.block();
        assertThat(summary).isNotNull();
        assertThat(summary.queued()).isEqualTo(0);
        assertThat(jobService.isAttachmentInFlight("a1")).isFalse();
        verify(recordStore).deleteIfQueued("rec-a1");
        jobService.stop();
    }

    private static Attachment attachment(String name, String mediaType, long size) {
        return attachment(name, mediaType, size, "default-policy", null);
    }

    private static Attachment attachment(
            String name, String mediaType, long size, String policyName, String groupName) {
        var att = new Attachment();
        var meta = new Metadata();
        meta.setName(name);
        meta.setAnnotations(new HashMap<>());
        meta.setLabels(new HashMap<>());
        att.setMetadata(meta);
        var spec = new Attachment.AttachmentSpec();
        spec.setDisplayName(name + ".png");
        spec.setMediaType(mediaType);
        spec.setSize(size);
        spec.setPolicyName(policyName);
        spec.setGroupName(groupName);
        att.setSpec(spec);
        return att;
    }

    private static Policy policy(String name, String templateName) {
        var policy = new Policy();
        var meta = new Metadata();
        meta.setName(name);
        policy.setMetadata(meta);
        var spec = new Policy.PolicySpec();
        spec.setTemplateName(templateName);
        policy.setSpec(spec);
        return policy;
    }
}
