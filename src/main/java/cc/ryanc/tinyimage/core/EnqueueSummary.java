package cc.ryanc.tinyimage.core;

import java.util.Collection;

public record EnqueueSummary(int total, int queued, int skipped, int unsupported, int notFound) {

    public static EnqueueSummary fromOutcomes(Collection<EnqueueOutcome> outcomes) {
        int queued = 0;
        int skipped = 0;
        int unsupported = 0;
        int notFound = 0;
        for (EnqueueOutcome outcome : outcomes) {
            switch (outcome) {
                case QUEUED -> queued++;
                case UNSUPPORTED_MEDIA_TYPE, STORAGE_UNSUPPORTED -> unsupported++;
                case NOT_FOUND -> notFound++;
                case IN_PROGRESS, ALREADY_PROCESSED, BELOW_MIN_SIZE, EXCLUDED, NOT_CONFIGURED, DISABLED -> skipped++;
            }
        }
        return new EnqueueSummary(outcomes.size(), queued, skipped, unsupported, notFound);
    }

    public static EnqueueSummary single(EnqueueOutcome outcome) {
        return fromOutcomes(java.util.List.of(outcome));
    }
}
