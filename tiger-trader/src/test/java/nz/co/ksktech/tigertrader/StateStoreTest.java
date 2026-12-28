package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A spread keeps the rules version it was opened under, so a rules change can't relabel open spreads. */
class StateStoreTest {

    @TempDir
    Path dir;

    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);

    private static Position pos(Position.Status status, Double shortClose) {
        return new Position("SPY", LocalDate.of(2027, 1, 29), new BigDecimal("715"), new BigDecimal("712"), 1, status,
                7.65, status == Position.Status.LONG_ONLY ? null : 8.30, shortClose, 6.05, DAY);
    }

    private String lastRulesColumn() throws Exception {
        List<String> rows = Files.readAllLines(dir.resolve("trades.csv"));
        String[] f = rows.getLast().split(",", -1);
        return f[14];
    }

    @Test
    void aSpreadClosedAfterARulesChangeKeepsTheVersionItWasOpenedUnder() throws Exception {
        StateStore before = new StateStore(dir, "SPY").rulesVersion("vOLD");
        before.save(pos(Position.Status.LONG_ONLY, null));   // long leg first: the spread is born here
        before.save(pos(Position.Status.OPEN, null));

        StateStore after = new StateStore(dir, "SPY").rulesVersion("vNEW");   // restart with new settings
        after.save(pos(Position.Status.SHORT_CLOSED, 4.10));
        after.close(pos(Position.Status.SHORT_CLOSED, 4.10), DAY.plusDays(10), 3.50, 3.0, "take profit");
        assertThat(lastRulesColumn()).isEqualTo("vOLD");

        after.save(pos(Position.Status.LONG_ONLY, null));   // the next spread is opened under the new rules
        after.save(pos(Position.Status.OPEN, null));
        after.save(pos(Position.Status.SHORT_CLOSED, 9.90));
        after.close(pos(Position.Status.SHORT_CLOSED, 9.90), DAY.plusDays(20), 7.0, 3.0, "stop");
        assertThat(lastRulesColumn()).isEqualTo("vNEW");
    }

    @Test
    void spreadsOpenedBeforeVersionsWereRecordedDoNotCountForAnyVersion() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("state-SPY.properties"), """
                expiry=2027-01-29
                fees=6.05
                long_open=7.65
                long_strike=710.0
                opened_on=2026-12-22
                qty=1
                short_open=9.0
                short_strike=715.0
                status=OPEN
                underlying=SPY
                """);
        StateStore s = new StateStore(dir, "SPY").rulesVersion("vNEW");
        Position p = s.position().orElseThrow();
        Position shortClosed = new Position(p.underlying(), p.expiry(), p.shortStrike(), p.longStrike(), p.qty(),
                Position.Status.SHORT_CLOSED, p.longOpen(), p.shortOpen(), 4.50, p.fees(), p.openedOn());
        s.save(shortClosed);
        s.close(shortClosed, DAY.plusDays(5), 4.0, 3.0, "take profit");
        assertThat(lastRulesColumn()).isEqualTo(StateStore.OPENED_BEFORE_RECORDING);
        assertThat(Files.readString(dir.resolve("state-SPY.properties"))).doesNotContain("opened_rules");
    }

    /** Same contracts, same day, same prices, and no order numbers: still two spreads. */
    @Test
    void twoEqualSpreadsKeepTheirOwnIds() {
        StateStore s = new StateStore(dir, "SPY").rulesVersion("v");
        for (int i = 0; i < 2; i++) {
            s.save(pos(Position.Status.SHORT_CLOSED, 4.10));
            String id = s.settlementId().orElseThrow();
            s.save(pos(Position.Status.SHORT_CLOSED, 4.10));
            assertThat(s.settlementId()).contains(id);
            s.close(pos(Position.Status.SHORT_CLOSED, 4.10), DAY, 3.0, 3.0, "take profit");
        }
        assertThat(s.trades()).hasSize(3);
        assertThat(s.trades().get(1)).isNotEqualTo(s.trades().get(2));
    }

    // ---- rows and files from before settlement ids (review of ad1d878) -------------------------------------------

    private static final String OLD_HEADER = StateStore.TRADES_HEADER.replace(",settlement_id", "");

    /** Ended like {@code pos}: closed on DAY + 3 at 3.00, bought back at 4.10. */
    private static String oldRow(int qty, String rules) {
        return String.join(",", DAY.plusDays(3).toString(), "SPY", "2027-01-29", "715", "712", Integer.toString(qty),
                "7.65", "8.30", "4.10", "3.00", "0.65", "12.08", "-57.08", "take profit", rules);
    }

    private StateStore ended(int qty, boolean withId) throws Exception {
        StateStore s = new StateStore(dir, "SPY").rulesVersion("vNOW");
        Position p = pos(Position.Status.SETTLING, 4.10);
        s.save(new Position(p.underlying(), p.expiry(), p.shortStrike(), p.longStrike(), qty, p.status(), p.longOpen(), p.shortOpen(),
                p.shortClose(), p.fees(), p.openedOn()));
        s.ending(s.position().orElseThrow(), new StateStore.Closing(DAY.plusDays(3), 3.00, "take profit"), null);
        if (!withId) {
            java.nio.file.Path f = dir.resolve("state-SPY.properties");
            Files.write(f, Files.readAllLines(f).stream().filter(l -> !l.startsWith("settlement_id")).toList());
        }
        return s;
    }

    private void journal(String... rows) throws Exception {
        Files.writeString(dir.resolve("trades.csv"), OLD_HEADER + "\n" + String.join("\n", rows) + "\n");
    }

    @Test
    void aSpreadWithAnIdIsNeverTakenForAnOldRow() throws Exception {
        journal(oldRow(1, "vNOW"));   // same day, contracts, quantity, rules and prices
        StateStore s = ended(1, true);
        assertThat(s.alreadyBooked()).isEmpty();
        assertThat(s.provisionalPnl(DAY, DAY.plusDays(7))).isNegative();
        Position p = s.position().orElseThrow();
        s.close(p, DAY.plusDays(3), 3.00, 0, "take profit");
        assertThat(s.trades()).hasSize(3);
    }

    @Test
    void anOldInterruptedSpreadIsRecognisedOnlyByAnEqualRow() throws Exception {
        journal(oldRow(1, "vNOW"));
        assertThat(ended(1, false).alreadyBooked()).hasValue(-57.08);
        journal(oldRow(2, "vNOW"));
        assertThat(ended(1, false).alreadyBooked()).as("another quantity").isEmpty();
        journal(oldRow(1, "vOLDER"));
        assertThat(ended(1, false).alreadyBooked()).as("other rules").isEmpty();
        journal(oldRow(1, "vNOW") + ",SPY_someone_else");
        assertThat(ended(1, false).alreadyBooked()).as("a row with an id of its own").isEmpty();
    }

    @Test
    void anOldFileGetsTheNewHeaderAndKeepsItsRows() throws Exception {
        String old = oldRow(1, "vOLDER");
        journal(old);
        StateStore s = ended(1, true);
        s.close(s.position().orElseThrow(), DAY.plusDays(3), 3.00, 0, "take profit");
        List<String> now = s.trades();
        assertThat(now).hasSize(3);
        assertThat(now.get(0)).isEqualTo(StateStore.TRADES_HEADER);
        assertThat(now.get(1)).isEqualTo(old);   // to the letter
        assertThat(now.get(2).split(",", -1)).hasSize(StateStore.TRADES_HEADER.split(",").length);
        var r = Scorecard.compute(Scorecard.Gates.monthly(), now, DAY.plusDays(4), 2000, 0.03, null);
        assertThat(r.trades()).isEqualTo(2);
        assertThat(Scorecard.compute(Scorecard.Gates.monthly(), now, DAY.plusDays(4), 2000, 0.03, "vOLDER").trades()).isEqualTo(1);
    }

    @Test
    void theScorecardIgnoresSpreadsOpenedUnderOtherRules() throws Exception {
        StateStore s = new StateStore(dir, "SPY").rulesVersion("vOLD");
        s.save(pos(Position.Status.OPEN, null));
        s.save(pos(Position.Status.SHORT_CLOSED, 4.10));
        s.close(pos(Position.Status.SHORT_CLOSED, 4.10), DAY.plusDays(3), 3.0, 3.0, "take profit");
        var other = Scorecard.compute(Scorecard.Gates.monthly(), new StateStore(dir, "SPY").trades(), DAY.plusDays(4),
                2000, 0.03, "vNEW");
        var same = Scorecard.compute(Scorecard.Gates.monthly(), new StateStore(dir, "SPY").trades(), DAY.plusDays(4),
                2000, 0.03, "vOLD");
        assertThat(other.trades()).isZero();
        assertThat(same.trades()).isEqualTo(1);
    }
}
