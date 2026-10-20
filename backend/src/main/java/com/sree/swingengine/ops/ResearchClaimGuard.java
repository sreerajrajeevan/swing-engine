package com.sree.swingengine.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;

@Service
public class ResearchClaimGuard {
    public static final String ACKNOWLEDGEMENT = "ONE_TIME_PROTECTED_RESEARCH_RUN";
    private static final Logger log = LoggerFactory.getLogger(ResearchClaimGuard.class);
    private final ObjectMapper mapper;
    private final Clock clock;

    public record Request(String datasetId, String datasetHash, String strategyId, String strategyHash,
                          String partition) {}

    @Autowired
    public ResearchClaimGuard(ObjectMapper mapper) { this(mapper, Clock.systemUTC()); }
    ResearchClaimGuard(ObjectMapper mapper, Clock clock) { this.mapper = mapper; this.clock = clock; }

    /** Consumes an explicit approved claim before protected data can be loaded. */
    public Path consume(Path claimFile, Request expected) {
        if (claimFile == null) throw new IllegalStateException("Protected partition requires an explicit claim file");
        try {
            var claim = mapper.readTree(claimFile.toFile());
            require("APPROVED".equals(claim.path("state").asText()), "claim state must be APPROVED");
            require(ACKNOWLEDGEMENT.equals(claim.path("acknowledgement").asText()), "claim acknowledgement missing");
            require(expected.datasetId().equals(claim.path("dataset_id").asText()), "claim dataset mismatch");
            require(expected.datasetHash().equals(claim.path("dataset_hash").asText()), "claim dataset hash mismatch");
            require(expected.strategyId().equals(claim.path("strategy_id").asText()), "claim strategy mismatch");
            require(expected.strategyHash().equals(claim.path("strategy_hash").asText()), "claim strategy hash mismatch");
            require(expected.partition().equals(claim.path("partition").asText()), "claim partition mismatch");
            require(!claim.path("claim_id").asText().isBlank(), "claim id required");
            Instant.parse(claim.path("created_at").asText());

            Path used = claimFile.resolveSibling(claimFile.getFileName() + ".used");
            String audit = "claim_id=" + claim.path("claim_id").asText() + "\nconsumed_at=" + Instant.now(clock)
                    + "\ndataset=" + expected.datasetId() + "\nstrategy=" + expected.strategyId()
                    + "\npartition=" + expected.partition() + "\n";
            Files.writeString(used, audit, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            log.warn("PROTECTED RESEARCH CLAIM CONSUMED: dataset={} strategy={} partition={} marker={}",
                    expected.datasetId(), expected.strategyId(), expected.partition(), used);
            return used;
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new IllegalStateException("Research claim was already consumed", e);
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) throw state;
            throw new IllegalStateException("Invalid research claim: " + e.getMessage(), e);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
