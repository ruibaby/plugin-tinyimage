package cc.ryanc.tinyimage.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.CompressionRecordStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.ProviderCapabilities;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

class TinyImageStatsServiceTest {

    private CompressionJobService jobService;

    private CompressionRecordStore recordStore;

    private ProviderQuotaTracker quotaTracker;

    private TinyImageStatsService service;

    private TinyImageSettings settings;

    @BeforeEach
    void setUp() {
        jobService = mock(CompressionJobService.class);
        recordStore = mock(CompressionRecordStore.class);
        quotaTracker = new ProviderQuotaTracker();
        service = new TinyImageStatsService(jobService, recordStore, quotaTracker);
        settings = new TinyImageSettings();
        settings.setProvider("tinypng");
        settings.setAutoCompress(true);
        settings.setBackupRetentionDays(30);
        settings.setExcludedPolicyNames(List.of("policy-skip"));
        settings.setExcludedGroupNames(List.of("group-raw"));
        settings.setMaxConcurrency(2);
    }

    @Test
    void aggregatesCountsSavingsCoverageAndLatestUsage() {
        var provider = mock(CompressionProvider.class);
        var capabilities = new ProviderCapabilities(
                Set.of("image/png", "image/jpeg", "image/webp"), 500L * 1024 * 1024, true, true, true, true);
        when(provider.id()).thenReturn("tinypng");
        when(provider.displayName()).thenReturn("TinyPNG");
        when(provider.capabilities()).thenReturn(capabilities);
        when(provider.supportedMediaTypes()).thenReturn(capabilities.supportedMediaTypes());
        when(provider.monthlyQuotaLimit()).thenReturn(Mono.just(500));
        when(jobService.resolveConfiguration())
                .thenReturn(
                        Mono.just(new CompressionJobService.Resolution(settings, provider, ProviderHealth.ready())));
        when(jobService.computeLibraryCoverage(settings, provider))
                .thenReturn(Mono.just(new CompressionJobService.LibraryCoverage(10, 6, 3)));

        var month = YearMonth.now(ZoneOffset.UTC).toString();
        var now = Instant.now();
        // Record "a" is newer with usageCount=3 (simulating a switched API key); should win over older record "b"
        // (usageCount=80)
        var recA = record("a", "image/png", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 3, month, now);
        recA.getSpec().setBackupFileName("a.orig");
        recA.getSpec().setBackupSize(1000L);
        var recB = record(
                "b", "image/jpeg", CompressionStatus.COMPRESSED, 2000L, 1200L, 800L, 80, month, now.minusSeconds(10));
        recB.getSpec().setBackupFileName("b.orig");
        recB.getSpec().setBackupSize(2000L);
        var recInvalid = new CompressionRecord();
        var invalidMeta = new Metadata();
        invalidMeta.setName("invalid");
        recInvalid.setMetadata(invalidMeta);
        var records = List.of(
                recA,
                recB,
                record("c", "image/png", CompressionStatus.SKIPPED, 100L, 100L, 0L, null, null, now.minusSeconds(20)),
                record("d", "image/png", CompressionStatus.FAILED, null, null, null, null, null, now.minusSeconds(30)),
                record("g", "image/png", CompressionStatus.RESTORED, 500L, null, 0L, null, null, now.minusSeconds(40)),
                record("e", "image/webp", CompressionStatus.RUNNING, null, null, null, null, null, null),
                record("f", "image/webp", CompressionStatus.QUEUED, null, null, null, null, null, null),
                recInvalid);
        when(recordStore.mutationVersion()).thenReturn(1L);
        when(recordStore.listAll()).thenReturn(Flux.fromIterable(records));

        var stats = service.getStats().block();

        assertThat(stats).isNotNull();
        assertThat(stats.providerId()).isEqualTo("tinypng");
        assertThat(stats.providerName()).isEqualTo("TinyPNG");
        assertThat(stats.configured()).isTrue();
        assertThat(stats.backupOriginal()).isTrue();
        assertThat(stats.supportedMediaTypes()).containsExactly("image/jpeg", "image/png", "image/webp");
        assertThat(stats.totalOperations()).isEqualTo(7);
        assertThat(stats.compressedCount()).isEqualTo(2);
        assertThat(stats.skippedCount()).isEqualTo(1);
        assertThat(stats.failedCount()).isEqualTo(1);
        assertThat(stats.restoredCount()).isEqualTo(1);
        assertThat(stats.processingCount()).isEqualTo(2);
        assertThat(stats.queuedCount()).isEqualTo(1);
        assertThat(stats.runningCount()).isEqualTo(1);
        assertThat(stats.backupCount()).isEqualTo(2);
        assertThat(stats.backupTotalBytes()).isEqualTo(3000);
        assertThat(stats.backupRetentionDays()).isEqualTo(30);
        assertThat(stats.excludedPolicyNames()).containsExactly("policy-skip");
        assertThat(stats.excludedGroupNames()).containsExactly("group-raw");
        assertThat(stats.eligibleLibraryCount()).isEqualTo(10);
        assertThat(stats.optimizedLibraryCount()).isEqualTo(6);
        assertThat(stats.unprocessedLibraryCount()).isEqualTo(3);
        assertThat(stats.savedBytes()).isEqualTo(1400);
        assertThat(stats.averageSavedPercent()).isEqualTo(46.67);
        assertThat(stats.monthUsageCount()).isEqualTo(3);
        assertThat(stats.monthlyQuotaLimit()).isEqualTo(500);

        // Live quota tracker updates immediately while reusing cached record aggregate (no extra listAll)
        quotaTracker.record("tinypng", 15, month);
        var refreshed = service.getStats().block();
        assertThat(refreshed.monthUsageCount()).isEqualTo(15);
        verify(recordStore, times(1)).listAll();

        // Mutation version change without listener falls back to reloading via listAll
        when(recordStore.mutationVersion()).thenReturn(2L);
        service.getStats().block();
        verify(recordStore, times(2)).listAll();
    }

    @Test
    void replaysConcurrentMutationsDuringSingleFlightInitialLoadWithoutReloading() {
        var listenerCaptor = ArgumentCaptor.forClass(CompressionRecordStore.RecordChangeListener.class);
        verify(recordStore).addRecordChangeListener(listenerCaptor.capture());
        var listener = listenerCaptor.getValue();

        var provider = mock(CompressionProvider.class);
        var capabilities = new ProviderCapabilities(Set.of("image/png"), 500L * 1024 * 1024, true, true, true, true);
        when(provider.id()).thenReturn("tinypng");
        when(provider.displayName()).thenReturn("TinyPNG");
        when(provider.capabilities()).thenReturn(capabilities);
        when(provider.supportedMediaTypes()).thenReturn(capabilities.supportedMediaTypes());
        when(provider.monthlyQuotaLimit()).thenReturn(Mono.just(500));
        when(jobService.resolveConfiguration())
                .thenReturn(
                        Mono.just(new CompressionJobService.Resolution(settings, provider, ProviderHealth.ready())));
        when(jobService.computeLibraryCoverage(settings, provider))
                .thenReturn(Mono.just(new CompressionJobService.LibraryCoverage(2, 1, 1)));

        var initial = record("a", "image/png", CompressionStatus.QUEUED, 1000L, null, null, null, null, null);
        Sinks.Many<CompressionRecord> listSink = Sinks.many().unicast().onBackpressureBuffer();
        when(recordStore.mutationVersion()).thenReturn(1L);
        when(recordStore.listAll()).thenReturn(listSink.asFlux());

        // Subscribe two concurrent callers while initial listAll is still in-flight
        var firstMono = service.getStats().cache();
        var secondMono = service.getStats().cache();
        firstMono.subscribe();
        secondMono.subscribe();

        // Emit snapshot item, then fire a concurrent mutation before listAll completes
        listSink.tryEmitNext(initial);
        var updated = record("a", "image/png", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 1, null, Instant.now());
        when(recordStore.mutationVersion()).thenReturn(2L);
        listener.onRecordSaved(updated);
        listSink.tryEmitComplete();

        var first = firstMono.block();
        var second = secondMono.block();
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        assertThat(first.compressedCount()).isEqualTo(1);
        assertThat(first.queuedCount()).isEqualTo(0);
        assertThat(first.savedBytes()).isEqualTo(600);
        // Subsequent call must reuse the loaded index without another listAll
        var third = service.getStats().block();
        assertThat(third.compressedCount()).isEqualTo(1);
        verify(recordStore, times(1)).listAll();
    }

    @Test
    void updatesStatsIncrementallyViaRecordChangeListenerWithoutReloadingListAll() {
        var listenerCaptor = ArgumentCaptor.forClass(CompressionRecordStore.RecordChangeListener.class);
        verify(recordStore).addRecordChangeListener(listenerCaptor.capture());
        var listener = listenerCaptor.getValue();

        var provider = mock(CompressionProvider.class);
        var capabilities = new ProviderCapabilities(Set.of("image/png"), 500L * 1024 * 1024, true, true, true, true);
        when(provider.id()).thenReturn("tinypng");
        when(provider.displayName()).thenReturn("TinyPNG");
        when(provider.capabilities()).thenReturn(capabilities);
        when(provider.supportedMediaTypes()).thenReturn(capabilities.supportedMediaTypes());
        when(provider.monthlyQuotaLimit()).thenReturn(Mono.just(500));
        when(jobService.resolveConfiguration())
                .thenReturn(
                        Mono.just(new CompressionJobService.Resolution(settings, provider, ProviderHealth.ready())));
        when(jobService.computeLibraryCoverage(settings, provider))
                .thenReturn(Mono.just(new CompressionJobService.LibraryCoverage(2, 1, 1)));

        var initial = record("a", "image/png", CompressionStatus.QUEUED, 1000L, null, null, null, null, null);
        when(recordStore.mutationVersion()).thenReturn(1L);
        when(recordStore.listAll()).thenReturn(Flux.just(initial));

        var first = service.getStats().block();
        assertThat(first).isNotNull();
        assertThat(first.queuedCount()).isEqualTo(1);
        assertThat(first.compressedCount()).isEqualTo(0);

        // Simulate CompressionRecordStore incrementing mutationVersion and notifying listener
        var updated = record("a", "image/png", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 1, null, Instant.now());
        when(recordStore.mutationVersion()).thenReturn(2L);
        listener.onRecordSaved(updated);

        var second = service.getStats().block();
        assertThat(second).isNotNull();
        assertThat(second.queuedCount()).isEqualTo(0);
        assertThat(second.compressedCount()).isEqualTo(1);
        assertThat(second.savedBytes()).isEqualTo(600);
        verify(recordStore, times(1)).listAll();
    }

    @Test
    void resolvesMissingPermalinkFromAttachmentClientForPageItems() {
        var client = mock(ReactiveExtensionClient.class);
        var serviceWithClient = new TinyImageStatsService(jobService, recordStore, quotaTracker, client);
        var rec = record("a", "image/png", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 1, null, Instant.now());
        var attachment = new Attachment();
        var status = new Attachment.AttachmentStatus();
        status.setPermalink("/upload/a.png");
        attachment.setStatus(status);
        when(recordStore.listPage(null, null, null, 1, 20))
                .thenReturn(Mono.just(new ListResult<>(1, 20, 1, List.of(rec))));
        when(client.fetch(Attachment.class, "a")).thenReturn(Mono.just(attachment));

        var page = serviceWithClient.listRecords(null, null, null, 1, 20).block();

        assertThat(page).isNotNull();
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getItems().get(0).permalink()).isEqualTo("/upload/a.png");
    }

    @Test
    void listsPaginatedRecordsThroughIndexedStore() {
        var rec = record("a", "image/png", CompressionStatus.FAILED, 500L, null, null, null, null, Instant.now());
        when(recordStore.listPage("failed", "tinypng", "a", 1, 20))
                .thenReturn(Mono.just(new ListResult<>(1, 20, 1, List.of(rec))));

        var page = service.listRecords("failed", "tinypng", "a", 1, 20).block();

        assertThat(page).isNotNull();
        assertThat(page.getTotal()).isEqualTo(1);
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getItems().get(0).status()).isEqualTo("failed");

        var backupRec =
                record("b", "image/png", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 1, null, Instant.now());
        backupRec.getSpec().setBackupFileName("b.orig");
        backupRec.getSpec().setBackupSize(1000L);
        when(recordStore.listBackupPage("b", 1, 20))
                .thenReturn(Mono.just(new ListResult<>(1, 20, 1, List.of(backupRec))));
        var trash = service.listTrash("b", 1, 20).block();
        assertThat(trash).isNotNull();
        assertThat(trash.getTotal()).isEqualTo(1);
        assertThat(trash.getItems().get(0).backupAvailable()).isTrue();
        assertThat(trash.getItems().get(0).backupSize()).isEqualTo(1000L);
    }

    @Test
    void reportsProviderUnavailableWhenProviderIsNotRegistered() {
        when(jobService.resolveConfiguration())
                .thenReturn(Mono.just(new CompressionJobService.Resolution(
                        settings, null, ProviderHealth.of(ConfigurationStatus.PROVIDER_UNAVAILABLE))));
        when(jobService.computeLibraryCoverage(settings, null))
                .thenReturn(Mono.just(new CompressionJobService.LibraryCoverage(0, 0, 0)));
        when(recordStore.listAll()).thenReturn(Flux.empty());

        var stats = service.getStats().block();

        assertThat(stats).isNotNull();
        assertThat(stats.configured()).isFalse();
        assertThat(stats.configurationCode()).isEqualTo("provider_unavailable");
    }

    private static CompressionRecord record(
            String name,
            String mediaType,
            CompressionStatus status,
            Long originalSize,
            Long compressedSize,
            Long savedBytes,
            Integer usageCount,
            String usageMonth,
            Instant finishedAt) {
        var record = new CompressionRecord();
        var metadata = new Metadata();
        metadata.setName(name);
        record.setMetadata(metadata);
        var spec = new CompressionRecord.CompressionRecordSpec();
        spec.setAttachmentName(name);
        spec.setDisplayName(name + ".png");
        spec.setMediaType(mediaType);
        spec.setProvider("tinypng");
        spec.setStatus(status);
        spec.setOriginalSize(originalSize);
        spec.setCompressedSize(compressedSize);
        spec.setSavedBytes(savedBytes);
        spec.setUsageCount(usageCount);
        spec.setUsageMonth(usageMonth);
        spec.setQueuedAt(finishedAt == null ? Instant.now() : finishedAt);
        spec.setFinishedAt(finishedAt);
        record.setSpec(spec);
        return record;
    }
}
