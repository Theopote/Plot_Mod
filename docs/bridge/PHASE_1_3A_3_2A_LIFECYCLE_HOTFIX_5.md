# Phase 1.3A.3.2A — Lifecycle Hotfix 5

**Baseline:** `57a264a` (post Hotfix 4 closure docs). Consistency only — **no excavation / no 1.3A.3.2B**.

## Defects fixed

| ID | Fix |
|---|---|
| P1 Deck vs CUT order | Formal `planEnd`: deck ownership before CUT (match analysis). Clearance still required on deck columns. Non-deck CUT diagnosed before clearance so overhanging soil does not false-report `clearance`. |
| P1 Abut CUT stats | `classifyJoin`: when surface sits above abut top, `delta < 0` → `CUT` before `net==0` → `NONE`. |
| P1 Conflict vs CUT | Planner: `ABUT_CONFLICT` before `CUT`; removed `delta < 0 && kind != OWNED_BY_ABUT` widen that mislabeled conflict as `approach_cut`. |
| H503 assert | Control/destroy uses `approachAbutSupportOk` (not `approachStructureIntact` with AIR fill targets). |

## Tests

- H504: diagonal deck overlap + overhang air gap — OWNED_BY_DECK, plan succeeds; fence → `clearance`.
- H505: `classifyJoin(70,64,-7,60)==CUT`; solid high ground → `approach_cut`; abut analysis does not hide CUT as NONE.
- H506: `classifyJoin(70,64,-7,66)==ABUT_CONFLICT`; formal refuse `abut_conflict` (not `approach_cut`).

## Stop line

Re-close 1.3A.3.2A after JUnit + GameTest + smoke. Still **no limited excavation**.
