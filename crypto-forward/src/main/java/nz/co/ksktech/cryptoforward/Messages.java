package nz.co.ksktech.cryptoforward;

import nz.co.ksktech.crypto.Registered;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.List;

/**
 * Prepares the Telegram texts and puts them into files. There is no code here that could send them: delivery is a later step with the owner's
 * yes.
 */
public final class Messages {

    private final Path folder;

    public Messages(Path folder) { this.folder = folder; }

    /** Called for every new event, after it is in the journal. */
    public void event(Event e) {
        if (e.type().equals("ALERT")) put("alerts.txt", e.recorded() + " C2 SIMULATION, CHECK: " + e.text("text"), true);
    }

    static String summary(Ledger ledger, List<Event> all, LocalDate day) {
        StringBuilder s = new StringBuilder("C2 simulation, " + day + " (no real orders)\n");
        for (Book b : ledger.books.values()) {
            if (b.share != Registered.JUDGED_SHARE || b.model.stress != 1 || b.model == Settings.Model.PAST_DOUBLED) continue;
            Event d = all.stream().filter(e -> e.id().equals("DAY|" + b.id + "|" + day)).findFirst().orElse(null);
            if (d == null) continue;
            s.append(String.format("%s, %s: %.2f %s, %.0f%% in coins%n", b.venue, Report.title(b.model), d.number("equity"), b.venue.money, 100 * d.number("shareInCoins")));
        }
        for (Event e : all) {
            String book = e.text("book");
            if (book == null || !book.endsWith(Settings.shareName(Registered.JUDGED_SHARE)) || e.text("day") == null || !e.day().equals(day)) continue;
            if (e.type().equals("FILL")) s.append(String.format("%s %s %s at %.2f%n", book, e.text("side").equals("BUY") ? "bought" : "sold", e.text("coin"), e.number("paid")));
            if (e.type().equals("MISS")) s.append(String.format("%s %s: order missed, %s%n", book, e.text("coin"), e.text("reason")));
        }
        return s.toString();
    }

    public void day(Ledger ledger, List<Event> all, LocalDate day) { put("summary-" + day + ".txt", summary(ledger, all, day), false); }

    private void put(String file, String text, boolean more) {
        try {
            Files.createDirectories(folder);
            if (!more && Files.exists(folder.resolve(file))) return;
            Files.writeString(folder.resolve(file), "PREVIEW, NOT SENT\n" + text + "\n", StandardOpenOption.CREATE, more ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
