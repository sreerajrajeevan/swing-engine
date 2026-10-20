package com.sree.swingengine.ops;

import com.sree.swingengine.paper.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;

@Service
public class PaperConsoleService {
    private static final List<PaperSignalStatus> ACTIVE = List.of(PaperSignalStatus.WAITING_FOR_ENTRY,
            PaperSignalStatus.FILLED);
    private static final List<PaperSignalStatus> COMPLETED = List.of(PaperSignalStatus.STOPPED,
            PaperSignalStatus.TARGET_HIT, PaperSignalStatus.TIMEOUT);
    private final PaperSignalRepository signals;
    private final PaperTradeRepository trades;

    public PaperConsoleService(PaperSignalRepository signals, PaperTradeRepository trades) {
        this.signals = signals; this.trades = trades;
    }

    @Transactional(readOnly = true)
    public String active() { return format("ACTIVE PAPER SIGNALS / TRADES", signals.findByStatusIn(ACTIVE)); }

    @Transactional(readOnly = true)
    public String completed() { return format("COMPLETED PAPER TRADES", signals.findByStatusIn(COMPLETED)); }

    private String format(String title, List<PaperSignal> rows) {
        var out = new StringBuilder(title).append('\n');
        rows.stream().sorted(Comparator.comparing(PaperSignal::getEvaluationDate)
                        .thenComparing(PaperSignal::getSymbol))
                .forEach(signal -> {
                    var trade = trades.findBySignal(signal).orElse(null);
                    out.append(signal.getEvaluationDate()).append(' ').append(signal.getSymbol()).append(' ')
                            .append(signal.getSetupType()).append(" status=").append(signal.getStatus())
                            .append(" plannedEntry=").append(signal.getPlannedEntry())
                            .append(" stop=").append(signal.getStopLoss())
                            .append(" target=").append(signal.getTarget1());
                    if (trade != null) out.append(" actualEntry=").append(trade.getActualEntryDate())
                            .append(" exit=").append(trade.getActualExitDate())
                            .append(" realizedR=").append(trade.getRealizedR());
                    out.append('\n');
                });
        out.append("Count: ").append(rows.size());
        return out.toString().strip();
    }
}
