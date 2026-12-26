package cc.ryanc.tinyimage;

import cc.ryanc.tinyimage.core.AttachmentAutoCompressionTrigger;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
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
        schemeManager.register(CompressionRecord.class);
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
}
