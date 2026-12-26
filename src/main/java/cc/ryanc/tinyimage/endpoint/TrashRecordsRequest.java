package cc.ryanc.tinyimage.endpoint;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record TrashRecordsRequest(@Nullable List<String> recordNames) {}
