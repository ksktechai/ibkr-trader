package nz.co.ksktech.trader;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The real application context starts with the simulated broker and the guards pass. */
@QuarkusTest
class AppStartupTest {

    @Inject
    TradingEngine engine;

    @Inject
    jakarta.enterprise.inject.Instance<nz.co.ksktech.trader.research.ResearchRunner> research;

    @Inject
    jakarta.enterprise.inject.Instance<nz.co.ksktech.trader.backtest.BacktestRunner> backtest;

    @Test
    void startsInPaperModeWithSimBroker() {
        assertThat(engine.status()).startsWith("mode PAPER | broker sim connected");
        assertThat(engine.brokerConnected()).isTrue();
    }

    /** RESEARCH=true and BACKTEST=true only work if Quarkus can build these components (it skips them silently). */
    @Test
    void researchAndBacktestRunnersAreWired() {
        assertThat(research.isResolvable()).isTrue();
        assertThat(backtest.isResolvable()).isTrue();
    }
}
