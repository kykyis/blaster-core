# Data source and pool boundaries

Each run declares data sources and pools in separate namespaces. A source specifies its name,
provider ID, typed provider settings, and row schema. A pool names one source and selects its
scope, delivery strategy, and exhaustion policy. Names are unique within each namespace.
Pool overrides target an existing declaration.

The application calls a pool explicitly when it needs a row. A call may happen during setup,
once per iteration, or at several points in a chain. Scheduling continues to govern user and
iteration admission. Data delivery advances only through a pool call.

| Module | Responsibility |
| --- | --- |
| `blaster-api` | Immutable row and schema, pool lookup, and delivery outcomes used by scenarios. |
| `blaster-spi` | Provider settings types, source capabilities, and the opened cursor contract. |
| `blaster-bootstrap` | Provider discovery and a preflight that resolves sources, pools, and scenario requirements before opening resources. |
| `blaster-core` | Scope ownership, serialized delivery from each cursor, and resource cleanup. |
| `blaster-data-local` | Local source adapters and their decoding and input limits. |

A provider opens a fresh cursor for each pool instance. For a CSV source with IDs 101 and 102,
separate pools named `orders` and `audit` each return 101 on their first call. Two scenario
instances using the same `orders` TEST pool instead receive 101 and 102 across their two calls.
Preflight can check types and policies without reading the file.

The scope owns the cursor after a successful open. Opening several pools is transactional
with respect to ownership. When a later open fails, previously opened resources close in
reverse order. The first release supports sequential delivery and explicit exhaustion
from Java.
