package nz.co.ksktech.tigertrader;

import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionChainItem;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuote;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuoteGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** From Tiger's own chain objects to the strike each strategy trades: Tiger's delta never decides (review D6). */
class AdapterDeltaTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);
    private static final LocalDate MONTH = TODAY.plusDays(38);

    @TempDir
    Path dir;

    private final List<String> notes = new ArrayList<>();
    private boolean frozen;
    private boolean withCalls = true;

    /** Tiger's answer for a price of 700, with a delta that points at one wrong strike. */
    private List<OptionChainItem> tiger(LocalDate expiry, double totalVol, int look, int wrongStrike, double wrongDelta) {
        OptionChainItem item = new OptionChainItem();
        item.setSymbol("SPY");
        item.setExpiry(expiry.atStartOfDay(NY).toInstant().toEpochMilli());
        List<OptionRealTimeQuoteGroup> groups = new ArrayList<>();
        double price = 700 + (frozen ? 0 : look * 0.01);
        for (int k = 650; k <= 720; k++) {
            double put = LiveDelta.putPrice(price, k, totalVol);
            OptionRealTimeQuoteGroup g = new OptionRealTimeQuoteGroup();
            g.setPut(quote(k, "put", put, k == wrongStrike ? wrongDelta : -0.99));
            if (withCalls) g.setCall(quote(k, "call", put + price - k, 0.5));
            groups.add(g);
        }
        item.setItems(groups);
        return List.of(item);
    }

    private static OptionRealTimeQuote quote(int k, String right, double mid, double delta) {
        OptionRealTimeQuote q = new OptionRealTimeQuote();
        q.setStrike(k + ".0");
        q.setRight(right);
        q.setBidPrice(Math.max(0, Math.round((mid - 0.01) * 100) / 100.0));
        q.setAskPrice(Math.round((mid + 0.01) * 100) / 100.0);
        q.setDelta(delta);
        q.setMidTimestamp(1_000_000L);
        return q;
    }

    private FakeBroker broker(double totalVol, int wrongStrike, double wrongDelta) {
        FakeBroker b = new FakeBroker() {
            int look;

            @Override
            public List<OptionQuote> chain(String underlying, LocalDate expiry) {
                return TigerApi.quotes(tiger(expiry, totalVol, look++, wrongStrike, wrongDelta), NY);
            }
        };
        b.spot = FakeBroker.spotAt(700, TODAY.atTime(10, 30).atZone(NY).toInstant(), 696);
        b.closes = new ArrayList<>(Collections.nCopies(20, 650.0));
        b.expirations = List.of(TODAY, MONTH);
        return b;
    }

    private Trader monthly(FakeBroker b) {
        return new Trader(Rules.defaults(), b, new StateStore(dir, "SPY"), new Executor(b, ms -> { }, s -> { }, 4, 1, 1),
                dir, notes::add, s -> { }, NY);
    }

    @Test
    void theAdapterDropsTigersDelta() {
        List<OptionQuote> q = TigerApi.quotes(tiger(MONTH, 0.055, 0, 660, -0.30), NY);
        assertThat(q).hasSize(142).allMatch(x -> x.delta() == null && x.expiry().equals(MONTH));
        assertThat(TigerApi.quotes(null, NY)).isEmpty();
    }

    @Test
    void monthlyPicksByPriceNotByTigersDelta() {
        FakeBroker b = broker(0.055, 660, -0.30);   // Tiger says: 660 is the 30-delta put
        monthly(b).cycle(TODAY.atTime(10, 30).atZone(NY));
        assertThat(b.orders).isNotEmpty();
        assertThat(b.orders.getFirst()).startsWith("BUY 67").doesNotContain("655");
    }

    @Test
    void sameDayPicksByPriceNotByTigersDelta() {
        FakeBroker b = broker(0.014, 698, -0.175);   // Tiger says: 698 is the 17.5-delta put
        SameDayTrader sd = new SameDayTrader(SameDayRules.defaults(), b, new Executor(b, ms -> { }, s -> { }, 4, 1, 1), dir,
                monthly(b), notes::add, s -> { }, NY);
        sd.cycle(TODAY.atTime(10, 30).atZone(NY));
        assertThat(b.orders).isNotEmpty();
        assertThat(b.orders.getFirst()).startsWith("BUY 686");   // would sell 691, the real 17.5 delta
    }

    @Test
    void noFallbackToTigersDeltaWithoutCalls() {
        withCalls = false;
        FakeBroker b = broker(0.055, 676, -0.30);
        monthly(b).cycle(TODAY.atTime(10, 30).atZone(NY));
        assertThat(b.orders).isEmpty();
        assertThat(notes.getLast()).contains("can't be trusted", "only 0 strikes");
    }

    @Test
    void aFrozenChainOpensNothing() {
        frozen = true;
        FakeBroker b = broker(0.055, 676, -0.30);
        monthly(b).cycle(TODAY.atTime(10, 30).atZone(NY));
        assertThat(b.orders).isEmpty();
        assertThat(notes.getLast()).contains("no option price moved");
    }

    @Test
    void quoteTimesAreReportedNotTrusted() {
        String s = TigerApi.quoteTimes(tiger(MONTH, 0.055, 0, 660, -0.30), Instant.ofEpochMilli(1_005_000));
        assertThat(s).isEqualTo("142 two-sided; mid 142 (age 5/5/5 s newest/median/oldest); mark none; last trade none");
        assertThat(TigerApi.quoteTimes(List.of(), Instant.EPOCH)).startsWith("0 two-sided; mid none");
    }
}
