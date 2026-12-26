package cc.ryanc.tinyimage.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.core.CompressionRecordStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Metadata;

class TinyImageStatsServiceTest {

    private TinyImageSettingsService settingsService;

    private CompressionProviderRegistry providerRegistry;

    private CompressionRecordStore recordStore;

    private TinyImageStatsService service;

    private TinyImageSettings settings;

    @BeforeEach
    void setUp() {
        settingsService = mock(TinyImageSettingsService.class);
        providerRegistry = mock(CompressionProviderRegistry.class);
        recordStore = mock(CompressionRecordStore.class);
        service = new TinyImageStatsService(settingsService, providerRegistry, recordStore);
        settings = new TinyImageSettings();
        settings.setProvider("tinypng");
        settings.setApiKeySecretName("secret");
        settings.setAutoCompress(true);
        settings.setMaxConcurrency(2);
        when(settingsService.getSettings()).thenReturn(Mono.just(settings));
    }

    @Test
    void aggregatesCountsSavingsAverageUsageAndRecentRecords() {
        var provider = mock(CompressionProvider.class);
        when(provider.id()).thenReturn("tinypng");
        when(provider.displayName()).thenReturn("TinyPNG");
        when(provider.supportedMediaTypes()).thenReturn(Set.of("image/png", "image/jpeg", "image/webp"));
        when(providerRegistry.find("tinypng")).thenReturn(Optional.of(provider));
        when(settingsService.checkSecretConfiguration(settings)).thenReturn(Mono.just(ConfigurationStatus.READY));

        var month = YearMonth.now(ZoneOffset.UTC).toString();
        var now = Instant.now();
        var records = List.of(
                record("a", CompressionStatus.COMPRESSED, 1000L, 400L, 600L, 12, month, now),
                record("b", CompressionStatus.COMPRESSED, 2000L, 1200L, 800L, 8, month, now.minusSeconds(10)),
                record("c", CompressionStatus.SKIPPED, 100L, 100L, 0L, null, null, now.minusSeconds(20)),
                record("d", CompressionStatus.FAILED, null, null, null, null, null, now.minusSeconds(30)),
                record("e", CompressionStatus.RUNNING, null, null, null, null, null, null),
                record("f", CompressionStatus.QUEUED, null, null, null, null, null, null));
        when(recordStore.listAll()).thenReturn(Flux.fromIterable(records));

        var stats = service.getStats(3).block();

        assertThat(stats).isNotNull();
        assertThat(stats.providerId()).isEqualTo("tinypng");
        assertThat(stats.providerName()).isEqualTo("TinyPNG");
        assertThat(stats.configured()).isTrue();
        assertThat(stats.supportedMediaTypes()).containsExactly("image/jpeg", "image/png", "image/webp");
        assertThat(stats.totalOperations()).isEqualTo(6);
        assertThat(stats.compressedCount()).isEqualTo(2);
        assertThat(stats.skippedCount()).isEqualTo(1);
        assertThat(stats.failedCount()).isEqualTo(1);
        assertThat(stats.processingCount()).isEqualTo(2);
        assertThat(stats.savedBytes()).isEqualTo(1400);
        assertThat(stats.averageSavedPercent()).isEqualTo(46.67);
        assertThat(stats.monthUsageCount()).isEqualTo(12);
        assertThat(stats.usageMonth()).isEqualTo(month);
        assertThat(stats.records()).hasSize(3);
        assertThat(stats.records().get(0).attachmentName()).isEqualTo("a");
        assertThat(stats.records().get(0).savedPercent()).isEqualTo(60.0);
    }

    @Test
    void reportsProviderUnavailableWhenProviderIsNotRegistered() {
        when(providerRegistry.find("tinypng")).thenReturn(Optional.empty());
        when(recordStore.listAll()).thenReturn(Flux.empty());

        var stats = service.getStats(null).block();

        assertThat(stats).isNotNull();
        assertThat(stats.configured()).isFalse();
        assertThat(stats.configurationCode()).isEqualTo("provider_unavailable");
        assertThat(stats.records()).isEmpty();
    }

    private static CompressionRecord record(
            String name,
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
