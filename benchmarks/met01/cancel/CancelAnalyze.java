import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Summarize the event-time boundaries in a cancellation recording. */
public class CancelAnalyze {
    public static void main(String[] args) throws Exception {
        var events = RecordingFile.readAllEvents(Path.of(args[0])).stream()
                .filter(CancelAnalyze::isRelevant)
                .map(CancelAnalyze::readEvent)
                .sorted(eventOrder())
                .toList();

        System.out.println(analyze(events));
    }

    private static Comparator<Event> eventOrder() {
        return Comparator.comparing(Event::time).thenComparingInt(CancelAnalyze::eventPriority);
    }

    private static int eventPriority(Event event) {
        if (event.type().equals("jdk.VirtualThreadStart")) {
            return 0;
        }

        if (event.label().equals("signalBegin")) {
            return 1;
        }

        if (event.label().equals("signalEnd")) {
            return 2;
        }

        if (event.type().equals("jdk.VirtualThreadEnd")) {
            return 3;
        }

        return 1;
    }

    private static boolean isRelevant(RecordedEvent event) {
        return switch (event.getEventType().getName()) {
            case "blaster.ProbePhase", "blaster.CancellationPhase",
                    "jdk.VirtualThreadStart", "jdk.VirtualThreadEnd" -> true;
            default -> false;
        };
    }

    private static Event readEvent(RecordedEvent event) {
        String type = event.getEventType().getName();
        var thread = event.getThread();

        if (thread == null) {
            throw new IllegalStateException("Missing event thread for " + type);
        }

        String label = type.startsWith("blaster.") ? event.getString("phase") : thread.getJavaName();

        return new Event(type, event.getStartTime(), thread.getJavaThreadId(), label);
    }

    static String analyze(List<Event> events) {
        var phases = new LinkedHashMap<String, Long>();
        var phaseTimes = new LinkedHashMap<String, Instant>();
        var lifetimes = new HashMap<Long, Lifetime>();
        var signals = new HashMap<Long, Signal>();

        for (var event : events) {
            switch (event.type()) {
                case "jdk.VirtualThreadStart" -> startThread(lifetimes, event);
                case "jdk.VirtualThreadEnd" -> endThread(lifetimes, event);
                case "blaster.ProbePhase", "blaster.CancellationPhase" ->
                    acceptPhase(phaseTimes, signals, event);
                default -> throw new IllegalStateException("Unexpected event " + event.type());
            }
        }

        for (String phase : List.of("stop", "stopReturn", "reserveBegin", "reserveEnd", "submitBegin",
                "submitEnd", "signalBegin", "signalEnd", "published", "release", "cleanup")) {
            requiredPhase(phaseTimes, phase);
        }

        Instant stop = requiredPhase(phaseTimes, "stop");
        Instant cleanup = requiredPhase(phaseTimes, "cleanup");
        require(!cleanup.isBefore(stop), "Cleanup precedes stop");

        for (var entry : lifetimes.entrySet()) {
            require(entry.getValue().end != null, "Missing virtual thread end: " + entry.getKey());
        }

        var calls = new ArrayList<Interval>();
        for (var entry : signals.entrySet()) {
            var lifetime = lifetimes.get(entry.getKey());
            var signal = entry.getValue();

            require(lifetime != null && signal.end != null, "Incomplete signal or thread: " + entry.getKey());
            require(!signal.begin.isBefore(lifetime.start) && !signal.end.isAfter(lifetime.end),
                    "Signal outside thread lifetime: " + entry.getKey());
            require(!signal.begin.isBefore(stop) && !signal.end.isAfter(cleanup),
                    "Signal outside stop and cleanup: " + entry.getKey());
            calls.add(new Interval(signal.begin, signal.end));
        }

        var users = lifetimes.values().stream()
                .filter(lifetime -> lifetime.name.startsWith("blaster-vu/") && !lifetime.end.isBefore(stop))
                .toList();
        require(!signals.isEmpty() && signals.size() == users.size(), "Incomplete delivery or VU events");

        for (var entry : phaseTimes.entrySet()) {
            require(!entry.getValue().isBefore(stop) && !entry.getValue().isAfter(cleanup),
                    "Phase outside stop and cleanup: " + entry.getKey());
            phases.put(entry.getKey(), elapsed(stop, entry.getValue()));
        }

        int helpers = peak(lifetimes, entry -> signals.containsKey(entry.getKey()), stop, cleanup);
        int auxiliary = peak(lifetimes, entry -> entry.getValue().name.isEmpty(), stop, cleanup);
        int deliveryPeak = peakIntervals(calls);
        Instant lastVu = users.stream().map(lifetime -> lifetime.end).max(Comparator.naturalOrder()).orElseThrow();

        return "helperVirtualThreadPeak=" + helpers + " auxiliaryPeak=" + auxiliary
                + " signalCallPeak=" + deliveryPeak + " signalEnds=" + signals.size()
                + " vuEnds=" + users.size() + " lastVuEndNs=" + elapsed(stop, lastVu) + " phasesNs=" + phases;
    }

    private static void startThread(Map<Long, Lifetime> lifetimes, Event event) {
        require(!lifetimes.containsKey(event.threadId()), "Duplicate virtual thread start: " + event.threadId());
        lifetimes.put(event.threadId(), new Lifetime(event.time(), event.label()));
    }

    private static void endThread(Map<Long, Lifetime> lifetimes, Event event) {
        var lifetime = lifetimes.get(event.threadId());

        require(lifetime != null, "Missing virtual thread start: " + event.threadId());
        require(lifetime.end == null, "Duplicate virtual thread end: " + event.threadId());
        require(!event.time().isBefore(lifetime.start), "Negative virtual thread lifetime: " + event.threadId());

        lifetime.end = event.time();
    }

    private static void acceptPhase(Map<String, Instant> phases, Map<Long, Signal> signals, Event event) {
        String phase = event.label();

        if (phase.equals("signalBegin")) {
            require(!signals.containsKey(event.threadId()), "Duplicate signal begin: " + event.threadId());
            signals.put(event.threadId(), new Signal(event.time()));
            phases.putIfAbsent(phase, event.time());
        } else if (phase.equals("signalEnd")) {
            var signal = signals.get(event.threadId());

            require(signal != null && signal.end == null, "Missing signal begin or duplicate end: " + event.threadId());
            require(!event.time().isBefore(signal.begin), "Negative signal duration: " + event.threadId());

            signal.end = event.time();
            phases.put(phase, event.time());
        } else {
            require(phases.putIfAbsent(phase, event.time()) == null, "Duplicate phase: " + phase);
        }
    }

    private static Instant requiredPhase(Map<String, Instant> phases, String name) {
        var time = phases.get(name);

        require(time != null, "Missing phase: " + name);

        return time;
    }

    // Restrict both peaks to the half-open interval [stop, cleanup). A thread
    // already alive at stop contributes until its end or the cleanup boundary.
    private static int peak(Map<Long, Lifetime> lifetimes, Predicate<Map.Entry<Long, Lifetime>> include,
            Instant stop, Instant cleanup) {
        var intervals = new ArrayList<Interval>();

        for (var entry : lifetimes.entrySet()) {
            if (include.test(entry)) {
                var lifetime = entry.getValue();
                Instant start = lifetime.start.isBefore(stop) ? stop : lifetime.start;
                Instant end = lifetime.end.isAfter(cleanup) ? cleanup : lifetime.end;

                if (start.isBefore(end)) {
                    intervals.add(new Interval(start, end));
                }
            }
        }

        return peakIntervals(intervals);
    }

    /** Count half-open intervals, grouping equal timestamps to avoid artificial overlap. */
    private static int peakIntervals(List<Interval> intervals) {
        var changes = new TreeMap<Instant, Integer>();

        for (var interval : intervals) {
            if (interval.start().isBefore(interval.end())) {
                changes.merge(interval.start(), 1, Integer::sum);
                changes.merge(interval.end(), -1, Integer::sum);
            }
        }

        int active = 0;
        int peak = 0;

        for (int change : changes.values()) {
            active += change;
            require(active >= 0, "Negative active interval count");
            peak = Math.max(peak, active);
        }

        require(active == 0, "Incomplete intervals");

        return peak;
    }

    private static long elapsed(Instant start, Instant end) {
        return Duration.between(start, end).toNanos();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    record Event(String type, Instant time, long threadId, String label) {}

    private record Interval(Instant start, Instant end) {}

    private static final class Lifetime {
        private final Instant start;
        private final String name;
        private Instant end;

        private Lifetime(Instant start, String name) {
            this.start = start;
            this.name = name;
        }
    }

    private static final class Signal {
        private final Instant begin;
        private Instant end;

        private Signal(Instant begin) {
            this.begin = begin;
        }
    }
}
