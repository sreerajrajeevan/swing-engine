package com.sree.swingengine.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class ResearchCatalogService {
    public enum PartitionStatus { OPEN, UNUSED_SEALED, CONSUMED }
    public enum StrategyStatus { ACTIVE, REJECTED, INCONCLUSIVE, SEALED }

    public record PartitionSpec(String id, LocalDate start, LocalDate end, PartitionStatus status,
                                String snapshotFile) {}
    public record DatasetSpec(String id, String manifestSha256, List<PartitionSpec> partitions) {}
    public record ArchivedResult(String path, String sha256) {}
    public record StrategySpec(String id, StrategyStatus status, String artifact, String sha256,
                               boolean executable, Map<String, ArchivedResult> archivedResults) {}
    public record Verification(boolean valid, String detail) {}

    private static final List<DatasetSpec> DATASETS = List.of(
            new DatasetSpec("NSE-RESEARCH-2022PREFIX-V1",
                    "70858ecbde60a1c876d446414dfb469c426976f0bb918b77f6d76dd304ffffe4",
                    List.of(new PartitionSpec("CONFIRMATION_2023", LocalDate.of(2023, 1, 3),
                            LocalDate.of(2023, 12, 29), PartitionStatus.CONSUMED,
                            "confirmation-history.jsonl.gz"))),
            new DatasetSpec("NSE-RESEARCH-2023PREFIX-V1",
                    "d47f50a9844f3c65b117a7fd03d58007b6744fb6459813fb77408303ca9ec6c3",
                    List.of(
                            new PartitionSpec("DEVELOPMENT", LocalDate.of(2024, 1, 4),
                                    LocalDate.of(2025, 3, 27), PartitionStatus.CONSUMED,
                                    "development.jsonl.gz"),
                            new PartitionSpec("DEV_A", LocalDate.of(2024, 1, 4),
                                    LocalDate.of(2024, 10, 29), PartitionStatus.CONSUMED,
                                    "development.jsonl.gz"),
                            new PartitionSpec("DEV_B", LocalDate.of(2024, 10, 30),
                                    LocalDate.of(2025, 3, 27), PartitionStatus.CONSUMED,
                                    "development.jsonl.gz"),
                            new PartitionSpec("NEW_FORWARD", LocalDate.of(2025, 3, 28),
                                    LocalDate.of(2025, 5, 16), PartitionStatus.UNUSED_SEALED,
                                    "sealed-forward.jsonl.gz"),
                            new PartitionSpec("NEW_HISTORICAL_HOLDOUT", LocalDate.of(2025, 5, 19),
                                    LocalDate.of(2025, 6, 30), PartitionStatus.UNUSED_SEALED,
                                    "sealed-holdout.jsonl.gz"))));

    private static final List<StrategySpec> STRATEGIES = List.of(
            new StrategySpec("BASELINE_V1", StrategyStatus.ACTIVE,
                    "src/main/java/com/sree/swingengine/analysis/strategy/StrategyRules.java",
                    "ca299ec0d9bae7c1e328c3cc5139b577c1ce273221f0ae95105c794cb5123b2c", true, Map.of()),
            new StrategySpec("BREAKOUT_V2_REJECTED", StrategyStatus.REJECTED,
                    "docs/experiments/train-v2/freeze-decision.md",
                    "4ddc56c35168b498bf3b87547165025c72dba45825a9bb39a31fefe98151bf66", false, Map.of()),
            new StrategySpec("BREAKOUT_V3_REJECTED", StrategyStatus.REJECTED,
                    "docs/experiments/breakout-v3/frozen-spec.md",
                    "323108387fa8b35350656a0ea91fa0902a655f59c378334cb9431da52f8cfecc", false, Map.of()),
            new StrategySpec("BREAKOUT_V4", StrategyStatus.INCONCLUSIVE,
                    "docs/experiments/breakout-v4/selection.json",
                    "2e228a8974fbab695126c785094d7a8e2cd0e598f36a661c484064c26808efae", false, Map.of()),
            new StrategySpec("BREAKOUT_V5_CONTINUATION_SAMPLE_LIMITED_V1", StrategyStatus.REJECTED,
                    "docs/experiments/breakout-v5/continuation-sample-limited.freeze.json",
                    "9f38d4751f3caf1f0b2961cea51b42d4c34a5fe4973db0c3b9c30919b0c603d3", false, Map.of(
                    "NSE-RESEARCH-2023PREFIX-V1:DEV_A", new ArchivedResult(
                            "docs/experiments/breakout-v5/concepts-report.txt",
                            "85d32987c346e4b51ef2fe9ea4aacc436df024a501d9e757d526ea004c0028b9"),
                    "NSE-RESEARCH-2023PREFIX-V1:DEV_B", new ArchivedResult(
                            "docs/experiments/breakout-v5/dev-b-confirmation/report.txt",
                            "8f937b54dbce1cf78fb146e0bc6199444ac5c3ae831a5be6cf4dbb4eddff07c7"),
                    "NSE-RESEARCH-2022PREFIX-V1:CONFIRMATION_2023", new ArchivedResult(
                            "docs/experiments/breakout-v5/2023-confirmation/report.txt",
                            "3e813ce56e9d97bdfff3890877dab0e44898f2539a0db848050e04d754b41f0c"))),
            new StrategySpec("TREND_PULLBACK_V1", StrategyStatus.REJECTED,
                    "docs/experiments/trend-pullback-v1/candidate.freeze.json",
                    "c49e6bec328307d7b97c047f77d4a6c40c128c514e305862d112905d7cf73a05", false, Map.of(
                    "NSE-RESEARCH-2023PREFIX-V1:DEV_A", new ArchivedResult(
                            "docs/experiments/trend-pullback-v1/design-report.txt",
                            "78dc8c0f3ae485c208676a24714bb639b86bf669eed63f1a7c58f670491416ab"))),
            new StrategySpec("MOMENTUM_CONTINUATION_V1", StrategyStatus.REJECTED,
                    "docs/experiments/momentum-continuation-v1/candidate.freeze.json",
                    "f2ba6c66045d9cce0ba9acf0a62e93a54e71191a9462e33f97fe9d6181269586", false, Map.of(
                    "NSE-RESEARCH-2023PREFIX-V1:DEV_A", new ArchivedResult(
                            "docs/experiments/momentum-continuation-v1/design-report.txt",
                            "ddca02a9deaf5f36872b9a905cab4880c16c17d04df87a66b68f6d6823443722"))),
            new StrategySpec("MEAN_REVERSION_V1", StrategyStatus.REJECTED,
                    "docs/experiments/mean-reversion-v1/candidate.freeze.json",
                    "266787d8ac45a29bd99e2eb7158379b0731ca31212f4e3723cee8667a3837023", false, Map.of(
                    "NSE-RESEARCH-2023PREFIX-V1:DEV_A", new ArchivedResult(
                            "docs/experiments/mean-reversion-v1/design-report.txt",
                            "bb831b6b44bd9fea48c253df1858421db24489b3d2e3724269692e2dcf88e960"))));

    private final Path repositoryRoot;
    private final ObjectMapper mapper;

    @Autowired
    public ResearchCatalogService(ObjectMapper mapper) {
        this(Path.of(System.getProperty("user.dir")), mapper);
    }

    ResearchCatalogService(Path repositoryRoot, ObjectMapper mapper) {
        this.repositoryRoot = repositoryRoot.toAbsolutePath().normalize();
        this.mapper = mapper;
    }

    public Path repositoryRoot() { return repositoryRoot; }
    public List<DatasetSpec> datasets() { return DATASETS; }
    public List<StrategySpec> strategies() { return STRATEGIES; }

    public DatasetSpec dataset(String id) {
        return DATASETS.stream().filter(d -> d.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown frozen dataset: " + id));
    }

    public StrategySpec strategy(String id) {
        return STRATEGIES.stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown frozen strategy: " + id));
    }

    public PartitionSpec partition(DatasetSpec dataset, String id) {
        return dataset.partitions().stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown dataset partition: " + id));
    }

    public Verification verifyDataset(DatasetSpec dataset) {
        try {
            Path root = inside(repositoryRoot, "research-data/" + dataset.id());
            Path manifest = inside(root, "manifest.json");
            if (!sha256(manifest).equals(dataset.manifestSha256()))
                return new Verification(false, "manifest fingerprint mismatch");
            var tree = mapper.readTree(manifest.toFile());
            if (!dataset.id().equals(tree.path("dataset_id").asText()))
                return new Verification(false, "manifest dataset id mismatch");
            for (var fields = tree.path("snapshot_files").fields(); fields.hasNext();) {
                var field = fields.next();
                Path snapshot = inside(root, field.getKey());
                if (!sha256(snapshot).equals(field.getValue().asText()))
                    return new Verification(false, "snapshot drift: " + field.getKey());
            }
            return new Verification(true, "manifest and snapshot files match");
        } catch (Exception e) {
            return new Verification(false, e.getMessage());
        }
    }

    public Verification verifyStrategy(StrategySpec strategy) {
        try {
            return sha256(inside(repositoryRoot, strategy.artifact())).equals(strategy.sha256())
                    ? new Verification(true, "strategy artifact matches")
                    : new Verification(false, "strategy artifact fingerprint mismatch");
        } catch (Exception e) {
            return new Verification(false, e.getMessage());
        }
    }

    public String format() {
        var out = new StringBuilder("RESEARCH DATASET / STRATEGY REGISTRY\n");
        for (var dataset : DATASETS) {
            var verified = verifyDataset(dataset);
            out.append("DATASET ").append(dataset.id()).append(" hash=").append(dataset.manifestSha256())
                    .append(" verification=").append(verified.valid() ? "VALID" : "INVALID")
                    .append(" (").append(verified.detail()).append(")\n");
            for (var partition : dataset.partitions())
                out.append("  ").append(partition.id()).append(' ')
                        .append(partition.start()).append("..").append(partition.end())
                        .append(" status=").append(partition.status()).append('\n');
        }
        for (var strategy : STRATEGIES) {
            var verified = verifyStrategy(strategy);
            out.append("STRATEGY ").append(strategy.id()).append(" status=").append(strategy.status())
                    .append(" hash=").append(strategy.sha256())
                    .append(" verification=").append(verified.valid() ? "VALID" : "INVALID")
                    .append(" execution=").append(strategy.executable() ? "REGISTERED" : "ARCHIVE_ONLY")
                    .append(" archivedResults=").append(strategy.archivedResults().size())
                    .append('\n');
        }
        return out.toString().strip();
    }

    static String sha256(Path file) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) >= 0;) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path inside(Path root, String relative) throws IOException {
        Objects.requireNonNull(relative);
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path path = normalizedRoot.resolve(relative).normalize();
        if (!path.startsWith(normalizedRoot) || !Files.exists(path))
            throw new IOException("Missing or unsafe research path: " + relative);
        Path realRoot = normalizedRoot.toRealPath();
        Path realPath = path.toRealPath();
        if (!realPath.startsWith(realRoot) || !Files.isRegularFile(realPath) && !Files.isDirectory(realPath))
            throw new IOException("Research path escapes its root: " + relative);
        return realPath;
    }
}
