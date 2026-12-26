package cc.ryanc.tinyimage;

import cc.ryanc.tinyimage.core.AttachmentAutoCompressionTrigger;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import java.time.Instant;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.extension.index.IndexSpecs;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;

/**
 * Plugin main class to manage the lifecycle of the plugin.
 *
 * <p>This class must be public and have a public constructor.
 *
 * <p>Only one main class extending {@link BasePlugin} is allowed per plugin.
 *
 * @author ryanwang
 * @since 1.0.0
 */
@Slf4j
@Component
public class TinyimagePlugin extends BasePlugin {

    private final SchemeManager schemeManager;

    private final CompressionJobService compressionJobService;

    private final AttachmentAutoCompressionTrigger autoCompressionTrigger;

    public TinyimagePlugin(
            PluginContext pluginContext,
            SchemeManager schemeManager,
            CompressionJobService compressionJobService,
            AttachmentAutoCompressionTrigger autoCompressionTrigger) {
        super(pluginContext);
        this.schemeManager = schemeManager;
        this.compressionJobService = compressionJobService;
        this.autoCompressionTrigger = autoCompressionTrigger;
    }

    @Override
    public void start() {
        schemeManager.register(CompressionRecord.class, TinyimagePlugin::configureCompressionRecordIndexes);
        compressionJobService.start();
        autoCompressionTrigger.start();
        log.info("TinyImage plugin started");
    }

    @Override
    public void stop() {
        autoCompressionTrigger.stop();
        compressionJobService.stop();
        schemeManager.unregister(Scheme.buildFromType(CompressionRecord.class));
        log.info("TinyImage plugin stopped");
    }

    static void configureCompressionRecordIndexes(IndexSpecs<CompressionRecord> indexSpecs) {
        indexSpecs.add(IndexSpecs.<CompressionRecord, String>single(
                        CompressionRecord.INDEX_ATTACHMENT_NAME, String.class)
                .nullable(true)
                .indexFunc(record ->
                        record.getSpec() == null ? null : record.getSpec().getAttachmentName()));
        indexSpecs.add(IndexSpecs.<CompressionRecord, String>single(CompressionRecord.INDEX_DISPLAY_NAME, String.class)
                .nullable(true)
                .indexFunc(record -> {
                    if (record.getSpec() == null || record.getSpec().getDisplayName() == null) {
                        return null;
                    }
                    return record.getSpec().getDisplayName().toLowerCase(Locale.ROOT);
                }));
        indexSpecs.add(IndexSpecs.<CompressionRecord, String>single(CompressionRecord.INDEX_PROVIDER, String.class)
                .nullable(true)
                .indexFunc(record ->
                        record.getSpec() == null ? null : record.getSpec().getProvider()));
        indexSpecs.add(IndexSpecs.<CompressionRecord, String>single(CompressionRecord.INDEX_STATUS, String.class)
                .nullable(true)
                .indexFunc(
                        record -> record.getSpec() == null || record.getSpec().getStatus() == null
                                ? null
                                : record.getSpec().getStatus().name().toLowerCase(Locale.ROOT)));
        indexSpecs.add(IndexSpecs.<CompressionRecord, String>single(CompressionRecord.INDEX_USAGE_MONTH, String.class)
                .nullable(true)
                .indexFunc(record ->
                        record.getSpec() == null ? null : record.getSpec().getUsageMonth()));
        indexSpecs.add(IndexSpecs.<CompressionRecord, Instant>single(CompressionRecord.INDEX_SORT_TIME, Instant.class)
                .nullable(true)
                .indexFunc(CompressionRecord::resolveSortTime));
    }
}
