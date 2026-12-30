package nz.co.ksktech.crypto;

import java.time.LocalDate;
import java.util.List;

/** The fixed settings of docs/CRYPTO-C1-TEST.md. Registered on 28 December 2026 before any price: never change them after a result. */
public final class Registered {

    public static final int AVERAGE_DAYS = 100;
    public static final int MAX_MISSING_IN_AVERAGE = 2;
    /** C2, breakout. */
    public static final int HIGH_DAYS = 20, LOW_DAYS = 10;
    /** C3, return to the average. The swing is that of all 20 closes (divided by 20), fixed on 29 December 2026 before C3 saw a price. */
    public static final int RETURN_DAYS = 20, TIME_LIMIT_DAYS = 20;
    public static final double DEVIATIONS = 2;
    public static final LocalDate START = LocalDate.of(2018, 1, 1);
    public static final LocalDate END = LocalDate.of(2026, 9, 30);
    /** First day whose close the first decision uses. */
    public static final LocalDate DATA_START = START.minusDays(AVERAGE_DAYS);
    public static final int FIRST_FILL_HOUR = 1;

    public static final double CAPITAL = 1000;
    public static final List<Double> SHARES = List.of(0.15, 0.25, 0.50, 1.00);
    public static final double JUDGED_SHARE = 0.15;
    public static final double MIN_ORDER = 10;
    public static final double COIN_STEP = 1e-6;

    public static final Costs MAIN = new Costs("main: Tiger 0.10% + gap 0.05%", 0.0010, 0.0005, 0);
    public static final Costs DOUBLED = new Costs("doubled: 0.20% + 0.10%", 0.0020, 0.0010, 0);
    public static final List<Costs> SENSITIVITY = List.of(MAIN, DOUBLED,
            new Costs("Tiger 0.10% + gap 0.02%", 0.0010, 0.0002, 0),
            new Costs("Tiger 0.10% + gap 0.10%", 0.0010, 0.0010, 0),
            new Costs("Tiger 0.10% + gap 0.25%", 0.0010, 0.0025, 0),
            new Costs("Tiger 0.10% + gap 0.50%", 0.0010, 0.0050, 0),
            new Costs("Tiger 0.10%, at least USD 1 + gap 0.05%", 0.0010, 0.0005, 1),
            new Costs("Tiger 0.10%, at least USD 2 + gap 0.05%", 0.0010, 0.0005, 2),
            new Costs("Kraken waiting 0.40% + gap 0.05%", 0.0040, 0.0005, 0),
            new Costs("Kraken immediate 0.80% + gap 0.05%", 0.0080, 0.0005, 0));

    public static final double MAX_FALL = 0.15;
    public static final int MIN_YEARS_AHEAD = 5;
    public static final double COST_WARNING = 0.03;

    public static final int BLOCK_DAYS = 60;
    public static final int DRAWS = 10_000;
    public static final long SEED = 20261228L;
    /** 2.5% shared by the three planned ideas C1, C2 and C3. */
    public static final double LEVEL = 0.025 / 3;
    public static final double LEVEL_SINGLE = 0.025;

    public static final int MAX_MISSING_DAYS = 10;
    public static final double CLOSE_TOLERANCE = 0.001;
    public static final int MAX_CLOSE_DIFFERENCES = 5;
    public static final double JUMP = 0.40;

    public record Period(String name, LocalDate from, LocalDate to) {}

    public static final Period WHOLE = new Period("whole run", START, END);
    public static final Period DEVELOPMENT = new Period("2018-2022 development", START, LocalDate.of(2022, 12, 31));
    public static final Period LATER = new Period("2023-Sep 2026 later", LocalDate.of(2023, 1, 1), END);
    public static final List<Period> PERIODS = List.of(WHOLE, DEVELOPMENT, LATER,
            new Period("2023-2024 validation", LocalDate.of(2023, 1, 1), LocalDate.of(2024, 12, 31)),
            new Period("2025-Sep 2026 check", LocalDate.of(2025, 1, 1), END));

    private Registered() {}
}
