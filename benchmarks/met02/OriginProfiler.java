package met02;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;

import io.blaster.core.internal.measurement.HttpMeasurements;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;

/** Check the class resolved by the benchmark inside each fork, before warmup. */
public final class OriginProfiler implements InternalProfiler {
    private boolean verified;

    @Override
    public String getDescription() {
        return "Verify the MET-02 measurement class";
    }

    @Override
    public void beforeIteration(BenchmarkParams benchmark, IterationParams iteration) {
        if (verified) {
            return;
        }
        try {
            var expected = Path.of(System.getenv("MET02_CLASSES")).toRealPath();
            var type = HttpMeasurements.class;
            var source = type.getProtectionDomain().getCodeSource().getLocation();
            var actual = Path.of(source.toURI()).toRealPath();
            if (!actual.equals(expected)) {
                throw new IllegalStateException("Wrong MET-02 class origin " + actual + ", expected " + expected);
            }
            var hash = MessageDigest.getInstance("SHA-256");
            try (var stream = type.getResourceAsStream("HttpMeasurements.class")) {
                var digest = HexFormat.of().formatHex(hash.digest(stream.readAllBytes()));
                var pin = expected.resolveSibling(expected.getFileName() + ".sha256");
                if (!digest.equals(Files.readString(pin).strip())) {
                    throw new IllegalStateException("Wrong MET-02 class digest for " + actual);
                }
                System.out.printf("MET02_ORIGIN pid=%d sha256=%s path=%s%n", ProcessHandle.current().pid(), digest,
                        actual);
            }
            verified = true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException | java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Collection<? extends Result> afterIteration(BenchmarkParams benchmark, IterationParams iteration,
            IterationResult result) {
        return List.of();
    }
}
