import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Standalone regression checks for the cancellation event ledger. */
public class CancelAnalyzeTest {
    private static final Instant ORIGIN = Instant.EPOCH;

    public static void main(String[] args) {
        spanningThreadsCountOnlyInsideTheMeasurementWindow();
        missingThreadEventsFail();
        missingSignalEventsFail();
        duplicateEventsFail();
        negativeLifetimesFail();
        missingBoundaryFails();
        System.out.println("CancelAnalyzeTest PASS");
    }

    private static void spanningThreadsCountOnlyInsideTheMeasurementWindow() {
        var events = fixture();
        events.add(thread("Start", 3, 5, ""));
        events.add(thread("End", 3, 12, ""));
        events.add(thread("Start", 4, 12, ""));
        events.add(thread("End", 4, 27, ""));
        events.add(thread("Start", 5, 25, ""));
        events.add(thread("End", 5, 30, ""));
        events.sort(CancelAnalyzeTest::compareEvents);

        String result = CancelAnalyze.analyze(events);

        require(result.contains("helperVirtualThreadPeak=1 auxiliaryPeak=2 signalCallPeak=1"),
                "Unexpected peaks: " + result);
        require(result.contains("signalEnds=1 vuEnds=1 lastVuEndNs=8"), "Unexpected VU counts: " + result);
    }

    private static void missingThreadEventsFail() {
        var missingStart = fixture();
        missingStart.removeIf(event -> event.type().equals("jdk.VirtualThreadStart") && event.threadId() == 1);
        expectFailure(missingStart, "Missing virtual thread start");

        var missingEnd = fixture();
        missingEnd.removeIf(event -> event.type().equals("jdk.VirtualThreadEnd") && event.threadId() == 1);
        expectFailure(missingEnd, "Missing virtual thread end");
    }

    private static void missingSignalEventsFail() {
        var events = fixture();
        events.removeIf(event -> event.label().equals("signalEnd"));
        expectFailure(events, "Missing phase: signalEnd");
    }

    private static void duplicateEventsFail() {
        var events = fixture();
        events.add(0, thread("Start", 1, 1, "blaster-vu/test"));
        expectFailure(events, "Duplicate virtual thread start");
    }

    private static void negativeLifetimesFail() {
        var events = fixture();
        events.removeIf(event -> event.type().equals("jdk.VirtualThreadEnd") && event.threadId() == 1);
        events.add(1, thread("End", 1, 0, "blaster-vu/test"));
        expectFailure(events, "Negative virtual thread lifetime");
    }

    private static void missingBoundaryFails() {
        var events = fixture();
        events.removeIf(event -> event.label().equals("cleanup"));
        expectFailure(events, "Missing phase: cleanup");
    }

    private static List<CancelAnalyze.Event> fixture() {
        var events = new ArrayList<CancelAnalyze.Event>();
        events.add(thread("Start", 1, 1, "blaster-vu/test"));
        events.add(thread("Start", 2, 2, ""));

        events.add(phase("stop", 10));
        events.add(phase("stopReturn", 11));
        events.add(phase("reserveBegin", 11));
        events.add(phase("reserveEnd", 11));
        events.add(phase("submitBegin", 11));
        events.add(phase("submitEnd", 11));

        events.add(phase("signalBegin", 12));
        events.add(phase("signalEnd", 13));
        events.add(thread("End", 2, 14, ""));
        events.add(thread("End", 1, 18, "blaster-vu/test"));

        events.add(phase("published", 19));
        events.add(phase("release", 20));
        events.add(phase("cleanup", 25));

        return events;
    }

    private static CancelAnalyze.Event thread(String kind, long id, long time, String name) {
        return new CancelAnalyze.Event("jdk.VirtualThread" + kind, ORIGIN.plusNanos(time), id, name);
    }

    private static CancelAnalyze.Event phase(String name, long time) {
        return new CancelAnalyze.Event("blaster.CancellationPhase", ORIGIN.plusNanos(time), 2, name);
    }

    private static int compareEvents(CancelAnalyze.Event first, CancelAnalyze.Event second) {
        return first.time().compareTo(second.time());
    }

    private static void expectFailure(List<CancelAnalyze.Event> events, String message) {
        try {
            CancelAnalyze.analyze(events);
        } catch (IllegalStateException failure) {
            require(failure.getMessage().contains(message), "Unexpected failure: " + failure);
            return;
        }

        throw new AssertionError("Expected failure: " + message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
