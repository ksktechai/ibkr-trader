package nz.co.ksktech.tigertrader;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** "Nothing there" is only a fact when Tiger's answer is complete (review of f1f5326). Made-up answers. */
class AccountAnswerTest {

    private static final List<String> BROKEN = java.util.Arrays.asList(null, "", "  ", "null", "{}", "[1]", "[null]", "not json", "{\"items\":null}",
            "{\"items\":{}}", "{\"items\":[{}]}", "{\"items\":[{\"symbol\":\"SPY\"}]}", "{\"items\":[],\"nextPageToken\":\"more\"}", "{\"message\":\"busy\"}");

    @Test
    void brokenAnswersAreUnknownEverywhere() {
        for (String b : BROKEN) {
            assertThat(TigerApi.confirmedPositions(b, "SPY")).as("positions " + b).isEmpty();
            assertThat(TigerApi.confirmedShareCount(b, "SPY")).as("shares " + b).isEmpty();
            assertThat(TigerApi.parseEvents(b, "SPY")).as("orders " + b).isEmpty();
        }
    }

    @Test
    void anEmptyListIsConfirmed() {
        for (String e : List.of("{\"items\":[]}", "[]", "{\"items\":[],\"nextPageToken\":\"\"}")) {
            assertThat(TigerApi.confirmedPositions(e, "SPY")).hasValueSatisfying(l -> assertThat(l).isEmpty());
            assertThat(TigerApi.confirmedShareCount(e, "SPY")).hasValue(0);
            assertThat(TigerApi.parseEvents(e, "SPY")).hasValueSatisfying(l -> assertThat(l).isEmpty());
        }
    }

    @Test
    void positionsAndShares() {
        String put = "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"OPT\",\"identifier\":\"SPY   261222P00685000\",\"position\":1}]}";
        assertThat(TigerApi.confirmedPositions(put, "SPY").orElseThrow()).hasSize(1);
        assertThat(TigerApi.confirmedPositions(put.replace(",\"position\":1", ""), "SPY")).isEmpty();
        assertThat(TigerApi.confirmedPositions(put.replace("SPY   261222P00685000", "?"), "SPY")).isEmpty();
        String shares = "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"STK\",\"position\":-100},{\"symbol\":\"QQQ\",\"secType\":\"STK\",\"position\":5}]}";
        assertThat(TigerApi.confirmedShareCount(shares, "SPY")).hasValue(-100);
        assertThat(TigerApi.confirmedShareCount("{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"STK\",\"positionQty\":0.4}]}", "SPY")).hasValue(1);
        assertThat(TigerApi.confirmedShareCount("{\"items\":[{\"symbol\":\"SPY\",\"position\":0}]}", "SPY")).isEmpty();   // which type?
    }

    @Test
    void eventsBesidesOptionTrades() {
        String order = "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"OPT\",\"attrList\":[%s],\"liquidation\":%s}]}";
        assertThat(TigerApi.parseEvents(order.formatted("", "false"), "SPY").orElseThrow()).isEmpty();
        assertThat(TigerApi.parseEvents(order.formatted("\"EXPIRE\"", "false"), "SPY").orElseThrow()).isEmpty();
        assertThat(TigerApi.parseEvents(order.formatted("\"EXERCISE\"", "false"), "SPY").orElseThrow()).containsExactly("an exercise");
        assertThat(TigerApi.parseEvents(order.formatted("\"ASSIGNMENT\"", "false"), "SPY").orElseThrow()).containsExactly("an assignment");
        assertThat(TigerApi.parseEvents(order.formatted("", "true"), "SPY").orElseThrow()).containsExactly("a forced sale");
        assertThat(TigerApi.parseEvents("{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"STK\"}]}", "SPY").orElseThrow()).containsExactly("a trade in SPY shares");
        assertThat(TigerApi.parseEvents("{\"items\":[{\"symbol\":\"QQQ\",\"secType\":\"STK\"}]}", "SPY").orElseThrow()).isEmpty();
    }

    @Test
    void theLogNamesTheKindOfAnswerNotItsContent() {
        assertThat(TigerApi.shape(null)).isEqualTo("null");
        assertThat(TigerApi.shape("")).isEqualTo("blank");
        assertThat(TigerApi.shape("{\"account\":\"secret\",\"items\":[]}")).isEqualTo("object with [account, items]");
        assertThat(TigerApi.shape("<html>")).isEqualTo("not JSON");
    }

    private static String option(String fields) {
        return "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"OPT\"," + fields + "}]}";
    }

    private static final String OCC = "\"identifier\":\"SPY   261222P00685000\"", ONE = ",\"position\":1";

    private static void isThePut(String data) {
        assertThat(TigerApi.confirmedPositions(data, "SPY")).as(data).hasValueSatisfying(l -> {
            assertThat(l).hasSize(1);
            Broker.OptionPosition p = l.getFirst();
            assertThat(p.right()).isEqualTo("PUT");
            assertThat(p.expiry()).isEqualTo("2026-12-22");
            assertThat(p.strike()).isEqualByComparingTo("685");
            assertThat(p.qty()).isEqualTo(1);
        });
    }

    /** The review's payload: the right is only in the identifier. The put must never look absent. */
    @Test
    void theIdentifierFillsInWhatIsMissing() {
        String payload = option(OCC + ",\"expiry\":\"20261222\",\"strike\":685" + ONE);
        isThePut(payload);
        assertThat(TigerApi.parsePositions(payload, "SPY").getFirst().right()).isEqualTo("PUT");   // the monthly check reads it right too
        isThePut(option(OCC + ONE));
        isThePut(option("\"expiry\":\"2026-12-22\",\"strike\":\"685.0\",\"right\":\"P\"" + ONE));
        isThePut(option(OCC + ",\"right\":\"put\",\"position\":100,\"positionScale\":2,\"positionQty\":1.0"));
    }

    @Test
    void contradictionsAndGapsAreUnknown() {
        for (String fields : List.of(
                OCC + ",\"right\":\"CALL\"" + ONE,                                          // identifier says put
                OCC + ",\"strike\":690" + ONE, OCC + ",\"expiry\":\"20261223\"" + ONE,
                OCC + ",\"right\":\"PUTTABLE\"" + ONE, OCC + ",\"right\":\"\"" + ONE,        // not a right
                "\"expiry\":\"20261222\",\"strike\":685" + ONE,                             // no right anywhere
                "\"identifier\":\"QQQ   261222P00685000\"" + ONE,                            // another underlying
                "\"identifier\":\"SPY   261322P00685000\"" + ONE, "\"identifier\":\"SPY\"" + ONE,
                OCC, OCC + ",\"position\":\"1\"", OCC + ",\"position\":1,\"positionQty\":2",   // quantity missing, text, two answers
                OCC + ",\"position\":0.5", OCC + ",\"position\":1,\"positionScale\":-1")) {
            assertThat(TigerApi.confirmedPositions(option(fields), "SPY")).as(fields).isEmpty();
        }
        // one bad entry makes the whole list unreliable, even for another option
        String mixed = "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"OPT\"," + OCC + ONE + "},{\"symbol\":\"QQQ\",\"secType\":\"OPT\",\"position\":1}]}";
        assertThat(TigerApi.confirmedPositions(mixed, "SPY")).isEmpty();
    }

    @Test
    void shareQuantitiesMustAgreeToo() {
        String s = "{\"items\":[{\"symbol\":\"SPY\",\"secType\":\"STK\",\"position\":-100,\"positionQty\":%s}]}";
        assertThat(TigerApi.confirmedShareCount(s.formatted("-100.0"), "SPY")).hasValue(-100);
        assertThat(TigerApi.confirmedShareCount(s.formatted("0"), "SPY")).isEmpty();
    }
}
