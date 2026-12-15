# Declared IFC quantity sidecar (experimental)

This opt-in Java API preserves individual `IfcElementQuantity` source records in a
separate RDF model. Legacy conversion and its output are unchanged. The sidecar
contains source quantity identity, original numeric value, normalized SI value
when supported, explicit or project unit, model and revision IRIs, mapped product
IRI, IFC class, and a source path. Nested complex quantities retain their parent
links. Unknown units produce `UNRESOLVED_UNIT`; unsupported conversions produce
`UNSUPPORTED_UNIT_CONVERSION`. Neither is safe to sum.

This is **source evidence for a takeoff**, not a verified physical total. The
optional Java service can add conservative mesh-volume candidates and produce
a declared-only storey subtotal under narrow conditions. Profile-specific
readiness reports and strict RDF observation comparison are available. It does
not calculate room-facing area or accepted totals. No national or
contractual measurement rule is implemented.

Two standalone Java helpers support later reconciliation. `QtoMeshVolume.measure`
calculates cubic metres only for a closed, consistently oriented triangle mesh
with a known unit scale; its result code explains why other meshes are rejected.
It uses the mesh supplied by a caller and does not start a geometry backend.
It does not detect every self-intersection or prove how the backend treated IFC
openings, so its result is not yet an accepted takeoff measurement.
`QtoReconciler.compare` compares two candidates only when their subject,
revision, kind, definition, scope, opening treatment and unit match. The second
candidate is the named reference; at a zero reference the relative difference
is undefined and only the absolute tolerance applies. Neither helper selects
a candidate for an accepted takeoff total.

## Java

```java
try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
     IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.org/lbd/")) {
    Model sidecar = converter.extractDeclaredQuantities(
        new ConversionRequest("building.ifc", ConversionProfiles.CORE),
        "https://example.org/models/building",
        "https://example.org/models/building/revisions/2026-12-15");
    try {
        RDFDataMgr.write(System.out, sidecar, RDFFormat.TURTLE_PRETTY);
    } finally {
        sidecar.close();
    }
}
```

The standalone `QtoDeclaredQuantities_CLI` accepts an IFC path, LBD base IRI,
model IRI, revision IRI and a **new** output Turtle path. It refuses to overwrite
an existing file. Build the shaded converter JAR first, then run:

```sh
./mvnw -pl IFCtoLBD -am package -DskipTests
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.QtoDeclaredQuantities_CLI \
  IFCtoLBD/src/test/resources/spatial-export.ifc \
  https://example.org/lbd/ https://example.org/models/example \
  https://example.org/models/example/revisions/1 /tmp/example-qto.ttl
```

The command reports the number of source observations and diagnostic codes. A
zero diagnostic count does not establish that a requested takeoff is complete.

For Java callers that need the legacy conversion and optional mesh evidence in
one operation, use `convertForQuantityTakeoff(request, modelIri, revisionIri,
measureGeometry)`. The returned `QtoConversionResult` owns both results:

```java
try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
     IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.org/lbd/");
     QtoConversionResult result = converter.convertForQuantityTakeoff(
         new ConversionRequest("building.ifc", ConversionProfiles.CORE),
         "https://example.org/models/building",
         "https://example.org/models/building/revisions/1", true)) {
    System.out.println(result.getQtoStatus());
    RDFDataMgr.write(System.out, result.getQuantities(), RDFFormat.TURTLE_PRETTY);
    // result.getConversion() still exposes the normal conversion graphs.
}
```

With `measureGeometry=false`, the geometry provider is never loaded for QTO.
With `measureGeometry=true`, only mapped walls and slabs are candidates. A
missing mesh, invalid solid, missing unit or unverified opening treatment is
reported in the sidecar. A failure during QTO geometry loading leaves the
successful legacy result accessible with `getQtoStatus() == "failed"`. The
service does not calculate an accepted total yet.

For a storey and a directly assigned material, the declared-only subtotal is:

```java
QtoCalculationService qto = new QtoCalculationService(result);
QtoStoreyMaterialVolume.Report report = qto.summarizeDeclaredMaterialVolume(
    storeyIri, concreteMaterialIri, revisionIri);
System.out.println(report.declaredSubtotalCubicMetres());
report.contributors().forEach(System.out::println);
report.exclusions().forEach(System.out::println);
QtoReadinessService.Report readiness = qto.check(
    report.contributors().getFirst().elementIri(), revisionIri,
    QtoReadinessService.Profile.MATERIAL_VOLUME);
readiness.findings().forEach(System.out::println);
```

Use a conversion profile that includes both BOT spatial links and material
assignments. The helper selects exact `NetVolume` declarations for elements
directly in the storey or its spaces, counts each element URI once, and rejects
duplicates, invalid or unresolved values, ambiguous material assignments and
parent/part overlap. The subtotal is `null` when no declaration qualifies;
zero means a qualifying zero declaration. It does not allocate layered or
composite materials, check openings, or reconcile with measured geometry.
The topology and sidecar must refer to the same revision.
For an explicitly selected assembly policy, call the overload with
`QtoStoreyMaterialVolume.AssemblyPolicy.WHOLE_ASSEMBLY` or `CONSTITUENTS`.
With a 6 m³ parent and complete 4 + 2 m³ parts, either policy yields 6 m³
without double counting. The constituents policy reports
`INCOMPLETE_DECOMPOSITION` if a selected parent names a part outside the
selected scope. Cycles are excluded. The original overload keeps its existing
overlap exclusion behavior. `report.toModel()` exports a detached itemized
subtotal graph; the
[trace query](../examples/quantity-takeoff/trace-declared-storey-subtotal.rq)
links each selected observation to its element and the declared subtotal.
Exclusions and scoped counts remain in the graph even when the subtotal is
missing. This remains a declared subtotal, not an accepted material volume.
For a spreadsheet-readable item list, call
`qto.exportDeclaredMaterialVolumeCsv(report, Path.of("new-items.csv"))`.
The CSV has one summary row and separate contributor and exclusion rows, with
unrounded decimal values and an explicit empty total for missing evidence.
It protects text cells that spreadsheet software might interpret as formulas
and refuses to replace an existing file.
The [runnable Java example](../examples/quantity-takeoff/DeclaredSubtotalCsvExample.java)
uses the small IFC4 fixture's one storey and one material:

```sh
mkdir -p /tmp/qto-example-classes
javac -proc:none -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  -d /tmp/qto-example-classes \
  examples/quantity-takeoff/DeclaredSubtotalCsvExample.java
java -cp /tmp/qto-example-classes:IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  DeclaredSubtotalCsvExample \
  IFCtoLBD/src/test/resources/qto/qto-storey-ifc4.ifc \
  /tmp/qto-items-new.csv
```

Build the shaded JAR with `./mvnw -pl IFCtoLBD -am package -DskipTests`
first if needed. The example prints 11.2 m³ and writes one summary plus two
contributor rows. Its automatic choice of the first storey and material is
specific to this fixture; select explicit IRIs for other models.
The generated [two-wall IFC4 fixture](../IFCtoLBD/src/test/resources/qto/qto-storey-ifc4.ifc)
has two 5.6 m³ declarations. Its
[declared concrete by storey query](../examples/quantity-takeoff/concrete-by-storey-declared.rq)
returns 11.2 m³ on the union of the conversion and sidecar models. That query
is specific to the fixture and does not perform the helper's exclusion checks.

`QtoCalculationService.check` also supports `ELEMENT_COUNT`,
`NET_SOLID_VOLUME` and `ROOM_FACING_FINISH_AREA`. Counting does not require a
material. A direct material assignment and whole-wall net volume still leave
`MATERIAL_VOLUME` unready: the wall volume is not a measured constituent volume.
A [conflicting wall volumes query](../examples/quantity-takeoff/conflicting-wall-volumes.rq)
lists both candidates, values and units when the readiness finding graph and
quantity sidecar are queried together.
A missing room boundary blocks room finish area. A reported boundary
still needs patch clipping and deductions; the service reports that validation
as unavailable rather than accepting an area. Each finding has a stable IRI,
severity, affected subject, evidence IRIs, effect on totals and a suggested
correction. `readiness.toModel()` writes those findings to a separate RDF model.
The [readiness findings query](../examples/quantity-takeoff/readiness-findings.rq)
lists their codes and source evidence.

When two net-volume observations exist, pass an explicit
`QtoReconciler.Tolerance` to `qto.check(...)`. For example, an absolute
tolerance of zero and relative tolerance of `0.01` flags 5.88 versus 5.6 m³
for review. `qto.compare(candidateIri, referenceIri, tolerance)` returns the
absolute and relative differences and the threshold. The second observation
is the named reference. Comparison requires matching subject, revision,
quantity kind, definition, scope, opening treatment and unit. Current IFC
declarations lack verified opening metadata, and current backend mesh output
explicitly marks opening treatment unverified. These records therefore do not
automatically reconcile. A conflict stays excluded until reviewed; neither
candidate is overwritten. Agreement does not establish accuracy.
`ready` means the profile's evidence checks passed; it is not an accepted
takeoff total or a claim that the source value is accurate.

## Material layer estimates

The Java service can calculate a labelled estimate for one ordered layer
membership when a caller supplies an area and evidence IRI:

```java
var extent = new QtoLayerVolumeEstimator.AreaEvidence(
    new BigDecimal("25"), "https://example.org/evidence/board-face",
    QtoLayerVolumeEstimator.ExtentKind.LAYER_SPECIFIC);
var estimate = qto.estimateLayerVolume(modelIri, revisionIri,
    wallIri, layerMembershipIri, extent);
System.out.println(estimate.cubicMetres());
Model estimateGraph = estimate.toModel();
try { RDFDataMgr.write(System.out, estimateGraph, RDFFormat.TURTLE_PRETTY); }
finally { estimateGraph.close(); }
```

The area is in square metres. The service reads the layer's normalized
thickness in metres, checks its quantity evidence and records the layer order,
material, parent element, input area, thickness, algorithm version and both
source references in a separate graph. For a 13 mm board covering 25 m²,
the result is 0.325 m³. Supplying the 30 m² host area with `HOST_AREA`
produces 0.390 m³ as a separately identified alternative estimate. Repeated
layers of the same material keep distinct occurrence IRIs. The service does
not verify the supplied area, clip layer extents, deduct openings, or select
either estimate as an accepted material total.

## Supplied room-facing planar patches

`QtoCalculationService.measureRoomFacingSurface(input)` accepts one planar
polygon in local metre coordinates, a mapped room–wall `bot:Interface`, a side
and a stable patch key. It checks that the interface links the chosen room and
wall. Openings and contacts are supplied as polygons with evidence IRIs.
The service clips them to the patch and unions overlaps before subtraction.
Reveal areas are separate supplied inputs. It reports gross area, opening
deduction, contact exclusion, reveal contribution and net area, then writes a
distinct `qto:SurfacePatch` and `qto:Observation` in a detached graph.

The hand-calculated two-room example uses a 10 × 3 m face with one 2 × 1 m
opening: gross area is 30 m² and net area is 28 m² on each side. Repeating the
same opening input still deducts only 2 m². The two patch identities remain
separate, so both room sides total 56 m². The
[provisional room-area query](../examples/quantity-takeoff/provisional-finish-area-by-room.rq)
is executable over the two detached patch graphs under physical-v1 version
1.0.0. The result is provisional:
the service does not derive or verify the polygon from IFC connection geometry,
detect missing boundaries geometrically, infer a finish material, or validate
curved surfaces. JTS overlays use double-precision coordinates; totals are
then summed with decimal arithmetic. `ROOM_FACING_FINISH_AREA` readiness still
blocks accepted finish totals until patch fit and deductions are verified.

## Local measurement profiles

The restricted [profile schema](../IFCtoLBD/src/main/resources/qto/profiles/profile-v1.schema.json)
defines version `1.0`. Two bundled JSON files are
[physical-v1](../IFCtoLBD/src/main/resources/qto/profiles/physical-v1.json)
and [illustrative-finish-v1](../IFCtoLBD/src/main/resources/qto/profiles/illustrative-finish-v1.json).
`QtoMeasurementProfile.load(Path)` reads a local file of at most 64 KiB,
validates required fields and allowed operations, and rejects unknown rules.
It does not execute IFC formulas or expressions from a profile. Use
`QtoMeasurementProfile.builtIn("physical-v1")` for the supplied-patch calculation,
or pass a loaded profile to `qto.measureRoomFacingSurface(input, profile)`.

The physical profile deducts every clipped opening with area greater than
0 m² and includes supplied reveal area. The **illustrative** finish profile
uses `GREATER_OR_EQUAL` at 0.5 m² and excludes reveals. On three openings of
0.25, 0.5 and 0.75 m², it deducts 1.25 m²; the physical profile deducts
1.5 m². These thresholds are examples, not national or contractual rules.
The profile records quantity definition, applicability, unit, source precedence,
allocation, tolerances and display precision. Display precision never rounds
stored or aggregated values. The patch observation records profile ID and
version, opening decisions and reveal treatment. Aggregation rejects mixed
profile versions; a rule change stays distinguishable from a geometry change.
Source precedence and tolerances are recorded for later selection and
reconciliation; the supplied-patch overlay applies opening and reveal rules
only. This profile does not claim compliance with any national standard.

To add a local rule, copy one of the JSON profiles under a new ID and version,
then change only fields allowed by the schema. Load it with
`QtoMeasurementProfile.load(Path.of("my-rule.json"))` and pass the result to the
patch operation. Keep the example's `illustrative` flag true until its source
clauses, edition and reference examples have been independently verified.
Adding a new comparator, reveal treatment or allocation requires Java code,
schema changes and tests for below, at and above each boundary; unknown fields
or operations are rejected at load time.

## Compare two QTO revisions

`QtoCalculationService.compareRevisions(previous, current, modelIri,
previousRevisionIri, currentRevisionIri)` compares detached QTO sidecars
within one model scope. It pairs an observation only when its subject IRI,
method, name and set name match. The result retains links to both source
observations and revisions. It reports additions, removals, changed declared
values, verified geometry changes, material changes and profile changes as
separate codes. A profile change suppresses design attribution. Changed subject
IRIs with the same GlobalId are marked `UNRESOLVED_IDENTITY`, rather than
silently paired. Units, quantity kinds, scopes and opening treatments must be
comparable before a value difference is reported. The report does not yet
compare accepted totals or resolve SPOT identities.

For two previously exported Turtle sidecars, run the standalone command with
a **new** output path:

```sh
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.QtoRevisionComparison_CLI \
  previous.ttl current.ttl \
  https://example.org/model/1 \
  https://example.org/model/1/revisions/1 \
  https://example.org/model/1/revisions/2 changes.ttl
```

The [revision changes query](../examples/quantity-takeoff/revision-changes.rq)
lists exact old and new values, delta, reason and affected subject from the
comparison graph. The command refuses to overwrite an existing output file.

## Query one source record

```sparql
PREFIX qto: <https://w3id.org/ifctolbd/qto/1.0#>
PREFIX qudt: <http://qudt.org/schema/qudt/>
SELECT ?subject ?setName ?name ?raw ?normalized ?unit ?source
WHERE {
  ?observation a qto:Observation ;
      qto:subject ?subject ; qto:sourceQuantity ?source ;
      qto:setName ?setName ; qto:name ?name ; qto:rawValue ?raw .
  OPTIONAL { ?observation qto:normalizedValue ?normalized ; qudt:unit ?unit . }
}
ORDER BY ?subject ?setName ?name ?source
```

Do not sum this query directly: the records can include gross and net measures,
type or occurrence alternatives, overlapping assemblies, and repeated spatial
paths. The [versioned vocabulary](../IFCtoLBD/src/main/resources/ontology/qto-v1.0.ttl)
defines the sidecar fields. The same query is available as an
[executable `.rq` file](../examples/quantity-takeoff/declared-quantities.rq).

## Current workflow limits

| Question | Current result |
|---|---|
| Concrete quantity by storey | Declared-only Java subtotal for exact directly assigned material and exclusive assembly selection is available; accepted physical total and constituent material allocation remain unsupported. |
| Material layers | Ordered layers and normalized thickness can produce labelled area × thickness estimates when area evidence is supplied; actual layer coverage remains unverified. |
| Wall finish area facing a room | Supplied planar patch overlay and provisional area are available in Java; IFC patch detection, fit verification and accepted totals remain unsupported. |
| IFC2X3 and IFC4 declared quantities | IFC4 fixture tested; IFC2X3 QTO extraction unverified. |
| Geometry and openings | Optional closed-mesh volume candidates for walls and slabs; opening treatment remains unverified. |
| Missing or filtered sets | Missing net volumes are reported; intentional filtering is not yet distinguished from absence. |
| Revision differences | Exact subject and definition comparisons are available over two QTO sidecars; unresolved identities and incomparable evidence remain explicit, and accepted-total comparison is unavailable. |

The extractor reads source ifcOWL quantities after normal conversion but before
the staged model is released. It does not mutate the source or the legacy RDF
graphs. Its output is a detached Jena model owned by the caller.
