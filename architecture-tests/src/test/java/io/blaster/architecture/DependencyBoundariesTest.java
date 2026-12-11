package io.blaster.architecture;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

import io.blaster.architecture.fixtures.DependencyFixtures;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyBoundariesTest {
    private static final Map<String, Set<String>> PROJECT_DEPENDENCIES = loadContract();

    private static Map<String, Set<String>> loadContract() {
        try {
            return ProjectContract.load();
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static Set<String> adapters() {
        try {
            return ProjectContract.adapters();
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    @Test
    void rejectsDirectAdapterImplementationReference() {
        var owner = ":blaster-data-local";
        var target = ":blaster-http-netty";
        var bytecode = fixtureBytecode(DependencyFixtures.AdapterReference.class, owner,
                Map.of("io.blaster.http.netty.NettyHttpTransport", target));
        var allowed = new java.util.HashMap<>(PROJECT_DEPENDENCIES);
        var targets = new java.util.HashSet<>(allowed.get(owner));
        targets.add(target);
        allowed.put(owner, Set.copyOf(targets));

        assertAllowed(bytecode, allowed, Set.of());
        var failure = assertThrows(AssertionError.class, () -> assertAllowed(bytecode, allowed, adapters()));
        assertTrue(failure.getMessage().contains("Adapter isolation: " + owner + " -> " + target));
        assertTrue(failure.getMessage().lines().skip(1).allMatch(line -> line.startsWith("Adapter isolation:")));
    }

    // HTTP API exposes Jackson by contract. Config validates JSON and the local
    // data adapter streams JSON. The remaining libraries belong to their adapters or Core.
    private static final Map<String, Set<String>> LIBRARY_OWNERS = Map.of(
            "io.netty", Set.of(":blaster-http-netty"),
            "java.sql", Set.of(":blaster-data-jdbc"),
            "javax.sql", Set.of(":blaster-data-jdbc"),
            "org.yaml.snakeyaml", Set.of(":blaster-config"),
            "tools.jackson", Set.of(":blaster-http-api", ":blaster-config", ":blaster-data-local"),
            "org.HdrHistogram", Set.of(":blaster-core"));

    @Test
    void productionDependenciesFollowTheModuleAndLibraryContracts() throws IOException {
        var production = ProductionBytecode.load();
        assertEquals(PROJECT_DEPENDENCIES.keySet(), Set.copyOf(production.owners().values()));
        assertAllowed(production);
    }

    @Test
    void rejectsCoreReferencesToTheAdapterApi() {
        var fixture = DependencyFixtures.AdapterReference.class;
        var failure = assertThrows(AssertionError.class, () -> checkFixture(fixture, ":blaster-core",
                Map.of("io.blaster.http.netty.NettyHttpTransport", ":blaster-http-netty")));
        assertTrue(failure.getMessage().contains("io.blaster.http.netty.NettyHttpTransport (:blaster-http-netty)"));
    }

    @Test
    void rejectsConcreteNettyCallsFromBootstrap() {
        var failure = assertThrows(AssertionError.class,
                () -> checkFixture(DependencyFixtures.NettyCall.class, ":blaster-bootstrap", Map.of()));
        assertTrue(failure.getMessage().contains("io.netty.bootstrap.Bootstrap"));
        assertTrue(failure.getMessage().contains("calls method"));
    }

    @Test
    void permitsTheExistingJacksonAndHistogramUses() {
        for (String owner : LIBRARY_OWNERS.get("tools.jackson")) {
            checkFixture(DependencyFixtures.JsonAccess.class, owner, Map.of());
        }
        checkFixture(DependencyFixtures.HistogramAccess.class, ":blaster-core", Map.of());
    }

    private static void checkFixture(Class<?> fixture, String owner, Map<String, String> targetOwners) {
        assertAllowed(fixtureBytecode(fixture, owner, targetOwners));
    }

    private static ProductionBytecode fixtureBytecode(Class<?> fixture, String owner,
            Map<String, String> targetOwners) {
        var owners = new java.util.HashMap<>(targetOwners);
        owners.put(fixture.getName(), owner);
        return new ProductionBytecode(new ClassFileImporter().importClasses(fixture), owners);
    }

    static void assertAllowed(ProductionBytecode bytecode) {
        assertAllowed(bytecode, PROJECT_DEPENDENCIES, adapters());
    }

    private static void assertAllowed(ProductionBytecode bytecode, Map<String, Set<String>> projectDependencies,
            Set<String> adapterOwners) {
        var violations = new ArrayList<String>();
        for (var caller : bytecode.classes()) {
            String owner = bytecode.owners().get(caller.getName());
            for (var dependency : caller.getDirectDependenciesFromSelf()) {
                var target = dependency.getTargetClass();
                var targetOwner = bytecode.owners().get(target.getName());
                if (targetOwner != null && !owner.equals(targetOwner)
                        && !projectDependencies.get(owner).contains(targetOwner)) {
                    violations.add(owner + " -> " + target.getName() + " (" + targetOwner + "): "
                            + dependency.getDescription());
                }
                if (targetOwner != null && !owner.equals(targetOwner)
                        && adapterOwners.contains(owner) && adapterOwners.contains(targetOwner)) {
                    violations.add("Adapter isolation: " + owner + " -> " + targetOwner + ": "
                            + dependency.getDescription());
                }
                LIBRARY_OWNERS.forEach((library, allowedOwners) -> {
                    String targetPackage = target.getPackageName();
                    if ((targetPackage.equals(library) || targetPackage.startsWith(library + "."))
                            && !allowedOwners.contains(owner)) {
                        violations.add(owner + " cannot use " + library + " (owners "
                                + allowedOwners.stream().sorted().toList() + "): " + dependency.getDescription());
                    }
                });
            }
        }
        violations.sort(String::compareTo);
        assertTrue(violations.isEmpty(), () -> "A2 forbidden dependencies:\n" + String.join("\n", violations));
    }
}
