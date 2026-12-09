package io.blaster.cli;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

final class StarterProject {
    private static final String RESOURCES = "starter/";

    private StarterProject() {
    }

    static void create(Path project) throws IOException {
        var location = StarterProject.class.getProtectionDomain().getCodeSource().getLocation();
        List<Path> jars;
        try {
            var launcher = Path.of(location.toURI());
            if (!Files.isRegularFile(launcher)) {
                throw new IOException("Run init from an installed Blaster distribution");
            }
            try (var files = Files.list(launcher.getParent())) {
                jars = files.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".jar"))
                        .sorted().toList();
            }
        } catch (URISyntaxException | IllegalArgumentException invalid) {
            throw new IOException("Cannot locate the installed Blaster libraries", invalid);
        }
        create(project, jars);
    }

    static void create(Path project, List<Path> jars) throws IOException {
        var created = new ArrayList<Path>();
        mkdir(project, created);
        try {
            var sources = project.resolve("src");
            var libraries = project.resolve("lib");
            mkdir(sources, created);
            mkdir(libraries, created);
            for (var file : List.of("build.sh", "build.bat", "run.yaml", "README.md")) {
                copyTemplate(file, project.resolve(file), created);
            }
            for (var source : List.of("StarterApplication.java", "StarterScenario.java")) {
                copyTemplate(source, sources.resolve(source), created);
            }
            for (var jar : jars) {
                try (var input = Files.newInputStream(jar)) {
                    copy(input, libraries.resolve(jar.getFileName()), created);
                }
            }
        } catch (IOException | RuntimeException failure) {
            for (var item : created.reversed()) {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
    }

    private static void mkdir(Path path, List<Path> created) throws IOException {
        Files.createDirectory(path);
        created.add(path);
    }

    private static void copyTemplate(String name, Path target, List<Path> created) throws IOException {
        try (var source = StarterProject.class.getResourceAsStream(RESOURCES + name)) {
            if (source == null) {
                throw new IOException("Starter template is missing: " + name);
            }
            copy(source, target, created);
        }
    }

    private static void copy(InputStream input, Path target, List<Path> created) throws IOException {
        try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            created.add(target);
            input.transferTo(output);
        }
    }
}
