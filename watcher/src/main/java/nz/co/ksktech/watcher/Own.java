package nz.co.ksktech.watcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** The watcher's own small storage: the only place it ever writes to. */
final class Own {

    private final Path dir;

    Own(Path dir) throws IOException { this.dir = Files.createDirectories(dir); }

    List<String[]> read(String name) throws IOException {
        Path f = dir.resolve(name);
        List<String[]> out = new ArrayList<>();
        if (Files.exists(f)) for (String l : Files.readAllLines(f)) if (!l.isBlank()) out.add(l.split("\t", -1));
        return out;
    }

    /** All or nothing: a power cut leaves the old file. */
    void write(String name, List<String[]> rows) throws IOException {
        StringBuilder s = new StringBuilder();
        for (String[] r : rows) s.append(String.join("\t", List.of(r).stream().map(x -> x.replaceAll("[\t\r\n]+", " ")).toList())).append('\n');
        Path tmp = dir.resolve(name + ".tmp");
        Files.writeString(tmp, s);
        Files.move(tmp, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    void append(String name, String line) throws IOException {
        Path f = dir.resolve(name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, line.replaceAll("[\r\n]+", " / ") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    Path path(String name) { return dir.resolve(name); }
}
