package cc.ryanc.tinyimage.core;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.Disposable;
import reactor.core.Disposables;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.core.extension.attachment.Constant;
import run.halo.app.extension.Extension;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Watcher;

@Slf4j
@Component
@RequiredArgsConstructor
public class AttachmentAutoCompressionTrigger implements Watcher {

    private static final GroupVersionKind ATTACHMENT_GVK = GroupVersionKind.fromExtension(Attachment.class);

    private final ReactiveExtensionClient client;

    private final CompressionJobService jobService;

    private final Set<Disposable.Swap> activeDisposables = ConcurrentHashMap.newKeySet();

    private volatile boolean disposed;

    private Runnable disposeHook;

    public void start() {
        disposed = false;
        client.watch(this);
        log.info("TinyImage attachment watcher registered");
    }

    public void stop() {
        dispose();
        log.info("TinyImage attachment watcher stopped");
    }

    @Override
    public void onAdd(Extension extension) {
        if (disposed || !(extension instanceof Attachment attachment)) {
            return;
        }
        if (extension.groupVersionKind() == null || !ATTACHMENT_GVK.equals(extension.groupVersionKind())) {
            return;
        }
        if (!isAutoCompressibleCandidate(attachment)) {
            return;
        }
        var swap = Disposables.swap();
        activeDisposables.add(swap);
        swap.update(jobService
                .enqueueAuto(attachment)
                .doFinally(signal -> activeDisposables.remove(swap))
                .subscribe(
                        summary -> {},
                        error -> log.warn(
                                "Failed to enqueue automatic compression for attachment {}: {}",
                                attachmentName(attachment),
                                error.getMessage())));
        if (swap.isDisposed()) {
            activeDisposables.remove(swap);
        }
        if (disposed) {
            swap.dispose();
        }
    }

    @Override
    public void registerDisposeHook(Runnable dispose) {
        this.disposeHook = dispose;
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        for (var disposable : new ArrayList<>(activeDisposables)) {
            disposable.dispose();
        }
        activeDisposables.clear();
        if (disposeHook != null) {
            disposeHook.run();
        }
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    private boolean isAutoCompressibleCandidate(Attachment attachment) {
        if (attachment.getSpec() == null) {
            return false;
        }
        var annotations = attachment.getMetadata() == null
                ? null
                : attachment.getMetadata().getAnnotations();
        if (annotations == null || !StringUtils.hasText(annotations.get(Constant.LOCAL_REL_PATH_ANNO_KEY))) {
            return false;
        }
        if (StringUtils.hasText(AttachmentMetadata.status(attachment))) {
            return false;
        }
        var mediaType = attachment.getSpec().getMediaType();
        if (!StringUtils.hasText(mediaType)) {
            return false;
        }
        var normalized = mediaType.toLowerCase(Locale.ROOT);
        return normalized.equals("image/png") || normalized.equals("image/jpeg") || normalized.equals("image/webp");
    }

    private static String attachmentName(Attachment attachment) {
        return attachment.getMetadata() == null ? "" : attachment.getMetadata().getName();
    }
}
