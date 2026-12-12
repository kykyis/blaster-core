package io.blaster.http.internal.request;

import java.net.URI;

import io.blaster.http.client.HttpClient;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.request.Origin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpUriTest {
    @Test
    void resolvesRelativeReferencesAgainstAPrefixAndAllowsAbsoluteTargets() {
        var base = HttpUri.base(URI.create("http://LOCALHOST/api"));
        assertEquals("/api/orders", target(HttpUri.resolve(base, URI.create("orders"))).requestTarget());
        assertEquals("/orders", target(HttpUri.resolve(base, URI.create("/orders"))).requestTarget());
        var absolute = target(HttpUri.resolve(base, URI.create("https://other.invalid:8443/path")));
        assertEquals(new Origin("https", "other.invalid", 8443), absolute.origin());
    }

    @Test
    void normalizesHostsAndDefaultPortsAndPreservesIpv6Authorities() {
        assertEquals(target(URI.create("http://LOCALHOST:80")).origin(),
                target(URI.create("http://localhost")).origin());
        var ipv6 = target(URI.create("https://[::1]:8443"));
        assertEquals("::1", ipv6.origin().host());
        assertEquals("[::1]:8443", ipv6.origin().hostHeader());
        var idn = target(URI.create("https://exämple.test/café?q=%2f"));
        assertEquals("xn--exmple-cua.test", idn.origin().host());
        assertEquals("/caf%C3%A9?q=%2f", idn.requestTarget());
    }

    @Test
    void rejectsInvalidTargetsAndBaseUrlsDuringBuilding() {
        var client = new HttpClient((request, context) -> fail("Request must not be sent"))
                .withBaseUrl(URI.create("http://localhost/api"));

        for (String bad : new String[]{"//other/path", "http://user@localhost", "http://localhost:0",
                "http://localhost:65536", "http://localhost:", "http:///path", "ftp://localhost", "/path#fragment"}) {
            assertThrows(IllegalArgumentException.class, () -> client.get(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> client.withBaseUrl(URI.create("http://localhost?x=1")));
    }

    private static HttpRequestSpec target(URI uri) {
        return HttpRequestSpec.get(uri).build();
    }
}
