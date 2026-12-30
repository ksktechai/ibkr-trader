package nz.co.ksktech.cryptoforward;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One event per line, forced to disk before it counts. Only one program at a time can hold it. */
public final class Journal implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;
    private final FileChannel channel;
    private final FileLock lock;
    private final boolean force;
    private final Map<String, Event> byId = new LinkedHashMap<>();
    private String setAside;

    public Journal(Path file, boolean force) throws IOException {
        this.file = file;
        this.force = force;
        Files.createDirectories(file.toAbsolutePath().getParent());
        channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock l;
        try {
            l = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            l = null;
        }
        if (l == null) { channel.close(); throw new IOException("another program is using this journal"); }
        lock = l;
        try {
            load();
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    private void load() throws IOException {
        byte[] all = Files.readAllBytes(file);
        int end = all.length;
        while (end > 0 && all[end - 1] != '\n') end--;
        if (end < all.length) {   // the power went while a line was written: keep the piece, but not in the journal
            setAside = file.getFileName() + ".torn-" + all.length;
            Files.write(file.resolveSibling(setAside), java.util.Arrays.copyOfRange(all, end, all.length));
            channel.truncate(end);
            channel.force(true);
        }
        for (String line : read(new String(all, 0, end, StandardCharsets.UTF_8))) {
            Event e = parse(line);
            Event before = byId.putIfAbsent(e.id(), e);
            if (before != null && !before.data().equals(e.data())) throw new IOException("the journal has two different events " + e.id());
        }
        channel.position(end);
    }

    private static List<String> read(String text) { return text.lines().filter(l -> !l.isBlank()).toList(); }

    static Event parse(String line) throws IOException {
        try {
            Event e = JSON.readValue(line, Event.class);
            if (e.id() == null || e.type() == null || e.data() == null) throw new IOException("incomplete");
            return e;
        } catch (IOException e) {
            throw new IOException("unreadable line in the journal: " + line.substring(0, Math.min(80, line.length())));
        }
    }

    public static List<Event> readOnly(Path file) throws IOException {
        List<Event> out = new ArrayList<>();
        for (String l : read(Files.readString(file))) out.add(parse(l));
        return out;
    }

    /** Writes the event unless it is there already. True: it is new. */
    public boolean add(Event e) throws IOException {
        if (byId.containsKey(e.id())) return false;
        ByteBuffer b = ByteBuffer.wrap((JSON.writeValueAsString(e) + "\n").getBytes(StandardCharsets.UTF_8));
        while (b.hasRemaining()) channel.write(b);
        if (force) channel.force(false);
        byId.put(e.id(), e);
        return true;
    }

    public Event get(String id) { return byId.get(id); }

    public List<Event> events() { return List.copyOf(byId.values()); }

    public String setAside() { return setAside; }

    @Override public void close() throws IOException { lock.release(); channel.close(); }
}
