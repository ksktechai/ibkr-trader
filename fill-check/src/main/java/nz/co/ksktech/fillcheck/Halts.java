package nz.co.ksktech.fillcheck;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Nasdaq's list of the trading halts that began on one day, of all US exchanges (its free feed). Read strictly: an answer that isn't whole is no answer, never "no halts". */
final class Halts {

    static final ZoneId NY = ZoneId.of("America/New_York");
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    /** @param until when trading went on; null: not told */
    record Halt(String symbol, String reason, Instant from, Instant until) {
        /** Whole seconds only, because the broker's times are: the seconds in which the halt began and ended count as well, though the order of things within them isn't known. */
        boolean covers(Instant second) { return !second.isBefore(whole(from)) && (until == null || !second.isAfter(whole(until))); }

        boolean onlyTheSameSecond(Instant second) { return second.equals(whole(from)) || until != null && second.equals(whole(until)); }

        private static Instant whole(Instant i) { return Instant.ofEpochSecond(i.getEpochSecond()); }
    }

    private Halts() { }

    static List<Halt> parse(String xml, LocalDate day) {
        try {
            var f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element channel = (Element) f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.strip().getBytes(StandardCharsets.UTF_8))).getElementsByTagName("channel").item(0);
            if (channel == null) throw new IllegalStateException("not the halt list");
            NodeList items = channel.getElementsByTagName("item");
            if (items.getLength() != Integer.parseInt(text(channel, "ndaq:numItems"))) throw new IllegalStateException("the halt list isn't whole");
            List<Halt> out = new ArrayList<>();
            for (int i = 0; i < items.getLength(); i++) {
                Element e = (Element) items.item(i);
                Instant from = at(text(e, "ndaq:HaltDate"), text(e, "ndaq:HaltTime")), until = at(text(e, "ndaq:ResumptionDate"), text(e, "ndaq:ResumptionTradeTime"));
                String symbol = text(e, "ndaq:IssueSymbol");
                if (from == null || symbol.isEmpty()) throw new IllegalStateException("a halt without a time or a name");
                if (!from.atZone(NY).toLocalDate().equals(day)) throw new IllegalStateException("a halt of another day");
                out.add(new Halt(symbol, text(e, "ndaq:ReasonCode"), from, until));
            }
            return out;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("the halt list can't be read: " + e.getClass().getSimpleName());
        }
    }

    private static String text(Element e, String tag) {
        var n = e.getElementsByTagName(tag);
        if (n.getLength() == 0) throw new IllegalStateException("the halt list has changed: no " + tag);
        return n.item(0).getTextContent().strip();
    }

    /** "09:35:47 .380", with any number of blanks in it. */
    private static Instant at(String date, String time) {
        String t = time.replaceAll("\\s+", "");
        return date.isEmpty() || t.isEmpty() ? null : LocalDate.parse(date, DATE).atTime(LocalTime.parse(t)).atZone(NY).toInstant();
    }
}
