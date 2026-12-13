---
name: formalize-spec
description: Turn a business rule from a natural-language memo into a TLA+ / PlusCal model and prove it with TLC, before any implementation is written. Use when adding or changing a business rule, invariant, or concurrency step in an app that keeps a formal model.
---

# Formalize a business rule in TLA+

The **memo** is the source; the **model** is what TLC checks; the implementation is written from the model afterwards with `implement-from-spec`. This skill ends when the model is **green** on every gate below. Implementation work is out of scope: hand it to `implement-from-spec`.

Every path, command and tool below is named by its role (memo, safe model, bug model, atomic unit, translator rule table, gate). The **binding** says what each role is for one app: `.agents/formal-binding.md` in the app's own folder, so a repository with several apps holds one per app. Use the binding nearest to the files you change, walking up to the repository root.

## Steps

### 0. Read the binding

Find and read the binding. When there is none, copy `binding-template.md` (next to this file) to `<app folder>/.agents/formal-binding.md` and fill it with the user: the memo, the model files, where the implementation's locks, SQL statements and transactions live, and the gate commands. A project starting from zero writes the memo and a first safe model whose only invariant is the rule the app exists to protect. When the project has no command to run TLC yet, use `run-tlc.sh` next to this file (`run-tlc.sh <path/to/Model.tla>`; exit code 0 no violation, 12 safety violation, 13 liveness violation) and write that command into the binding's gate rows.

Done when every role used below has a value or `none` in the binding.

### 1. Check the rule is in the memo

The rule must be stated in the memo in plain language, with the numbers it depends on. When it is missing or ambiguous, write it with the user before modelling. Done when a reader of the memo alone could say which requests the rule accepts and rejects.

### 2. Make a rule ledger

List every rule the change touches, old and new, and give each one exactly one home:

- an **invariant** in the safe model (added to `INVARIANTS` in its config),
- a **temporal property** (added to `PROPERTIES`),
- a **guard** inside an action, or
- **out of model**, with the reason (an input boundary such as validation, or a scale effect TLC cannot reach).

Done when every rule in the ledger has a home. Keep the ledger: step 6 and the hand-off use it.

### 3. Model decisions as pure operators

Put every decision (who goes next, is there room, is this a duplicate) in a pure operator in the `define` block: arguments in, value out, no variables written. Steps call these operators. Pure operators are the part `implement-from-spec` can check one input at a time against the implementation.

When the binding names a translator rule table, stay inside its constructs, so the implementation can be generated and checked. A construct outside the table is allowed only when no translatable form exists; name it in the hand-off.

### 4. Cut steps at the implementation's atomic units

Each PlusCal label is one **atomic unit** of the implementation: one hold of a lock, one SQL statement, or one transaction. A wait that releases the lock (`Condition.await`, `Object.wait`, a database lock released by commit) ends the unit: the code before the wait and the code after it are two labels, and other processes can run in between. Before writing labels, write down which unit each label will be, using the binding's atomic-unit locations. When one unit would need two labels, or one label would need two units, change the design until they match.

A mismatch here is invisible to TLC: the model proves a system that is more atomic than the code. In the reference project four such gaps were found later by trace validation: a check and a write merged in one label but split in code, one read done as two SQL queries, a check order that differed, and a release-then-requeue split over two lock holds that let a request overtake uncounted, which was a real bug. Done when every label has its named unit.

### 5. Keep the bug model honest

When the binding has a bug model and the rule protects against a race, the bug model must still show the race without the guard. Add the scenario there when it is new. When the binding has no bug model, the red check in step 6 is the only evidence the invariant can fail; say so in the hand-off.

### 6. Run the gates until green

Run each command from the binding and read its result:

1. **Model check (safe)**: no invariant or property violated. Record states generated, distinct states and depth.
2. **Red check** for every new invariant or property in the ledger: break the one place that keeps it true (one edit), run the safe model check, and see TLC report that invariant or property. That place is usually a guard; for an invariant the structure keeps true (one barber, one lock), it is the step that restores the invariant, and for a temporal property it can be a process's fairness. Revert the edit. An invariant that stays green after the edit checks nothing; strengthen it.
3. **Model check (bug)**: still reports a violation, with the exit code the binding gives.
4. `git diff --exit-code -- <model folder>` after the safe model check: the PlusCal translation is committed.

Done when every gate the binding names holds in one run, with no edits after it.

## Hand-off

Report to the user and to `implement-from-spec`:

- the rule ledger (rule, home, invariant or label name),
- for each new or changed label, its atomic unit,
- the TLC numbers from step 6,
- any operator outside the translator rule table,
- every gate the binding marks `none`, as **not covered**.
