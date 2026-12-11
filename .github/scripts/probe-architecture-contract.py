#!/usr/bin/env python3
"""Exercise the actual Gradle architecture checks in an isolated checkout."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


def append(path, text):
    with path.open("a", encoding="utf-8") as stream:
        stream.write("\n" + text + "\n")


def run(root, label, tasks, expected=None):
    command = [str(root / "gradlew"), "--no-daemon", "--console=plain", *tasks]
    result = subprocess.run(command, cwd=root, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, check=False)
    if expected is None:
        passed = result.returncode == 0
    else:
        passed = result.returncode != 0 and expected in result.stdout
    if not passed:
        print(result.stdout, flush=True)
        raise RuntimeError(f"{label}: unexpected Gradle result {result.returncode}")
    print(f"PASS: {label}", flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        append(Path(summary), f"- PASS: {label}")


def main():
    source = Path(__file__).resolve().parents[2]
    with tempfile.TemporaryDirectory(prefix="blaster-architecture-") as directory:
        root = Path(directory) / "checkout"
        shutil.copytree(source, root, ignore=shutil.ignore_patterns(".git", ".gradle", "build"))
        contract = root / "architecture-tests/project-dependencies.properties"
        settings = root / "settings.gradle"
        api = root / "blaster-api/build.gradle"
        original_contract = contract.read_text(encoding="utf-8")
        original_settings = settings.read_text(encoding="utf-8")
        original_api = api.read_text(encoding="utf-8")
        task = [":architecture-tests:verifyDeclaredDependencies"]

        append(api, "dependencies { implementation project(':blaster-http-api') }")
        run(root, "unused forbidden compile edge", task, "Forbidden declared project dependencies:")
        api.write_text(original_api, encoding="utf-8")

        append(api, "dependencies { testImplementation project(':blaster-http-api') }")
        run(root, "test-only edge excluded", task)
        api.write_text(original_api, encoding="utf-8")

        append(settings, "include 'architecture-fixture'")
        fixture = root / "architecture-fixture"
        fixture.mkdir()
        (fixture / "build.gradle").write_text("plugins { id 'java-library' }\n", encoding="utf-8")
        run(root, "unclassified Java project", task, "unclassified [:architecture-fixture]")
        java = fixture / "src/main/java/fixture/Probe.java"
        java.parent.mkdir(parents=True)
        java.write_text("package fixture; public class Probe {}\n", encoding="utf-8")
        contract.write_text(original_contract + ":architecture-fixture=|||other\n", encoding="utf-8")
        run(root, "registered project included in bytecode", [":architecture-tests:test"])
        settings.write_text(original_settings, encoding="utf-8")
        run(root, "absent contract project", task, "Architecture contract references absent project: :architecture-fixture")
        contract.write_text(original_contract, encoding="utf-8")
        run(root, "existing direct edges and transitive classpaths", task)

        local = root / "blaster-data-local/build.gradle"
        original_local = local.read_text(encoding="utf-8")
        original_edge = ":blaster-data-local=:blaster-api,:blaster-spi|:blaster-api,:blaster-spi||adapter"
        restricted_edge = ":blaster-data-local=:blaster-api,:blaster-spi|:blaster-spi||adapter"
        if original_contract.count(original_edge) != 1:
            raise RuntimeError("Transitive fixture contract must be updated")
        contract.write_text(original_contract.replace(original_edge, restricted_edge), encoding="utf-8")
        append(local, """
tasks.register('assertTransitiveApi') {
    doLast {
        def ids = configurations.compileClasspath.incoming.resolutionResult.allComponents*.id
        if (!ids.any { it instanceof org.gradle.api.artifacts.component.ProjectComponentIdentifier &&
                it.projectPath == ':blaster-api' }) {
            throw new GradleException('Expected transitive blaster-api on compileClasspath')
        }
        if (configurations.api.dependencies.withType(ProjectDependency).any { it.path == ':blaster-api' } ||
                configurations.implementation.dependencies.withType(ProjectDependency).any { it.path == ':blaster-api' }) {
            throw new GradleException('Expected no direct blaster-api declaration')
        }
    }
}
""")
        run(root, "allowed transitive API without direct declaration",
            task + [":blaster-data-local:assertTransitiveApi", ":architecture-tests:test"])
        append(local, "dependencies { implementation project(':blaster-api') }")
        run(root, "forbidden direct declaration of transitive API", task,
            ":blaster-data-local implementation :blaster-api 1")
        local.write_text(original_local, encoding="utf-8")
        contract.write_text(original_contract, encoding="utf-8")

        adapter_edge = ":blaster-data-local=:blaster-api,:blaster-spi|:blaster-api,:blaster-spi||adapter"
        allowed_adapter_edge = adapter_edge.replace("|:blaster-api,:blaster-spi|",
            "|:blaster-api,:blaster-spi,:blaster-data-jdbc|")
        if original_contract.count(adapter_edge) != 1:
            raise RuntimeError("Adapter fixture contract must be updated")
        contract.write_text(original_contract.replace(adapter_edge, allowed_adapter_edge), encoding="utf-8")
        append(local, "dependencies { implementation project(':blaster-data-jdbc') }")
        run(root, "adapter isolation despite allowed declared edge", task,
            ":blaster-data-local implementation :blaster-data-jdbc 1")
        local.write_text(original_local, encoding="utf-8")
        contract.write_text(original_contract, encoding="utf-8")


if __name__ == "__main__":
    main()
