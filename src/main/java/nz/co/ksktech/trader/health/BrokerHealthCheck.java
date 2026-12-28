package nz.co.ksktech.trader.health;

import jakarta.enterprise.context.ApplicationScoped;
import nz.co.ksktech.trader.engine.TradingEngine;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;

@Readiness
@ApplicationScoped
public class BrokerHealthCheck implements HealthCheck {

    private final TradingEngine engine;

    public BrokerHealthCheck(TradingEngine engine) {
        this.engine = engine;
    }

    @Override
    public HealthCheckResponse call() {
        return HealthCheckResponse.named("broker").status(engine.brokerConnected()).build();
    }
}
