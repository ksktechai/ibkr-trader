package nz.co.ksktech.trader.backtest;

import nz.co.ksktech.trader.core.Candle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

class ForwardRecordTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final double[] R1 = {100, 101, 99.5, 100.5}, R2 = {100.5, 100.8, 99, 99.5}, R3 = {99.5, 100.6, 99.2, 100};

    /** Bars from 9:30, 5 minutes apart, then a quiet day at the last close. */
    private static Session day(LocalDate d, double[]... ohlc) {
        List<Candle> bars = new ArrayList<>();
        LocalTime t = LocalTime.of(9, 30);
        for (double[] b : ohlc) {
            bars.add(new Candle(d.atTime(t).atZone(NY).toInstant(), BigDecimal.valueOf(b[0]), BigDecimal.valueOf(b[1]),
                    BigDecimal.valueOf(b[2]), BigDecimal.valueOf(b[3]), 1000));
            t = t.plusMinutes(5);
        }
        double c = ohlc[ohlc.length - 1][3];
        while (t.isBefore(LocalTime.of(16, 0))) {
            bars.add(new Candle(d.atTime(t).atZone(NY).toInstant(), BigDecimal.valueOf(c), BigDecimal.valueOf(c),
                    BigDecimal.valueOf(c), BigDecimal.valueOf(c), 1000));
            t = t.plusMinutes(5);
        }
        return new Session(d, bars);
    }

    /** Long break at 101.2 (stop 99, R 2.2) that runs to 103 and stays outside the range: closed out at 103. */
    private static Session winner(LocalDate d) {
        return day(d, R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 103.1, 101.1, 103});
    }

    /** Long break that closes back inside the range on the next bar: a small loss. */
    private static Session loser(LocalDate d) {
        return day(d, R1, R2, R3, new double[]{100.9, 101.3, 100.9, 101.2}, new double[]{101.2, 101.3, 100.4, 100.5});
    }

    @Test
    void usesTheUnchangedStudyRulesAndAStressedCost(@TempDir Path dir) {
        var rec = new ForwardRecord(dir.resolve("f.csv"), NY);
        var row = rec.record(winner(LocalDate.of(2026, 12, 23))).orElseThrow();
        assertThat(ForwardRecord.VARIANT.chartExit()).isTrue();
        assertThat(row.direction()).isEqualTo(1);
        assertThat(row.reason()).isEqualTo("close-out");
        assertThat(row.r()).isCloseTo((103 - 101.2 - 0.02) / 2.2, offset(0.002));
        assertThat(row.rStressed()).isCloseTo((103 - 101.2 - 0.06) / 2.2, offset(0.002));
    }

    @Test
    void oneRowPerDayAndDaysWithoutATradeCountAsDays(@TempDir Path dir) throws Exception {
        var rec = new ForwardRecord(dir.resolve("f.csv"), NY);
        LocalDate d = LocalDate.of(2026, 12, 23);
        assertThat(rec.record(winner(d))).isPresent();
        assertThat(rec.record(winner(d))).isEmpty();                                  // same day again: skipped
        assertThat(rec.record(day(d.plusDays(1), R1, R2, R3))).isPresent();           // no break: "no signal"
        assertThat(rec.record(new Session(d.plusDays(2), List.of()))).isEmpty();      // no bars: nothing written
        assertThat(Files.readAllLines(dir.resolve("f.csv"))).hasSize(3);
        var s = rec.stats();
        assertThat(s.days()).isEqualTo(2);
        assertThat(s.trades()).isEqualTo(1);
        assertThat(s.verdict()).isEqualTo("COLLECTING");
        assertThat(s.line()).contains("1 trade(s)").contains("judged at 125");
    }

    @Test
    void verdictOnlyAtTheJudgingPointAndOnTheStressedResults(@TempDir Path dir) {
        var good = new ForwardRecord(dir.resolve("good.csv"), NY);
        var bad = new ForwardRecord(dir.resolve("bad.csv"), NY);
        LocalDate d = LocalDate.of(2027, 1, 4);
        int n = 0;
        while (n < ForwardRecord.JUDGE_AFTER) {
            if (d.getDayOfWeek().getValue() <= 5) {
                good.record(n % 3 == 0 ? loser(d) : winner(d));
                bad.record(n % 3 == 0 ? winner(d) : loser(d));
                n++;
                if (n == ForwardRecord.JUDGE_AFTER - 1) assertThat(good.stats().verdict()).isEqualTo("COLLECTING");
            }
            d = d.plusDays(1);
        }
        assertThat(good.stats().verdict()).isEqualTo("PASS");
        assertThat(bad.stats().verdict()).isEqualTo("FAIL");
        assertThat(bad.stats().line()).contains("drop the idea");
    }

    @Test
    void daysTheStudyAlreadySawAreNeverRecorded(@TempDir Path dir) {
        var rec = new ForwardRecord(dir.resolve("f.csv"), NY);
        assertThat(rec.record(winner(LocalDate.of(2026, 12, 21)))).isEmpty();
        assertThat(rec.record(winner(ForwardRecord.FIRST_DAY))).isPresent();
    }

    /** 25 December 2026: asked for a holiday, IBKR answered with the day before, and it was counted twice. */
    @Test
    void barsOfAnotherDayAreNeverRecorded(@TempDir Path dir) {
        var rec = new ForwardRecord(dir.resolve("f.csv"), NY);
        LocalDate eve = LocalDate.of(2026, 12, 24), holiday = eve.plusDays(1);
        assertThat(rec.record(new Session(holiday, winner(eve).bars()))).isEmpty();
        List<Candle> mixed = new ArrayList<>(winner(eve).bars().subList(70, 78));
        mixed.addAll(winner(holiday).bars());
        assertThat(rec.record(new Session(holiday, mixed))).as("one bar of another day is enough").isEmpty();
        assertThat(rec.rows()).isEmpty();
        assertThat(rec.record(winner(eve))).isPresent();
    }

    @Test
    void rowsOfAnOlderVersionDoNotCount(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("f.csv");
        Files.writeString(f, ForwardRecord.HEADER + "\n2026-12-01,old-v0,long,1,1,1,stop,-1.000,-1.000\n");
        var rec = new ForwardRecord(f, NY);
        assertThat(rec.stats().days()).isZero();
        rec.record(winner(LocalDate.of(2026, 12, 23)));
        assertThat(rec.stats().trades()).isEqualTo(1);
    }
}
