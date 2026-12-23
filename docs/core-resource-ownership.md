# Core thread and executor ownership

This inventory records direct thread and executor creation in Core production code. It distinguishes creating a resource from receiving a factory or executor and from scheduling work on a supplied executor. The diagnostic signatures are in `gradle/quality/forbidden-resource.txt`. They are intended to report direct creation and starts for owner review.

## Current inventory

| Resource or work | Creation or scheduling site | Cancellation and completion responsibility |
| --- | --- | --- |
| Run coordinator | `Runner.start` obtains a thread from the injected coordinator `ThreadFactory` and starts it. The default factory is made with `Thread.ofVirtual` in `Runner(NanoClock)`. | The coordinator runs preparation, users, and cleanup, then returns. Stop is requested through `RunControl`. The handle exposes outcome and cleanup completion. |
| Deadline scheduler | `ScheduledDeadlineTimer` constructs one `ScheduledThreadPoolExecutor`. `Runner.start` obtains one timer per run through its timer factory. | Tickets cancel scheduled callbacks. Coordinator finalization closes the timer. `DeadlineTimerTest.closesTheExecutorAndDropsDelayedTasks` verifies close, cancellation, and rejection after close. The executor constructor is a documented creation site. |
| Virtual user | `VirtualUser(UserContext, ...)` creates a named virtual thread factory and uses it to create the user thread. `UserDrive` is the production caller. | The run admission and user lifecycle code requests cancellation and confirms completion by joining the thread. `RunnerExitQueueTest` and `DeferredCleanupTest` cover exit confirmation and resources held until user exit. |
| Prefetch producer | `PrefetchPool` constructs one unstarted named virtual thread and `start()` starts it. | `stopDelivery()` wakes readers and schedules a helper virtual thread to interrupt the producer. `close()` requests cursor cancellation when needed, joins the producer, and closes the cursor. `PrefetchPoolTest` and `PoolStopTest` cover producer and cursor closure. The `Thread.Builder.unstarted` creation is a documented creation site. |
| Pool read cancellation | `PoolCancellation.Cursor.requestCancel` schedules `DataCursor.requestCancel` with an explicit `Thread::startVirtualThread` executor. `RunControl` owns the cancellation coordinator. | `Cursor.close` waits for the cancellation future before closing the source. `PoolStopTest` exercises this path through run stop. This test supplies integration coverage for the cancellation coordinator. |
| Early scenario cleanup | `Runner.coordinate` schedules scenario teardown with `CompletableFuture.runAsync` and the explicit `Thread::startVirtualThread` executor. | The coordinator joins the cleanup future before closing its enclosing scopes and resources. `DeferredCleanupTest.delayedCleanupKeepsACompleteWindow` verifies that cleanup is awaited. |
| Stop signals and outcome publication | `RunControl` starts helper virtual threads for interrupt delivery and outcome publication. `VuControl.cancelAndSignal` starts a helper for a VU deadline signal. | These helpers deliver a signal or publish a result. `DeferredCleanupTest` and `PoolStopTest` exercise cancellation and resource closure. See the completion boundaries below. |
| Reserve outcome publisher | `RunHandle.reservePublisher` starts one virtual thread per handle before handoff, without inheriting thread locals. | The thread waits on a private future. Normal cleanup or successful helper launch releases it with no work. A failed launch hands it the exceptional outcome. |
| Finalization failure publication | `RunHandle.failFinalization` starts a helper virtual thread to complete the outcome exceptionally. | Cleanup completion is published synchronously. `RunnerFinalizationTest` verifies both stages and resource closure. See the completion boundaries below. |

## Creation and submission failures

If the virtual thread scheduler rejects a lifecycle helper with
`RejectedExecutionException`, `RejectedSubmission.start` starts the same
task once on a dedicated daemon platform thread. The original owner keeps
the same completion boundary. For example, cursor close still joins the
cancellation future and scenario cleanup still precedes parent cleanup.
The platform fallback runs outside the run state lock. The reserve publisher needs no new thread at the point of failure.
This path can create one platform thread per rejected task. It does not
guarantee delivery under resource exhaustion. A burst of rejections can
exhaust native thread or stack capacity, especially if callbacks block.
Bounding the fallback requires preserving independent progress for callbacks
that wait on one another and for cancellation during cleanup.

`Runner.start` constructs one `RunHandle` before handoff. Its constructor
starts the reserve publisher once. User admission, iterations and actions
reuse the run state without starting another reserve. The cost therefore
scales with run starts and the number of live handles. A workload that
starts many short runs can still pay this cost frequently.

The table describes failures that propagate after this recovery attempt
or bypass it. If the fallback launch also fails, its failure is suppressed
on the original rejection.

| Site | Failure path |
| --- | --- |
| Run coordinator | If handoff, `ThreadFactory.newThread` or `Thread.start` throws a runtime exception or error, `Runner.start` closes the transferred resources and then the timer. It suppresses distinct cleanup failures on the original failure, restores interrupt status when needed, and calls `failFinalization` if a handle was published. It rethrows the original failure even if both attempts to start the outcome publisher fail. |
| Deadline scheduler | Timer construction failure reaches the same rollback in `Runner.start` before handle publication. `ScheduledDeadlineTimer.schedule` passes rejection to the caller. During user arming this reaches admission rollback. During stop it propagates to the stop caller. |
| Virtual user | If construction, arming or thread start fails before launch completes, `VuAdmission.launch` invokes the start-failure callback, releases the reservation and returns `START_FAILED` with the cause to `UserDrive`. Once the thread starts, failures in the work complete its outcome exceptionally. |
| Prefetch producer | `PoolBindings` propagates construction and start failures to the enclosing setup. A construction failure leaves the cursor registered for scope cleanup. A failed start leaves the registered pool available for scope cleanup. Failure to launch the interrupt helper in `stopDelivery` propagates to the cancellation or close caller. |
| Pool read cancellation | If the cancellation hook or executor submission throws, `Cursor.requestCancel` propagates the failure before assigning the future. After submission, the future carries any source cancellation failure to `Cursor.close`, which closes the source and suppresses a distinct close failure on the cancellation failure. |
| Early scenario cleanup | If submission throws, `Runner.coordinate` records a setup failure and the cleanup loop closes the scenario directly because it has no future to join. After submission the cleanup loop collects failures from joining the future. |
| Stop signals and outcome publication | The reservation reports a failed helper launch or an exception from the interrupt attempt. An `Error` from the attempt also reaches the helper’s uncaught exception handler. The waiting VU or preparation owner records `INTERRUPT_DELIVERY_FAILED` during cleanup. Dispatch continues through the remaining signals and pool cancellation. A target that needs an interrupt to exit may still require external intervention. `RunControl.publish` propagates a launch failure to its caller. |
| Finalization failure publication | If the reserve cannot start, run startup rolls back before handoff. If both later publisher launches fail, the original cause retains the launch failure as a suppressed exception. The reserve publishes the exceptional outcome while the caller completes cleanup with the same failure. A synchronous observer on either stage may wait for the other stage. A blocking cleanup observer can still delay the caller’s return. |

`RunHandoffTest` verifies rollback when handoff throws. `VuAdmissionTest` exercises
failed user startup and slot release. `DeadlineTimerTest` checks rejection after
close, and `RunnerFinalizationTest` checks publication to both stages after
resource cleanup. `RunHandoffTest` also verifies failure ordering when the
coordinator factory rejects a handoff. `RejectedSubmissionTest` exercises
the fallback independently of the primary scheduler.

## Ownership decisions

`Thread.ofVirtual()` constructs a builder. `factory()` creates a
`ThreadFactory` and actual thread creation happens when the factory is called.
The supplied factory or executor remains responsible for allocation.
`ResourceCalls` exercises usage through those dependencies as well as direct
constructors, starts, method references and executor factories.

All eleven matches remain visible in the diagnostic output. The platform
thread start belongs to `RejectedSubmission.start` only when the primary
scheduler rejects a lifecycle task. The
[ownership check](../architecture-tests/src/test/java/io/blaster/architecture/ResourceOwnership.java)
joins each scanner location to the corresponding invocation or method handle
in the staged class file. A documented site must match the class, JVM method
name and descriptor, invocation kind and API exactly once. Source line
numbers locate instructions within one build. They are excluded from the
identity across builds. Synthetic lambda methods can change names after a
refactoring and require a fresh review.

An unmatched, ambiguous or repeated site requires review. A documented site
that disappears is listed separately. Neither condition suppresses scanner
findings.

## Helper completion boundaries

| Creation site | Owner | Completion boundary and regression |
| --- | --- | --- |
| `PoolCancellation.Cursor.requestCancel` | Cursor | Close joins the cancellation result before closing the source. A cancellation failure precedes any close failure. See `PoolStopTest`. |
| `RunControl.publish` | Run control | The helper reads the selected snapshot under the lock and publishes outside it. Cleanup may complete while synchronous observers are running. See `DeferredCleanupTest`. |
| `RunControl.deliver` | Run control | Preparation waits for the reserved interrupt in `endPreparation`. A user waits in `enterCleanup`. A started helper reports the result once the interrupt attempt returns or throws. See `InterruptDeliveryTest`, `InterruptSubmissionTest`, `PoolPreparationStopTest` and `VuCleanupCancellationTest`. |
| `VuControl.cancelAndSignal` | Virtual user control | Only a live owner can reserve a deadline signal. Cleanup disarms the timer and waits for delivery outside the lock. See `VuCleanupCancellationTest`. |
| `PrefetchPool.stopDelivery` | Prefetch pool | The helper only interrupts the producer. Close joins the producer before clearing the buffer and closing the cursor. A late interrupt targets the terminated producer. See `PrefetchPoolTest` and `PoolStopTest`. |
| `RunHandle.failFinalization` | Run handle | The caller completes cleanup independently of the helper or reserve publisher. See `RunnerFinalizationTest`. |
| Early cleanup in `Runner.coordinate` | Coordinator | The coordinator joins the scenario future before closing enclosing resources. See `DeferredCleanupTest`. |

These are operation boundaries. They do not promise that a helper thread has
exited when an outcome becomes readable. Joining publication threads during
cleanup could block on an observer that is itself waiting for cleanup. Neither
publication helper owns access to an open cursor or a running user.

## Deadline and cleanup ownership

`Runner.start` creates one timer per run and transfers it to the coordinator.
The production timer uses one scheduled executor thread. A ticket cancels a
queued callback without interrupting one already running. The following sites
have different ticket lifetimes.

| Work | Initiator and ticket | Cancellation, late delivery and completion |
| --- | --- | --- |
| Admission horizon | `UserDrive` schedules `RunControl.completeUserAdmission` for scheduled, open and closed profiles. It does not retain the ticket. | The driver also completes admission when its admission loop ends. The synchronized callback sets the admission boundary only once and closes the workload window only when it is still partial, drained and eligible. A late callback can run until timer shutdown. |
| Driver wakeup | `UserDrive.awaitAt` schedules a notification and retains the ticket locally. | The driver cancels the ticket in `finally` after its wait. If delivery has already started, the notification can remain in the queue for the driver to consume. |
| Forced stop | `RunControl.stop` schedules `forceStop` at the grace boundary. The control does not retain the ticket. Fatal abort reserves and delivers signals directly. | The callback checks `finished` and the current force boundary under the control lock, reserves signals there and delivers them outside it. A late callback after finish returns. Signals already reserved are coordinated with preparation and VU cleanup. |
| Partial snapshot | `RunControl.scheduleSnapshot` schedules `freezeIfDue` at the result boundary. The control does not retain the ticket. | The synchronized callback checks the boundary, `finished` and the existing snapshot before publishing. A partial outcome can become readable while users or cleanup remain active. The selected snapshot is preserved through final cleanup. |
| VU deadline | `UserDrive.prepareUser` calls `VuControl.arm`. The VU control retains the ticket. | Entering cleanup or discarding the VU marks it cleaning and cancels the ticket. A late callback checks that state before reserving a signal. Cleanup waits outside the lock for any reserved interrupt delivery. |
| Pool lease and wait | `ExclusivePool` retains the next lease wake ticket and retains each waiting reader's wake ticket locally. | Rescheduling cancels the old lease wake. The reader cancels its ticket in `finally`. A late wake can notify waiters, and a lease callback rechecks expiry against the clock. |

`Runner.runCoordinator` closes the timer after `coordinate` returns, including
on the exceptional path. Closing the production executor drops pending delayed
tasks and waits for an executing timer callback to finish. It does not join
helper threads started by a callback. `DeadlineTimerTest` verifies cancellation,
shutdown and rejection after close. The coordinator remains responsible for
waiting for user exit and closing resources even after a partial snapshot has
been published. `SnapshotCleanupTest` holds a user past the snapshot boundary,
checks that cleanup remains pending, then releases the user and verifies the
same outcome and released pool rows after cleanup.

Scenario teardown can run early when a scheduled scenario reaches its end and
has no remaining users. `Runner.coordinate` stores the submitted future in
`earlyCleanup` and joins it during final cleanup. Scenarios without a future
are closed directly. Scenario resources close with their scenario, while run
teardown and run-owned resources remain under the coordinator until scenario
cleanup has completed. `ScopedPoolsRunTest` verifies that a neighboring scenario
can still use the run pool after early scenario teardown. `ScenarioCleanupOrderTest`
verifies that the first teardown failure remains primary even when its scenario
finishes cleanup last. The run cleanup stage completes after coordinator cleanup
and timer close, and reports cleanup failures in recorded order.
