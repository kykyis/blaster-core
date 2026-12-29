package io.blaster.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.bootstrap.PoolSpec;
import io.blaster.config.ClosedConfig.Position;
import io.blaster.config.ConfigException.Kind;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.ProfilePart;
import io.blaster.spi.data.DataProvider.FileSettings;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

public final class RunYaml {
    private static final Map<?, ?> SCHEMA = loadSchema();
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    private static final int MAX_BYTES = 1_048_576;
    private static final Pattern DURATION = Pattern.compile("([0-9]+)(ns|us|ms|s|m|h)");

    private static final Pattern ENVIRONMENT = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private final Function<String, String> environment;
    private final Path source;
    private final ScenarioRegistry registry;
    private final Map<String, ModelSettings> overrides;
    private final Map<String, String> javaOrigins = new LinkedHashMap<>();
    private final Map<Node, String> javaNodes = new java.util.IdentityHashMap<>();
    private final Map<String, String> exclusions = new LinkedHashMap<>();
    private final Map<String, Position> positions = new LinkedHashMap<>();

    private RunYaml(Path source, Function<String, String> environment, ScenarioRegistry registry,
            Map<String, ModelSettings> overrides) {
        this.source = source;
        this.registry = registry;
        this.overrides = Map.copyOf(overrides);
        this.environment = java.util.Objects.requireNonNull(environment, "environment");
    }

    public static ClosedConfig read(Path source) {
        return read(source, System::getenv);
    }

    public static ClosedConfig read(Path source, Function<String, String> environment) {
        return read(source, environment, null, Map.of());
    }

    static ClosedConfig read(Path source, Function<String, String> environment, ScenarioRegistry registry,
            Map<String, ModelSettings> overrides) {
        return new RunYaml(source, environment, registry, overrides).read();
    }

    private ClosedConfig read() {
        Node root = document();

        validate(root, SCHEMA, "");

        var run = mapping(root, "");
        int cap = positive(run.get("maxActiveUsers"), "/maxActiveUsers");
        if (run.containsKey("profile") == run.containsKey("scenarios")
                || run.containsKey("profile") && run.containsKey("groups")) {
            throw error(Kind.STRUCTURE, "/profile", "Expected exactly one of inline scenarios or an external profile");
        }

        var clients = new LinkedHashMap<String, ClosedConfig.Client>();
        if (run.containsKey("clients")) {
            mapping(run.get("clients"), "/clients").forEach((name, client) -> {
                var path = "/clients/" + escape(name);
                var fields = mapping(client, path);
                clients.put(name, client(fields, path));
            });
        }

        var data = run.containsKey("data") ? data(run.get("data")) : DataConfiguration.EMPTY;
        if (!run.containsKey("profile")) {
            var entries = entries(run, "scenario", cap);
            return new ClosedConfig(source, cap, entries, groups(run.get("groups"), entries, cap), positions, clients,
                    null, exclusions, data);
        }

        var reference = string(run.get("profile"), "/profile");
        try (var input = openProfile(reference)) {
            var origin = new RunYaml(input.source(), environment, registry, overrides);
            var rootProfile = origin.document(input.stream(), true);
            origin.validate(rootProfile, schemaDefinition("jsonProfile"), "");
            var profile = origin.mapping(rootProfile, "");
            var entries = origin.entries(profile, "path", cap);
            var groups = origin.groups(profile.get("groups"), entries, cap);
            return new ClosedConfig(source, cap, entries, groups, positions, clients,
                    new ClosedConfig.Origin(input.source(), origin.positions), origin.exclusions, data);
        } catch (IOException failure) {
            throw error(Kind.STRUCTURE, "/profile", "Cannot read external profile");
        }
    }

    private List<ClosedConfig.Entry> entries(Map<String, Node> run, String key, int cap) {
        var entries = new ArrayList<ClosedConfig.Entry>();
        var grouped = groupMembers(run.get("groups"));
        var common = run.get("model");
        var names = new java.util.HashSet<String>();
        var scenarios = ((SequenceNode) run.get("scenarios")).getValue();

        for (int i = 0; i < scenarios.size(); i++) {
            var path = "/scenarios/" + i;
            var scenario = mapping(scenarios.get(i), path);
            var name = string(scenario.get("name"), path + "/name");
            if (!names.add(name)) {
                throw error(Kind.SEMANTIC, path + "/name", "Duplicate scenario name");
            }

            var registration = string(scenario.get(key), path + "/" + key);
            var reason = registry == null ? null : registry.disabledReason(registration, key.equals("path"));
            if (reason != null) {
                exclusions.put(name, reason);
                continue;
            }

            var modelPath = path + "/model";
            boolean member = grouped.contains(name);
            var modelNode = effectiveModel(scenario, common, registration, key, name, modelPath, member);
            var resolved = resolveModel(scenario, modelNode, path, member, cap);
            entries.add(new ClosedConfig.Entry(name, registration, resolved, i));
        }

        for (var override : overrides.keySet()) {
            if (!names.contains(override)) {
                throw error(Kind.SEMANTIC, "/scenarios", "Java override names an unknown scenario '" + override + "'");
            }
        }

        if (entries.isEmpty()) {
            throw error(Kind.SEMANTIC, "/scenarios", "No enabled scenarios: " + exclusions);
        }

        return entries;
    }

    private ClosedConfig.Model resolveModel(Map<String, Node> scenario, Node modelNode, String path, boolean grouped,
            int cap) {
        var modelPath = path + "/model";
        if (modelNode != null) {
            validate(modelNode, schemaDefinition("model"), modelPath);
        }

        BigDecimal tph = scenario.containsKey("tph") ? decimal(scenario.get("tph"), path + "/tph") : null;
        boolean percent = modelNode != null && mapping(modelNode, modelPath).containsKey("startPercent");
        if (percent && (tph == null || grouped)) {
            throw error(Kind.SEMANTIC, path + "/tph",
                    "A percentage model requires an independent scenario with a positive tph");
        }
        if (!percent && tph != null) {
            throw error(Kind.SEMANTIC, path + "/tph", "tph requires an open percentage model");
        }

        return modelNode == null ? null : model(modelNode, modelPath, cap, tph);
    }

    private Node effectiveModel(Map<String, Node> scenario, Node common, String registration, String key,
            String name, String modelPath, boolean grouped) {
        var modelNode = scenario.get("model");
        if (grouped) {
            if (overrides.containsKey(name)) {
                throw error(Kind.SEMANTIC, modelPath, "Java model overrides require an independent scenario");
            }
            return modelNode;
        }

        var defaults = registry == null ? null : registry.defaults(registration, key.equals("path"));
        var base = settingsNode(defaults, null, "Java defaults", modelPath);
        modelNode = overlay(overlay(base, common, modelPath), modelNode, modelPath);
        return overlay(modelNode, settingsNode(overrides.get(name), modelNode, "Java override", modelPath), modelPath);
    }

    private java.util.Set<String> groupMembers(Node node) {
        var grouped = new java.util.HashSet<String>();
        if (node instanceof SequenceNode sequence) {
            var definitions = sequence.getValue();
            for (int i = 0; i < definitions.size(); i++) {
                var path = "/groups/" + i;
                var group = mapping(definitions.get(i), path);
                grouped.addAll(mapping(group.get("members"), path + "/members").keySet());
            }
        }
        return grouped;
    }

    private Node overlay(Node lower, Node upper, String path) {
        if (lower == null || upper == null) {
            return upper == null ? lower : upper;
        }

        var previous = mapping(lower, path);
        var local = mapping(upper, path);
        var type = local.get("type");
        if (type != null && previous.containsKey("type")
                && !string(type, path + "/type").equals(string(previous.get("type"), path + "/type"))) {
            return upper;
        }

        var combined = new ArrayList<NodeTuple>();
        for (var field : ((MappingNode) lower).getValue()) {
            var name = ((ScalarNode) field.getKeyNode()).getValue();
            if (!local.containsKey(name)) {
                combined.add(field);
            }
        }
        combined.addAll(((MappingNode) upper).getValue());
        return new MappingNode(Tag.MAP, combined, DumperOptions.FlowStyle.BLOCK);
    }

    private Node settingsNode(ModelSettings settings, Node inherited, String origin, String path) {
        if (settings == null) {
            return null;
        }
        try {
            var fields = new ArrayList<NodeTuple>();
            addSetting(fields, "type", Tag.STR, settings.type() == null
                    ? null
                    : settings.type().name().toLowerCase(java.util.Locale.ROOT), origin);
            addSetting(fields, "vus", Tag.INT, settings.vus(), origin);
            addSetting(fields, "usersPerSecond", Tag.FLOAT, settings.usersPerSecond(), origin);
            addSetting(fields, "duration", Tag.STR, settings.duration() == null
                    ? null
                    : settings.duration().toNanos() + "ns", origin);
            addSetting(fields, "startVus", Tag.INT, settings.startVus(), origin);
            addSetting(fields, "startUsersPerSecond", Tag.FLOAT, settings.startUsersPerSecond(), origin);

            if (settings.segments() != null) {
                var target = segmentTarget(settings, inherited, path);
                var parts = settings.segments().stream().map(part -> partNode(part, target, origin)).toList();
                var segments = new SequenceNode(Tag.SEQ, parts, DumperOptions.FlowStyle.BLOCK);
                javaNodes.put(segments, origin);
                fields.add(new NodeTuple(scalar(Tag.STR, "segments"), segments));
            }

            var node = new MappingNode(Tag.MAP, fields, DumperOptions.FlowStyle.BLOCK);
            javaNodes.put(node, origin);
            return node;
        } catch (ArithmeticException overflow) {
            throw error(Kind.SEMANTIC, path, origin + " duration exceeds the supported range");
        }
    }

    private String segmentTarget(ModelSettings settings, Node inherited, String path) {
        var fields = inherited == null ? Map.<String, Node>of() : mapping(inherited, path);
        var inheritedType = fields.containsKey("type") ? string(fields.get("type"), path + "/type") : null;
        var type = settings.type() == null ? inheritedType : settings.type().name().toLowerCase(java.util.Locale.ROOT);
        if ("closed".equals(type) || type == null && settings.startVus() != null) {
            return "toVus";
        }
        if ("open".equals(inheritedType) && fields.containsKey("startPercent")
                && settings.startUsersPerSecond() == null) {
            return "toPercent";
        }
        return "toUsersPerSecond";
    }

    private Node partNode(ProfilePart part, String target, String origin) {
        var fields = new ArrayList<NodeTuple>();
        var tag = target.equals("toVus") ? Tag.INT : Tag.FLOAT;
        switch (part) {
            case ProfilePart.Hold hold -> {
                addSetting(fields, "kind", Tag.STR, "hold", origin);
                addSetting(fields, "duration", Tag.STR, hold.duration().toNanos() + "ns", origin);
            }
            case ProfilePart.Step step -> {
                addSetting(fields, "kind", Tag.STR, "step", origin);
                addSetting(fields, target, tag, step.target().stripTrailingZeros().toPlainString(), origin);
            }
            case ProfilePart.Ramp ramp -> {
                addSetting(fields, "kind", Tag.STR, "ramp", origin);
                addSetting(fields, target, tag, ramp.target().stripTrailingZeros().toPlainString(), origin);
                addSetting(fields, "duration", Tag.STR, ramp.duration().toNanos() + "ns", origin);
            }
        }
        var result = new MappingNode(Tag.MAP, fields, DumperOptions.FlowStyle.BLOCK);
        javaNodes.put(result, origin);
        return result;
    }

    private void addSetting(List<NodeTuple> fields, String name, Tag tag, Object value, String origin) {
        if (value != null) {
            var node = scalar(tag, value.toString());
            javaNodes.put(node, origin);
            fields.add(new NodeTuple(scalar(Tag.STR, name), node));
        }
    }

    private static ScalarNode scalar(Tag tag, String value) {
        return new ScalarNode(tag, value, null, null, DumperOptions.ScalarStyle.PLAIN);
    }

    private record ProfileInput(Path source, InputStream stream) implements AutoCloseable {
        public void close() throws IOException {
            stream.close();
        }
    }

    private ProfileInput openProfile(String reference) throws IOException {
        if (reference.startsWith("classpath:")) {
            var resource = reference.substring("classpath:".length());
            if (!resource.endsWith(".json") || resource.startsWith("/") || resource.contains("\\")
                    || java.util.Arrays.asList(resource.split("/", -1)).stream()
                            .anyMatch(part -> part.isEmpty() || part.equals("..") || part.equals("."))) {
                throw error(Kind.STRUCTURE, "/profile", "Expected a classpath JSON resource name");
            }
            var matches = RunYaml.class.getClassLoader().getResources(resource);
            if (!matches.hasMoreElements()) {
                throw error(Kind.STRUCTURE, "/profile", "Classpath profile was not found");
            }
            var location = matches.nextElement();
            if (matches.hasMoreElements()) {
                throw error(Kind.STRUCTURE, "/profile", "Classpath profile is ambiguous");
            }
            if (!location.getProtocol().equals("file") && !location.getProtocol().equals("jar")) {
                throw error(Kind.STRUCTURE, "/profile", "Unsupported classpath resource protocol");
            }
            return new ProfileInput(Path.of("classpath", resource), location.openStream());
        }
        try {
            var relative = Path.of(reference);
            if (relative.isAbsolute() || reference.contains(":") || !reference.endsWith(".json")) {
                throw error(Kind.STRUCTURE, "/profile", "Expected a YAML-relative JSON file or classpath resource");
            }
            var file = source.toAbsolutePath().getParent().resolve(relative).normalize();
            return new ProfileInput(file, Files.newInputStream(file));
        } catch (java.nio.file.InvalidPathException invalid) {
            throw error(Kind.STRUCTURE, "/profile", "Invalid profile path");
        }
    }

    private DataConfiguration data(Node node) {
        var sections = mapping(node, "/data");
        var sources = new ArrayList<DataConfiguration.Source>();
        for (var entry : mapping(sections.get("sources"), "/data/sources").entrySet()) {
            sources.add(dataSource(entry.getKey(), entry.getValue()));
        }

        var pools = new ArrayList<PoolSpec>();
        for (var entry : mapping(sections.get("pools"), "/data/pools").entrySet()) {
            pools.add(dataPool(entry.getKey(), entry.getValue()));
        }
        return new DataConfiguration(sources, pools);
    }

    private PoolSpec dataPool(String name, Node input) {
        var path = "/data/pools/" + escape(name);
        var fields = mapping(input, path);
        var sourceName = string(fields.get("source"), path + "/source");
        var scope = fields.containsKey("scope")
                ? enumValue(PoolSpec.Scope.class, fields.get("scope"), path + "/scope")
                : PoolSpec.Scope.TEST;
        var strategy = fields.containsKey("strategy")
                ? enumValue(PoolSpec.Strategy.class, fields.get("strategy"), path + "/strategy")
                : PoolSpec.Strategy.SEQUENTIAL;

        if (strategy != PoolSpec.Strategy.SEQUENTIAL && strategy != PoolSpec.Strategy.UNIQUE) {
            throw error(Kind.SEMANTIC, path + "/strategy", "Unsupported data pool strategy in YAML");
        }
        if (fields.containsKey("onExhaustion")
                && !string(fields.get("onExhaustion"), path + "/onExhaustion").equals("fail")) {
            throw error(Kind.SEMANTIC, path + "/onExhaustion", "Unsupported exhaustion policy in YAML");
        }
        if (strategy != PoolSpec.Strategy.UNIQUE) {
            for (var option : List.of("uniqueKey", "maxRows", "maxBytes")) {
                if (fields.containsKey(option)) {
                    throw error(Kind.SEMANTIC, path + "/" + option, "Option requires unique snapshot delivery");
                }
            }
        }

        var key = fields.containsKey("uniqueKey") ? string(fields.get("uniqueKey"), path + "/uniqueKey") : null;
        int maxRows = fields.containsKey("maxRows")
                ? positive(fields.get("maxRows"), path + "/maxRows")
                : PoolOptions.DEFAULT_MAX_ROWS;
        long maxBytes = fields.containsKey("maxBytes")
                ? positiveLong(fields.get("maxBytes"), path + "/maxBytes")
                : PoolOptions.DEFAULT_MAX_BYTES;

        return new PoolSpec(name, sourceName, scope, strategy, PoolSpec.Exhaustion.FAIL,
                maxRows, maxBytes, null, key);
    }

    private DataConfiguration.Source dataSource(String name, Node input) {
        var path = "/data/sources/" + escape(name);
        var fields = mapping(input, path);
        var provider = string(fields.get("provider"), path + "/provider");
        if (!provider.equals("csv")) {
            throw error(Kind.SEMANTIC, path + "/provider", "Unsupported data provider in YAML");
        }

        var settingsPath = path + "/settings";
        var settings = mapping(fields.get("settings"), settingsPath);
        var values = new LinkedHashMap<String, Object>();
        var sensitive = new java.util.HashSet<String>();
        for (var entry : settings.entrySet()) {
            var key = entry.getKey();
            var value = entry.getValue();
            var field = settingsPath + "/" + escape(key);
            if (key.equals("path") || key.equals("delimiter")) {
                var text = string(value, field);
                var reference = ENVIRONMENT.matcher(text);
                if (reference.matches()) {
                    var variable = reference.group(1);
                    text = environment.apply(variable);
                    if (text == null || text.isBlank()) {
                        throw error(Kind.SEMANTIC, field,
                                "Missing value for environment variable '" + variable + "'");
                    }
                    sensitive.add(key);
                }
                values.put(key, text);
            } else if (key.equals("maxInputBytes")) {
                values.put(key, positiveLong(value, field));
            } else {
                values.put(key, positive(value, field));
            }
        }

        var schema = dataSchema((SequenceNode) fields.get("columns"), path + "/columns");
        return new DataConfiguration.Source(name, provider, schema,
                new FileSettings(source.toAbsolutePath().normalize().getParent(), values, sensitive));
    }

    private DataSchema dataSchema(SequenceNode sequence, String path) {
        var columns = new ArrayList<DataSchema.Column>();
        var names = new java.util.HashSet<String>();
        for (int i = 0; i < sequence.getValue().size(); i++) {
            var at = path + "/" + i;
            var column = mapping(sequence.getValue().get(i), at);
            var columnName = string(column.get("name"), at + "/name");
            if (!names.add(columnName)) {
                throw error(Kind.SEMANTIC, at + "/name", "Duplicate column name");
            }
            columns.add(new DataSchema.Column(columnName, enumValue(DataType.class, column.get("type"), at + "/type"),
                    column.containsKey("nullable") && bool(column.get("nullable"), at + "/nullable")));
        }
        return new DataSchema(columns);
    }

    private <E extends Enum<E>> E enumValue(Class<E> type, Node node, String path) {
        try {
            return Enum.valueOf(type, string(node, path).toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw error(Kind.SEMANTIC, path, "Unknown " + type.getSimpleName());
        }
    }

    private boolean bool(Node node, String path) {
        if (node instanceof ScalarNode scalar && Tag.BOOL.equals(node.getTag())) {
            return switch (scalar.getValue()) {
                case "true" -> true;
                case "false" -> false;
                default -> throw error(Kind.STRUCTURE, path, "Expected true or false");
            };
        }
        throw error(Kind.STRUCTURE, path, "Expected true or false");
    }

    private ClosedConfig.Client client(Map<String, Node> fields, String path) {
        var protocol = string(fields.get("protocol"), path + "/protocol");
        if (fields.containsKey("baseUrl") == fields.containsKey("settings")) {
            throw error(Kind.STRUCTURE, path + "/settings", "Expected exactly one of baseUrl or settings");
        }

        if (fields.containsKey("baseUrl")) {
            var urlPath = path + "/baseUrl";
            var value = string(fields.get("baseUrl"), urlPath);
            var reference = ENVIRONMENT.matcher(value);
            if (!reference.matches()) {
                return new ClosedConfig.Client(protocol, value);
            }

            var variable = reference.group(1);
            return new ClosedConfig.Client(protocol, environmentValue(variable, urlPath), variable);
        }

        return clientSettings(protocol, fields.get("settings"), path + "/settings");
    }

    private ClosedConfig.Client clientSettings(String protocol, Node settings, String path) {
        var values = new LinkedHashMap<String, Object>();
        var variables = new LinkedHashMap<String, String>();
        for (var entry : mapping(settings, path).entrySet()) {
            var key = entry.getKey();
            var field = path + "/" + escape(key);
            var value = entry.getValue();
            if (!(value instanceof ScalarNode scalar)) {
                throw error(Kind.STRUCTURE, field, "Expected a scalar setting");
            }

            if (Tag.STR.equals(value.getTag())) {
                var text = scalar.getValue();
                var reference = ENVIRONMENT.matcher(text);
                if (reference.matches()) {
                    var variable = reference.group(1);
                    text = environmentValue(variable, field);
                    variables.put(key, variable);
                }
                values.put(key, text);
            } else if (Tag.INT.equals(value.getTag())) {
                try {
                    values.put(key, Long.valueOf(scalar.getValue()));
                } catch (NumberFormatException invalid) {
                    throw error(Kind.STRUCTURE, field, "Invalid integer setting");
                }
            } else if (Tag.BOOL.equals(value.getTag())) {
                values.put(key, bool(value, field));
            } else if (Tag.FLOAT.equals(value.getTag())) {
                values.put(key, decimal(value, field));
            } else {
                throw error(Kind.STRUCTURE, field, "Expected a scalar setting");
            }
        }

        return new ClosedConfig.Client(protocol, null, null, values, variables);
    }

    private String environmentValue(String variable, String path) {
        var resolved = environment.apply(variable);
        if (resolved == null) {
            throw error(Kind.SEMANTIC, path, "Environment variable '" + variable + "' is undefined");
        }
        return resolved;
    }

    private List<ClosedConfig.Group> groups(Node node, List<ClosedConfig.Entry> entries, int cap) {
        var groups = new ArrayList<ClosedConfig.Group>();
        var assigned = new java.util.HashSet<String>();
        var names = new java.util.HashSet<String>();
        var byName = new LinkedHashMap<String, ClosedConfig.Entry>();
        for (var entry : entries) {
            byName.put(entry.name(), entry);
        }
        if (node instanceof SequenceNode sequence) {
            var definitions = sequence.getValue();
            for (int i = 0; i < definitions.size(); i++) {
                var path = "/groups/" + i;
                var group = mapping(definitions.get(i), path);
                var name = string(group.get("name"), path + "/name");
                if (!names.add(name)) {
                    throw error(Kind.SEMANTIC, path + "/name", "Duplicate group name");
                }

                var memberPath = path + "/members";
                var members = mapping(group.get("members"), memberPath);
                validateMembers(members, byName, assigned, memberPath);

                var weights = groupWeights(members, entries, memberPath);
                if (weights.isEmpty() && !members.isEmpty()) {
                    continue;
                }
                if (weights.values().stream().noneMatch(weight -> weight > 0)) {
                    throw error(Kind.SEMANTIC, memberPath, "At least one weight must be positive");
                }

                groups.add(new ClosedConfig.Group(name, model(group.get("model"), path + "/model", cap, null), weights,
                        i));
            }
        }
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (entry.model() == null && !assigned.contains(entry.name())) {
                throw error(Kind.SEMANTIC, "/scenarios/" + entry.index() + "/model",
                        "Scenario requires a model or a weight group");
            }
        }
        return groups;
    }

    private void validateMembers(Map<String, Node> members, Map<String, ClosedConfig.Entry> byName,
            java.util.Set<String> assigned, String memberPath) {
        for (var key : members.keySet()) {
            if (exclusions.containsKey(key)) {
                continue;
            }
            var itemPath = memberPath + "/" + escape(key);
            var entry = byName.get(key);
            if (entry == null || entry.model() != null || !assigned.add(key)) {
                throw error(Kind.SEMANTIC, itemPath,
                        "Member must name an unassigned scenario without its own model");
            }
        }

    }

    private Map<String, Integer> groupWeights(Map<String, Node> members, List<ClosedConfig.Entry> entries,
            String memberPath) {
        var weights = new LinkedHashMap<String, Integer>();
        for (var entry : entries) {
            var key = entry.name();
            if (members.containsKey(key)) {
                weights.put(key, integer(members.get(key), memberPath + "/" + escape(key), 0));
            }
        }

        return weights;
    }

    private ClosedConfig.Model model(Node node, String path, int cap, BigDecimal tph) {
        var model = mapping(node, path);
        boolean open = "open".equals(string(model.get("type"), path + "/type"));
        var closedProfile = !open && model.containsKey("segments") ? closedProfile(model, path, cap) : null;
        int users = open
                ? 0
                : closedProfile == null
                        ? positive(model.get("vus"), path + "/vus")
                        : closedProfile.peakUsers();
        if (users > cap) {
            throw error(Kind.SEMANTIC, path + "/vus", "Closed target exceeds maxActiveUsers");
        }
        var openProfile = open ? openProfile(model, path, tph) : null;
        var span = open
                ? openProfile.duration()
                : closedProfile == null
                        ? duration(model.get("duration"), path + "/duration")
                        : closedProfile.duration();
        return new ClosedConfig.Model(users, span, closedProfile, openProfile);
    }

    private OpenProfile openProfile(Map<String, Node> model, String path, BigDecimal tph) {
        try {
            if (!model.containsKey("segments")) {
                var rate = decimal(model.get("usersPerSecond"), path + "/usersPerSecond");
                return new OpenProfile(rate, duration(model.get("duration"), path + "/duration"));
            }

            boolean percent = model.containsKey("startPercent");
            if (percent && tph == null) {
                throw error(Kind.SEMANTIC, path + "/startPercent", "Percentage rates require an external scenario tph");
            }

            var startField = percent ? "startPercent" : "startUsersPerSecond";
            var targetField = percent ? "toPercent" : "toUsersPerSecond";
            var factor = percent ? tph.movePointLeft(2) : BigDecimal.ONE;
            var start = decimal(model.get(startField), path + "/" + startField).multiply(factor);
            var unit = percent ? Duration.ofHours(1) : Duration.ofSeconds(1);
            var profile = new OpenProfile(start, unit, parts(model, path, targetField, 0, factor));

            if (!model.containsKey("repeat")) {
                return profile;
            }
            var repeat = mapping(model.get("repeat"), path + "/repeat");
            return repeat.containsKey("count")
                    ? profile.repeat(positiveLong(repeat.get("count"), path + "/repeat/count"))
                    : profile.repeat(duration(repeat.get("duration"), path + "/repeat/duration"));
        } catch (ConfigException located) {
            throw located;
        } catch (IllegalArgumentException invalid) {
            throw error(Kind.SEMANTIC, path, invalid.getMessage());
        }
    }

    private ClosedProfile closedProfile(Map<String, Node> model, String path, int cap) {
        int start = closedTarget(model.get("startVus"), path + "/startVus", cap);
        try {
            var profile = new ClosedProfile(start, parts(model, path, "toVus", cap, BigDecimal.ONE));
            if (!model.containsKey("repeat")) {
                return profile;
            }
            var repeat = mapping(model.get("repeat"), path + "/repeat");
            return repeat.containsKey("count")
                    ? profile.repeat(positiveLong(repeat.get("count"), path + "/repeat/count"))
                    : profile.repeat(duration(repeat.get("duration"), path + "/repeat/duration"));
        } catch (ConfigException located) {
            throw located;
        } catch (IllegalArgumentException invalid) {
            throw error(Kind.SEMANTIC, path, invalid.getMessage());
        }
    }

    private List<ProfilePart> parts(Map<String, Node> model, String modelPath, String targetField, int closedCap,
            BigDecimal factor) {
        var entries = ((SequenceNode) model.get("segments")).getValue();
        var parts = new ArrayList<ProfilePart>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            var path = modelPath + "/segments/" + i;
            var fields = mapping(entries.get(i), path);
            var kind = string(fields.get("kind"), path + "/kind");
            if (kind.equals("hold")) {
                parts.add(new ProfilePart.Hold(duration(fields.get("duration"), path + "/duration")));
                continue;
            }
            var targetPath = path + "/" + targetField;
            var target = closedCap == 0
                    ? decimal(fields.get(targetField), targetPath).multiply(factor)
                    : BigDecimal.valueOf(closedTarget(fields.get(targetField), targetPath, closedCap));
            if (kind.equals("step")) {
                if (i == entries.size() - 1 || !parts.isEmpty() && parts.getLast() instanceof ProfilePart.Step) {
                    throw error(Kind.SEMANTIC, path, "Steps require a following timed segment");
                }
                parts.add(new ProfilePart.Step(target));
            } else {
                parts.add(new ProfilePart.Ramp(target, duration(fields.get("duration"), path + "/duration")));
            }
        }
        return parts;
    }

    private int closedTarget(Node node, String path, int cap) {
        int target = integer(node, path, 0);
        if (target > cap) {
            throw error(Kind.SEMANTIC, path, "Closed target exceeds maxActiveUsers");
        }
        return target;
    }

    private Node document() {
        try (var input = Files.newInputStream(source)) {
            return document(input, false);
        } catch (IOException failure) {
            throw error(Kind.STRUCTURE, "", "Cannot read YAML as UTF-8 (" + failure.getClass().getSimpleName() + ")");
        }
    }

    private Node document(InputStream input, boolean json) throws IOException {
        var settings = new LoaderOptions();
        settings.setNestingDepthLimit(64);
        settings.setMaxAliasesForCollections(0);
        try {
            var bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw error(Kind.STRUCTURE, "", "Document exceeds 1048576 bytes");
            }

            var content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (json) {
                JSON.readTree(content);
            }

            var yaml = new Yaml(settings);
            if (!json) {
                rejectAnchorsAndAliases(yaml, content);
            }

            var documents = yaml.composeAll(new StringReader(content)).iterator();
            if (!documents.hasNext()) {
                throw error(Kind.STRUCTURE, "", "Expected one document");
            }
            var root = documents.next();
            if (documents.hasNext()) {
                throw error(Kind.STRUCTURE, "", "Expected one document");
            }

            mark("", root);
            return root;
        } catch (JacksonException invalid) {
            var location = invalid.getLocation();
            throw new ConfigException(Kind.STRUCTURE, source, "", location == null ? 1 : location.getLineNr(),
                    location == null ? 1 : location.getColumnNr(), "Invalid JSON profile");
        } catch (MarkedYAMLException failure) {
            throw syntaxError(failure.getProblemMark(), json ? "Invalid JSON profile" : "Invalid YAML");
        } catch (YAMLException failure) {
            throw error(Kind.STRUCTURE, "", "Invalid document structure");
        }
    }

    private void rejectAnchorsAndAliases(Yaml yaml, String content) {
        // Composition resolves aliases to their targets. Check the original syntax while its marks are available.
        Mark firstAnchor = null;
        for (var event : yaml.parse(new StringReader(content))) {
            if (event instanceof AliasEvent) {
                throw syntaxError(event.getStartMark(), "YAML aliases are unsupported");
            }
            if (firstAnchor == null && event instanceof NodeEvent node && node.getAnchor() != null) {
                firstAnchor = node.getStartMark();
            }
        }
        if (firstAnchor != null) {
            throw syntaxError(firstAnchor, "YAML anchors are unsupported");
        }
    }

    private ConfigException syntaxError(Mark mark, String message) {
        return new ConfigException(Kind.STRUCTURE, source, "", mark == null ? 1 : mark.getLine() + 1,
                mark == null ? 1 : mark.getColumn() + 1, message);
    }

    private static Map<?, ?> loadSchema() {
        try (var input = RunYaml.class.getResourceAsStream("run-v1.schema.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing the bundled run schema");
            }
            return new Yaml().load(input);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load the bundled run schema", failure);
        }
    }

    private static Map<?, ?> schemaDefinition(String key) {
        return (Map<?, ?>) ((Map<?, ?>) SCHEMA.get("$defs")).get(key);
    }

    // Only the keywords used in the bundled schema are needed for this slice.
    private void validate(Node node, Map<?, ?> schema, String path) {
        mark(path, node);
        if (schema.get("$ref") instanceof String ref) {
            validate(node, schemaDefinition(ref.substring("#/$defs/".length())), path);
            return;
        }
        if (!schema.containsKey("type") && schema.get("oneOf") instanceof List<?> alternatives) {
            validate(node, variant(node, path, alternatives), path);
            return;
        }
        Object value = switch ((String) schema.get("type")) {
            case "object" -> validateMapping(node, schema, path);
            case "array" -> validateArray(node, schema, path);
            case "number" -> {
                var number = decimal(node, path);
                if (number.signum() < 0 || schema.containsKey("exclusiveMinimum") && number.signum() == 0) {
                    throw error(Kind.STRUCTURE, path, "Rate is outside the supported range");
                }
                yield number;
            }
            case "integer" -> {
                if (schema.get("maximum") instanceof Number max && max.longValue() > Integer.MAX_VALUE) {
                    yield positiveLong(node, path);
                }
                yield integer(node, path, schema.get("minimum") instanceof Integer min ? min : 0);
            }
            case "string" -> string(node, path);
            case "boolean" -> bool(node, path);
            default -> throw new IllegalStateException("Unsupported bundled schema type");
        };
        if (schema.containsKey("const") && !schema.get("const").equals(value)) {
            throw error(Kind.STRUCTURE, path, "Expected " + schema.get("const"));
        }
    }

    private List<Node> validateArray(Node node, Map<?, ?> schema, String path) {
        if (!(node instanceof SequenceNode sequence) || !Tag.SEQ.equals(node.getTag())) {
            throw error(Kind.STRUCTURE, path, "Expected an array");
        }
        var entries = sequence.getValue();
        if (entries.size() < (int) schema.get("minItems")) {
            throw error(Kind.STRUCTURE, path, "Expected at least one entry");
        }
        if (schema.get("maxItems") instanceof Integer limit && entries.size() > limit) {
            throw error(Kind.STRUCTURE, path, "Too many entries");
        }
        for (int i = 0; i < entries.size(); i++) {
            validate(entries.get(i), (Map<?, ?>) schema.get("items"), path + "/" + i);
        }
        return entries;
    }

    private Map<String, Node> validateMapping(Node node, Map<?, ?> schema, String path) {
        var fields = mapping(node, path);
        Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> known ? known : Map.of();

        for (var entry : fields.entrySet()) {
            var key = entry.getKey();
            var child = entry.getValue();
            var childPath = path + "/" + escape(key);
            if (properties.get(key) instanceof Map<?, ?> property) {
                validate(child, property, childPath);
            } else if (schema.get("additionalProperties") instanceof Map<?, ?> additional) {
                validate(child, additional, childPath);
            } else if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
                throw error(Kind.STRUCTURE, childPath, "Unknown field");
            }
        }

        if (schema.get("required") instanceof List<?> required) {
            for (var key : required) {
                if (!fields.containsKey(key)) {
                    throw error(Kind.STRUCTURE, path + "/" + escape((String) key), "Required field is missing");
                }
            }
        }
        if (schema.containsKey("minProperties") && fields.size() != 1) {
            throw error(Kind.STRUCTURE, path, "Expected exactly one repeat limit");
        }
        return fields;
    }

    private Map<?, ?> variant(Node node, String path, List<?> alternatives) {
        var fields = mapping(node, path);
        var discriminator = path.endsWith("/model") ? "type" : "kind";
        var key = string(fields.get(discriminator), path + "/" + discriminator);
        boolean structured = fields.containsKey("segments") || fields.containsKey("startVus")
                || fields.containsKey("startUsersPerSecond") || fields.containsKey("startPercent");
        boolean percent = fields.containsKey("startPercent");
        for (var option : alternatives) {
            var candidate = (Map<?, ?>) option;
            var properties = (Map<?, ?>) candidate.get("properties");
            var expected = (Map<?, ?>) properties.get(discriminator);
            if (key.equals(expected.get("const"))
                    && (!discriminator.equals("type") || structured == properties.containsKey("segments")
                            && percent == properties.containsKey("startPercent"))) {
                return candidate;
            }
        }
        throw error(Kind.STRUCTURE, path + "/" + discriminator, "Unsupported " + discriminator);
    }

    private Map<String, Node> mapping(Node node, String path) {
        if (!(node instanceof MappingNode mapping) || !Tag.MAP.equals(node.getTag())) {
            throw error(Kind.STRUCTURE, path, "Expected an object");
        }
        mark(path, node);
        var map = new LinkedHashMap<String, Node>();
        for (var entry : mapping.getValue()) {
            var key = string(entry.getKeyNode(), path);
            var child = path + "/" + escape(key);
            mark(child, entry.getValueNode());
            if (map.putIfAbsent(key, entry.getValueNode()) != null) {
                throw error(Kind.STRUCTURE, child, "Duplicate field");
            }
        }
        return map;
    }

    private String string(Node node, String path) {
        if (node instanceof ScalarNode scalar && Tag.STR.equals(node.getTag()) && !scalar.getValue().isBlank()) {
            return scalar.getValue();
        }
        throw error(Kind.STRUCTURE, path, "Expected a non-empty string");
    }

    private int positive(Node node, String path) {
        return integer(node, path, 1);
    }

    private int integer(Node node, String path, int minimum) {
        if (node instanceof ScalarNode scalar && Tag.INT.equals(node.getTag()) && scalar.getValue().matches("[0-9]+")) {
            try {
                int value = Integer.parseInt(scalar.getValue());
                if (value >= minimum) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // Out-of-range integers use the same field diagnostic.
            }
        }
        throw error(Kind.STRUCTURE, path, "Expected a 32-bit integer >= " + minimum);
    }

    private long positiveLong(Node node, String path) {
        if (node instanceof ScalarNode scalar && Tag.INT.equals(node.getTag()) && scalar.getValue().matches("[0-9]+")) {
            try {
                long count = Long.parseLong(scalar.getValue());
                if (count > 0) {
                    return count;
                }
            } catch (NumberFormatException ignored) {
                // Out-of-range integers use the same field diagnostic.
            }
        }
        throw error(Kind.STRUCTURE, path, "Expected a positive 64-bit integer");
    }

    private BigDecimal decimal(Node node, String path) {
        if (node instanceof ScalarNode scalar && (Tag.INT.equals(node.getTag()) || Tag.FLOAT.equals(node.getTag()))) {
            try {
                return new BigDecimal(scalar.getValue());
            } catch (NumberFormatException ignored) {
                // YAML extensions like infinity are not decimal rates.
            }
        }
        throw error(Kind.STRUCTURE, path, "Expected a decimal number");
    }

    private Duration duration(Node node, String path) {
        var match = DURATION.matcher(string(node, path));
        if (match.matches()) {
            try {
                long count = Long.parseLong(match.group(1));
                var result = switch (match.group(2)) {
                    case "ns" -> Duration.ofNanos(count);
                    case "us" -> Duration.ofNanos(Math.multiplyExact(count, 1000));
                    case "ms" -> Duration.ofMillis(count);
                    case "s" -> Duration.ofSeconds(count);
                    case "m" -> Duration.ofMinutes(count);
                    case "h" -> Duration.ofHours(count);
                    default -> throw new AssertionError();
                };
                if (result.toNanos() > 0) {
                    return result;
                }
            } catch (ArithmeticException | NumberFormatException ignored) {
                // Durations must fit in the monotonic clock's nanosecond range.
            }
        }
        throw error(Kind.SEMANTIC, path, "Expected a positive duration in ns, us, ms, s, m or h");
    }

    private void mark(String path, Node node) {
        var mark = node.getStartMark();
        if (javaNodes.containsKey(node)) {
            javaOrigins.put(path, javaNodes.get(node));
        } else if (mark != null) {
            javaOrigins.remove(path);
            positions.put(path, new Position(mark.getLine() + 1, mark.getColumn() + 1));
        }
    }

    private ConfigException error(Kind kind, String path, String message) {
        var position = positions.getOrDefault(path, new Position(1, 1));
        var origin = javaOrigins.get(path);
        var detail = origin == null ? message : origin + ": " + message;
        return new ConfigException(kind, source, path, position.line(), position.column(), detail);
    }

    static String escape(String text) {
        return text.replace("~", "~0").replace("/", "~1");
    }
}
