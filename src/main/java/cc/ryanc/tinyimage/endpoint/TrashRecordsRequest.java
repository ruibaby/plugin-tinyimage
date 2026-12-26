package cc.ryanc.tinyimage.endpoint;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record TrashRecordsRequest(
        @Schema(nullable = true) @Nullable List<String> recordNames) {}
