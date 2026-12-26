package cc.ryanc.tinyimage.endpoint;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.EnqueueSummary;
import cc.ryanc.tinyimage.provider.ConnectionTestResult;
import cc.ryanc.tinyimage.stats.CompressionRecordView;
import cc.ryanc.tinyimage.stats.TinyImageStatsService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ListResult;

class TinyImageConsoleEndpointTest {

    private TinyImageStatsService statsService;

    private CompressionJobService jobService;

    private WebTestClient webClient;

    @BeforeEach
    void setUp() {
        statsService = mock(TinyImageStatsService.class);
        jobService = mock(CompressionJobService.class);
        var endpoint = new TinyImageConsoleEndpoint(statsService, jobService);
        webClient = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void listsPaginatedRecordsWithFilters() {
        var view = new CompressionRecordView(
                "r1",
                "a1",
                "a1.png",
                "image/png",
                "tinypng",
                "failed",
                1000,
                0,
                0,
                0.0,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                "rate_limited",
                "限流",
                null,
                null,
                null,
                null);
        when(statsService.listRecords("failed", "tinypng", "a1", 2, 10))
                .thenReturn(Mono.just(new ListResult<>(2, 10, 1, List.of(view))));

        webClient
                .get()
                .uri("/records?page=2&size=10&status=failed&provider=tinypng&keyword=a1")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.total")
                .isEqualTo(1)
                .jsonPath("$.items[0].attachmentName")
                .isEqualTo("a1");
    }

    @Test
    void supportsRetryFailedAndRejectsConflictingModes() {
        when(jobService.enqueueFailed()).thenReturn(Mono.just(new EnqueueSummary(2, 2, 0, 0, 0)));

        webClient
                .post()
                .uri("/attachments/-/compress")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"retryFailed\":true}")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.queued")
                .isEqualTo(2);

        verify(jobService).enqueueFailed();

        webClient
                .post()
                .uri("/attachments/-/compress")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"scanAll\":true,\"retryFailed\":true}")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void cancelsPendingJobsAndTestsProviderConnection() {
        when(jobService.cancelPending()).thenReturn(Mono.just(new CompressionJobService.CancelSummary(3, 1)));
        when(jobService.testActiveProviderConnection())
                .thenReturn(Mono.just(
                        new ConnectionTestResult("tinypng", "TinyPNG", true, "ok", "验证通过", 12, "2026-12", 500)));

        webClient
                .post()
                .uri("/jobs/-/cancel")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.cancelled")
                .isEqualTo(3)
                .jsonPath("$.running")
                .isEqualTo(1);

        webClient
                .post()
                .uri("/providers/-/test")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.ok")
                .isEqualTo(true)
                .jsonPath("$.usageCount")
                .isEqualTo(12);
    }
}
