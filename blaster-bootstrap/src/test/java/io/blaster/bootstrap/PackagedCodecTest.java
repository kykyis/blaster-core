package io.blaster.bootstrap;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

import io.blaster.spi.CodecException;
import io.blaster.spi.CodecProvider;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PackagedCodecTest {
    @Test
    void rawIsolatesBothDirectionsAndAllowsEmptyValues() throws Exception {
        try (var loader = packagedCodecs()) {
            var catalog = CodecCatalog.discover(loader);
            var codec = catalog.require("raw", byte[].class, 2, 2);
            var source = new byte[]{1, 2};
            var stored = codec.encode(source);
            source[0] = 0;

            var result = codec.decode(stored);
            assertArrayEquals(new byte[]{1, 2}, result);
            result[1] = 0;

            assertArrayEquals(new byte[]{1, 2}, stored);
            assertArrayEquals(new byte[0], codec.decode(codec.encode(new byte[0])));
            assertThrows(CodecException.class, () -> catalog.require("raw", String.class, 2, 2));
        }
    }

    private static URLClassLoader packagedCodecs() throws Exception {
        var jar = Path.of(System.getProperty("blaster.data.provider.jar")).toUri().toURL();
        return new URLClassLoader(new URL[]{jar}, CodecProvider.class.getClassLoader());
    }
}
