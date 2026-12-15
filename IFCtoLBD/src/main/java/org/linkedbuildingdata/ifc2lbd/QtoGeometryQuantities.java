package org.linkedbuildingdata.ifc2lbd;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.core.utils.IfcOWLUtils;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

import de.rwth_aachen.dc.lbd.TessellatedMesh;

/** Geometry evidence for mapped walls and slabs, kept out of legacy graphs. */
public final class QtoGeometryQuantities {
	private static final String NS = QtoDeclaredQuantities.NS;
	private static final String PROV = "http://www.w3.org/ns/prov#wasDerivedFrom";
	public static final String ALGORITHM_VERSION = "mesh-volume-1.0";

	private QtoGeometryQuantities() { }

	public static Model extract(Map<Resource, Resource> mappedProducts, IfcOWL ifc,
			Function<String, TessellatedMesh> meshes, GeometryResult.Metadata metadata,
			String modelIri, String revisionIri) {
		Model output = ModelFactory.createDefaultModel();
		output.setNsPrefix("qto", NS);
		output.setNsPrefix("qudt", UnitResolver.QUDT_SCHEMA);
		mappedProducts.entrySet().stream().sorted(Comparator.comparing(entry -> entry.getKey().toString()))
				.forEach(entry -> {
					Resource source = entry.getKey();
					Resource mapped = entry.getValue();
					if (!isSupported(source) || !mapped.isURIResource()) return;
					String id = UUID.nameUUIDFromBytes((revisionIri + "|" + source + "|" + ALGORITHM_VERSION)
							.getBytes(StandardCharsets.UTF_8)).toString();
					Resource observation = output.createResource(modelIri + "/qto/geometry/" + id)
							.addProperty(RDF.type, output.createResource(NS + "Observation"))
							.addProperty(output.createProperty(NS + "model"), output.createResource(modelIri))
							.addProperty(output.createProperty(NS + "revision"), output.createResource(revisionIri))
							.addProperty(output.createProperty(NS + "subject"), output.createResource(mapped.getURI()))
							.addProperty(output.createProperty(PROV), output.createResource(source.getURI()))
							.addLiteral(output.createProperty(NS + "method"), "geometry-derived")
							.addLiteral(output.createProperty(NS + "name"), "NetVolume")
							.addLiteral(output.createProperty(NS + "quantityKind"), "Volume")
							.addLiteral(output.createProperty(NS + "scope"), "whole-element")
							.addLiteral(output.createProperty(NS + "openingTreatment"), "backend-default-unverified")
							.addLiteral(output.createProperty(NS + "algorithmVersion"), ALGORITHM_VERSION);
					String guid = IfcOWLUtils.getGUID(source, ifc);
					if (guid == null || guid.isBlank()) {
						observation.addLiteral(output.createProperty(NS + "diagnosticCode"), "MISSING_GLOBAL_ID");
						return;
					}
					observation.addLiteral(output.createProperty(NS + "globalId"), guid);
					TessellatedMesh mesh;
					try { mesh = meshes.apply(guid); }
					catch (RuntimeException failure) {
						observation.addLiteral(output.createProperty(NS + "diagnosticCode"), "GEOMETRY_ACCESS_FAILED");
						return;
					}
					QtoMeshVolume.Result volume = QtoMeshVolume.measure(mesh, metadata);
					if (!volume.measured()) {
						observation.addLiteral(output.createProperty(NS + "diagnosticCode"), volume.code());
						return;
					}
					observation.addLiteral(output.createProperty(NS + "normalizedValue"), volume.cubicMetres());
					observation.addProperty(output.createProperty(UnitResolver.QUDT_SCHEMA + "unit"),
							output.createResource(UnitResolver.QUDT_UNIT + "M3"));
					observation.addLiteral(output.createProperty(NS + "triangleCount"), volume.triangles());
					observation.addLiteral(output.createProperty(NS + "diagnosticCode"), "OPENING_TREATMENT_UNVERIFIED");
				});
		return output;
	}

	private static boolean isSupported(Resource source) {
		return source.listProperties(RDF.type).mapWith(statement -> statement.getObject())
				.filterKeep(node -> node.isResource() && (node.asResource().getLocalName().equals("IfcWall")
						|| node.asResource().getLocalName().equals("IfcWallStandardCase")
						|| node.asResource().getLocalName().equals("IfcSlab"))).hasNext();
	}
}
