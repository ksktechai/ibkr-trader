package nz.co.ksktech.cryptoforward;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JournalTest {
    @TempDir Path dir;

    static Event e(String key, double x) { return Event.of("2027-01-01T00:00:00Z", "TEST", new String[]{key}, "x", x); }

    @Test void theSameEventIsWrittenOnce() throws IOException {
        Path f = dir.resolve("j");
        try (Journal j = new Journal(f, true)) {
            assertThat(j.add(e("a", 0.1 + 0.2))).isTrue();
            assertThat(j.add(e("a", 5))).isFalse();
        }
        try (Journal j = new Journal(f, true)) {
            assertThat(j.add(e("a", 7))).isFalse();
            assertThat(j.get("TEST|a").number("x")).isEqualTo(0.1 + 0.2);   // to the last digit
        }
        assertThat(Files.readAllLines(f)).hasSize(1);
    }

    @Test void aTornLastLineIsSetAsideAndTheNextOneIsClean() throws IOException {
        Path f = dir.resolve("j");
        try (Journal j = new Journal(f, true)) { j.add(e("a", 1)); }
        Files.writeString(f, "{\"id\":\"TEST|b\",\"ty" + "x".repeat(500), StandardOpenOption.APPEND);   // longer than the next line
        try (Journal j = new Journal(f, true)) {
            assertThat(j.events()).hasSize(1);
            assertThat(Files.readString(dir.resolve(j.setAside()))).startsWith("{\"id\":\"TEST|b\"");
            assertThat(j.add(e("b", 2))).isTrue();
        }
        assertThat(Journal.readOnly(f)).hasSize(2);
    }

    @Test void damageAndContradictionsStopTheProgram() throws IOException {
        Path f = dir.resolve("j");
        Files.writeString(f, "not json\n");
        assertThatThrownBy(() -> new Journal(f, true)).isInstanceOf(IOException.class).hasMessageContaining("unreadable");
        try (Journal j = new Journal(dir.resolve("k"), true)) { j.add(e("a", 1)); }
        String line = Files.readString(dir.resolve("k"));
        Files.writeString(dir.resolve("k"), line + line);
        try (Journal j = new Journal(dir.resolve("k"), true)) { assertThat(j.events()).hasSize(1); }   // the same thing twice is harmless
        Files.writeString(dir.resolve("k"), line + line.replace("1.0", "2.0"));
        assertThatThrownBy(() -> new Journal(dir.resolve("k"), true)).hasMessageContaining("two different events");
    }

    @Test void onlyOneProgramAtATime() throws IOException {
        try (Journal j = new Journal(dir.resolve("j"), true)) {
            assertThatThrownBy(() -> new Journal(dir.resolve("j"), true)).hasMessageContaining("another program");
        }
    }
}
