package nz.co.ksktech.trader.broker;

/**
 * Everything the live bot asks of a broker: the read-only {@link MarketData} plus the trading {@link OrderGateway}.
 * Implementations: SimulatedBroker (dry run, tests) and IbkrBrokerGateway. Only the live engine and the connection
 * check use this type; anything that must never trade (research, backtests, shadow records) takes MarketData.
 */
public interface BrokerGateway extends MarketData, OrderGateway {
}
