package nz.co.ksktech.trader.safety;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Pause flag stored as a file, so a pause survives restarts. While paused the bot opens nothing new;
 * open positions keep their stop and target at the broker.
 */
public final class KillSwitch {

    private final Path flag;

    public KillSwitch(Path flag) {
        this.flag = flag;
    }

    public boolean isPaused() {
        return Files.exists(flag);
    }

    public Optional<String> reason() {
        try {
            return isPaused() ? Optional.of(Files.readString(flag, StandardCharsets.UTF_8).trim()) : Optional.empty();
        } catch (IOException e) {
            return Optional.of("paused (reason unreadable)");
        }
    }

    public void pause(String reason) {
        try {
            Files.createDirectories(flag.getParent());
            Files.writeString(flag, reason, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write pause flag " + flag, e);
        }
    }

    public void resume() {
        try {
            Files.deleteIfExists(flag);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot remove pause flag " + flag, e);
        }
    }
}
