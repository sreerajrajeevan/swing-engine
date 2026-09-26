package com.sree.swingengine.backtest.diagnostics;

/** Counts remain visible; outcome metrics/features require a later explicit unlock. */
public final class HoldoutGuard {
    private final boolean holdoutUnlocked;
    private HoldoutGuard(boolean holdoutUnlocked) { this.holdoutUnlocked=holdoutUnlocked; }
    public static HoldoutGuard locked() { return new HoldoutGuard(false); }
    public static HoldoutGuard fromExplicitFlag(boolean unlock) { return new HoldoutGuard(unlock); }
    public void requireDetailedAccess(DiagnosticSplit.Name split) {
        if (split==DiagnosticSplit.Name.VALIDATION)
            throw new IllegalStateException("VALIDATION detailed diagnostics are outside this phase");
        if (split==DiagnosticSplit.Name.HOLDOUT && !holdoutUnlocked)
            throw new IllegalStateException("HOLDOUT is locked; freeze a final candidate before explicit unlock");
    }
    public boolean holdoutUnlocked() { return holdoutUnlocked; }
}
