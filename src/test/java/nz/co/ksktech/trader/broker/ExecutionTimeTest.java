package nz.co.ksktech.trader.broker;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ExecutionTimeTest {

    @Test
    void readsTheZoneIbkrNames() {
        Instant t = Instant.parse("2026-12-24T15:05:15Z");
        assertThat(ExecutionTime.parse("20261224 10:05:15 US/Eastern")).isEqualTo(t);
        assertThat(ExecutionTime.parse("20261224  10:05:15 America/New_York")).isEqualTo(t);
        assertThat(ExecutionTime.parse("20261224 20:35:15 Asia/Kolkata")).isEqualTo(t);
        assertThat(ExecutionTime.parse("20261224-15:05:15")).isEqualTo(t);
    }

    @Test
    void neverGuesses() {
        assertThat(ExecutionTime.parse("20261224 10:05:15")).isNull();
        assertThat(ExecutionTime.parse("20261224 10:05:15 Nowhere/Land")).isNull();
        assertThat(ExecutionTime.parse("soon")).isNull();
        assertThat(ExecutionTime.parse(null)).isNull();
    }
}
