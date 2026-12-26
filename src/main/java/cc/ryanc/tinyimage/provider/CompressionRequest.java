package cc.ryanc.tinyimage.provider;

import java.nio.file.Path;

public record CompressionRequest(
        String attachmentName,
        String fileName,
        String mediaType,
        Path sourceFile,
        long originalSize,
        CompressionOptions options) {

    public CompressionRequest(
            String attachmentName, String fileName, String mediaType, Path sourceFile, long originalSize) {
        this(attachmentName, fileName, mediaType, sourceFile, originalSize, CompressionOptions.defaults());
    }
}
