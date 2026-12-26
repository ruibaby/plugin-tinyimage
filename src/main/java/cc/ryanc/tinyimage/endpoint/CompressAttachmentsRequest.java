package cc.ryanc.tinyimage.endpoint;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record CompressAttachmentsRequest(
        @Nullable List<String> attachmentNames,
        @Nullable Boolean scanAll,
        @Nullable Boolean retryFailed) {}
