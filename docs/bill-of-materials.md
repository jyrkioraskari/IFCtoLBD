# Export a bill of materials

The optional E-BOM export uses IFC occurrences and a project-owned mapping profile.
It keeps incomplete occurrences in the flat export and lists readiness codes for
missing evidence. A local catalogue can add a **draft** M-BOM; no article is
approved unless an approval decision is imported. Both formats use schema
version `1.0`. The Finnish HVAC example is illustrative and must be adapted to
the design-code property paths and quantity conventions of the source project.

## Run the offline ventilation example

Build the converter with JDK 21, then run:

```sh
./mvnw -pl IFCtoLBD -am package -DskipTests
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar \
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI \
  --ebom-profile IFCtoLBD/src/test/resources/bom/finnish-hvac.json \
  --ebom-output ventilation-bom.zip \
  --mbom-catalogue IFCtoLBD/src/test/resources/bom/catalogue.json \
  --mbom-rules IFCtoLBD/src/test/resources/bom/rules.json \
  IFCtoLBD/src/test/resources/bom/ventilation.ifc
```

The example has three engineering occurrences: two duct segments totaling
`3.6 m` and one bend counted as `1 piece`. The catalogue proposes the compatible
160 mm articles. It rejects the 200 mm bend. The installation rule proposes
one support for each named side of the bend. The ZIP contains `ebom.json`,
`ebom.csv`, `ebom.nt`, `mbom.json`, `mbom.csv`, `mbom.nt`, and `manifest.json`.
The manifest records the SHA-256 source revision, profile and catalogue
versions, readiness counts, and archive members. An E-BOM-only run omits the
M-BOM members and the catalogue option.

The desktop **Export bill of materials** action opens a preview after an IFC
file is selected. Choose a versioned profile, grouping, and optional catalogue,
approvals, or project rules. Review unresolved lines before exporting the ZIP.

## Configure the take-off

The mapping profile is JSON with `schemaVersion`, `id`, `version`,
`occurrencePrecedence`, `countingLevel`, `groupingDimensions`, `allocations`, and
`items`. Each item identifies an exact IFC class, ordered `designCodePaths`,
`technicalPaths`, `requiredTechnicalFields`, `quantityPath`, and `quantityUnit`.
Paths have the form `PropertySet.Property` or `QuantitySet.Quantity`; use
`"count"` for identifiable pieces. The special technical path
`"@mappedMaterial"` reads a material definition already mapped by the
`materials-bmo` conversion profile. An explicit `IfcClassificationReference`
is used when the configured design-code paths are absent. An occurrence value
wins over a conflicting type value by default; `occurrencePrecedence: "type"`
reverses this and the line receives `CONFLICTING_INPUT`.

`countingLevel` is `parts` by default, or `assembly` when an in-scope
`IfcElementAssembly` should replace its included parts in totals. Excluded
occurrences remain in the flat view. Grouping supports `system`, `storey`,
`apartment`, `location`, and `work-package`. Storey comes from explicit IFC
containment; `apartments` and `workPackages` map IFC GlobalIds to project IDs.
The example uses `Apartment-A` and `Apartment-A-ventilation`.
`allocations` maps an IFC GlobalId to one of its reported location identifiers.
`allocationSplits` may map a GlobalId to positive quantities by reported
location; the quantities must sum exactly to the normalized occurrence
quantity, and piece splits must be whole numbers. When multiple memberships
have neither a chosen allocation nor a reconciled split, the line receives
`AMBIGUOUS_ALLOCATION` and contributes only to the `unallocated` subtotal.
The flat JSON preserves the memberships. An unresolved quantity or unit remains
visible and is not included in roll-ups.

The catalogue JSON has `schemaVersion`, `version`, and `articles`. Each article
has `supplier`, `articleId`, optional `gtin`, `designCode`, `technical` values,
`technicalUnits`, `unit`, and optional positive `packSize`. The matcher converts
`mm` and `cm` technical values to metres when the E-BOM field is measured in
metres. A profile may declare nonnegative `technicalTolerances` by field in
the normalized unit; the default is exact numeric equality.
The E-BOM profile may list `allowedSuppliers`; an empty or omitted list leaves
supplier choice open. The catalogue is read from the local snapshot only.
`packRoundingScope` is either `requirement` or `work-package`. The latter
combines compatible article quantities within one allocated package and rounds
the sum once. Unallocated lines have no order quantity at that scope.
A unique compatible article is `proposed`; multiple compatible articles are
`ambiguous`; none is `unresolved`. A selection becomes `approved` only through
an approvals JSON file with `schemaVersion: "1.0"` and `decisions`, each
containing `sourceRevision`, `requirementId`, `supplier`, `articleId`,
`decisionId`, and `reviewer`. Duplicate identical decisions have no added
effect. Stale or unknown requirement references appear in M-BOM diagnostics.
Use `--mbom-approvals path.json` to import the file.
The example [approval file](../IFCtoLBD/src/test/resources/bom/approvals.json)
records one reviewed bend selection for this exact fixture revision.
The same file may include `fabricationLines`. A reviewed fabrication line has
`sourceRevision`, `decisionId`, `reviewer`, `requirementIds`, `workPackage`,
`supplier`, `articleId`, `requiredQuantity`, and `unit`. It replaces catalogue
proposals for its referenced requirements. Re-importing an identical decision
is idempotent. Stale revisions, unknown requirements, incompatible units, and
multiple fabrication decisions claiming the same requirement are reported and
excluded.

The fixture-specific support rules file has `schemaVersion: "1.0"` and a
`supports` array. Each rule supplies `id`, `version`, `bendGlobalId`,
`leftHostGlobalId`, `rightHostGlobalId`, and `designCode`. These side identifiers
are reviewed project input, not a geometric inference. Use `--mbom-rules` to
load them. Missing host context produces `MISSING_SUPPORT_CONTEXT`.

## Trace an article to IFC

Load `ebom.nt` and `mbom.nt` together, then query:

```sparql
PREFIX bom: <https://w3id.org/ifctolbd/bom#>
SELECT ?manufacturingLine ?article ?engineeringLine ?globalId ?element
WHERE {
  ?manufacturingLine bom:articleId ?article ;
                     bom:fulfilsRequirement ?engineeringLine .
  ?engineeringLine bom:globalId ?globalId ;
                   bom:sourceOccurrence ?element .
}
```

The JSON is the full integration representation. CSV is a flat review view and
retains occurrence and requirement IDs. RDF carries links to source LBD
occurrences plus quantity, design-code, technical, and roll-up evidence nodes.

## Current boundaries

The pilot supports explicit splits by reported location. Splits across work
packages need a later schema extension. The
example support rule uses supplied side identifiers and does not infer duct
connectivity. Procurement orders, scheduling, and delivery remain external.
