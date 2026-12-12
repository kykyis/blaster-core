package io.blaster.http.failure;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.check.CheckResult;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.HttpFixtures.withResponse;
import static org.junit.jupiter.api.Assertions.*;

class HttpTypedCheckFailureTest {
    @Test
    void retainsTheSameRawSnapshotForEitherCheckPlacementThroughTheHandler() throws Exception {
        var raw = raw("{\"id\":7}");
        var request = withResponse(raw).get("http://localhost").send();

        for (boolean typed : new boolean[]{false, true}) {
            var received = new AtomicReference<HttpFailure>();
            HttpFailureHandler<io.blaster.http.response.Response<tools.jackson.databind.JsonNode>> handler = (failure,
                    draft) -> received.set(failure);
            var step = typed
                    ? request.asJson(handler).check("reject", response -> CheckResult.fail())
                    : request.check("reject", response -> CheckResult.fail()).asJson(handler);
            var plan = new RunPlan(List.of(new ScenarioPlan("test", user -> step)), new RunSettings("test", 1));
            var outcome = new Runner().start(plan).outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertNotNull(received.get());
            assertSame(raw, received.get().rawResponse());
            assertEquals("reject", received.get().failure().check().name());
            assertEquals("CHECK_FAILED", received.get().reason());
            assertNull(outcome.actions().getFirst().outcome().failure().detail());
        }
    }
}
