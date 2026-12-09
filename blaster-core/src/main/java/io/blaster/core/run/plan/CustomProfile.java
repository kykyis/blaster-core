package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

/** Supplies a finite load curve during Java plan construction. */
@FunctionalInterface
public interface CustomProfile {
    Definition define();

    sealed interface Definition permits Closed, Open {
    }

    record Closed(int initialUsers, List<ProfilePart> parts) implements Definition {
        public Closed {
            parts = List.copyOf(parts);
        }
    }

    record Open(BigDecimal initialRate, Duration rateUnit, List<ProfilePart> parts) implements Definition {
        public Open {
            parts = List.copyOf(parts);
        }
    }
}
