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
    // Product module contracts keep the API independent and route discovery through SPI.
    // Bootstrap, Config, CLI and the example compose the public layers they use.
    private static final Map<String, Set<String>> PROJECT_DEPENDENCIES = Map.ofEntries(
            Map.entry(":blaster-api", Set.of()),
            Map.entry(":blaster-spi", Set.of(":blaster-api")),
            Map.entry(":blaster-core", Set.of(":blaster-api", ":blaster-spi")),
            Map.entry(":blaster-http-api", Set.of(":blaster-api")),
            Map.entry(":blaster-http-netty", Set.of(":blaster-http-api", ":blaster-spi")),
            Map.entry(":blaster-data-local", Set.of(":blaster-api", ":blaster-spi")),
            Map.entry(":blaster-data-jdbc", Set.of(":blaster-api", ":blaster-spi")),
            Map.entry(":blaster-bootstrap", Set.of(":blaster-api", ":blaster-core", ":blaster-spi")),
            Map.entry(":blaster-config", Set.of(":blaster-api", ":blaster-bootstrap", ":blaster-core",
                    ":blaster-http-api", ":blaster-spi")),
            Map.entry(":blaster-cli", Set.of(":blaster-api", ":blaster-bootstrap", ":blaster-config",
                    ":blaster-core", ":examples:http")),
            Map.entry(":examples:http", Set.of(":blaster-api", ":blaster-bootstrap", ":blaster-core",
                    ":blaster-http-api")));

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
        var owners = new java.util.HashMap<>(targetOwners);
        owners.put(fixture.getName(), owner);
        assertAllowed(new ProductionBytecode(new ClassFileImporter().importClasses(fixture), owners));
    }

    static void assertAllowed(ProductionBytecode bytecode) {
        var violations = new ArrayList<String>();
        for (var caller : bytecode.classes()) {
            String owner = bytecode.owners().get(caller.getName());
            for (var dependency : caller.getDirectDependenciesFromSelf()) {
                var target = dependency.getTargetClass();
                var targetOwner = bytecode.owners().get(target.getName());
                if (targetOwner != null && !owner.equals(targetOwner)
                        && !PROJECT_DEPENDENCIES.get(owner).contains(targetOwner)) {
                    violations.add(owner + " -> " + target.getName() + " (" + targetOwner + "): "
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
