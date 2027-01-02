package nz.co.ksktech.trader.past;

import nz.co.ksktech.trader.core.Candle;
import nz.co.ksktech.trader.core.Instrument;
import nz.co.ksktech.trader.history.BarHistory;
import nz.co.ksktech.trader.history.ScanLog;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.Map;

import static nz.co.ksktech.trader.TestSupport.at;
import static org.assertj.core.api.Assertions.assertThat;

/** Each column changes one thing only, and what isn't known is never "no signal". */
class SignalCountTest {
    static final LocalDate DAY = LocalDate.parse("2026-12-15");
    static final Instrument GAPR = new Instrument("GAPR", "SMART", "NASDAQ", "USD");
    static final LocalTime FIRST = LocalTime.of(9, 31, 15);
    SignalCount count;

    @BeforeEach void setUp() throws Exception { count = new SignalCount(); }

    /** Yesterday 5.00; before the open one bar with that volume and high; then a flat day at {@code flat}, with the closes given by minute. */
    static List<Candle> day(long before, double high, double flat, Map<String, Double> closes) {
        List<Candle> out = new ArrayList<>();
        out.add(bar(LocalTime.of(8, 0), high, high, high, before));
        double last = flat;
        for (LocalTime t = LocalTime.of(9, 30); t.isBefore(LocalTime.of(11, 35)); t = t.plusMinutes(1)) {
            double c = closes.getOrDefault(t.toString(), last);
            out.add(bar(t, Math.max(last, c), Math.min(last, c), c, 1000));
            last = c;
        }
        return out;
    }

    static Candle bar(LocalTime t, double high, double low, double close, long volume) {
        return new Candle(at(DAY, t.getHour(), t.getMinute()), d(close), d(high), d(low), d(close), volume);
    }

    static BigDecimal d(double x) { return new BigDecimal(String.valueOf(x)); }

    SignalCount.Found look(String idea, List<Candle> bars) { return count.look(idea, GAPR, d(5.0), bars, DAY, FIRST); }

    void signals(List<Candle> bars, String... which) {
        assertThat(count.names().stream().filter(n -> look(n, bars).stage() == SignalCount.Stage.SIGNAL)).containsExactly(which);
    }

    @Test void theBaselineSignalIsInAllThreeSettings() {
        List<Candle> b = day(600_000, 6.5, 6.4, Map.of("09:40", 6.6));
        signals(b, "Baseline", "Gap 15%", "Volume 250,000", "Until 11:30", "Opening range");
        assertThat(look("Baseline", b).at()).isEqualTo(LocalTime.of(9, 41));                // the first check after that minute has ended
    }

    @Test void onlyTheGap() { signals(day(600_000, 5.8, 5.7, Map.of("09:40", 5.9)), "Gap 15%"); }

    @Test void onlyTheVolume() { signals(day(300_000, 6.5, 6.4, Map.of("09:40", 6.6)), "Volume 250,000"); }

    @Test void onlyLater() {
        signals(day(600_000, 6.5, 6.4, Map.of("10:45", 6.6)), "Until 11:30");
        assertThat(look("Baseline", day(600_000, 6.5, 6.4, Map.of("10:45", 6.6))).stage()).isEqualTo(SignalCount.Stage.BELOW);
    }

    @Test void openingRangeBelowThePremarketHigh() {
        List<Candle> b = day(600_000, 7.0, 6.4, Map.of("09:40", 6.6));
        signals(b, "Opening range");
        assertThat(look("Opening range", b).at()).isEqualTo(LocalTime.of(9, 41));
        signals(day(600_000, 7.0, 6.4, Map.of("09:33", 6.6)));                              // inside the first five minutes: that is the range itself
    }

    @Test void pullback() {
        List<Candle> b = new ArrayList<>(day(600_000, 6.5, 6.4, Map.of("09:40", 6.6)));
        for (int i = 0; i < b.size(); i++) if (b.get(i).start().equals(at(DAY, 9, 50))) b.set(i, bar(LocalTime.of(9, 50), 6.6, 6.45, 6.6, 1000));
        assertThat(look("Pullback", b)).isEqualTo(new SignalCount.Found(SignalCount.Stage.SIGNAL, LocalTime.of(9, 51)));
        assertThat(look("Pullback", day(600_000, 6.5, 6.4, Map.of("09:40", 6.6, "09:50", 6.4))).stage()).isNotEqualTo(SignalCount.Stage.SIGNAL);   // fell back and stayed below
    }

    @Test void notBeforeTheScannerShowedIt() {
        assertThat(count.look("Baseline", GAPR, d(5.0), day(600_000, 6.5, 6.4, Map.of("09:40", 6.6)), DAY, LocalTime.of(9, 51, 15)).stage()).isEqualTo(SignalCount.Stage.LATE);
    }

    @Test void theReportKeepsUnknownApartAndShowsNoMoney(@TempDir Path dir) throws Exception {
        ZoneId ny = ZoneId.of("America/New_York");
        new ScanLog(dir.resolve("scans"), ny).append(at(DAY, 9, 31).plusSeconds(15), "trading", List.of(new ScanLog.Row(0, "GAPR", "NASDAQ", "USD", "COMMON", "watched"),
                new ScanLog.Row(1, "NOPE", "NASDAQ", "USD", "", "not watched: already watching 5")));
        BarHistory h = new BarHistory(dir.resolve("history"), ny);
        h.save(DAY, "GAPR", day(600_000, 6.5, 6.4, Map.of("09:40", 6.6)));
        h.save(DAY, "NOPE", day(600_000, 6.5, 6.4, Map.of("09:40", 6.6)));
        Files.writeString(dir.resolve("closes.csv"), "symbol,date,close\nGAPR,2026-12-14,5.00\nGAPR,2026-12-15,9.00\nNOPE,2026-12-15,5.00\n");     // NOPE: only the day itself, which isn't yesterday
        String r = count.report(dir);
        assertThat(r).contains("Baseline        1  GAPR 09:41 | {UNKNOWN=1, SIGNAL=1}", "signal in any column: 1 [GAPR]").doesNotContain("6.6", "5.00", "USD");
    }
}
