package io.blaster.architecture;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import io.blaster.architecture.fixtures.OutsideRuntime;
import io.blaster.architecture.fixtures.runtime.RuntimeCalls;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeApiProbe {
    private static final Set<String> FORBIDDEN = Set.of(
            "java.lang.System.currentTimeMillis()",
            "java.util.concurrent.CompletableFuture.runAsync(java.lang.Runnable)",
            "java.util.concurrent.CompletableFuture.supplyAsync(java.util.function.Supplier)");
    private static final Set<String> WAITS = Set.of(
            "get", "join", "sync", "syncUninterruptibly", "await", "awaitUninterruptibly");

    @Test
    void distinguishesDirectCallsAndExplicitExecutorsAndLeavesAnIndirectPathUndetected() {
        var fixtures = new ClassFileImporter().importClasses(RuntimeCalls.class, OutsideRuntime.class);
        var origins = calls(fixtures)
                .filter(call -> call.getOriginOwner().getName().equals(RuntimeCalls.class.getName()))
                .filter(call -> FORBIDDEN.contains(call.getTarget().getFullName()))
                .map(call -> call.getOrigin().getName())
                .sorted().toList();
        assertEquals(List.of("implicitRun", "implicitSupply", "wallClock"), origins);
    }

    @Test
    void reportsDirectRuntimeAndNettyWaitCalls() throws IOException {
        var production = ProductionBytecode.load();
        var runtime = calls(production.classes())
                .filter(call -> ":blaster-core".equals(production.owners().get(call.getOriginOwner().getName())))
                .filter(RuntimeApiProbe::isScopedRuntimeCall)
                .filter(call -> FORBIDDEN.contains(call.getTarget().getFullName()))
                .map(JavaMethodCall::getDescription).sorted().toList();
        var waits = calls(production.classes())
                .filter(call -> ":blaster-http-netty".equals(production.owners().get(call.getOriginOwner().getName())))
                .filter(call -> WAITS.contains(call.getName()))
                .filter(call -> {
                    var target = call.getTargetOwner().getPackageName();
                    return target.equals("java.util.concurrent") || target.startsWith("io.netty.");
                })
                .map(JavaMethodCall::getDescription).sorted().toList();
        System.out.println("Core calls matching the three ArchUnit pilot signatures: " + runtime.size());
        runtime.forEach(System.out::println);
        System.out.println("Direct potential Netty waits: " + waits.size());
        waits.forEach(System.out::println);
    }

    private static boolean isScopedRuntimeCall(JavaMethodCall call) {
        var owner = call.getOriginOwner();
        var packageName = owner.getPackageName();
        var base = "io.blaster.core.internal.";
        if (Set.of("runtime", "scheduling", "time").stream().anyMatch(
                segment -> packageName.equals(base + segment) || packageName.startsWith(base + segment + "."))) {
            return true;
        }
        return call.getTargetOwner().getName().equals("java.util.concurrent.CompletableFuture")
                && (packageName.equals(base + "data") || packageName.startsWith(base + "data.")
                        || owner.getName().equals("io.blaster.core.run.Runner")
                        || owner.getName().startsWith("io.blaster.core.run.Runner$"));
    }

    private static Stream<JavaMethodCall> calls(JavaClasses classes) {
        return classes.stream().flatMap(type -> type.getMethodCallsFromSelf().stream());
    }
}
