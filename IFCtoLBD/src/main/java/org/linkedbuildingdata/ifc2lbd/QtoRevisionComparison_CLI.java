package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;

/** Standalone comparison of two previously exported QTO Turtle sidecars. */
public final class QtoRevisionComparison_CLI {
	private QtoRevisionComparison_CLI() { }

	public static void main(String[] args) throws IOException {
		if (args.length != 6) {
			System.err.println("Usage: QtoRevisionComparison_CLI <previous.ttl> <current.ttl> <model-iri> <previous-revision-iri> <current-revision-iri> <new-output.ttl>");
			System.exit(2);
		}
		run(Path.of(args[0]), Path.of(args[1]), args[2], args[3], args[4], Path.of(args[5]));
	}

	/** Writes a detached comparison graph; never replaces an existing output. */
	public static QtoRevisionComparison.Report run(Path previousPath, Path currentPath,
			String modelIri, String previousRevisionIri, String currentRevisionIri,
			Path outputPath) throws IOException {
		Path previousFile = previousPath.toAbsolutePath().normalize();
		Path currentFile = currentPath.toAbsolutePath().normalize();
		Path output = outputPath.toAbsolutePath().normalize();
		if (!Files.isRegularFile(previousFile) || !Files.isRegularFile(currentFile))
			throw new IllegalArgumentException("Both QTO sidecars must be regular files");
		if (Files.exists(output)) throw new IllegalArgumentException("Output already exists: " + output);
		Path parent = output.getParent();
		if (!Files.isDirectory(parent))
			throw new IllegalArgumentException("Output directory does not exist: " + parent);
		Model previous = ModelFactory.createDefaultModel();
		Model current = ModelFactory.createDefaultModel();
		try {
			RDFDataMgr.read(previous, previousFile.toUri().toString());
			RDFDataMgr.read(current, currentFile.toUri().toString());
			QtoRevisionComparison.Report report = QtoRevisionComparison.compare(
					previous, current, modelIri, previousRevisionIri, currentRevisionIri);
			Path temporary = Files.createTempFile(parent, ".qto-revision-", ".ttl");
			try {
				Model graph = report.toModel();
				try (var stream = Files.newOutputStream(temporary)) {
					RDFDataMgr.write(stream, graph, RDFFormat.TURTLE_PRETTY);
				} finally { graph.close(); }
				var destination = Files.newOutputStream(output,
						StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
				try (destination) { Files.copy(temporary, destination); }
				catch (IOException | RuntimeException failure) {
					Files.deleteIfExists(output);
					throw failure;
				}
			} finally {
				Files.deleteIfExists(temporary);
			}
			System.out.println("Revision changes: " + report.changes().size() + "; sidecar: " + output);
			return report;
		} finally {
			previous.close();
			current.close();
		}
	}
}
