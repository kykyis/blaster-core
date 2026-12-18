package io.blaster.architecture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;

/**
 * Writes a deterministic inventory of classes and code-unit access edges for one project owner.
 *
 * <p>Production usage is {@code <owner> <output-file>} and requires the architecture manifest
 * system properties supplied by Gradle. Fixture usage is
 * {@code --fixtures <class-root> <owner> <output-file>}.
 */
public final class RuntimeCoverageInventory {
    private RuntimeCoverageInventory() {
    }

    public static void main(String[] args) throws IOException {
        var options = Options.parse(args);
        var production = options.fixtureRoot() == null
                ? ProductionBytecode.load()
                : ProductionBytecode.importRoots(Map.of(options.owner(), List.of(options.fixtureRoot())));
        if (!production.owners().containsValue(options.owner())) {
            throw new IllegalArgumentException("No production classes found for owner " + options.owner());
        }

        var classes = new TreeSet<String>();
        var accesses = new TreeSet<String>();
        for (JavaClass type : production.classes()) {
            var origin = type.getName();
            if (!options.owner().equals(production.owners().get(origin))) {
                continue;
            }

            classes.add("CLASS\t" + origin);
            for (JavaCodeUnitAccess<?> access : type.getCodeUnitAccessesFromSelf()) {
                var target = access.getTargetOwner().getName();
                if (options.owner().equals(production.owners().get(target))) {
                    accesses.add("CALL\t" + origin + "\t" + target);
                }
            }
        }

        var lines = new ArrayList<String>();
        lines.addAll(classes);
        lines.addAll(accesses);
        lines.add("TOTAL\t" + classes.size() + "\t" + accesses.size());

        var output = options.outputFile();
        var parent = output.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(output, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private record Options(String owner, Path outputFile, Path fixtureRoot) {
        static Options parse(String[] args) {
            if (args.length == 2) {
                return create(args[0], args[1], null);
            }
            if (args.length == 4 && args[0].equals("--fixtures")) {
                return create(args[2], args[3], Path.of(args[1]));
            }
            throw new IllegalArgumentException(
                    "Usage: RuntimeCoverageInventory <owner> <output-file> | "
                            + "RuntimeCoverageInventory --fixtures <class-root> <owner> <output-file>");
        }

        private static Options create(String owner, String outputFile, Path fixtureRoot) {
            if (owner.isBlank() || outputFile.isBlank()) {
                throw new IllegalArgumentException("Owner and output file must be non-empty");
            }
            return new Options(owner, Path.of(outputFile), fixtureRoot);
        }
    }
}
