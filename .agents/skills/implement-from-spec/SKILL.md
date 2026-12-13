---
name: implement-from-spec
description: Implement or change application code from a TLA+ model and prove the two agree with gates (operator conformance, TLC trace validation). Use after formalize-spec has changed the model, or when code must change in a way the model already covers.
---

# Implement a TLA+ model

The **model** is the authority. The implementation is written from it by hand, so their agreement is checked by gates instead of trusted. This skill ends when every gate below is **green**. When the model itself must change, stop and run `formalize-spec` first.

Every path, command and tool below is named by its role. The **binding** says what each role is for one app: `.agents/formal-binding.md` in the app's own folder; use the one nearest to the files you change. When there is none, create it with step 0 of `formalize-spec`.

## Steps

### 0. Read the binding

Find and read the binding. Done when you know the implementation module, the pure-operator home, the atomic-unit locations, the step probe, the translator files and every gate command, or that a role is `none`.

### 1. Map the model to code

Write a map before editing code, one line per item:

- **pure operator** → the method in the pure-operator home that implements it,
- **label** → the atomic unit that implements it: a lock hold, a SQL statement, or a transaction. A wait that releases the lock (`Condition.await`, `Object.wait`) ends one hold and starts the next, so each side is its own label,
- **constant** → the configuration property or record field that carries it.

Done when every operator, label and constant the change touches has one home. A label that needs two units, or two labels in one unit, is a design mismatch: change the code so the units match, or hand back to `formalize-spec`.

### 2. Pure operators

When the binding has a translator, for each operator inside its rule table:

1. Add or update its entry in the operator list, then regenerate.
2. Extend the conformance table source so TLC evaluates the operator on every small input, then regenerate the table.
3. Make the conformance test compare both the generated method and the hand-written method with the table.

The hand-written method stays the one production calls; the generated one is the oracle. When the binding has no translator, a property test over all small inputs stands in for the table.

### 3. Steps

Implement each label as its atomic unit from the map. When the binding has a step probe, call it once inside that unit (under the lock, or right after the statement) with the fields the label reads or writes, and update the trace mapping so the probe step maps to the label and its fields map to the model's variables.

When the binding has no trace validation, nothing checks the map from labels to atomic units after the fact. Make each atomic unit check the safe model's invariants itself instead: at the end of the unit, still holding the lock, assert every invariant the unit can see (for Java, `assert invariantsHold()`, with assertions on in tests). A broken unit then fails at the step that broke the invariant, not at a later assertion on the result.

When a step makes a decision (accept, reject, choose) and the binding has a decision log, give the decision a log entry and teach the log verifier to check it against the model's rule, so production logs can be checked after the fact.

### 4. Tests

- A unit test per rule in the ledger from `formalize-spec`, named for the rule.
- A property test for each rule that holds for all inputs.
- For a concurrency rule, a deterministic test that drives the exact interleaving TLC would need to break it. Take the interleaving from the bug model's counterexample, and force it with a test seam: a hook inside the atomic unit where the race would open, which starts the competing thread and waits until it is blocked on the lock (or has finished, if the code is broken). When the binding has no trace validation, this test is required for every rule the bug model breaks.

Every test must go **red** when the code it guards is broken: break the guard once, see the test fail, revert.

### 5. Run the gates until green

Run each gate command from the binding:

1. **Build and tests**: every check and test passes.
2. **Translator current**: generated code and the TLC table are current.
3. **Trace validation**, **three times in a row**: every run reports 0 rejected. An atomicity gap that shows in a few percent of runs needs more than one run to appear.
4. **Mutation**: the threshold holds.
5. **Log verifier**: its own tests pass.
6. **Reader-facing spec fresh**: when it reports stale, run the skill the binding names and check again.

Done when every gate the binding names holds, with no edits after them.

## When a gate stays red

A trace rejection or a conformance mismatch means the code and the model disagree. Decide which one states the intended behaviour, fix that side, and say which in the report. The mapping files describe the code as it is; edit them only to describe it more accurately, never to make a rejection pass.

## Report

Tell the user the map from step 1, the gate results from step 5 (with counts), every red check performed, any disagreement resolved and on which side, and every gate the binding marks `none`, as **not covered**.
