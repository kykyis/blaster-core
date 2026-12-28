package io.blaster.bootstrap;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.TransportScope;

final class ControlledProtocol implements ProtocolProvider<ControlledProtocol.Resource, Integer> {
    enum Fault {
        NONE, CLOSE_FORWARD, WRONG_USER, LATE_COMPLETION, EXPIRED_START, DOUBLE_RELEASE
    }

    enum Outcome {
        PENDING, SUCCESS, CANCELLED, TIMED_OUT
    }

    final Fault fault;
    final List<String> events;
    long now;
    int opened;
    int released;

    ControlledProtocol(Fault fault) {
        this(fault, new CopyOnWriteArrayList<>());
    }

    ControlledProtocol(Fault fault, List<String> events) {
        this.events = events;
        this.fault = fault;
    }

    @Override
    public String id() {
        return "controlled";
    }

    @Override
    public Class<Resource> clientType() {
        return Resource.class;
    }

    @Override
    public Class<Integer> settingsType() {
        return Integer.class;
    }

    @Override
    public TransportScope<Resource, Integer> openTransport() {
        var transport = open("transport");

        return new TransportScope<>() {
            @Override
            public ClientHandle<Resource> openClient(String name, Integer settings) {
                if (transport.closed) {
                    throw new IllegalStateException("Transport closed");
                }

                var client = open(name);

                if (settings < 0) {
                    client.close();
                    throw new IllegalStateException("Client opening failed");
                }

                return new ClientHandle<>(client, client);
            }

            @Override
            public void close() {
                transport.close();
            }
        };
    }

    Resource open(String name) {
        opened++;
        events.add("open " + name);

        return new Resource(name);
    }

    final class Resource implements AutoCloseable {
        final String name;
        boolean closed;

        Resource(String name) {
            this.name = name;
        }

        Operation start(long deadline) {
            var operation = new Operation(deadline);
            start(operation);
            return operation;
        }

        void start(Operation operation) {
            if (closed) {
                throw new IllegalStateException("Resource closed");
            }

            if (operation.outcome != Outcome.PENDING) {
                return;
            }

            if (now >= operation.deadline && fault != Fault.EXPIRED_START) {
                operation.timeout();
            } else {
                events.add("io " + name);
            }

        }

        @Override
        public void close() {
            if (closed && fault != Fault.DOUBLE_RELEASE) {
                return;
            }

            closed = true;
            released++;
            events.add("close " + name);
        }
    }

    final class Operation {
        final long deadline;
        Outcome outcome = Outcome.PENDING;
        int publications;

        Operation(long deadline) {
            this.deadline = deadline;
        }

        void complete() {
            if (now >= deadline && outcome == Outcome.PENDING) {
                timeout();
                return;
            }

            publish(Outcome.SUCCESS);
        }

        void cancel() {
            publish(now >= deadline ? Outcome.TIMED_OUT : Outcome.CANCELLED);
        }

        void timeout() {
            publish(Outcome.TIMED_OUT);
        }

        private void publish(Outcome next) {
            if (outcome != Outcome.PENDING && fault != Fault.LATE_COMPLETION) {
                return;
            }

            outcome = next;
            publications++;
        }
    }

    final class User {
        final Resource session;

        User(Resource session) {
            this.session = session;
        }
    }

    User openUser(String name, User previous) {
        if (previous != null && fault == Fault.WRONG_USER) {
            return new User(previous.session);
        }

        return new User(open(name));
    }

    void rollback(List<Resource> resources) {
        if (fault == Fault.CLOSE_FORWARD) {
            resources.forEach(Resource::close);
            return;
        }

        for (var resource : resources.reversed()) {
            resource.close();
        }
    }
}
