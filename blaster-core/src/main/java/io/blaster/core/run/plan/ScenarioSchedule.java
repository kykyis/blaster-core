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

    private ScenarioSchedule(String scenarioId, ClosedProfile closed, OpenProfile open, WeightedOrder weights, int member) {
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

    /** Divides a single closed profile, using member map iteration order to break ties. */
    public static List<ScenarioSchedule> closedGroup(Map<String, Integer> weights, ClosedProfile profile) {
        return group(weights, profile, null);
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

    public int targetAt(long elapsed) {
        int target = closed.targetAt(elapsed);
        return weights == null ? target : Math.toIntExact(weights.count(member, target));
    }

    public Duration duration() {
        return closed == null ? open.duration() : closed.duration();
    }
}
