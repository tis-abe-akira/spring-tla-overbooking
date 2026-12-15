# Formal binding: sleeping barber

Binds the skills `formalize-spec` and `implement-from-spec` to this project (`barbershop/`, treated as its own repository root). Created from `.agents/skills/formalize-spec/binding-template.md`.

## Specification

| Role | Here |
|---|---|
| memo (natural-language rules, the source) | `spec/README.md` |
| safe model | `spec/BarberSafe.tla`, config `spec/BarberSafe.cfg` |
| bug model (the race without the guard) | `spec/BarberBug.tla`, config `spec/BarberBug.cfg` |
| model folder (for the committed-translation check) | `spec/` |

## Implementation

| Role | Here |
|---|---|
| implementation module | `barbershop` Gradle module, plain Java 25 (no framework) |
| pure-operator home | `src/main/java/com/example/barbershop/domain/` |
| atomic units | holds of the one `ReentrantLock` in `src/main/java/com/example/barbershop/BarberShop.java` (no SQL, no transactions) |
| constants | `Chairs` → constructor argument of `BarberShop` |
| step probe | none |
| decision log | none |
| unit / property tests | JUnit 5, jqwik |

## Translator (pure operators → code)

| Role | Here |
|---|---|
| rule table (translatable constructs) | none |
| operator list | none |
| conformance table source | none |
| conformance test | none |
| trace mapping (probe step → label, field → variable) | none |

## Gates

Run from the repository root that holds the Gradle wrapper.

| Gate | Command | Green when |
|---|---|---|
| model check (safe) | `barbershop/spec/run-tlc.sh BarberSafe` | no violation |
| model check (bug) | `barbershop/spec/run-tlc.sh BarberBug` | violation reported, exit code 12 |
| build and tests | `./gradlew :barbershop:check` | all pass |
| translator current | none | |
| regenerate translator output | none | |
| trace validation | none | |
| mutation | none | |
| log verifier | none | |
| reader-facing spec fresh | none | |
