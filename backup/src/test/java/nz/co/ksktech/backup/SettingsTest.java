package nz.co.ksktech.backup;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The app starts with the settings file as it is, and without any key. */
@QuarkusTest
class SettingsTest {
    @Inject
    Settings cfg;
    @Inject
    BackupJob job;

    @Test
    void defaults() {
        assertThat(job).isNotNull();
        assertThat(cfg.sources()).containsExactly("trader", "tiger-collector", "tiger-trader");
        assertThat(cfg.keep()).isEqualTo(14);
        assertThat(cfg.google().apiUrl()).isEqualTo("https://www.googleapis.com");
    }
}
