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
}
