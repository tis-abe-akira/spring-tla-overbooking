# Formal binding: <app name>

Binds the skills `formalize-spec` and `implement-from-spec` to one app. Save as `<app folder>/.agents/formal-binding.md` (the repository root when it holds one app). Fill every row; write `none` for a role this project lacks. A gate written `none` is reported as **not covered** in every hand-off and report, so the gap stays visible.

## Specification

| Role | Here |
|---|---|
| memo (natural-language rules, the source) | |
| safe model | `<Model>.tla`, config `<Model>.cfg` |
| bug model (the race without the guard) | or `none` |
| model folder (for the committed-translation check) | |

## Implementation

| Role | Here |
|---|---|
| implementation module | language, framework, module path |
| pure-operator home | package or folder for side-effect-free decision code |
| atomic units | where locks, SQL statements and transactions live |
| constants | config properties or record fields that carry model constants |
| step probe | API that records one event per atomic unit, or `none` |
| decision log | structured log for decisions and its verifier, or `none` |
| unit / property tests | frameworks |

## Translator (pure operators → code)

All rows `none` when the project has no translator; pure operators are then checked by property tests only.

| Role | Here |
|---|---|
| rule table (translatable constructs) | |
| operator list | |
| conformance table source | |
| conformance test | |
| trace mapping (probe step → label, field → variable) | |

## Gates

| Gate | Command | Green when |
|---|---|---|
| model check (safe) | e.g. `.agents/skills/formalize-spec/run-tlc.sh spec/<Model>.tla` | no violation (exit 0) |
| model check (bug) | or `none` | violation reported (exit 12 for an invariant, 13 for a property) |
| build and tests | | all pass |
| translator current | or `none` | no stale output |
| regenerate translator output | or `none` | (generators, not gates) |
| trace validation | or `none` | 0 rejected, three runs in a row |
| mutation | or `none` | threshold holds |
| log verifier | or `none` | all pass |
| reader-facing spec fresh | or `none` | |
