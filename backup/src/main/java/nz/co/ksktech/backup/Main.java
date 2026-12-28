package nz.co.ksktech.backup;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import io.quarkus.scheduler.Scheduled;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.time.Instant;

/** No argument: runs all the time and backs up once per trading day. "connect": the Google sign-in. "now": one backup. */
@QuarkusMain
public class Main implements QuarkusApplication {

    private static final Logger LOG = Logger.getLogger(Main.class);
    private static volatile boolean serving;

    private final BackupJob job;
    private final GoogleSignIn google;

    public Main(BackupJob job, GoogleSignIn google) {
        this.job = job;
        this.google = google;
    }

    @Override
    public int run(String... args) {
        String what = args.length == 0 ? "" : args[0];
        switch (what) {
            case "" -> {
                LOG.info("backup app started" + (google.connected() ? "" : ": NOT connected to Google yet (docs/BACKUP.md)"));
                serving = true;
                Quarkus.waitForExit();
                return 0;
            }
            case "connect" -> {
                try {
                    google.connect(url -> System.out.println("\nOpen this link in your browser:\n\n" + url + "\n"));
                    System.out.println("Connected to Google Drive. This app can only see files it makes itself.");
                    return 0;
                } catch (IOException e) {
                    System.out.println("NOT connected: " + e.getMessage());
                    return 1;
                }
            }
            case "now" -> {
                return job.now(Instant.now()) ? 0 : 1;
            }
            default -> {
                System.out.println("use: connect, now, or nothing");
                return 2;
            }
        }
    }

    @Scheduled(every = "1h", delayed = "20s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void hourly() {
        if (serving) job.ifDue(Instant.now());
    }
}
