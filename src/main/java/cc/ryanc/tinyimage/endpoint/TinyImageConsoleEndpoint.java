package cc.ryanc.tinyimage.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springframework.web.reactive.function.server.RequestPredicates.contentType;

import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.EnqueueSummary;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.stats.TinyImageStats;
import cc.ryanc.tinyimage.stats.TinyImageStatsService;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;

@Component
@RequiredArgsConstructor
public class TinyImageConsoleEndpoint implements CustomEndpoint {

    private static final String TAG = "console.api.tinyimage.halo.run/v1alpha1/TinyImage";

    private static final int MAX_ATTACHMENT_NAMES = 500;

    private final TinyImageStatsService statsService;

    private final CompressionJobService jobService;

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET(
                        "/stats",
                        this::getStats,
                        builder -> builder.operationId("GetTinyImageStats")
                                .tag(TAG)
                                .description("Get TinyImage compression statistics and recent records.")
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("limit")
                                        .required(false)
                                        .description("Maximum recent records to return, from 1 to 100."))
                                .response(responseBuilder().implementation(TinyImageStats.class)))
                .POST(
                        "/attachments/-/compress",
                        contentType(MediaType.APPLICATION_JSON),
                        this::compressAttachments,
                        builder -> builder.operationId("CompressTinyImageAttachments")
                                .tag(TAG)
                                .description(
                                        "Queue selected attachments or all unprocessed library images for compression.")
                                .requestBody(requestBodyBuilder()
                                        .required(true)
                                        .implementation(CompressAttachmentsRequest.class))
                                .response(responseBuilder().implementation(CompressAttachmentsResponse.class)))
                .build();
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("console.api.tinyimage.halo.run/v1alpha1");
    }

    private Mono<ServerResponse> getStats(ServerRequest request) {
        Integer limit;
        try {
            limit = request.queryParam("limit").map(Integer::valueOf).orElse(null);
        } catch (NumberFormatException error) {
            return Mono.error(new ServerWebInputException("limit 参数无效"));
        }
        return statsService.getStats(limit).flatMap(stats -> ServerResponse.ok().bodyValue(stats));
    }

    private Mono<ServerResponse> compressAttachments(ServerRequest request) {
        return request.bodyToMono(CompressAttachmentsRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空")))
                .flatMap(payload -> {
                    boolean scanAll = Boolean.TRUE.equals(payload.scanAll());
                    var rawNames = payload.attachmentNames() == null ? List.<String>of() : payload.attachmentNames();
                    if (scanAll && !rawNames.isEmpty()) {
                        return Mono.error(new ServerWebInputException("scanAll 与 attachmentNames 不能同时提供"));
                    }
                    if (!scanAll && rawNames.isEmpty()) {
                        return Mono.error(new ServerWebInputException("请选择需要压缩的附件或启用 scanAll"));
                    }
                    if (rawNames.size() > MAX_ATTACHMENT_NAMES) {
                        return Mono.error(new ServerWebInputException("单次最多压缩 " + MAX_ATTACHMENT_NAMES + " 个附件"));
                    }
                    var names = scanAll
                            ? List.<String>of()
                            : new ArrayList<>(new LinkedHashSet<>(rawNames.stream()
                                    .filter(name -> name != null && !name.isBlank())
                                    .map(String::trim)
                                    .toList()));
                    if (!scanAll && names.isEmpty()) {
                        return Mono.error(new ServerWebInputException("请选择需要压缩的附件"));
                    }
                    var summaryMono = scanAll ? jobService.enqueueAllUnprocessed() : jobService.enqueueNames(names);
                    return summaryMono
                            .map(summary -> toResponse(scanAll, summary))
                            .onErrorMap(
                                    error -> error instanceof CompressionException
                                            && ((CompressionException) error).getScope()
                                                    == CompressionException.ErrorScope.JOB,
                                    error -> new ServerWebInputException(error.getMessage()))
                            .flatMap(response -> ServerResponse.ok().bodyValue(response));
                });
    }

    private static CompressAttachmentsResponse toResponse(boolean scanAll, EnqueueSummary summary) {
        return new CompressAttachmentsResponse(
                scanAll,
                summary.total(),
                summary.queued(),
                summary.skipped(),
                summary.unsupported(),
                summary.notFound());
    }
}
