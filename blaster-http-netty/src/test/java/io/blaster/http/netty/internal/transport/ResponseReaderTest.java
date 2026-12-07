package io.blaster.http.netty.internal.transport;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletionException;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static io.blaster.http.transport.TransportFailure.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponseReaderTest {
    @Test
    void waitsForTheFullFixedLengthBodyAtEitherStatus() {
        for (String status : new String[] {"200 OK", "404 Not Found"}) {
            var reader = new ResponseReader();
            var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
            try {
                input(channel, "HTTP/1.1 " + status + "\r\nContent-Length: 4\r\n\r\nab");
                assertFalse(reader.result.isDone());
                input(channel, "cd");
                assertEquals(Integer.parseInt(status.substring(0, 3)), reader.result.join().status());
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void failsIfTheConnectionClosesBeforeTheBodyIsComplete() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        input(channel, "HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nabc");
        channel.finishAndReleaseAll();
        assertEquals(RESPONSE_INCOMPLETE, failure(reader).reason());
    }

    static void input(EmbeddedChannel channel, String wire) {
        channel.writeInbound(Unpooled.copiedBuffer(wire, StandardCharsets.US_ASCII));
    }

    static ReadFailure failure(ResponseReader reader) {
        return assertInstanceOf(ReadFailure.class,
                assertThrows(CompletionException.class, reader.result::join).getCause());
    }
}
