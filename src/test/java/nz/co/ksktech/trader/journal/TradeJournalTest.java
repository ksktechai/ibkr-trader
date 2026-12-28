package nz.co.ksktech.trader.journal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class TradeJournalTest {

    @Test
    void countsSurviveRestartAndWeekBoundaries(@TempDir Path dir) {
        Path file = dir.resolve("journal.jsonl");
        TradeJournal j = new TradeJournal(file, ET);
        LocalDate mon = LocalDate.of(2026, 12, 14);
        j.record(new JournalEvent(at(mon, 9, 50), JournalEvent.Type.ENTRY_SUBMITTED, "SOXL", 15L,
                new BigDecimal("31.24"), new BigDecimal("30.40"), new BigDecimal("32.92"), null, "x"));
        j.record(new JournalEvent(at(mon, 16, 10), JournalEvent.Type.DAY_SUMMARY, null, null, null, null, null,
                new BigDecimal("-14.60"), "entries 1"));
        j.record(new JournalEvent(at(mon.minusDays(3), 16, 10), JournalEvent.Type.DAY_SUMMARY, null, null, null, null,
                null, new BigDecimal("-30"), "last week"));

        TradeJournal reopened = new TradeJournal(file, ET);
        assertThat(reopened.entriesOn(mon)).isEqualTo(1);
        assertThat(reopened.entriesOn(mon.plusDays(1))).isZero();
        assertThat(reopened.weekRealised(at(DAY, 12, 0))).isEqualByComparingTo("-14.60");
    }

    @Test
    void unwritableDataFolderIsRefused(@TempDir Path dir) throws Exception {
        Path notAFolder = dir.resolve("data");
        java.nio.file.Files.writeString(notAFolder, "a file where the folder should be");
        TradeJournal j = new TradeJournal(notAFolder.resolve("journal.jsonl"), ET);
        org.assertj.core.api.Assertions.assertThatThrownBy(j::verifyWritable)
                .hasMessageContaining("data folder is not writable");
    }

    @Test
    void writableFolderPasses(@TempDir Path dir) {
        new TradeJournal(dir.resolve("data/journal.jsonl"), ET).verifyWritable();
    }

    /** Power cut in the middle of a write: the half line is dropped, everything before and after it is kept. */
    @Test
    void halfWrittenLastLineIsSetAside(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("journal.jsonl");
        TradeJournal j = new TradeJournal(file, ET);
        j.record(JournalEvent.of(at(DAY, 9, 50), JournalEvent.Type.PAUSED, "one"));
        java.nio.file.Files.writeString(file, "{\"time\":\"2026-12-1", java.nio.file.StandardOpenOption.APPEND);
        TradeJournal reopened = new TradeJournal(file, ET);
        assertThat(reopened.readAll()).extracting(JournalEvent::detail).containsExactly("one");
        reopened.record(JournalEvent.of(at(DAY, 9, 51), JournalEvent.Type.RESUMED, "two"));
        assertThat(new TradeJournal(file, ET).readAll()).extracting(JournalEvent::detail).containsExactly("one", "two");
        assertThat(java.nio.file.Files.readString(dir.resolve("journal.jsonl.torn"))).contains("2026-12-1");
    }

    /** The whole line made it to disk but not its line end: it counts, and the next one starts on its own line. */
    @Test
    void completeLastLineWithoutLineEndIsKept(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("journal.jsonl");
        new TradeJournal(file, ET).record(JournalEvent.of(at(DAY, 9, 50), JournalEvent.Type.PAUSED, "one"));
        java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file).stripTrailing());
        TradeJournal reopened = new TradeJournal(file, ET);
        reopened.record(JournalEvent.of(at(DAY, 9, 51), JournalEvent.Type.RESUMED, "two"));
        assertThat(reopened.readAll()).extracting(JournalEvent::detail).containsExactly("one", "two");
    }

    /** Damage in the middle of the file is not a torn write: stay loud. */
    @Test
    void damageInTheMiddleIsAnError(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("journal.jsonl");
        java.nio.file.Files.writeString(file, "{broken\n{\"time\":\"2026-12-18T14:50:00Z\",\"type\":\"PAUSED\"}\n");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TradeJournal(file, ET).readAll())
                .hasMessageContaining("cannot read journal");
    }
}
