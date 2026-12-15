package org.linkedbuildingdata.ifc2lbd;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.vocabulary.RDF;

/** Standalone opt-in command for extracting declared quantities as Turtle. */
public final class QtoDeclaredQuantities_CLI {
	private QtoDeclaredQuantities_CLI() { }

	public static void main(String[] args) throws Exception {
		if (args.length != 5) {
			System.err.println("Usage: QtoDeclaredQuantities_CLI <input.ifc> <base-iri> <model-iri> <revision-iri> <new-output.ttl>");
			System.exit(2);
		}
		Path input = Path.of(args[0]).toAbsolutePath().normalize();
		Path output = Path.of(args[4]).toAbsolutePath().normalize();
		if (!Files.isRegularFile(input)) throw new IllegalArgumentException("Input IFC file does not exist: " + input);
		if (Files.exists(output)) throw new IllegalArgumentException("Output already exists: " + output);
		Path parent = output.getParent();
		if (!Files.isDirectory(parent)) throw new IllegalArgumentException("Output directory does not exist: " + parent);
		Path temporary = null;
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, args[1])) {
			Model quantities = converter.extractDeclaredQuantities(
					new ConversionRequest(input.toString(), ConversionProfiles.CORE), args[2], args[3]);
			try {
				temporary = Files.createTempFile(parent, ".qto-", ".ttl");
				try (var stream = Files.newOutputStream(temporary)) {
					RDFDataMgr.write(stream, quantities, RDFFormat.TURTLE_PRETTY);
				}
				var destination = Files.newOutputStream(output,
						StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
				try (destination) { Files.copy(temporary, destination); }
				catch (Exception failure) {
					Files.deleteIfExists(output);
					throw failure;
				}
				temporary = null;
				long observations = quantities.listResourcesWithProperty(RDF.type,
						quantities.createResource(QtoDeclaredQuantities.NS + "Observation")).toList().size();
				long diagnostics = quantities.listStatements(null,
						quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"), (String) null).toList().size();
				System.out.println("Declared quantities: " + observations + "; diagnostics: " + diagnostics
						+ "; sidecar: " + output);
			} finally {
				quantities.close();
			}
		} finally {
			if (temporary != null) Files.deleteIfExists(temporary);
		}
	}
}
