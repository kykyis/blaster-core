package io.blaster.core.internal.profile;

import java.util.concurrent.ThreadLocalRandom;

import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

@Name("blaster.MonitorBody")
@Label("Elapsed time inside the RunControl monitor")
@StackTrace(false)
public final class HoldSample extends Event {
    public String phase;

    public static HoldSample start(String phase, boolean always) {
        if (!always && ThreadLocalRandom.current().nextInt(1024) != 0) {
            return null;
        }

        var event = new HoldSample();
        event.phase = phase;
        event.begin();
        return event;
    }
}
