package io.blaster.spi;

public class TestProvider implements ProtocolProvider<String, Integer> {
    @Override
    public String id() {
        return "test";
    }

    @Override
    public Class<String> clientType() {
        return String.class;
    }

    @Override
    public Class<Integer> settingsType() {
        return Integer.class;
    }

    @Override
    public TransportScope<String, Integer> openTransport() {
        throw new AssertionError("Discovery must not open a transport");
    }
}
