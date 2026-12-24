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
