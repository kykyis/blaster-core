package io.blaster.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

final class ProjectContract {
    private ProjectContract() {
    }

    static Map<String, Set<String>> load() throws IOException {
        var path = Path.of(System.getProperty("blaster.architecture.contract"));
        var projects = new HashMap<String, Set<String>>();
        for (String line : Files.readAllLines(path)) {
            var parts = line.split("=", -1);
            if (parts.length != 2 || projects.containsKey(parts[0])) {
                throw new IllegalStateException("Invalid or duplicate architecture project: " + line);
            }
            projects.put(parts[0], parts[1].isEmpty() ? Set.of() : Set.of(parts[1].split(",")));
        }

        return Map.copyOf(projects);
    }
}
