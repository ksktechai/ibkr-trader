package nz.co.ksktech.tigertrader;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure bookkeeping: the open (unrealised) P&L of each symbol's spread at the last check, in USD after its entry fees.
 * The weekly loss limit counts these together with the week's closed trades, so two open spreads that are both
 * losing can't let a third one in (review finding, 2026-12-23). Closed trades are only in trades.csv and open
 * spreads only here, so nothing is counted twice.
 */
public final class OpenMarks {

    private final Map<String, Double> marks = new ConcurrentHashMap<>();

    public void mark(String symbol, double openPnlUsd) {
        marks.put(symbol, openPnlUsd);
    }

    public void clear(String symbol) {
        marks.remove(symbol);
    }

    /** Sum of the open P&L of every marked spread except {@code exceptSymbol} (null = all). */
    public double total(String exceptSymbol) {
        return marks.entrySet().stream().filter(e -> !e.getKey().equals(exceptSymbol))
                .mapToDouble(Map.Entry::getValue).sum();
    }

    public boolean has(String symbol) {
        return marks.containsKey(symbol);
    }
}
