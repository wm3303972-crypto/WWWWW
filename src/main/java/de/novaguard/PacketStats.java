package de.novaguard;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Zählt die Pakete eines Spielers pro Sekunde. */
public final class PacketStats {

    private final Map<String, Integer> counts = new HashMap<>();
    private long windowStart;
    private int total;
    private int busySeconds;
    private volatile Map<String, Integer> lastCounts = Map.of();
    private volatile int lastRate;

    /**
     * @return true, wenn gerade eine Sekunde zu Ende ging und schon mehrere Sekunden
     *         hintereinander zu viele Pakete kamen
     */
    public boolean add(String packet, long now, int limit, int seconds) {
        boolean alarm = false;
        if (windowStart == 0) {
            windowStart = now;
        } else if (now - windowStart >= 1000) {
            lastRate = (int) (total * 1000L / (now - windowStart));
            lastCounts = Map.copyOf(counts);
            busySeconds = lastRate > limit ? busySeconds + 1 : 0;
            if (busySeconds >= seconds) {
                alarm = true;
                busySeconds = 0;
            }
            counts.clear();
            total = 0;
            windowStart = now;
        }
        total++;
        counts.merge(packet, 1, Integer::sum);
        return alarm;
    }

    /** Pakete in der laufenden Sekunde. */
    public int current() {
        return total;
    }

    public int lastRate() {
        return lastRate;
    }

    /** Die häufigsten Pakete der letzten Sekunde, z.B. "Swing 20x, MovePlayer 20x". */
    public String top(int amount) {
        List<Map.Entry<String, Integer>> entries = lastCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(amount)
                .toList();
        return entries.stream()
                .map(entry -> entry.getKey() + " " + entry.getValue() + "x")
                .collect(Collectors.joining(", "));
    }
}
