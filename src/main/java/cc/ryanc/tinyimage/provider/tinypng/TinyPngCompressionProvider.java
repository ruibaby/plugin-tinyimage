package cc.ryanc.tinyimage.provider.tinypng;

import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.CompressionResult;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class TinyPngCompressionProvider implements CompressionProvider {

    public static final String ID = "tinypng";

    private static final Set<String> SUPPORTED_MEDIA_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

    private final TinyPngClient client;

    private final TinyImageSettingsService settingsService;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "TinyPNG";
    }

    @Override
    public Set<String> supportedMediaTypes() {
        return SUPPORTED_MEDIA_TYPES;
    }

    @Override
    public Mono<CompressionResult> compress(CompressionRequest request) {
        return settingsService
                .getSettings()
                .flatMap(settingsService::requireApiKey)
                .flatMap(apiKey -> client.upload(request.sourceFile(), request.mediaType(), apiKey)
                        .flatMap(upload -> {
                            var outputType = CompressionProvider.normalizeMediaType(upload.outputType());
                            if (!CompressionProvider.normalizeMediaType(request.mediaType())
                                    .equals(outputType)) {
                                return Mono.error(new CompressionException(
                                        CompressionErrorCodes.FORMAT_CHANGED,
                                        CompressionException.ErrorScope.ATTACHMENT,
                                        "压缩结果格式与原图不一致"));
                            }
                            var usageMonth = YearMonth.now(ZoneOffset.UTC).toString();
                            if (upload.outputSize() <= 0 || upload.outputSize() >= request.originalSize()) {
                                return Mono.just(new CompressionResult(
                                        ID,
                                        null,
                                        outputType,
                                        request.originalSize(),
                                        upload.outputSize(),
                                        null,
                                        null,
                                        upload.outputWidth(),
                                        upload.outputHeight(),
                                        upload.usageCount(),
                                        usageMonth));
                            }
                            return client.download(upload.location(), apiKey, upload.outputSize())
                                    .map(compressedFile -> new CompressionResult(
                                            ID,
                                            compressedFile,
                                            outputType,
                                            request.originalSize(),
                                            upload.outputSize(),
                                            null,
                                            null,
                                            upload.outputWidth(),
                                            upload.outputHeight(),
                                            upload.usageCount(),
                                            usageMonth));
                        }))
                .onErrorMap(
                        error -> !(error instanceof CompressionException),
                        error -> new CompressionException(
                                CompressionErrorCodes.UNKNOWN,
                                CompressionException.ErrorScope.JOB,
                                "TinyPNG 压缩失败",
                                error));
    }
}
