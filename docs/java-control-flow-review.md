# Review control-flow boundaries

Apply the required readability rules in the [Java code style guide](CODE_STYLE.md#review-conventions) during review. For each changed block, identify the purpose of its direct statements in order. Separate independent phases with one blank line. Review the children of compound statements inside their own block.

## Control examples

**A preparation phase runs before an independent control phase.** The blank line after preparation is required. The result belongs to a third phase.

```java
var request = prepare(input);

if (retryPolicy.allows(request)) {
    retry(request);
}

publish(request.result());
```

**Adjacent guards validate the same operation.** Keep them together, then separate validation from execution. The first guard begins the block, so there is no preceding phase.

```java
if (request == null) {
    return;
}
if (request.isCancelled()) {
    return;
}

execute(request);
```

**Alternative branches implement one decision.** Keep the `else` with its corresponding `if`. An independent post-processing phase begins after the entire statement. If the statement ends its enclosing block, there is no following phase to separate.

```java
if (request.isLocal()) {
    dispatchLocally(request);
} else {
    dispatchRemotely(request);
}

recordDispatch(request);
```

Use the following cases when reviewing a file or calibrating an audit. For each case, compare the direct neighbors in the same enclosing block.

| Construct | Expected review result |
| --- | --- |
| `if` and `if/else` | Separate an independent decision from preparation or publication. Keep adjacent guards for the same validation together. Keep the arms of a single decision together. |
| Indexed `for` and enhanced `for` | Separate an independent traversal from the work before or after it. An iterator prepared solely for a small traversal can belong to that same operation. |
| `while` and `do-while` | Separate an independent polling phase from setup or completion. Keep the trailing condition of `do-while` with its body. |
| `try/catch/finally` | Keep all parts of one resource or error-handling operation together. Check neighbors of the complete statement and check the direct statements in each body independently. |
| `switch` statement or expression | Review neighbors of the enclosing statement. Keep sibling cases together and look for independent phases inside a case block, including a block that ends in `yield`. |
| `synchronized` | Separate an independent update under a lock from preparation or notification. Review independent steps within the synchronized body in that body's scope. |
| Beginning and end of any block | Check the neighbor that exists. A control statement that spans the whole block has no sibling boundary. |
