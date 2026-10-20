package com.sree.swingengine.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class ResearchConsoleProtectionTest {
    @TempDir Path temp;
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test void thirdPartySeedCannotBeSelectedForFrozenValidation() {
        var catalog=new ResearchCatalogService(temp,mapper);
        assertThatThrownBy(()->catalog.dataset("NSEDATA4ME-"+"a13d8112c71528183fff44ac8b27a1458bea3da4"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown frozen dataset");
    }
    @Test void developmentUniverseCannotBeSelectedForFrozenValidation() {
        var catalog=new ResearchCatalogService(temp,mapper);
        assertThatThrownBy(()->catalog.dataset("NSE-FREE-DEV-2015-2026-V1"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown frozen dataset");
    }
    @Test void developmentShieldCannotBeSelectedForProtectedOrFinalValidation() {
        var catalog=new ResearchCatalogService(temp,mapper);
        assertThatThrownBy(()->catalog.dataset("NSE-FREE-DEV-2015-2026-V3"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->catalog.dataset("NSE-FREE-DEV-2015-2026-V2"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown frozen dataset");
    }
    @Test void protectedPartitionIsBlockedWithoutExplicitOneTimeIntent() {
        assertThatThrownBy(() -> ResearchAccessPolicy.authorize(
                ResearchCatalogService.PartitionStatus.UNUSED_SEALED,
                OpsResearchProperties.Intent.REPRODUCE_CONSUMED)).hasMessageContaining("blocked");
        assertThat(ResearchAccessPolicy.authorize(ResearchCatalogService.PartitionStatus.UNUSED_SEALED,
                OpsResearchProperties.Intent.ONE_TIME_PROTECTED).claimRequired()).isTrue();
        assertThatThrownBy(() -> ResearchAccessPolicy.authorize(
                ResearchCatalogService.PartitionStatus.CONSUMED,
                OpsResearchProperties.Intent.ONE_TIME_PROTECTED)).hasMessageContaining("REPRODUCE_CONSUMED");
    }

    @Test void datasetManifestAndEveryPayloadHashMustMatch() throws Exception {
        Path root = temp.resolve("research-data/TEST"); Files.createDirectories(root);
        Path payload = root.resolve("payload.txt"); Files.writeString(payload, "frozen");
        var manifest = Map.of("dataset_id", "TEST", "snapshot_files",
                Map.of("payload.txt", ResearchCatalogService.sha256(payload)));
        mapper.writeValue(root.resolve("manifest.json").toFile(), manifest);
        String pin = ResearchCatalogService.sha256(root.resolve("manifest.json"));
        var catalog = new ResearchCatalogService(temp, mapper);
        var spec = new ResearchCatalogService.DatasetSpec("TEST", pin, List.of());
        assertThat(catalog.verifyDataset(spec).valid()).isTrue();
        Files.writeString(payload, "drift");
        assertThat(catalog.verifyDataset(spec).valid()).isFalse();
    }

    @Test void approvedResearchClaimCanOnlyBeConsumedOnce() throws Exception {
        var expected = new ResearchClaimGuard.Request("DATA", "d".repeat(64), "STRATEGY",
                "s".repeat(64), "NEW_FORWARD");
        Path claim = temp.resolve("claim.json");
        mapper.writeValue(claim.toFile(), Map.of(
                "claim_id", "claim-001", "state", "APPROVED",
                "acknowledgement", ResearchClaimGuard.ACKNOWLEDGEMENT,
                "dataset_id", expected.datasetId(), "dataset_hash", expected.datasetHash(),
                "strategy_id", expected.strategyId(), "strategy_hash", expected.strategyHash(),
                "partition", expected.partition(), "created_at", "2026-10-04T00:00:00Z"));
        var guard = new ResearchClaimGuard(mapper,
                Clock.fixed(Instant.parse("2026-10-04T01:00:00Z"), ZoneOffset.UTC));
        assertThat(Files.exists(guard.consume(claim, expected))).isTrue();
        assertThatThrownBy(() -> guard.consume(claim, expected)).hasMessageContaining("already consumed");
    }
}
