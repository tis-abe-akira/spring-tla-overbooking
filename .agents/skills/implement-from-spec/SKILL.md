---
name: implement-from-spec
description: Implement or change backend-guarded Java from the TLA+ model (spec/OverbookingSafe.tla) and prove the two agree with the TLA+-to-Java gates (tla2java conformance, TLC trace validation). Use after formalize-spec has changed the model, or when Java must change in a way the model already covers.
---

# Implement the TLA+ model in Java

The model (`spec/OverbookingSafe.tla`) is the authority. The Java in `backend-guarded` is written by hand from it, so its agreement with the model is checked by gates instead of trusted. This skill ends when every gate below is **green**. If the model itself must change, stop and run `formalize-spec` first.

## Steps

### 1. Map the model to Java

Write a map before editing code, one line per item:

- **pure operator** → the `domain/` method that implements it (`PriorityScheduler`, `OverbookingPolicy`, ...),
- **label** → the Java atomic unit that implements it: the lock hold in `PriorityAdmissionQueue`, or the SQL statement or transaction in `ReservationCommitter` / `EventRepository`,
- **constant** → the configuration property or record field that carries it.

Done when every operator, label and constant the change touches has one Java home. A label that needs two Java units, or two labels in one unit, is a design mismatch: change the Java so the units match, or hand back to `formalize-spec`.

### 2. Pure operators

For each translatable operator (see the rule table in `tools/tla2java/README.md`):

1. Add or update its entry in `tools/tla2java/priority-scheduler.properties`, then `mise run tla2java:gen`.
2. Extend `tools/tla2java/conformance/` so TLC evaluates the operator on every small input, then `mise run tla2java:table`.
3. Make `TlaConformanceUnitTest` compare both the generated method and the hand-written `domain/` method with the table.

The hand-written method stays the one production calls; the generated one is the oracle.

### 3. Steps

Implement each label as its atomic unit from the map. Inside that unit (under the lock, or right after the statement) call `StepProbe.record` once, with the fields the label reads or writes. Update `tools/tla2java/trace/trace-mapping.properties` so the probe step maps to the label and its fields map to the model's variables.

When a step makes a decision (accept, reject, choose), give it a `DIAGNOSTIC_DEBUG` entry in `OverbookingLogEvent` and teach `scripts/verify-log-trace.mjs` to check it against the model's rule, so real logs can be checked after the fact (`mise run logs:verify`).

### 4. Tests

- A unit test per rule in the ledger from `formalize-spec`, named for the rule.
- A jqwik property for each rule that holds for all inputs.
- For a concurrency rule, a deterministic test that drives the exact interleaving TLC would need to break it.

Every test must go **red** when the code it guards is broken: break the guard once, see the test fail, revert.

### 5. Run the gates until green

1. `./gradlew :backend-guarded:check`: Spotless, ArchUnit, jqwik and every test pass.
2. `mise run tla2java:check`: generated Java and the TLC table are current.
3. `mise run trace:validate` **three times in a row**: every run prints `0 rejected`. One run records only 30 traces; an atomicity gap that appears in a few percent of runs needs more.
4. `./gradlew :backend-guarded:pitest`: the mutation threshold holds.
5. `mise run logs:verify:test`: the log verifier's own tests pass.
6. `mise run spec:check`: when it reports `STALE_SPEC`, run the `write-business-spec` skill and check again.

Done when all six hold with no edits after them.

## When a gate stays red

A trace rejection or a conformance mismatch means the Java and the model disagree. Decide which one states the intended behaviour, fix that side, and say which in the report. The mapping files describe the Java as it is; edit them only to describe it more accurately, never to make a rejection pass.

## Report

Tell the user the map from step 1, the gate results from step 5 (with counts), every red check performed, and any disagreement resolved and on which side.
