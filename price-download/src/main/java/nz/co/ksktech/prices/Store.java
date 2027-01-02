package nz.co.ksktech.prices;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The price folder. A file is either complete or not there: written under another name first, read back, then renamed.
 * Every answer is kept as Massive sent it, one page a line, packed.
 */
final class Store {

    /** Only these are ever deleted by the delete command. */
    static final List<String> PRICE_FOLDERS = List.of("grouped", "splits", "tickers", "minutes", "details", "sec", "dividends");

    final Path root;

    Store(Path root) throws IOException {
        if (!Files.isDirectory(root)) throw new IllegalStateException("the price folder is missing: " + root);
        this.root = root.toRealPath();
        for (Path p = this.root; p != null; p = p.getParent()) {
            if (Files.exists(p.resolve(".git"))) throw new IllegalStateException("the price folder is inside a Git repository (" + p + "). Prices never go there");
        }
    }

    Path grouped(LocalDate day) {
        return root.resolve("grouped").resolve(day + ".json.gz");
    }

    Path splits(YearMonth m) {
        return root.resolve("splits").resolve(m + ".json.gz");
    }

    Path tickers(YearMonth m) {
        return root.resolve("tickers").resolve(m + ".json.gz");
    }

    Path minutes(YearMonth m, String ticker) {
        return root.resolve("minutes").resolve(m.toString()).resolve(fileName(ticker) + ".json.gz");
    }

    /** What a stock was on one day. */
    Path details(LocalDate day, String ticker) {
        return root.resolve("details").resolve(day.toString()).resolve(fileName(ticker) + ".json.gz");
    }

    Path delisted() {
        return root.resolve("tickers").resolve("delisted.json.gz");
    }

    Path dividends(YearMonth m) {
        return root.resolve("dividends").resolve(m + ".json.gz");
    }

    /** Share counts from a company's filings at the SEC. */
    Path sec(String cik) {
        return root.resolve("sec").resolve(cik + ".json.gz");
    }

    /** Small letters mean something ("BCpA" isn't "BCPA"), but a Mac's disk treats them as the same name. */
    static String fileName(String ticker) {
        StringBuilder sb = new StringBuilder();
        for (char c : ticker.toCharArray()) {
            if (c >= 'a' && c <= 'z') sb.append('_').append(c);
            else if (c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '.' && !sb.isEmpty()) sb.append(c);
            else sb.append('%').append(String.format("%04X", (int) c));
        }
        return sb.toString();
    }

    static String text(Path f) throws IOException {
        return Files.exists(f) ? Files.readString(f).strip() : "";
    }

    static void write(Path f, String text) throws IOException {
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        Files.writeString(tmp, text + "\n");
        Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static void save(Path f, List<JsonNode> pages) throws IOException {
        Files.createDirectories(f.getParent());
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(tmp))) {
            for (JsonNode p : pages) {
                out.write(Massive.JSON.writeValueAsBytes(p));
                out.write('\n');
            }
        }
        if (!load(tmp).equals(pages)) throw new IOException("the saved copy differs from the answer: " + f);
        Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static List<JsonNode> load(Path f) throws IOException {
        List<JsonNode> pages = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) pages.add(Massive.JSON.readTree(line));
        }
        return pages;
    }

    /** Pages of an answer that isn't complete yet, so a restart goes on with the next page. */
    static Path partial(Path f) {
        return f.resolveSibling(f.getFileName() + ".part");
    }

    /** One program at a time. Null: another one is running. */
    FileLock lock() throws IOException {
        FileChannel ch = FileChannel.open(root.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock l = ch.tryLock();
            if (l == null) ch.close();
            return l;
        } catch (OverlappingFileLockException e) {
            ch.close();
            return null;
        }
    }
}
