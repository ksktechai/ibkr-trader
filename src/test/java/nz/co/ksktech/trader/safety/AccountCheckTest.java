package nz.co.ksktech.trader.safety;

import nz.co.ksktech.trader.config.TraderConfig.Mode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AccountCheckTest {

    @Test
    void paperTakesTheOnePaperAccount() {
        var r = AccountCheck.check(Mode.PAPER, List.of("DU1234567"), Optional.empty());
        assertThat(r.ok()).isTrue();
        assertThat(r.account()).isEqualTo("DU1234567");
    }

    @Test
    void failsClosed() {
        assertThat(AccountCheck.check(Mode.PAPER, List.of(), Optional.empty()).problem()).contains("no account");
        assertThat(AccountCheck.check(Mode.PAPER, List.of("U1234567"), Optional.empty()).problem())
                .contains("live account ID");
        assertThat(AccountCheck.check(Mode.PAPER, List.of("DU1", "DU2"), Optional.empty()).problem())
                .contains("several accounts");
        assertThat(AccountCheck.check(Mode.PAPER, List.of("DU1234567"), Optional.of(List.of("DU7654321"))).problem())
                .contains("none of IBKR's accounts");
        assertThat(AccountCheck.check(Mode.LIVE, List.of("DU1234567"), Optional.of(List.of("DU1234567"))).problem())
                .contains("paper account ID");
        assertThat(AccountCheck.check(Mode.LIVE, List.of("U1234567"), Optional.empty()).problem())
                .contains("needs the live account ID");
    }

    @Test
    void liveOnlyWithAnExplicitAllowList() {
        var r = AccountCheck.check(Mode.LIVE, List.of("U1234567", "U7654321"), Optional.of(List.of("U7654321")));
        assertThat(r.ok()).isTrue();
        assertThat(r.account()).isEqualTo("U7654321");
    }

    @Test
    void accountIdsAreMaskedInMessages() {
        assertThat(AccountCheck.check(Mode.PAPER, List.of("U1234567"), Optional.empty()).problem())
                .doesNotContain("U1234567").contains("U1***67");
    }
}
