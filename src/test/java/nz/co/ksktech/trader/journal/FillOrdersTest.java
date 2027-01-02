package nz.co.ksktech.trader.journal;

import nz.co.ksktech.trader.broker.Fill;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which trades in one answer of the broker belong to one order (review of f3925a3, finding 2). */
class FillOrdersTest {

    private static final LocalDate MONDAY = DAY.minusDays(2);

    private static Fill trade(String id, LocalDate day, boolean buy, long shares, String price, long permId) {
        return new Fill(id, buy ? "41" : "43", "DFLI", buy, shares, new BigDecimal(price), at(day, 10, 0), false, permId);
    }

    private static JournalEvent ordered(LocalDate day) {
        return new JournalEvent(at(day, 9, 59), JournalEvent.Type.ENTRY_SUBMITTED, "DFLI", 15L, null, null, null, null, "corr");
    }

    private static List<String> orders(List<JournalEvent> journal, Fill... fills) {
        return FillRecovery.finishedOrders(journal, List.of(fills), ET).stream()
                .map(f -> f.update().filledQuantity() + " at " + f.update().averagePrice().toPlainString()).toList();
    }

    /** IBKR's numbers began again between two trades of one stock, and one answer has both. */
    @Test
    void twoPurchasesWithOneNumberAreTwoOrders() {
        for (long perm : new long[]{0, 7000}) {
            assertThat(orders(List.of(ordered(MONDAY), ordered(DAY)), trade("a.01", MONDAY, true, 15, "10", perm),
                    trade("b.01", DAY, true, 15, "1", perm == 0 ? 0 : perm + 1))).containsExactly("15 at 10", "15 at 1");
        }
    }

    /** A real one: the stop is good till cancelled and sells in parts on two days. */
    @Test
    void oneStopThatSellsOnTwoDaysIsOneOrder() {
        for (long perm : new long[]{0, 7000}) {
            assertThat(orders(List.of(ordered(MONDAY)), trade("a.01", MONDAY, false, 5, "10", perm),
                    trade("b.01", DAY, false, 10, "13", perm))).containsExactly("15 at 12");
        }
    }

    /** The same, with a new buy order in between: IBKR's lasting number keeps it together. */
    @Test
    void theLastingNumberIsStrongerThanTheJournal() {
        assertThat(orders(List.of(ordered(MONDAY), ordered(DAY)), trade("a.01", MONDAY, false, 5, "10", 7000),
                trade("b.01", DAY, false, 10, "13", 7000))).containsExactly("15 at 12");
    }

    /** More sold than was sent: that isn't the end of this sale, something is wrong. */
    @Test
    void tooMuchSoldDoesNotEndASale() {
        List<JournalEvent> journal = List.of(new JournalEvent(at(DAY, 15, 51), JournalEvent.Type.FLATTENED, "DFLI", 15L, null, null, null, null,
                "close order 44 sent before the bell"), new JournalEvent(at(DAY, 15, 52), JournalEvent.Type.EXITED, "DFLI", 20L,
                new BigDecimal("5"), null, null, null, "closing order 44"));
        assertThat(FillRecovery.closesWithoutEnd(journal)).hasSize(1);
    }

    /** Nothing tells these apart: no lasting number and no order in the journal. A buy order never lasts two days. */
    @Test
    void whatCannotBeToldApartIsAnError() {
        assertThatThrownBy(() -> orders(List.of(), trade("a.01", MONDAY, true, 15, "10", 0), trade("b.01", DAY, true, 15, "1", 0)))
                .hasMessageContaining("contradict");
        assertThatThrownBy(() -> orders(List.of(ordered(MONDAY)), trade("a.01", DAY, false, 5, "10", 7000), trade("b.01", DAY, false, 5, "10", 7001)))
                .hasMessageContaining("contradict");
        assertThatThrownBy(() -> orders(List.of(ordered(MONDAY)), trade("a.01", DAY, false, 5, "10", 0), trade("b.01", DAY, false, 5, "10", 7001)))
                .hasMessageContaining("contradict");
    }

    private static Fill real(String id, String order, String symbol, boolean buy, long shares, String price, String time, boolean lasting) {
        return new Fill(id, order, symbol, buy, shares, new BigDecimal(price), nz.co.ksktech.trader.broker.ExecutionTime.parse(time + " US/Eastern"),
                false, lasting ? 7000 + symbol.hashCode() % 100 * 100L + Long.parseLong(order) : 0);
    }

    private static JournalEvent line(String time, JournalEvent.Type type, String symbol, long shares, String detail) {
        return new JournalEvent(java.time.Instant.parse(time), type, symbol, shares, new BigDecimal("5"), null, null, null, detail);
    }

    /** What the paper gateway really sent in December 2026, all in one answer: all of it is known, and nothing contradicts. */
    @Test
    void theRealTradesOfDecemberFitTheJournal() {
        List<JournalEvent> journal = List.of(
                line("2026-12-24T14:31:15Z", JournalEvent.Type.ENTRY_SUBMITTED, "RGP", 461, "corr a"),
                line("2026-12-24T14:31:36.2Z", JournalEvent.Type.ENTRY_FILLED, "RGP", 461, "order 1"),
                line("2026-12-24T14:50:50.3Z", JournalEvent.Type.EXITED, "RGP", 461, "stop-loss order 3"),
                line("2026-12-28T14:35:15.4Z", JournalEvent.Type.ENTRY_SUBMITTED, "EHGO", 193, "corr b"),
                line("2026-12-28T14:40:15.1Z", JournalEvent.Type.ENTRY_FILLED, "EHGO", 75, "order 1, partial, rest cancelled"),
                line("2026-12-28T14:40:15.4Z", JournalEvent.Type.EXITED, "EHGO", 75, "take-profit order 2, partial, rest cancelled"),
                line("2026-12-31T14:31:15.3Z", JournalEvent.Type.ENTRY_SUBMITTED, "DFLI", 187, "corr c"),
                line("2026-12-31T14:31:29.2Z", JournalEvent.Type.ENTRY_FILLED, "DFLI", 187, "order 10"),
                line("2026-12-31T20:51:00.3Z", JournalEvent.Type.FLATTENED, "DFLI", 187, "close order sent before the bell"),
                line("2026-12-31T20:51:01Z", JournalEvent.Type.EXITED, "DFLI", 187, "closing order 13"));
        for (boolean lasting : new boolean[]{false, true}) {
            List<Fill> fills = List.of(
                    real("00025b49.6b34ac8f.01.01", "1", "RGP", true, 300, "2.83", "20261224 09:31:35", lasting),
                    real("00025b49.6b34ac99.01.01", "1", "RGP", true, 100, "2.83", "20261224 09:31:35", lasting),
                    real("00025b49.6b34aca5.01.01", "1", "RGP", true, 61, "2.83", "20261224 09:31:36", lasting),
                    real("00025b49.6b34d0d3.01.01", "3", "RGP", false, 461, "2.71", "20261224 09:50:50", lasting),
                    real("0000dc8f.6c3c1e81.01.01", "1", "EHGO", true, 75, "4.85", "20261228 09:35:18", lasting),
                    real("00025b44.6b3210d2.01.01", "2", "EHGO", false, 75, "5.45", "20261228 09:35:47", lasting),
                    real("0000dc8f.6c44c0e9.01.01", "10", "DFLI", true, 100, "5.27", "20261231 09:31:29", lasting),
                    real("00025b44.6b35f671.01.01", "10", "DFLI", true, 87, "5.27", "20261231 09:31:29", lasting),
                    real("00025b44.6b36bf43.01.01", "13", "DFLI", false, 87, "5.11", "20261231 15:51:00", lasting),
                    real("00025b44.6b36bf44.01.01", "13", "DFLI", false, 100, "5.11", "20261231 15:51:00", lasting));
            List<FillRecovery.Found> found = FillRecovery.finishedOrders(journal, fills, ET);
            assertThat(found).hasSize(6);
            assertThat(found).allSatisfy(f -> assertThat(FillRecovery.booked(journal, f.update(), f.time(), ET)).isEqualTo(f.update().filledQuantity()));
        }
    }
}
