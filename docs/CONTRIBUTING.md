# Contributing

Read [AGENTS.md](../AGENTS.md), [Java code style](CODE_STYLE.md), [testing](TESTING.md) and [architecture](ARCHITECTURE.md) before changing the project. Use English for project content.

## Workflow

1. Agree on scope and acceptance criteria; an issue is useful for substantial changes, not mandatory for trivial fixes.
2. Branch from current main using feature/, fix/, refactor/, docs/ or chore/.
3. Inspect existing contracts and tests, implement focused changes and add regression coverage.
4. Format, review the diff and run relevant verification before committing.
5. Push only when authorized and open a PR against main.
6. Resolve review comments and wait for required checks on the exact head SHA.
7. Squash merge when authorized and delete the working branch.

Do not push directly to main unless the owner explicitly authorizes an exception. Never bypass failed checks. Keep formatting-only changes separate from behavioral changes.

## Commits

Use English, imperative descriptions and atomic, buildable commits. Use Conventional Commits for all new commits: `type(scope): description` or `type: description`. Supported types include feat, fix, refactor, test, docs, build, ci and chore. Include a task ID in the description or commit body when applicable, not before the type. Review fixes use the appropriate conventional type, not a separate FIX: prefix. Keep approved quality-rule changes in separate commits.

## Local verification

Use JDK 25 via JAVA_HOME, Python 3 for check and diagnostics and the checked-in Gradle Wrapper. Use gradlew.bat on Windows. Standard checks require no Docker.

- Java changes: spotlessApply, inspect the diff, spotlessCheck and affected module tests.
- Product changes: ./gradlew check assemble
- CLI distribution changes: ./gradlew :blaster-cli:installDist and distribution acceptance.
- Diagnostic review: ./gradlew -PreadabilityPilot=all diagnostics
- Documentation-only changes: inspect the diff, verify links and commands; report product tests as not run if unchanged.

See [README](../README.md) for platform verification and diagnostic profiles. Mandatory checks include compilation, formatting, architecture, required tests and the PMD, SpotBugs and Forbidden APIs rules listed in the [build instructions](../README.md#build). Investigate new findings and incomplete coverage. Follow the [approval policy](CODE_STYLE.md#changes-to-mandatory-checks) before changing protections or baselines.

For performance-sensitive changes, follow the [Performance Verification Policy](PERFORMANCE_VERIFICATION.md). Include the Before/After comparison and evidence in the verification table. Record a reason for out-of-scope changes. Resolve inconclusive results before merge and link explicit owner approval for any accepted degradation.

## Pull requests and review

Describe purpose, implementation, rationale, contract impact, tests and exact results, skipped checks, known limitations and breaking changes. Review correctness, lifecycle, concurrency, resource ownership, security, performance and compatibility where relevant. Do not mix unrelated work. CI failures must be investigated, not suppressed.

## Releases

Use Semantic Versioning, stable `vX.Y.Z` tags and `vX.Y.Z-rc.N` candidates. Legacy numeric tags remain historical; use the v-prefixed format for new releases. Before publishing, verify the actual release workflow, changelog, exact commit and distribution acceptance. Do not overwrite published versions or publish without owner authorization. These conventions do not establish an automated release pipeline.

## Definition of done

Acceptance criteria are met, contracts preserved or explicitly approved, regression coverage added, mandatory checks passed, new diagnostic findings reviewed, documentation updated and review comments resolved. Report remaining limitations and unverified checks explicitly.
