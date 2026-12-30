import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Summarize the event-time boundaries in a cancellation recording. */
public class CancelAnalyze {
    public static void main(String[] args) throws Exception {
        var events = RecordingFile.readAllEvents(Path.of(args[0]));
        events.sort(Comparator.comparing(RecordedEvent::getStartTime));

        var helperIds = new HashSet<Long>();

        for (var event : events) {
            if (event.getEventType().getName().equals("blaster.CancellationPhase")
                    && event.getString("phase").equals("signalBegin")) {
                helperIds.add(event.getThread().getJavaThreadId());
            }
        }

        Instant stop = null;
        Instant lastVu = null;
        int auxiliary = 0;
        int auxiliaryPeak = 0;
        int helpers = 0;
        int helperPeak = 0;
        int deliveries = 0;
        int deliveryPeak = 0;
        int signalEnds = 0;
        int vuEnds = 0;
        Map<String, Long> phases = new LinkedHashMap<>();

        for (var event : events) {
            String type = event.getEventType().getName();

            if (type.equals("blaster.ProbePhase") || type.equals("blaster.CancellationPhase")) {
                String phase = event.getString("phase");

                if (phase.equals("stop")) {
                    stop = event.getStartTime();
                }

                if (stop == null) {
                    continue;
                }

                if (phase.equals("signalBegin")) {
                    deliveries++;
                    deliveryPeak = Math.max(deliveryPeak, deliveries);
                    phases.putIfAbsent(phase, elapsed(stop, event.getStartTime()));
                } else if (phase.equals("signalEnd")) {
                    deliveries--;
                    signalEnds++;
                    phases.put(phase, elapsed(stop, event.getStartTime()));
                } else {
                    phases.put(phase, elapsed(stop, event.getStartTime()));
                }
            } else if (type.equals("jdk.VirtualThreadStart") || type.equals("jdk.VirtualThreadEnd")) {
                var thread = event.getThread();

                if (thread == null || stop == null) {
                    continue;
                }

                String name = thread.getJavaName();

                if (helperIds.contains(thread.getJavaThreadId())) {
                    if (type.endsWith("Start")) {
                        helpers++;
                        helperPeak = Math.max(helperPeak, helpers);
                    } else {
                        helpers--;
                    }
                }

                if (name.isEmpty()) {
                    if (type.endsWith("Start")) {
                        auxiliary++;
                        auxiliaryPeak = Math.max(auxiliaryPeak, auxiliary);
                    } else {
                        auxiliary--;
                    }
                }

                if (name.startsWith("blaster-vu/") && type.endsWith("End")) {
                    vuEnds++;
                    lastVu = event.getStartTime();
                }
            }
        }

        if (deliveries != 0 || helpers != 0 || signalEnds != vuEnds || helperIds.size() != signalEnds) {
            throw new IllegalStateException("Incomplete delivery or VU events");
        }

        System.out.printf("helperVirtualThreadPeak=%d auxiliaryPeak=%d signalCallPeak=%d signalEnds=%d vuEnds=%d lastVuEndNs=%s phasesNs=%s%n",
                helperPeak, auxiliaryPeak, deliveryPeak, signalEnds, vuEnds,
                lastVu == null ? "unknown" : elapsed(stop, lastVu), phases);
    }

    private static long elapsed(Instant start, Instant end) {
        return Duration.between(start, end).toNanos();
    }
}
