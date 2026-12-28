package nz.co.ksktech.trader.broker;

import nz.co.ksktech.trader.backtest.BacktestRunner;
import nz.co.ksktech.trader.research.ResearchRunner;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Keeps the market-data / orders split honest: shadow and research code must not be able to trade. */
class GatewaySplitTest {

    private static Set<String> names(Class<?> c) {
        return Arrays.stream(c.getMethods()).map(Method::getName).collect(Collectors.toSet());
    }

    @Test
    void marketDataHasNoWayToTrade() {
        assertThat(names(MarketData.class)).doesNotContainAnyElementsOf(names(OrderGateway.class));
        assertThat(names(MarketData.class).stream().filter(n -> !n.equals("sessionClose")))
                .noneMatch(n -> n.matches("(?i).*(order|place|cancel|close|account|position|listener).*"));
    }

    @Test
    void brokerGatewayIsExactlyBothHalves() {
        assertThat(BrokerGateway.class.getInterfaces()).containsExactlyInAnyOrder(MarketData.class, OrderGateway.class);
        assertThat(BrokerGateway.class.getDeclaredMethods()).isEmpty();
    }

    @Test
    void researchAndBacktestsOnlyReceiveMarketData() {
        int checked = 0;
        for (Method m : ResearchRunner.class.getDeclaredMethods()) {
            if (m.getName().equals("run") || m.getName().equals("runEtf")) {
                assertThat(m.getParameterTypes()).as(m.getName()).containsExactly(MarketData.class);
                checked++;
            }
        }
        assertThat(checked).isEqualTo(2);
        for (Method m : BacktestRunner.class.getDeclaredMethods()) {
            for (Class<?> p : m.getParameterTypes()) {
                assertThat(p).as("BacktestRunner." + m.getName()).isNotEqualTo(BrokerGateway.class).isNotEqualTo(OrderGateway.class);
            }
        }
    }
}
