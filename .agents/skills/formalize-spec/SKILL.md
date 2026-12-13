---
name: formalize-spec
description: Turn a rule in the natural-language policy memo (spec/README.md) into the TLA+ / PlusCal model (spec/OverbookingSafe.tla, spec/OverbookingBug.tla) and prove it with TLC. Use when adding or changing a business rule, invariant, or concurrency step before any Java is written.
---

# Formalize a policy rule in TLA+

The memo (`spec/README.md`) is the source; the model (`spec/OverbookingSafe.tla`) is what TLC checks; the Java in `backend-guarded` is written from the model afterwards with `implement-from-spec`. This skill ends when the model is **green** on every gate below. Hand the Java work to `implement-from-spec`; it is out of scope here.

## Steps

### 1. Check the rule is in the memo

Read `spec/README.md`. The rule must be stated there in plain Japanese, with the numbers it depends on. When it is missing or ambiguous, write it with the user before modelling. Done when a reader of the memo alone could say which requests the rule accepts and rejects.

### 2. Make a rule ledger

List every rule the change touches, old and new, and give each one exactly one home:

- an **invariant** in `OverbookingSafe.tla` (added to `INVARIANTS` in `OverbookingSafe.cfg`),
- a **temporal property** (added to `PROPERTIES`),
- a **guard** inside an action, or
- **out of model**, with the reason (an input boundary such as validation, or a scale effect TLC cannot reach).

Done when every rule in the ledger has a home. Keep the ledger: step 6 and the hand-off use it.

### 3. Model decisions as pure operators

Put every decision (who goes next, is there room, is this a duplicate) in a pure operator in the `define` block: arguments in, value out, no variables written. Steps call these operators.

Stay inside the constructs `tools/tla2java` translates (the rule table in `tools/tla2java/README.md`), so `implement-from-spec` can generate and check the Java. A construct outside that table is allowed only when no translatable form exists; name it in the hand-off.

### 4. Cut steps at Java's atomic units

Each PlusCal label is one **atomic unit** of the Java that will implement it: one hold of a lock, or one SQL statement, or one transaction. Before writing labels, write down which lock, statement or transaction each label will be. When one Java unit would need two labels, or one label would need two Java units, change the design until they match.

This repository has already paid for every mismatch here: four gaps between labels and Java units were found later by trace validation, one of them a real bug (a slot released and the request requeued in two lock holds, letting a PREMIUM overtake uncounted). Done when every label has its named Java unit.

### 5. Keep the bug model honest

If the rule protects against a race, `OverbookingBug.tla` must still show the race without the guard. Add the scenario there when it is new.

### 6. Run the gates until green

Run each command and read its result:

1. `mise run tlc:safe`: no invariant or property violated. Record states generated, distinct states and depth.
2. **Red check** for every new invariant or property in the ledger: break the guard that protects it (one edit), run `mise run tlc:safe`, and see TLC report that invariant. Revert the edit. An invariant that stays green with its guard removed checks nothing; strengthen it.
3. `mise run tlc:bug`: still reports a violation (exit code 12).
4. `git diff --exit-code -- spec/` after `mise run tlc:safe`: the PlusCal translation is committed (`run-tlc.sh` re-translates).

Done when all four hold in one run, with no edits after it.

## Hand-off

Report to the user and to `implement-from-spec`:

- the rule ledger (rule, home, invariant or label name),
- for each new or changed label, its Java atomic unit,
- the TLC numbers from step 6,
- any operator outside the `tools/tla2java` rule table.
