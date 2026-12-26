package cc.ryanc.tinyimage;

import static org.mockito.Mockito.verify;

import cc.ryanc.tinyimage.core.AttachmentAutoCompressionTrigger;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.plugin.PluginContext;

@ExtendWith(MockitoExtension.class)
class TinyimagePluginTest {

    @Mock
    PluginContext context;

    @Mock
    SchemeManager schemeManager;

    @Mock
    CompressionJobService compressionJobService;

    @Mock
    AttachmentAutoCompressionTrigger autoCompressionTrigger;

    @Test
    void contextLoads() {
        var plugin = new TinyimagePlugin(context, schemeManager, compressionJobService, autoCompressionTrigger);

        plugin.start();
        verify(schemeManager).register(CompressionRecord.class);
        verify(compressionJobService).start();
        verify(autoCompressionTrigger).start();

        plugin.stop();
        verify(autoCompressionTrigger).stop();
        verify(compressionJobService).stop();
        verify(schemeManager).unregister(Scheme.buildFromType(CompressionRecord.class));
    }
}
