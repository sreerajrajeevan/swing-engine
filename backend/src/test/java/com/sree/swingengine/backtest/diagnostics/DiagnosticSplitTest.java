package com.sree.swingengine.backtest.diagnostics;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;

class DiagnosticSplitTest {
    @Test void predeclaredSplitUsesSessionsAndIsChronologicalWithoutOverlap() {
        var split=DiagnosticSplit.predeclared();
        assertThat(split.train().sessions()).hasSize(182);
        assertThat(split.validation().sessions()).hasSize(61);
        assertThat(split.holdout().sessions()).hasSize(60);
        assertThat(split.train().start()).isEqualTo(LocalDate.parse("2025-07-01"));
        assertThat(split.train().end()).isEqualTo(LocalDate.parse("2026-03-23"));
        assertThat(split.validation().start()).isEqualTo(LocalDate.parse("2026-03-24"));
        assertThat(split.validation().end()).isEqualTo(LocalDate.parse("2026-06-24"));
        assertThat(split.holdout().start()).isEqualTo(LocalDate.parse("2026-06-25"));
        assertThat(split.holdout().end()).isEqualTo(LocalDate.parse("2026-09-18"));
        assertThat(split.train().end()).isBefore(split.validation().start());
        assertThat(split.validation().end()).isBefore(split.holdout().start());
    }

    @Test void splitUsesOrderedSessionCountRatherThanCalendarSpan() {
        var first=LocalDate.parse("2026-01-01");
        var sparse=IntStream.range(0,10).mapToObj(i->first.plusDays(i*10L)).toList();
        var split=DiagnosticSplit.of(sparse);
        assertThat(split.train().sessions()).hasSize(6);
        assertThat(split.validation().sessions()).hasSize(2);
        assertThat(split.holdout().sessions()).hasSize(2);
    }

    @Test void holdoutRequiresExplicitUnlockAndValidationRemainsOutsideDiagnostics() {
        var locked=HoldoutGuard.locked();
        assertThatThrownBy(()->locked.requireDetailedAccess(DiagnosticSplit.Name.HOLDOUT)).hasMessageContaining("locked");
        assertThatThrownBy(()->locked.requireDetailedAccess(DiagnosticSplit.Name.VALIDATION)).hasMessageContaining("outside");
        assertThatCode(()->locked.requireDetailedAccess(DiagnosticSplit.Name.TRAIN)).doesNotThrowAnyException();
        assertThatCode(()->HoldoutGuard.fromExplicitFlag(true).requireDetailedAccess(DiagnosticSplit.Name.HOLDOUT)).doesNotThrowAnyException();
    }
}
