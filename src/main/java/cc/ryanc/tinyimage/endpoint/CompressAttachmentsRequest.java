package cc.ryanc.tinyimage.endpoint;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record CompressAttachmentsRequest(
        @Schema(nullable = true) @Nullable List<String> attachmentNames,
        @Schema(nullable = true) @Nullable Boolean scanAll,
        @Schema(nullable = true) @Nullable Boolean retryFailed) {}
