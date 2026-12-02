package org.linkedbuildingdata.ifc2lbd;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.BSDD;
import org.linkedbuildingdata.ifc2lbd.namespace.OPM;

/** Read-only, bounded questions over a live conversion model. Callers own the model. */
public final class ModelQuestionService {
	private static final long QUERY_TIMEOUT_NANOS = 10_000_000_000L;
	private static final String EVIDENCE = "https://w3id.org/ifctolbd/evidence#";
	private static final String QUDT = "http://qudt.org/schema/qudt/unit";
	private static final String PROV = "http://www.w3.org/ns/prov#wasDerivedFrom";
	private final Model data;

	public record Identity(String iri, String ifcGuid) { }
	public record Claim(String propertySet, String propertyName, String lexicalValue, String datatype,
			String unit, String sourceKind, String sourcePath, String sourceSet, String sourceProperty,
			String assignmentOrigin, String trust) { }
	public record Element(Identity identity, List<Claim> claims) { }
	public record Page(String status, List<Element> elements, long total, int offset, int limit, boolean truncated,
			List<Identity> matches) { }
	public record Count(String status, Identity storey, String elementType, long count,
			List<Identity> matches) { }

	public ModelQuestionService(Model data) { this.data = java.util.Objects.requireNonNull(data); }

	public Count countByStorey(String storeyIdentifier, String elementType) {
		long start = System.nanoTime();
		List<Resource> stores = resolve(storeyIdentifier, BOT.storey);
		checkTime(start);
		if (stores.size() != 1) return new Count(stores.isEmpty() ? "not_found" : "ambiguous", null,
				elementType, 0, stores.stream().map(this::identity).toList());
		Resource storey = stores.get(0);
		long count = 0;
		for (Resource element : elementsBelow(storey)) {
			checkTime(start);
			if (hasType(element, elementType)) count++;
		}
		return new Count("found", identity(storey), elementType, count, List.of());
	}

	public Page filterByProperty(String storeyIdentifier, String elementType, String propertySet,
			String propertyName, int offset, int limit) {
		checkPage(offset, limit);
		long start = System.nanoTime();
		if (propertySet == null || propertySet.isBlank() || propertyName == null || propertyName.isBlank())
			throw new IllegalArgumentException("propertySet and propertyName are required");
		List<Resource> stores = resolve(storeyIdentifier, BOT.storey);
		checkTime(start);
		if (stores.size() != 1) return new Page(stores.isEmpty() ? "not_found" : "ambiguous", List.of(),
				0, offset, limit, false, stores.stream().map(this::identity).toList());
		List<Element> all = new ArrayList<>();
		for (Resource element : elementsBelow(stores.get(0))) {
			checkTime(start);
			if (!hasType(element, elementType)) continue;
			List<Claim> recorded = claims(element, propertySet, propertyName);
			if (!recorded.isEmpty()) all.add(new Element(identity(element), recorded));
		}
		all.sort(Comparator.comparing(e -> e.identity().iri()));
		return page(all, offset, limit);
	}

	public Page quantities(String elementIdentifier, String quantitySet, String quantityName, int offset, int limit) {
		checkPage(offset, limit);
		long start = System.nanoTime();
		List<Resource> matches = resolve(elementIdentifier, null);
		checkTime(start);
		if (matches.size() != 1) return new Page(matches.isEmpty() ? "not_found" : "ambiguous", List.of(),
				0, offset, limit, false, matches.stream().map(this::identity).toList());
		List<Claim> claims = claims(matches.get(0), quantitySet, quantityName).stream()
				.filter(c -> c.propertySet().startsWith("Qto_") || "quantity".equalsIgnoreCase(c.sourceKind())).toList();
		checkTime(start);
		List<Claim> selected = claims.stream().skip(offset).limit(limit).toList();
		return new Page(selected.isEmpty() ? "empty" : "found",
				selected.isEmpty() ? List.of() : List.of(new Element(identity(matches.get(0)), selected)),
				claims.size(), offset, limit, offset + selected.size() < claims.size(), List.of());
	}

	private Page page(List<Element> all, int offset, int limit) {
		List<Element> selected = all.stream().skip(offset).limit(limit).toList();
		return new Page(selected.isEmpty() ? "empty" : "found", selected, all.size(), offset, limit,
				offset + selected.size() < all.size(), List.of());
	}

	private List<Resource> resolve(String identifier, Resource requiredType) {
		return ModelIdentifiers.resolve(data, identifier, requiredType);
	}

	private Set<Resource> elementsBelow(Resource storey) {
		Set<Resource> result = new LinkedHashSet<>();
		result.addAll(data.listObjectsOfProperty(storey, BOT.containsElement).toList().stream()
				.filter(RDFNode::isURIResource).map(RDFNode::asResource).toList());
		for (RDFNode space : data.listObjectsOfProperty(storey, BOT.hasSpace).toList()) {
			if (!space.isResource()) continue;
			result.addAll(data.listObjectsOfProperty(space.asResource(), BOT.containsElement).toList().stream()
					.filter(RDFNode::isURIResource).map(RDFNode::asResource).toList());
			result.addAll(data.listObjectsOfProperty(space.asResource(), BOT.adjacentElement).toList().stream()
					.filter(RDFNode::isURIResource).map(RDFNode::asResource).toList());
		}
		return result;
	}

	private boolean hasType(Resource element, String type) {
		if (type == null || type.isBlank()) return true;
		return data.listObjectsOfProperty(element, RDF.type).toList().stream().filter(RDFNode::isURIResource)
				.map(n -> n.asResource().getURI()).anyMatch(iri -> iri.equals(type) || iri.endsWith("#" + type)
						|| iri.endsWith("/" + type));
	}

	private List<Claim> claims(Resource element, String setName, String propertyName) {
		List<Claim> result = new ArrayList<>();
		for (RDFNode setNode : data.listObjectsOfProperty(element, BSDD.hasPropertySet).toList()) {
			if (!setNode.isResource()) continue;
			Resource set = setNode.asResource();
			String actualSet = literal(set, RDFS.label);
			if (actualSet == null || setName != null && !actualSet.equals(setName)) continue;
			for (RDFNode propertyNode : data.listObjectsOfProperty(set, BSDD.containsProperty).toList())
				if (propertyNode.isResource()) addClaims(result, propertyNode.asResource(), actualSet, propertyName, set);
		}
		// The older OPM mapping links property nodes directly from the element.
		for (Statement link : data.listStatements(element, null, (RDFNode) null).toList()) {
			if (!link.getObject().isResource() || link.getPredicate().equals(BSDD.hasPropertySet)) continue;
			Resource property = link.getResource();
			String path = literal(property, data.createProperty(EVIDENCE + "sourcePath"));
			if (path == null || !path.contains(".")) continue;
			String actualSet = path.substring(0, path.lastIndexOf('.'));
			if (setName == null || actualSet.equals(setName)) addClaims(result, property, actualSet, propertyName, null);
		}
		return result.stream().distinct().sorted(Comparator.comparing(Claim::propertySet)
				.thenComparing(Claim::propertyName).thenComparing(Claim::lexicalValue)
				.thenComparing(c -> c.sourceProperty() == null ? "" : c.sourceProperty())).toList();
	}

	private void addClaims(List<Claim> target, Resource property, String setName, String wanted, Resource set) {
		String path = literal(property, data.createProperty(EVIDENCE + "sourcePath"));
		String label = literal(property, RDFS.label);
		String name = path != null && path.contains(".") ? path.substring(path.lastIndexOf('.') + 1)
				: label != null && label.contains(":") ? label.substring(label.lastIndexOf(':') + 1) : label;
		if (name == null || wanted != null && !wanted.equals(name)) return;
		List<Resource> valueNodes = data.listObjectsOfProperty(property, OPM.hasPropertyState).toList().stream()
				.filter(RDFNode::isResource).map(RDFNode::asResource).toList();
		if (valueNodes.isEmpty()) valueNodes = List.of(property);
		for (Resource valueNode : valueNodes) for (RDFNode value : data.listObjectsOfProperty(valueNode, OPM.value).toList()) {
			String lexical = value.isLiteral() ? value.asLiteral().getLexicalForm() : value.toString();
			String datatype = value.isLiteral() ? value.asLiteral().getDatatypeURI() : null;
			RDFNode unit = data.getProperty(valueNode, data.createProperty(QUDT)) == null ? null
					: data.getProperty(valueNode, data.createProperty(QUDT)).getObject();
			Resource source = property.getPropertyResourceValue(data.createProperty(PROV));
			String sourceKind = literal(property, data.createProperty(EVIDENCE + "sourceKind"));
			String origin = "occurrence".equalsIgnoreCase(sourceKind) || "type".equalsIgnoreCase(sourceKind)
					? sourceKind.toLowerCase(java.util.Locale.ROOT) : "unresolved";
			target.add(new Claim(setName, name, lexical, datatype, unit == null ? null : unit.toString(),
					sourceKind, path,
					set == null ? null : set.toString(),
					source == null ? null : source.toString(), origin, "untrusted_model_content"));
		}
	}

	private Identity identity(Resource resource) { return new Identity(resource.getURI(), ModelIdentifiers.guid(data, resource)); }
	private String literal(Resource resource, org.apache.jena.rdf.model.Property predicate) {
		Statement statement = data.getProperty(resource, predicate);
		return statement != null && statement.getObject().isLiteral() ? statement.getString() : null;
	}
	private static void checkPage(int offset, int limit) {
		if (offset < 0 || offset > 100_000 || limit < 1 || limit > 1000)
			throw new IllegalArgumentException("offset or limit outside supported range");
	}
	private static void checkTime(long start) {
		if (System.nanoTime() - start > QUERY_TIMEOUT_NANOS)
			throw new IllegalStateException("typed query exceeds 10000 milliseconds");
	}
}
