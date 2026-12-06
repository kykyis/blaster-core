# Blaster Core

Blaster Core is a local load-testing engine for Java 25. A scenario runs as a chain of Java actions. The runner gives each virtual user a dedicated virtual thread and keeps that user's state across iterations.

The current runner supports fixed user groups, iteration limits and time windows, named checks, failure recovery, and setup and teardown at run, scenario, and user scope.

The Netty HTTP/1.1 transport supports GET and byte-array POST, connection reuse, HTTPS with JDK TLS, and configurable exchange deadlines and response size limits. Use `HttpClient` with a `NettyHttpTransport` to build deferred actions such as `client.get(uri).send().asText()`. Keep the transport open until the run's cleanup stage completes. The console metrics report and JFR profiling command are planned for later work.

Name HTTP actions with a stable business label such as `client.post(uri).named("confirmOrder").send().asText()`.
The default label is the HTTP method. Action samples carry the scenario ID and action name, so consumers can group them
by that pair. Request URLs, headers, and bodies are separate from these labels.

The runner keeps aggregate counts and samples the first 32 action results and 16 iteration results per virtual user by
default. These samples keep status, timing, and failure labels. Use `RunSettings.withHistory(HistorySettings.debug(...))`
for an explicitly bounded sample with full payloads.

## Build

Set `JAVA_HOME` to a JDK 25 installation and run the Gradle wrapper from the repository root.

```sh
./gradlew check assemble
```

On Windows, run `.\gradlew.bat check assemble`. The checks do not require Docker.

## Run a Java scenario

Save this example as `RunnerExample.java` in the repository root. It runs one iteration for each of two virtual users. The first action passes its result to a dependent action, which checks the resulting string.

```java
import java.util.List;

import io.blaster.api.CheckResult;
import io.blaster.core.RunPlan;
import io.blaster.core.RunSettings;
import io.blaster.core.Runner;
import io.blaster.core.ScenarioPlan;

import static io.blaster.api.Action.action;
import static io.blaster.api.Chain.chain;

class RunnerExample {
    void main() {
        var scenario = new ScenarioPlan("greeting", user ->
                chain(action("get-user-id", context -> context.vuId()))
                        .thenWithResult(id -> action("greet", context -> "Hello, user " + id)
                                .check("greeting", value -> value.equals("Hello, user " + id)
                                        ? CheckResult.pass()
                                        : CheckResult.fail(value))));

        var plan = new RunPlan(List.of(scenario), new RunSettings("greeting", 2));
        var run = new Runner().start(plan);
        var result = run.outcome().toCompletableFuture().join();
        run.cleanup().toCompletableFuture().join();

        System.out.printf("%s: %d users, %d actions%n",
                result.status(), result.users().size(), result.actions().size());
    }
}
```

Run the source file with both built JARs on the classpath.

```sh
java --class-path "blaster-api/build/libs/blaster-api.jar:blaster-core/build/libs/blaster-core.jar" RunnerExample.java
```

On Windows, use a semicolon as the classpath separator. The example prints `COMPLETED: 2 users, 4 actions`.

`RunHandle.stop()` closes admission and returns the same completion stage as `outcome()`. If work outlives the stop deadline, the runner can publish a partial result while resources remain open. Wait on `cleanup()` to observe resource closure.

## License

[Apache License 2.0](LICENSE).
