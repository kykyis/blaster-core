package io.blaster.codec;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import javax.xml.stream.XMLInputFactory;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class XmlCodecTest {
    private final CodecCatalog codecs = CodecCatalog.discover(getClass().getClassLoader());

    @Test
    void roundTripsXmlCharactersAndUnicodeWithoutNormalizingCarriageReturns() {
        var codec = codecs.require("xml", String.class, 1024, 1024);
        var value = "café & <tag> \"'\r\n\t😀";

        var bytes = codec.encode(value);

        assertEquals("<value>café &amp; &lt;tag&gt; \"'&#13;\n\t😀</value>",
                new String(bytes, StandardCharsets.UTF_8));
        assertEquals(value, codec.decode(bytes));
        assertEquals("", codec.decode(codec.encode("")));
        assertThrows(CodecException.class, () -> codecs.require("xml", Integer.class, 1, 1));
    }

    @Test
    void acceptsOneLeadingUtf8SignatureAndPreservesItInsideText() {
        var codec = codecs.require("xml", String.class, 256, 256);
        var document = "\uFEFF<value>hello</value>".getBytes(StandardCharsets.UTF_8);
        var declared = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?><value>\uFEFFhi</value>";

        assertEquals("hello", codec.decode(document));
        assertEquals("\uFEFFhi", codec.decode(declared.getBytes(StandardCharsets.UTF_8)));
        assertDecodeFailure("\uFEFF\uFEFF<value>secret</value>");
        assertDecodeFailure("\uFEFF<!DOCTYPE value><value>secret</value>");

        var limited = codecs.require("xml", String.class, document.length - 1, 256);
        assertEquals(Reason.INPUT_LIMIT, assertThrows(CodecException.class, () -> limited.decode(document)).reason());
    }

    @Test
    void rejectsQualifiedRootsEvenWhenThePrefixIsPredefined() {
        assertDecodeFailure("<xml:value>secret</xml:value>");
        assertDecodeFailure("<value xmlns=\"urn:test\">secret</value>");
    }

    @Test
    void rejectsMalformedContentAndInvalidCharactersWithoutPublishingPayload() {
        var codec = codecs.require("xml", String.class, 4096, 4096);

        assertDecodeFailure("<value>secret");
        assertDecodeFailure("<value secret=\"x\">x</value>");
        assertDecodeFailure("<value><nested>secret</nested></value>");
        assertDecodeFailure("<?xml version=\"1.1\"?><value>secret</value>");
        assertDecodeFailure("<?xml version=\"1.0\" encoding=\"UTF-16\"?><value>secret</value>");
        assertDecodeFailure("<value>secret</value><value>other</value>");
        assertDecodeFailure("<value>secret&#0;</value>");

        var invalidUtf8 = new byte[]{'<', 'v', 'a', 'l', 'u', 'e', '>', (byte) 0xff};
        assertEquals(Reason.DECODE, assertThrows(CodecException.class, () -> codec.decode(invalidUtf8)).reason());

        for (var value : new String[]{"secret\u0000", "secret\ud800"}) {
            var failure = assertThrows(CodecException.class, () -> codec.encode(value));
            assertEquals(Reason.ENCODE, failure.reason());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("secret"));
        }
    }

    @Test
    void enforcesDepthAndByteLimits() {
        var nested = "<value>".repeat(33) + "secret" + "</value>".repeat(33);
        assertDecodeFailure(nested);

        var codec = codecs.require("xml", String.class, 7, 7);
        assertEquals(Reason.INPUT_LIMIT, assertThrows(CodecException.class,
                () -> codec.decode("<value/>".getBytes(StandardCharsets.UTF_8))).reason());
        assertEquals(Reason.OUTPUT_LIMIT, assertThrows(CodecException.class, () -> codec.encode("")).reason());
    }

    @Test
    void failsClosedWhenProtectionIsUnsupported() {
        var factory = XMLInputFactory.newDefaultFactory();

        assertThrows(IllegalArgumentException.class,
                () -> XmlCodecProvider.requireProperty(factory, "unsupported.xml.protection", false));
    }

    @Test
    void rejectsDtdAndExternalEntitiesWithoutConnectingToLoopback() throws Exception {
        var connections = new AtomicInteger();
        try (var server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            var listener = Thread.ofVirtual().start(() -> serveConnections(server, connections));
            try {
                var address = "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort()
                        + "/secret";
                assertDecodeFailure("<!DOCTYPE value SYSTEM \"" + address + "\"><value>secret</value>");
                assertDecodeFailure("<!DOCTYPE value [<!ENTITY x SYSTEM \"" + address
                        + "\">]><value>&x;</value>");
                assertDecodeFailure("<!DOCTYPE value [<!ENTITY x \"secret\">]><value>&x;</value>");
            } finally {
                server.close();
                assertTrue(listener.join(Duration.ofSeconds(5)));
            }
        }

        assertEquals(0, connections.get());
    }

    private static void serveConnections(ServerSocket server, AtomicInteger connections) {
        while (!server.isClosed()) {
            try (var socket = server.accept()) {
                connections.incrementAndGet();
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\nsecret"
                        .getBytes(StandardCharsets.US_ASCII));
            } catch (IOException failure) {
                if (!server.isClosed()) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }

    private void assertDecodeFailure(String xml) {
        var codec = codecs.require("xml", String.class, 4096, 4096);
        var failure = assertThrows(CodecException.class, () -> codec.decode(xml.getBytes(StandardCharsets.UTF_8)));

        assertEquals(Reason.DECODE, failure.reason());
        assertEquals("Codec xml: DECODE", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
