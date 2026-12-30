package nz.co.ksktech.fillcheck;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/** docs/FILL-CHECK.md. {@code run}: for ever, once every weekday evening. {@code now}: once. Reads and reports; it can't trade. */
public final class Main {

    static final LocalTime FROM = LocalTime.of(18, 20), LAST = LocalTime.of(22, 30);
    static final int TRIES = 3;

    public static void main(String[] a) throws Exception {
        if (a.length == 1 && a[0].equals("now")) {
            if (!Run.allowed(Instant.now())) {
                System.out.println("Not now: from 07:00 to 18:00 New York on weekdays the bot needs IBKR's limit for old prices itself.");
                System.exit(3);
            }
            System.out.println(once().text());
            System.exit(0);
        }
        LocalDate doneFor = null;
        int tries = 0;
        System.out.println("fill check started, runs weekdays at 18:20 New York");
        while (true) {
            var t = Instant.now().atZone(Halts.NY);
            LocalDate day = t.toLocalDate();
            if (day.getDayOfWeek().getValue() <= 5 && !day.equals(doneFor) && !t.toLocalTime().isBefore(FROM.plusMinutes(30L * tries)) && t.toLocalTime().isBefore(LAST)) {
                try {
                    var r = once();
                    System.out.println(r.text());
                    tries = r.problems().isEmpty() ? TRIES : tries + 1;
                } catch (Exception e) {
                    if (e instanceof InterruptedException) throw e;
                    System.out.println("failed: " + e.getClass().getSimpleName());
                    tries++;
                }
                if (tries >= TRIES) { doneFor = day; tries = 0; }
            }
            Thread.sleep(60_000);
        }
    }

    private static Run.Outcome once() throws Exception {
        return Run.once(Path.of("/source/trader/journal.jsonl"), new Store(Path.of("/own")), () -> new Gateway("ib-gateway", 4004, 12_000), new Nasdaq()::halts, Instant::now, d -> Thread.sleep(d));
    }
}
