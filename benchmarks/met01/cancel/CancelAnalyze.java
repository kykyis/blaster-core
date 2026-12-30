import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Summarize the event-time boundaries in a cancellation recording. */
public class CancelAnalyze {
    public static void main(String[] args) throws Exception {
        var events = RecordingFile.readAllEvents(Path.of(args[0]));
        events.sort(Comparator.comparing(RecordedEvent::getStartTime));

        var helperIds = findHelpers(events);
        var summary = new Summary(helperIds);
        for (var event : events) {
            summary.accept(event);
        }

        summary.print();
    }

    private static Set<Long> findHelpers(List<RecordedEvent> events) {
        var helperIds = new HashSet<Long>();

        for (var event : events) {
            if (event.getEventType().getName().equals("blaster.CancellationPhase")
                    && event.getString("phase").equals("signalBegin")) {
                helperIds.add(event.getThread().getJavaThreadId());
            }
        }

        return helperIds;
    }

    private static final class Summary {
        private final Set<Long> helperIds;
        private final Map<String, Long> phases = new LinkedHashMap<>();
        private Instant stop;
        private Instant lastVu;
        private int auxiliary;
        private int auxiliaryPeak;
        private int helpers;
        private int helperPeak;
        private int deliveries;
        private int deliveryPeak;
        private int signalEnds;
        private int vuEnds;

        private Summary(Set<Long> helperIds) {
            this.helperIds = helperIds;
        }

        private void accept(RecordedEvent event) {
            String type = event.getEventType().getName();

            if (type.equals("blaster.ProbePhase") || type.equals("blaster.CancellationPhase")) {
                acceptPhase(event);
            } else if (type.equals("jdk.VirtualThreadStart") || type.equals("jdk.VirtualThreadEnd")) {
                acceptThread(event, type.endsWith("Start"));
            }
        }

        private void acceptPhase(RecordedEvent event) {
            String phase = event.getString("phase");

            if (phase.equals("stop")) {
                stop = event.getStartTime();
            }
            if (stop == null) {
                return;
            }

            long offset = elapsed(stop, event.getStartTime());
            if (phase.equals("signalBegin")) {
                deliveries++;
                deliveryPeak = Math.max(deliveryPeak, deliveries);
                phases.putIfAbsent(phase, offset);
            } else {
                if (phase.equals("signalEnd")) {
                    deliveries--;
                    signalEnds++;
                }
                phases.put(phase, offset);
            }
        }

        private void acceptThread(RecordedEvent event, boolean start) {
            var thread = event.getThread();
            if (thread == null || stop == null) {
                return;
            }

            String name = thread.getJavaName();
            if (helperIds.contains(thread.getJavaThreadId())) {
                helpers += start ? 1 : -1;
                helperPeak = Math.max(helperPeak, helpers);
            }
            if (name.isEmpty()) {
                auxiliary += start ? 1 : -1;
                auxiliaryPeak = Math.max(auxiliaryPeak, auxiliary);
            }
            if (name.startsWith("blaster-vu/") && !start) {
                vuEnds++;
                lastVu = event.getStartTime();
            }
        }

        private void print() {
            if (deliveries != 0 || helpers != 0 || signalEnds != vuEnds || helperIds.size() != signalEnds) {
                throw new IllegalStateException("Incomplete delivery or VU events");
            }

            System.out.printf("helperVirtualThreadPeak=%d auxiliaryPeak=%d signalCallPeak=%d signalEnds=%d vuEnds=%d lastVuEndNs=%s phasesNs=%s%n",
                    helperPeak, auxiliaryPeak, deliveryPeak, signalEnds, vuEnds,
                    lastVu == null ? "unknown" : elapsed(stop, lastVu), phases);
        }
    }

    private static long elapsed(Instant start, Instant end) {
        return Duration.between(start, end).toNanos();
    }
}
