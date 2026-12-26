package cc.ryanc.tinyimage.endpoint;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.core.AttachmentRestoreService;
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

    private AttachmentRestoreService restoreService;

    private WebTestClient webClient;

    @BeforeEach
    void setUp() {
        statsService = mock(TinyImageStatsService.class);
        jobService = mock(CompressionJobService.class);
        restoreService = mock(AttachmentRestoreService.class);
        var endpoint = new TinyImageConsoleEndpoint(statsService, jobService, restoreService);
        webClient = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    @Test
    void listsPaginatedRecordsWithFilters() {
        var view = new CompressionRecordView(
                "r1",
                "a1",
                "a1.png",
                "/upload/a1.png",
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
                null,
                false,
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

        webClient.get().uri("/records?status=bogus").exchange().expectStatus().isBadRequest();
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

    @Test
    void listsRestoresDeletesAndEmptiesTrash() {
        var view = new CompressionRecordView(
                "r1",
                "a1",
                "hero.png",
                "/upload/hero.png",
                "image/png",
                "tinypng",
                "compressed",
                2000,
                500,
                1500,
                75.0,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true,
                2000L,
                null,
                null);
        when(statsService.listTrash("hero", 1, 20)).thenReturn(Mono.just(new ListResult<>(1, 20, 1, List.of(view))));
        when(restoreService.restoreRecords(List.of("r1")))
                .thenReturn(Mono.just(new AttachmentRestoreService.TrashActionSummary(1, 1, 0, 0, 0, 2000, null)));
        when(restoreService.deleteBackups(List.of("r1")))
                .thenReturn(Mono.just(new AttachmentRestoreService.TrashActionSummary(1, 1, 0, 0, 0, 2000, null)));
        when(restoreService.emptyTrash())
                .thenReturn(Mono.just(new AttachmentRestoreService.EmptyTrashSummary(3, 6000)));

        webClient
                .get()
                .uri("/trash?page=1&size=20&keyword=hero")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.total")
                .isEqualTo(1)
                .jsonPath("$.items[0].backupAvailable")
                .isEqualTo(true);

        webClient
                .post()
                .uri("/trash/-/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"recordNames\":[\"r1\",\"r1\"]}")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.succeeded")
                .isEqualTo(1)
                .jsonPath("$.bytes")
                .isEqualTo(2000);

        webClient
                .post()
                .uri("/trash/-/delete")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"recordNames\":[\"r1\"]}")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.succeeded")
                .isEqualTo(1);

        webClient
                .post()
                .uri("/trash/-/empty")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.deletedCount")
                .isEqualTo(3)
                .jsonPath("$.freedBytes")
                .isEqualTo(6000);

        webClient
                .post()
                .uri("/trash/-/restore")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"recordNames\":[]}")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }
}
