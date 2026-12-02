package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class EngineeringBomTest {
	private static final Path INPUT = Path.of("src/test/resources/bom");

	@Test
	void exportsTraceableOfflineTakeoffAndDraftManufacturingLines() throws Exception {
		ConversionProperties properties = new ConversionProperties();
		properties.setHasBuildingElements(true);
		properties.setHasBuildingProperties(true);
		properties.setHasNonLBDElement(true);
		try (ConversionSession session = new ConversionSession(ConversionSession.Storage.MEMORY);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.test/", false, 1)) {
			EngineeringBom bom = converter.exportBillOfMaterials(new ConversionRequest(
					INPUT.resolve("ventilation.ifc").toString(), properties), BomProfile.read(INPUT.resolve("finnish-hvac.json")));
			assertEquals(3, bom.occurrences().size());
			try (ConversionSession secondSession = new ConversionSession(ConversionSession.Storage.MEMORY);
					IFCtoLBDConverter secondConverter = new IFCtoLBDConverter(secondSession,
							"https://example.test/", false, 1)) {
				EngineeringBom repeated = secondConverter.exportBillOfMaterials(new ConversionRequest(
						INPUT.resolve("ventilation.ifc").toString(), properties),
						BomProfile.read(INPUT.resolve("finnish-hvac.json")));
				assertEquals(bom.occurrences(), repeated.occurrences());
				assertEquals(bom.rollups(), repeated.rollups());
			}
			assertEquals(2, bom.rollups().size());
			assertTrue(bom.rollups().stream().anyMatch(rollup -> "3.6".equals(rollup.quantity())
					&& rollup.contributions().size() == 2));
			assertTrue(bom.occurrences().stream().allMatch(line -> line.lbdIri() != null && line.globalId() != null));
			assertEquals(2, bom.occurrences().stream().filter(line -> "IfcDuctSegment".equals(line.ifcClass())).count());
			assertTrue(bom.occurrences().stream().anyMatch(line -> line.quantity() != null
					&& "1.2".equals(line.quantity().normalizedValue())));
			ManufacturingBom manufacturing = ManufacturingBom.enrich(bom,
					ManufacturingBom.Catalogue.read(INPUT.resolve("catalogue.json")), null,
					ManufacturingBom.Rules.read(INPUT.resolve("rules.json")));
			assertEquals(5, manufacturing.lines().size());
			assertTrue(manufacturing.lines().stream().filter(line -> line.ruleId() != null)
					.allMatch(line -> line.requirementIds().size() == 2));
			assertTrue(manufacturing.lines().stream().anyMatch(line -> "B160".equals(line.articleId())
					&& "proposed".equals(line.state()) && "5".equals(line.orderQuantity())));
			assertFalse(manufacturing.lines().stream().anyMatch(line -> "B200".equals(line.articleId())));
			EngineeringBom.Evidence host = new EngineeringBom.Evidence("10AaAaAaAaAaAaAaAaAaAa",
					"Pset_Support.HostGlobalId", "urn:test:host-property", null, null, null);
			EngineeringBom.Line modelledSupport = new EngineeringBom.Line("urn:test:modelled-support",
					"urn:test:lbd-support", "support-1", "IfcDiscreteAccessory", null,
					"HVAC-SUPPORT", null, java.util.Map.of("hostGlobalId", host),
					new EngineeringBom.Evidence("1", "count", "urn:test:support", "piece", "1", "piece"),
					null, null, null, null, List.of(), null, java.util.Map.of(), null, List.of());
			var withSupport = new java.util.ArrayList<>(bom.occurrences());
			withSupport.add(modelledSupport);
			EngineeringBom revised = new EngineeringBom(bom.schemaVersion(), bom.profileId(), bom.profileVersion(),
					bom.sourceModel(), bom.sourceRevision(), List.copyOf(withSupport), bom.rollups(), bom.readiness());
			ManufacturingBom deduplicated = ManufacturingBom.enrich(revised,
					ManufacturingBom.Catalogue.read(INPUT.resolve("catalogue.json")), null,
					ManufacturingBom.Rules.read(INPUT.resolve("rules.json")));
			assertEquals(1, deduplicated.lines().stream().filter(line -> line.ruleId() != null).count());
			Path zipPath = java.nio.file.Files.createTempFile("ebom", ".zip");
			Path secondZipPath = java.nio.file.Files.createTempFile("ebom-repeat", ".zip");
			try {
				bom.writeZip(zipPath, manufacturing);
				bom.writeZip(secondZipPath, manufacturing);
				assertArrayEquals(java.nio.file.Files.readAllBytes(zipPath), java.nio.file.Files.readAllBytes(secondZipPath));
				try (ZipFile zip = new ZipFile(zipPath.toFile())) {
					for (String name : new String[]{"ebom.json", "ebom.csv", "ebom.nt", "mbom.json",
							"mbom.csv", "mbom.nt", "manifest.json"}) assertNotNull(zip.getEntry(name));
					try (var input = zip.getInputStream(zip.getEntry("manifest.json"))) {
						var manifest = new com.fasterxml.jackson.databind.ObjectMapper().readTree(input);
						assertEquals("conforms", manifest.path("rdfConformance").asText());
						assertTrue(manifest.path("members").toString().contains("manifest.json"));
					}
					org.apache.jena.rdf.model.Model rdf = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
					try (var input = zip.getInputStream(zip.getEntry("ebom.nt"))) {
						org.apache.jena.riot.RDFDataMgr.read(rdf, input, org.apache.jena.riot.Lang.NTRIPLES);
					}
					assertTrue(rdf.size() > 15);
				}
			} finally { java.nio.file.Files.deleteIfExists(zipPath); java.nio.file.Files.deleteIfExists(secondZipPath); }
		}
	}

	@Test
	void cliExportsTheSameRevisionAndFlagsStaleApproval() throws Exception {
		Path zipPath = java.nio.file.Files.createTempFile("ebom-cli", ".zip");
		try {
			int code = new CommandLine(new IFCtoLBDConverter_CLI()).execute(
					"--ebom-profile", INPUT.resolve("finnish-hvac.json").toString(),
					"--ebom-output", zipPath.toString(),
					"--mbom-catalogue", INPUT.resolve("catalogue.json").toString(),
					"--mbom-approvals", INPUT.resolve("approvals.json").toString(),
					INPUT.resolve("ventilation.ifc").toString());
			assertEquals(0, code);
			try (ZipFile zip = new ZipFile(zipPath.toFile())) {
				assertNotNull(zip.getEntry("manifest.json"));
				assertNotNull(zip.getEntry("mbom.json"));
				try (var input = zip.getInputStream(zip.getEntry("mbom.json"))) {
					var draft = new com.fasterxml.jackson.databind.ObjectMapper().readTree(input);
					assertTrue(draft.path("lines").toString().contains("pilot-review-1"));
					assertTrue(draft.path("lines").toString().contains("approved"));
				}
			}
		} finally { java.nio.file.Files.deleteIfExists(zipPath); }
	}

	@Test
	void approvalsAreIdempotentAndRevisionBound() throws Exception {
		EngineeringBom.Evidence count = new EngineeringBom.Evidence("1", "count", "urn:test:source",
				"piece", "1", "piece");
		EngineeringBom.Line requirement = new EngineeringBom.Line("urn:test:req", "urn:test:element", "gid",
				"IfcDuctFitting", null, "BEND", null, java.util.Map.of(), count, null, null,
				null, null, List.of(), null, java.util.Map.of(), null, List.of());
		EngineeringBom engineering = new EngineeringBom("1.0", "test", "1", "fixture.ifc", "rev1",
				List.of(requirement), List.of(), java.util.Map.of());
		ManufacturingBom.Catalogue catalogue = new ManufacturingBom.Catalogue("1.0", "cat1", "requirement",
				List.of(new ManufacturingBom.Article("Example", "A1", null, "BEND", java.util.Map.of(), java.util.Map.of(),
						"piece", new java.math.BigDecimal("5"))));
		ManufacturingBom.Approval approval = new ManufacturingBom.Approval("rev1", "urn:test:req",
				"Example", "A1", "decision-1", "Reviewer");
		ManufacturingBom first = ManufacturingBom.enrich(engineering, catalogue,
				new ManufacturingBom.Approvals("1.0", List.of(approval, approval), List.of()), null);
		assertEquals(1, first.lines().size());
		assertEquals("approved", first.lines().getFirst().state());
		assertEquals("5", first.lines().getFirst().orderQuantity());
		assertEquals("decision-1", first.lines().getFirst().approvalDecisionId());
		ManufacturingBom conflict = ManufacturingBom.enrich(engineering, catalogue,
				new ManufacturingBom.Approvals("1.0", List.of(approval,
						new ManufacturingBom.Approval("rev1", "urn:test:req", "Example", "A2",
								"decision-2", "Reviewer")), List.of()), null);
		assertEquals("ambiguous", conflict.lines().getFirst().state());
		assertNull(conflict.lines().getFirst().articleId());
		ManufacturingBom stale = ManufacturingBom.enrich(engineering, catalogue,
				new ManufacturingBom.Approvals("1.0", List.of(new ManufacturingBom.Approval("old",
						"urn:test:req", "Example", "A1", "decision-1", "Reviewer")), List.of()), null);
		assertEquals("proposed", stale.lines().getFirst().state());
		assertTrue(stale.diagnostics().contains("STALE_APPROVAL:urn:test:req"));
	}

	@Test
	void overlappingZonesRequireAnExplicitAllocation() {
		var ifc = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		var lbd = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		var ontology = new org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL("https://example.test/ifc#");
		var source = ifc.createResource("urn:test:bend");
		source.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcDuctFitting"));
		source.addLiteral(ontology.getProperty("globalId_IfcRoot"), "bend-1");
		var classification = ifc.createResource("urn:test:classification");
		classification.addLiteral(ontology.getProperty("identification_IfcExternalReference"), "BEND");
		var classificationRelation = ifc.createResource();
		classificationRelation.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcRelAssociatesClassification"));
		classificationRelation.addProperty(ontology.getProperty("relatedObjects_IfcRelAssociates"), source);
		classificationRelation.addProperty(ontology.getProperty("relatingClassification_IfcRelAssociatesClassification"),
				classification);
		var zoneA = ifc.createResource("urn:test:zone-a");
		var zoneB = ifc.createResource("urn:test:zone-b");
		for (var zone : List.of(zoneA, zoneB)) {
			zone.addProperty(org.apache.jena.vocabulary.RDF.type,
					ifc.createResource(ontology.getIfcURI() + "IfcZone"));
			var relation = ifc.createResource();
			relation.addProperty(org.apache.jena.vocabulary.RDF.type,
					ifc.createResource(ontology.getIfcURI() + "IfcRelAssignsToGroup"));
			relation.addProperty(ontology.getProperty("relatedObjects_IfcRelAssigns"), source);
			relation.addProperty(ontology.getProperty("relatingGroup_IfcRelAssignsToGroup"), zone);
		}
		var mapped = java.util.Map.of(source, lbd.createResource("urn:test:lbd-bend"),
				zoneA, lbd.createResource("urn:test:lbd-zone-a"),
				zoneB, lbd.createResource("urn:test:lbd-zone-b"));
		var item = new BomProfile.Item("IfcDuctFitting", List.of("Pset_FinnishHVAC.DesignCode"),
				java.util.Map.of(), "count", "piece", List.of());
		var request = new ConversionRequest(INPUT.resolve("ventilation.ifc").toString(), new ConversionProperties());
		EngineeringBom unresolved = EngineeringBom.extract(request, new BomProfile("1.0", "test", "1",
				List.of(item), List.of("location"), "occurrence", "parts", java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()),
				ifc, ontology, mapped, lbd);
		assertEquals(2, unresolved.occurrences().getFirst().locations().size());
		assertTrue(unresolved.occurrences().getFirst().diagnostics().contains("AMBIGUOUS_ALLOCATION"));
		assertEquals("unallocated", unresolved.rollups().getFirst().group());
		EngineeringBom allocated = EngineeringBom.extract(request, new BomProfile("1.0", "test", "1",
				List.of(item), List.of("location"), "occurrence", "parts",
				java.util.Map.of("bend-1", "urn:test:lbd-zone-a"), java.util.Map.of(), java.util.Set.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()),
				ifc, ontology, mapped, lbd);
		assertEquals("urn:test:lbd-zone-a", allocated.occurrences().getFirst().allocation());
		assertFalse(allocated.occurrences().getFirst().diagnostics().contains("AMBIGUOUS_ALLOCATION"));
		var quantitySet = ifc.createResource("urn:test:quantity-set");
		quantitySet.addLiteral(ontology.getProperty("name_IfcRoot"), "Qto_Bom");
		var measured = ifc.createResource("urn:test:count");
		measured.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcQuantityCount"));
		measured.addLiteral(ontology.getProperty("name_IfcPhysicalQuantity"), "Count");
		measured.addLiteral(ontology.getProperty("countValue_IfcQuantityCount"), 2);
		quantitySet.addProperty(ontology.getProperty("quantities_IfcElementQuantity"), measured);
		var quantityRelation = ifc.createResource();
		quantityRelation.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcRelDefinesByProperties"));
		quantityRelation.addProperty(ontology.getProperty("relatedObjects_IfcRelDefines"), source);
		quantityRelation.addProperty(ontology.getProperty("relatingPropertyDefinition_IfcRelDefinesByProperties"),
				quantitySet);
		var splitItem = new BomProfile.Item("IfcDuctFitting", List.of(), java.util.Map.of(),
				"Qto_Bom.Count", "piece", List.of());
		EngineeringBom split = EngineeringBom.extract(request, new BomProfile("1.0", "test", "1",
				List.of(splitItem), List.of("location"), "occurrence", "parts", java.util.Map.of(),
				java.util.Map.of(), java.util.Set.of(), java.util.Map.of(), java.util.Map.of(),
				java.util.Map.of("bend-1", java.util.Map.of("urn:test:lbd-zone-a", new java.math.BigDecimal("1"),
						"urn:test:lbd-zone-b", new java.math.BigDecimal("1")))),
				ifc, ontology, mapped, lbd);
		assertEquals(2, split.rollups().size());
		assertEquals(2, split.occurrences().getFirst().allocationSplits().size());
		assertFalse(split.occurrences().getFirst().diagnostics().contains("AMBIGUOUS_ALLOCATION"));
	}

	@Test
	void assemblyAndPartsDoNotBothContribute() {
		var ifc = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		var lbd = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		var ontology = new org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL("https://example.test/ifc#");
		var assembly = ifc.createResource("urn:test:assembly");
		assembly.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcElementAssembly"));
		assembly.addLiteral(ontology.getProperty("globalId_IfcRoot"), "assembly-1");
		var part = ifc.createResource("urn:test:part");
		part.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcDuctFitting"));
		part.addLiteral(ontology.getProperty("globalId_IfcRoot"), "part-1");
		var relation = ifc.createResource();
		relation.addProperty(org.apache.jena.vocabulary.RDF.type,
				ifc.createResource(ontology.getIfcURI() + "IfcRelAggregates"));
		relation.addProperty(ontology.getProperty("relatedObjects_IfcRelDecomposes"), part);
		relation.addProperty(ontology.getProperty("relatingObject_IfcRelAggregates"), assembly);
		for (var target : List.of(assembly, part)) {
			var reference = ifc.createResource();
			reference.addLiteral(ontology.getProperty("identification_IfcExternalReference"), "COMPONENT");
			var classificationRelation = ifc.createResource();
			classificationRelation.addProperty(org.apache.jena.vocabulary.RDF.type,
					ifc.createResource(ontology.getIfcURI() + "IfcRelAssociatesClassification"));
			classificationRelation.addProperty(ontology.getProperty("relatedObjects_IfcRelAssociates"), target);
			classificationRelation.addProperty(ontology.getProperty("relatingClassification_IfcRelAssociatesClassification"),
					reference);
		}
		var mapped = java.util.Map.of(assembly, lbd.createResource("urn:test:lbd-assembly"),
				part, lbd.createResource("urn:test:lbd-part"));
		var items = List.of(new BomProfile.Item("IfcElementAssembly", List.of("P.Code"),
				java.util.Map.of(), "count", "piece", List.of()),
				new BomProfile.Item("IfcDuctFitting", List.of("P.Code"), java.util.Map.of(),
						"count", "piece", List.of()));
		var request = new ConversionRequest(INPUT.resolve("ventilation.ifc").toString(), new ConversionProperties());
		EngineeringBom parts = EngineeringBom.extract(request, new BomProfile("1.0", "test", "1",
				items, List.of(), "occurrence", "parts", java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()),
				ifc, ontology, mapped, lbd);
		assertEquals(2, parts.occurrences().size());
		assertEquals("1", parts.rollups().getFirst().quantity());
		assertTrue(parts.occurrences().stream().filter(line -> "assembly-1".equals(line.globalId()))
				.findFirst().orElseThrow().diagnostics().contains("EXCLUDED_BY_ASSEMBLY_COUNTING"));
		EngineeringBom assemblies = EngineeringBom.extract(request, new BomProfile("1.0", "test", "1",
				items, List.of(), "occurrence", "assembly", java.util.Map.of(), java.util.Map.of(), java.util.Set.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of()),
				ifc, ontology, mapped, lbd);
		assertTrue(assemblies.occurrences().stream().filter(line -> "part-1".equals(line.globalId()))
				.findFirst().orElseThrow().diagnostics().contains("EXCLUDED_BY_ASSEMBLY_COUNTING"));
		assertEquals("1", assemblies.rollups().getFirst().quantity());
	}

	@Test
	void roundsOnceAtTheConfiguredWorkPackageScope() {
		var quantity = new EngineeringBom.Evidence("1", "count", "urn:test:quantity", "piece", "1", "piece");
		var first = new EngineeringBom.Line("urn:test:req-a", "urn:test:element-a", "a", "IfcDuctFitting",
				null, "SUPPORT", null, java.util.Map.of(), quantity, null, null, null, null, List.of("work-1"),
				"work-1", java.util.Map.of(), "work-1", List.of());
		var second = new EngineeringBom.Line("urn:test:req-b", "urn:test:element-b", "b", "IfcDuctFitting",
				null, "SUPPORT", null, java.util.Map.of(), quantity, null, null, null, null, List.of("work-1"),
				"work-1", java.util.Map.of(), "work-1", List.of());
		var engineering = new EngineeringBom("1.0", "test", "1", "fixture.ifc", "rev1",
				List.of(first, second), List.of(), java.util.Map.of());
		var article = new ManufacturingBom.Article("Example", "S1", null, "SUPPORT",
				java.util.Map.of(), java.util.Map.of(), "piece", new java.math.BigDecimal("3"));
		var catalogue = new ManufacturingBom.Catalogue("1.0", "cat", "work-package", List.of(article));
		ManufacturingBom result = ManufacturingBom.enrich(engineering, catalogue, null, null);
		assertEquals(1, result.lines().size());
		assertEquals(2, result.lines().getFirst().requirementIds().size());
		assertEquals("2", result.lines().getFirst().requiredQuantity());
		assertEquals("3", result.lines().getFirst().orderQuantity());
	}

	@Test
	void ambiguousAndMissingArticlesStayVisibleAndSupplierConstraintIsExplicit() {
		var quantity = new EngineeringBom.Evidence("1", "count", "urn:test:quantity", "piece", "1", "piece");
		var requirement = new EngineeringBom.Line("urn:test:req", "urn:test:element", "gid", "IfcDuctFitting",
				null, "BEND", null, java.util.Map.of(), quantity, null, null, null, null, List.of(), null, java.util.Map.of(), null, List.of());
		var engineering = new EngineeringBom("1.0", "test", "1", "fixture.ifc", "rev1",
				List.of(requirement), List.of(), java.util.Map.of());
		var first = new ManufacturingBom.Article("Example", "A1", null, "BEND", java.util.Map.of(),
				java.util.Map.of(), "piece", null);
		var second = new ManufacturingBom.Article("Other", "A2", null, "BEND", java.util.Map.of(),
				java.util.Map.of(), "piece", null);
		var catalogue = new ManufacturingBom.Catalogue("1.0", "cat", "requirement", List.of(first, second));
		assertEquals("ambiguous", ManufacturingBom.enrich(engineering, catalogue, null, null)
				.lines().getFirst().state());
		assertEquals("proposed", ManufacturingBom.enrich(engineering, catalogue, null, null,
				java.util.Map.of(), java.util.Set.of("Example")).lines().getFirst().state());
		var unavailable = new ManufacturingBom.Catalogue("1.0", "cat", "requirement", List.of());
		assertEquals("unresolved", ManufacturingBom.enrich(engineering, unavailable, null, null)
				.lines().getFirst().state());
	}

	@Test
	void reviewedFabricationImportIsIdempotentAndRejectsStaleReferences() {
		var quantity = new EngineeringBom.Evidence("2", "count", "urn:test:quantity", "piece", "2", "piece");
		var requirement = new EngineeringBom.Line("urn:test:req", "urn:test:element", "gid", "IfcDuctFitting",
				null, "BEND", null, java.util.Map.of(), quantity, null, null, null, null, List.of("work-1"),
				"work-1", java.util.Map.of(), "work-1", List.of());
		var engineering = new EngineeringBom("1.0", "test", "1", "fixture.ifc", "rev1",
				List.of(requirement), List.of(), java.util.Map.of());
		var catalogue = new ManufacturingBom.Catalogue("1.0", "cat", "requirement", List.of());
		var fabrication = new ManufacturingBom.FabricationLine("rev1", "fab-1", "Reviewer",
				List.of("urn:test:req"), "work-1", "Fabricator", "CUSTOM-1", "2", "piece");
		var imported = ManufacturingBom.enrich(engineering, catalogue,
				new ManufacturingBom.Approvals("1.0", List.of(), List.of(fabrication, fabrication)), null);
		assertEquals(1, imported.lines().size());
		assertEquals("approved", imported.lines().getFirst().state());
		assertEquals(List.of("urn:test:req"), imported.lines().getFirst().requirementIds());
		var stale = ManufacturingBom.enrich(engineering, catalogue,
				new ManufacturingBom.Approvals("1.0", List.of(), List.of(
						new ManufacturingBom.FabricationLine("old", "fab-1", "Reviewer", List.of("urn:test:req"),
								"work-1", "Fabricator", "CUSTOM-1", "2", "piece"))), null);
		assertTrue(stale.diagnostics().contains("STALE_FABRICATION:fab-1"));
	}
}
