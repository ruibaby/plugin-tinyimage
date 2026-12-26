package cc.ryanc.tinyimage.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Metadata;

class AttachmentMetadataTest {

    @Test
    void markCompressedWritesIndexedLabelsAndDetailAnnotationsWhilePreservingExistingValues() {
        var attachment = attachment();
        attachment.getMetadata().getLabels().put("existing-label", "keep");
        attachment.getMetadata().getAnnotations().put("existing", "value");

        AttachmentMetadata.markCompressed(
                attachment, "tinypng", 1000, 250, Instant.parse("2026-12-26T01:02:03Z"), true);

        assertThat(attachment.getMetadata().getLabels())
                .containsEntry("existing-label", "keep")
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_COMPRESSED)
                .containsEntry(AttachmentMetadata.PROVIDER, "tinypng")
                .containsEntry(AttachmentMetadata.RESIZED, "true");
        assertThat(attachment.getMetadata().getAnnotations())
                .containsEntry("existing", "value")
                .containsEntry(AttachmentMetadata.ORIGINAL_SIZE, "1000")
                .containsEntry(AttachmentMetadata.SAVED_BYTES, "750")
                .containsEntry(AttachmentMetadata.COMPRESSED_AT, "2026-12-26T01:02:03Z")
                .doesNotContainKeys(
                        AttachmentMetadata.STATUS,
                        AttachmentMetadata.PROVIDER,
                        AttachmentMetadata.RESIZED,
                        AttachmentMetadata.ERROR_CODE,
                        AttachmentMetadata.ERROR_MESSAGE);
        assertThat(AttachmentMetadata.isCompressed(attachment)).isTrue();
    }

    @Test
    void markFailedReplacesStaleSuccessFields() {
        var attachment = attachment();
        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.now(), true);

        AttachmentMetadata.markFailed(attachment, "tinypng", "invalid_api_key", "  bad\n key  ");

        assertThat(attachment.getMetadata().getLabels())
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_FAILED)
                .containsEntry(AttachmentMetadata.PROVIDER, "tinypng")
                .doesNotContainKey(AttachmentMetadata.RESIZED);
        assertThat(attachment.getMetadata().getAnnotations())
                .containsEntry(AttachmentMetadata.ERROR_CODE, "invalid_api_key")
                .containsEntry(AttachmentMetadata.ERROR_MESSAGE, "bad key")
                .doesNotContainKeys(
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT);
    }

    @Test
    void markRestoredSetsRestoredLabelAndClearsDetailAnnotations() {
        var attachment = attachment();
        attachment.getMetadata().getAnnotations().put("storage.halo.run/local-relative-path", "images/a.png");
        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.now(), true);

        AttachmentMetadata.markRestored(attachment);

        assertThat(attachment.getMetadata().getLabels())
                .containsEntry(AttachmentMetadata.STATUS, AttachmentMetadata.STATUS_RESTORED)
                .doesNotContainKeys(AttachmentMetadata.PROVIDER, AttachmentMetadata.RESIZED);
        assertThat(attachment.getMetadata().getAnnotations())
                .containsEntry("storage.halo.run/local-relative-path", "images/a.png")
                .doesNotContainKeys(
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT,
                        AttachmentMetadata.ERROR_CODE,
                        AttachmentMetadata.ERROR_MESSAGE);
        assertThat(AttachmentMetadata.isRestored(attachment)).isTrue();
        assertThat(AttachmentMetadata.isExcludedFromBulkScan(attachment)).isTrue();
        assertThat(AttachmentMetadata.isProcessed(attachment)).isFalse();
    }

    @Test
    void clearRemovesAllTinyImageLabelsAndAnnotations() {
        var attachment = attachment();
        attachment.getMetadata().getLabels().put("custom", "yes");
        attachment.getMetadata().getAnnotations().put("storage.halo.run/local-relative-path", "images/a.png");
        AttachmentMetadata.markCompressed(attachment, "tinypng", 1000, 250, Instant.now(), true);

        AttachmentMetadata.clear(attachment);

        assertThat(attachment.getMetadata().getLabels())
                .containsEntry("custom", "yes")
                .doesNotContainKeys(AttachmentMetadata.STATUS, AttachmentMetadata.PROVIDER, AttachmentMetadata.RESIZED);
        assertThat(attachment.getMetadata().getAnnotations())
                .containsEntry("storage.halo.run/local-relative-path", "images/a.png")
                .doesNotContainKeys(
                        AttachmentMetadata.ORIGINAL_SIZE,
                        AttachmentMetadata.SAVED_BYTES,
                        AttachmentMetadata.COMPRESSED_AT,
                        AttachmentMetadata.ERROR_CODE,
                        AttachmentMetadata.ERROR_MESSAGE);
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
        metadata.setLabels(new HashMap<>());
        metadata.setAnnotations(new HashMap<>());
        attachment.setMetadata(metadata);
        return attachment;
    }
}
