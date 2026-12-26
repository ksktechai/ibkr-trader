package nz.co.ksktech.trader.past;

import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import nz.co.ksktech.trader.config.TraderConfig;

import java.io.IOException;
import java.util.Map;

/** The bot's own settings from application.yaml, as registered for the history test. Never from the environment: nothing can be tried out by accident. */
public final class RegisteredRules {

    private RegisteredRules() {
    }

    public static TraderConfig load() throws IOException {
        return new SmallRyeConfigBuilder().withMapping(TraderConfig.class).addDefaultInterceptors()
                .withSources(new YamlConfigSource(RegisteredRules.class.getResource("/application.yaml")),
                        new PropertiesConfigSource(Map.of("trader.strategy.kind", "smallcap"), "history test", 900))
                .build().getConfigMapping(TraderConfig.class);
    }
}
