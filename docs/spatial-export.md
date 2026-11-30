# Export by space or zone

Windows PowerShell commands: [run the examples on Windows](windows-powershell.md).

Export one RDF graph for each selected IFC space, spatial zone, or grouped zone.
You need a source build of IFCtoLBD, Java 21, and Python with IfcOpenShell 0.8.5
available to the converter. Scoped export uses the native IfcOpenShell BRep
backend. The ordinary conversion options and output are unchanged.

On Windows, the converter runs `python` by default; on other systems it runs
`python3`. Check that the same Python environment has IfcOpenShell before
exporting:

```powershell
python -m pip install ifcopenshell==0.8.5
python -c "import ifcopenshell; print(ifcopenshell.version)"
```

If you use a different Python environment, select its executable with
`-Difctolbd.ifcopenshell.python=C:\path\to\python.exe` before `-cp`.

## Preview and export in the desktop

Read an IFC model, then choose **Export by space or zone** in the advanced
workflow. The window analyzes the model in the background. Search for an area
by name or IFC GlobalId, select one or more areas, and review the matching
elements and diagnostics. The preview shows the 1 mm default contact tolerance.
Change it and choose **Analyze model** to run the analysis again. Within one
analysis, changing the selected areas, format, or match categories reuses its
results. Choose which of Inside, Touching boundary, and Crossing boundary to include. All three
are selected initially. Choose Turtle or TriG, then **Export selected areas**.
The dialog shows the intended filename and, for a ZIP, the graph count before
you choose the destination.

## CLI example

From the repository root, package the converter and list areas in the included
test model:

```sh
./mvnw -pl IFCtoLBD -am package -DskipTests
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI \
  --list-spatial-areas IFCtoLBD/src/test/resources/spatial-export.ifc
```

**PowerShell:**

```powershell
.\mvnw.cmd -pl IFCtoLBD -am package -DskipTests
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  --list-spatial-areas IFCtoLBD/src/test/resources/spatial-export.ifc
```

The first column is the IFC GlobalId; the fourth is the LBD IRI. Either can be
passed to `--spatial-area`. This command exports the first room to one `.ttl`:

```sh
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI \
  --spatial-area '0a_eccWETBGuaG6k73bRTn' --target_file room.ttl \
  IFCtoLBD/src/test/resources/spatial-export.ifc
```

**PowerShell:**

```powershell
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  --spatial-area '0a_eccWETBGuaG6k73bRTn' --target_file room.ttl `
  IFCtoLBD/src/test/resources/spatial-export.ifc
```

For two areas, the default Turtle format delivers one ZIP with two uniquely
named `.ttl` entries. The same selections can be written as one TriG dataset:

```sh
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI \
  --spatial-area '0a_eccWETBGuaG6k73bRTn' \
  --spatial-area '05lSSY7kbDBPXHS0APVQBl' \
  --target_file rooms.zip IFCtoLBD/src/test/resources/spatial-export.ifc

java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI \
  --spatial-area '0a_eccWETBGuaG6k73bRTn' \
  --spatial-area '05lSSY7kbDBPXHS0APVQBl' \
  --spatial-format TRIG --target_file rooms.trig \
  IFCtoLBD/src/test/resources/spatial-export.ifc
```

**PowerShell:**

```powershell
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  --spatial-area '0a_eccWETBGuaG6k73bRTn' `
  --spatial-area '05lSSY7kbDBPXHS0APVQBl' `
  --target_file rooms.zip IFCtoLBD/src/test/resources/spatial-export.ifc

java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  --spatial-area '0a_eccWETBGuaG6k73bRTn' `
  --spatial-area '05lSSY7kbDBPXHS0APVQBl' `
  --spatial-format TRIG --target_file rooms.trig `
  IFCtoLBD/src/test/resources/spatial-export.ifc
```

`--spatial-match INSIDE`,
`--spatial-match TOUCHING`, and `--spatial-match CROSSING` are repeatable; if
omitted, all three are included. Use `--spatial-contact-tolerance-mm 1` to set
the contact tolerance. The exported path, graph count, and incomplete area IDs
are printed after a successful write. An unknown or ambiguous ID is rejected
before writing a destination file.

The spatial CLI export (`--spatial-area`) enables `--hasGeometry` and
`--hasWKT` by default, so
the selected area and every included element with available geometry have an
`omg:hasGeometry` description and bounding box WKT in the scoped graph. These
descriptions are bounding boxes, not the native solids used to classify the
matches. Explicit `--hasGeometry=false` or `--hasWKT=false` keeps the corresponding
output disabled. Ordinary conversion retains its existing defaults.

## Java API

`SpatialAreaAnalysis.analyze(Path, double)` returns typed areas, matches, and
diagnostics; its tolerance argument is in millimetres. After conversion, obtain
the converter's GlobalId-to-resource map with
`IFCtoLBDConverter.mappedSpatialResourcesByGlobalId()`, then call
`SpatialAreaAnalysis.withMappedElements(...)` to apply the mapped element type
selection. `SpatialGraphExporter.export(...)` accepts the conversion result,
that map, the analysis, selected GlobalIds or LBD IRIs, match categories, a
`TURTLE` or `TRIG` format, and the output path. It returns the delivered path,
graph count, and incomplete area IDs. Keep the `ConversionResult`, converter,
and session open through export, then close them using their existing ownership
pattern. These operations do not depend on JavaFX.

## Read the geometric evidence

For a Turtle export, this query finds the inferred area membership and the
decision that produced it:

```sparql
PREFIX evidence: <https://w3id.org/ifctolbd/evidence#>
SELECT ?area ?element ?class ?method ?tolerance WHERE {
  ?area evidence:hasGeometricMembership ?result .
  ?result evidence:element ?element ;
          evidence:classification ?class ;
          evidence:derivationMethod ?method ;
          evidence:contactToleranceMetres ?tolerance .
}
```

The qualified `evidence:GeometricMembership` has `evidence:area`,
`evidence:element`, `evidence:classification`, `evidence:derivationMethod`, and
`evidence:contactToleranceMetres`. A reliable crossing may have a dimensionless
`evidence:overlapFraction`. A contact may have `evidence:distanceMetres` and
`evidence:distanceUnit` (`http://qudt.org/vocab/unit/M`).
`evidence:proximityOnly true` means the gap is positive and within the contact
tolerance; it does not create `bot:adjacentElement`. Inside emits
`bot:containsElement`; crossing emits `bot:intersectingElement`.

**Unassessed** means that geometry is missing, invalid, or the numerical test
cannot establish a reliable category. It is shown in the preview and has no
inferred membership statement in the export. An incomplete grouped zone has no
geometric matches; its valid member rooms can still be exported separately.
The contact length tolerance is independent of the solid-volume uncertainty:
the native predicate uses a bound of `max(1e-9 m³, 1e-8 × element volume)` and
reports unresolved slivers as Unassessed.

## Current limits and recovery

Scoped analysis requires Python IfcOpenShell 0.8.5 with native BRep support. It
does not use the legacy IfcGeomServer fallback selected by
`-Difctolbd.ifcopenshell.iterator=false`. If the native backend is missing or
fails, scoped analysis reports an error; install or select a compatible Python
environment with `-Difctolbd.ifcopenshell.python=/absolute/path/to/python`, or
use ordinary conversion for IFC-declared topology without geometric selection.

The scoped workflow currently parses the IFC once for native solid analysis and
again for RDF conversion. It caches solids and zone unions during one analysis,
but changing the tolerance starts a new analysis. Native solid Booleans use the
iterator's world-coordinate geometry. Surface-distance calculations subtract a
common local origin; the solid Booleans do not yet rebase very large engineering
coordinates. Check classifications against source geometry before relying on
them for models with large coordinate magnitudes.
