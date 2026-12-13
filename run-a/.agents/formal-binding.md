# Formal binding: barbershop (居眠り床屋)

Binds the skills `formalize-spec` and `implement-from-spec` to this repository (one app, so the binding lives at the root). Rows written `none` are reported as **not covered** in every hand-off and report. Why each value was chosen is recorded in `spec/DECISIONS.md`.

## Specification

| Role | Here |
|---|---|
| memo (natural-language rules, the source) | `spec/README.md` |
| safe model | `spec/Barbershop.tla`, config `spec/Barbershop.cfg` |
| bug model (the race without the guard) | `spec/BarbershopBug.tla`, config `spec/BarbershopBug.cfg` (lost wake-up: the barber's "queue is empty" check and "go to sleep" are two lock holds) |
| model folder (for the committed-translation check) | `spec/` |

## Implementation

| Role | Here |
|---|---|
| implementation module | Java 25, no framework, Gradle; `src/main/java/barbershop/` |
| pure-operator home | `src/main/java/barbershop/BarberRules.java` (static, side-effect-free methods) |
| atomic units | `src/main/java/barbershop/BarberShop.java`: every label is one hold of the single `ReentrantLock lock`; `Condition.await` on `barberWake` / `haircutDone` ends a hold. No SQL, no transactions. |
| constants | `Chairs` → constructor argument `BarberShop(int chairs, …)`; `NumCustomers` → number of customer ids the caller uses (ids `1..n`), not stored |
| step probe | none |
| decision log | none |
| unit / property tests | JUnit 5 (`src/test/java/barbershop/`); property tests are exhaustive loops over small inputs and randomized concurrent runs, written in plain JUnit 5 |

## Translator (pure operators → code)

No translator in this project; pure operators are checked by property tests only.

| Role | Here |
|---|---|
| rule table (translatable constructs) | none |
| operator list | none |
| conformance table source | none |
| conformance test | none |
| trace mapping (probe step → label, field → variable) | none |

## Gates

| Gate | Command | Green when |
|---|---|---|
| model check (safe) | `.agents/skills/formalize-spec/run-tlc.sh spec/Barbershop.tla` | no violation (exit 0) |
| model check (bug) | `.agents/skills/formalize-spec/run-tlc.sh spec/BarbershopBug.tla` | violation of `NoSleepWhileWaiting` reported (exit 12) |
| committed translation | `git diff --exit-code -- spec/` after both model checks | exit 0 |
| build and tests | `./gradlew build` | all pass |
| translator current | none | |
| regenerate translator output | none | |
| trace validation | none | |
| mutation | none | |
| log verifier | none | |
| reader-facing spec fresh | none | |
