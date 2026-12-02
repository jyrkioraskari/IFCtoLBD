package org.linkedbuildingdata.ifc2lbd;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;
import org.linkedbuildingdata.ifc2lbd.namespace.OPM;

/** Reads the direct and legacy objectified IFC GlobalId forms without changing identifiers. */
final class ModelIdentifiers {
	private static final String SCHEMA_VALUE = "http://schema.org/value";
	private ModelIdentifiers() { }

	static List<Resource> resolve(Model model, String identifier, Resource type) {
		if (identifier == null || identifier.isBlank()) throw new IllegalArgumentException("identifier is required");
		List<Resource> candidates = type == null ? model.listSubjectsWithProperty(RDF.type, BOT.element).toList()
				: model.listResourcesWithProperty(RDF.type, type).toList();
		if (type == null) {
			List<Resource> all = new ArrayList<>(candidates);
			all.addAll(model.listResourcesWithProperty(RDF.type, BOT.space).toList());
			all.addAll(model.listResourcesWithProperty(RDF.type, BOT.storey).toList());
			candidates = all;
		}
		return candidates.stream().filter(Resource::isURIResource).distinct()
				.filter(resource -> identifier.equals(resource.getURI()) || guids(model, resource).contains(identifier))
				.sorted(Comparator.comparing(Resource::getURI)).toList();
	}

	static String guid(Model model, Resource resource) {
		List<String> values = guids(model, resource);
		return values.size() == 1 ? values.get(0) : null;
	}

	private static List<String> guids(Model model, Resource resource) {
		List<String> found = new ArrayList<>();
		Statement direct = model.getProperty(resource, IFCtoLBDMapping.ifcGlobalId);
		if (direct != null && direct.getObject().isLiteral()) found.add(direct.getString());
		for (Statement statement : model.listStatements(resource, null, (RDFNode) null).toList()) {
			String predicate = statement.getPredicate().getLocalName().toLowerCase(Locale.ROOT);
			if (!predicate.contains("globalid")) continue;
			String result = value(model, statement.getObject());
			if (result != null) found.add(result);
		}
		return found.stream().distinct().sorted().toList();
	}

	private static String value(Model model, RDFNode value) {
		if (value.isLiteral()) return value.asLiteral().getLexicalForm();
		if (!value.isResource()) return null;
		Resource node = value.asResource();
		Statement direct = model.getProperty(node, model.createProperty(SCHEMA_VALUE));
		if (direct != null && direct.getObject().isLiteral()) return direct.getLiteral().getLexicalForm();
		for (RDFNode state : model.listObjectsOfProperty(node, OPM.hasPropertyState).toList()) {
			if (!state.isResource()) continue;
			Statement nested = model.getProperty(state.asResource(), model.createProperty(SCHEMA_VALUE));
			if (nested != null && nested.getObject().isLiteral()) return nested.getLiteral().getLexicalForm();
		}
		return null;
	}
}
