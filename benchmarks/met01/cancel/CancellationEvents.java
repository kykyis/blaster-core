package io.blaster.core.internal.runtime;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Events used only by the offline cancellation experiment. */
@Name("blaster.CancellationPhase")
@StackTrace(false)
public final class CancellationEvents extends Event {
    public String phase;

    public static void mark(String phase) {
        var event = new CancellationEvents();
        event.phase = phase;
        event.commit();
    }
}
