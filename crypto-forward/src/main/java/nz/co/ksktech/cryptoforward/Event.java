package nz.co.ksktech.cryptoforward;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** One line of the journal. The id says what it is about, so the same thing can't be written twice. */
public record Event(String id, String type, String recorded, Map<String, Object> data) {

    public static Event of(String recorded, String type, String[] key, Object... data) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < data.length; i += 2) if (data[i + 1] != null) m.put((String) data[i], data[i + 1]);
        return new Event(type + "|" + String.join("|", key), type, recorded, m);
    }

    public String text(String k) { Object o = data.get(k); return o == null ? null : o.toString(); }

    public double number(String k) {
        Object o = data.get(k);
        if (!(o instanceof Number n)) throw new IllegalStateException(id + ": no figure " + k);
        return n.doubleValue();
    }

    public boolean yes(String k) { return Boolean.TRUE.equals(data.get(k)); }

    public LocalDate day() { return LocalDate.parse(text("day")); }

    public int coin() { return Settings.COINS.indexOf(text("coin")); }

    public Settings.Venue venue() { return Settings.Venue.valueOf(text("venue")); }
}
