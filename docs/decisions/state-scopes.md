# Run-scoped state addresses

Every address begins with the run ID. It also contains a scope, any scope discriminator,
and a resource name. An equal name may be used independently in each scope.

| Scope | Address after run ID | Owner | Visibility and cleanup |
| --- | --- | --- | --- |
| USER | Scope, VU ID, name | Virtual user | Visible to that VU. Released when its teardown and dependent work finish. |
| SCENARIO | Scope, scenario instance ID, name | Scenario instance | Visible to the instance and its users. Released when its users and teardown finish. |
| WORKER | Scope, worker ID, name | Worker within the run | Shared by scenario instances on that worker. Released as that worker finishes its run resources. |
| TEST | Scope, name | Run | Shared across the run. Released after its dependent work and teardown complete. |
| GLOBAL | Scope, name | Run, through its local global namespace | Shared within this run under a separate namespace. Released with the run. |

Two users in the same instance have distinct USER state and share that instance's SCENARIO
state. Two instances of the same Java class have distinct SCENARIO state. A second worker has
its own WORKER state and shares the run's TEST state. A second run has a different run ID
and distinct state at every scope. The local runner currently has one worker.

`vars.local()` keeps its existing per-VU semantics and maps to USER. The planned instance
and global variable lookups map to WORKER and GLOBAL. Pool declarations can target USER,
SCENARIO, WORKER, or TEST. The first named Java pool uses TEST and shares one cursor for
the lifetime of a single run.
