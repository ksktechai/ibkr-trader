package nz.co.ksktech.trader.reconcile;

import nz.co.ksktech.trader.journal.JournalEvent;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * What the paper account actually did on one day, read from the trade journal.
 *
 * @param trades       orders sent, in order
 * @param skipped      signals the risk checks refused, with the reason
 * @param realised     IBKR's realised P&L for the day (after commissions), from the 16:10 summary; null if none
 */
public record PaperDay(LocalDate date, List<Trade> trades, List<String> skipped, BigDecimal realised) {

    /** One bracket sent by the bot. Fields after {@code target} are null until they happen. */
    public record Trade(String symbol, Instant sentAt, long quantity, BigDecimal limit, BigDecimal stop,
                        BigDecimal target, Instant filledAt, BigDecimal fillPrice, Instant exitAt,
                        BigDecimal exitPrice, String outcome, BigDecimal estimatedPnl) {

        boolean filled() {
            return fillPrice != null;
        }
    }

    public static PaperDay from(List<JournalEvent> journal, LocalDate day, ZoneId zone) {
        List<Trade> trades = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        BigDecimal realised = null;
        // A result that can't be trusted is left blank, not added up.
        java.util.Set<String> unclear = journal.stream().filter(nz.co.ksktech.trader.journal.FillRecovery::uncertain)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day)).map(JournalEvent::symbol)
                .collect(java.util.stream.Collectors.toSet());
        // By time: a fill found after a restart is written later than it happened.
        for (JournalEvent e : journal.stream().sorted(java.util.Comparator.comparing(JournalEvent::time)).toList()) {
            if (!e.time().atZone(zone).toLocalDate().equals(day)) continue;
            switch (e.type()) {
                case ENTRY_SUBMITTED -> trades.add(new Trade(e.symbol(), e.time(), e.quantity() == null ? 0 : e.quantity(),
                        e.price(), e.stop(), e.target(), null, null, null, null, "not filled yet", null));
                case ENTRY_REJECTED -> skipped.add(e.symbol() + ": " + e.detail());
                case ENTRY_FILLED -> update(trades, e.symbol(), t -> new Trade(t.symbol(), t.sentAt(), t.quantity(),
                        t.limit(), t.stop(), t.target(), e.time(), e.price(), null, null, "open", null));
                case ENTRY_EXPIRED -> update(trades, e.symbol(), t -> t.filled() ? t : new Trade(t.symbol(), t.sentAt(),
                        t.quantity(), t.limit(), t.stop(), t.target(), null, null, null, null, "not filled", null));
                // A refused target or stop isn't the end of the buy order.
                case ORDER_REJECTED -> update(trades, e.symbol(), t -> t.filled() || e.detail() != null && !e.detail().startsWith("ENTRY") ? t : new Trade(t.symbol(),
                        t.sentAt(), t.quantity(), t.limit(), t.stop(), t.target(), null, null, null, null,
                        "rejected by IBKR", null));
                case EXITED -> update(trades, e.symbol(), t -> new Trade(t.symbol(), t.sentAt(), t.quantity(),
                        t.limit(), t.stop(), t.target(), t.filledAt(), t.fillPrice(), e.time(), e.price(),
                        exitKind(e.detail()), unclear.contains(e.symbol()) ? null : sum(t.estimatedPnl(), e.pnl())));
                case FLATTENED -> {
                    for (int k = 0; k < trades.size(); k++) {
                        Trade t = trades.get(k);
                        if (t.filled() && t.exitAt() == null) {
                            trades.set(k, new Trade(t.symbol(), t.sentAt(), t.quantity(), t.limit(), t.stop(),
                                    t.target(), t.filledAt(), t.fillPrice(), e.time(), null, "close", null));
                        }
                    }
                }
                case DAY_SUMMARY -> realised = e.pnl();
                default -> { }
            }
        }
        return new PaperDay(day, List.copyOf(trades), List.copyOf(skipped), realised);
    }

    /** Updates the latest trade for {@code symbol}. */
    private static void update(List<Trade> trades, String symbol, java.util.function.UnaryOperator<Trade> f) {
        for (int k = trades.size() - 1; k >= 0; k--) {
            if (trades.get(k).symbol().equals(symbol)) {
                trades.set(k, f.apply(trades.get(k)));
                return;
            }
        }
    }

    private static String exitKind(String detail) {
        String d = detail == null ? "" : detail.toLowerCase();
        if (d.contains("target") || d.contains("profit")) return "target";
        if (d.contains("stop")) return "stop";
        return "close";
    }

    private static BigDecimal sum(BigDecimal a, BigDecimal b) {
        if (a == null) return b;
        return b == null ? a : a.add(b);
    }
}
