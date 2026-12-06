package io.blaster.core;

import io.blaster.api.ActionOutcome;

record ActionResult<T>(String name, ActionOutcome<T> outcome, long durationNanos) {
}
