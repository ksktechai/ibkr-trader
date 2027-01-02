package nz.co.ksktech.trader.journal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class ExitDecisionTest {

    private static JournalEvent event(JournalEvent.Type type, String detail) {
        return new JournalEvent(at(DAY, 9, 40), type, "DFLI", 187L, null, null, null, null, detail);
    }

    @Test
    void readsBackWhatItWrote() {
        for (boolean stopFailed : new boolean[]{true, false}) {
            ExitDecision d = new ExitDecision("DFLI", 187, 200, stopFailed, at(DAY, 9, 35));
            assertThat(ExitDecision.latest(List.of(d.event()), "DFLI")).isEqualTo(d);
            assertThat(ExitDecision.latest(List.of(d.event()), "RGP")).isNull();
            assertThat(d.others()).isEqualTo(13);
        }
    }

    @Test
    void aNewPurchaseEndsIt() {
        JournalEvent d = new ExitDecision("DFLI", 187, 187, true, at(DAY, 9, 35)).event();
        assertThat(ExitDecision.latest(List.of(d, event(JournalEvent.Type.ENTRY_SUBMITTED, "corr y")), "DFLI")).isNull();
        assertThat(ExitDecision.latest(List.of(d, event(JournalEvent.Type.ENTRY_FILLED, "order 20")), "DFLI")).isNull();
        assertThat(ExitDecision.latest(List.of(d, event(JournalEvent.Type.EXITED, "stop-loss order 12")), "DFLI")).isNotNull();
    }

    @Test
    void otherErrorsAreNotDecisions() {
        assertThat(ExitDecision.latest(List.of(event(JournalEvent.Type.ERROR, "flatten: EXIT DECIDED"),
                event(JournalEvent.Type.ERROR, null)), "DFLI")).isNull();
    }
}
