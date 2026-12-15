# QTO compatibility and verification report (2026-12-15)

Starting commit: `21a9e8091073896fa73e994f5a39150c4e36756d`. The checkout had
extensive pre-existing staged, unstaged and untracked changes, including core
converter files. They were preserved. The baseline is the **unmodified working
tree**, not a clean commit. JDK: Azul Zulu 21.0.13.1+2. Maven used the wrapper
and the checkout-local `.m2/repository` cache.

| Check | Baseline | Final | Scope |
|---|---|---|---|
| `QtoLegacyCharacterizationTest` | 1 passed | 1 passed; graph isomorphism passed | `spatial-export.ifc`, `ConversionProfiles.CORE`, fixed base IRI, no geometry provider. Named graph names and content compared against the pre-edit snapshot, now bundled as a CI fixture. Empty named graphs are absent from TriG serialization; `prov:generatedAtTime` is normalized because it changes on each run. |
| Focused QTO tests | N/A | Declared extraction: 2 passed; mesh volume: 4 passed; reconciliation: 3 passed; combined service: 4 passed; storey subtotal: 4 passed | Real IFC4 fixture, nested source identity, explicit mm², published SPARQL query and repeated extraction. Synthetic closed and open meshes, wall through-opening, 5% conflict, zero reference, duplicate spatial paths, overlapping decomposition and revision filtering. |
| Normal reactor `install` | Not run before edits | Passed before standalone mesh and reconciliation helpers were added | Core converter: 193 tests, 2 skipped; desktop: 37 passed. |
| `verify -Pintegration` | Not run before edits | Passed after all Java, fixture and query edits | Core converter: 290 tests, 4 skipped; desktop: 37 passed. Full log: `/tmp/ifctolbd-qto-final-verify.log`. |
| Real two-wall IFC4 QTO fixture | N/A | 1 passed | Real converter with materials profile, declared-only sidecar and 11.2 m³ subtotal, two source observations. |
| Stage 3 baseline before readiness edits | 6 passed | 6 passed in focused comparison | Legacy graph, real two-wall conversion and combined service; saved log under `/tmp/ifctolbd-qto-stage3-baseline.log`. |
| Stage 3 readiness and RDF reconciliation | N/A | 9 focused unit tests passed; legacy and real fixture tests passed in the same run | Element count without material, missing evidence, duplicate quantities, unverified openings, room boundary absence, stable finding IRIs, 5% conflict, zero reference and exact RDF comparison. |
| Stage 3 integration reactor | N/A | Passed | 299 converter tests, 4 skipped; 37 desktop tests passed. Log: `/tmp/ifctolbd-qto-stage3-verify.log`. |
| Stage 4 layer estimate | N/A | 3 synthetic tests and 1 real IFC4 integration test passed in focused run | 13 mm board × 25 m² = 0.325 m³; 30 m² host-area alternative = 0.390 m³; repeated material layers retain distinct occurrence identities; normalized 100 mm layer from real converter. |
| Stage 4 integration reactor | N/A | Passed | 303 converter tests, 4 skipped; 37 desktop tests passed. Log: `/tmp/ifctolbd-qto-stage4-verify.log`. |
| Stage 4 supplied room patches | N/A | 3 synthetic tests passed in focused run | Two 30 m² faces with 2 m² opening each yield 28 m² per room; duplicate opening is deducted once; overlapping contact is excluded once; invalid polygon and unlinked boundary are rejected. |
| Stage 4 room-patch integration reactor | N/A | Passed | 306 converter tests, 4 skipped; 37 desktop tests passed. Log: `/tmp/ifctolbd-qto-room-verify.log`. |
| Stage 4 rule profiles | N/A | 2 profile and 4 patch tests passed; baseline graph comparison passed | Versioned local parser rejects unknown operations; below/at/above threshold behavior, reveal treatment and mixed-profile aggregation are checked. The 0.5 m² profile is illustrative, not a standard. |
| Stage 4 rule-profile integration reactor | N/A | Passed | 309 converter tests, 4 skipped; 37 desktop tests passed. Log: `/tmp/ifctolbd-qto-rules-verify.log`. |
| Stage 5 revision comparison | N/A | Focused real IFC4 revision and synthetic classification tests passed | Two versions of the small storey fixture, with one net volume changed from 5.6 to 5.88 m³, plus explicit material, geometry, rule, identity and duplicate cases. Log: `/tmp/ifctolbd-qto-revision-focused.log`. |
| Stage 5 revision CLI and graph | N/A | 6 focused tests passed; full reactor passed | Packaged JAR contains the command; two real IFC4 sidecars compared with zero changes. A synthetic change graph was queried for the exact 0.28 m³ delta and output overwrite rejection. Full reactor: 315 converter tests, 4 skipped, and 37 desktop tests; log `/tmp/ifctolbd-qto-revision-verify.log`. |
| Stage 5 exclusive assembly and itemized subtotal | N/A | Focused tests and full reactor passed | Whole 6 m³ assembly versus complete 4 + 2 m³ parts, missing part and cycle exclusions, and SPARQL sum of two contributors equal to the declared 11.2 m³ subtotal. Full reactor: 317 converter tests, 4 skipped, and 37 desktop tests; logs `/tmp/ifctolbd-qto-assembly-focused.log` and `/tmp/ifctolbd-qto-assembly-verify.log`. |
| Stage 6 itemized CSV | N/A | Focused tests and full reactor passed | Summary, contributor and exclusion rows, missing versus zero, spreadsheet formula protection, existing-output rejection. Full reactor: 319 converter tests, 4 skipped, and 37 desktop tests; logs `/tmp/ifctolbd-qto-csv-focused.log` and `/tmp/ifctolbd-qto-csv-verify.log`. |
| Runnable CSV example | N/A | Passed | Compiled against the final shaded JAR, converted the small IFC4 fixture, and parsed the output with Python `csv` and `decimal`: 3 rows, 2 contributors, exact 11.2 m³ sum matching summary. |
| Conflict and trace queries | N/A | Passed | The conflict query returned both 5.88 and 5.6 m³ candidates from a combined finding and observation graph; the declared subtotal trace query matched the Java 11.2 m³ sum. Focused log `/tmp/ifctolbd-qto-query-focused.log`. |
| Full profile (`verify -Pfull`) | Not run before QTO edits | Passed on rerun: 323 converter tests, 5 skipped, and 37 desktop tests | Initial run failed because `/tmp` filled with generated ifcOWL files; the failed legacy geometry selection test passed when rerun alone after temporary files were cleared. The full rerun used a spacious temporary directory. Logs: `/tmp/ifctolbd-qto-full-verify.log`, `/tmp/ifctolbd-qto-full-failure-focused.log`, `/tmp/ifctolbd-qto-full-verify-retry.log`. |
| Focused reactor `-pl IFCtoLBD -am test` after the helpers | Not run before edits | Passed | Core converter: 200 tests, 2 skipped. The baseline graph comparison was separately rerun with the integration profile. |
| MCP `check`, version integration, smoke | Not run before edits | Passed | Smoke failed inside the filesystem sandbox (0 of 18 responses), then passed outside it. |
| Packaged standalone CLI | N/A | Passed | One observation in Turtle; existing output path rejected. |
| Documentation links | N/A | Passed | `node .github/scripts/check-doc-links.cjs`. |

The saved baseline dataset and note are under
`/tmp/ifctolbd-qto-baseline/`; the graph is also bundled at
`IFCtoLBD/src/test/resources/qto/legacy-spatial-export-core.trig` for CI.
The TriG SHA-256 is
`1b2fd93d0a5c1d4a1cf7b0090ba2d483773f16166c55afd4d577b845a4a395cd`.
The first baseline build stopped before tests because the default home Maven
repository was read-only; rerunning with the writable checkout-local cache
passed. No other pre-existing test failure was observed in the baseline run.

## Compatibility not established

- The required legacy matrix across property levels, blank nodes, filters,
  materials, geometry, spatial ZIPs, JSON, spreadsheets, Turtle, TriG, old
  viewer files and ProductExtractor was not captured before production edits.
  Compatibility for those workflows is unverified despite the final reactor
  tests passing.
- An existing Java client binary was not compiled against this working-tree
  baseline and rerun against the final artifact. Binary compatibility is
  unverified.
- IFC2X3 QTO extraction, type-origin quantities, malformed quantity cycles in
  real IFC input, cancelled QTO operations and repeated full conversions were
  not exercised. External geometry backends were absent; only synthetic meshes
  exercised geometry-derived QTO.
- Disabled, declared-only and geometry-enabled timing and peak-memory
  benchmarks on the same model were not run. No performance claim is made.
- The JSON Schema file and Java parser implement the same restricted profile
  fields, but an independent JSON Schema validator was unavailable in this
  environment. External schema validation is unverified.
- No QTO dependency was added, so no dependency scan was run for this patch.
  The repository-wide advisory scan was not run.

This work supplies the opt-in declared-quantity sidecar, optional conservative
mesh-volume observations, profile-specific Java readiness findings, strict RDF
candidate comparison and a declared-only storey material subtotal for
unambiguous direct assignments. It does **not** select accepted physical totals
or resolve the backend's unverified opening treatment. The layer operation is an
estimate from supplied area, not verified material allocation. Supplied planar
room patches can be overlaid provisionally, but automatic patch detection and
accepted finish area are unavailable. A limited exact-identity QTO sidecar
revision comparison is available; accepted-total and SPOT comparisons are not.
Accepted physical aggregation, QTO SHACL shapes, desktop, viewer, MCP QTO tools,
general QTO JSON/XLSX exports and BCF issues remain
unimplemented. The two requested takeoff workflows are therefore not available
in full, and this work is not release ready for QTO.
