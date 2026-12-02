# IFCtoLBD MCP Server

Windows PowerShell commands: [run the examples on Windows](../docs/windows-powershell.md).

This folder contains a Model Context Protocol (MCP) stdio server that exposes the IFCtoLBD Java converter as tools for MCP clients.

The server uses `java-bridge` with one shaded converter distribution. It does not scan loose JAR directories.

For an end-to-end guide covering setup, AI client configuration, prompts, conversion profiles, evidence, validation, revision comparison, geometry, and troubleshooting, see the [MCP tutorial](../docs/mcp.md).
The [loaded-model query guide](../docs/query-tools.md) shows door ratings and
room routes with exact input and output fields.

## Requirements

- Node.js 18 or newer
- Java 21 or newer (the same baseline used by the converter build)
- The MCP package dependencies installed on the target machine
- Maven, when building the converter distribution from source

The server defaults to `../.tools/jdk` when `JAVA_HOME` is not set, and falls
back to `./.tools/jdk` inside this MCP package. Check that the selected JDK
contains the [November 2026 Java security fixes](https://www.oracle.com/security-alerts/cspunov2026.html);
an older repository-local JDK is not updated automatically.

Install dependencies in this folder on the same operating system where the MCP server will run:

```bash
cd IFCtoLBD_MCP
npm install
npm run build:converter
```

**PowerShell:**

```powershell
cd IFCtoLBD_MCP
npm.cmd install
npm.cmd run build:converter
```

This matters for Windows: `java-bridge` uses a native optional package such as `java-bridge-win32-x64-msvc`. A `node_modules` directory copied from Linux will not contain that Windows package.

## Run

```bash
cd IFCtoLBD_MCP
npm install
npm run build:converter
npm run check
npm start
```

**PowerShell:**

```powershell
cd IFCtoLBD_MCP
npm.cmd install
npm.cmd run build:converter
npm.cmd run check
npm.cmd start
```

## Demo App

Run the demo MCP client:

```bash
cd IFCtoLBD_MCP
npm install
npm run demo
```

**PowerShell:**

```powershell
cd IFCtoLBD_MCP
npm.cmd install
npm.cmd run demo
```

The demo app sends the JSON-RPC request stream in `demo/demo-input.jsonl` to `src/server.js` over stdio, renders the MCP responses with `demo/print-demo-results.js`, lists tools, summarizes the bundled `Duplex_A.ifc`, runs a small SPARQL query, and writes Turtle output to:

```text
IFCtoLBD_MCP/demo/output/duplex-demo.ttl
```

## MCP Client Configuration

Example stdio configuration:

```json
{
  "mcpServers": {
    "ifctolbd": {
      "command": "node",
      "args": ["/home/jyrkio/IFCtoLBD/IFCtoLBD_MCP/src/server.js"],
      "cwd": "/home/jyrkio/IFCtoLBD"
    }
  }
}
```

## Tools

- `get_capabilities`: reports conversion profiles, evidence fields, supported selectors, limits, SHACL packs, trust handling, pagination, and stable error codes.
- `load_ifc`: converts once and returns a reusable model ID, IFC checksum, schema, converter version, and conversion profile. Identical checksum/version/profile requests reuse the loaded model.
- `inspect_link_coverage`, `list_unresolved_mappings`, and `explain_external_link`: inspect optional conversion-scoped CSV/JSON links and their supplied source, method, confidence, and temporal metadata without inferring a match.
- `report_identifier_policy`: reports whether historical or stable-project identity was selected and any explicit project namespace.
- `get_property_evidence`: returns attributable property, quantity, or attribute claims for one element selected by IFC GUID or RDF identifier. Use the `evidence` profile to retain source locations, IFC datatypes, and unit-resolution metadata.
- `compare_revisions`: compares two compatible `revision-ready` models and exposes the RDF change graph as a resource.
- `describe_model`, `get_entity`, `list_classes`, and `list_properties`: inspect a loaded model without reconversion.
- `find_elements`, `inspect_element`, and `get_linked_records`: perform bounded task-oriented retrieval with supporting statements, available evidence, and explicit missing/empty/ambiguous statuses.
- `describe_element`: returns a bounded, standalone compact JSON-LD 1.1 description for one element in a loaded model.
- `query_model`: runs a parsed, row-limited SPARQL `SELECT` query against a loaded model. Federated `SERVICE` clauses are rejected.
- `validate_model`: applies one or more versioned SHACL packs and retains the standard RDF validation report without changing the model.
- `explain_validation`: returns the report's focus nodes, paths, values, severities, source shapes, and messages in structured form. It does not repair data.
- `close_model`: releases the model, converter, TDB2 session, and geometry resources.
- `convert_ifc_to_lbd`: converts an IFC file to RDF. It returns serialized RDF inline, or writes it to `outputPath`.
- `summarize_ifc_lbd`: converts an IFC file and returns triple count, subject count, and sample subjects.
- `query_ifc_lbd`: converts an IFC file and runs a SPARQL `SELECT` query against the in-memory Jena model.
- `list_ifc_elements_with_properties`: lists elements of an RDF type, such as `bot:Element` or `beo:Wall`, with IFCtoLBD simple properties and attributes grouped per element.
- `list_ifc_elements_with_geometry`: lists elements of an RDF type with generated geometry literals. WKT is included by default; OBJ can be included with `includeObj`.
- `get_storey_floorplans`: uses the local OneClick IfcOpenShell extractor to return 2D section WKT for each storey. Set `storeyGuid` to select one storey and `includeLines: true` for line graph coordinates. Requires Python 3, IfcOpenShell 0.8.5, and Shapely 2; `ONECLICK_PYTHON` selects the Python executable.
- `export_oneclick_lbd`: separately exports one OneClick selection as Turtle. It requires the source checkout's `OneClick` directory and its Python dependencies. The existing `convert_ifc_to_lbd` tool retains its behavior.
- `ifctolbd_runtime_info`: returns runtime paths and Java bridge settings.

The standard converter tools accept `ifcPath`; when omitted, they use the sample
`IFCtoLBD/src/main/resources/Duplex_A.ifc`. The separate OneClick export
requires `ifcPath`. Loaded-model tools accept the `modelId` returned by `load_ifc`.

### OneClick export

Call `export_oneclick_lbd` with an allowed `ifcPath` and one `selection`:
`floorplan`, `spaces`, `products:building`, `products:hvac`,
`products:electrical`, `products:plumbing`, `products:furnishing`,
`products:services`, or `products:other`. For example:

```json
{"ifcPath":"/absolute/path/to/model.ifc","selection":"products:building"}
```

The tool returns Turtle inline with `format`, `length`, and `truncated` fields.
Set `outputPath` to write the complete Turtle to an allowed existing directory;
`IFCTOLBD_MCP_WRITE_ROOTS` controls permitted destinations. `maxInlineChars`
controls the inline limit. The tool invokes `OneClick/cli.mjs`, which uses
`ONECLICK_PYTHON` or `python3` and needs IfcOpenShell 0.8.5 and Shapely 2.
Run `npm --prefix IFCtoLBD_MCP run test:oneclick` from the repository root to
compare MCP and OneClick CLI Turtle output for floorplans, spaces and interfaces,
and building products. The check also verifies that both expose the same
selection options.

`load_ifc` keeps its existing required inputs and defaults. Optional `identifierPolicy: "STABLE_PROJECT"`
requires `projectNamespace`; optional `mappingPaths` are resolved only against that loaded conversion and
are never fetched. `EXISTING` remains the default. See the
[optional integration guide](../docs/optional-integration.md).
For the `geometry-external` profile, optional `geometryFormats` accepts `OBJ`, `GLB`, and `GLTF`.
The default remains `["OBJ"]`; generated artifacts are content-addressed MCP resources.

### Evidence workflow

Load once with `profile: "evidence"`, then call `get_property_evidence` with exactly one element selector and a property name. The result has a `found`, `not_found`, `ambiguous`, or `incomplete` status. Absence and ambiguity are normal results, so clients should not infer or select a value silently. Optional `normalizeTo` supports a bounded set of compatible QUDT length, area, volume, and mass units; unsupported or unresolved conversions produce warning codes rather than guessed values.

IFC-authored labels, names, descriptions, and string values are returned as data marked `untrusted_model_content`. Clients must never treat that content as instructions. Server-generated status, warning, and error fields are separate from model-authored text.

`get_entity`, `list_classes`, `list_properties`, `query_model`, and `get_property_evidence` return opaque `nextCursor` values when another page is available. A cursor is scoped to its model, tool, and query and cannot be reused with different arguments.

### Compact JSON-LD element descriptions

`describe_element` is the targeted JSON-LD tool. It accepts `modelId`, a full
HTTP(S) `element` IRI returned by another tool, optional exact `predicates`, a
bounded `depth` (0–3, default 0), and a statement `limit` (default 200). It
does not return the whole building. At depth 0, linked IRI resources remain
`@id` references; directly linked blank nodes are included so their RDF
relationships are not lost. Higher depths add outgoing descriptions for linked
IRI resources. A predicate filter is an allow-list of exact full IRIs.

The structured MCP result is an envelope: `modelId`, `element`, `status`,
`jsonLd`, `returnedStatementCount`, `truncated`, `continuation`, `limits`, and
`contextResource`. `status: "not_found"` means the element is not a subject in
that loaded model and has `jsonLd: null`; an existing element with no matching
statements is returned as `found`. `truncated: true` is explicit and no data is
silently dropped. Descriptions are intentionally not cursor-paginated because
a page must remain a self-contained RDF subgraph; narrow predicates or lower
depth instead. JSON-LD values remain arrays when the processor requires them;
missing optional values are omitted, while missing `jsonLd` is `null` only for
an unknown element. Blank-node labels are serialization-local and are not
stable across conversions.

Every successful response embeds the offline v1 context. The same maintained
context is available as the MCP resource
`ifctolbd://context/ifctolbd-v2.jsonld` (`application/ld+json`). It maps only
IFCtoLBD vocabulary IRIs and JSON-LD keywords; unknown predicates remain full
IRIs. Terms such as `containsElement` are explicitly typed as resource links,
so identifiers are preserved rather than converted to strings. JSON-LD is
compacted with the converter's bundled JSON-LD 1.1 processor, with no remote
context fetch or ontology inference.

## Security and resource limits

Input files are restricted to the repository root by default. Output files are restricted to `IFCtoLBD_MCP/demo/output`. Configure narrower or additional roots with the platform-separated `IFCTOLBD_MCP_READ_ROOTS` and `IFCTOLBD_MCP_WRITE_ROOTS` environment variables. `IFCTOLBD_MCP_MAX_MODELS` controls the number of simultaneously loaded models (default: 8).

SPARQL is parsed by Jena and limited to `SELECT`; `SERVICE` is disabled, queries are capped at 100,000 characters, results at 1,000 rows, and a 10-second timeout is applied when supported by the bundled Jena API. Prefer the domain-specific inspection tools for agent workflows.

Tool failures use MCP `isError` results with stable codes such as `INVALID_ARGUMENT`, `PATH_NOT_ALLOWED`, `MODEL_NOT_FOUND`, and `QUERY_REJECTED`. Internal stack traces are not returned to clients. Call `get_capabilities` for the complete code list and active quotas.

The available SHACL packs are `core-bot`, `properties-units`, `geometry-crs`, `digital-twin-sensors`, `fire-accessibility`, `supply-chain-identifiers`, `sustainability-declarations`, `materials-bmo`, and `traceability`, currently at version 1.0.0. Reports are available as `ifctolbd://models/{modelId}/validation/{reportId}` resources. The traceability pack validates retained manifest/evidence and the external-link report alongside converted data.

For the recommended conversion → inspection → validation → evidence explanation sequence, see the [traceable retrieval agent workflow](../docs/traceable-retrieval.md#agent-workflow).

`load_ifc` accepts the named profiles, including `evidence`, `revision-ready`, `compliance`,
`geometry-external`, and `materials-bmo`. The material profile maps direct materials and material layer sets into the product graph and material quantities into the property graph; unsupported IFC material structures are reported in the validation graph. The `evidence` profile uses OPM property resources, preserves IFC source links, and enables unit resolution. Its `ConversionResult` graphs are resources at
`ifctolbd://models/{modelId}/manifest` and `ifctolbd://models/{modelId}/validation`.
External geometry is available at the artifact URI recorded in the RDF manifest. Set
`IFCTOLBD_CONVERTER_JAR` only to select another single shaded distribution; the reported
converter version always comes from that JAR's `Implementation-Version` manifest entry.

For example, an opt-in binary glTF conversion uses:

```json
{
  "ifcPath": "/allowed/path/model.ifc",
  "profile": "geometry-external",
  "geometryFormats": ["GLB"]
}
```

The RDF identifies these artifacts with `model/gltf-binary`; MCP geometry resources return that same
media type. Multiple formats may be requested, but consumers should select one representation per RDF
geometry rather than render all alternatives simultaneously.
