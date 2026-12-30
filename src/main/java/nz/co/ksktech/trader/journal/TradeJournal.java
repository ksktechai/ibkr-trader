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

    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(TradeJournal.class);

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
            repairLastLine();
            String line = json.writeValueAsString(e) + System.lineSeparator();
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                    StandardOpenOption.SYNC);
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot write journal " + file, ex);
        }
    }

    /**
     * Every event. A last line without a line end that can't be read is a write cut off by a crash or a full disk:
     * it is skipped (a cut-off order line means the order was never sent; a cut-off fill is found again in the
     * broker's records). Damage anywhere else is an error.
     */
    public synchronized List<JournalEvent> readAll() {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            List<String> lines = text.lines().toList();
            List<JournalEvent> out = new ArrayList<>();
            for (int k = 0; k < lines.size(); k++) {
                String line = lines.get(k);
                if (line.isBlank()) continue;
                boolean cutOff = k == lines.size() - 1 && !text.endsWith("\n");
                if (cutOff && !readable(line)) {
                    LOG.warnf("journal: ignoring a half-written last line (%d characters)", line.length());
                    continue;
                }
                out.add(json.readValue(line, JournalEvent.class));
            }
            return out;
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot read journal " + file, ex);
        }
    }

    private boolean readable(String line) {
        try {
            json.readValue(line, JournalEvent.class);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Before writing: if the file doesn't end in a line end, a new event would be glued to the last one and spoil
     * both. A complete last line gets its line end; a half one is moved to journal.jsonl.torn.
     */
    private void repairLastLine() throws IOException {
        if (!Files.exists(file) || Files.size(file) == 0) return;
        try (var f = new java.io.RandomAccessFile(file.toFile(), "rw")) {
            long end = f.length();
            f.seek(end - 1);
            if (f.read() == '\n') return;
            long start = end - 1;
            while (start > 0) {
                f.seek(start - 1);
                if (f.read() == '\n') break;
                start--;
            }
            byte[] tail = new byte[(int) (end - start)];
            f.seek(start);
            f.readFully(tail);
            String line = new String(tail, StandardCharsets.UTF_8);
            if (readable(line)) {
                f.seek(end);
                f.write('\n');
            } else {
                Files.writeString(file.resolveSibling(file.getFileName() + ".torn"), line + System.lineSeparator(),
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                f.setLength(start);
                LOG.warnf("journal: moved a half-written last line to %s.torn", file.getFileName());
            }
            f.getFD().sync();
        }
    }

    public int entriesOn(LocalDate day) {
        return (int) readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.ENTRY_SUBMITTED)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day))
                .count();
    }

    /** Entries that filled (fully or partly) on {@code day}. An order booked in two parts is one entry. */
    public int filledEntriesOn(LocalDate day) {
        java.util.Set<String> orders = new java.util.HashSet<>();
        int withoutNumber = 0;
        for (JournalEvent e : readAll()) {
            if (e.type() != JournalEvent.Type.ENTRY_FILLED || !e.time().atZone(zone).toLocalDate().equals(day)) continue;
            if (e.orderNumber() == null) withoutNumber++;
            else orders.add(e.symbol() + "|" + e.orderNumber());
        }
        return orders.size() + withoutNumber;
    }

    /** The bot's own estimate of the day's closed-trade P&amp;L after fees (EXITED events). */
    public BigDecimal realisedOn(LocalDate day) {
        return readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.EXITED && e.pnl() != null)
                .filter(e -> e.time().atZone(zone).toLocalDate().equals(day))
                .map(JournalEvent::pnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Corrections to the records; none if the file isn't there. */
    public Corrections corrections() {
        return Corrections.load(file.resolveSibling(Corrections.FILE));
    }

    /** Every event, with corrected day results. For reports; the engine works on {@link #readAll()}. */
    public List<JournalEvent> corrected() {
        return corrections().apply(readAll(), zone);
    }

    /**
     * Sum of DAY_SUMMARY P&amp;L in the ISO week containing {@code now}, for the weekly loss limit. A correction can only make a loss bigger here: writing
     * one can never give the bot more room to trade.
     */
    public BigDecimal weekRealised(Instant now) {
        LocalDate today = now.atZone(zone).toLocalDate();
        int week = today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        int year = today.get(IsoFields.WEEK_BASED_YEAR);
        Corrections c;
        try {
            c = corrections();
        } catch (RuntimeException e) {   // a report file must never stop the bot from selling or counting
            LOG.warnf("the weekly limit uses the recorded results only: %s", e.getMessage());
            c = Corrections.NONE;
        }
        Corrections corrections = c;
        return readAll().stream()
                .filter(e -> e.type() == JournalEvent.Type.DAY_SUMMARY && e.pnl() != null)
                .filter(e -> {
                    LocalDate d = e.time().atZone(zone).toLocalDate();
                    return d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) == week && d.get(IsoFields.WEEK_BASED_YEAR) == year;
                })
                .map(e -> e.pnl().min(corrections.result(e.time().atZone(zone).toLocalDate(), e.pnl())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
