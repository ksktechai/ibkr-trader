package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.broker.QuoteProbe.Access;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** What IBKR's answers to a live-quote request mean for the read-only check. */
class QuoteProbeTest {

    private final QuoteProbe probe = new QuoteProbe();

    private Access verdict() {
        return probe.await(0, TimeUnit.MILLISECONDS).access();
    }

    @Test
    void liveTypeWithAPriceIsYes() {
        probe.dataType(1);
        probe.price(1, 687.10);
        assertThat(verdict()).isEqualTo(Access.YES);
    }

    @Test
    void lastLiveValuesWithTheMarketClosedAreYesToo() {
        probe.price(4, 687.10);
        probe.dataType(2);
        assertThat(probe.result().detail()).contains("market closed");
        assertThat(verdict()).isEqualTo(Access.YES);
    }

    @Test
    void liveTypeWithoutAPriceIsOnlyLikely() {
        probe.dataType(1);
        probe.price(1, -1);
        assertThat(verdict()).isEqualTo(Access.LIKELY);
    }

    @Test
    void delayedTypeOrDelayedTicksAreNeverYes() {
        probe.dataType(3);
        probe.price(68, 687.10);
        assertThat(verdict()).isEqualTo(Access.NO);
        QuoteProbe ticksOnly = new QuoteProbe();
        ticksOnly.price(68, 687.10);
        assertThat(ticksOnly.result().access()).isEqualTo(Access.UNKNOWN);
    }

    @Test
    void errorsAreSortedByMeaning() {
        for (int code : new int[]{354, 10089, 10167, 10168, 10186}) assertThat(afterError(code)).isEqualTo(Access.NO);
        assertThat(afterError(10197)).isEqualTo(Access.BLOCKED);
        assertThat(afterError(10090)).isEqualTo(Access.PARTLY);
        assertThat(afterError(200)).isEqualTo(Access.UNKNOWN);
    }

    @Test
    void anErrorWinsOverALiveMark() {
        probe.dataType(1);
        probe.error(10089, "needs a subscription");
        assertThat(verdict()).isEqualTo(Access.NO);
        assertThat(probe.result().detail()).isEqualTo("IB 10089: needs a subscription");
    }

    @Test
    void silenceIsUnknown() {
        assertThat(verdict()).isEqualTo(Access.UNKNOWN);
    }

    private static Access afterError(int code) {
        QuoteProbe p = new QuoteProbe();
        p.error(code, "x");
        return p.result().access();
    }
}
