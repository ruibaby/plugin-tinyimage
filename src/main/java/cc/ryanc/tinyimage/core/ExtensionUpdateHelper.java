package cc.ryanc.tinyimage.core;

import java.time.Duration;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import run.halo.app.extension.Extension;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Component
@RequiredArgsConstructor
public class ExtensionUpdateHelper {

    private static final int MAX_RETRIES = 5;

    private static final Duration INITIAL_BACKOFF = Duration.ofMillis(40);

    private final ReactiveExtensionClient client;

    public <E extends Extension> Mono<E> updateWithRetry(Class<E> type, String name, Function<E, Mono<E>> mutator) {
        return Mono.defer(() -> client.fetch(type, name).flatMap(mutator).flatMap(client::update))
                .retryWhen(Retry.backoff(MAX_RETRIES, INITIAL_BACKOFF)
                        .jitter(0.3)
                        .filter(OptimisticLockingFailureException.class::isInstance)
                        .doBeforeRetry(signal -> log.debug(
                                "Retrying optimistic lock conflict on {} {} (attempt {})",
                                type.getSimpleName(),
                                name,
                                signal.totalRetries() + 1)));
    }
}
