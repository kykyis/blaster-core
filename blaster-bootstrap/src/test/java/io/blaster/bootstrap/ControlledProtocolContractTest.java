package io.blaster.bootstrap;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.TransportScope;

import static io.blaster.bootstrap.ControlledProtocol.Fault.NONE;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ControlledProtocolContractTest extends ProtocolContract {
    @Override
    Fixture createFixture() throws Exception {
        return new ControlFixture();
    }

    private static final class ControlFixture implements Fixture {
        private final ControlledProtocol provider = new ControlledProtocol(NONE);
        private final TransportScope<ControlledProtocol.Resource, Integer> transport = provider
                .openTransport();

        public ProtocolProvider<?, ?> provider() {
            return provider;
        }

        public Object settings() {
            return 1;
        }

        public Client open(String name) throws Exception {
            var handle = transport.openClient(name, 1);
            return new Client() {
                public Result execute(Gate gate, Duration budget) throws Exception {
                    var resource = handle.client();
                    if (resource.closed) {
                        return Result.CLOSED;
                    }

                    var operation = resource.start(provider.now + (Duration.ZERO.equals(budget) ? 0 : 1));
                    if (operation.outcome == ControlledProtocol.Outcome.TIMED_OUT) {
                        return Result.TIMED_OUT;
                    }

                    gate.entered.countDown();
                    try {
                        boolean released = gate.release.await(10, TimeUnit.SECONDS);
                        if (!released) {
                            throw new AssertionError("Gate was not released");
                        }

                        operation.complete();
                        assertEquals(1, operation.publications);
                        return operation.outcome == ControlledProtocol.Outcome.TIMED_OUT
                                ? Result.TIMED_OUT
                                : Result.SUCCESS;
                    } catch (InterruptedException cancelled) {
                        operation.cancel();
                        operation.complete();
                        assertEquals(1, operation.publications);
                        assertEquals(ControlledProtocol.Outcome.CANCELLED,
                                operation.outcome);
                        return Result.CANCELLED;
                    }
                }

                public void close() throws Exception {
                    handle.close();
                }
            };
        }

        @Override
        public void deliverTimeout(Gate gate) {
            provider.now++;
            gate.complete();
        }

        public void closeTransport() throws Exception {
            transport.close();
        }

        public void close() throws Exception {
            closeTransport();
            assertEquals(provider.opened, provider.released);
        }
    }
}
