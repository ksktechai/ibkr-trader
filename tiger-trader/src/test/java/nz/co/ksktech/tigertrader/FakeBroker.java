package nz.co.ksktech.tigertrader;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiger in memory. An order fills at once if its price is good enough for that put ({@link #fillBuyAt} /
 * {@link #fillSellAt}), otherwise it works until cancelled. Positions follow the fills. Fails a test if two orders
 * ever work at the same time.
 */
class FakeBroker implements Broker {

    /** 17 digits like a paper account, but nobody's number. */
    static final String INVENTED = "1".repeat(13) + "2121";

    String account = INVENTED;
    String accountsJson = "{\"items\":[{\"account\":\"" + INVENTED + "\",\"capability\":\"RegTMargin\","
            + "\"status\":\"Funded\",\"accountType\":\"PAPER\"}]}";
    Spot spot;
    List<Double> closes = new ArrayList<>();
    List<LocalDate> expirations = new ArrayList<>();
    final Map<LocalDate, List<OptionQuote>> chains = new HashMap<>();
    /** Per-symbol chains, spots and closes when a test trades several symbols (else the single ones above). */
    final Map<String, Map<LocalDate, List<OptionQuote>>> chainsBy = new HashMap<>();
    final Map<String, Spot> spots = new HashMap<>();
    /** strike -> lowest price a BUY fills at (absent: never fills). */
    final Map<BigDecimal, Double> fillBuyAt = new HashMap<>();
    /** strike -> highest price a SELL fills at. */
    final Map<BigDecimal, Double> fillSellAt = new HashMap<>();
    final Map<String, Long> positions = new HashMap<>();
    final List<String> orders = new ArrayList<>();
    boolean cancelIgnored;
    /** What Tiger reports on a filled order; null while it hasn't worked it out. */
    Double commission = 0.65;
    long shares;
    /** Which account answers come back incomplete: "options", "shares", "events". */
    final java.util.Set<String> incomplete = new java.util.HashSet<>();
    final List<String> events = new ArrayList<>();
    /** Order id -> what Tiger answers instead, for settlement tests. */
    final Map<Long, OrderState> answers = new HashMap<>();
    final Map<LocalDate, Double> closeOn = new HashMap<>();
    RuntimeException closesError;

    private final Map<Long, OrderState> states = new HashMap<>();
    private long nextId = 1000;
    private int working;

    @Override public String account() { return account; }
    @Override public String accountsJson() { return accountsJson; }
    @Override public void grabQuotes() { }
    @Override public Spot spot(String underlying) { return spots.getOrDefault(underlying, spot); }
    @Override public List<LocalDate> expirations(String underlying) { return expirations; }

    /** False: like a real market, some option's price changes between two looks. */
    boolean frozen;
    private int looks;

    /**
     * The test's puts. Calls are added when a test gives none, priced so the options imply the stock price, and a far
     * away put ticks on every look unless {@link #frozen}. The deltas tests write are ignored by the bot, like Tiger's.
     */
    @Override
    public List<OptionQuote> chain(String underlying, LocalDate expiry) {
        List<OptionQuote> given = chainsBy.getOrDefault(underlying, chains).getOrDefault(expiry, List.of());
        List<OptionQuote> out = new ArrayList<>(given);
        if (!given.isEmpty() && given.stream().noneMatch(q -> "CALL".equals(q.right()))) {
            double price = spot(underlying).price();
            for (OptionQuote p : given) {
                if (!p.hasMarket()) continue;
                double call = (p.bid() + p.ask()) / 2 + price - p.strike().doubleValue();
                if (call > 0.02) out.add(new OptionQuote(expiry, p.strike(), "CALL", call - 0.01, call + 0.01, null));
            }
        }
        if (!given.isEmpty()) out.add(put(expiry, 1, 0.01, !frozen && looks++ % 2 == 0 ? 0.03 : 0.02, 0));
        return out;
    }

    @Override
    public List<Double> dailyCloses(String underlying, int days, LocalDate today) {
        if (closesError != null) throw closesError;
        return closes;
    }

    final List<DayClose> dated = new ArrayList<>();
    int datedAsked;

    @Override
    public List<DayClose> closesFrom(String underlying, LocalDate from, LocalDate today) {
        datedAsked++;
        if (closesError != null) throw closesError;
        return dated.stream().filter(c -> !c.day().isBefore(from) && c.day().isBefore(today)).toList();
    }

    @Override
    public long placeLimit(Put put, boolean buy, int qty, double limit) {
        if (working > 0) throw new AssertionError("a second order while one is still working");
        long id = nextId++;
        orders.add((put.underlying().equals("SPY") ? "" : put.underlying() + " ") + (buy ? "BUY " : "SELL ")
                + Position.plain(put.strike()) + " @" + String.format("%.2f", limit));
        Double threshold = (buy ? fillBuyAt : fillSellAt).get(put.strike());
        boolean fills = threshold != null && (buy ? limit >= threshold - 1e-9 : limit <= threshold + 1e-9);
        if (fills) {
            String key = put.underlying() + " " + put.expiry() + " " + Position.plain(put.strike());
            positions.merge(key, buy ? (long) qty : -qty, Long::sum);
            states.put(id, new OrderState(id, "Filled", qty, limit, commission, null));
        } else {
            working++;
            states.put(id, new OrderState(id, "Submitted", 0, null, null, null));
        }
        return id;
    }

    @Override
    public OrderState order(long id) {
        return answers.getOrDefault(id, states.get(id));
    }

    /** Tiger works out the commission of every filled order later. */
    void commissionsArrive(Double amount) {
        commission = amount;
        states.replaceAll((id, s) -> s.filled() > 0 ? new OrderState(id, s.status(), s.filled(), s.avgPrice(), amount, s.reason()) : s);
    }

    void expire(LocalDate expiry) {
        positions.keySet().removeIf(k -> k.contains(" " + expiry + " "));
    }

    @Override
    public java.util.Optional<List<OptionPosition>> confirmedOptionPositions(String underlying) {
        return incomplete.contains("options") ? java.util.Optional.empty() : java.util.Optional.of(optionPositions(underlying));
    }

    @Override
    public java.util.OptionalLong confirmedShares(String underlying) {
        return incomplete.contains("shares") ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(shares);
    }

    @Override
    public java.util.Optional<List<String>> settlementEvents(String underlying, LocalDate from, LocalDate today) {
        return incomplete.contains("events") ? java.util.Optional.empty() : java.util.Optional.of(events);
    }

    @Override
    public java.util.OptionalDouble closeOn(String underlying, LocalDate day) {
        return closeOn.containsKey(day) ? java.util.OptionalDouble.of(closeOn.get(day)) : java.util.OptionalDouble.empty();
    }

    @Override
    public void cancel(long id) {
        if (cancelIgnored) return;
        OrderState s = states.get(id);
        if (!s.done()) {
            working--;
            states.put(id, new OrderState(id, "Cancelled", 0, null, null, null));
        }
    }

    @Override
    public List<OptionPosition> optionPositions(String underlying) {
        List<OptionPosition> out = new ArrayList<>();
        positions.forEach((k, v) -> {
            String[] f = k.split(" ");
            if (f[0].equals(underlying)) out.add(new OptionPosition(LocalDate.parse(f[1]), new BigDecimal(f[2]), "PUT", v));
        });
        return out;
    }

    static OptionQuote put(LocalDate expiry, double strike, double bid, double ask, double delta) {
        return new OptionQuote(expiry, BigDecimal.valueOf(strike), "PUT", bid, ask, delta);
    }

    static Spot spotAt(double price, Instant time) {
        return new Spot(price, time, false);
    }

    static Spot spotAt(double price, Instant time, double open) {
        return new Spot(price, time, true, open);
    }
}
