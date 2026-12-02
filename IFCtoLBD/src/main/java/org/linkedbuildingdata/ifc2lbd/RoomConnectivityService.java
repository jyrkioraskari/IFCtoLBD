package org.linkedbuildingdata.ifc2lbd;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.core.utils.IfcOWLUtils;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

/** Conservative room topology derived from complete IFC declarations. */
public final class RoomConnectivityService implements AutoCloseable {
	private static final String NS = "https://w3id.org/ifctolbd/connectivity#";
	public record Transition(String from, String to, String connector, String connectorGuid,
			String kind, String method, List<String> evidence, String fromStorey, String toStorey,
			Double contactToleranceMetres) { }
	public record Route(String status, List<String> spaces, List<Transition> transitions,
			int assessedTransitions, String assessedScope, List<String> incompleteEvidence) { }
	private record Contact(Resource space, Resource connector, Resource boundary, String method,
			Resource support, Resource portal) { }
	private final List<Transition> transitions;
	private final List<String> incomplete;
	private final Model data;
	private final Model graph;

	private RoomConnectivityService(Model data, List<Transition> transitions, List<String> incomplete,
			Map<String, SpatialAreaAnalysis.Match> geometryEvidence, double toleranceMm) {
		this.data = data;
		this.transitions = List.copyOf(transitions);
		this.incomplete = List.copyOf(incomplete);
		this.graph = ModelFactory.createDefaultModel();
		graph.setNsPrefix("connectivity", NS);
		graph.setNsPrefix("bot", BOT.ns);
		for (Transition transition : transitions) {
			String key = transition.from() + "|" + transition.to() + "|" + transition.connector();
			Resource edge = graph.createResource("urn:ifctolbd:transition:"
					+ java.util.UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
			edge.addProperty(RDF.type, graph.createResource(NS + "Transition"))
					.addProperty(graph.createProperty(NS + "from"), graph.createResource(transition.from()))
					.addProperty(graph.createProperty(NS + "to"), graph.createResource(transition.to()))
					.addProperty(graph.createProperty(NS + "connector"), graph.createResource(transition.connector()))
					.addLiteral(graph.createProperty(NS + "kind"), transition.kind())
					.addLiteral(graph.createProperty(NS + "derivationMethod"), transition.method());
			if (transition.fromStorey() != null) edge.addProperty(graph.createProperty(NS + "fromStorey"),
					graph.createResource(transition.fromStorey()));
			if (transition.toStorey() != null) edge.addProperty(graph.createProperty(NS + "toStorey"),
					graph.createResource(transition.toStorey()));
			if (transition.contactToleranceMetres() != null)
				edge.addLiteral(graph.createProperty(NS + "contactToleranceMetres"), transition.contactToleranceMetres());
			for (String evidence : transition.evidence()) {
				if (geometryEvidence.containsKey(evidence)) {
					edge.addProperty(graph.createProperty(NS + "supportingGeometryAssessment"), graph.createResource(evidence));
					SpatialAreaAnalysis.Match match = geometryEvidence.get(evidence);
					Resource contact = graph.createResource(evidence).addProperty(RDF.type, graph.createResource(NS + "SolidContact"))
							.addLiteral(graph.createProperty(NS + "elementGuid"), match.element())
							.addLiteral(graph.createProperty(NS + "areaGuid"), evidence.substring(evidence.lastIndexOf(':') + 1))
							.addLiteral(graph.createProperty(NS + "classification"), match.status())
							.addLiteral(graph.createProperty(NS + "contactToleranceMetres"), toleranceMm / 1000.0);
					if (match.distanceMetres() != null)
						contact.addLiteral(graph.createProperty(NS + "distanceMetres"), match.distanceMetres());
					if (match.overlapFraction() != null)
						contact.addLiteral(graph.createProperty(NS + "overlapFraction"), match.overlapFraction());
				} else edge.addProperty(graph.createProperty(NS + "supportingIfcRelationship"), graph.createResource(evidence));
			}
		}
		Resource assessment = graph.createResource("urn:ifctolbd:room-connectivity-assessment");
		assessment.addProperty(RDF.type, graph.createResource(NS + "Assessment"))
				.addLiteral(graph.createProperty(NS + "status"), incomplete.isEmpty() ? "complete" : "incomplete");
		for (String unresolved : incomplete)
			assessment.addLiteral(graph.createProperty(NS + "incompleteEvidence"), unresolved);
	}

	public Model graph() { return graph; }
	@Override public void close() { graph.close(); }

	public static RoomConnectivityService assess(Model ifcModel, IfcOWL ifc, Model data,
			Map<Resource, Resource> mapped) {
		return assess(ifcModel, ifc, data, mapped, null);
	}

	public static RoomConnectivityService assess(Model ifcModel, IfcOWL ifc, Model data,
			Map<Resource, Resource> mapped, SpatialAreaAnalysis.Result geometry) {
		return assess(ifcModel, ifc, data, mapped, geometry, null);
	}

	public static RoomConnectivityService assess(Model ifcModel, IfcOWL ifc, Model data,
			Map<Resource, Resource> mapped, SpatialAreaAnalysis.Result geometry, String geometryProblem) {
		Map<Resource, List<Contact>> contacts = new LinkedHashMap<>();
		Map<String, SpatialAreaAnalysis.Match> geometryEvidence = new HashMap<>();
		List<String> incomplete = new ArrayList<>();
		if (geometryProblem != null) incomplete.add(geometryProblem);
		Map<Resource, Resource> doorForOpening = new HashMap<>();
		Map<Resource, Resource> fillForOpening = new HashMap<>();
		Set<Resource> boundedSpaces = new HashSet<>();
		for (Resource fill : IfcMappingSupport.instances(ifcModel, "IfcRelFillsElement")) {
			Resource opening = IfcMappingSupport.objectResource(fill, ifc, "relatingOpeningElement_IfcRelFillsElement");
			Resource door = IfcMappingSupport.objectResource(fill, ifc, "relatedBuildingElement_IfcRelFillsElement");
			if (opening != null && isDoor(door)) {
				doorForOpening.put(opening, door);
				fillForOpening.put(opening, fill);
			}
		}
		for (Resource boundary : IfcMappingSupport.instances(ifcModel, "IfcRelSpaceBoundary")) {
			Resource space = IfcMappingSupport.objectResource(boundary, ifc, "relatingSpace_IfcRelSpaceBoundary");
			Resource related = IfcMappingSupport.objectResource(boundary, ifc, "relatedBuildingElement_IfcRelSpaceBoundary");
			if (space == null) {
				incomplete.add(boundary.toString());
				continue;
			}
			boundedSpaces.add(space);
			if (related == null) {
				Resource mappedSpace = mapped.get(space);
				incomplete.add("missing-boundary-element:" + (mappedSpace == null ? space : mappedSpace));
				continue;
			}
			Resource connector = isDoor(related) ? related : doorForOpening.get(related);
			if (connector == null) continue;
			if (mapped.get(space) == null || mapped.get(connector) == null) {
				incomplete.add(boundary.toString());
				continue;
			}
			contacts.computeIfAbsent(connector, ignored -> new ArrayList<>()).add(new Contact(space, connector,
					boundary, related.equals(connector) ? "declared_door_boundaries" : "declared_opening_fill_boundaries",
					fillForOpening.get(related), related));
		}
		for (Resource sourceSpace : IfcMappingSupport.instances(ifcModel, "IfcSpace"))
			if (isExactType(sourceSpace, "IfcSpace") && mapped.get(sourceSpace) != null
					&& !boundedSpaces.contains(sourceSpace))
				incomplete.add("missing-space-boundaries:" + mapped.get(sourceSpace).getURI());
		// A stair is accepted only when two distinct, explicitly aggregated LANDING slabs
		// contact rooms on distinct storeys. Stair-side boundaries alone are insufficient.
		for (Resource aggregate : IfcMappingSupport.instances(ifcModel, "IfcRelAggregates")) {
			Resource stair = IfcMappingSupport.objectResource(aggregate, ifc, "relatingObject_IfcRelDecomposes");
			if (!isExactType(stair, "IfcStair")) continue;
			for (Resource landing : IfcMappingSupport.objectResources(aggregate, ifc, "relatedObjects_IfcRelDecomposes")) {
				String predefined = IfcMappingSupport.scalar(landing, ifc, "predefinedType_IfcSlab");
				if (!(isExactType(landing, "IfcSlab") || isExactType(landing, "IfcSlabElementedCase"))
						|| predefined == null
						|| !predefined.toUpperCase(java.util.Locale.ROOT).contains("LANDING")) continue;
				for (Resource boundary : IfcMappingSupport.instances(ifcModel, "IfcRelSpaceBoundary")) {
					if (!landing.equals(IfcMappingSupport.objectResource(boundary, ifc,
							"relatedBuildingElement_IfcRelSpaceBoundary"))) continue;
					Resource space = IfcMappingSupport.objectResource(boundary, ifc, "relatingSpace_IfcRelSpaceBoundary");
					if (space == null || mapped.get(space) == null || mapped.get(stair) == null) {
						incomplete.add(boundary.toString());
						continue;
					}
					contacts.computeIfAbsent(stair, ignored -> new ArrayList<>()).add(new Contact(space, stair,
							boundary, "declared_stair_landings", aggregate, landing));
				}
			}
		}
		for (Resource door : IfcMappingSupport.instances(ifcModel, "IfcDoor"))
			if (isDoor(door) && mapped.get(door) != null && !contacts.containsKey(door))
				incomplete.add("missing-door-endpoints:" + mapped.get(door).getURI());
		for (Resource stair : IfcMappingSupport.instances(ifcModel, "IfcStair"))
			if (isExactType(stair, "IfcStair") && mapped.get(stair) != null && !contacts.containsKey(stair))
				incomplete.add("missing-stair-landings:" + mapped.get(stair).getURI());
		if (geometry != null) {
			Map<String, Resource> spacesByGuid = new HashMap<>();
			for (Resource space : IfcMappingSupport.instances(ifcModel, "IfcSpace"))
				if (isExactType(space, "IfcSpace")) {
					String guid = IfcOWLUtils.getGUID(space, ifc);
					if (guid != null) spacesByGuid.put(guid, space);
				}
			for (var entry : contacts.entrySet()) {
				Resource door = entry.getKey();
				if (!isDoor(door)) continue;
				String doorGuid = IfcOWLUtils.getGUID(door, ifc);
				if (doorGuid == null) continue;
				Set<Resource> declared = new HashSet<>();
				entry.getValue().forEach(contact -> declared.add(contact.space()));
				if (declared.size() >= 2) continue;
				Resource portal = entry.getValue().get(0).portal();
				for (SpatialAreaAnalysis.Area area : geometry.areas()) {
					if (!"IfcSpace".equals(area.kind()) || !area.diagnostics().isEmpty()) continue;
					Resource candidate = spacesByGuid.get(area.id());
					if (candidate == null || declared.contains(candidate) || mapped.get(candidate) == null) continue;
					for (SpatialAreaAnalysis.Match match : area.matches()) {
						if (!doorGuid.equals(match.element()) || !("CROSSING".equals(match.status())
								|| "TOUCHING".equals(match.status()) && Boolean.FALSE.equals(match.proximity()))) continue;
						String evidence = "urn:ifctolbd:solid-contact:" + doorGuid + ":" + area.id();
						geometryEvidence.put(evidence, match);
						entry.getValue().add(new Contact(candidate, door, null, "solid_contact",
								ifcModel.createResource(evidence), portal));
						incomplete.remove("missing-space-boundaries:" + mapped.get(candidate).getURI());
						break;
					}
				}
			}
		}
		List<Transition> accepted = new ArrayList<>();
		for (var entry : contacts.entrySet()) {
			List<Contact> values = entry.getValue();
			Set<Resource> distinct = new HashSet<>();
			values.forEach(contact -> distinct.add(contact.space()));
			if (distinct.size() < 2) {
				incomplete.add(entry.getKey().toString());
				continue;
			}
			for (int i = 0; i < values.size(); i++) for (int j = i + 1; j < values.size(); j++) {
				Contact a = values.get(i), b = values.get(j);
				if (a.space().equals(b.space())) continue;
				if (!isExactType(entry.getKey(), "IfcStair") && !a.portal().equals(b.portal())) {
					incomplete.add(entry.getKey().toString());
					continue;
				}
				Resource mappedA = mapped.get(a.space()), mappedB = mapped.get(b.space());
				String storeyA = storey(data, mappedA), storeyB = storey(data, mappedB);
				boolean stair = isExactType(entry.getKey(), "IfcStair");
				if (stair && (storeyA == null || storeyB == null || storeyA.equals(storeyB)
						|| a.portal().equals(b.portal()))) {
					incomplete.add(entry.getKey().toString());
					continue;
				}
				String from = mappedA.getURI(), to = mappedB.getURI();
				if (from.compareTo(to) > 0) {
					String swap = from; from = to; to = swap;
					String swapStorey = storeyA; storeyA = storeyB; storeyB = swapStorey;
				}
				List<String> evidence = new ArrayList<>();
				if (a.boundary() != null) evidence.add(a.boundary().toString());
				if (b.boundary() != null) evidence.add(b.boundary().toString());
				if (a.support() != null) evidence.add(a.support().toString());
				if (b.support() != null) evidence.add(b.support().toString());
				boolean solid = "solid_contact".equals(a.method()) || "solid_contact".equals(b.method());
				accepted.add(new Transition(from, to, mapped.get(entry.getKey()).getURI(),
						IfcOWLUtils.getGUID(entry.getKey(), ifc), stair ? "stair" : "door",
						solid ? "declared_boundary_and_solid_contact" : a.method(),
						evidence.stream().distinct().sorted().toList(), storeyA, storeyB,
						solid ? geometry.contactToleranceMm() / 1000.0 : null));
			}
		}
		Map<String, Transition> byConnection = new LinkedHashMap<>();
		for (Transition transition : accepted) {
			String key = transition.from() + "|" + transition.to() + "|" + transition.connector();
			Transition previous = byConnection.get(key);
			if (previous == null) byConnection.put(key, transition);
			else {
				Set<String> evidence = new HashSet<>(previous.evidence());
				evidence.addAll(transition.evidence());
				byConnection.put(key, new Transition(previous.from(), previous.to(), previous.connector(),
						previous.connectorGuid(), previous.kind(), previous.method(),
						evidence.stream().sorted().toList(), previous.fromStorey(), previous.toStorey(),
						previous.contactToleranceMetres()));
			}
		}
		accepted = byConnection.values().stream().sorted(Comparator.comparing(Transition::from)
				.thenComparing(Transition::to).thenComparing(Transition::connector)).toList();
		return new RoomConnectivityService(data, accepted, incomplete.stream().distinct().sorted().toList(),
				geometryEvidence, geometry == null ? 0 : geometry.contactToleranceMm());
	}

	public Route route(String fromIdentifier, String toIdentifier) {
		long start = System.nanoTime();
		List<Resource> fromMatches = ModelIdentifiers.resolve(data, fromIdentifier, BOT.space);
		List<Resource> toMatches = ModelIdentifiers.resolve(data, toIdentifier, BOT.space);
		if (fromMatches.size() > 1 || toMatches.size() > 1)
			return new Route("ambiguous", List.of(), List.of(), transitions.size(), "full_model_ifc_declarations", incomplete);
		if (fromMatches.isEmpty() || toMatches.isEmpty()) return new Route("not_found", List.of(), List.of(),
				transitions.size(), "full_model_ifc_declarations", incomplete);
		String from = fromMatches.get(0).getURI(), to = toMatches.get(0).getURI();
		if (from.equals(to)) return new Route("route", List.of(from), List.of(), transitions.size(),
				"full_model_ifc_declarations", incomplete);
		record Step(String space, List<String> spaces, List<Transition> edges) { }
		ArrayDeque<Step> pending = new ArrayDeque<>();
		pending.add(new Step(from, List.of(from), List.of()));
		Set<String> seen = new HashSet<>(); seen.add(from);
		while (!pending.isEmpty()) {
			if (System.nanoTime() - start > 10_000_000_000L)
				throw new IllegalStateException("room route query exceeds 10000 milliseconds");
			Step current = pending.removeFirst();
			List<Transition> neighbors = transitions.stream().filter(t -> t.from().equals(current.space())
					|| t.to().equals(current.space())).sorted(Comparator.comparing(Transition::connector)
						.thenComparing(t -> t.from().equals(current.space()) ? t.to() : t.from())).toList();
			for (Transition edge : neighbors) {
				String next = edge.from().equals(current.space()) ? edge.to() : edge.from();
				if (!seen.add(next)) continue;
				List<String> spaces = new ArrayList<>(current.spaces()); spaces.add(next);
				List<Transition> edges = new ArrayList<>(current.edges()); edges.add(edge);
				if (next.equals(to)) return new Route("route", spaces, edges, transitions.size(),
						"full_model_ifc_declarations", incomplete);
				pending.addLast(new Step(next, spaces, edges));
			}
		}
		return new Route(incomplete.isEmpty() ? "no_route" : "incomplete_assessment", List.of(), List.of(),
				transitions.size(), "full_model_ifc_declarations", incomplete);
	}

	private static String storey(Model data, Resource space) {
		if (space == null) return null;
		return data.listSubjectsWithProperty(BOT.hasSpace, space).toList().stream()
				.filter(Resource::isURIResource).map(Resource::getURI).sorted().findFirst().orElse(null);
	}

	private static boolean isDoor(Resource resource) {
		return isExactType(resource, "IfcDoor") || isExactType(resource, "IfcDoorStandardCase");
	}
	private static boolean isExactType(Resource resource, String ifcType) {
		return resource != null && resource.listProperties(RDF.type).toList().stream()
				.anyMatch(s -> s.getObject().isURIResource()
						&& s.getResource().getLocalName().equals(ifcType));
	}
}
