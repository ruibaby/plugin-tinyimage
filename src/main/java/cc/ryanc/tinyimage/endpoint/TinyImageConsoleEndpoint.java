package cc.ryanc.tinyimage.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springframework.web.reactive.function.server.RequestPredicates.contentType;

import cc.ryanc.tinyimage.core.AttachmentRestoreService;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.EnqueueSummary;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.ConnectionTestResult;
import cc.ryanc.tinyimage.stats.CompressionRecordView;
import cc.ryanc.tinyimage.stats.TinyImageStats;
import cc.ryanc.tinyimage.stats.TinyImageStatsService;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
import run.halo.app.extension.ListResult;

@Component
@RequiredArgsConstructor
public class TinyImageConsoleEndpoint implements CustomEndpoint {

    private static final String TAG = "TinyImageV1alpha1Console";

    private static final int MAX_ATTACHMENT_NAMES = 500;

    private static final Set<String> VALID_RECORD_STATUSES =
            Set.of("all", "compressed", "skipped", "restored", "failed", "queued", "running", "processing");

    private final TinyImageStatsService statsService;

    private final CompressionJobService jobService;

    private final AttachmentRestoreService restoreService;

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
                .GET(
                        "/stats",
                        this::getStats,
                        builder -> builder.operationId("GetTinyImageStats")
                                .tag(TAG)
                                .description("Get TinyImage compression statistics, configuration, and quota.")
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("limit")
                                        .implementation(Integer.class)
                                        .required(false)
                                        .description("Maximum recent records to embed (0 to 100)."))
                                .response(responseBuilder().implementation(TinyImageStats.class)))
                .GET(
                        "/records",
                        this::listRecords,
                        builder -> builder.operationId("ListTinyImageRecords")
                                .tag(TAG)
                                .description("List paginated TinyImage compression records with filters.")
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("page")
                                        .implementation(Integer.class)
                                        .required(false)
                                        .description("1-based page number."))
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("size")
                                        .implementation(Integer.class)
                                        .required(false)
                                        .description("Page size, from 1 to 100."))
                                .parameter(
                                        parameterBuilder()
                                                .in(ParameterIn.QUERY)
                                                .name("status")
                                                .implementation(String.class)
                                                .required(false)
                                                .description(
                                                        "Filter by status: compressed, skipped, restored, failed, queued, running, processing."))
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("provider")
                                        .implementation(String.class)
                                        .required(false)
                                        .description("Filter by provider ID."))
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("keyword")
                                        .implementation(String.class)
                                        .required(false)
                                        .description("Filter by attachment display name."))
                                .response(responseBuilder()
                                        .implementation(ListResult.generateGenericClass(CompressionRecordView.class))))
                .GET(
                        "/trash",
                        this::listTrash,
                        builder -> builder.operationId("ListTinyImageTrash")
                                .tag(TAG)
                                .description("List paginated original image backups in the TinyImage recycle bin.")
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("page")
                                        .implementation(Integer.class)
                                        .required(false)
                                        .description("1-based page number."))
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("size")
                                        .implementation(Integer.class)
                                        .required(false)
                                        .description("Page size, from 1 to 100."))
                                .parameter(parameterBuilder()
                                        .in(ParameterIn.QUERY)
                                        .name("keyword")
                                        .implementation(String.class)
                                        .required(false)
                                        .description("Filter by attachment display name."))
                                .response(responseBuilder()
                                        .implementation(ListResult.generateGenericClass(CompressionRecordView.class))))
                .POST(
                        "/trash/-/restore",
                        contentType(MediaType.APPLICATION_JSON),
                        this::restoreTrash,
                        builder -> builder.operationId("RestoreTinyImageTrash")
                                .tag(TAG)
                                .description("Restore original image files from the recycle bin.")
                                .requestBody(
                                        requestBodyBuilder().required(true).implementation(TrashRecordsRequest.class))
                                .response(responseBuilder().implementation(TrashActionResponse.class)))
                .POST(
                        "/trash/-/delete",
                        contentType(MediaType.APPLICATION_JSON),
                        this::deleteTrash,
                        builder -> builder.operationId("DeleteTinyImageTrash")
                                .tag(TAG)
                                .description("Delete selected original image backups from the recycle bin.")
                                .requestBody(
                                        requestBodyBuilder().required(true).implementation(TrashRecordsRequest.class))
                                .response(responseBuilder().implementation(TrashActionResponse.class)))
                .POST(
                        "/trash/-/empty",
                        this::emptyTrash,
                        builder -> builder.operationId("EmptyTinyImageTrash")
                                .tag(TAG)
                                .description("Delete all original image backups in the recycle bin.")
                                .response(responseBuilder().implementation(EmptyTrashResponse.class)))
                .POST(
                        "/attachments/-/compress",
                        contentType(MediaType.APPLICATION_JSON),
                        this::compressAttachments,
                        builder -> builder.operationId("CompressTinyImageAttachments")
                                .tag(TAG)
                                .description(
                                        "Queue selected attachments, all unprocessed library images, or all failed records.")
                                .requestBody(requestBodyBuilder()
                                        .required(true)
                                        .implementation(CompressAttachmentsRequest.class))
                                .response(responseBuilder().implementation(CompressAttachmentsResponse.class)))
                .POST(
                        "/jobs/-/cancel",
                        this::cancelJobs,
                        builder -> builder.operationId("CancelTinyImageJobs")
                                .tag(TAG)
                                .description("Cancel pending queued compression jobs and clear halt state.")
                                .response(responseBuilder().implementation(CancelJobsResponse.class)))
                .POST(
                        "/providers/-/test",
                        this::testProvider,
                        builder -> builder.operationId("TestTinyImageProvider")
                                .tag(TAG)
                                .description("Verify active compression provider credentials and refresh quota.")
                                .response(responseBuilder().implementation(ConnectionTestResult.class)))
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

    private Mono<ServerResponse> listRecords(ServerRequest request) {
        Integer page;
        Integer size;
        try {
            page = request.queryParam("page").map(Integer::valueOf).orElse(null);
            size = request.queryParam("size").map(Integer::valueOf).orElse(null);
        } catch (NumberFormatException error) {
            return Mono.error(new ServerWebInputException("分页参数无效"));
        }
        var status = request.queryParam("status").orElse(null);
        if (status != null && !status.isBlank()) {
            var normalized = status.trim().toLowerCase(Locale.ROOT);
            if (!VALID_RECORD_STATUSES.contains(normalized)) {
                return Mono.error(new ServerWebInputException("status 参数无效"));
            }
            status = "all".equals(normalized) ? null : normalized;
        }
        var provider = request.queryParam("provider").orElse(null);
        var keyword = request.queryParam("keyword").orElse(null);
        return statsService
                .listRecords(status, provider, keyword, page, size)
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> compressAttachments(ServerRequest request) {
        return request.bodyToMono(CompressAttachmentsRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空")))
                .flatMap(payload -> {
                    boolean scanAll = Boolean.TRUE.equals(payload.scanAll());
                    boolean retryFailed = Boolean.TRUE.equals(payload.retryFailed());
                    var rawNames = payload.attachmentNames() == null ? List.<String>of() : payload.attachmentNames();
                    int modeCount = (scanAll ? 1 : 0) + (retryFailed ? 1 : 0) + (!rawNames.isEmpty() ? 1 : 0);
                    if (modeCount > 1) {
                        return Mono.error(new ServerWebInputException("scanAll、retryFailed 与 attachmentNames 不能同时提供"));
                    }
                    if (modeCount == 0) {
                        return Mono.error(new ServerWebInputException("请选择需要压缩的附件或指定批量操作模式"));
                    }
                    if (rawNames.size() > MAX_ATTACHMENT_NAMES) {
                        return Mono.error(new ServerWebInputException("单次最多压缩 " + MAX_ATTACHMENT_NAMES + " 个附件"));
                    }
                    var names = (!scanAll && !retryFailed)
                            ? new ArrayList<>(new LinkedHashSet<>(rawNames.stream()
                                    .filter(name -> name != null && !name.isBlank())
                                    .map(String::trim)
                                    .toList()))
                            : List.<String>of();
                    if (!scanAll && !retryFailed && names.isEmpty()) {
                        return Mono.error(new ServerWebInputException("请选择需要压缩的附件"));
                    }
                    Mono<EnqueueSummary> summaryMono;
                    if (scanAll) {
                        summaryMono = jobService.enqueueAllUnprocessed();
                    } else if (retryFailed) {
                        summaryMono = jobService.enqueueFailed();
                    } else {
                        summaryMono = jobService.enqueueNames(names);
                    }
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

    private Mono<ServerResponse> cancelJobs(ServerRequest request) {
        return jobService
                .cancelPending()
                .map(summary -> new CancelJobsResponse(summary.cancelled(), summary.running()))
                .flatMap(response -> ServerResponse.ok().bodyValue(response));
    }

    private Mono<ServerResponse> testProvider(ServerRequest request) {
        return jobService
                .testActiveProviderConnection()
                .onErrorMap(CompressionException.class, error -> new ServerWebInputException(error.getMessage()))
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> listTrash(ServerRequest request) {
        Integer page;
        Integer size;
        try {
            page = request.queryParam("page").map(Integer::valueOf).orElse(null);
            size = request.queryParam("size").map(Integer::valueOf).orElse(null);
        } catch (NumberFormatException error) {
            return Mono.error(new ServerWebInputException("分页参数无效"));
        }
        var keyword = request.queryParam("keyword").orElse(null);
        return statsService
                .listTrash(keyword, page, size)
                .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> restoreTrash(ServerRequest request) {
        return parseRecordNames(request)
                .flatMap(restoreService::restoreRecords)
                .map(TinyImageConsoleEndpoint::toTrashActionResponse)
                .flatMap(response -> ServerResponse.ok().bodyValue(response));
    }

    private Mono<ServerResponse> deleteTrash(ServerRequest request) {
        return parseRecordNames(request)
                .flatMap(restoreService::deleteBackups)
                .map(TinyImageConsoleEndpoint::toTrashActionResponse)
                .flatMap(response -> ServerResponse.ok().bodyValue(response));
    }

    private Mono<ServerResponse> emptyTrash(ServerRequest request) {
        return restoreService
                .emptyTrash()
                .map(summary -> new EmptyTrashResponse(summary.deletedCount(), summary.freedBytes()))
                .flatMap(response -> ServerResponse.ok().bodyValue(response));
    }

    private Mono<List<String>> parseRecordNames(ServerRequest request) {
        return request.bodyToMono(TrashRecordsRequest.class)
                .switchIfEmpty(Mono.error(new ServerWebInputException("请求体不能为空")))
                .flatMap(payload -> {
                    var rawNames = payload.recordNames() == null ? List.<String>of() : payload.recordNames();
                    if (rawNames.size() > MAX_ATTACHMENT_NAMES) {
                        return Mono.error(new ServerWebInputException("单次最多处理 " + MAX_ATTACHMENT_NAMES + " 条备份记录"));
                    }
                    var names = new ArrayList<>(new LinkedHashSet<>(rawNames.stream()
                            .filter(name -> name != null && !name.isBlank())
                            .map(String::trim)
                            .toList()));
                    if (names.isEmpty()) {
                        return Mono.error(new ServerWebInputException("请选择需要处理的备份记录"));
                    }
                    return Mono.just(names);
                });
    }

    private static TrashActionResponse toTrashActionResponse(AttachmentRestoreService.TrashActionSummary summary) {
        return new TrashActionResponse(
                summary.total(),
                summary.succeeded(),
                summary.skipped(),
                summary.notFound(),
                summary.failed(),
                summary.bytes(),
                summary.lastError());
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
