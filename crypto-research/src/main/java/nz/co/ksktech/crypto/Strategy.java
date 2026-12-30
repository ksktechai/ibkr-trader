package nz.co.ksktech.crypto;

/** The three registered ideas (docs/CRYPTO-C1-TEST.md). There is no fourth. */
public enum Strategy {
    C1("following the trend", Rule.C1), C2("breakout", Rule.C2), C3("return to the average", Rule.C3);

    public final String title;
    public final Rule rule;

    Strategy(String title, Rule rule) { this.title = title; this.rule = rule; }
}
