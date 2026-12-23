package io.blaster.http.request;

import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpRequestSpecTest {
    @Test
    void preservesRawOriginFormAndDefaultsToSlash() {
        assertEquals("/a%2Fb?raw=%2F", HttpRequestSpec.get(URI.create("http://127.0.0.1:8080/a%2Fb?raw=%2F"))
                .build().requestTarget());
        assertEquals("/", HttpRequestSpec.get(URI.create("http://127.0.0.1")).build().requestTarget());
        assertEquals("/?q=", HttpRequestSpec.get(URI.create("http://127.0.0.1?q=")).build().requestTarget());
        assertThrows(IllegalArgumentException.class, () -> HttpRequestSpec.get(URI.create("/relative")));
    }

    @Test
    void takesOwnershipOfASnapshotWhenBuildingARequest() {
        byte[] source = {1, 2};
        var builder = HttpRequestSpec.post(URI.create("http://localhost")).header("X-Key", "first").body(source);
        source[0] = 9;

        var request = builder.build();
        builder.header("X-Key", "second").body(new byte[]{3});
        byte[] copy = request.bodyBytes();
        copy[1] = 9;

        assertArrayEquals(new byte[]{1, 2}, request.bodyBytes());
        assertEquals(List.of(new HttpRequestSpec.Header("X-Key", "first")), request.headers());
    }

    @Test
    void rejectsLineBreaksInHeaderValues() {
        var builder = HttpRequestSpec.post(URI.create("http://localhost"));

        assertThrows(IllegalArgumentException.class, () -> builder.header("X-Key", "line\r\nbreak"));
    }

    @Test
    void rejectsCallerOverridesForManagedHeaders() {
        var builder = HttpRequestSpec.post(URI.create("http://localhost"));

        for (String name : List.of("Host", "CONTENT-LENGTH", "Transfer-Encoding", "expect")) {
            assertThrows(IllegalArgumentException.class, () -> builder.header(name, "any"));
        }
    }
}
