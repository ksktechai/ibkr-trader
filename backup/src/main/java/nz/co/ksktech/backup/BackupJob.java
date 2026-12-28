package nz.co.ksktech.backup;

import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** One backup: pack, read back, upload, compare, into one folder per trading day, and only then put copies beyond the newest few in the bin. */
@ApplicationScoped
public class BackupJob {

    private static final Logger LOG = Logger.getLogger(BackupJob.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").withZone(Days.NEW_YORK);

    private final Settings cfg;
    private final GoogleSignIn google;
    private final Drive drive;
    private final Telegram telegram;

    public BackupJob(Settings cfg, GoogleSignIn google, Drive drive, Telegram telegram) {
        if (cfg.keep() < 1) throw new IllegalArgumentException("BACKUP_KEEP must be at least 1");
        this.cfg = cfg;
        this.google = google;
        this.drive = drive;
        this.telegram = telegram;
    }

    /** Hourly: backs up the last finished trading day if that hasn't been done. Says so once; a failure once a day. */
    public synchronized void ifDue(Instant now) {
        LocalDate day = Days.finished(now).orElse(null);
        if (day == null) return;
        List<String> todo = cfg.sources().stream().filter(s -> !day.toString().equals(read("done-" + s))).toList();
        if (!todo.isEmpty()) run(todo, now, day);
    }

    /** By hand: everything, now, whatever was done before. */
    public synchronized boolean now(Instant now) {
        return run(cfg.sources(), now, null);
    }

    private boolean run(List<String> sources, Instant now, LocalDate day) {
        String label = day == null ? "now" : day.toString();
        List<String> good = new ArrayList<>();
        List<String> bad = new ArrayList<>();
        try {
            String token = google.accessToken();
            String root = drive.folder(token);
            String folderName = day == null ? now.atZone(Days.NEW_YORK).toLocalDate().toString() : day.toString();
            String folder = drive.dayFolder(token, root, folderName);
            List<String> saved = new ArrayList<>();
            for (String s : sources) {
                try {
                    good.add(one(token, folder, s, now, saved));
                    if (day != null) write("done-" + s, day.toString());
                } catch (IOException | RuntimeException e) {
                    bad.add(s + ": " + text(e));
                }
            }
            if (!saved.isEmpty()) tidy(token, root, folderName, folder, saved);
        } catch (IOException | RuntimeException e) {
            bad.add(text(e));
        }
        good.forEach(LOG::info);
        bad.forEach(LOG::warn);
        if (bad.isEmpty()) {
            telegram.send("Backup to Google Drive (" + label + ") saved: " + String.join("; ", good));
            return true;
        }
        if (day == null || !label.equals(read("failed"))) {
            telegram.send("BACKUP FAILED (" + label + ")" + (day == null ? "" : ", trying again every hour") + ": "
                    + String.join("; ", bad));
            if (day != null) write("failed", label);
        }
        return false;
    }

    private String one(String token, String folder, String source, Instant now, List<String> saved) throws IOException {
        Path from = cfg.sourceDir().resolve(source);
        if (!Files.isDirectory(from)) throw new IOException("its data folder isn't there");
        Files.createDirectories(cfg.dataDir());
        Path tmp = Files.createTempFile(cfg.dataDir(), "backup", ".tar.gz");
        try {
            String only = cfg.only().get(source);
            int n = Archive.pack(from, tmp, f -> only == null || f.matches(only));
            if (n == 0 && !cfg.required().contains(source)) return source + ": empty, skipped";
            if (n == 0) throw new IOException("its data folder is empty");
            if (Archive.check(tmp) != n) throw new IOException("the packed copy is incomplete");
            drive.upload(token, folder, source + "-" + STAMP.format(now) + ".tar.gz", tmp, md5(tmp));
            saved.add(source);
            return "%s: %d files, %s".formatted(source, n, size(Files.size(tmp)));
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Copies lying loose from before there were day folders are moved into theirs. Then, per bot with a good new copy, those
     * beyond the newest few go to the bin, and so does a day's folder with nothing left in it. Only files and folders
     * this app named. A problem here is no failed backup.
     */
    private void tidy(String token, String root, String today, String todaysFolder, List<String> saved) {
        try {
            Map<String, String> days = new TreeMap<>();
            List<Drive.Item> loose = new ArrayList<>();
            for (Drive.Item f : drive.inside(token, root)) {
                if (f.isFolder() && f.name().matches(DAY)) days.putIfAbsent(f.name(), f.id());
                else if (!f.isFolder() && cfg.sources().stream().anyMatch(s -> copyOf(s, f))) loose.add(f);
            }
            days.put(today, todaysFolder);
            for (Drive.Item f : loose) {
                String day = f.name().replaceAll(".*-(" + DAY + ")-\\d{4}\\.tar\\.gz", "$1");
                if (!days.containsKey(day)) days.put(day, drive.dayFolder(token, root, day));
                drive.move(token, f.id(), root, days.get(day));
            }
            if (!loose.isEmpty()) LOG.infof("%d copies moved into the folder of their day", loose.size());

            Map<String, List<Drive.Item>> inDay = new TreeMap<>();
            for (var d : days.entrySet()) inDay.put(d.getKey(), new ArrayList<>(drive.inside(token, d.getValue())));
            for (String source : saved) {
                var old = inDay.values().stream().flatMap(List::stream).filter(f -> !f.isFolder() && copyOf(source, f))
                        .sorted(Comparator.comparing(Drive.Item::name).reversed()).skip(cfg.keep()).toList();
                for (Drive.Item f : old) {
                    drive.bin(token, f.id());
                    inDay.values().forEach(l -> l.remove(f));
                }
            }
            for (var d : inDay.entrySet()) {
                if (d.getValue().isEmpty() && !d.getKey().equals(today)) drive.bin(token, days.get(d.getKey()));
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("old copies were not tidied up: " + text(e));
        }
    }

    private static final String DAY = "\\d{4}-\\d\\d-\\d\\d";

    private static boolean copyOf(String source, Drive.Item f) {
        return f.name().matches(java.util.regex.Pattern.quote(source) + "-" + DAY + "-\\d{4}\\.tar\\.gz");
    }

    private static String text(Exception e) {
        if (e instanceof java.nio.file.AccessDeniedException) return "not allowed to read " + e.getMessage();
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static String size(long bytes) {
        return bytes < 1_000_000 ? Math.max(1, bytes / 1000) + " KB" : bytes / 1_000_000 + " MB";
    }

    /** Google reports MD5; it is used to spot a damaged copy, not for security. */
    static String md5(Path file) throws IOException {
        try {
            MessageDigest d = MessageDigest.getInstance("MD5");
            try (var in = new DigestInputStream(Files.newInputStream(file), d)) {
                in.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String read(String name) {
        try {
            return Files.readString(cfg.dataDir().resolve(name)).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private void write(String name, String value) {
        try {
            Files.writeString(cfg.dataDir().resolve(name), value);
        } catch (IOException e) {
            LOG.warn("could not note " + name + ": " + text(e));
        }
    }
}
