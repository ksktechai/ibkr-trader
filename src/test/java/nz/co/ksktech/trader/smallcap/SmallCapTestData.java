package nz.co.ksktech.trader.smallcap;

import nz.co.ksktech.trader.broker.ScanHit;
import nz.co.ksktech.trader.broker.sim.SimulatedBroker;
import nz.co.ksktech.trader.core.Instrument;

import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;

/** Lets tests in other packages put a stock with a buy signal at 09:32 in front of the scanner. */
public final class SmallCapTestData {

    private SmallCapTestData() {
    }

    public static Instrument offerBreakout(SimulatedBroker broker) {
        broker.setDaily(SmallCapFixture.GAPR, List.of(bar(at(DAY.minusDays(1), 9, 30), "4.80", "5.10", "4.70", "5.00", 900_000)));
        broker.setExtended(SmallCapFixture.GAPR, DAY, SmallCapFixture.breakout());
        broker.setScan(List.of(new ScanHit(SmallCapFixture.GAPR, 0)));
        return SmallCapFixture.GAPR;
    }
}
