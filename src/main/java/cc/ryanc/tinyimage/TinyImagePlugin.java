package cc.ryanc.tinyimage;

import cc.ryanc.tinyimage.core.AttachmentAutoCompressionTrigger;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import java.time.Instant;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.extension.index.IndexSpecs;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;

/** Main plugin lifecycle class for TinyImage. */
@Slf4j
@Component
public class TinyImagePlugin extends BasePlugin {

    private final SchemeManager schemeManager;

    private final CompressionJobService compressionJobService;

    private final AttachmentAutoCompressionTrigger autoCompressionTrigger;

    public TinyImagePlugin(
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
        schemeManager.register(CompressionRecord.class, TinyImagePlugin::configureCompressionRecordIndexes);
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

    @Override
    public void delete() {
        log.info("TinyImage plugin deleted (preserving compression history and recycle bin backups)");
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
        indexSpecs.add(IndexSpecs.<CompressionRecord, Instant>single(CompressionRecord.INDEX_SORT_TIME, Instant.class)
                .nullable(true)
                .indexFunc(CompressionRecord::resolveSortTime));
        indexSpecs.add(
                IndexSpecs.<CompressionRecord, String>single(CompressionRecord.INDEX_BACKUP_AVAILABLE, String.class)
                        .nullable(true)
                        .indexFunc(record -> record.getSpec() != null
                                        && StringUtils.hasText(record.getSpec().getBackupFileName())
                                ? "true"
                                : null));
    }
}
