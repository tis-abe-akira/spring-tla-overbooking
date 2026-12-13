# Formal binding: barbershop (居眠り床屋)

Binds the skills `formalize-spec` and `implement-from-spec` to one app. The repository holds one app, so this file sits at the repository root. A gate written `none` is reported as **not covered** in every hand-off and report.

Why each value was chosen (the requester could not answer questions during the work): see `spec/DECISIONS.md`.

## Specification

| Role | Here |
|---|---|
| memo (natural-language rules, the source) | `spec/README.md` |
| safe model | `spec/BarberShop.tla`, config `spec/BarberShop.cfg` |
| bug model (the race without the guard) | `spec/BarberShopBug.tla`, config `spec/BarberShopBug.cfg` (the barber's "queue is empty" check and "go to sleep" are two lock holds: lost wake-up) |
| model folder (for the committed-translation check) | `spec/` |

## Implementation

| Role | Here |
|---|---|
| implementation module | Java 25, no framework, Gradle; `src/main/java/barbershop/` |
| pure-operator home | `src/main/java/barbershop/ShopRules.java` (static, side-effect-free) |
| atomic units | `src/main/java/barbershop/BarberShop.java`: every unit is one hold of the single `ReentrantLock lock`; `Condition.await` on `barberWake` / `haircutDone` ends a hold |
| constants | `Chairs` → constructor argument `BarberShop(int chairs)`; `N` (number of customers) is a model bound only, not an implementation constant |
| step probe | none |
| decision log | none |
| unit / property tests | JUnit 5 (`src/test/java/barbershop/`); property tests are exhaustive loops over small inputs in plain JUnit |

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
| model check (safe) | `.agents/skills/formalize-spec/run-tlc.sh spec/BarberShop.tla` | no violation (exit 0) |
| model check (bug) | `.agents/skills/formalize-spec/run-tlc.sh spec/BarberShopBug.tla` | violation reported (exit 12, invariant `NoSleepingWithWaiters`) |
| committed translation | `git diff --exit-code -- spec/` after both model checks | exit 0 |
| build and tests | `./gradlew build` | all pass |
| translator current | none | |
| regenerate translator output | none | |
| trace validation | none | |
| mutation | none | |
| log verifier | none | |
| reader-facing spec fresh | none | |
