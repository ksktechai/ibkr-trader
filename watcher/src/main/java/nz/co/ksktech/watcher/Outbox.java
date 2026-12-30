package nz.co.ksktech.watcher;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Messages wait here until they are really delivered. If Telegram can't be reached they stay, also over a restart, and are tried again after 1, 2, 5 and then every
 * 10 minutes; one that comes late says from when it is. A text that Telegram refuses for good goes to {@code refused.txt}, and a short notice takes its place.
 *
 * <p>{@link #failing}: nothing got through for 15 minutes, or a refusal hasn't been told yet. The watcher then stops saying "I'm here" to Healthchecks.io, which warns the
 * owner on its own way. The same goes for {@link #MOST} waiting messages: what then can't be kept is counted in a row of the waiting list itself, written in the same moment,
 * so that neither a restart nor a power cut can hide it. That row is told first. This state is kept over a restart too: restarting must not make a broken delivery look healthy.
 */
final class Outbox {

    enum Answer { SENT, TRY_AGAIN, REFUSED }

    interface Sender { Answer send(String text); }

    static final Duration LATE = Duration.ofMinutes(5), FAILING = Duration.ofMinutes(15);
    static final int MOST = 200;
    static final String NOTICE = "URGENT, Watcher: a message couldn't be delivered, Telegram refused it. It is kept in the watcher's storage: watcher/status.sh shows it.";
    /** The kind of the row that counts what couldn't be kept; its text is "all urgent". */
    private static final String OVERFLOW = "overflow";
    private static final int[] WAIT = {1, 2, 5, 10};

    private final Own own;
    private final Function<Instant, String> clock;
    private List<String[]> waiting;
    private int tries;
    private Instant next = Instant.EPOCH, firstFailure;
    private boolean refused;

    Outbox(Own own, Function<Instant, String> clock) throws IOException {
        this.own = own;
        this.clock = clock;
        waiting = new ArrayList<>(own.read("outbox.tsv"));
        for (String[] r : own.read("delivery.tsv")) {
            tries = Integer.parseInt(r[0]);
            next = Instant.parse(r[1]);
            firstFailure = r[2].isEmpty() ? null : Instant.parse(r[2]);
            refused = Boolean.parseBoolean(r[3]);
        }
    }

    private void saveState() throws IOException {
        own.write("delivery.tsv", List.<String[]>of(new String[]{"" + tries, next.toString(), firstFailure == null ? "" : firstFailure.toString(), "" + refused}));
    }

    /** Either all of them are written down, or it throws and nothing has changed. */
    void add(List<Alarms.Message> messages, Instant now) throws IOException {
        if (messages.isEmpty()) return;
        List<String[]> all = new ArrayList<>(waiting), dropped = new ArrayList<>();
        for (Alarms.Message m : messages) all.add(new String[]{now.toString(), m.urgent() ? "urgent" : "", m.text()});
        String[] full = overflow(all) ? all.removeFirst() : null;
        // The oldest that isn't urgent goes first, then the oldest. Never the notice of a refusal, and never a message of this very round: else telling again could overflow for ever.
        int old = all.size() - messages.size();
        while (all.size() > MOST && old > 0) {
            int i = 0;
            while (i < old && !all.get(i)[1].isEmpty()) i++;
            if (i == old) i = all.getFirst()[2].equals(NOTICE) ? 1 : 0;
            if (i >= old) break;
            dropped.add(all.remove(i));
            old--;
        }
        if (full != null || !dropped.isEmpty()) {
            String[] n = full == null ? new String[]{"0", "0"} : full[2].split(" ");
            all.addFirst(new String[]{full == null ? now.toString() : full[0], OVERFLOW, (Long.parseLong(n[0]) + dropped.size()) + " " + (Long.parseLong(n[1]) + dropped.stream().filter(d -> !d[1].isEmpty()).count())});
        }
        for (String[] d : dropped) own.append("log/dropped.txt", String.join(" ", d));
        own.write("outbox.tsv", all);
        waiting = all;
    }

    /** True if an overflow was told: what is still wrong should then be told again, because some of it may have been lost. */
    boolean send(Sender sender, Instant now) throws IOException {
        boolean overflowTold = false;
        if (now.isBefore(next)) return false;
        while (!waiting.isEmpty()) {
            // Everything from one moment goes in one message, up to Telegram's size.
            String when = waiting.getFirst()[0];
            StringBuilder text = new StringBuilder();
            boolean full = overflow(waiting);
            int n = 0;
            if (full) {
                String[] c = waiting.getFirst()[2].split(" ");
                text.append("URGENT, Watcher: too many messages were waiting. ").append(c[0]).append(" of them couldn't be kept, ").append(c[1])
                        .append(" urgent. They are written down in the watcher's storage (watcher/status.sh). What is still wrong is told again now.");
                n = 1;
            } else while (n < waiting.size() && waiting.get(n)[0].equals(when) && (n == 0 || !waiting.getFirst()[2].equals(NOTICE)) && (n == 0 || text.length() + waiting.get(n)[2].length() < 3500)) {
                text.append(n == 0 ? "" : "\n\n").append(waiting.get(n++)[2]);
            }
            if (text.length() > 3800) text.setLength(3800);
            Instant from = Instant.parse(when);
            if (Duration.between(from, now).compareTo(LATE) > 0) text.insert(0, "[late, from " + clock.apply(from) + "]\n");
            Answer a = sender.send(text.toString());
            boolean notice = full || waiting.getFirst()[2].equals(NOTICE);
            if (a == Answer.TRY_AGAIN || a == Answer.REFUSED && notice) {
                if (firstFailure == null) firstFailure = now;
                next = now.plus(Duration.ofMinutes(WAIT[Math.min(tries++, WAIT.length - 1)]));
                saveState();
                return overflowTold;
            }
            List<String[]> rest = new ArrayList<>(waiting.subList(n, waiting.size()));
            if (a == Answer.REFUSED) {
                own.append("refused.txt", now + " " + text);
                refused = true;
                saveState();
                rest.addFirst(new String[]{now.toString(), "urgent", NOTICE});
                own.write("outbox.tsv", rest);
                waiting = rest;
                continue;
            }
            own.write("outbox.tsv", rest);
            waiting = rest;
            tries = 0;
            next = Instant.EPOCH;
            firstFailure = null;
            if (full) overflowTold = true;
            else if (notice) refused = false;
            saveState();
            try {
                own.append("log/sent.txt", now + " " + text);
            } catch (IOException e) {
                // delivered is what counts
            }
        }
        return overflowTold;
    }

    private static boolean overflow(List<String[]> rows) { return !rows.isEmpty() && rows.getFirst()[1].equals(OVERFLOW); }

    boolean failing(Instant now) { return refused || overflow(waiting) || firstFailure != null && !now.isBefore(firstFailure.plus(FAILING)); }

    int waiting() { return waiting.size(); }
}
