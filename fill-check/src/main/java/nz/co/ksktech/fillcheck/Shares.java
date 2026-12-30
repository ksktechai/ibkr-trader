package nz.co.ksktech.fillcheck;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Did enough shares really trade for all the fills that point at them? Each traded share stands for one filled share at most, also when the seconds of two fills overlap
 * (third independent review, 29 December 2026). One pool for each stock and side, across trades and orders. A trade counts for a fill only if its second and its price fit.
 * If a group of fills that share trades can't all be served, none of the group counts: which of them the shares belong to can't be told.
 */
final class Shares {

    /** @param traded shares that fit this fill by second and price; others may point at the same ones. @param with how many fills share them, this one included. @param wanted by all of those */
    record Answer(boolean enough, long traded, int with, long wanted) { }

    private record Print(long second, double price) { }

    private Shares() { }

    /** @param trades the whole records around each fill; a fill without them isn't in the map */
    static Map<Fills.Part, Answer> of(Map<Fills.Part, Ticks.All<Ticks.Trade>> trades) {
        Map<String, List<Fills.Part>> pools = new TreeMap<>();
        for (Fills.Part p : trades.keySet()) pools.computeIfAbsent(p.first().contract() + " " + p.first().symbol() + " " + p.first().buy(), k -> new ArrayList<>()).add(p);
        Map<Fills.Part, Answer> out = new HashMap<>();
        for (List<Fills.Part> pool : pools.values()) {
            List<Map.Entry<Print, Long>> prints = List.copyOf(prints(pool, trades).entrySet());
            Set<Fills.Part> left = new HashSet<>(pool);
            while (!left.isEmpty()) {
                List<Fills.Part> group = group(left.iterator().next(), pool, prints);
                group.forEach(left::remove);
                boolean enough = served(group, prints);
                long wanted = group.stream().mapToLong(Fills.Part::shares).sum();
                for (Fills.Part p : group) out.put(p, new Answer(enough, prints.stream().filter(x -> fits(p, x.getKey())).mapToLong(Map.Entry::getValue).sum(), group.size(), wanted));
            }
        }
        return out;
    }

    /** What traded, second by second. Two downloads can hold the same second: only one of them is used, the one with fewer shares if they differ. */
    private static Map<Print, Long> prints(List<Fills.Part> pool, Map<Fills.Part, Ticks.All<Ticks.Trade>> trades) {
        Map<Long, Map<Print, Long>> bySecond = new TreeMap<>();
        for (Fills.Part p : pool) {
            Map<Long, Map<Print, Long>> mine = new HashMap<>();
            for (long s = second(p.first().at()) - Check.AROUND; s <= second(p.first().at()) + Check.AROUND; s++) mine.put(s, new HashMap<>());
            for (Ticks.Trade t : trades.get(p).ticks()) {
                Map<Print, Long> m = mine.get(second(t.at()));
                if (m != null && t.shares() >= 1) m.merge(new Print(second(t.at()), t.price()), (long) t.shares(), Long::sum);
            }
            mine.forEach((s, m) -> bySecond.merge(s, m, (a, b) -> sum(b.values()) < sum(a.values()) ? b : a));
        }
        Map<Print, Long> out = new HashMap<>();
        bySecond.values().forEach(out::putAll);
        return out;
    }

    static boolean near(Instant a, Instant b) { return Math.abs(second(a) - second(b)) <= Check.AROUND; }

    private static boolean fits(Fills.Part p, Print x) {
        double limit = p.first().price().doubleValue();
        return Math.abs(x.second() - second(p.first().at())) <= Check.AROUND && (p.first().buy() ? x.price() <= limit + 1e-9 : x.price() >= limit - 1e-9);
    }

    /** Every fill that is connected with this one through trades they could both use. */
    private static List<Fills.Part> group(Fills.Part start, List<Fills.Part> pool, List<Map.Entry<Print, Long>> prints) {
        List<Fills.Part> out = new ArrayList<>(List.of(start));
        for (int i = 0; i < out.size(); i++) {
            Fills.Part a = out.get(i);
            for (Fills.Part b : pool) if (!out.contains(b) && prints.stream().anyMatch(x -> fits(a, x.getKey()) && fits(b, x.getKey()))) out.add(b);
        }
        return out;
    }

    /** Can every filled share get a traded share of its own? Shares are handed out along paths, and handed on where another fill has a different one to use (maximum flow). */
    private static boolean served(List<Fills.Part> group, List<Map.Entry<Print, Long>> prints) {
        int n = group.size(), m = prints.size();
        long[][] given = new long[n][m];
        long[] left = prints.stream().mapToLong(Map.Entry::getValue).toArray();
        for (int p = 0; p < n; p++) {
            long need = group.get(p).shares();
            while (need > 0) {
                int[] from = new int[n], through = new int[m];                 // fill reached from which print; print reached from which fill
                Arrays.fill(from, -1);
                Arrays.fill(through, -1);
                ArrayDeque<Integer> next = new ArrayDeque<>(List.of(p));
                int end = -1;
                while (!next.isEmpty() && end < 0) {
                    int a = next.poll();
                    for (int x = 0; x < m && end < 0; x++) {
                        if (through[x] >= 0 || !fits(group.get(a), prints.get(x).getKey())) continue;
                        through[x] = a;
                        if (left[x] > 0) end = x;
                        else for (int b = 0; b < n; b++) if (b != p && from[b] < 0 && given[b][x] > 0) {
                            from[b] = x;
                            next.add(b);
                        }
                    }
                }
                if (end < 0) return false;
                long take = Math.min(need, left[end]);
                for (int x = end; ; x = from[through[x]]) {
                    if (through[x] == p) break;
                    take = Math.min(take, given[through[x]][from[through[x]]]);
                }
                left[end] -= take;
                for (int x = end; ; ) {
                    int a = through[x];
                    given[a][x] += take;
                    if (a == p) break;
                    given[a][from[a]] -= take;
                    x = from[a];
                }
                need -= take;
            }
        }
        return true;
    }

    private static long second(Instant i) { return i.getEpochSecond(); }

    private static long sum(Collection<Long> l) { return l.stream().mapToLong(Long::longValue).sum(); }
}
