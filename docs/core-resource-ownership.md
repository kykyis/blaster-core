# Core thread and executor ownership

This inventory records direct thread and executor creation in Core production code. It distinguishes creating a resource from receiving a factory or executor and from scheduling work on a supplied executor. The diagnostic signatures are in `gradle/quality/forbidden-resource.txt`. They are intended to report direct creation and starts for owner review.

## Current inventory

| Resource or work | Creation or scheduling site | Cancellation and completion responsibility |
| --- | --- | --- |
| Run coordinator | `Runner.start` obtains a thread from the injected coordinator `ThreadFactory` and starts it. The default factory is made with `Thread.ofVirtual` in `Runner(NanoClock)`. | The coordinator runs preparation, users, and cleanup, then returns. Stop is requested through `RunControl`. The handle exposes outcome and cleanup completion. |
| Deadline scheduler | `ScheduledDeadlineTimer` constructs one `ScheduledThreadPoolExecutor`. `Runner.start` obtains one timer per run through its timer factory. | Tickets cancel scheduled callbacks. Coordinator finalization closes the timer. `DeadlineTimerTest.closesTheExecutorAndDropsDelayedTasks` verifies close, cancellation, and rejection after close. The executor constructor is a documented owner candidate. |
| Virtual user | `VirtualUser(UserContext, ...)` creates a named virtual thread factory and uses it to create the user thread. `UserDrive` is the production caller. | The run admission and user lifecycle code requests cancellation and confirms completion by joining the thread. `RunnerExitQueueTest` and `DeferredCleanupTest` cover exit confirmation and resources held until user exit. |
| Prefetch producer | `PrefetchPool` constructs one unstarted named virtual thread and `start()` starts it. | `stopDelivery()` wakes readers and schedules a helper virtual thread to interrupt the producer. `close()` requests cursor cancellation when needed, joins the producer, and closes the cursor. `PrefetchPoolTest` and `PoolStopTest` cover producer and cursor closure. The `Thread.Builder.unstarted` creation is a documented owner candidate. |
| Pool read cancellation | `PoolCancellation.Cursor.requestCancel` schedules `DataCursor.requestCancel` with an explicit `Thread::startVirtualThread` executor. `RunControl` owns the cancellation coordinator. | `Cursor.close` waits for the cancellation future before closing the source. `PoolStopTest` exercises this path through run stop. This test supplies integration coverage for the cancellation coordinator. |
| Early scenario cleanup | `Runner.coordinate` schedules scenario teardown with `CompletableFuture.runAsync` and the explicit `Thread::startVirtualThread` executor. | The coordinator joins the cleanup future before closing its enclosing scopes and resources. `DeferredCleanupTest.delayedCleanupKeepsACompleteWindow` verifies that cleanup is awaited. |
| Stop signals and outcome publication | `RunControl` starts helper virtual threads for interrupt delivery and outcome publication. `VuControl.cancelAndSignal` starts a helper for a VU deadline signal. | These helpers deliver a signal or publish a result. `DeferredCleanupTest` and `PoolStopTest` exercise cancellation and resource closure. Helper thread exit remains an open review item. |
| Finalization failure publication | `RunHandle.failFinalization` starts a helper virtual thread to complete the outcome exceptionally. | Cleanup completion is published synchronously. `RunnerFinalizationTest` verifies both stages and resource closure. Helper thread exit remains an open review item. |

## Creation and submission failures

| Site | Failure path |
| --- | --- |
| Run coordinator | If handoff, `ThreadFactory.newThread` or `Thread.start` throws a runtime exception or error, `Runner.start` closes the transferred resources and then the timer. It suppresses distinct cleanup failures on the original failure, restores interrupt status when needed, and calls `failFinalization` if a handle was published. It rethrows the original failure unless the outcome helper fails to start. In that case the helper launch failure propagates instead (see Finalization failure publication below). |
| Deadline scheduler | Timer construction failure reaches the same rollback in `Runner.start` before handle publication. `ScheduledDeadlineTimer.schedule` passes rejection to the caller. During user arming this reaches admission rollback. During stop it propagates to the stop caller. |
| Virtual user | If construction, arming or thread start fails before launch completes, `VuAdmission.launch` invokes the start-failure callback, releases the reservation and returns `START_FAILED` with the cause to `UserDrive`. Once the thread starts, failures in the work complete its outcome exceptionally. |
| Prefetch producer | `PoolBindings` propagates construction and start failures to the enclosing setup. Construction precedes pool registration. A failed start leaves the registered pool available for scope cleanup. Failure to launch the interrupt helper in `stopDelivery` propagates to the cancellation or close caller. |
| Pool read cancellation | If the cancellation hook or executor submission throws, `Cursor.requestCancel` propagates the failure before assigning the future. After submission, the future carries any source cancellation failure to `Cursor.close`, which closes the source and suppresses a distinct close failure on the cancellation failure. |
| Early scenario cleanup | If submission throws, `Runner.coordinate` records a setup failure and the cleanup loop closes the scenario directly because it has no future to join. After submission the cleanup loop collects failures from joining the future. |
| Stop signals and outcome publication | `RunControl.deliver`, `VuControl.cancelAndSignal` and `RunControl.publish` propagate helper launch failures to their callers. A failed launch in the delivery loop stops dispatch of the remaining signals in that batch. |
| Finalization failure publication | If the outcome helper fails to start, `RunHandle.failFinalization` throws back to `Runner.start` or `Runner.runCoordinator` before it can complete the cleanup stage exceptionally. |

`RunHandoffTest` verifies rollback when handoff throws. `VuAdmissionTest` exercises
failed user startup and slot release. `DeadlineTimerTest` checks rejection after
close, and `RunnerFinalizationTest` checks publication to both stages after
resource cleanup. The coordinator factory and helper launch failure paths above
follow the implementation and lack dedicated failure injection in these tests.

## Ownership decisions

`Thread.ofVirtual()` constructs a builder. `factory()` creates a
`ThreadFactory` and actual thread creation happens when the factory is called.
The supplied factory or executor remains responsible for allocation.
`ResourceCalls` exercises usage through those dependencies as well as direct
constructors, starts, method references and executor factories.

The prefetch producer and the deadline scheduler are documented creation sites.
The scanner retains their signature matches in the report. It labels the seven
helper-thread matches `Ownership review`. These sites require project owner
approval for any future exception.

| Creation site | Proposed owner for review | Existing lifecycle evidence |
| --- | --- | --- |
| `PoolCancellation.Cursor.requestCancel` | `PoolCancellation` under `RunControl` | `PoolStopTest` exercises cancellation before resource closure. |
| `RunControl.publish` and `RunControl.deliver` | `RunControl` | `DeferredCleanupTest` exercises outcome publication and the stopped user's eventual exit. |
| `VuControl.cancelAndSignal` | `VuControl` | The runtime deadline tests exercise cancellation ordering and deadline delivery. |
| `PrefetchPool.stopDelivery` | `PrefetchPool` | `PoolStopTest` checks interruption and closure of the producer and cursor. |
| `RunHandle.failFinalization` | `RunHandle` | `RunnerFinalizationTest` verifies cleanup closure and outcome publication on failure. |
| Early cleanup in `Runner.coordinate` | `Runner` | `DeferredCleanupTest` verifies that cleanup is awaited. |

Runner owns the per-run `ScheduledDeadlineTimer` for current deadline callbacks.
Future `CompletableFuture.delayedExecutor` use still needs an owner for
submission, cancellation and executor shutdown. See
[the delayed-work proposal](runtime-api-diagnostics.md#resource-creation).
