package nz.co.ksktech.backup;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Packs a bot's data folder into one .tar.gz and reads it back completely. Never writes to the source. */
final class Archive {

    private Archive() {
    }

    /** Returns the number of files packed. A file that can't be read is an error, not left out quietly. */
    static int pack(Path source, Path target, Predicate<String> wanted) throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(source)) {
            files = walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> wanted.test(name(source, p))).sorted().toList();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
        int n = 0;
        try (var out = new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(target)), "UTF-8")) {
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            out.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            for (Path f : files) {
                byte[] content;
                long modified;
                try {
                    modified = Files.getLastModifiedTime(f).toMillis();
                    content = Files.readAllBytes(f);   // whole file first: the bot may be adding a line right now
                } catch (NoSuchFileException e) {
                    continue;                          // a temporary file the bot has just renamed
                }
                var entry = new TarArchiveEntry("data/" + name(source, f));
                entry.setSize(content.length);
                entry.setModTime(modified);
                out.putArchiveEntry(entry);
                out.write(content);
                out.closeArchiveEntry();
                n++;
            }
            out.finish();
        }
        return n;
    }

    private static String name(Path source, Path file) {
        return source.relativize(file).toString().replace('\\', '/');
    }

    /** Reads every byte back; throws if the file is cut off or damaged. */
    static int check(Path archive) throws IOException {
        int n = 0;
        try (var in = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archive)))) {
            for (TarArchiveEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (in.readAllBytes().length != e.getSize()) throw new IOException("cut off at " + e.getName());
                n++;
            }
        }
        return n;
    }
}
