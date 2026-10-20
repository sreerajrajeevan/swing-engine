package com.sree.swingengine.market.corporate;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class CorporateActionCatalogTest {
    @Test void defaultImportIsIdempotentAndExactDated() {
        var first=CorporateActionCatalog.loadDefault();var second=CorporateActionCatalog.loadDefault();
        assertThat(first.actions()).isEqualTo(second.actions()).hasSize(5);
        assertThat(first.verifiedAction("HAL",LocalDate.of(2023,9,28))).isPresent();
        assertThat(first.verifiedAction("HAL",LocalDate.of(2023,9,27))).isEmpty();
        assertThat(first.verifiedAction("COCHINSHIP",LocalDate.of(2024,1,10))).isPresent();
        assertThat(first.verifiedAction("CGCL",LocalDate.of(2024,3,5))).isPresent();
        assertThat(first.verifiedAction("ASTERDM",LocalDate.of(2024,4,23))).isPresent();
        assertThat(first.verifiedAction("VEDL",LocalDate.of(2026,4,30))).isPresent();
        assertThat(first.verifiedAction("VEDL",LocalDate.of(2026,4,29))).isEmpty();
    }

    @Test void duplicateSymbolDateIsRejected() {
        var date=LocalDate.of(2026,4,30);
        var action=new CorporateAction("X",date,CorporateAction.Type.SPLIT,"split","official",date);
        assertThatThrownBy(() -> new CorporateActionCatalog(List.of(action,action)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
