package io.blaster.architecture;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;

record ProductionBytecode(JavaClasses classes, Map<String, String> owners) {
    static ProductionBytecode load() throws IOException {
        var projects = System.getProperty("blaster.architecture.projects", "");
        if (projects.isBlank()) {
            throw new IllegalStateException("Gradle supplied no production project manifest");
        }
        Map<String, List<Path>> roots = new LinkedHashMap<>();
        for (String project : projects.split(",")) {
            var value = System.getProperty("blaster.architecture.roots" + project, "");
            if (roots.containsKey(project)) {
                throw new IllegalStateException("Duplicate production project " + project);
            }
            roots.put(project,
                    value.isBlank()
                            ? List.of()
                            : Arrays.stream(value.split(Pattern.quote(File.pathSeparator)))
                                    .map(Path::of).toList());
        }
        var contract = ProjectContract.load();
        if (!roots.keySet().equals(contract.keySet())) {
            throw new IllegalStateException("Production manifest differs from contract: " + roots.keySet());
        }
        return importRoots(roots);
    }

    static ProductionBytecode importRoots(Map<String, List<Path>> roots) throws IOException {
        var indexed = indexRoots(roots);
        JavaClasses classes = new ClassFileImporter().importPaths(indexed.paths());

        var missing = new TreeSet<>(indexed.owners().keySet());
        classes.forEach(type -> missing.remove(type.getName()));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Production class files omitted by ArchUnit: " + missing);
        }

        return new ProductionBytecode(classes, Map.copyOf(indexed.owners()));
    }

    private record IndexedRoots(List<Path> paths, Map<String, String> owners) {
    }

    private static IndexedRoots indexRoots(Map<String, List<Path>> roots) throws IOException {
        var owners = new HashMap<String, String>();
        var paths = new ArrayList<Path>();
        var uniqueRoots = new java.util.HashSet<Path>();
        for (var entry : roots.entrySet()) {
            String project = entry.getKey();
            if (entry.getValue().isEmpty()) {
                throw new IllegalStateException(project + " has no production class roots");
            }
            for (Path root : entry.getValue()) {
                if (!Files.isDirectory(root)) {
                    throw new IllegalStateException(project + " is missing production class root " + root);
                }
                if (!uniqueRoots.add(root.toRealPath())) {
                    throw new IllegalStateException("Duplicate production class root for " + project + ": " + root);
                }
                indexRoot(owners, project, root);
                paths.add(root);
            }
        }
        return new IndexedRoots(paths, owners);
    }

    private static void indexRoot(Map<String, String> owners, String project, Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            throw new IllegalStateException(project + " is missing production class root " + root);
        }
        try (var files = Files.walk(root)) {
            var entries = files.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".class"))
                    .toList();
            if (entries.isEmpty()) {
                throw new IllegalStateException(project + " has no class files in production root " + root);
            }
            for (Path file : entries) {
                var name = root.relativize(file).toString().replace(File.separatorChar, '.');
                name = name.substring(0, name.length() - ".class".length());
                if (name.equals("module-info")) {
                    continue;
                }
                String previous = owners.putIfAbsent(name, project);
                if (previous != null) {
                    throw new IllegalStateException("Duplicate class " + name + " in " + previous + " and " + project);
                }
            }
        }
    }
}
