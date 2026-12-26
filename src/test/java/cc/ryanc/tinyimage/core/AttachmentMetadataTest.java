package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;

class AttachmentMetadataTest {

    @Test
    void markCompressedWritesAnnotationsAndPreservesExistingValues() {
        var attachment = attachment();
        attachment.getMetadata().getAnnotations().put("existing", "value");

        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.parse("2026-12-26T01:02:03Z"));

        var annotations = attachment.getMetadata().getAnnotations();
        assertThat(annotations)
                .containsEntry("existing", "value")
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_COMPRESSED)
                .containsEntry(AttachmentMetadata.PROVIDER, "tinypng")
                .containsEntry(AttachmentMetadata.ORIGINAL_SIZE, "1000")
                .containsEntry(AttachmentMetadata.SAVED_BYTES, "750")
                .containsEntry(AttachmentMetadata.COMPRESSED_AT, "2026-12-26T01:02:03Z")
                .doesNotContainKeys(AttachmentMetadata.ERROR_CODE, AttachmentMetadata.ERROR_MESSAGE);
        assertThat(AttachmentMetadata.isCompressed(attachment)).isTrue();
    }

    @Test
    void markFailedReplacesStaleSuccessFields() {
        var attachment = attachment();
        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.now());

        AttachmentMetadata.markFailed(attachment, "tinypng", "invalid_api_key", "  bad\n key  ");

        var annotations = attachment.getMetadata().getAnnotations();
        assertThat(annotations)
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_FAILED)
                .containsEntry(AttachmentMetadata.ERROR_CODE, "invalid_api_key")
                .containsEntry(AttachmentMetadata.ERROR_MESSAGE, "bad key")
                .doesNotContainKeys(
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT);
    }

    @Test
    void clearRemovesTinyImageAnnotationsAndPreservesOthers() {
        var attachment = attachment();
        attachment.getMetadata().getAnnotations().put("storage.halo.run/local-relative-path", "images/a.png");
        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.now(), true);

        AttachmentMetadata.clear(attachment);

        assertThat(attachment.getMetadata().getAnnotations())
                .containsEntry("storage.halo.run/local-relative-path", "images/a.png")
                .doesNotContainKeys(
                        AttachmentMetadata.STATUS,
                        AttachmentMetadata.PROVIDER,
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT,
                        AttachmentMetadata.RESIZED,
                        AttachmentMetadata.ERROR_CODE,
                        AttachmentMetadata.ERROR_MESSAGE);
        assertThat(AttachmentMetadata.isProcessed(attachment)).isFalse();
    }

    @Test
    void sanitizeMessageNormalizesLineBreaksAndLimitsLength() {
        assertThat(AttachmentMetadata.sanitizeMessage(" a\r\n\tb ")).isEqualTo("a b");
        assertThat(AttachmentMetadata.sanitizeMessage("x".repeat(400))).hasSize(240);
        assertThat(AttachmentMetadata.sanitizeMessage(null)).isEmpty();
    }

    private static Attachment attachment() {
        var attachment = new Attachment();
        var metadata = new Metadata();
        metadata.setName("attachment-1");
        metadata.setAnnotations(new HashMap<>());
        attachment.setMetadata(metadata);
        return attachment;
    }
}
