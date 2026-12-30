package nz.co.ksktech.watcher;

import java.time.Duration;

/**
 * What one check says now. BAD and OK describe something that lasts; EVENT is something that happened once, and its id is never told twice. NOT_NOW: outside
 * the hours in which it is expected.
 *
 * @param area ibkr, tiger, collector, c2 or watcher: what a quiet time can be set for
 * @param hold how long it must last before it is told
 */
public record Finding(String id, String area, State state, boolean urgent, Duration hold, String text) {

    public enum State { BAD, OK, NOT_NOW, EVENT }

    static Finding notNow(String id, String area) { return new Finding(id, area, State.NOT_NOW, false, Duration.ZERO, ""); }

    static Finding event(String id, String area, String text) { return new Finding(id, area, State.EVENT, false, Duration.ZERO, text); }

    static Finding of(String id, String area, boolean bad, boolean urgent, int holdMinutes, String text) {
        return new Finding(id, area, bad ? State.BAD : State.OK, urgent, Duration.ofMinutes(holdMinutes), text);
    }
}
