package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

/** One instance selected from the scenario catalog and its admission profile. */
public final class ScenarioSchedule {
    private final String scenarioId;
    private final ClosedProfile closed;
    private final OpenProfile open;
    private final WeightedOrder weights;
    private final int member;

    public ScenarioSchedule(String scenarioId, ClosedProfile closed, OpenProfile open) {
        this(scenarioId, closed, open, null, 0);
    }

    private ScenarioSchedule(String scenarioId, ClosedProfile closed, OpenProfile open, WeightedOrder weights,
            int member) {
        if (Objects.requireNonNull(scenarioId, "scenarioId").isBlank() || (closed == null) == (open == null)) {
            throw new IllegalArgumentException("Expected a scenario ID and one profile");
        }
        this.scenarioId = scenarioId;
        this.closed = closed;
        this.open = open;
        this.weights = weights;
        this.member = member;
    }

    public static ScenarioSchedule closed(String id, ClosedProfile profile) {
        return new ScenarioSchedule(id, profile, null);
    }

    public static ScenarioSchedule open(String id, OpenProfile profile) {
        return new ScenarioSchedule(id, null, profile);
    }

    /** Compiles the caller's definition before any runtime resources are acquired. */
    public static ScenarioSchedule custom(String id, CustomProfile profile) {
        return switch (Objects.requireNonNull(profile.define(), "Custom profile definition")) {
            case CustomProfile.Closed closed -> closed(id, new ClosedProfile(closed.initialUsers(), closed.parts()));
            case CustomProfile.Open open ->
                open(id, new OpenProfile(open.initialRate(), open.rateUnit(), open.parts()));
        };
    }

    /** Divides a single closed profile, using member map iteration order to break ties. */
    public static List<ScenarioSchedule> closedGroup(Map<String, Integer> weights, ClosedProfile profile) {
        return group(weights, profile, null);
    }

    /** Assigns each slot to its member before the run attempts to admit it. */
    public static List<ScenarioSchedule> openGroup(Map<String, Integer> weights, OpenProfile profile) {
        return group(weights, null, profile);
    }

    private static List<ScenarioSchedule> group(Map<String, Integer> weights, ClosedProfile closed, OpenProfile open) {
        var order = new WeightedOrder(weights);
        return IntStream.range(0, order.members().size())
                .mapToObj(index -> new ScenarioSchedule(order.members().get(index), closed, open, order, index))
                .toList();
    }

    public String scenarioId() {
        return scenarioId;
    }

    public ClosedProfile closed() {
        return closed;
    }

    public OpenProfile open() {
        return open;
    }

    public boolean independentClosed() {
        return closed != null && weights == null;
    }

    public int targetAt(long elapsed) {
        int target = closed.targetAt(elapsed);
        return weights == null ? target : Math.toIntExact(weights.count(member, target));
    }

    /**
     * Returns the peak concurrent user target, including this member's share for a group.
     *
     * @throws IllegalStateException if this is an open schedule
     */
    public int peakTarget() {
        if (closed == null) {
            throw new IllegalStateException("A closed schedule is required to calculate the peak target");
        }

        int peak = closed.peakUsers();
        return weights == null ? peak : Math.toIntExact(weights.count(member, peak));
    }

    public ArrivalSlots arrivals() {
        if (weights == null || open == null) {
            return open;
        }
        return new ArrivalSlots() {
            @Override
            public Duration duration() {
                return open.duration();
            }

            @Override
            public long total() {
                return weights.count(member, open.total());
            }

            @Override
            public long dueBy(long elapsed) {
                return weights.count(member, open.dueBy(elapsed));
            }

            @Override
            public long offsetOf(long slot) {
                Objects.checkIndex(slot, total());
                return open.offsetOf(weights.slot(member, slot));
            }
        };
    }

    /** Tests an already due local slot against the current slot of its complete profile. */
    public boolean currentArrival(long slot, long elapsed) {
        long global = weights == null ? slot : weights.slot(member, slot);
        return global + 1 == open.dueBy(elapsed);
    }

    public Duration duration() {
        return closed == null ? open.duration() : closed.duration();
    }
}
