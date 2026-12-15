package io.blaster.data.local;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataSeed;

/** Built-in synthetic single-column sources. Each cursor owns its generator state. */
public final class GeneratorDataProvider implements DataProvider<GeneratorDataProvider.Settings> {
    public sealed interface Settings permits Integers, Decimals, Text, Template, Sequence, Uuids, Instants {
        DataType type();
        Long seed();
        Supplier<?> values(RandomGenerator random);
    }

    public record Integers(long min, long max, Long seed) implements Settings {
        public Integers {
            if (min >= max) {
                throw new IllegalArgumentException("Expected an increasing integer range");
            }
        }

        @Override
        public DataType type() {
            return DataType.LONG;
        }
        @Override
        public Supplier<Long> values(RandomGenerator random) {
            return () -> random.nextLong(min, max);
        }
    }

    public record Decimals(BigDecimal min, BigDecimal max, int scale, Long seed) implements Settings {
        public Decimals {
            if (scale < 0 || scale > 1_000 || ticks(min, scale) >= ticks(max, scale)) {
                throw new IllegalArgumentException("Expected an increasing decimal range and scale in [0, 1000]");
            }
        }

        private static long ticks(BigDecimal value, int scale) {
            try {
                return value.movePointRight(scale).longValueExact();
            } catch (ArithmeticException invalid) {
                throw new IllegalArgumentException("Decimal bound is not representable in ticks");
            }
        }

        @Override
        public DataType type() {
            return DataType.DECIMAL;
        }
        @Override
        public Supplier<BigDecimal> values(RandomGenerator random) {
            long lower = ticks(min, scale);
            long upper = ticks(max, scale);
            return () -> BigDecimal.valueOf(random.nextLong(lower, upper), scale);
        }
    }

    public record Text(String alphabet, int length, Long seed) implements Settings {
        public Text {
            var points = alphabet.codePoints().toArray();
            if (points.length == 0 || Arrays.stream(points).distinct().count() != points.length
                    || Arrays.stream(points).anyMatch(point -> point >= 0xD800 && point <= 0xDFFF)) {
                throw new IllegalArgumentException("Expected distinct Unicode characters in the alphabet");
            }
            if (length < 1 || length > MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("Generated text length is out of range");
            }
        }

        @Override
        public DataType type() {
            return DataType.STRING;
        }
        @Override
        public Supplier<String> values(RandomGenerator random) {
            var points = alphabet.codePoints().toArray();
            return () -> randomText(new StringBuilder(length), points, length, random).toString();
        }
    }

    private static final int MAX_TEXT_LENGTH = 65_536;

    private static StringBuilder randomText(StringBuilder text, int[] alphabet, int length, RandomGenerator random) {
        for (int i = 0; i < length; i++) {
            text.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
        }
        return text;
    }

    public static final class Template implements Settings {
        private static final int[] DIGIT = "0123456789".codePoints().toArray();
        private static final int[] ALPHA = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".codePoints()
                .toArray();

        private final Long seed;
        private final List<Part> parts;

        public Template(String template, Long seed) {
            this.seed = seed;
            parts = parseTemplate(template);
        }

        @Override
        public Long seed() {
            return seed;
        }
        @Override
        public DataType type() {
            return DataType.STRING;
        }

        @Override
        public Supplier<String> values(RandomGenerator random) {
            return () -> format(random);
        }

        private String format(RandomGenerator random) {
            var text = new StringBuilder();
            for (var part : parts) {
                if (part.literal() == null) {
                    randomText(text, part.alphabet(), part.length(), random);
                } else {
                    text.append(part.literal());
                }
            }
            return text.toString();
        }

        private record Part(String literal, int[] alphabet, int length) {
        }

        private static List<Part> parseTemplate(String template) {
            var parts = new ArrayList<Part>();
            var literal = new StringBuilder();
            int length = 0;
            for (int i = 0; i < template.length();) {
                int point = template.codePointAt(i);
                i += Character.charCount(point);
                if (point != '{' && point != '}') {
                    literal.appendCodePoint(point);
                    length++;
                } else if (i < template.length() && template.charAt(i) == point) {
                    literal.appendCodePoint(point);
                    length++;
                    i++;
                } else if (point == '{') {
                    int end = template.indexOf('}', i);
                    if (end < 0 || end - i > 16) {
                        throw new IllegalArgumentException("Invalid template token");
                    }

                    var part = parseToken(template.substring(i, end));
                    addLiteral(parts, literal);
                    parts.add(part);
                    length += part.length();
                    i = end + 1;
                } else {
                    throw new IllegalArgumentException("Unescaped template brace");
                }
                if (length > MAX_TEXT_LENGTH) {
                    throw new IllegalArgumentException("Template output length exceeds its limit");
                }
            }
            addLiteral(parts, literal);
            return List.copyOf(parts);
        }

        private static Part parseToken(String text) {
            var token = text.split(":", -1);
            if (token.length != 2 || !token[1].matches("[0-9]{1,5}")) {
                throw new IllegalArgumentException("Invalid template token");
            }

            int count = Integer.parseInt(token[1]);
            if (count < 1) {
                throw new IllegalArgumentException("Template token length must be positive");
            }

            var alphabet = switch (token[0]) {
                case "digit" -> DIGIT;
                case "alpha" -> ALPHA;
                default -> throw new IllegalArgumentException("Unknown template token");
            };
            return new Part(null, alphabet, count);
        }

        private static void addLiteral(List<Part> parts, StringBuilder literal) {
            if (!literal.isEmpty()) {
                parts.add(new Part(literal.toString(), null, 0));
                literal.setLength(0);
            }
        }
    }

    public record Sequence(long start, long step) implements Settings {
        public Sequence {
            if (step == 0) {
                throw new IllegalArgumentException("Sequence step must be non-zero");
            }
        }

        @Override
        public Long seed() {
            return null;
        }
        @Override
        public DataType type() {
            return DataType.LONG;
        }
        @Override
        public Supplier<Long> values(RandomGenerator random) {
            return new Supplier<>() {
                private long next = start;
                private boolean ended;

                @Override
                public Long get() {
                    if (ended) {
                        return null;
                    }
                    long value = next;
                    try {
                        next = Math.addExact(next, step);
                    } catch (ArithmeticException overflow) {
                        ended = true;
                    }
                    return value;
                }
            };
        }
    }

    public record Uuids(Long seed) implements Settings {
        @Override
        public DataType type() {
            return DataType.UUID;
        }
        @Override
        public Supplier<UUID> values(RandomGenerator random) {
            return () -> new UUID((random.nextLong() & 0xFFFFFFFFFFFF0FFFL) | 0x4000L,
                    (random.nextLong() & 0x3FFFFFFFFFFFFFFFL) | Long.MIN_VALUE);
        }
    }

    public record Instants(Instant from, Instant to, ZoneId zone, Long seed) implements Settings {
        public Instants {
            Objects.requireNonNull(zone, "zone");
            if (ticks(from) >= ticks(to)) {
                throw new IllegalArgumentException("Expected an increasing instant range");
            }
        }

        public ZonedDateTime present(Instant value) {
            return value.atZone(zone);
        }

        private static long ticks(Instant value) {
            try {
                long millis = value.toEpochMilli();
                if (Instant.ofEpochMilli(millis).equals(value)) {
                    return millis;
                }
            } catch (ArithmeticException invalid) {
                throw new IllegalArgumentException("Instant bound must fit in millisecond ticks");
            }
            throw new IllegalArgumentException("Instant bound must be aligned to milliseconds");
        }

        @Override
        public DataType type() {
            return DataType.INSTANT;
        }
        @Override
        public Supplier<Instant> values(RandomGenerator random) {
            long start = ticks(from);
            long end = ticks(to);
            return () -> Instant.ofEpochMilli(random.nextLong(start, end));
        }
    }

    @Override
    public String id() {
        return "generator";
    }
    @Override
    public Class<Settings> settingsType() {
        return Settings.class;
    }
    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.CURSOR);
    }

    @Override
    public Set<Capability> capabilities(Settings settings) {
        return settings instanceof Sequence ? Set.of(Capability.CURSOR, Capability.FINITE) : capabilities();
    }

    @Override
    public void validate(Settings settings, DataSchema schema) {
        if (schema.columns().size() != 1 || schema.columns().getFirst().type() != settings.type()) {
            throw new IllegalArgumentException("Expected a single " + settings.type() + " generator column");
        }
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) {
        return open(settings, schema, new DataSeed(0, "", ""));
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema, DataSeed seed) {
        validate(settings, schema);
        var values = settings.values(seed.generator("generator", settings.seed()));
        return new DataCursor() {
            private boolean closed;
            private boolean eof;

            @Override
            public Optional<DataRow> read() {
                if (closed) {
                    throw new IllegalStateException("Data cursor is closed");
                }
                if (!eof) {
                    var value = values.get();
                    if (value != null) {
                        return Optional.of(DataRow.of(schema, value));
                    }
                    eof = true;
                }
                return Optional.empty();
            }

            @Override
            public void close() {
                closed = true;
            }
        };
    }
}
