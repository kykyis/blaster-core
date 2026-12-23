package io.blaster.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreComponentGraphTest {
    private static final Set<String> COMPONENTS = Set.of(
            "internal.data", "internal.execution", "internal.lifecycle", "internal.measurement",
            "internal.runtime", "internal.scheduling", "internal.state", "internal.time",
            "lifecycle", "run", "run.plan", "run.result");

    private record Graph(Map<String, String> owners, Map<String, Set<String>> edges,
            Map<String, Set<String>> witnesses) {
    }

    @Test
    void productionComponentsAreAcyclic() throws IOException {
        verifyProductionGraph();
    }

    // Gradle also enforces the invariant directly, independently of JUnit discovery and case bodies.
    public static void main(String[] args) throws IOException {
        verifyProductionGraph();
    }

    private static void verifyProductionGraph() throws IOException {
        var graph = productionGraph();
        assertAcyclic(graph.edges(), graph.witnesses());
    }

    private static Graph productionGraph() throws IOException {
        var production = ProductionBytecode.load();
        var owners = classify(production);

        var graph = new TreeMap<String, Set<String>>();
        COMPONENTS.forEach(name -> graph.put(name, new TreeSet<>()));
        var witnesses = new TreeMap<String, Set<String>>();

        for (var type : production.classes()) {
            var origin = owners.get(type.getName());
            if (origin == null) {
                continue;
            }
            for (var dependency : type.getDirectDependenciesFromSelf()) {
                var target = owners.get(dependency.getTargetClass().getName());
                if (target != null && !origin.equals(target)) {
                    graph.get(origin).add(target);
                    witnesses.computeIfAbsent(origin + " -> " + target, key -> new TreeSet<>())
                            .add(dependency.getDescription());
                }
            }
        }

        return new Graph(owners, graph, witnesses);
    }

    private static Map<String, String> classify(ProductionBytecode production) {
        var owners = new TreeMap<String, String>();
        for (var type : production.classes()) {
            if (":blaster-core".equals(production.owners().get(type.getName()))) {
                owners.put(type.getName(), component(type.getPackageName()));
            }
        }

        assertEquals(COMPONENTS, Set.copyOf(owners.values()));
        return owners;
    }

    @Test
    void reportProductionGraph() throws IOException {
        var report = graphReport(productionGraph());
        report.forEach(System.out::println);

        var path = Path.of(System.getProperty("blaster.architecture.graphReport"));
        Files.createDirectories(path.getParent());
        Files.write(path, report);
    }

    private static List<String> graphReport(Graph graph) {
        var owners = graph.owners();
        var witnesses = graph.witnesses();
        var report = new ArrayList<String>();

        report.add("Core class inventory: " + owners.size());
        owners.forEach((name, owner) -> report.add(owner + " : " + name));
        report.add("Strongly connected components: "
                + cycles(graph.edges()).stream().map(Object::toString).sorted().toList());
        report.add("Component edges: " + witnesses.size());
        witnesses.forEach((edge, evidence) -> {
            report.add(edge);
            evidence.forEach(report::add);
        });

        return report;
    }

    private static String component(String packageName) {
        var prefix = "io.blaster.core.";
        if (!packageName.startsWith(prefix) || !COMPONENTS.contains(packageName.substring(prefix.length()))) {
            throw new IllegalArgumentException("Unclassified Core package: " + packageName);
        }
        return packageName.substring(prefix.length());
    }

    private static Set<String> reachable(Map<String, Set<String>> graph, String start) {
        var seen = new HashSet<String>();
        var pending = new ArrayList<String>();
        pending.add(start);
        while (!pending.isEmpty()) {
            var node = pending.removeLast();
            if (seen.add(node)) {
                pending.addAll(graph.get(node));
            }
        }
        return seen;
    }

    private static Set<Set<String>> cycles(Map<String, Set<String>> graph) {
        var result = new HashSet<Set<String>>();
        for (String origin : graph.keySet()) {
            var group = new TreeSet<String>();
            for (String target : reachable(graph, origin)) {
                if (reachable(graph, target).contains(origin)) {
                    group.add(target);
                }
            }
            if (group.size() > 1) {
                result.add(group);
            }
        }
        return result;
    }

    @Test
    void rejectsUnclassifiedPackage() {
        assertThrows(IllegalArgumentException.class, () -> component("io.blaster.core.unknown"));
    }

    private static void assertAcyclic(Map<String, Set<String>> edges, Map<String, Set<String>> witnesses) {
        var failures = new ArrayList<String>();
        for (var group : cycles(edges)) {
            var path = cyclePath(edges, group);
            failures.add("Core component cycle: " + String.join(" -> ", path));
            for (int i = 1; i < path.size(); i++) {
                var edge = path.get(i - 1) + " -> " + path.get(i);
                failures.add(edge + ": " + witnesses.get(edge).iterator().next());
            }
        }

        assertTrue(failures.isEmpty(), () -> String.join(System.lineSeparator(), failures));
    }

    private static List<String> cyclePath(Map<String, Set<String>> edges, Set<String> group) {
        // Every member of a nontrivial strongly connected component has a successor inside it.
        var walk = new ArrayList<String>();
        var node = group.iterator().next();
        while (!walk.contains(node)) {
            walk.add(node);
            node = edges.get(node).stream().filter(group::contains).findFirst().orElseThrow();
        }

        int start = walk.indexOf(node);
        walk.add(node);
        return walk.subList(start, walk.size());
    }

    @Test
    void allowsAcyclicChain() {
        assertAcyclic(Map.of("A", Set.of("B"), "B", Set.of("C"), "C", Set.of()), Map.of());
    }

    @Test
    void rejectsDirectCycle() {
        var edges = Map.of("A", Set.of("B"), "B", Set.of("A"));
        var witnesses = Map.of("A -> B", Set.of("Alpha uses Beta"), "B -> A", Set.of("Beta uses Alpha"));

        var failure = assertThrows(AssertionError.class, () -> assertAcyclic(edges, witnesses));

        assertTrue(failure.getMessage().contains("A -> B -> A"));
        assertTrue(failure.getMessage().contains("Alpha uses Beta"));
        assertTrue(failure.getMessage().contains("Beta uses Alpha"));
    }

    @Test
    void detectsIndirectCycle() {
        var edges = Map.of("A", Set.of("C"), "C", Set.of("B"), "B", Set.of("A"));
        var witnesses = Map.of("A -> C", Set.of("Alpha uses Gamma"), "C -> B", Set.of("Gamma uses Beta"),
                "B -> A", Set.of("Beta uses Alpha"));

        assertEquals(Set.of(Set.of("A", "B", "C")), cycles(edges));
        var failure = assertThrows(AssertionError.class, () -> assertAcyclic(edges, witnesses));

        assertTrue(failure.getMessage().contains("A -> C -> B -> A"));
        assertTrue(failure.getMessage().contains("Alpha uses Gamma"));
        assertTrue(failure.getMessage().contains("Gamma uses Beta"));
        assertTrue(failure.getMessage().contains("Beta uses Alpha"));
    }
}
