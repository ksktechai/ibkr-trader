# Strategy extensibility

The assessment and the minimal path are in [ARCHITECTURE-GAP-ANALYSIS.md](ARCHITECTURE-GAP-ANALYSIS.md#strategy-extensibility-the-minimal-path),
so they are kept in one place. In short:

1. **Now:** `BrokerGateway` split into market data and orders (change C), so shadow and research code cannot place
   an order: the compiler enforces it.
2. **When a daily strategy passes research:** a nightly shadow record with its own virtual portfolio and version
   stamp (the `ForwardRecord` pattern), no engine change.
3. **Only if a second intraday strategy passes:** a `Strategy` interface, a configured list of strategies with a
   mode each (DISABLED / SHADOW / PAPER, unknown ids rejected at startup, one PAPER at a time), and a strategy id on
   journal events. Open positions stay with the engine's bot-owned close-out, so a mode change can't abandon them.
