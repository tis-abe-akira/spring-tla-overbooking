# Formal binding: overbooking (this repository)

The skills `formalize-spec` and `implement-from-spec` are written for any business app. This file binds them to this repository: every path, command and tool they refer to by role is named here. Another project writes its own copy from `.agents/skills/formalize-spec/binding-template.md`.

## Specification

| Role | Here |
|---|---|
| memo (natural-language rules, the source) | `spec/README.md` |
| safe model | `spec/OverbookingSafe.tla`, config `spec/OverbookingSafe.cfg` |
| bug model (the race without the guard) | `spec/OverbookingBug.tla`, config `spec/OverbookingBug.cfg` |
| model folder (for the committed-translation check) | `spec/` |

## Implementation

| Role | Here |
|---|---|
| implementation module | `backend-guarded` (Java 25, Spring Boot) |
| pure-operator home | `backend-guarded/.../guarded/domain/` (`PriorityScheduler`, `OverbookingPolicy`) |
| atomic units | lock holds in `service/PriorityAdmissionQueue`; SQL statements and transactions in `service/ReservationCommitter` and `repository/EventRepository` |
| constants | `Capacity`, `OverbookingLimit` → `domain/EventState` fields; `MaxOvertakes`, `MaxConcurrentCommits` → properties `lab.guarded.max-overtakes`, `lab.guarded.max-concurrent-commits` |
| step probe | `service/StepProbe.record(...)` |
| decision log | `DIAGNOSTIC_DEBUG` entries in `logging/OverbookingLogEvent`, checked by `scripts/verify-log-trace.mjs` |
| unit / property tests | JUnit 5, jqwik |

## Translator (pure operators → code)

| Role | Here |
|---|---|
| rule table (translatable constructs) | `tools/tla2java/README.md` |
| operator list | `tools/tla2java/priority-scheduler.properties` |
| conformance table source | `tools/tla2java/conformance/` |
| conformance test | `TlaConformanceUnitTest` |
| trace mapping (probe step → label, field → variable) | `tools/tla2java/trace/trace-mapping.properties` |

## Gates

| Gate | Command | Green when |
|---|---|---|
| model check (safe) | `mise run tlc:safe` | no violation |
| model check (bug) | `mise run tlc:bug` | violation reported, exit code 12 |
| build and tests | `./gradlew :backend-guarded:check` | all pass |
| translator current | `mise run tla2java:check` | no stale output |
| regenerate translator output | `mise run tla2java:gen`, `mise run tla2java:table` | (generators, not gates) |
| trace validation | `mise run trace:validate` | `0 rejected`, three runs in a row |
| mutation | `./gradlew :backend-guarded:pitest` | threshold holds |
| log verifier | `mise run logs:verify:test` | all pass |
| reader-facing spec fresh | `mise run spec:check` | no `STALE_SPEC`; when stale, run the `write-business-spec` skill |
