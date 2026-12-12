---
name: write-business-spec
description: Generate or update human-readable Japanese business specifications (data model, use cases, screen spec & manual) under docs/spec/ from the repository's TLA+ specs, Spring Boot domain/API code, and React frontend components. Strictly preserves human-freeze blocks byte-for-byte while flagging stale freeze blocks for human review via mise run spec:check.
---

# Write business specifications from TLA+ models, Java code, and UI

Generate or update readable Japanese business specifications under `docs/spec/` from the formal TLA+ specifications (`spec/*.tla`, `spec/*.cfg`), the guarded Spring Boot domain, API, error/log catalogs, and tests (`backend-guarded/src/**`), and the React frontend (`frontend/src/**`).

## Non-negotiable rules for `human-freeze` blocks

Human authors can freeze domain rationale, business-policy background, regulatory or operational context, or edge-case notes that do not live in code or TLA+ models using this Markdown comment pair:

```markdown
<!-- human-freeze:start id="<unique-id>" watches="<comma-separated-paths>" verified-hash="<12-char-hash>" -->
... human-authored Markdown ...
<!-- human-freeze:end -->
```

When running this skill:

1. **Never edit, reword, reformat, or delete the text inside any `human-freeze` block.** Copy every block byte-for-byte into the updated file.
2. **Never silently update `verified-hash` on an existing `human-freeze` block.** A stale `verified-hash` means a watched TLA+, Java, config, or frontend file changed since the human last reviewed that note. Leave `verified-hash` unchanged, report the stale block clearly to the user with what changed in its watched files, and show the confirmation command `mise run spec:confirm-freeze -- <id>` for after they review it.
3. **Always require `watches="..."` on every `human-freeze` block.** A frozen block without `watches` cannot be drift-checked and fails `mise run spec:check`.
4. **Never invent new `human-freeze` blocks without the user asking**, except when creating an initial template example explicitly marked as an editable human note.

## Procedure

### 1. Extract current facts deterministically

Run the extractor first so you do not miss any TLA+ constant or invariant, Java domain policy, error code, log event, REST endpoint, property/concurrency test, or frontend tab/mode:

```sh
mise run spec:extract
```

To compute the exact 12-character `snapshot-hash` for a spec file's watched files:

```sh
mise run spec:hash "spec/OverbookingSafe.tla,spec/OverbookingSafe.cfg,backend-guarded/src/main/java/com/example/overbooking/guarded/domain/OverbookingPolicy.java"
```

### 2. Inventory existing `human-freeze` blocks

Before editing any file under `docs/spec/`, read the existing file and list every `human-freeze` block (`id`, `watches`, `verified-hash`, and exact body). Keep every block intact in its section.

### 3. Write or update readable Japanese specifications

Write `docs/spec/` in **plain business Japanese** so PdM and domain stakeholders can review and agree on policy rules AND screen behavior without reading TLA+, Java, or TypeScript code:

- Explain every business rule, invariant, error condition, and UI workflow in plain Japanese (place code, SQL, or TLA+ identifiers only in parentheses or reference tables).
- **Start every stakeholder document (`data-model.md`, `UC-*.md`, `UI-*.md`) with a standalone `## はじめに（この文書の目的と対象業務）` section right after the `#` title, before any table, diagram, GIF, or numbered body section.** A stakeholder opening any single file directly must understand the business context before seeing rules or UI details. Cover these four points concisely in business language:
  1. **対象とする業務と背景:** What business domain and problem this system addresses, and why these rules or screens exist (avoid opening with ports, class names, or implementation jargon).
  2. **この文書で定義し合意すること:** What exact decisions or behaviors this document specifies for stakeholder sign-off.
  3. **想定読者と関連文書:** Who reads this document, and links to sibling specs (`data-model.md`, `UC-*.md`, `UI-*.md`) for concerns defined elsewhere.
  4. **対象外（スコープ外）:** What adjacent business topics this document explicitly leaves out.
- Keep one document per bounded topic under `docs/spec/`:
  - `docs/spec/README.md`: 目次、読み方、`human-freeze` 記法とドリフト検知の運用手順。
  - `docs/spec/data-model.md`: はじめに、業務用語集、Mermaid ER 図、エンティティ定義、状態遷移図、エラーカタログ（意味とメッセージ）、ログ方針、合意してほしい論点。
  - `docs/spec/UC-01_reservation-and-priority.md`: はじめに、予約受付・ランク別予備枠・優先待機（K=3）・重複防止のユースケース仕様書、合意してほしい論点。
  - `docs/spec/UI-01_screen-spec-and-manual.md`: はじめに、画面仕様書とスクリーンショット（`docs/spec/images/`）付き操作マニュアル、合意してほしい論点。
- Each UC specification includes:
  - はじめに（対象業務の背景、この文書で定義・合意する範囲、想定読者・関連文書・対象外）
  - 関係する当事者（アクター）
  - 事前条件・事後条件
  - 基本フロー（正常系）
  - 代替フロー・例外フロー（拒否条件とエラーコード）
  - 常に成り立つ業務上の不変条件（TLA+ と自動テストが毎回検証している約束）
  - 検証手段と検証範囲の限界（モデルスケールと実運用の違い等）
  - 合意してほしい論点
- Put the freshness header at line 1 of every generated spec file:

```markdown
<!-- spec-meta: watches="<file1,file2,...>" snapshot-hash="<12-char-hash>" -->
```

### 4. Verify opening context, freeze integrity, and drift status

Before finishing, verify both readability and deterministic checks:

1. Read the opening lines of every stakeholder document (`data-model.md`, `UC-*.md`, `UI-*.md`) and confirm each one has `## はじめに（この文書の目的と対象業務）` covering all four required points before the first table, diagram, image, or `## 1.` heading.
2. Run:

```sh
mise run spec:check -- --verify-freeze-unchanged
```

- If `FREEZE_MUTATED` or `FREEZE_DELETED` appears, restore the frozen block immediately from git `HEAD`.
- If `STALE_SPEC` appears, re-check the watched files and update the generated text and `snapshot-hash`.
- If `STALE_FREEZE` appears, do **not** update `verified-hash` yourself. Report each stale freeze block to the human with:
  - the file path and freeze `id`
  - which watched files changed
  - a concise summary of what changed in the TLA+ spec, backend, or frontend
  - the command to confirm after review: `mise run spec:confirm-freeze -- <id>`
