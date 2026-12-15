package org.linkedbuildingdata.ifc2lbd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

class QtoStoreyMaterialVolumeTest {
	private static final String BASE = "https://example.test/";
	private static final String REVISION = BASE + "revision/1";

	@Test
	void countsEachWallOnceDespiteMultipleTopologyPaths() throws Exception {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource space = topology.createResource(BASE + "space/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		storey.addProperty(BOT.hasSpace, space);
		for (int i = 1; i <= 2; i++) {
			Resource wall = topology.createResource(BASE + "wall/" + i);
			storey.addProperty(BOT.containsElement, wall);
			space.addProperty(BOT.containsElement, wall);
			assign(topology, wall, concrete);
			volume(quantities, wall, i, "5.6");
		}
		var report = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertEquals(0, report.declaredSubtotalCubicMetres().compareTo(new BigDecimal("11.2")));
		assertEquals(2, report.scopedElements());
		assertEquals(2, report.contributors().size());
		assertEquals(BASE + "wall/1", report.contributors().getFirst().elementIri());
		assertEquals(BASE + "wall/2", report.contributors().getLast().elementIri());
		Model graph = report.toModel();
		try {
			String query = Files.readString(Path.of("../examples/quantity-takeoff/trace-declared-storey-subtotal.rq"));
			try (var execution = QueryExecutionFactory.create(QueryFactory.create(query), graph)) {
				var rows = execution.execSelect();
				BigDecimal sum = BigDecimal.ZERO;
				int count = 0;
				while (rows.hasNext()) {
					var row = rows.next();
					assertEquals(0, new BigDecimal(row.getLiteral("total").getLexicalForm())
							.compareTo(new BigDecimal("11.2")));
					sum = sum.add(new BigDecimal(row.getLiteral("value").getLexicalForm()));
					count++;
				}
				assertEquals(2, count);
				assertEquals(0, sum.compareTo(new BigDecimal("11.2")));
			}
		} finally { graph.close(); }
	}

	@Test
	void excludesDuplicateCandidatesAndSeparatesMissingFromZero() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		Resource wall = topology.createResource(BASE + "wall/1");
		storey.addProperty(BOT.containsElement, wall);
		assign(topology, wall, concrete);
		var missing = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertNull(missing.declaredSubtotalCubicMetres());
		assertEquals("MISSING_NET_VOLUME", missing.exclusions().getFirst().code());
		volume(quantities, wall, 1, "0");
		var zero = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertEquals(BigDecimal.ZERO, zero.declaredSubtotalCubicMetres());
		volume(quantities, wall, 2, "5.6");
		var duplicate = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertNull(duplicate.declaredSubtotalCubicMetres());
		assertEquals("DUPLICATE_NET_VOLUME", duplicate.exclusions().getFirst().code());
	}

	@Test
	void excludesOverlappingParentAndPart() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		Resource parent = topology.createResource(BASE + "wall/parent");
		Resource part = topology.createResource(BASE + "wall/part");
		storey.addProperty(BOT.containsElement, parent).addProperty(BOT.containsElement, part);
		parent.addProperty(BOT.hasSubElement, part);
		assign(topology, parent, concrete);
		assign(topology, part, concrete);
		volume(quantities, parent, 1, "6");
		volume(quantities, part, 2, "6");
		var report = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertNull(report.declaredSubtotalCubicMetres());
		assertEquals(2, report.exclusions().size());
		assertEquals("OVERLAPPING_DECOMPOSITION", report.exclusions().getFirst().code());
	}

	@Test
	void doesNotCombineRevisionsOfTheSameElement() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		Resource wall = topology.createResource(BASE + "wall/1");
		storey.addProperty(BOT.containsElement, wall);
		assign(topology, wall, concrete);
		volume(quantities, wall, 1, "5.6");
		Resource previous = volume(quantities, wall, 2, "5.88");
		previous.removeAll(quantities.createProperty(QtoDeclaredQuantities.NS + "revision"));
		previous.addProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "revision"),
				quantities.createResource(BASE + "revision/older"));
		var report = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(), concrete.getURI(), REVISION);
		assertEquals(0, report.declaredSubtotalCubicMetres().compareTo(new BigDecimal("5.6")));
		assertEquals(1, report.contributors().size());
	}

	@Test
	void explicitAssemblyPoliciesSelectEitherParentOrCompleteParts() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		Resource parent = topology.createResource(BASE + "wall/parent");
		Resource first = topology.createResource(BASE + "wall/first");
		Resource second = topology.createResource(BASE + "wall/second");
		storey.addProperty(BOT.containsElement, parent).addProperty(BOT.containsElement, first)
				.addProperty(BOT.containsElement, second);
		parent.addProperty(BOT.hasSubElement, first).addProperty(BOT.hasSubElement, second);
		for (Resource element : new Resource[] { parent, first, second }) assign(topology, element, concrete);
		volume(quantities, parent, 1, "6");
		volume(quantities, first, 2, "4");
		volume(quantities, second, 3, "2");
		var whole = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(),
				concrete.getURI(), REVISION, QtoStoreyMaterialVolume.AssemblyPolicy.WHOLE_ASSEMBLY);
		var parts = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(),
				concrete.getURI(), REVISION, QtoStoreyMaterialVolume.AssemblyPolicy.CONSTITUENTS);
		assertEquals(0, whole.declaredSubtotalCubicMetres().compareTo(new BigDecimal("6")));
		assertEquals(0, parts.declaredSubtotalCubicMetres().compareTo(new BigDecimal("6")));
		assertEquals(1, whole.contributors().size());
		assertEquals(2, parts.contributors().size());
		assertEquals(2, whole.exclusions().size());
		assertEquals("ASSEMBLY_EXCLUDED_BY_POLICY", parts.exclusions().getFirst().code());
		parent.addProperty(BOT.hasSubElement, parent);
		var cycle = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(),
				concrete.getURI(), REVISION, QtoStoreyMaterialVolume.AssemblyPolicy.WHOLE_ASSEMBLY);
		assertEquals("DECOMPOSITION_CYCLE", cycle.exclusions().stream()
					.filter(exclusion -> exclusion.elementIri().equals(parent.getURI())).findFirst().orElseThrow().code());
	}

	@Test
	void constituentPolicyExcludesPartialDecomposition() {
		Model topology = ModelFactory.createDefaultModel();
		Model quantities = ModelFactory.createDefaultModel();
		Resource storey = topology.createResource(BASE + "storey/1");
		Resource concrete = topology.createResource(BASE + "material/concrete");
		Resource parent = topology.createResource(BASE + "wall/parent");
		Resource selectedPart = topology.createResource(BASE + "wall/part-1");
		Resource missingPart = topology.createResource(BASE + "wall/part-2");
		storey.addProperty(BOT.containsElement, parent).addProperty(BOT.containsElement, selectedPart);
		parent.addProperty(BOT.hasSubElement, selectedPart).addProperty(BOT.hasSubElement, missingPart);
		assign(topology, parent, concrete);
		assign(topology, selectedPart, concrete);
		volume(quantities, parent, 1, "6");
		volume(quantities, selectedPart, 2, "4");
		var report = QtoStoreyMaterialVolume.summarize(topology, quantities, storey.getURI(),
				concrete.getURI(), REVISION, QtoStoreyMaterialVolume.AssemblyPolicy.CONSTITUENTS);
		assertNull(report.declaredSubtotalCubicMetres());
		assertEquals("INCOMPLETE_DECOMPOSITION", report.exclusions().stream()
					.filter(exclusion -> exclusion.elementIri().equals(selectedPart.getURI()))
					.findFirst().orElseThrow().code());
	}

	private static void assign(Model topology, Resource element, Resource material) {
		Resource assignment = topology.createResource(element.getURI() + "/assignment");
		element.addProperty(IFCtoLBDMapping.materialAssignment, assignment);
		assignment.addProperty(IFCtoLBDMapping.assignedMaterial, material);
	}

	private static Resource volume(Model quantities, Resource element, int index, String value) {
		Resource observation = quantities.createResource(element.getURI() + "/observation/" + index);
		observation.addProperty(RDF.type, quantities.createResource(QtoDeclaredQuantities.NS + "Observation"));
		observation.addProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "subject"),
				quantities.createResource(element.getURI()));
		observation.addProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "revision"),
				quantities.createResource(REVISION));
		observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "method"), "declared");
		observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "name"), "NetVolume");
		observation.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"),
				new BigDecimal(value));
		observation.addProperty(quantities.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
				quantities.createResource(UnitResolver.QUDT_UNIT + "M3"));
		return observation;
	}
}
