package com.sree.swingengine.backtest.redesign;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

class BreakoutV3ProtocolTest {
    @TempDir Path temp;

    @Test void exposesOnlyDevelopmentAndForwardTwoWithFrozenBoundaries(){
        var d=BreakoutV3Protocol.window(BreakoutV3Protocol.Fold.DEVELOPMENT);
        var f2=BreakoutV3Protocol.window(BreakoutV3Protocol.Fold.FORWARD_2);
        assertThat(d.start()).isEqualTo("2025-07-01");assertThat(d.end()).isEqualTo("2025-11-11");
        assertThat(f2.start()).isEqualTo("2026-01-19");assertThat(f2.end()).isEqualTo("2026-03-23");
        assertThat(d.sessions()).doesNotContainAnyElementsOf(f2.sessions());
    }

    @Test void forwardTwoRequiresFrozenSpecDevelopmentEvidenceAndOneShotClaim()throws Exception{
        var report=temp.resolve("report.txt");var claim=temp.resolve("claim");
        assertThatThrownBy(()->BreakoutV3Protocol.authorizeForward2("changed",report,claim)).hasMessageContaining("mismatch");
        assertThatThrownBy(()->BreakoutV3Protocol.authorizeForward2(FrozenBreakoutV3.SPEC,report,claim)).hasMessageContaining("DEVELOPMENT");
        Files.writeString(report,"frozen development report");
        assertThat(BreakoutV3Protocol.authorizeForward2(FrozenBreakoutV3.SPEC,report,claim).end()).isEqualTo("2026-03-23");
        assertThatThrownBy(()->BreakoutV3Protocol.authorizeForward2(FrozenBreakoutV3.SPEC,report,claim))
                .isInstanceOf(FileAlreadyExistsException.class);
    }
}
