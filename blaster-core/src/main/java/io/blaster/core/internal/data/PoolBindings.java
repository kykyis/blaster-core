package io.blaster.core.internal.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.StateScope;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataSeed;

/** Prepares separate pool instances in the resource scope that owns their lifetime. */
public final class PoolBindings {
    private final List<TestPool> declarations;
    private final RunControl run;
    private final NanoClock clock;
    private final DeadlineTimer timer;
    private final ConcurrentHashMap<String, NamedDataPools> scenarios = new ConcurrentHashMap<>();

    public PoolBindings(List<TestPool> declarations, RunControl run, NanoClock clock, DeadlineTimer timer) {
        this.declarations = declarations;
        this.run = run;
        this.clock = clock;
        this.timer = timer;
    }

    public boolean ownsScenarioPools(String scenario) {
        return declarations.stream().anyMatch(pool -> inScenario(pool, StateScope.SCENARIO, scenario));
    }

    private static boolean inScenario(TestPool pool, StateScope scope, String scenario) {
        return pool.scope() == scope && pool.scenarios().contains(scenario);
    }

    public NamedDataPools prepareRun(ResourceScope resources) throws Exception {
        return prepare(NamedDataPools.empty(), resources,
                pool -> pool.scope() == StateScope.TEST || pool.scope() == StateScope.WORKER, null, false);
    }

    public NamedDataPools prepareScenario(String scenario, ResourceScope resources) throws Exception {
        var pools = prepare(run.pools(), resources,
                pool -> inScenario(pool, StateScope.SCENARIO, scenario), scenario, false);
        scenarios.put(scenario, pools);
        resources.register(() -> scenarios.remove(scenario));
        return pools;
    }

    public NamedDataPools prepareUser(String scenario, long user, ResourceScope resources) throws Exception {
        return prepare(scenarios.getOrDefault(scenario, run.pools()), resources,
                pool -> inScenario(pool, StateScope.USER, scenario),
                scenario.length() + ":" + scenario + ":" + user, true);
    }

    private NamedDataPools prepare(NamedDataPools parents, ResourceScope resources, Predicate<TestPool> selected,
                                   String owner, boolean userSetup) throws Exception {
        var bindings = new LinkedHashMap<String, DataPool>();
        for (var pool : declarations) {
            if (!selected.test(pool)) {
                continue;
            }
            if (!userSetup && run.stopped()) {
                break;
            }
            if (run.forceDue() || Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Pool preparation cancelled");
            }
            if (bindings.containsKey(pool.name())) {
                throw new IllegalArgumentException("Duplicate resolved pool: " + pool.name());
            }
            var seed = owner == null ? pool.seed() : new DataSeed(pool.seed().root(), pool.name(), owner);
            var cursor = run.poolCancellation().track(pool.cursor().open(seed));
            if (!userSetup && run.stopped()) {
                resources.register(cursor);
                break;
            }
            var instance = switch (pool.options().strategy()) {
                case EXCLUSIVE -> resources.register(ExclusivePool.load(pool, cursor, clock, timer, run::forceDue));
                default -> {
                    if (pool.options().snapshot()) {
                        yield resources.register(IndexedPool.load(pool, seed, cursor));
                    }
                    if (pool.options().prefetch() != null) {
                        var prefetch = resources.register(new PrefetchPool(pool, cursor));
                        cursor.onCancel(prefetch::stopDelivery);
                        prefetch.start();
                        yield prefetch;
                    }
                    yield resources.register(new SequentialPool(pool.name(), pool.schema(), cursor));
                }
            };
            bindings.put(pool.name(), instance);
        }
        return parents.with(bindings);
    }
}
