package nz.co.ksktech.tiger;

import com.tigerbrokers.stock.openapi.client.config.ClientConfig;
import com.tigerbrokers.stock.openapi.client.https.client.TigerHttpClient;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionChainItem;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuote;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuoteGroup;
import com.tigerbrokers.stock.openapi.client.https.domain.option.model.OptionChainFilterModel;
import com.tigerbrokers.stock.openapi.client.https.domain.option.model.OptionChainModel;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.RealTimeQuoteItem;
import com.tigerbrokers.stock.openapi.client.https.request.TigerHttpRequest;
import com.tigerbrokers.stock.openapi.client.https.request.option.OptionChainQueryV3Request;
import com.tigerbrokers.stock.openapi.client.https.request.option.OptionExpirationQueryRequest;
import com.tigerbrokers.stock.openapi.client.https.request.quote.QuoteRealTimeQuoteRequest;
import com.tigerbrokers.stock.openapi.client.https.response.TigerHttpResponse;
import com.tigerbrokers.stock.openapi.client.https.response.TigerResponse;
import com.tigerbrokers.stock.openapi.client.https.response.option.OptionChainResponse;
import com.tigerbrokers.stock.openapi.client.https.response.option.OptionExpirationResponse;
import com.tigerbrokers.stock.openapi.client.https.response.quote.QuoteRealTimeQuoteResponse;
import com.tigerbrokers.stock.openapi.client.https.response.quote.QuoteDelayResponse;
import com.tigerbrokers.stock.openapi.client.https.request.quote.QuoteDelayRequest;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.QuoteDelayItem;
import com.tigerbrokers.stock.openapi.client.struct.enums.License;
import com.tigerbrokers.stock.openapi.client.struct.enums.Market;
import com.tigerbrokers.stock.openapi.client.struct.enums.MethodName;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link OptionSource} over Tiger's official Java SDK: quote and option-chain requests only. No trade client is
 * created and no order request exists in this project (a test checks the source for it).
 */
public final class TigerSource implements OptionSource {

    /** Expiries per option-chain request, and the pause between requests, to stay inside Tiger's rate limits. */
    static final int EXPIRIES_PER_REQUEST = 3;

    private final TigerHttpClient client;
    private final Wire wire = Wire.stdout();
    /** Set once Tiger refuses a real-time US stock quote (no stock quote subscription): delayed prices from then on. */
    private volatile boolean realTimeStockDenied;
    private final ZoneId zone;
    private final long paceMillis;

    public TigerSource(String tigerId, String license, String account, String privateKey, ZoneId zone,
                       long paceMillis) {
        ClientConfig cfg = new ClientConfig();
        cfg.tigerId = tigerId;
        cfg.license = License.getLicense(license);   // null for names the SDK doesn't list: it then uses its default
        cfg.defaultAccount = account;
        cfg.privateKey = privateKey;
        this.client = TigerHttpClient.getInstance().clientConfig(cfg);
        this.zone = zone;
        this.paceMillis = paceMillis;
    }

    /**
     * From the configuration file Tiger's developer page downloads ({@code tiger_openapi_config.properties}: Tiger
     * ID, account, licence and private key). {@code configDir} is the folder holding it; the SDK reads it itself and
     * may write a token file next to it, so it must be writable.
     */
    public TigerSource(java.nio.file.Path configDir, ZoneId zone, long paceMillis) {
        ClientConfig cfg = new ClientConfig();
        cfg.configFilePath = configDir.toString();
        this.client = TigerHttpClient.getInstance().clientConfig(cfg);
        this.zone = zone;
        this.paceMillis = paceMillis;
    }

    /** Market data in Tiger's API follows one device at a time; take it for this run (the app may lose it). */
    public void grabQuotePermission() {
        wire.call("grabQuotePermission",
                () -> check(client.execute(new TigerHttpRequest(MethodName.GRAB_QUOTE_PERMISSION))),
                r -> "ok " + names(r.getData()));
    }

    /**
     * Real-time price if the account has US stock API quotes (Nasdaq Basic), otherwise the free delayed quote:
     * enough to pick strikes near the money; the option prices themselves stay real-time.
     */
    @Override
    public Spot spot(String symbol) {
        if (!realTimeStockDenied) {
            try {
                return realTimeSpot(symbol);
            } catch (IllegalStateException e) {
                if (e.getMessage() == null || !e.getMessage().toLowerCase().contains("permission")) throw e;
                realTimeStockDenied = true;
                System.out.println("no real-time US stock quotes on this Tiger account: using delayed prices from now on"
                        + " (option quotes are not affected)");
            }
        }
        // The delayed-quote limit (10 a minute) is shared with the paper trader: wait for the next minute if hit.
        // Spaced at least 12 s apart (at most 5 a minute), leaving the other half for the trader.
        long wait = lastDelayedQuote + DELAYED_QUOTE_GAP_MILLIS - System.currentTimeMillis();
        if (lastDelayedQuote > 0 && wait > 0) sleepQuietly(wait);
        try {
            return RateLimit.retry("delayedQuote " + symbol, () -> delayedSpot(symbol), 3, 61_000,
                    TigerSource::sleepQuietly, System.out::println);
        } finally {
            lastDelayedQuote = System.currentTimeMillis();
        }
    }

    private static final long DELAYED_QUOTE_GAP_MILLIS = 12_000;
    private long lastDelayedQuote;

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private Spot delayedSpot(String symbol) {
        QuoteDelayResponse r = wire.call("delayedQuote " + symbol,
                () -> check(client.execute(QuoteDelayRequest.newRequest(List.of(symbol)))),
                x -> x.getQuoteDelayItems() == null || x.getQuoteDelayItems().isEmpty() ? "no quote"
                        : "close " + x.getQuoteDelayItems().getFirst().getClose() + " at "
                        + time(x.getQuoteDelayItems().getFirst().getTime()));
        if (r.getQuoteDelayItems() == null || r.getQuoteDelayItems().isEmpty()) {
            throw new IllegalStateException("no delayed quote for " + symbol);
        }
        QuoteDelayItem q = r.getQuoteDelayItems().getFirst();
        Instant t = q.getTime() == null ? null : Instant.ofEpochMilli(q.getTime());
        return new Spot(symbol, q.getClose(), t, true);
    }

    private Spot realTimeSpot(String symbol) {
        QuoteRealTimeQuoteResponse r = wire.call("realTimeQuote " + symbol,
                () -> check(client.execute(QuoteRealTimeQuoteRequest.newRequest(List.of(symbol)))),
                x -> x.getRealTimeQuoteItems() == null || x.getRealTimeQuoteItems().isEmpty() ? "no quote"
                        : "last " + x.getRealTimeQuoteItems().getFirst().getLatestPrice() + " at "
                        + time(x.getRealTimeQuoteItems().getFirst().getLatestTime()));
        if (r.getRealTimeQuoteItems() == null || r.getRealTimeQuoteItems().isEmpty()) {
            throw new IllegalStateException("no quote for " + symbol);
        }
        RealTimeQuoteItem q = r.getRealTimeQuoteItems().getFirst();
        Instant t = q.getLatestTime() == null ? null : Instant.ofEpochMilli(q.getLatestTime());
        return new Spot(symbol, q.getLatestPrice(), t);
    }

    @Override
    public List<LocalDate> expirations(String symbol) {
        OptionExpirationResponse r = withQuotes(() -> wire.call("optionExpirations " + symbol,
                () -> check(client.execute(OptionExpirationQueryRequest.of(List.of(symbol)))),
                x -> x.getOptionExpirationItems() == null || x.getOptionExpirationItems().isEmpty() ? "none"
                        : x.getOptionExpirationItems().getFirst().getCount() + " expiries"));
        List<LocalDate> out = new ArrayList<>();
        if (r.getOptionExpirationItems() == null) return out;
        for (var item : r.getOptionExpirationItems()) {
            if (item.getDates() != null && !item.getDates().isEmpty()) {
                for (String d : item.getDates()) out.add(parseDate(d));
            } else if (item.getTimestamps() != null) {
                for (Long ts : item.getTimestamps()) out.add(Instant.ofEpochMilli(ts).atZone(zone).toLocalDate());
            }
        }
        return out.stream().distinct().sorted().toList();
    }

    @Override
    public List<OptionQuote> chain(String symbol, List<LocalDate> expiries) {
        List<OptionQuote> out = new ArrayList<>();
        for (int k = 0; k < expiries.size(); k += EXPIRIES_PER_REQUEST) {
            List<OptionChainModel> batch = expiries.subList(k, Math.min(expiries.size(), k + EXPIRIES_PER_REQUEST))
                    .stream().map(d -> new OptionChainModel(symbol, d.toString())).toList();
            OptionChainQueryV3Request req = OptionChainQueryV3Request.of(batch, new OptionChainFilterModel(), Market.US);
            req.setReturnGreekValue(true);
            OptionChainResponse r = withQuotes(() -> wire.call("optionChain " + symbol + " " + batch.stream()
                            .map(m -> Instant.ofEpochMilli(m.getExpiry()).atZone(zone).toLocalDate().toString()).toList(),
                    () -> check(client.execute(req)),
                    x -> x.getOptionChainItems() == null ? "0 expiries" : x.getOptionChainItems().size()
                            + " expiries, " + x.getOptionChainItems().stream()
                            .mapToInt(i -> i.getItems() == null ? 0 : i.getItems().size() * 2).sum() + " options"));
            if (r.getOptionChainItems() != null) {
                for (OptionChainItem item : r.getOptionChainItems()) {
                    LocalDate expiry = Instant.ofEpochMilli(item.getExpiry()).atZone(zone).toLocalDate();
                    if (item.getItems() == null) continue;
                    for (OptionRealTimeQuoteGroup g : item.getItems()) {
                        if (g.getCall() != null) out.add(map(symbol, expiry, g.getCall(), "CALL"));
                        if (g.getPut() != null) out.add(map(symbol, expiry, g.getPut(), "PUT"));
                    }
                }
            }
            pause();
        }
        return out;
    }

    @Override
    public List<String> quotePermissions() {
        TigerHttpResponse r = wire.call("getQuotePermission",
                () -> check(client.execute(new TigerHttpRequest(MethodName.GET_QUOTE_PERMISSION))),
                x -> names(x.getData()).toString());
        return names(r.getData());
    }

    /** Another device (the paper trader) may take the quotes mid-snapshot: take them back once and retry. */
    private <T> T withQuotes(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().toLowerCase().contains("permission")) throw e;
            grabQuotePermission();
            return call.get();
        }
    }

    private static OptionQuote map(String symbol, LocalDate expiry, OptionRealTimeQuote q, String fallbackRight) {
        String right = q.getRight() == null ? fallbackRight : q.getRight().toUpperCase().startsWith("P") ? "PUT" : "CALL";
        return new OptionQuote(symbol, expiry, q.getStrike() == null ? null : new BigDecimal(q.getStrike()), right,
                q.getBidPrice(), q.getAskPrice(), q.getLatestPrice(), q.getVolume(), q.getOpenInterest(),
                q.getImpliedVol(), q.getDelta(), q.getGamma(), q.getTheta(), q.getVega(), q.getMultiplier());
    }

    /** Permission names from the JSON Tiger returns, e.g. [usOptionQuote]. */
    static List<String> names(String json) {
        List<String> names = new ArrayList<>();
        if (json == null) return names;
        Matcher m = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        while (m.find()) names.add(m.group(1));
        return names;
    }

    private String time(Long millis) {
        return millis == null ? "?" : Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime().toString();
    }

    static LocalDate parseDate(String d) {
        String s = d.trim();
        return s.length() == 8 && s.chars().allMatch(Character::isDigit)
                ? LocalDate.parse(s, java.time.format.DateTimeFormatter.BASIC_ISO_DATE) : LocalDate.parse(s);
    }

    private static <T extends TigerResponse> T check(T r) {
        if (r == null) throw new IllegalStateException("no response from Tiger");
        if (!r.isSuccess()) throw new IllegalStateException("Tiger " + r.getCode() + ": " + r.getMessage());
        return r;
    }

    private void pause() {
        if (paceMillis <= 0) return;
        try {
            Thread.sleep(paceMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
