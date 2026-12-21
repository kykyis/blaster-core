package io.blaster.architecture;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import io.blaster.architecture.fixtures.SignatureFixtures;
import io.blaster.architecture.fixtures.internal.InternalType;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportedSignaturesTest {
    // Scenario, provider and HTTP contracts and the documented Java entry points.
    private static final Map<String, Set<String>> SUPPORTED_PACKAGES = Map.of(
            ":blaster-api", Set.of("io.blaster.api", "io.blaster.api.action", "io.blaster.api.check",
                    "io.blaster.api.context", "io.blaster.api.data", "io.blaster.api.failure", "io.blaster.api.state"),
            ":blaster-spi", Set.of("io.blaster.spi", "io.blaster.spi.data", "io.blaster.spi.state"),
            ":blaster-http-api", Set.of("io.blaster.http.client", "io.blaster.http.failure",
                    "io.blaster.http.request", "io.blaster.http.response", "io.blaster.http.transport"),
            ":blaster-core", Set.of("io.blaster.core.lifecycle", "io.blaster.core.run",
                    "io.blaster.core.run.plan", "io.blaster.core.run.result"),
            ":blaster-bootstrap", Set.of("io.blaster.bootstrap"),
            ":blaster-config", Set.of("io.blaster.config"));
    private static final Map<String, Set<String>> ENTRY_POINTS = Map.of(
            ":blaster-cli", Set.of("io.blaster.cli.Launcher", "io.blaster.cli.OrderApplication"),
            ":blaster-http-netty", Set.of("io.blaster.http.netty.NettyHttpTransport",
                    "io.blaster.http.netty.NettyHttpSettings", "io.blaster.http.netty.TlsTrustStore"),
            ":blaster-data-local", Set.of("io.blaster.data.local.CsvDataProvider",
                    "io.blaster.data.local.JsonDataProvider", "io.blaster.data.local.GeneratorDataProvider",
                    "io.blaster.data.local.InMemoryDataProvider"),
            ":blaster-data-jdbc", Set.of("io.blaster.data.jdbc.JdbcDataProvider"));

    @Test
    void productionSignaturesExposeOnlyExternalTypes() throws IOException {
        var production = ProductionBytecode.load();
        SUPPORTED_PACKAGES
                .forEach(
                        (project,
                                packages) -> packages
                                        .forEach(packageName -> assertTrue(
                                                production.classes().stream()
                                                        .anyMatch(type -> packageName.equals(type.getPackageName())
                                                                && project
                                                                        .equals(production.owners().get(type.getName()))
                                                                && accessible(type)),
                                                () -> "A3 has no accessible types for " + project + " package "
                                                        + packageName)));
        for (var entry : ENTRY_POINTS.entrySet()) {
            for (String name : entry.getValue()) {
                assertTrue(production.classes().stream().anyMatch(type -> name.equals(type.getName())
                        && accessible(type) && entry.getKey().equals(production.owners().get(name))),
                        () -> "A3 is missing entry point " + name);
            }
        }
        assertDocumentedEntryPoints(production);
        assertSignatures(production.classes().stream()
                .filter(type -> supported(type, production.owners().get(type.getName())))
                .toList());
    }

    @Test
    void reportSupportedSurface() throws IOException {
        var production = ProductionBytecode.load();
        var signatures = new TreeSet<String>();
        for (var type : production.classes()) {
            if (supported(type, production.owners().get(type.getName()))) {
                signatures.addAll(inventory(type));
                var source = type.getSource().orElseThrow().getUri();
                signatures.addAll(recordComponents(type.getName(), Files.readAllBytes(Path.of(source))));
            }
        }

        var path = Path.of(System.getProperty("blaster.architecture.graphReport"))
                .resolveSibling("supported-signatures.txt");
        Files.createDirectories(path.getParent());
        Files.write(path, signatures);

        assertFalse(signatures.isEmpty(), "Expected supported production signatures");
        assertEquals(List.copyOf(signatures), Files.readAllLines(path));
    }

    private static Set<String> inventory(JavaClass type) {
        var signatures = new TreeSet<String>();
        signatures.add("TYPE " + type.getName() + " " + modifiers(type.getModifiers()) + " "
                + type.getTypeParameters().stream().map(parameter -> parameter.getName() + " extends "
                        + parameter.getUpperBounds().stream().map(JavaType::getName).toList()).toList());
        type.getSuperclass().ifPresent(parent -> signatures.add(type.getName() + " EXTENDS " + parent.getName()));
        type.getInterfaces().forEach(parent -> signatures.add(type.getName() + " IMPLEMENTS " + parent.getName()));
        for (var field : type.getFields()) {
            if (visible(field.getModifiers())) {
                signatures.add("FIELD " + field.getFullName() + " : " + field.getType().getName() + " "
                        + modifiers(field.getModifiers()));
            }
        }
        for (var method : type.getMethods()) {
            if (visible(method.getModifiers())) {
                signatures.add("METHOD " + method.getFullName() + " : " + method.getReturnType().getName()
                        + " " + method.getParameterTypes().stream().map(JavaType::getName).toList()
                        + " " + modifiers(method.getModifiers()) + " throws "
                        + method.getExceptionTypes().stream().map(JavaType::getName).toList()
                        + " typeParameters " + method.getTypeParameters().stream().map(parameter -> parameter.getName()
                                + " extends " + parameter.getUpperBounds().stream().map(JavaType::getName).toList())
                                .toList());
            }
        }
        for (var constructor : type.getConstructors()) {
            if (visible(constructor.getModifiers())) {
                signatures.add("CONSTRUCTOR " + constructor.getFullName() + " "
                        + constructor.getParameterTypes().stream().map(JavaType::getName).toList()
                        + " " + modifiers(constructor.getModifiers()) + " throws "
                        + constructor.getExceptionTypes().stream().map(JavaType::getName).toList()
                        + " typeParameters " + constructor.getTypeParameters().stream()
                                .map(parameter -> parameter.getName() + " extends "
                                        + parameter.getUpperBounds().stream().map(JavaType::getName).toList())
                                .toList());
            }
        }
        return signatures;
    }

    private static Set<String> recordComponents(String name, byte[] bytes) {
        var signatures = new TreeSet<String>();
        ClassFile.of().parse(bytes).findAttribute(Attributes.record()).ifPresent(record -> {
            var components = record.components();
            for (int index = 0; index < components.size(); index++) {
                var component = components.get(index);
                var generic = component.findAttribute(Attributes.signature())
                        .map(attribute -> attribute.signature().stringValue()).orElse("");
                signatures.add("RECORD_COMPONENT " + name + " " + index + " " + component.name().stringValue()
                        + " " + component.descriptor().stringValue() + " " + generic);
            }
        });
        return signatures;
    }

    @Test
    void inventoryIncludesExplicitRecordComponent() throws IOException {
        var name = SignatureFixtures.ComponentLeak.class.getName();
        try (var stream = SignatureFixtures.ComponentLeak.class.getResourceAsStream("/"
                + name.replace('.', '/') + ".class")) {
            var components = recordComponents(name, java.util.Objects.requireNonNull(stream).readAllBytes());
            assertTrue(components.stream().anyMatch(line -> line.contains(" 0 value ")));
        }
    }

    private static List<String> modifiers(Set<JavaModifier> modifiers) {
        return modifiers.stream().map(Enum::name).sorted().toList();
    }

    @Test
    void inventoryIncludesPublicRecordAccessorAndGenericSignature() {
        var fixtures = new ClassFileImporter().importClasses(
                SignatureFixtures.GenericLeak.class, SignatureFixtures.ComponentLeak.class);
        var generic = inventory(fixtures.get(SignatureFixtures.GenericLeak.class));
        var record = inventory(fixtures.get(SignatureFixtures.ComponentLeak.class));
        assertTrue(generic.stream().anyMatch(line -> line.contains("GenericLeak.leak()")
                && line.contains(InternalType.class.getName())));
        assertTrue(record.stream().anyMatch(line -> line.contains("ComponentLeak.value()")
                && line.contains(InternalType.class.getName())));
    }

    @Test
    void rejectsLeaksThroughNestedGenericsAndRecordComponents() {
        var fixtures = new ClassFileImporter().importClasses(
                SignatureFixtures.GenericLeak.class, SignatureFixtures.ComponentLeak.class, InternalType.class);
        var failure = assertThrows(AssertionError.class, () -> assertSignatures(List.of(
                fixtures.get(SignatureFixtures.GenericLeak.class),
                fixtures.get(SignatureFixtures.ComponentLeak.class))));
        assertTrue(failure.getMessage().contains("GenericLeak.leak()"));
        assertTrue(failure.getMessage().contains("ComponentLeak.value()"));
        assertTrue(failure.getMessage().contains(InternalType.class.getName()));
    }

    @Test
    void allowsInternalUseInBodiesAndPackagePrivateConstructors() {
        var fixtures = new ClassFileImporter().importClasses(SignatureFixtures.BodyAndConstructor.class,
                InternalType.class);
        assertSignatures(List.of(fixtures.get(SignatureFixtures.BodyAndConstructor.class)));
    }

    @Test
    void publicImplementationOutsideTheSupportedSurfaceStillFollowsA1AndA2() {
        var fixtures = new ClassFileImporter().importClasses(
                SignatureFixtures.class, SignatureFixtures.ComponentLeak.class, InternalType.class);
        var implementation = fixtures.get(SignatureFixtures.ComponentLeak.class);
        var bytecode = new ProductionBytecode(fixtures, Map.of(
                SignatureFixtures.class.getName(), ":blaster-core",
                implementation.getName(), ":blaster-core", InternalType.class.getName(), ":blaster-http-netty"));
        assertTrue(accessible(implementation));
        assertFalse(supported(implementation, ":blaster-core"));
        assertThrows(AssertionError.class, () -> InternalBoundariesTest.assertNoViolations(bytecode));
        assertThrows(AssertionError.class, () -> DependencyBoundariesTest.assertAllowed(bytecode));
    }

    private static boolean supported(JavaClass type, String project) {
        return accessible(type) && (SUPPORTED_PACKAGES.getOrDefault(project, Set.of()).contains(type.getPackageName())
                || supportedEntryPoint(type, ENTRY_POINTS.getOrDefault(project, Set.of())));
    }

    private static boolean supportedEntryPoint(JavaClass type, Set<String> entryPoints) {
        return entryPoints.contains(type.getName())
                || type.getEnclosingClass().map(parent -> supportedEntryPoint(parent, entryPoints)).orElse(false);
    }

    private static void assertDocumentedEntryPoints(ProductionBytecode production) {
        var documented = Map.of(
                "io.blaster.config.ScenarioRegistry", ":blaster-config",
                "io.blaster.config.ScenarioRegistry$Registration", ":blaster-config",
                "io.blaster.http.netty.NettyHttpTransport", ":blaster-http-netty",
                "io.blaster.http.netty.NettyHttpSettings", ":blaster-http-netty",
                "io.blaster.data.local.CsvDataProvider", ":blaster-data-local",
                "io.blaster.data.local.GeneratorDataProvider$Settings", ":blaster-data-local",
                "io.blaster.data.jdbc.JdbcDataProvider$Settings", ":blaster-data-jdbc");
        for (var entry : documented.entrySet()) {
            assertTrue(production.classes().stream().anyMatch(type -> entry.getKey().equals(type.getName())
                    && entry.getValue().equals(production.owners().get(type.getName()))
                    && supported(type, entry.getValue())),
                    () -> "A3 omits documented Java entry point " + entry.getKey());
        }
    }

    private static boolean accessible(JavaClass type) {
        return visible(type.getModifiers()) && type.getEnclosingClass().map(SupportedSignaturesTest::accessible)
                .orElse(true);
    }

    private static boolean visible(Set<JavaModifier> modifiers) {
        return modifiers.contains(JavaModifier.PUBLIC) || modifiers.contains(JavaModifier.PROTECTED);
    }

    private static void assertSignatures(List<JavaClass> surface) {
        var violations = new TreeSet<String>();
        for (JavaClass type : surface) {
            var name = type.getName();
            type.getSuperclass().ifPresent(parent -> inspect(violations, name, parent));
            type.getInterfaces().forEach(parent -> inspect(violations, name, parent));
            type.getTypeParameters().forEach(parameter -> inspect(violations, name, parameter));
            type.getAnnotations().forEach(annotation -> inspect(violations, name, annotation.getRawType()));
            for (var field : type.getAllFields()) {
                if (visible(field.getModifiers())) {
                    inspect(violations, field.getFullName(), field.getType());
                    field.getAnnotations()
                            .forEach(annotation -> inspect(violations, field.getFullName(), annotation.getRawType()));
                }
            }
            // Public record accessors and canonical constructors expose the component types.
            for (var member : Stream.concat(type.getAllMethods().stream(), type.getConstructors().stream()).toList()) {
                if (visible(member.getModifiers())) {
                    var declaration = member.getFullName();
                    member.getAllInvolvedRawTypes().forEach(raw -> inspect(violations, declaration, raw));
                    member.getExceptionTypes().forEach(thrown -> inspect(violations, declaration, thrown));
                    member.getAnnotations()
                            .forEach(annotation -> inspect(violations, declaration, annotation.getRawType()));
                    member.getParameterAnnotations().forEach(annotations -> annotations.forEach(
                            annotation -> inspect(violations, declaration, annotation.getRawType())));
                }
            }
        }
        assertTrue(violations.isEmpty(), () -> "A3 internal types in supported signatures:\n"
                + String.join("\n", violations));
    }

    private static void inspect(Collection<String> violations, String declaration, JavaType type) {
        for (var raw : type.getAllInvolvedRawTypes()) {
            var base = raw.isArray() ? raw.getBaseComponentType() : raw;
            if (InternalBoundariesTest.isInternal(base)) {
                violations.add(declaration + " exposes " + base.getName());
            }
        }
    }
}
