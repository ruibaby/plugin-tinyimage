package cc.ryanc.tinyimage.core;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;

/**
 * Abstracts reading and replacing attachment file content so core compression workflows do not depend directly on
 * Halo's local filesystem layout.
 */
public interface AttachmentContentStore {

    boolean supports(Attachment attachment);

    Mono<Path> resolveReadableFile(Attachment attachment);

    Path resolveBlocking(Attachment attachment);

    Mono<Path> createBackup(Path target);

    Mono<Void> replaceFile(Path target, Path replacement);

    Mono<Void> restoreBackup(Path target, Path backup);

    Mono<Void> invalidateDerivedAssets(Path target);

    void deleteQuietly(@Nullable Path path);
}
