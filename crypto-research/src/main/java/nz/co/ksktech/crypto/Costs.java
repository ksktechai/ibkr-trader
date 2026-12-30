package nz.co.ksktech.crypto;

/** What an order costs: a fee on its value (perhaps with a minimum) and half the gap between buying and selling price. */
public record Costs(String name, double fee, double gap, double minFee) {

    public double buyPrice(double price) { return price * (1 + gap); }

    public double sellPrice(double price) { return price * (1 - gap); }

    public double feeOn(double value) { return Math.max(value * fee, minFee); }

    /** The most coins that a sum of money buys, fee included, rounded down to the coin step. */
    public double coinsFor(double money, double price) {
        double value = Math.min(money / (1 + fee), money - minFee);
        if (value <= 0) return 0;
        return Math.floor(value / buyPrice(price) / Registered.COIN_STEP + 1e-9) * Registered.COIN_STEP;
    }
}
