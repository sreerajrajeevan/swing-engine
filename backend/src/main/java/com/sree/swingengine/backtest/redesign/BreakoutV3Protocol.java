package com.sree.swingengine.backtest.redesign;

import com.sree.swingengine.backtest.BacktestEngine;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.Objects;

/** Separate one-shot V3 access protocol. It cannot authorize FORWARD-1 or any external partition. */
public final class BreakoutV3Protocol {
    private BreakoutV3Protocol() {}

    public enum Fold { DEVELOPMENT, FORWARD_2 }

    public static TrainV2Protocol.Window window(Fold fold) {
        return TrainV2Protocol.window(fold == Fold.DEVELOPMENT
                ? TrainV2Protocol.Fold.DEVELOPMENT : TrainV2Protocol.Fold.FORWARD_2);
    }

    public static TrainV2Protocol.Window authorizeDevelopment() {
        return window(Fold.DEVELOPMENT);
    }

    public static TrainV2Protocol.Window authorizeForward2(String suppliedSpec, Path developmentReport,
                                                            Path forwardClaim) throws IOException {
        if (!FrozenBreakoutV3.SPEC.equals(Objects.requireNonNull(suppliedSpec)))
            throw new IllegalStateException("Frozen V3 specification mismatch");
        if (!Files.isRegularFile(developmentReport))
            throw new IllegalStateException("DEVELOPMENT report required before FORWARD-2");
        Files.writeString(forwardClaim, suppliedSpec + "\n", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return window(Fold.FORWARD_2);
    }

    public static void requireBoundedHistory(TrainV2Protocol.Window window, BacktestEngine.History history) {
        TrainV2Protocol.requireBoundedHistory(window, history);
        LocalDate end = window.end();
        if (end.isAfter(LocalDate.of(2026, 3, 23)))
            throw new IllegalArgumentException("External VALIDATION and HOLDOUT are inaccessible");
    }
}
