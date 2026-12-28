package nz.co.ksktech.trader.risk;

import java.util.List;

public record RiskDecision(boolean approved, List<String> rejections) {

    public static RiskDecision approve() {
        return new RiskDecision(true, List.of());
    }

    public static RiskDecision reject(List<String> reasons) {
        return new RiskDecision(false, List.copyOf(reasons));
    }
}
