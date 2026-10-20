package com.sree.swingengine.ops;

/** Fail-closed access policy evaluated before any partition payload is loaded. */
public final class ResearchAccessPolicy {
    private ResearchAccessPolicy() {}

    public record Decision(String runLabel, boolean claimRequired) {}

    public static Decision authorize(ResearchCatalogService.PartitionStatus status,
                                     OpsResearchProperties.Intent intent) {
        if (intent == null) throw new IllegalStateException("Explicit ops.research.intent is required");
        return switch (status) {
            case CONSUMED -> {
                if (intent != OpsResearchProperties.Intent.REPRODUCE_CONSUMED)
                    throw new IllegalStateException("Consumed partition requires REPRODUCE_CONSUMED intent");
                yield new Decision("REPRODUCTION_ONLY_NOT_FRESH_EVIDENCE", false);
            }
            case UNUSED_SEALED -> {
                if (intent != OpsResearchProperties.Intent.ONE_TIME_PROTECTED)
                    throw new IllegalStateException("Protected partition is blocked; ONE_TIME_PROTECTED intent and claim are required");
                yield new Decision("ONE_TIME_PROTECTED_CLAIM", true);
            }
            case OPEN -> new Decision("OPEN_RESEARCH", false);
        };
    }
}
