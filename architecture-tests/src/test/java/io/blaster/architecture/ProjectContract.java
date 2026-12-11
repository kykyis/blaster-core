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
            var modes = parts[1].split("\\|", -1);
            if (modes.length != 3) {
                throw new IllegalStateException("Expected three dependency modes: " + line);
            }
            projects.put(parts[0], modes[0].isEmpty() ? Set.of() : Set.of(modes[0].split(",")));
        }

        return Map.copyOf(projects);
    }
}
