# Architecture and extension guide

This guide describes current module boundaries, not a promise of future features. Consult [AGENTS.md](../AGENTS.md) for detailed runtime and package invariants and the architecture tests for enforced dependencies.

## Module ownership

| Module | Responsibility |
| --- | --- |
| blaster-api | Public scenario, action, context and outcome contracts |
| blaster-core | Scenario execution, admission, lifecycle, deadlines and cancellation |
| blaster-spi | Provider contracts |
| blaster-bootstrap | Provider discovery and resource ownership |
| blaster-config | Parsing and effective configuration resolution |
| blaster-cli | Command dispatch, exit codes and local process coordination |
| blaster-http-api | HTTP-facing contracts |
| blaster-http-netty | Netty HTTP transport implementation |
| blaster-data-local | Local data providers |
| blaster-data-jdbc | JDBC data providers |
| examples:http | HTTP usage examples |
| architecture-tests | Automated architecture verification |

Keep API independent of runtime and protocol implementations. Keep provider contracts in SPI and implementation-specific types in adapters. Do not import another module's internal packages. Route resolved CLI plans through the same Core entry point as Java callers. Verify exact dependency permissions against the architecture tests before adding dependencies.

## Extension and compatibility

Use existing public contracts and provider discovery mechanisms. Keep service descriptors consistent and test discovery from built artifacts. Preserve public names and behavior unless an explicitly approved API change requires migration. Document new dependencies, ownership, failure modes and compatibility implications. Do not introduce speculative extension layers.

## Execution and state

Each virtual user has a dedicated virtual thread. Reuse action definitions; keep intermediate results per iteration and variables per user. Keep Netty event-loop callbacks nonblocking. Use monotonic time for durations and deadlines. Preserve lock boundaries: admission, cancellation and outcome selection under the run state lock; callbacks, interrupts, waits and future publication outside it.

## Lifecycle and resources

Hold user slots until thread exit. Close shared resources after the last dependent user exits, even after partial outcome publication. Run teardown only for successfully initialized scopes; close registered resources in reverse order. Preserve first failure and ordered cleanup failures. Keep workload timing separate from protocol timing.

## Performance and observability

Preserve exact aggregate counts with bounded diagnostic history. Distinguish planned work, admissions, starts, completions, drops, cancellations and pending work. Avoid unbounded caches, blocking event loops and unnecessary hot-path allocations. Keep sensitive configuration out of diagnostics.

## Architectural changes

Describe affected contracts, dependency direction, state and resource ownership, failure handling and verification before implementation. Obtain owner approval for changed architectural boundaries or public contracts. Update this guide and relevant tests when approved contracts change.

### Protocol ownership

Existing ProtocolProvider implementations, including HTTP, default to SHARED_CONCURRENT.
For thread-confined clients implement SessionProvider and return a SessionTransport.
Bootstrap validates the access declaration before opening any transport. Each named
SessionFactory must support concurrent opens and clean up its own failed acquisitions.
A returned session belongs exclusively to its VU thread. The run owns factory handles
and transports. The same ServiceLoader descriptor serves both provider kinds.

Core opens sessions in declaration order before user setup and registers each
returned handle immediately in the user's ResourceScope. Setup, iterations and
teardown share the same typed lookup. Run and scenario hooks see only shared
clients. A failed open skips user hooks and iterations. Earlier handles close on
the owner in reverse order, with cleanup failures recorded after the setup error.

Use SessionContext.begin in a try-with-resources block around acquisition or a
blocking operation. Check remainingBudget before each I/O and wait. Only the owner
may register a wait. Forced stop and deadline delivery reserve its wakeup under
the run lock and invoke it outside the lock. Cleanup waits for delivery. The
callback must be a nonblocking, thread-safe cancellation signal. Ordinary access
and close stay on the owner. Operation.finish returns the first terminal decision,
including deadline expiry even when timer delivery is late. A remote side effect
can remain unknown after cancellation. Report that uncertainty through the action
failure detail, release late results and never automatically replay the operation.

### Payload codecs

A protocol can override `ProtocolProvider.prepare` to resolve a codec from its
settings. Bootstrap calls this method during preflight and passes the returned
settings to validation and to the shared client or session factory. Keep the
resolved codec in those settings. Existing providers inherit identity preparation.

```java
record Order(String name, int count) {}
var catalog = CodecCatalog.discover(Thread.currentThread().getContextClassLoader());
var codec = catalog.require("json", Order.class, 4096, 2048);
byte[] payload = codec.encode(new Order("pen", 2));
Order order = codec.decode(payload);
```

Use `io.blaster.bootstrap.CodecCatalog` for direct Java lookups. The last two
arguments limit input and output bytes respectively. Both limits are inclusive
and may be zero. Decode checks size before copying input for the reader. Encode
checks each write and discards partial output on failure. The limits bound wire
data, not the memory a provider or a DTO may allocate. CodecException exposes
a reason without the original exception or body. Use stable, non-sensitive IDs.

The `blaster-data-local` JAR supplies `raw` for byte arrays and `json` for
concrete Java classes. Raw accepts empty arrays and isolates both directions.
JSON uses Jackson Databind 3.3.1, aligned with HTTP, and strict UTF-8 input.
Use a non-null DTO with an explicit class token. Generic root classes, unknown
properties, missing constructor properties and trailing tokens are rejected.
Selection checks the declared type. Actual DTO mapping can still fail during
encode or decode. HTTP response handling is unchanged.

To add a format, implement `io.blaster.spi.CodecProvider` and put its fully
qualified class name in `META-INF/services/io.blaster.spi.CodecProvider`.
Discovery rejects duplicate IDs. A provider must reject unsupported classes
in `format` and return a `Codec.Format` for the exact requested class.
Keep discovery and preparation free of I/O. Callbacks must be safe for
concurrent use and stream output through the supplied OutputStream.
