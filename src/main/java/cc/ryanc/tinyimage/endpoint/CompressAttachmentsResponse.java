package cc.ryanc.tinyimage.endpoint;

public record CompressAttachmentsResponse(
        boolean scanAll, int total, int queued, int skipped, int unsupported, int notFound) {}
