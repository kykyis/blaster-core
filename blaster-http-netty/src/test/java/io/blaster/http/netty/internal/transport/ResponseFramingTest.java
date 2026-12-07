package io.blaster.http.netty.internal.transport;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.internal.transport.ResponseReaderTest.failure;
import static io.blaster.http.netty.internal.transport.ResponseReaderTest.input;
import static io.blaster.http.transport.TransportFailure.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponseFramingTest {
    @Test
    void waitsForChunkTerminatorAndTrailers() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        try {
            input(channel, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nab\r\n");
            assertFalse(reader.result.isDone());
            input(channel, "0\r\nX-Trailer: ignored\r\n\r\n");
            assertEquals(200, reader.result.join().status());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void distinguishesChunkTruncationFromAnEofDelimitedResponse() {
        var truncated = new ResponseReader();
        var chunked = new EmbeddedChannel(ResponseReader.codec(), truncated);
        input(chunked, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nab\r\n");
        chunked.finishAndReleaseAll();
        assertEquals(RESPONSE_INCOMPLETE, failure(truncated).reason());

        var reader = new ResponseReader();
        var eof = new EmbeddedChannel(ResponseReader.codec(), reader);
        input(eof, "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nabc");
        assertFalse(reader.result.isDone());
        eof.finishAndReleaseAll();
        assertEquals(200, reader.result.join().status());
        assertTrue(reader.closeDelimited());
    }

    @Test
    void skipsInformationalResponsesAndHandlesBodylessStatuses() {
        for (var finalResponse : new String[] {"204 No Content\r\n", "304 Not Modified\r\nContent-Length: 9000000\r\n"}) {
            var reader = new ResponseReader();
            var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
            try {
                input(channel, "HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 103 Early Hints\r\nLink: </a>\r\n\r\n");
                assertFalse(reader.result.isDone());
                input(channel, "HTTP/1.1 " + finalResponse + "\r\n");
                assertEquals(Integer.parseInt(finalResponse.substring(0, 3)), reader.result.join().status());
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void rejectsProtocolSwitchUnsupportedCodingAndMalformedMessages() {
        reject("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n",
                UNSUPPORTED_PROTOCOL_SWITCH);
        reject("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked\r\n\r\n", INVALID_HTTP_RESPONSE);
        reject("HTTP/1.1 200 OK\r\nContent-Length: nope\r\n\r\n", INVALID_HTTP_RESPONSE);
    }

    private void reject(String wire, io.blaster.http.transport.TransportFailure.Reason reason) {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        try {
            input(channel, wire);
            assertEquals(reason, failure(reader).reason());
            assertFalse(channel.isActive());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
