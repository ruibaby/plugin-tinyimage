package cc.ryanc.tinyimage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.core.AttachmentAutoCompressionTrigger;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.OriginalBackupStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.extension.index.IndexSpecs;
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

    @Mock
    OriginalBackupStore originalBackupStore;

    @Test
    @SuppressWarnings("unchecked")
    void registersIndexesAndManagesLifecycle() {
        when(originalBackupStore.deleteAll()).thenReturn(Mono.empty());
        var plugin = new TinyimagePlugin(
                context, schemeManager, compressionJobService, autoCompressionTrigger, originalBackupStore);

        plugin.start();

        var captor = ArgumentCaptor.forClass(Consumer.class);
        verify(schemeManager).register(eq(CompressionRecord.class), captor.capture());
        verify(compressionJobService).start();
        verify(autoCompressionTrigger).start();

        IndexSpecs<CompressionRecord> indexSpecs = mock(IndexSpecs.class);
        captor.getValue().accept(indexSpecs);
        verify(indexSpecs, org.mockito.Mockito.times(7)).add(any(run.halo.app.extension.index.IndexSpecBuilder.class));

        plugin.stop();
        verify(autoCompressionTrigger).stop();
        verify(compressionJobService).stop();
        verify(schemeManager).unregister(Scheme.buildFromType(CompressionRecord.class));

        plugin.delete();
        verify(originalBackupStore).deleteAll();
        assertThat(plugin).isNotNull();
    }
}
