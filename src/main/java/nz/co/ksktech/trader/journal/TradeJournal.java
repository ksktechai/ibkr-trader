package nz.co.ksktech.trader.journal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;

/**
 * Append-only JSONL journal. It is the bot's memory across restarts: trades today and this week's realised P&amp;L
 * are read back from it, so a restart cannot reset the daily or weekly limits.
 */
public final class TradeJournal {

    private final Path file;
    private final ZoneId zone;
    private final ObjectMapper json = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public TradeJournal(Path file, ZoneId zone) {
        this.file = file;
        this.zone = zone;
    }

    /**
     * Fails fast if the journal cannot be written. Without a working journal the daily trade limit cannot be
     * enforced after a restart, so the bot must not run at all.
     */
    public synchronized void verifyWritable() {
        try {
            Files.createDirectories(file.getParent());
            Path probe = file.resolveSibling(".write-test");
            Files.writeString(probe, "ok", StandardCharsets.UTF_8);
            Files.delete(probe);
            if (Files.exists(file) && !Files.isWritable(file)) {
                throw new IOException("journal file is read-only");
            }
        } catch (IOException ex) {
            throw new IllegalStateException("data folder is not writable: " + file.getParent()
                    + " (" + ex.getMessage() + "). Fix the volume/permissions before starting.", ex);
        }
    }

    public synchronized void record(JournalEvent e) {
        try {
            Files.createDirectories(file.getParent());
            String line = json.writeValueAsString(e) + System.lineSeparator();
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                    StandardOpenOption.SYNC);
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot write journal " + file, ex);
        }
    }

    public synchronized List<JournalEvent> readAll() {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            List<JournalEvent> out = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(json.readValue(line, JournalEvent.class));
            }
            return out;
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot read journal " + file, ex);
        }
    }

    public int entriesOn(LocalDate day) {
        return (int) readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.ENTRY_SUBMITTED)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day))
                .count();
    }

    /** Entries that filled (fully or partly) on {@code day}. */
    public int filledEntriesOn(LocalDate day) {
        return (int) readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.ENTRY_FILLED)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day))
                .count();
    }

    /** The bot's own estimate of the day's closed-trade P&amp;L after fees (EXITED events). */
    public BigDecimal realisedOn(LocalDate day) {
        return readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.EXITED && e.pnl() != null)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day))
                .map(JournalEvent::pnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Sum of DAY_SUMMARY P&amp;L in the ISO week containing {@code now}. */
    public BigDecimal weekRealised(Instant now) {
        LocalDate today = now.atZone(zone).toLocalDate();
        int week = today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        int year = today.get(IsoFields.WEEK_BASED_YEAR);
        return readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.DAY_SUMMARY && e.pnl() != null)
                .filter(e -> {
                    LocalDate d = e.time().atZone(zone).toLocalDate();
                    return d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) == week && d.get(IsoFields.WEEK_BASED_YEAR) == year;
                })
                .map(JournalEvent::pnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
