package io.blaster.architecture;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.blaster.architecture.fixtures.ForeignReference;
import io.blaster.architecture.fixtures.internal.InternalType;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalBoundariesTest {
    @Test
    void productionUsesInternalTypesOnlyWithinTheirOwningProject() throws IOException {
        assertNoViolations(ProductionBytecode.load());
    }

    @Test
    void allowsReferencesWithinTheOwningProject() {
        var classes = new ClassFileImporter().importClasses(ForeignReference.class, InternalType.class);
        assertNoViolations(new ProductionBytecode(classes, Map.of(
                ForeignReference.class.getName(), ":owner", InternalType.class.getName(), ":owner")));
    }

    @Test
    void rejectsFullyQualifiedReferenceToAnotherProjectsInternalType() {
        var classes = new ClassFileImporter().importClasses(ForeignReference.class, InternalType.class);
        var bytecode = new ProductionBytecode(classes, Map.of(
                ForeignReference.class.getName(), ":consumer", InternalType.class.getName(), ":owner"));
        var failure = assertThrows(AssertionError.class, () -> assertNoViolations(bytecode));
        assertTrue(failure.getMessage().contains(ForeignReference.class.getName() + " (:consumer)"));
        assertTrue(failure.getMessage().contains(InternalType.class.getName() + " (:owner)"));
    }

    @Test
    void requiresEachProductionRootToExistAndContainClasses(@TempDir Path temp) {
        var missing = temp.resolve("missing");
        var failure = assertThrows(IllegalStateException.class,
                () -> ProductionBytecode.importRoots(Map.of(":producer", List.of(missing))));
        assertEquals(":producer is missing production class root " + missing, failure.getMessage());
        var empty = assertThrows(IllegalStateException.class,
                () -> ProductionBytecode.importRoots(Map.of(":producer", List.of(temp))));
        assertEquals(":producer has no class files in production root " + temp, empty.getMessage());
    }

    static boolean isInternal(JavaClass type) {
        var name = "." + type.getPackageName() + ".";
        return name.contains(".internal.");
    }

    static void assertNoViolations(ProductionBytecode bytecode) {
        var violations = new ArrayList<String>();
        for (var caller : bytecode.classes()) {
            String callerOwner = bytecode.owners().get(caller.getName());
            for (var dependency : caller.getDirectDependenciesFromSelf()) {
                JavaClass target = dependency.getTargetClass();
                String targetOwner = bytecode.owners().get(target.getName());
                if (targetOwner != null && !targetOwner.equals(callerOwner) && isInternal(target)) {
                    violations.add(caller.getName() + " (" + callerOwner + ") -> "
                            + target.getName() + " (" + targetOwner + "): " + dependency.getDescription());
                }
            }
        }
        violations.sort(String::compareTo);
        assertTrue(violations.isEmpty(),
                () -> "A1 cross-project internal dependencies:\n" + String.join("\n", violations));
    }
}
