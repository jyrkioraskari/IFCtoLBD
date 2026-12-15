package org.linkedbuildingdata.ifc2lbd;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

/** Identity-safe declared material volume subtotal for one storey. */
public final class QtoStoreyMaterialVolume {
	/** Exclusive selection among a selected assembly and its selected parts. */
	public enum AssemblyPolicy { WHOLE_ASSEMBLY, CONSTITUENTS }
	public record Contributor(String elementIri, String observationIri, BigDecimal cubicMetres) { }
	public record Exclusion(String elementIri, String code) { }
	/** A null subtotal means no eligible declarations; zero is a measured zero. */
	public record Report(String storeyIri, String materialIri, String revisionIri,
			BigDecimal declaredSubtotalCubicMetres,
			int scopedElements, int assignedElements, List<Contributor> contributors,
			List<Exclusion> exclusions) {
		/** Detached, itemized declared-subtotal graph; caller owns the model. */
		public Model toModel() {
			Model graph = ModelFactory.createDefaultModel();
			String ns = QtoDeclaredQuantities.NS;
			graph.setNsPrefix("qto", ns);
			String key = revisionIri + "|" + storeyIri + "|" + materialIri + "|"
					+ contributors.stream().map(Contributor::observationIri).sorted().toList()
					+ "|" + exclusions;
			Resource aggregate = graph.createResource("https://w3id.org/ifctolbd/qto/aggregate/"
					+ UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)))
					.addProperty(RDF.type, graph.createResource(ns + "DeclaredSubtotal"))
					.addProperty(graph.createProperty(ns + "revision"), graph.createResource(revisionIri))
					.addProperty(graph.createProperty(ns + "storey"), graph.createResource(storeyIri))
					.addProperty(graph.createProperty(ns + "material"), graph.createResource(materialIri))
					.addProperty(graph.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
							graph.createResource(UnitResolver.QUDT_UNIT + "M3"))
					.addLiteral(graph.createProperty(ns + "scopedElementCount"), scopedElements)
					.addLiteral(graph.createProperty(ns + "assignedElementCount"), assignedElements);
			if (declaredSubtotalCubicMetres != null)
				aggregate.addLiteral(graph.createProperty(ns + "declaredSubtotal"), declaredSubtotalCubicMetres);
			for (Contributor contributor : contributors) {
				Resource item = graph.createResource(aggregate.getURI() + "/contribution/"
						+ UUID.nameUUIDFromBytes(contributor.observationIri().getBytes(StandardCharsets.UTF_8)))
						.addProperty(RDF.type, graph.createResource(ns + "AggregateContribution"))
						.addProperty(graph.createProperty(ns + "subject"), graph.createResource(contributor.elementIri()))
						.addProperty(graph.createProperty(ns + "observation"),
								graph.createResource(contributor.observationIri()))
						.addLiteral(graph.createProperty(ns + "normalizedValue"), contributor.cubicMetres());
				aggregate.addProperty(graph.createProperty(ns + "contribution"), item);
			}
			for (Exclusion exclusion : exclusions) {
				String exclusionKey = exclusion.elementIri() + "|" + exclusion.code();
				Resource item = graph.createResource(aggregate.getURI() + "/exclusion/"
						+ UUID.nameUUIDFromBytes(exclusionKey.getBytes(StandardCharsets.UTF_8)))
						.addProperty(RDF.type, graph.createResource(ns + "AggregateExclusion"))
						.addProperty(graph.createProperty(ns + "subject"), graph.createResource(exclusion.elementIri()))
						.addLiteral(graph.createProperty(ns + "diagnosticCode"), exclusion.code());
				aggregate.addProperty(graph.createProperty(ns + "exclusion"), item);
			}
			return graph;
		}
	}

	private QtoStoreyMaterialVolume() { }

	/**
	 * Returns source declarations only. It never labels their sum as an accepted
	 * physical takeoff; geometry and allocation validation are separate.
	 */
	public static Report summarize(Model topology, Model quantities, String storeyIri,
			String materialIri, String revisionIri) {
		return summarizeInternal(topology, quantities, storeyIri, materialIri, revisionIri, null);
	}

	/** Uses one explicit assembly policy; the legacy overload retains its conflict behavior. */
	public static Report summarize(Model topology, Model quantities, String storeyIri,
			String materialIri, String revisionIri, AssemblyPolicy policy) {
		return summarizeInternal(topology, quantities, storeyIri, materialIri, revisionIri,
				Objects.requireNonNull(policy, "policy"));
	}

	private static Report summarizeInternal(Model topology, Model quantities, String storeyIri,
			String materialIri, String revisionIri, AssemblyPolicy policy) {
		if (topology == null || quantities == null) throw new IllegalArgumentException("Models are required");
		Resource storey = topology.createResource(requireIri(storeyIri, "storeyIri"));
		Resource material = topology.createResource(requireIri(materialIri, "materialIri"));
		Resource revision = quantities.createResource(requireIri(revisionIri, "revisionIri"));
		if (!topology.containsResource(storey)) throw new IllegalArgumentException("Unknown storey: " + storeyIri);
		Set<Resource> selected = new HashSet<>();
		addElements(selected, storey);
		storey.listProperties(BOT.hasSpace).forEachRemaining(statement -> {
			if (statement.getObject().isResource()) addElements(selected, statement.getResource());
		});
		List<Resource> sorted = selected.stream().filter(Resource::isURIResource)
				.sorted(Comparator.comparing(Resource::getURI)).toList();
		List<Contributor> contributors = new ArrayList<>();
		List<Exclusion> exclusions = new ArrayList<>();
		int assigned = 0;
		BigDecimal subtotal = null;
		for (Resource element : sorted) {
			Set<Resource> materials = new HashSet<>();
			element.listProperties(IFCtoLBDMapping.materialAssignment).forEachRemaining(statement -> {
				if (!statement.getObject().isResource()) return;
				statement.getResource().listProperties(IFCtoLBDMapping.assignedMaterial)
						.forEachRemaining(link -> { if (link.getObject().isResource()) materials.add(link.getResource()); });
			});
			if (materials.isEmpty()) { exclusions.add(new Exclusion(element.getURI(), "MISSING_MATERIAL_ASSIGNMENT")); continue; }
			if (materials.size() != 1) { exclusions.add(new Exclusion(element.getURI(), "AMBIGUOUS_MATERIAL_ASSIGNMENT")); continue; }
			if (!materials.contains(material)) continue;
			assigned++;
			if (policy == null) {
				if (overlappingDecomposition(topology, selected, element)) {
					exclusions.add(new Exclusion(element.getURI(), "OVERLAPPING_DECOMPOSITION"));
					continue;
				}
			} else {
				if (reachable(topology, element, element, false, selected, true)) {
					exclusions.add(new Exclusion(element.getURI(), "DECOMPOSITION_CYCLE"));
					continue;
				}
				if (policy == AssemblyPolicy.WHOLE_ASSEMBLY
						&& reachable(topology, element, element, true, selected, false)) {
					exclusions.add(new Exclusion(element.getURI(), "CONSTITUENT_EXCLUDED_BY_POLICY"));
					continue;
				}
				if (policy == AssemblyPolicy.CONSTITUENTS
						&& incompleteSelectedAncestor(topology, element, selected)) {
					exclusions.add(new Exclusion(element.getURI(), "INCOMPLETE_DECOMPOSITION"));
					continue;
				}
				if (policy == AssemblyPolicy.CONSTITUENTS
						&& reachable(topology, element, element, false, selected, false)) {
					exclusions.add(new Exclusion(element.getURI(), "ASSEMBLY_EXCLUDED_BY_POLICY"));
					continue;
				}
			}
			List<Resource> observations = quantities.listResourcesWithProperty(
					quantities.createProperty(QtoDeclaredQuantities.NS + "subject"),
					quantities.createResource(element.getURI())).toList().stream()
					.filter(observation -> observation.hasProperty(
							quantities.createProperty(QtoDeclaredQuantities.NS + "revision"), revision))
					.filter(observation -> observation.hasProperty(RDF.type,
							quantities.createResource(QtoDeclaredQuantities.NS + "Observation")))
					.filter(observation -> observation.hasProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "method"), "declared"))
					.filter(observation -> observation.hasProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "name"), "NetVolume"))
					.toList();
			if (observations.isEmpty()) { exclusions.add(new Exclusion(element.getURI(), "MISSING_NET_VOLUME")); continue; }
			if (observations.size() != 1) { exclusions.add(new Exclusion(element.getURI(), "DUPLICATE_NET_VOLUME")); continue; }
			Resource observation = observations.getFirst();
			if (observation.hasProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"))) {
				exclusions.add(new Exclusion(element.getURI(), "INVALID_NET_VOLUME")); continue;
			}
			Resource unit = observation.getPropertyResourceValue(quantities.createProperty(UnitResolver.QUDT_SCHEMA + "unit"));
			if (unit == null || !(UnitResolver.QUDT_UNIT + "M3").equals(unit.getURI())) {
				exclusions.add(new Exclusion(element.getURI(), "INCOMPATIBLE_VOLUME_UNIT")); continue;
			}
			var value = observation.getProperty(quantities.createProperty(QtoDeclaredQuantities.NS + "normalizedValue"));
			if (value == null || !value.getObject().isLiteral()) {
				exclusions.add(new Exclusion(element.getURI(), "MISSING_NORMALIZED_VOLUME")); continue;
			}
			BigDecimal cubicMetres;
			try { cubicMetres = new BigDecimal(value.getLiteral().getLexicalForm()); }
			catch (NumberFormatException invalid) {
				exclusions.add(new Exclusion(element.getURI(), "INVALID_NET_VOLUME")); continue;
			}
			if (cubicMetres.signum() < 0) { exclusions.add(new Exclusion(element.getURI(), "NEGATIVE_NET_VOLUME")); continue; }
			contributors.add(new Contributor(element.getURI(), observation.getURI(), cubicMetres));
			subtotal = subtotal == null ? cubicMetres : subtotal.add(cubicMetres);
		}
		return new Report(storeyIri, materialIri, revisionIri, subtotal, sorted.size(), assigned,
				List.copyOf(contributors), List.copyOf(exclusions));
	}

	private static void addElements(Set<Resource> result, Resource scope) {
		scope.listProperties(BOT.containsElement).forEachRemaining(statement -> {
			if (statement.getObject().isResource()) result.add(statement.getResource());
		});
	}

	private static boolean overlappingDecomposition(Model topology, Set<Resource> selected, Resource element) {
		if (element.listProperties(BOT.hasSubElement).mapWith(statement -> statement.getObject())
				.filterKeep(RDFNode::isResource).mapWith(RDFNode::asResource)
				.filterKeep(selected::contains).hasNext()) return true;
		return topology.listStatements(null, BOT.hasSubElement, element)
				.mapWith(statement -> statement.getSubject()).filterKeep(selected::contains).hasNext();
	}

	private static boolean reachable(Model topology, Resource start, Resource target,
			boolean parents, Set<Resource> selected, boolean cycleOnly) {
		ArrayDeque<Resource> pending = new ArrayDeque<>();
		Set<Resource> seen = new HashSet<>();
		addNeighbours(topology, start, parents, pending);
		while (!pending.isEmpty()) {
			Resource next = pending.removeFirst();
			if (next.equals(target) && cycleOnly) return true;
			if (!cycleOnly && selected.contains(next)) return true;
			if (seen.add(next)) addNeighbours(topology, next, parents, pending);
		}
		return false;
	}

	private static void addNeighbours(Model topology, Resource element, boolean parents,
			ArrayDeque<Resource> pending) {
		if (parents) topology.listStatements(null, BOT.hasSubElement, element)
				.forEachRemaining(link -> pending.addLast(link.getSubject()));
		else element.listProperties(BOT.hasSubElement).forEachRemaining(link -> {
			if (link.getObject().isResource()) pending.addLast(link.getResource());
		});
	}

	private static boolean incompleteSelectedAncestor(Model topology, Resource element,
			Set<Resource> selected) {
		ArrayDeque<Resource> pending = new ArrayDeque<>();
		Set<Resource> seen = new HashSet<>();
		addNeighbours(topology, element, true, pending);
		while (!pending.isEmpty()) {
			Resource parent = pending.removeFirst();
			if (!seen.add(parent)) continue;
			if (selected.contains(parent) && parent.listProperties(BOT.hasSubElement)
					.mapWith(link -> link.getObject()).filterKeep(RDFNode::isResource)
					.mapWith(RDFNode::asResource).filterDrop(selected::contains).hasNext()) return true;
			addNeighbours(topology, parent, true, pending);
		}
		return false;
	}

	private static String requireIri(String value, String name) {
		try {
			var iri = java.net.URI.create(value);
			if (iri.isAbsolute()) return value;
		} catch (RuntimeException invalid) { }
		throw new IllegalArgumentException(name + " must be an absolute IRI");
	}
}
