package io.blaster.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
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

    @Test
    void reportProductionGraph() throws IOException {
        var production = ProductionBytecode.load();
        var owners = new TreeMap<String, String>();
        for (var type : production.classes()) {
            if (":blaster-core".equals(production.owners().get(type.getName()))) {
                owners.put(type.getName(), component(type.getPackageName()));
            }
        }
        assertEquals(Set.copyOf(COMPONENTS), Set.copyOf(owners.values()));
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

        var report = new ArrayList<String>();
        report.add("Core class inventory: " + owners.size());
        owners.forEach((name, owner) -> report.add(owner + " : " + name));
        report.add("Strongly connected components: " + cycles(graph).stream().map(Object::toString).sorted().toList());
        report.add("Component edges: " + witnesses.size());
        witnesses.forEach((edge, evidence) -> {
            report.add(edge);
            evidence.forEach(report::add);
        });
        report.forEach(System.out::println);
        var path = Path.of(System.getProperty("blaster.architecture.graphReport"));
        Files.createDirectories(path.getParent());
        Files.write(path, report);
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

    @Test
    void detectsIndirectCycle() {
        var graph = new TreeMap<String, Set<String>>();
        graph.put("A", Set.of("B"));
        graph.put("B", Set.of("C"));
        graph.put("C", Set.of());
        assertTrue(cycles(graph).isEmpty());
        graph.put("C", Set.of("A"));
        assertEquals(Set.of(Set.of("A", "B", "C")), cycles(graph));
    }
}
