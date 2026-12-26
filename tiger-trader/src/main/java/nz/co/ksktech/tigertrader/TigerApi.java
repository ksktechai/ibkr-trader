package nz.co.ksktech.tigertrader;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.tigerbrokers.stock.openapi.client.config.ClientConfig;
import com.tigerbrokers.stock.openapi.client.https.client.TigerHttpClient;
import com.tigerbrokers.stock.openapi.client.https.domain.contract.item.ContractItem;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionChainItem;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuote;
import com.tigerbrokers.stock.openapi.client.https.domain.option.item.OptionRealTimeQuoteGroup;
import com.tigerbrokers.stock.openapi.client.https.domain.option.model.OptionChainFilterModel;
import com.tigerbrokers.stock.openapi.client.https.domain.option.model.OptionChainModel;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.KlineItem;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.KlinePoint;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.QuoteDelayItem;
import com.tigerbrokers.stock.openapi.client.https.domain.quote.item.RealTimeQuoteItem;
import com.tigerbrokers.stock.openapi.client.https.domain.trade.item.ContractLeg;
import com.tigerbrokers.stock.openapi.client.https.request.TigerHttpRequest;
import com.tigerbrokers.stock.openapi.client.https.request.option.OptionChainQueryV3Request;
import com.tigerbrokers.stock.openapi.client.https.request.option.OptionExpirationQueryRequest;
import com.tigerbrokers.stock.openapi.client.https.request.quote.QuoteDelayRequest;
import com.tigerbrokers.stock.openapi.client.https.request.quote.QuoteKlineRequest;
import com.tigerbrokers.stock.openapi.client.https.request.quote.QuoteRealTimeQuoteRequest;
import com.tigerbrokers.stock.openapi.client.https.request.trade.TradeOrderRequest;
import com.tigerbrokers.stock.openapi.client.https.response.TigerHttpResponse;
import com.tigerbrokers.stock.openapi.client.https.response.TigerResponse;
import com.tigerbrokers.stock.openapi.client.https.response.option.OptionChainResponse;
import com.tigerbrokers.stock.openapi.client.https.response.option.OptionExpirationResponse;
import com.tigerbrokers.stock.openapi.client.https.response.quote.QuoteDelayResponse;
import com.tigerbrokers.stock.openapi.client.https.response.quote.QuoteKlineResponse;
import com.tigerbrokers.stock.openapi.client.https.response.quote.QuoteRealTimeQuoteResponse;
import com.tigerbrokers.stock.openapi.client.https.response.trade.TradeOrderResponse;
import com.tigerbrokers.stock.openapi.client.struct.enums.ActionType;
import com.tigerbrokers.stock.openapi.client.struct.enums.ComboType;
import com.tigerbrokers.stock.openapi.client.struct.enums.KType;
import com.tigerbrokers.stock.openapi.client.struct.enums.Market;
import com.tigerbrokers.stock.openapi.client.struct.enums.MethodName;
import com.tigerbrokers.stock.openapi.client.struct.enums.OrderType;
import com.tigerbrokers.stock.openapi.client.struct.enums.Right;
import com.tigerbrokers.stock.openapi.client.struct.enums.SecType;
import com.tigerbrokers.stock.openapi.client.struct.enums.TimeInForce;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * {@link Broker} over Tiger's official Java SDK. Every call is logged by {@link Wire} (never the key or the full
 * account). Orders: DAY limit orders on single US put options, tagged {@code taihoro}. The one multi-leg call
 * ({@link #placeVerticalForSmokeTest}) is only used by the smoke test, outside market hours.
 */
public final class TigerApi implements Broker {

    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    private final TigerHttpClient client;
    private final String account;
    private final ZoneId zone;
    private final Wire wire = Wire.stdout();
    /** Set once Tiger refuses a real-time US stock quote (no stock quote subscription): delayed prices from then on. */
    private volatile boolean realTimeStockDenied;

    /** {@code configDir} holds Tiger's tiger_openapi_config.properties; the SDK reads it and may write a token. */
    public TigerApi(Path configDir, String account, ZoneId zone) {
        ClientConfig cfg = new ClientConfig();
        cfg.configFilePath = configDir.toString();
        this.client = TigerHttpClient.getInstance().clientConfig(cfg);
        SendOnce.install();
        this.account = account;
        this.zone = zone;
    }

    private java.util.function.Consumer<QuoteLook.Look> onChain = l -> { };

    /** Every chain that arrives is also shown to this, with Tiger's own times (the quote study). */
    void onChain(java.util.function.Consumer<QuoteLook.Look> watcher) {
        onChain = watcher;
    }

    @Override
    public String account() {
        return account;
    }

    @Override
    public String accountsJson() {
        TigerHttpResponse r = wire.call("accounts", () -> check(client.execute(withBiz(MethodName.ACCOUNTS, new JSONObject()))),
                x -> count(x.getData()) + " accounts");
        return r.getData();
    }

    /**
     * Tiger gives real-time quotes to one device at a time, and the collector takes them at 15:30. So quotes are
     * taken lazily: an option-quote call that fails on permissions takes them ({@link #grab()}) and retries once.
     */
    @Override
    public void grabQuotes() {
        // nothing up front, see withQuotes
    }

    private void grab() {
        wire.call("grabQuotePermission", () -> check(client.execute(new TigerHttpRequest(MethodName.GRAB_QUOTE_PERMISSION))),
                x -> "ok");
    }

    private <T> T withQuotes(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().toLowerCase().contains("permission")) throw e;
            grab();
            return call.get();
        }
    }

    @Override
    public Spot spot(String symbol) {
        if (!realTimeStockDenied) try {
            QuoteRealTimeQuoteResponse r = wire.call("realTimeQuote " + symbol,
                    () -> check(client.execute(QuoteRealTimeQuoteRequest.newRequest(List.of(symbol)))),
                    x -> x.getRealTimeQuoteItems() == null || x.getRealTimeQuoteItems().isEmpty() ? "no quote"
                            : "last " + x.getRealTimeQuoteItems().getFirst().getLatestPrice());
            RealTimeQuoteItem q = r.getRealTimeQuoteItems().getFirst();
            return new Spot(q.getLatestPrice(), q.getLatestTime() == null ? null : Instant.ofEpochMilli(q.getLatestTime()), false, q.getOpen());
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().toLowerCase().contains("permission")) throw e;
            realTimeStockDenied = true;
            System.out.println("no real-time US stock quotes on this Tiger account: using delayed prices from now on"
                    + " (option quotes are not affected)");
        }
        QuoteDelayResponse r = RateLimit.retry("delayedQuote " + symbol, () -> wire.call("delayedQuote " + symbol,
                () -> check(client.execute(QuoteDelayRequest.newRequest(List.of(symbol)))),
                x -> x.getQuoteDelayItems() == null || x.getQuoteDelayItems().isEmpty() ? "no quote"
                        : "close " + x.getQuoteDelayItems().getFirst().getClose()),
                2, 61_000, TigerApi::sleepQuietly, System.out::println);
        if (r.getQuoteDelayItems() == null || r.getQuoteDelayItems().isEmpty()) throw new IllegalStateException("no quote for " + symbol);
        QuoteDelayItem q = r.getQuoteDelayItems().getFirst();
        return new Spot(q.getClose(), q.getTime() == null ? null : Instant.ofEpochMilli(q.getTime()), true, q.getOpen());
    }

    @Override
    public List<LocalDate> expirations(String symbol) {
        OptionExpirationResponse r = withQuotes(() -> wire.call("optionExpirations " + symbol,
                () -> check(client.execute(OptionExpirationQueryRequest.of(List.of(symbol)))),
                x -> x.getOptionExpirationItems() == null ? "none" : x.getOptionExpirationItems().size() + " items"));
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
    public List<OptionQuote> chain(String symbol, LocalDate expiry) {
        OptionChainQueryV3Request req = OptionChainQueryV3Request.of(List.of(new OptionChainModel(symbol, expiry.toString())),
                new OptionChainFilterModel(), Market.US);
        req.setReturnGreekValue(true);
        OptionChainResponse r = withQuotes(() -> wire.call("optionChain " + symbol + " " + expiry, () -> check(client.execute(req)),
                x -> x.getOptionChainItems() == null ? "none" : x.getOptionChainItems().stream()
                        .mapToInt(i -> i.getItems() == null ? 0 : i.getItems().size() * 2).sum() + " options"));
        if (r.getOptionChainItems() != null) {
            Instant received = Instant.now();
            System.out.println("[tiger] quote times " + symbol + " " + expiry + ": " + quoteTimes(r.getOptionChainItems(), received));
            onChain.accept(look(symbol, expiry, r.getOptionChainItems(), received, zone));
        }
        return quotes(r.getOptionChainItems(), zone);
    }

    /**
     * How old Tiger says the two-sided quotes are, for the log only: whether these times mean "last quote" and whether
     * they are always there is not known yet, so nothing is decided on them (docs/TIGER-TRADER.md).
     */
    static String quoteTimes(List<OptionChainItem> items, Instant received) {
        List<Long> mid = new ArrayList<>(), mark = new ArrayList<>(), last = new ArrayList<>();
        int n = 0;
        for (OptionChainItem item : items) {
            if (item.getItems() == null) continue;
            for (OptionRealTimeQuoteGroup g : item.getItems()) {
                for (OptionRealTimeQuote q : java.util.Arrays.asList(g.getPut(), g.getCall())) {
                    if (q == null || q.getBidPrice() == null || q.getAskPrice() == null) continue;
                    n++;
                    if (q.getMidTimestamp() != null) mid.add(q.getMidTimestamp());
                    if (q.getMarkTimestamp() != null) mark.add(q.getMarkTimestamp());
                    if (q.getLastTimestamp() != null) last.add(q.getLastTimestamp());
                }
            }
        }
        return n + " two-sided; mid " + ages(mid, received) + "; mark " + ages(mark, received) + "; last trade " + ages(last, received);
    }

    private static String ages(List<Long> times, Instant received) {
        if (times.isEmpty()) return "none";
        List<Long> s = times.stream().map(t -> (received.toEpochMilli() - t) / 1000).sorted().toList();
        return times.size() + " (age " + s.getFirst() + "/" + s.get(s.size() / 2) + "/" + s.getLast() + " s newest/median/oldest)";
    }

    static QuoteLook.Look look(String symbol, LocalDate expiry, List<OptionChainItem> items, Instant received, ZoneId zone) {
        List<QuoteLook.Timed> out = new ArrayList<>();
        for (OptionChainItem item : items) {
            LocalDate exp = Instant.ofEpochMilli(item.getExpiry()).atZone(zone).toLocalDate();
            if (item.getItems() == null) continue;
            for (OptionRealTimeQuoteGroup g : item.getItems()) {
                if (g.getPut() != null) out.add(timed(map(exp, g.getPut(), "PUT"), g.getPut()));
                if (g.getCall() != null) out.add(timed(map(exp, g.getCall(), "CALL"), g.getCall()));
            }
        }
        return new QuoteLook.Look(symbol, expiry, received, out);
    }

    private static QuoteLook.Timed timed(OptionQuote quote, OptionRealTimeQuote q) {
        return new QuoteLook.Timed(quote, q.getMidTimestamp(), q.getMarkTimestamp(), q.getLastTimestamp(), q.getMidPrice());
    }

    /** Tiger's chain as plain quotes. Its delta is left out on purpose: it stays frozen all day. */
    static List<OptionQuote> quotes(List<OptionChainItem> items, ZoneId zone) {
        List<OptionQuote> out = new ArrayList<>();
        if (items == null) return out;
        for (OptionChainItem item : items) {
            LocalDate exp = Instant.ofEpochMilli(item.getExpiry()).atZone(zone).toLocalDate();
            if (item.getItems() == null) continue;
            for (OptionRealTimeQuoteGroup g : item.getItems()) {
                if (g.getPut() != null) out.add(map(exp, g.getPut(), "PUT"));
                if (g.getCall() != null) out.add(map(exp, g.getCall(), "CALL"));
            }
        }
        return out;
    }

    @Override
    public List<Double> dailyCloses(String symbol, int days, LocalDate today) {
        QuoteKlineRequest req = QuoteKlineRequest.newRequest(List.of(symbol), KType.day).withLimit(days + 10);
        QuoteKlineResponse r = wire.call("dailyBars " + symbol, () -> check(client.execute(req)),
                x -> x.getKlineItems() == null || x.getKlineItems().isEmpty() || x.getKlineItems().getFirst().getItems() == null
                        ? "none" : x.getKlineItems().getFirst().getItems().size() + " bars");
        List<Double> closes = new ArrayList<>();
        if (r.getKlineItems() == null) return closes;
        for (KlineItem k : r.getKlineItems()) {
            if (k.getItems() == null) continue;
            k.getItems().stream()
                    .filter(p -> p.getTime() != null && p.getClose() != null
                            && Instant.ofEpochMilli(p.getTime()).atZone(zone).toLocalDate().isBefore(today))
                    .sorted(java.util.Comparator.comparing(KlinePoint::getTime))
                    .forEach(p -> closes.add(p.getClose()));
        }
        return closes.size() > days ? closes.subList(closes.size() - days, closes.size()) : closes;
    }

    @Override
    public List<DayClose> closesFrom(String symbol, LocalDate from, LocalDate today) {
        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(from, today);   // more than the sessions in between
        QuoteKlineRequest req = QuoteKlineRequest.newRequest(List.of(symbol), KType.day).withLimit(days + 10);
        QuoteKlineResponse r = wire.call("dailyBars " + symbol + " from " + from, () -> check(client.execute(req)),
                x -> x.getKlineItems() == null ? "none" : x.getKlineItems().size() + " items");
        if (r.getKlineItems() == null) return List.of();
        return r.getKlineItems().stream().filter(k -> k.getItems() != null).flatMap(k -> k.getItems().stream())
                .filter(p -> p.getTime() != null && p.getClose() != null)
                .map(p -> new DayClose(Instant.ofEpochMilli(p.getTime()).atZone(zone).toLocalDate(), p.getClose()))
                .filter(c -> !c.day().isBefore(from) && c.day().isBefore(today))
                .sorted(java.util.Comparator.comparing(DayClose::day)).toList();
    }

    @Override
    public long placeLimit(Put put, boolean buy, int qty, double limit) {
        ContractItem contract = ContractItem.buildOptionContract(put.underlying(), put.expiry().format(BASIC),
                put.strike().doubleValue(), "PUT");
        TradeOrderRequest req = TradeOrderRequest.buildLimitOrder(account, contract, buy ? ActionType.BUY : ActionType.SELL,
                qty, limit);
        req.setTimeInForce(TimeInForce.DAY);
        req.setUserMark("taihoro");
        TradeOrderResponse r = wire.call("placeOrder " + (buy ? "BUY " : "SELL ") + qty + " " + put.describe() + " LMT " + limit,
                () -> checkOrder(client.execute(req)), x -> "order " + (x.getItem() == null ? "?" : x.getItem().getId()));
        if (r.getItem() == null || r.getItem().getId() <= 0) throw new IllegalStateException("Tiger returned no order id");
        return r.getItem().getId();
    }

    @Override
    public OrderState order(long id) {
        JSONObject biz = new JSONObject();
        biz.put("account", account);
        biz.put("id", id);
        TigerHttpResponse r = wire.call("order " + id, () -> check(client.execute(withBiz(MethodName.ORDERS, biz))),
                x -> summary(parseOrder(id, x.getData())));
        return parseOrder(id, r.getData());
    }

    @Override
    public void cancel(long id) {
        JSONObject biz = new JSONObject();
        biz.put("account", account);
        biz.put("id", id);
        wire.call("cancelOrder " + id, () -> check(client.execute(withBiz(MethodName.CANCEL_ORDER, biz))), x -> "ok");
    }

    @Override
    public List<OptionPosition> optionPositions(String underlying) {
        return parsePositions(optionPositionData(underlying), underlying);
    }

    @Override
    public Optional<List<OptionPosition>> confirmedOptionPositions(String underlying) {
        return confirmedPositions(optionPositionData(underlying), underlying);
    }

    private String optionPositionData(String underlying) {
        JSONObject biz = new JSONObject();
        biz.put("account", account);
        biz.put("sec_type", "OPT");
        biz.put("market", "US");
        biz.put("symbol", underlying);
        TigerHttpResponse r = wire.call("positions OPT " + underlying, () -> check(client.execute(withBiz(MethodName.POSITIONS, biz))),
                x -> parsePositions(x.getData(), underlying).size() + " option positions"
                        + (confirmedPositions(x.getData(), underlying).isPresent() ? "" : " (answer not complete: " + shape(x.getData()) + ")"));
        return r.getData();
    }

    // ---- answers that can be relied on (package-private for tests) ------------------------------------------------

    /** The items of a complete answer; empty when it is missing, unreadable, of another shape, or has more pages. */
    static Optional<List<JSONObject>> confirmedItems(String data) {
        try {
            if (data == null || data.isBlank()) return Optional.empty();
            Object parsed = JSON.parse(data);
            JSONArray items = null;
            if (parsed instanceof JSONArray a) items = a;
            if (parsed instanceof JSONObject o && o.get("items") instanceof JSONArray a) {
                if (o.getString("nextPageToken") != null && !o.getString("nextPageToken").isBlank()) return Optional.empty();
                items = a;
            }
            if (items == null) return Optional.empty();
            List<JSONObject> out = new ArrayList<>();
            for (Object i : items) {
                if (!(i instanceof JSONObject o) || o.getString("symbol") == null || o.getString("symbol").isBlank()) return Optional.empty();
                out.add(o);
            }
            return Optional.of(out);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** What kind of answer came, without its content. */
    static String shape(String data) {
        if (data == null) return "null";
        if (data.isBlank()) return "blank";
        try {
            Object p = JSON.parse(data);
            return p instanceof JSONArray a ? "list of " + a.size() : p instanceof JSONObject o ? "object with " + new java.util.TreeSet<>(o.keySet())
                    : "a single value";
        } catch (RuntimeException e) {
            return "not JSON";
        }
    }

    private static final java.util.regex.Pattern OCC = java.util.regex.Pattern.compile("([A-Z.]{1,6}) *(\\d{6})([CP])(\\d{8})");

    /** The quantity, when it is there and its two fields don't contradict each other. */
    private static Optional<BigDecimal> quantity(JSONObject p) {
        BigDecimal byPosition = null, byQty = null;
        if (p.get("position") != null) {
            if (!(p.get("position") instanceof Number n) || !Double.isFinite(n.doubleValue())) return Optional.empty();
            byPosition = new BigDecimal(n.toString());
            if (p.get("positionScale") != null) {
                if (!(p.get("positionScale") instanceof Integer scale) || scale < 0 || scale > 12) return Optional.empty();
                byPosition = byPosition.movePointLeft(scale);
            }
        }
        if (p.get("positionQty") != null) {
            if (!(p.get("positionQty") instanceof Number n) || !Double.isFinite(n.doubleValue())) return Optional.empty();
            byQty = new BigDecimal(n.toString());
        }
        if (byPosition != null && byQty != null && byPosition.compareTo(byQty) != 0) return Optional.empty();
        return Optional.ofNullable(byPosition != null ? byPosition : byQty);
    }

    /**
     * One option position, only if the answer describes the contract completely and without contradiction: a valid OCC
     * identifier, or expiry, strike and right; where both are given, they must say the same.
     */
    private static Optional<OptionPosition> contract(JSONObject p) {
        Optional<BigDecimal> qty = quantity(p);
        if (qty.isEmpty() || qty.get().stripTrailingZeros().scale() > 0) return Optional.empty();   // no parts of a contract
        LocalDate expiry = null;
        BigDecimal strike = null;
        String right = null;
        if (p.get("identifier") != null) {
            var m = OCC.matcher(p.getString("identifier").trim().toUpperCase());
            if (!m.matches() || !m.group(1).equals(p.getString("symbol").trim().toUpperCase())) return Optional.empty();
            expiry = LocalDate.parse("20" + m.group(2), BASIC);
            strike = new BigDecimal(m.group(4)).movePointLeft(3);
            right = m.group(3).equals("P") ? "PUT" : "CALL";
        }
        if (p.get("expiry") != null) {
            LocalDate e = parseDate(p.getString("expiry"));
            if (expiry != null && !expiry.equals(e)) return Optional.empty();
            expiry = e;
        }
        if (p.get("strike") != null) {
            BigDecimal k = new BigDecimal(p.getString("strike"));
            if (strike != null && strike.compareTo(k) != 0) return Optional.empty();
            strike = k;
        }
        if (p.get("right") != null) {
            String r = switch (p.getString("right").trim().toUpperCase()) {
                case "P", "PUT" -> "PUT";
                case "C", "CALL" -> "CALL";
                default -> null;
            };
            if (r == null || (right != null && !right.equals(r))) return Optional.empty();
            right = r;
        }
        if (expiry == null || strike == null || strike.signum() <= 0 || right == null) return Optional.empty();
        return Optional.of(new OptionPosition(expiry, Position.norm(strike), right, qty.get().longValueExact()));
    }

    static Optional<List<OptionPosition>> confirmedPositions(String data, String underlying) {
        Optional<List<JSONObject>> items = confirmedItems(data);
        if (items.isEmpty()) return Optional.empty();
        List<OptionPosition> out = new ArrayList<>();
        try {
            for (JSONObject p : items.get()) {
                String type = p.getString("secType");
                if (type == null) return Optional.empty();
                if (!"OPT".equalsIgnoreCase(type)) continue;
                Optional<OptionPosition> c = contract(p);
                if (c.isEmpty()) return Optional.empty();   // one unreadable position makes the whole list unreliable
                if (underlying.equalsIgnoreCase(p.getString("symbol").trim())) out.add(c.get());
            }
            return Optional.of(out);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    static java.util.OptionalLong confirmedShareCount(String data, String underlying) {
        Optional<List<JSONObject>> items = confirmedItems(data);
        if (items.isEmpty()) return java.util.OptionalLong.empty();
        BigDecimal sum = BigDecimal.ZERO;
        for (JSONObject p : items.get()) {
            Optional<BigDecimal> q = quantity(p);
            if (q.isEmpty() || p.getString("secType") == null) return java.util.OptionalLong.empty();
            if (underlying.equalsIgnoreCase(p.getString("symbol").trim()) && "STK".equalsIgnoreCase(p.getString("secType"))) {
                sum = sum.add(q.get().setScale(0, java.math.RoundingMode.UP));   // a fraction of a share still counts
            }
        }
        return java.util.OptionalLong.of(sum.longValue());
    }

    /** Filled orders that mean more than an ordinary option trade. Tiger marks these in attrList and liquidation. */
    static Optional<List<String>> parseEvents(String data, String underlying) {
        Optional<List<JSONObject>> items = confirmedItems(data);
        if (items.isEmpty()) return Optional.empty();
        List<String> out = new ArrayList<>();
        for (JSONObject o : items.get()) {
            if (o.getString("secType") == null) return Optional.empty();
            String symbol = o.getString("symbol").trim().toUpperCase();
            if (!symbol.equals(underlying) && !symbol.startsWith(underlying + " ")) continue;
            String marks = String.valueOf(o.get("attrList")).toUpperCase();
            if (Boolean.TRUE.equals(o.getBoolean("liquidation"))) out.add("a forced sale");
            else if (marks.contains("EXERCISE")) out.add("an exercise");
            else if (marks.contains("ASSIGNMENT")) out.add("an assignment");
            else if ("STK".equalsIgnoreCase(o.getString("secType"))) out.add("a trade in " + underlying + " shares");
        }
        return Optional.of(out);
    }

    @Override
    public Optional<List<String>> settlementEvents(String underlying, LocalDate from, LocalDate today) {
        JSONObject biz = new JSONObject();
        biz.put("account", account);
        biz.put("market", "US");
        biz.put("symbol", underlying);
        biz.put("start_date", from.toString());              // Tiger reads these as GMT+8 by default: a wide enough window
        biz.put("end_date", today.plusDays(2).toString());
        biz.put("limit", 100);
        TigerHttpResponse r = wire.call("filled orders " + underlying + " from " + from,
                () -> check(client.execute(withBiz(MethodName.FILLED_ORDERS, biz))),
                x -> parseEvents(x.getData(), underlying).map(e -> e.size() + " settlement events").orElse("answer not complete: " + shape(x.getData())));
        return parseEvents(r.getData(), underlying);
    }

    @Override
    public java.util.OptionalLong confirmedShares(String underlying) {
        JSONObject biz = new JSONObject();
        biz.put("account", account);
        biz.put("sec_type", "STK");
        biz.put("market", "US");
        biz.put("symbol", underlying);
        TigerHttpResponse r = wire.call("positions STK " + underlying, () -> check(client.execute(withBiz(MethodName.POSITIONS, biz))),
                x -> confirmedShareCount(x.getData(), underlying).isPresent() ? confirmedShareCount(x.getData(), underlying).getAsLong() + " shares"
                        : "answer not complete: " + shape(x.getData()));
        return confirmedShareCount(r.getData(), underlying);
    }

    @Override
    public java.util.OptionalDouble closeOn(String symbol, LocalDate day) {
        QuoteKlineRequest req = QuoteKlineRequest.newRequest(List.of(symbol), KType.day).withLimit(15);
        QuoteKlineResponse r = wire.call("dailyBar " + symbol + " " + day, () -> check(client.execute(req)),
                x -> x.getKlineItems() == null ? "none" : x.getKlineItems().size() + " items");
        if (r.getKlineItems() == null) return java.util.OptionalDouble.empty();
        return r.getKlineItems().stream().filter(k -> k.getItems() != null).flatMap(k -> k.getItems().stream())
                .filter(p -> p.getTime() != null && p.getClose() != null
                        && Instant.ofEpochMilli(p.getTime()).atZone(zone).toLocalDate().equals(day))
                .mapToDouble(KlinePoint::getClose).filter(c -> Double.isFinite(c) && c > 0).findFirst();
    }

    /**
     * Smoke test only: a 1-lot vertical put spread as one multi-leg order (sell {@code shortPut}, buy
     * {@code longPut}). Called outside market hours, when Tiger doesn't match US options, then cancelled at once.
     */
    long placeVerticalForSmokeTest(Put shortPut, Put longPut, double limit) {
        List<ContractLeg> legs = List.of(
                new ContractLeg(SecType.OPT, shortPut.underlying(), Position.plain(shortPut.strike()),
                        shortPut.expiry().format(BASIC), Right.PUT, ActionType.SELL, 1),
                new ContractLeg(SecType.OPT, longPut.underlying(), Position.plain(longPut.strike()),
                        longPut.expiry().format(BASIC), Right.PUT, ActionType.BUY, 1));
        TradeOrderRequest req = TradeOrderRequest.buildMultiLegOrder(account, legs, ComboType.VERTICAL, ActionType.SELL,
                1, OrderType.LMT, limit, null, null);
        TradeOrderResponse r = wire.call("placeOrder VERTICAL SELL " + shortPut.describe() + " / BUY " + longPut.describe()
                + " LMT " + limit, () -> check(client.execute(req)), x -> "order " + (x.getItem() == null ? "?" : x.getItem().getId()));
        if (r.getItem() == null || r.getItem().getId() <= 0) throw new IllegalStateException("Tiger returned no order id");
        return r.getItem().getId();
    }

    // ---- parsing (package-private for tests) ---------------------------------------------------------------

    static OrderState parseOrder(long id, String data) {
        JSONObject o = firstObject(data);
        if (o == null) return new OrderState(id, "Unknown", 0, null, null, "no order data");
        // the answer must be about this order: a fill or a fee of another one would be booked on the wrong spread
        Long answered = o.getLong("id");
        if (answered != null && answered != id) return new OrderState(answered, "Unknown", 0, null, null, "Tiger answered about another order");
        String status = o.getString("status");
        long filled = o.getLongValue("filledQuantity");
        Double avg = o.getDouble("avgFillPrice");
        Double commission = o.getDouble("commission");
        String reason = o.getString("reason") != null ? o.getString("reason") : o.getString("remark");
        return new OrderState(answered == null ? -1 : id, status == null ? "Unknown" : status, filled, avg, commission, reason);
    }

    static List<OptionPosition> parsePositions(String data, String underlying) {
        List<OptionPosition> out = new ArrayList<>();
        if (data == null || data.isBlank()) return out;
        Object parsed = JSON.parse(data);
        JSONArray items = parsed instanceof JSONArray a ? a
                : parsed instanceof JSONObject o && o.getJSONArray("items") != null ? o.getJSONArray("items") : new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            JSONObject p = items.getJSONObject(i);
            if (p.getString("symbol") != null && !underlying.equalsIgnoreCase(p.getString("symbol").trim())) continue;
            String secType = p.getString("secType");
            if (secType != null && !"OPT".equalsIgnoreCase(secType)) continue;
            LocalDate expiry;
            BigDecimal strike;
            String right;
            if (p.getString("expiry") != null && p.getString("strike") != null
                    && (p.getString("right") != null || p.getString("identifier") == null)) {
                expiry = parseDate(p.getString("expiry"));
                strike = new BigDecimal(p.getString("strike"));
                right = p.getString("right") == null ? "" : p.getString("right").toUpperCase();
            } else {
                // OCC identifier, e.g. "SPY   270129P00640000"
                String id = p.getString("identifier").replace(" ", "");
                String tail = id.substring(id.length() - 15);
                expiry = LocalDate.parse("20" + tail.substring(0, 6), BASIC);
                right = tail.charAt(6) == 'P' ? "PUT" : "CALL";
                strike = new BigDecimal(tail.substring(7)).movePointLeft(3);
            }
            if (right.startsWith("P")) right = "PUT";
            else if (right.startsWith("C")) right = "CALL";
            long qty = p.containsKey("position") ? p.getLongValue("position") : Math.round(p.getDoubleValue("positionQty"));
            out.add(new OptionPosition(expiry, Position.norm(strike), right, qty));
        }
        return out;
    }

    private static JSONObject firstObject(String data) {
        if (data == null || data.isBlank()) return null;
        Object parsed = JSON.parse(data);
        if (parsed instanceof JSONArray a) return a.isEmpty() ? null : a.getJSONObject(0);
        if (parsed instanceof JSONObject o) {
            JSONArray items = o.getJSONArray("items");
            if (items != null) return items.isEmpty() ? null : items.getJSONObject(0);
            return o;
        }
        return null;
    }

    private static String summary(OrderState s) {
        return s.status() + ", filled " + s.filled() + (s.avgPrice() == null ? "" : " at " + s.avgPrice())
                + ", commission " + (s.commission() == null ? "none" : s.commission())
                + (s.reason() == null || s.reason().isBlank() ? "" : " (" + s.reason() + ")");
    }

    private static int count(String data) {
        JSONObject o = data == null ? null : JSON.parseObject(data);
        return o == null || o.getJSONArray("items") == null ? 0 : o.getJSONArray("items").size();
    }

    private static TigerHttpRequest withBiz(MethodName method, JSONObject biz) {
        TigerHttpRequest req = new TigerHttpRequest(method);
        req.setBizContent(biz.toJSONString());
        return req;
    }

    private static OptionQuote map(LocalDate expiry, OptionRealTimeQuote q, String fallbackRight) {
        String right = q.getRight() == null ? fallbackRight : q.getRight().toUpperCase().startsWith("P") ? "PUT" : "CALL";
        return new OptionQuote(expiry, q.getStrike() == null ? null : new BigDecimal(q.getStrike()), right,
                q.getBidPrice(), q.getAskPrice(), null);
    }

    static LocalDate parseDate(String d) {
        String s = d.trim();
        return s.length() == 8 && s.chars().allMatch(Character::isDigit) ? LocalDate.parse(s, BASIC) : LocalDate.parse(s);
    }

    private static <T extends TigerResponse> T checkOrder(T r) {
        if (r != null && !r.isSuccess() && refused(r.getCode(), r.getMessage())) {
            throw new OrderRefused("Tiger " + r.getCode() + ": " + r.getMessage());
        }
        return check(r);
    }

    /** Hints that an order may exist after all, or that Tiger itself doesn't know. They outweigh everything else. */
    private static final List<String> NO_CLEAR_ANSWER = List.of("time out", "timed out", "time-out", "timeout", "duplicate", "internal_error",
            "internal error", "system error", "server error", "try again later");

    /**
     * True only for an answer Tiger documents as a clear no (docs-en.itigerup.com/docs/error-codes), so there is no order: no
     * access or over the rate limit (4, 5), bad parameters (1000, 1010), or a trading error (1100 global, 1200 prime, 1300 paper)
     * with one of the reasons it lists. The code alone is not enough: 1100 also means "duplicate order ID", where an order exists.
     * Everything else, new wordings too, leaves it open, and the bot stops instead of sending again.
     */
    static boolean refused(int code, String message) {
        if (message == null) return false;
        String m = message.toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ").trim();
        if (m.isEmpty() || NO_CLEAR_ANSWER.stream().anyMatch(m::contains)) return false;
        return switch (code) {
            case 4 -> m.contains("access forbidden") || m.contains("permission denied") || m.contains("rate limit");
            case 5 -> m.contains("rate limit");
            case 1000, 1010 -> true;
            case 1100, 1200, 1300 -> m.contains("trade order not allowed")
                    || m.matches(".*orders cannot be placed? at this moment.*")
                    || m.contains("cannot place market or stop order during pre-market and after-hours")
                    || m.contains("exceeds your currently available position")
                    || m.contains("don't support trading of this stock");
            default -> false;
        };
    }

    private static <T extends TigerResponse> T check(T r) {
        if (r == null) throw new IllegalStateException("no response from Tiger");
        if (!r.isSuccess()) throw new IllegalStateException("Tiger " + r.getCode() + ": " + r.getMessage());
        return r;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }
}
