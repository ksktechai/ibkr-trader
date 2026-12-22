package nz.co.ksktech.trader.safety;

import nz.co.ksktech.trader.TestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SafetyTest {

    @Test
    void paperOnPaperPortStarts() {
        assertThatCode(() -> ModeGuard.verify(TestSupport.config(), Map.of())).doesNotThrowAnyException();
        assertThatCode(() -> ModeGuard.verify(TestSupport.config("trader.gateway.port", "4004"), Map.of()))
                .doesNotThrowAnyException();
    }

    @Test
    void paperOnLivePortRefused() {
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.gateway.port", "4001"), Map.of()))
                .hasMessageContaining("not a paper port");
    }

    @Test
    void liveNeedsLivePortConfirmationAndRealBroker() {
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.mode", "LIVE", "trader.broker", "ibkr"),
                Map.of())).hasMessageContaining("not a live port");
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.mode", "LIVE", "trader.broker", "ibkr",
                "trader.gateway.port", "4001"), Map.of())).hasMessageContaining("TRADER_LIVE_CONFIRM");
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.mode", "LIVE",
                "trader.gateway.port", "4001"), Map.of("TRADER_LIVE_CONFIRM", "I_UNDERSTAND")))
                .hasMessageContaining("simulated broker");
        assertThatCode(() -> ModeGuard.verify(TestSupport.config("trader.mode", "LIVE", "trader.broker", "ibkr",
                "trader.gateway.port", "4001"), Map.of("TRADER_LIVE_CONFIRM", "I_UNDERSTAND")))
                .doesNotThrowAnyException();
    }

    @Test
    void nonUsListingRefused() {
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.instruments[0].currency", "CAD",
                "trader.instruments[0].primary-exchange", "TSE"), Map.of())).hasMessageContaining("US listing");
    }

    @Test
    void usStocksOnNasdaqAndNyseAreAllowed() {
        assertThatCode(() -> ModeGuard.verify(TestSupport.config(
                "trader.instruments[2].symbol", "NVDA", "trader.instruments[2].primary-exchange", "NASDAQ",
                "trader.instruments[2].currency", "USD", "trader.instruments[2].live", "false",
                "trader.instruments[3].symbol", "TSM", "trader.instruments[3].primary-exchange", "NYSE",
                "trader.instruments[3].currency", "USD", "trader.instruments[3].live", "false"), Map.of()))
                .doesNotThrowAnyException();
    }

    @Test
    void usExchangeInAnotherCurrencyOrForeignExchangeInUsdRefused() {
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.instruments[1].primary-exchange", "NASDAQ",
                "trader.instruments[1].currency", "CAD"), Map.of())).hasMessageContaining("US listing");
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.instruments[1].primary-exchange", "LSE"),
                Map.of())).hasMessageContaining("US listing");
    }

    @Test
    void refusesToStartWithNothingLive() {
        assertThatThrownBy(() -> ModeGuard.verify(TestSupport.config("trader.instruments[0].live", "false",
                "trader.instruments[1].live", "false"), Map.of())).hasMessageContaining("live: true");
    }

    @Test
    void pauseSurvivesANewInstance(@TempDir Path dir) {
        new KillSwitch(dir.resolve("PAUSED")).pause("testing");
        KillSwitch after = new KillSwitch(dir.resolve("PAUSED"));
        assertThat(after.isPaused()).isTrue();
        assertThat(after.reason()).contains("testing");
        after.resume();
        assertThat(after.isPaused()).isFalse();
    }
}
