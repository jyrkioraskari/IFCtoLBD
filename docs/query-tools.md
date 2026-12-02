# Ask loaded IFC models about doors, properties, and room routes

Source-build feature for IFCtoLBD 2.56.0. Build the converter and start the MCP
server as described in [the MCP guide](mcp.md). Load the complete IFC model once;
the returned `modelId` is required by every question tool. The Java
`ModelQuestionService` also exposes the count, property filter, and quantity
operations to callers that do not use MCP. These operations only read the live
conversion model; callers retain ownership of that model.

No AI client is needed. After packaging the converter, run the same questions
directly from a shell. The local CLI writes one JSON result to stdout and
conversion progress to stderr:

```sh
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.ModelQuestions_CLI \
  IFCtoLBD/src/test/resources/Duplex_A.ifc \
  property 1xS3BCk291UvhgP2dvNMKI Door Pset_DoorCommon FireRating 0 2
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.ModelQuestions_CLI \
  IFCtoLBD/src/test/resources/Duplex_A.ifc \
  route 0BTBFw6f90Nfh9rP1dlXrr 0BTBFw6f90Nfh9rP1dlXru
```

Use `count STOREY [TYPE]`, `quantities ELEMENT [SET] [NAME]`, or
`connectivity turtle` in place of `property` or `route` for the other local
operations. The ordinary IFCtoLBD converter, desktop query view, Java API, and
SPARQL remain available without MCP or an assistant.
For a local native solid check of unresolved door endpoints, use
`route-geometry FROM_ROOM TO_ROOM` or `connectivity-geometry turtle`; these
require Python IfcOpenShell 0.8.5 and can take longer than declaration-only
routing.

## Two working questions

Use `IFCtoLBD/src/test/resources/Duplex_A.ifc` with `profile: "evidence"` and
`assessRoomConnectivity: true` in `load_ifc`. For the first question, call:

```json
{"name":"filter_elements_by_property","arguments":{"modelId":"MODEL_ID","storey":"1xS3BCk291UvhgP2dvNMKI","elementType":"Door","propertySet":"Pset_DoorCommon","propertyName":"FireRating","limit":2}}
```

This returns two of six matching doors, each with a stable LBD IRI, IFC GUID,
the recorded `Fire Rating` string, RDF datatype, property-set and property
names, source property IRI, and a `page.nextCursor` for the other doors. The
source value is a placeholder string in this IFC file; it is **not** a verified
fire-resistance class. Neither the tool nor the route graph infers a fire rating
from an element label. Use `count_elements_by_storey` with the same storey and
`elementType: "Door"` to count six distinct doors.

For the second question, use IFC GUIDs to distinguish the rooms:

```json
{"name":"route_rooms","arguments":{"modelId":"MODEL_ID","from":"0BTBFw6f90Nfh9rP1dlXrr","to":"0BTBFw6f90Nfh9rP1dlXru"}}
```

The route contains one transition, door
`1hOSvn6df7F8_7GcBWlS8Z`, between Foyer A101 and Bathroom 1 A104.
`evidence` lists the supporting IFC space-boundary relationships. The route
uses the fewest accepted transitions; equal-length paths are considered in
connector IRI order, then destination space IRI order. Parallel doors are kept
as separate transitions. This is modeled topology, not a claim that the door
opens, grants access, or satisfies an evacuation code.

## Tool contracts and assessment status

`count_elements_by_storey` takes `modelId`, a storey IRI or IFC GUID, and an
optional exact RDF type IRI or local type name. It returns `status`, `storey`
(`iri`, `ifcGuid`), `elementType`, and a distinct `count`.

`filter_elements_by_property` adds exact `propertySet` and `propertyName` and
returns `elements`, `total`, `offset`, `limit`, `truncated`, and `page.nextCursor`.
Each element has `identity` and all matching `claims`. Claims contain the
original lexical value and datatype, unit when resolved, source kind and path,
source set, source property IRI, and an `untrusted_model_content` marker.
Conflicting claims remain separate.
`assignmentOrigin` is `occurrence` or `type` only when the mapped evidence
states that origin; otherwise it is `unresolved`.
`get_quantities` takes one element IRI or IFC GUID and optional exact
`quantitySet` and `quantityName`; its page counts claims. The default page size
is 100, the maximum is 1000, and offsets stop at 100,000. Cursors are tied to
the model, tool, and arguments. Typed reads and route traversal use a 10-second
execution budget. These operations use the existing loaded-model
cache and release their data when `close_model` runs.

Use an IRI or IFC GUID as a room or storey identifier. Room names are not
accepted as selectors because names can repeat. `ambiguous` means a GUID maps
to multiple matching resources; use an IRI to disambiguate. `empty` means the
requested property or quantity was not recorded in the loaded data.
`omitted_by_profile` means the chosen conversion profile did not export those
values. For attributable properties and quantities, choose `evidence`.

Room assessment is an explicit load option and runs on the full IFC relationship
graph during conversion. It accepts a door transition only when two distinct
rooms have boundaries to the same door or to the same opening filled by that
door. It accepts a stair transition only when two distinct declared landing
slabs aggregated under the stair touch rooms on different storeys. A shared
wall or one contact is insufficient. Optionally set
`roomConnectivityGeometry: true` along with `assessRoomConnectivity: true` in
`load_ifc`. The native [spatial solid analysis](spatial-export.md) then checks
candidate rooms for a door with one declared endpoint. Only a solid `CROSSING`
or actual `TOUCHING` result can confirm a missing endpoint; proximity-only
contacts and overlapping bounding boxes cannot. A hybrid transition includes
`contactToleranceMetres` (1 mm by default), a `SolidContact` evidence node, and
the derivation method `declared_boundary_and_solid_contact`. Geometry analysis
time is reported separately as `roomGeometryAnalysisMilliseconds`.
The result is `route`, `no_route`,
`incomplete_assessment`, `not_found`, `ambiguous`, or `not_assessed`. A route may
also carry `incompleteEvidence` elsewhere in the model. If room boundaries or
landing declarations are absent, the assessment stays incomplete; it does not
invent a connection from proximity or overlapping boxes. If native analysis
fails or is interrupted, the declaration graph stays available with an
incomplete assessment marker. The [spatial export workflow](spatial-export.md)
can provide additional geometric evidence for separate inspection.
`assessedScope: "full_model_ifc_declarations"` states what a `no_route` result
covers; it does not mean all geometric paths were assessed.

The derived RDF graph is available while loaded at
`ifctolbd://models/MODEL_ID/connectivity?format=TURTLE`. Its
`connectivity:Transition` nodes have `from`, `to`, `connector`, `kind`,
`derivationMethod`, `fromStorey`, `toStorey`, and
`supportingIfcRelationship`; hybrid edges also have
`supportingGeometryAssessment` and `contactToleranceMetres`.
`SolidContact` evidence keeps the room and door GUIDs, solid classification,
and available distance or overlap fraction.
`connectivity:Assessment` records `status` and
`incompleteEvidence`. For example:

```sparql
PREFIX connectivity: <https://w3id.org/ifctolbd/connectivity#>
SELECT ?from ?to ?connector ?source WHERE {
  ?transition a connectivity:Transition ;
    connectivity:from ?from ; connectivity:to ?to ;
    connectivity:connector ?connector ;
    connectivity:supportingIfcRelationship ?source .
}
```

## Reproduce the question set and timings

The saved [question set](../IFCtoLBD_MCP/test/questions.json) pins the IFC
checksum and lists expected facts checked against the IFC STEP entities.
From the repository root, run:

```sh
JAVA_HOME="$PWD/.tools/jdk" PATH="$PWD/.tools/jdk/bin:$PATH" \
  ./mvnw -Dmaven.repo.local="$PWD/.m2/repository" -pl IFCtoLBD -am package -DskipTests
python3 IFCtoLBD_MCP/test/check-ifc-answers.py
npm --prefix IFCtoLBD_MCP run test:questions
```

The Python check reads the fixture's IFC STEP entities directly to verify the
six Level 1 doors, their recorded property assignments, and the two boundary
references to the example connector. The deterministic MCP mode uses saved
calls and checks count, claim evidence, paging, and a door route without an LLM
service. The `load_ifc` response reports
`roomConnectivityDerivationMilliseconds`; typed question responses report
`queryMilliseconds`, measured around the Java bridge operation. Run multiple
times and record the distribution before making a performance claim. The sample
does not establish a need for a relational projection; compare end-to-end
conversion, topology derivation, query latency, and peak memory on larger models
first.

On 2026-12-02, three fresh MCP runs of the pinned Duplex_A fixture with Node
24.16.0 and Zulu JDK 21.0.13.1 produced the expected answers. Topology
derivation took 150–165 ms; loaded-model count took 46–57 ms, property filtering
28–32 ms, and the one-hop route 9–14 ms. Two hand-written saved SPARQL queries
on the same RDF model returned the same count and six door/value rows: their
timings were 151–176 ms for count and 31–32 ms for filtering. The first SPARQL
query includes parser and engine warm-up, so these numbers do not establish a
speed ranking. They are bridge-inclusive timings from one machine, excluding
conversion startup and peak memory. No LLM baseline was run, so no LLM
correctness, failure-rate, or token comparison is claimed.
One separate native check on the small `spatial-export.ifc` fixture took
2,271 ms for IfcOpenShell solid analysis and 51 ms for topology derivation;
its route status was `incomplete_assessment` because the fixture has no
declared door endpoint pair. This validates the optional execution path, not
the accuracy of a geometry-recovered route on a real model.

The paper's [revised IfcLLM scenario list](https://arxiv.org/html/2605.13236v3)
motivates the saved property and direct-connection questions. Its controlled
SQLite/Cypher comparison did not benchmark this RDF implementation. No LLM
model, retry budget, token usage, or LLM-generated SPARQL baseline is bundled or
run by the deterministic check. To compare one, pin the model name/version and
retry budget, save its generated SPARQL and responses, run them with
`query_model` on the same loaded model, and report correctness, query failures,
plausible wrong answers, latency, and token counts. `query_model` cannot query
the separate connectivity resource as a graph, so record route comparisons as
unsupported for that baseline unless the caller loads that RDF graph into its
own SPARQL engine.
