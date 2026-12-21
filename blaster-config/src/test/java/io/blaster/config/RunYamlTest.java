package io.blaster.config;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.core.run.plan.ProfilePart;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RunYamlTest {
    static final String VALID = """
            schemaVersion: 1
            maxActiveUsers: 4
            scenarios:
              - name: orders
                scenario: create-and-confirm
                model: {type: closed, vus: 2, duration: 30s}
            """;

    @TempDir
    Path temp;

    @io.blaster.api.Disabled("Maintenance")
    private static final class DisabledExample {
    }

    @Test
    void replacesClosedSegmentsUsingTheTypeInheritedFromYamlAndJson() throws Exception {
        var patch = new ModelSettings(null, null, null, null, null, null,
                List.of(new ProfilePart.Ramp(3, Duration.ofSeconds(2))));
        var file = write(VALID.replace("vus: 2, duration: 30s",
                "startVus: 1, segments: [{kind: hold, duration: 30s}, {kind: step, toVus: 4}, {kind: hold, duration: 10s}]"));
        var yamlPlan = prepareSegments(file, patch);
        assertEquals(2, yamlPlan.closedProfile().targetAt(1_000_000_000L));
        assertEquals(3, yamlPlan.closedProfile().peakUsers());
        assertEquals(Duration.ofSeconds(2), yamlPlan.profileDuration());

        Files.writeString(temp.resolve("profile.json"), """
                {"schemaVersion":1,"scenarios":[{"name":"orders","path":"%s"}],
                 "model":{"type":"closed","startVus":1,"segments":[{"kind":"hold","duration":"30s"}]}}
                """.formatted(RunYamlTest.class.getName()));
        write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        assertEquals(yamlPlan.closedProfile(), prepareSegments(file, patch).closedProfile());

        var fractional = new ModelSettings(null, null, null, null, null, null,
                List.of(new ProfilePart.Ramp(new BigDecimal("2.5"), Duration.ofSeconds(2))));
        var failure = assertThrows(ConfigException.class, () -> prepareSegments(file, fractional));
        assertEquals("/scenarios/0/model/segments/0/toVus", failure.pointer());
        assertTrue(failure.getMessage().contains("Java override"));
    }

    @Test
    void usesOpenRateUnitsForInheritedAndExplicitlySwitchedSegmentTypes() throws Exception {
        var parts = List.<ProfilePart>of(new ProfilePart.Ramp(new BigDecimal("2.5"), Duration.ofSeconds(2)));
        var file = write(VALID.replace("type: closed, vus: 2, duration: 30s",
                "type: open, startUsersPerSecond: 0.5, segments: [{kind: hold, duration: 30s}]"));
        var inherited = new ModelSettings(null, null, null, null, null, null, parts);
        var inheritedPlan = prepareSegments(file, inherited);
        assertEquals(3, inheritedPlan.openProfile().total());
        assertEquals(Duration.ofSeconds(2), inheritedPlan.profileDuration());

        write(VALID.replace("vus: 2, duration: 30s", "startVus: 1, segments: [{kind: hold, duration: 30s}]"));
        var switchToOpen = new ModelSettings(ModelSettings.Type.OPEN, null, null, null, null, new BigDecimal("0.5"),
                parts);
        assertEquals(inheritedPlan.openProfile().offsetOf(0),
                prepareSegments(file, switchToOpen).openProfile().offsetOf(0));

        Files.writeString(temp.resolve("profile.json"), """
                {"schemaVersion":1,"scenarios":[{"name":"orders","path":"%s","tph":3600}],
                 "model":{"type":"open","startPercent":100,"segments":[{"kind":"hold","duration":"30s"}]}}
                """.formatted(RunYamlTest.class.getName()));
        write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var percent = new ModelSettings(null, null, null, null, null, null,
                List.of(new ProfilePart.Ramp(300, Duration.ofSeconds(1))));
        assertEquals(2, prepareSegments(file, percent).openProfile().total());
    }

    private RunPlan prepareSegments(Path file, ModelSettings patch) {
        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                new ScenarioPlan("create-and-confirm", user -> fail()), List.of(), RunYamlTest.class));
        return RunConfiguration.prepare(file, registry, new Bootstrap(), key -> null, Map.of("orders", patch)).plan();
    }

    @Test
    void compilesPercentageProfilesFromEachScenariosExactHourlyRate() throws Exception {
        var path = temp.resolve("profile.json");
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var json = percentageProfile();
        Files.writeString(path, json);
        var config = RunYaml.read(file);
        assertEquals(83, config.entries().get(0).model().open().total());
        assertEquals(34, config.entries().get(1).model().open().total());

        var descending = "{\"kind\":\"ramp\",\"toPercent\":250,\"duration\":\"2h\"},"
                + "{\"kind\":\"ramp\",\"toPercent\":150,\"duration\":\"1h\"},"
                + "{\"kind\":\"ramp\",\"toPercent\":100,\"duration\":\"1h\"}";
        Files.writeString(path, json.replace("{\"kind\":\"hold\",\"duration\":\"1h\"}", descending));
        assertEquals(4, RunYaml.read(file).entries().getFirst().model().open().duration().toHours());

        var steps = java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(index -> "{\"kind\":\"step\",\"toPercent\":" + (index * 100)
                        + "},{\"kind\":\"hold\",\"duration\":\"1h\"}")
                .collect(java.util.stream.Collectors.joining(","));
        Files.writeString(path, json.replace("{\"kind\":\"hold\",\"duration\":\"1h\"}", steps));
        var profile = RunYaml.read(file).entries().getFirst().model().open();
        assertEquals(5, profile.duration().toHours());
        assertEquals(83 * 15, profile.total());
    }

    @Test
    void rejectsHourlyRatesForClosedProfiles() throws Exception {
        var path = temp.resolve("profile.json");
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var json = percentageProfile();
        Files.writeString(path,
                json.replace(
                        "\"type\":\"open\",\"startPercent\":100,\"segments\":[{\"kind\":\"hold\",\"duration\":\"1h\"}]",
                        "\"type\":\"closed\",\"vus\":2,\"duration\":\"1h\""));
        assertEquals("/scenarios/0/tph", assertThrows(ConfigException.class, () -> RunYaml.read(file)).pointer());
    }

    private static String percentageProfile() {
        return """
                {"schemaVersion":1,"scenarios":[{"name":"first","path":"example.Work","tph":83},
                 {"name":"second","path":"example.Work","tph":34}],
                 "model":{"type":"open","startPercent":100,"segments":[{"kind":"hold","duration":"1h"}]}}
                """;
    }

    @Test
    void appliesTypedJavaDefaultsBeforeFilesAndExplicitOverridesAfterFiles() throws Exception {
        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                new io.blaster.core.run.plan.ScenarioPlan("create-and-confirm", user -> fail()),
                java.util.List.of(), RunYamlTest.class, ModelSettings.closed(1, Duration.ofSeconds(2))));
        var file = write(VALID.replace("type: closed, vus: 2, duration: 30s", "vus: 2"));
        var bootstrap = new io.blaster.bootstrap.Bootstrap();
        var prepared = RunConfiguration.prepare(file, registry, bootstrap, key -> null,
                java.util.Map.of("orders", ModelSettings.duration(Duration.ofSeconds(3))));
        assertEquals(2, prepared.plan().settings().users());
        assertEquals(Duration.ofSeconds(3), prepared.plan().profileDuration());
    }

    @Test
    void rejectsIncompatibleJavaOverrides() throws Exception {
        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                new ScenarioPlan("create-and-confirm", user -> fail()),
                List.of(), RunYamlTest.class, ModelSettings.closed(1, Duration.ofSeconds(2))));
        var file = write(VALID);
        var bootstrap = new Bootstrap();
        Files.writeString(file, VALID.replace("type: closed, vus: 2", "type: open, usersPerSecond: 4"));
        var incompatible = new ModelSettings(null, 2, null, null, null, null, null);
        var failure = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(file, registry, bootstrap,
                key -> null, java.util.Map.of("orders", incompatible)));
        assertEquals("/scenarios/0/model/vus", failure.pointer());
        assertTrue(failure.getMessage().contains("Java override"));
    }

    @Test
    void inheritsModelFieldsAndReplacesSegmentsAsAWhole() throws Exception {
        var profile = temp.resolve("profile.json");
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var json = inheritedProfile();
        Files.writeString(profile, json);
        assertEquals(Duration.ofSeconds(3), RunYaml.read(file).openProfile().duration());
        Files.writeString(profile, json.replace("\"startUsersPerSecond\":2",
                "\"segments\":[{\"kind\":\"hold\",\"duration\":\"5s\"}]"));
        assertEquals(Duration.ofSeconds(5), RunYaml.read(file).openProfile().duration());
    }

    @Test
    void rejectsIncompatibleInheritedModelFieldsAndEmptySegments() throws Exception {
        var profile = temp.resolve("profile.json");
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var json = inheritedProfile();

        Files.writeString(profile, json.replace("\"startUsersPerSecond\":2", "\"type\":\"closed\""));
        var invalid = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(profile, invalid.source());
        assertEquals("/scenarios/0/model/vus", invalid.pointer());

        Files.writeString(profile, json.replace("\"startUsersPerSecond\":2", "\"segments\":[]"));
        assertEquals("/scenarios/0/model/segments",
                assertThrows(ConfigException.class, () -> RunYaml.read(file)).pointer());
    }

    private static String inheritedProfile() {
        return """
                {"schemaVersion":1,"model":{"type":"open","startUsersPerSecond":1,
                   "segments":[{"kind":"ramp","toUsersPerSecond":4,"duration":"1s"},{"kind":"hold","duration":"2s"}]},
                 "scenarios":[{"name":"work","path":"example.Work","model":{"startUsersPerSecond":2}}]}
                """;
    }

    @Test
    void excludesDisabledClassesBeforeCompilingTheirLoad() throws Exception {
        var path = temp.resolve("profile.json");
        var first = """
                {"name":"off","path":"%s","model":{"type":"closed","vus":99,"duration":"1s"}}
                """.formatted(DisabledExample.class.getName()).strip();
        var second = """
                {"name":"on","path":"%s","model":{"type":"open","usersPerSecond":2,"duration":"1s"}}
                """.formatted(RunYamlTest.class.getName()).strip();
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profile.json\n");
        var registry = ScenarioRegistry.registered(
                new ScenarioRegistry.Registration(new io.blaster.core.run.plan.ScenarioPlan("off", user -> fail()),
                        java.util.List.of(), DisabledExample.class),
                new ScenarioRegistry.Registration(new io.blaster.core.run.plan.ScenarioPlan("on", user -> fail()),
                        java.util.List.of(), RunYamlTest.class));
        Files.writeString(path, "{\"schemaVersion\":1,\"scenarios\":[" + first + "," + second + "]}");
        var plan = RunConfiguration.prepare(file, registry, new io.blaster.bootstrap.Bootstrap()).plan();
        assertEquals(java.util.Map.of("off", "Maintenance"), plan.excludedScenarios());
        assertEquals("on", plan.selectedScenario().id());
        Files.writeString(path, "{\"schemaVersion\":1,\"scenarios\":[" + first + "]}");
        var failure = assertThrows(ConfigException.class,
                () -> RunConfiguration.prepare(file, registry, new io.blaster.bootstrap.Bootstrap()));
        assertEquals("/scenarios", failure.pointer());
        assertTrue(failure.getMessage().contains("No enabled scenarios"));
    }

    @Test
    void resolvesExternalProfileRelativeToYamlAndUsesItsDiagnosticSource() throws Exception {
        var path = Files.createDirectory(temp.resolve("profiles")).resolve("orders.json");
        var json = """
                {"schemaVersion":1,"scenarios":[{"name":"imported","path":"%s",
                 "model":{"type":"open","usersPerSecond":2.5,"duration":"1s"}}]}
                """.formatted(RunYamlTest.class.getName());
        Files.writeString(path, json);
        var file = write("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: profiles/orders.json\n");
        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(
                new io.blaster.core.run.plan.ScenarioPlan("work", user -> fail()), java.util.List.of(),
                RunYamlTest.class));
        assertEquals(2, registry.resolvePlan(RunYaml.read(file)).openProfile().total());

        Files.writeString(path, json.replace(RunYamlTest.class.getName(), "unknown.Type"));
        var unknown = assertThrows(ConfigException.class, () -> registry.resolvePlan(RunYaml.read(file)));
        assertEquals(path, unknown.source());
        assertEquals("/scenarios/0/path", unknown.pointer());
        Files.writeString(path, json.replace("\"name\":\"imported\"", "\"name\":\"imported\",\"name\":\"duplicate\""));
        assertEquals(path, assertThrows(ConfigException.class, () -> RunYaml.read(file)).source());
    }

    @Test
    void rejectsMultipleOrRemoteProfileSources() throws Exception {
        reject(VALID + "profile: profiles/orders.json\n", "/profile");
        reject("schemaVersion: 1\nmaxActiveUsers: 4\nprofile: https://example.invalid/profile.json\n", "/profile");
    }

    @Test
    void resolvesAnEntireEnvironmentReferenceOnceAndMasksItsValue() throws Exception {
        var yaml = VALID + "clients: {orders: {protocol: http, baseUrl: '${ORDERS_URL}'}}\n";
        var file = write(yaml);
        var unknown = assertThrows(ConfigException.class, () -> RunYaml.read(file, key -> null));
        assertEquals("/clients/orders/baseUrl", unknown.pointer());
        assertTrue(unknown.getMessage().contains("ORDERS_URL"));
        var resolved = RunYaml.read(file, key -> {
            assertEquals("ORDERS_URL", key);
            return "${SECRET}";
        });
        assertEquals("${SECRET}", resolved.clients().get("orders").baseUrl());
        assertFalse(resolved.toString().contains("SECRET"));
        var registry = new ScenarioRegistry(java.util.List.of(
                new io.blaster.core.run.plan.ScenarioPlan("create-and-confirm", user -> fail())));
        var invalid = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(file, registry,
                new io.blaster.bootstrap.Bootstrap(), key -> "${SECRET}"));
        assertEquals("/clients/orders/baseUrl", invalid.pointer());
        assertTrue(invalid.getMessage().contains("ORDERS_URL"));
        assertFalse(invalid.getMessage().contains("SECRET"));
    }

    @Test
    void compilesWeightedClosedAndOpenGroups() throws Exception {
        var yaml = weightedGroups();
        var registry = new ScenarioRegistry(
                java.util.List.of(new io.blaster.core.run.plan.ScenarioPlan("work", user -> fail())));
        var closed = registry.resolvePlan(RunYaml.read(write(yaml))).schedules();
        assertEquals(java.util.List.of(2, 1, 0), closed.stream().map(item -> item.targetAt(0)).toList());

        var open = registry.resolvePlan(RunYaml.read(write(yaml.replace("closed, vus: 3", "open, usersPerSecond: 6"))))
                .schedules();
        assertEquals(java.util.List.of(4L, 2L, 0L), open.stream().map(item -> item.arrivals().total()).toList());
    }

    @Test
    void rejectsDuplicateGroupMembersAndNegativeWeights() throws Exception {
        var yaml = weightedGroups();
        var duplicate = assertThrows(ConfigException.class, () -> RunYaml.read(write(yaml + """
                  - name: repeated
                    model: {type: closed, vus: 1, duration: 1s}
                    members: {first: 1}
                """)));
        assertEquals("/groups/1/members/first", duplicate.pointer());
        reject(yaml.replace("second: 1", "second: -1"), "/groups/0/members/second");
    }

    private static String weightedGroups() {
        return """
                schemaVersion: 1
                maxActiveUsers: 4
                scenarios:
                  - {name: first, scenario: work}
                  - {name: second, scenario: work}
                  - {name: zero, scenario: work}
                groups:
                  - name: orders
                    model: {type: closed, vus: 3, duration: 1s}
                    members: {second: 1, first: 2, zero: 0}
                """;
    }

    @Test
    void distinguishesEmptyGroupsFromGroupsWithOnlyDisabledMembers() throws Exception {
        var yaml = """
                schemaVersion: 1
                maxActiveUsers: 4
                scenarios:
                  - {name: inactive, scenario: inactive}
                  - {name: active, scenario: active, model: {type: closed, vus: 1, duration: 1s}}
                groups:
                  - name: skipped
                    model: {type: closed, vus: 99, duration: 1s}
                    members: {inactive: 0}
                """;
        var registry = ScenarioRegistry.registered(
                new ScenarioRegistry.Registration(new ScenarioPlan("inactive", user -> fail()), List.of(),
                        DisabledExample.class),
                new ScenarioRegistry.Registration(new ScenarioPlan("active", user -> fail()), List.of(),
                        RunYamlTest.class));
        var bootstrap = new Bootstrap();
        var plan = RunConfiguration.prepare(write(yaml), registry, bootstrap).plan();

        assertEquals(Map.of("inactive", "Maintenance"), plan.excludedScenarios());
        assertEquals("active", plan.selectedScenario().id());

        var empty = assertThrows(ConfigException.class,
                () -> RunConfiguration.prepare(write(yaml.replace("{inactive: 0}", "{}")), registry, bootstrap));
        assertEquals("/groups/0/members", empty.pointer());
        assertTrue(empty.getMessage().contains("At least one weight must be positive"));
    }

    @Test
    void bindsDistinctInstancesOfOneRegistrationAndLocatesErrors() throws Exception {
        var yaml = VALID + """
                  - name: browsing
                    scenario: create-and-confirm
                    model: {type: open, usersPerSecond: 2, duration: 2s}
                """;
        var config = RunYaml.read(write(yaml));
        var registry = new ScenarioRegistry(java.util.List.of(
                new io.blaster.core.run.plan.ScenarioPlan("create-and-confirm", user -> fail())));
        var plan = registry.resolvePlan(config);
        assertEquals(java.util.List.of("orders", "browsing"),
                plan.schedules().stream().map(io.blaster.core.run.plan.ScenarioSchedule::scenarioId).toList());
        assertEquals(2, plan.schedules().getLast().open().duration().toSeconds());
        var duplicate = assertThrows(ConfigException.class,
                () -> RunYaml.read(write(yaml.replace("browsing", "orders"))));
        assertEquals("/scenarios/1/name", duplicate.pointer());
        var unknown = assertThrows(ConfigException.class, () -> registry.resolvePlan(RunYaml.read(
                write(yaml.replace("browsing\n    scenario: create-and-confirm", "browsing\n    scenario: other")))));
        assertEquals("/scenarios/1/scenario", unknown.pointer());
    }

    @Test
    void composesAndRepeatsStaircases() throws Exception {
        var staircase = VALID.replace("vus: 2, duration: 30s",
                "startVus: 1, segments: [{kind: hold, duration: 1s}, {kind: step, toVus: 2}, "
                        + "{kind: ramp, toVus: 4, duration: 1s}], repeat: {count: 2}");
        var closed = RunYaml.read(write(staircase)).closedProfile();
        assertEquals(2, closed.targetAt(1_000_000_000));
        assertEquals(3, closed.targetAt(1_500_000_000));
        assertEquals(1, closed.targetAt(2_000_000_000));
        assertEquals(Duration.ofSeconds(4), closed.duration());
        reject(staircase.replace("count: 2", "count: 0"), "/scenarios/0/model/repeat/count");
    }

    @Test
    void composesAndRepeatsSpikes() throws Exception {
        var spike = VALID.replace("type: closed, vus: 2, duration: 30s",
                "type: open, startUsersPerSecond: 0.4, segments: [{kind: hold, duration: 1s}, "
                        + "{kind: step, toUsersPerSecond: 1.6}, {kind: hold, duration: 500ms}, "
                        + "{kind: step, toUsersPerSecond: 0.4}, {kind: hold, duration: 500ms}], repeat: {duration: 3s}");
        var open = RunYaml.read(write(spike)).openProfile();
        assertEquals(1_062_500_000, open.offsetOf(0));
        assertEquals(2_250_000_000L, open.offsetOf(1));
        reject(spike.replace("repeat: {duration: 3s}", "repeat: {duration: 3s, count: 2}"),
                "/scenarios/0/model/repeat");
    }

    @Test
    void compilesOpenRampsAndPlateausAndAddressesWrongUnits() throws Exception {
        var ramp = VALID.replace("type: closed, vus: 2, duration: 30s",
                "type: open, startUsersPerSecond: 0, segments: [{kind: ramp, toUsersPerSecond: 2, duration: 2s}]");
        var profile = RunYaml.read(write(ramp)).openProfile();
        assertEquals(1_000_000_000, profile.offsetOf(0));
        assertEquals(1_732_050_808, profile.offsetOf(1));
        var hold = ramp.replace("startUsersPerSecond: 0", "startUsersPerSecond: 1.5")
                .replace("kind: ramp, toUsersPerSecond: 2", "kind: hold");
        assertEquals(3, RunYaml.read(write(hold)).openProfile().total());
        reject(ramp.replace("toUsersPerSecond: 2", "toVus: 2"), "/scenarios/0/model/segments/0/toVus");
    }

    @Test
    void acceptsFractionalOpenRatesAndRejectsClosedUnits() throws Exception {
        var yaml = VALID.replace("type: closed, vus: 2", "type: open, usersPerSecond: 2.5");
        var profile = RunYaml.read(write(yaml)).openProfile();
        assertEquals(200_000_000L, profile.offsetOf(0));
        reject(yaml.replace("usersPerSecond: 2.5", "vus: 2"), "/scenarios/0/model/vus");
    }

    @Test
    void compilesClosedRampsAndPlateausAndAddressesWrongUnits() throws Exception {
        var ramp = VALID.replace("vus: 2, duration: 30s",
                "startVus: 0, segments: [{kind: ramp, toVus: 4, duration: 1s}]");
        var profile = RunYaml.read(write(ramp)).closedProfile();
        assertEquals(2, profile.targetAt(500_000_000));
        var down = ramp.replace("startVus: 0", "startVus: 4").replace("toVus: 4", "toVus: 0");
        assertEquals(2, RunYaml.read(write(down)).closedProfile().targetAt(500_000_000));
        var hold = ramp.replace("startVus: 0", "startVus: 3").replace("kind: ramp, toVus: 4", "kind: hold");
        assertEquals(3, RunYaml.read(write(hold)).closedProfile().targetAt(500_000_000));
        reject(ramp.replace("toVus: 4", "toUsersPerSecond: 4"), "/scenarios/0/model/segments/0/toUsersPerSecond");
    }

    @Test
    void readsInlineClosedSettingsWithFieldLocations() throws Exception {
        var config = RunYaml.read(write(VALID));
        assertEquals("orders", config.name());
        assertEquals("create-and-confirm", config.scenario());
        assertEquals(2, config.users());
        assertEquals(4, config.maxActiveUsers());
        assertEquals(Duration.ofSeconds(30), config.duration());
        assertEquals(6, config.positions().get("/scenarios/0/model/vus").line());
    }

    @Test
    void attachesSourcesToSyntaxAndReadErrors() throws Exception {
        var invalid = write("scenarios: [");
        assertEquals(invalid, assertThrows(ConfigException.class, () -> RunYaml.read(invalid)).source());
        var missing = temp.resolve("missing.yaml");
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(missing));
        assertEquals(missing, failure.source());
        assertEquals("", failure.pointer());
    }

    @Test
    void reportsTheFirstUnknownNestedFieldAtItsSourcePosition() throws Exception {
        var yaml = VALID.replace("duration: 30s", "duration: 30s, 'extra/~': 1, later: 2");
        var file = write(yaml);

        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));

        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(file, failure.source());
        assertEquals("/scenarios/0/model/extra~1~0", failure.pointer());
        assertEquals(6, failure.line());
    }

    @Test
    void rejectsUnsupportedStructureWithPointers() throws Exception {
        reject(VALID.replace("schemaVersion: 1", "schemaVersion: 2"), "/schemaVersion");
        reject(VALID.replace("schemaVersion: 1", "schemaVersion: 1\nschemaVersion: 1"), "/schemaVersion");
        reject(VALID.replace("vus: 2", "vus: -2"), "/scenarios/0/model/vus");
        reject(VALID.replace("duration: 30s", "duration: 30s, 'extra/~': 1"), "/scenarios/0/model/extra~1~0");
        reject(VALID + "---\n" + VALID, "");
        reject("deep: " + "[".repeat(65) + "0" + "]".repeat(65), "");
        reject("#" + "x".repeat(1_048_576), "");
    }

    @Test
    void rejectsClosedUsersAboveTheRunLimit() throws Exception {

        var semantic = assertThrows(ConfigException.class,
                () -> RunYaml.read(write(VALID.replace("vus: 2", "vus: 5"))));
        assertEquals(ConfigException.Kind.SEMANTIC, semantic.kind());
        assertEquals("/scenarios/0/model/vus", semantic.pointer());
    }

    @Test
    void rejectsAnUnusedAnchorAtItsSourcePosition() throws Exception {
        rejectYamlFeature(VALID.replace("maxActiveUsers: 4", "maxActiveUsers: &cap 4"), "&cap", "anchors");
    }

    @Test
    void rejectsAScalarAliasAtTheUseSite() throws Exception {
        var yaml = VALID.replace("maxActiveUsers: 4", "maxActiveUsers: &cap 4").replace("vus: 2", "vus: *cap");
        rejectYamlFeature(yaml, "*cap", "aliases");
    }

    @Test
    void rejectsACollectionAliasAtTheUseSite() throws Exception {
        var yaml = VALID.replace("model: {", "model: &closed {") + "clients: *closed\n";
        rejectYamlFeature(yaml, "*closed", "aliases");
    }

    @Test
    void acceptsAnchorAndAliasCharactersInCommentsAndQuotedValues() throws Exception {
        var yaml = VALID.replace("name: orders", "name: 'orders & *' # &anchor *alias");
        assertEquals("orders & *", RunYaml.read(write(yaml)).name());
    }

    @Test
    void reportsUnknownRootPropertyBeforeMissingRequiredProperty() throws Exception {
        var withoutLimit = VALID.replace("maxActiveUsers: 4\n", "");
        var file = write(withoutLimit + "'extra/~': 1\n");

        var unknown = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, unknown.kind());
        assertEquals(file, unknown.source());
        assertEquals("/extra~1~0", unknown.pointer());
        assertEquals(6, unknown.line());
        assertEquals(12, unknown.column());

        write(withoutLimit);
        var missing = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, missing.kind());
        assertEquals(file, missing.source());
        assertEquals("/maxActiveUsers", missing.pointer());
        assertEquals(1, missing.line());
        assertEquals(1, missing.column());
    }

    @Test
    void locatesInvalidTypesAndUnsupportedProfileVariants() throws Exception {
        rejectAt(VALID.replace("vus: 2", "vus: '2'"), "/scenarios/0/model/vus", 6, 32);
        rejectAt(VALID.replace("type: closed", "type: unsupported"), "/scenarios/0/model/type", 6, 19);
        rejectAt(VALID.replace("vus: 2, duration: 30s", "startVus: 0, segments: [{kind: unsupported, duration: 2s}]"),
                "/scenarios/0/model/segments/0/kind", 6, 58);
    }

    private void rejectAt(String yaml, String pointer, int line, int column) throws Exception {
        var file = write(yaml);
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(file, failure.source());
        assertEquals(pointer, failure.pointer());
        assertEquals(line, failure.line());
        assertEquals(column, failure.column());
    }

    private void rejectYamlFeature(String yaml, String token, String feature) throws Exception {
        var file = write(yaml);
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(file, failure.source());
        assertTrue(failure.getMessage().contains("YAML " + feature + " are unsupported"));
        int offset = yaml.indexOf(token);
        assertEquals(yaml.substring(0, offset).chars().filter(c -> c == '\n').count() + 1, failure.line());
        assertEquals(offset - yaml.lastIndexOf('\n', offset), failure.column());
    }

    private void reject(String yaml, String path) throws Exception {
        var file = write(yaml);
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(path, failure.pointer());
    }

    Path write(String yaml) throws Exception {
        return Files.writeString(temp.resolve("run.yaml"), yaml);
    }
}
