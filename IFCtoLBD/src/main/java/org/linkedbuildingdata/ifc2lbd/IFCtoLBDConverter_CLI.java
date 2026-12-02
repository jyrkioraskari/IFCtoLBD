
package org.linkedbuildingdata.ifc2lbd;

import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.Callable;

import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.sys.JenaSystem;
import org.linkedbuildingdata.ifc2lbd.core.utils.JsonLdExport;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/*
 * 
 *  IFCtoLBD Command Line interface
 *  
 *  Copyright (c) 2023, 2024, 2025 Jyrki Oraskari (Jyrki.Oraskari@gmail.f)
 * 
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *     http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@Command(name = "IFCtoLBD_CLI", mixinStandardHelpOptions = true,
		versionProvider = IFCtoLBDConverter_CLI.ManifestVersionProvider.class)
public class IFCtoLBDConverter_CLI implements Callable<Integer> {

	/*
	 * 
	 * @param uriBase
	 * 
	 * @param target_file
	 * 
	 * @param props_level The levels described in
	 * https://github.com/w3c-lbd-cg/lbd/blob/gh-pages/presentations/props/
	 * presentation_LBDcall_20180312_final.pdf
	 */

	@Parameters(index = "0", description = "The absolute path for the IFC file that will be converted.")
	private String ifc_filename;

	@Option(names = { "-t",
			"--target_file" }, required = false, description = "he main file name for the output. If there are many, they will be sharing the same name beginning.")
	private Optional<String> target_file;

	@Option(names = { "-u",
			"--url" }, required = false, description = "The URI base for all the elemenents that will be created.")
	private Optional<String> uriBase;

	@Option(names = { "-l", "--level" }, required = false, description = "The OPM ontology complexity level")
	private Optional<Integer> props_level;

	@Option(names = { "-be",
			"--hasBuildingElements" }, arity = "0..1", fallbackValue = "true", description = "The Building Elements will be created in the output.")
	private Optional<Boolean> hasBuildingElements;

	@Option(names = {
			"--hasSeparateBuildingElementsModel" }, arity = "0..1", fallbackValue = "true", description = "The Building elements will have a separate file.")
	private Optional<Boolean> hasSeparateBuildingElementsModel;

	@Option(names = { "-p",
			"--hasBuildingElementProperties" }, arity = "0..1", fallbackValue = "true", description = "The properties will ne added into the output.")
	private Optional<Boolean> hasBuildingProperties;

	@Option(names = {
			"--hasSeparatePropertiesModel" }, arity = "0..1", fallbackValue = "true", description = "The properties will be written in a separate file.")
	private Optional<Boolean> hasSeparatePropertiesModel;

	@Option(names = { "-b", "--hasBlankNodes" }, arity = "0..1", fallbackValue = "true", description = "Blank nodes are used.")
	private Optional<Boolean> hasPropertiesBlankNodes;

	@Option(names = { "--hasGeolocation" }, arity = "0..1", fallbackValue = "true", description = "Geolocation, i.e., the latitude and longitude are added.")
	private Optional<Boolean> hasGeolocation;

	@Option(names = { "--hasGeometry" }, arity = "0..1", fallbackValue = "true", description = "The bounding boxes are generated for elements.")
	private Optional<Boolean> hasGeometry;

	@Option(names = { "--hasWKT" }, arity = "0..1", fallbackValue = "true", description = "The bounding boxes are generated as WKT.")
	private Optional<Boolean> hasBoundingBoxWKT;

	@Option(names = { "-hasWireframe",
			"--hasWireframe" }, arity = "0..1", fallbackValue = "true", description = "Export simple mesh wireframes as lbd:hasWireframe WKT literals.")
	private Optional<Boolean> hasWireframe;
	
	@Option(names = { "--ifcOWL" }, arity = "0..1", fallbackValue = "true", description = "An ifcOWL  model is created and linked.")
	private Optional<Boolean> exportIfcOWL;

	
	@Option(names = { "--hasIfc_based_elements" }, arity = "0..1", fallbackValue = "true", description = "Include IFC elements without a mapped LBD product type. Mapped building elements remain when this is false.")
	private Optional<Boolean> hasIfc_based_elements;
	
	
	@Option(names = {
			"--hasTriG" }, arity = "0..1", fallbackValue = "true", description = "TriG is a serialization format for RDF (Resource Description Framework) graphs. It is a plain text format for serializing named graphs")
	private Optional<Boolean> namedGraphs;

	@Option(names = { "--hasUnits" }, arity = "0..1", fallbackValue = "true", description = "Data units are added.")
	private Optional<Boolean> hasUnits;

	@Option(names = { "--hasHierarchicalNaming" }, arity = "0..1", fallbackValue = "true", description = "HierarchicalNaming is used.")
	private Optional<Boolean> hasHierarchicalNaming;

	@Option(names = "--naming-strategy", description = "IRI strategy: ${COMPLETION-CANDIDATES}")
	private Optional<ConversionProperties.NamingStrategy> namingStrategy;

	@Option(names = "--staging", description = "Intermediate graph store: ${COMPLETION-CANDIDATES}")
	private Optional<ConversionSession.Storage> staging;

	@Option(names = { "--hasSimpleProperties" }, arity = "0..1", fallbackValue = "true", description = "Simplified property predicates are used.")
	private Optional<Boolean> hasSimpleProperties;

	@Option(names = { "-asPropertySets", "--propertiesAsPropertySets" }, arity = "0..1", fallbackValue = "true", description = "Export properties as bSDD-typed property sets with OPM property states.")
	private Optional<Boolean> propertiesAsPropertySets;

	@Option(names = { "--selectedType" }, description = "Include the selected element type. May be repeated.")
	private Set<String> selectedTypes = new HashSet<>();

	@Option(names = { "--selectedPropertySet" }, description = "Include the selected property set. May be repeated.")
	private Set<String> selectedPropertySets = new HashSet<>();
	@Option(names = { "--property-mappings" }, description = "JSON array of property mapping rules.")
	private Optional<String> propertyMappings;

	
	@Option(names = { "--hasPerformanceBoost" }, arity = "0..1", fallbackValue = "true", description = "PerformanceBoost is used.")
	private Optional<Boolean> hasPerformanceBoost;

	@Option(names = { "--infer-geometry-interfaces", "--hasInterfaces" }, arity = "0..1", fallbackValue = "true",
			description = "Export candidate BOT interfaces inferred from bounding-box proximity.")
	private Optional<Boolean> hasInterfaces;

	@Option(names = { "--ifc-space-boundaries" }, arity = "0..1", fallbackValue = "true",
			description = "Export explicit IfcRelSpaceBoundary relationships as BOT interfaces (default: true).")
	private Optional<Boolean> ifcSpaceBoundaries;

	@Option(names = { "--ifc-zones" }, arity = "0..1", fallbackValue = "true",
			description = "Export IfcZone resources and IfcRelAssignsToGroup membership.")
	private Optional<Boolean> ifcZones;


	
	@Option(names = { "--JSON" }, arity = "0..1", fallbackValue = "true", description = "Export as JSON-LD.")
	private Optional<Boolean> exportJSON;

	@Option(names = "--jsonld-mode", defaultValue = "PLAIN", description = "JSON-LD layout when --JSON is used: ${COMPLETION-CANDIDATES}.")
	private JsonLdExport.Mode jsonLdMode;

	@Option(names = "--profile", description = "Named conversion profile (for example core, properties-opm, materials-bmo).")
	private Optional<String> profile;

	@Option(names = "--ebom-profile", description = "Versioned local E-BOM mapping profile JSON.")
	private Optional<Path> ebomProfile;

	@Option(names = "--ebom-output", description = "Write an E-BOM ZIP containing JSON, CSV, RDF and a manifest.")
	private Optional<Path> ebomOutput;

	@Option(names = "--mbom-catalogue", description = "Versioned local article catalogue JSON for draft M-BOM proposals.")
	private Optional<Path> mbomCatalogue;

	@Option(names = "--mbom-approvals", description = "Reviewed article selections JSON keyed to the E-BOM revision.")
	private Optional<Path> mbomApprovals;

	@Option(names = "--mbom-rules", description = "Project support rules JSON for installation items.")
	private Optional<Path> mbomRules;

	@Option(names = "--validate", arity = "0..1", fallbackValue = "true", description = "Run all standard SHACL validation packs.")
	private Optional<Boolean> validate;

	@Option(names = "--validation", description = "SHACL validation pack. May be repeated. Values: ${COMPLETION-CANDIDATES}")
	private Set<ValidationShapePack> validationPacks = new HashSet<>();

	@Option(names = "--model-scope", description = "Stable model identity namespace required by revision-ready profiles.")
	private Optional<String> modelScope;

	@Option(names = "--spot-revision", description = "Absolute IRI of the IFC model revision for a SPOT profile; defaults to the source SHA-256 IRI.")
	private Optional<String> spotRevision;

	@Option(names = "--spot-asset", description = "Absolute IRI of the physical asset for a SPOT profile.")
	private Optional<String> spotAsset;

	@Option(names = "--identifier-policy", defaultValue = "EXISTING", description = "Element identity policy: ${COMPLETION-CANDIDATES}.")
	private IdentifierPolicy identifierPolicy;

	@Option(names = "--project-namespace", description = "Persistent absolute project namespace required by STABLE_PROJECT identity.")
	private Optional<String> projectNamespace;

	@Option(names = "--link-mapping", description = "Conversion-scoped external-link CSV or JSON file. May be repeated.")
	private List<Path> linkMappings = new java.util.ArrayList<>();

	@Option(names = "--link-output", description = "Write the separate resolved external-link graph as Turtle.")
	private Optional<Path> linkOutput;

	@Option(names = "--link-report", description = "Write the machine-readable external-link coverage report as Turtle.")
	private Optional<Path> linkReportOutput;

	@Option(names = "--provenance-output", description = "Write the optional conversion manifest as Turtle.")
	private Optional<Path> provenanceOutput;

	@Option(names = "--geometry-artifact-format", description = "External geometry format. May be repeated: ${COMPLETION-CANDIDATES}.")
	private Set<GeometryArtifactFormat> geometryArtifactFormats = new HashSet<>();

	@Option(names = "--geometry-artifact-directory", description = "Directory for optional content-addressed geometry artifacts.")
	private Optional<Path> geometryArtifactDirectory;

	@Option(names = "--geometry-artifact-base-uri", description = "Public base IRI corresponding to --geometry-artifact-directory.")
	private Optional<URI> geometryArtifactBaseUri;

	@Option(names = "--query", description = "Run a saved SELECT, ASK, CONSTRUCT, or DESCRIBE query against the result.")
	private Optional<Path> queryFile;

	@Option(names = "--query-result", description = "Write the saved query result to this file instead of standard output.")
	private Optional<Path> queryResultFile;

	@Option(names = "--find-element", description = "Find an element by full RDF identifier or IFC GlobalId.")
	private Optional<String> findElement;

	@Option(names = "--find-type", description = "Filter focused element retrieval by full type IRI or local type name.")
	private Optional<String> findType;

	@Option(names = "--find-location", description = "Filter focused element retrieval by a spatial resource identifier.")
	private Optional<String> findLocation;

	@Option(names = "--inspect-element", description = "Inspect one element's properties, materials, relationships, links, and evidence.")
	private Optional<String> inspectElement;

	@Option(names = "--linked-records", description = "Retrieve external documents, observations, datasets, and maintenance records for one element.")
	private Optional<String> linkedRecords;

	@Option(names = "--retrieval-limit", defaultValue = "100", description = "Focused retrieval result/statement limit (1-1000).")
	private int retrievalLimit;

	@Option(names = "--retrieval-offset", defaultValue = "0", description = "Focused element or linked-record result offset.")
	private int retrievalOffset;

	@Option(names = "--retrieval-output", description = "Write focused retrieval JSON to this file instead of standard output.")
	private Optional<Path> retrievalOutput;

	@Option(names = "--list-spatial-areas", description = "List IFC spaces and zones with geometric preview counts.")
	private boolean listSpatialAreas;

	@Option(names = "--spatial-area", description = "Export a space or zone by IFC GlobalId or LBD IRI. May be repeated.")
	private List<String> spatialAreas = new java.util.ArrayList<>();

	@Option(names = "--spatial-contact-tolerance-mm", defaultValue = "1.0", description = "Contact tolerance in millimetres (default: 1).")
	private double spatialContactToleranceMm;

	@Option(names = "--spatial-format", defaultValue = "TURTLE", description = "Spatial graph format: ${COMPLETION-CANDIDATES}.")
	private SpatialGraphExporter.Format spatialFormat;

	@Option(names = "--spatial-match", description = "Include geometric match: INSIDE, TOUCHING, CROSSING. May be repeated.")
	private Set<String> spatialMatches = new HashSet<>();

	@Option(names = "--compare-to", description = "Compare the input with this earlier IFC revision. Requires --profile=revision-ready and --model-scope.")
	private Optional<Path> previousIfc;

	@Option(names = "--etim-dictionary", description = "Versioned ETIM dictionary URI used for optional bSDD cache loading.")
	private Optional<String> etimDictionary;

	@Option(names = "--classification-cache", description = "Directory containing the offline classification cache.")
	private Optional<Path> classificationCache;

	@Option(names = "--classification-cache-version", description = "Classification cache namespace/version.")
	private Optional<String> classificationCacheVersion;

	@Option(names = "--load-etim-metadata", arity = "0..1", fallbackValue = "true",
			description = "Explicitly access bSDD before conversion to cache ETIM dictionary rights metadata.")
	private Optional<Boolean> loadEtimMetadata;

	@Option(names = "--load-etim", description = "Explicitly access bSDD before conversion and cache this ETIM class code. May be repeated.")
	private Set<String> loadEtimCodes = new HashSet<>();

	@Option(names = "--load-etim-candidates", description = "Explicitly cache ETIM candidates for this IFC entity before conversion. May be repeated.")
	private Set<String> loadEtimCandidateEntities = new HashSet<>();

	@Option(names = "--suggest-etim", arity = "0..1", fallbackValue = "true",
			description = "Generate deterministic ETIM suggestions from the offline cache.")
	private Optional<Boolean> suggestEtim;

	private ClassificationResolver classificationResolver = ClassificationResolver.none();

	
	
	@Override
	public Integer call() throws Exception {
		File ifcFile = new File(ifc_filename);
		if (!ifcFile.isFile()) {
			System.err.println("Cannot read IFC file: " + ifc_filename);
			System.err.println("Resolved path: " + ifcFile.getAbsolutePath());
			System.err.println("Current working directory: " + new File(".").getCanonicalPath());
			System.err.println("Use an absolute path or run the command from the folder that contains the IFC file.");
			return 1;
		}

		String outputFile = target_file.orElseGet(() -> ifc_filename.replaceFirst("(?i)\\.(?:ifc(?:zip|xml|json)?|xml|json)$", "")
				+ (namedGraphs.orElse(false) ? ".trig" : exportJSON.orElse(false) ? ".jsonld" : ".ttl"));
		classificationResolver = prepareClassificationResolver();
		if (ebomProfile.isPresent() || ebomOutput.isPresent() || mbomCatalogue.isPresent()
				|| mbomApprovals.isPresent() || mbomRules.isPresent()) return bomWorkflow(ifcFile);
		System.out.println("Target is: " + outputFile);
		if (previousIfc.isPresent()) return compareRevisions(ifcFile, Path.of(outputFile));
		if (listSpatialAreas || !spatialAreas.isEmpty()) return spatialWorkflow(ifcFile, outputFile);
		if (geometryArtifactDirectory.isPresent() != geometryArtifactBaseUri.isPresent())
			throw new IllegalArgumentException("--geometry-artifact-directory and --geometry-artifact-base-uri must be used together");
		if (!geometryArtifactFormats.isEmpty() && geometryArtifactDirectory.isEmpty())
			throw new IllegalArgumentException("--geometry-artifact-format requires --geometry-artifact-directory and --geometry-artifact-base-uri");
		GeometryArtifactStore artifactStore = geometryArtifactDirectory.isPresent()
				? new FileSystemGeometryArtifactStore(geometryArtifactDirectory.get(), geometryArtifactBaseUri.orElseThrow())
				: NoGeometryArtifactStore.INSTANCE;
		try (ConversionSession session = new ConversionSession(staging.orElse(ConversionSession.Storage.MEMORY), artifactStore);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, uriBase.orElse("https://lbd.example.com/"),
						hasPropertiesBlankNodes.orElse(false), props_level.orElse(1))) {
			try (ConversionResult result = converter.convert(createRequest(ifcFile));
					OutputStream output = Files.newOutputStream(Path.of(outputFile))) {
				if (namedGraphs.orElse(false)) RDFDataMgr.write(output, result.getDataset(), RDFFormat.TRIG_PRETTY);
				else if (exportJSON.orElse(false)) JsonLdExport.write(output, result.getModel(), jsonLdMode);
				else writeTurtle(output, result);
				writeOptionalModel(linkOutput, result.getExternalLinkModel());
				writeOptionalModel(linkReportOutput, result.getExternalLinkReportModel());
				writeOptionalModel(provenanceOutput, result.getManifestModel());
				runSavedQuery(result.getModel());
				runFocusedRetrieval(result);
			}
		}
		return 0;
	}

	private int bomWorkflow(File ifcFile) throws Exception {
		if (ebomProfile.isEmpty() || ebomOutput.isEmpty())
			throw new IllegalArgumentException("--ebom-profile and --ebom-output are required together");
		if ((mbomApprovals.isPresent() || mbomRules.isPresent()) && mbomCatalogue.isEmpty())
			throw new IllegalArgumentException("M-BOM approvals and rules require --mbom-catalogue");
		ConversionRequest request = createRequest(ifcFile);
		request.getProperties().setHasBuildingElements(true);
		request.getProperties().setHasBuildingProperties(true);
		request.getProperties().setHasNonLBDElement(true);
		request.getProperties().setIfcZones(true);
		try (ConversionSession session = new ConversionSession(staging.orElse(ConversionSession.Storage.MEMORY));
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session,
						uriBase.orElse("https://lbd.example.com/"), hasPropertiesBlankNodes.orElse(false), props_level.orElse(1))) {
			BomProfile mapping = BomProfile.read(ebomProfile.get());
			EngineeringBom bom = converter.exportBillOfMaterials(request, mapping);
			ManufacturingBom manufacturing = mbomCatalogue.isEmpty() ? null : ManufacturingBom.enrich(bom,
					ManufacturingBom.Catalogue.read(mbomCatalogue.get()),
					mbomApprovals.isEmpty() ? null : ManufacturingBom.Approvals.read(mbomApprovals.get()),
					mbomRules.isEmpty() ? null : ManufacturingBom.Rules.read(mbomRules.get()),
					mapping.technicalTolerances(), mapping.allowedSuppliers());
			bom.writeZip(ebomOutput.get(), manufacturing);
			System.out.println("E-BOM: " + ebomOutput.get() + " (" + bom.occurrences().size()
					+ " occurrences, " + bom.rollups().size() + " roll-ups; readiness " + bom.readiness() + ")");
		}
		return 0;
	}

	private int spatialWorkflow(File ifcFile, String normalOutputFile) throws Exception {
		SpatialAreaAnalysis.Result analysis = SpatialAreaAnalysis.analyze(ifcFile.toPath(), spatialContactToleranceMm);
		ConversionRequest request = createRequest(ifcFile);
		request.getProperties().setHasBuildingElements(true);
		request.getProperties().setHasBuildingProperties(true);
		request.getProperties().setHasNonLBDElement(true);
		request.getProperties().setIfcZones(true);
		if (!spatialAreas.isEmpty()) {
			request.getProperties().setHasGeometry(hasGeometry.orElse(true) || hasWireframe.orElse(false));
			request.getProperties().setHasBoundingBoxWKT(hasBoundingBoxWKT.orElse(true));
		}
		try (ConversionSession session = new ConversionSession(staging.orElse(ConversionSession.Storage.MEMORY));
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session,
						uriBase.orElse("https://lbd.example.com/"), hasPropertiesBlankNodes.orElse(false), props_level.orElse(1));
				ConversionResult result = converter.convert(request)) {
			var mapped = converter.mappedSpatialResourcesByGlobalId();
			analysis = SpatialAreaAnalysis.withMappedElements(analysis, mapped);
			if (listSpatialAreas) {
				for (SpatialAreaAnalysis.Area area : analysis.areas()) {
					String iri = mapped.getOrDefault(area.id(), List.of()).stream().map(r -> r.getURI())
							.findFirst().orElse("unmapped");
					var counts = area.matches().stream().collect(java.util.stream.Collectors.groupingBy(
							SpatialAreaAnalysis.Match::status, java.util.stream.Collectors.counting()));
					System.out.println(area.id() + "\t" + area.kind() + "\t" + area.name() + "\t" + iri
							+ "\tinside=" + counts.getOrDefault("INSIDE", 0L)
								+ " touching=" + counts.getOrDefault("TOUCHING", 0L)
								+ " crossing=" + counts.getOrDefault("CROSSING", 0L)
								+ " unassessed=" + counts.getOrDefault("UNASSESSED", 0L)
								+ (area.diagnostics().isEmpty() ? "" : " incomplete=" + String.join("; ", area.diagnostics())));
				}
			}
			if (!spatialAreas.isEmpty()) {
				String extension = spatialFormat == SpatialGraphExporter.Format.TRIG ? ".trig"
						: spatialAreas.size() == 1 ? ".ttl" : ".zip";
				Path target = target_file.map(Path::of).orElseGet(() -> Path.of(
						normalOutputFile.replaceFirst("(?i)\\.(ttl|trig|zip)$", "") + extension));
				var delivered = SpatialGraphExporter.export(result, mapped, analysis, spatialAreas,
						spatialMatches.isEmpty() ? SpatialGraphExporter.DEFAULT_MATCHES : spatialMatches,
						spatialFormat, target);
				System.out.println("Spatial export: " + delivered.path() + " (" + delivered.graphCount()
						+ " area graphs); incomplete areas: " + delivered.incompleteAreaIds());
			}
		}
		return 0;
	}

	static void writeTurtle(OutputStream output, ConversionResult result) {
		// RDFDataMgr does not reliably enumerate every member of Jena's nested lazy
		// union used by ConversionResult. Materialize only at this serialization
		// boundary so Turtle retains the general, product and property statements.
		Model model = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		try {
			model.add(result.getGeneralModel());
			model.add(result.getProductModel());
			model.add(result.getPropertyModel());
			RDFDataMgr.write(output, model, RDFFormat.TURTLE_PRETTY);
		} finally {
			model.close();
		}
	}

	private ConversionRequest createRequest(File file) {
		ConversionRequest request = profile.isPresent()
				? new ConversionRequest(file.getAbsolutePath(), ConversionProfiles.named(profile.get()))
				: new ConversionRequest(file.getAbsolutePath(), legacyProperties());
		applyTopologyOptions(request.getProperties());
		hasUnits.ifPresent(request.getProperties()::setHasUnits);
		request = request.withSelectedTypes(selectedTypes).withSelectedPropertySets(selectedPropertySets);
		if (modelScope.isPresent()) request = request.withModelScope(modelScope.get());
		if (spotRevision.isPresent() || spotAsset.isPresent()) {
			if (profile.isEmpty() || !ConversionProfiles.named(profile.get()).modules().contains(BuiltInConversionModule.SPOT))
				throw new IllegalArgumentException("--spot-revision and --spot-asset require a SPOT profile");
			if (spotRevision.isPresent()) request = request.withSpotModelRevisionIri(spotRevision.get());
			if (spotAsset.isPresent()) request = request.withSpotAssetIri(spotAsset.get());
		}
		if (identifierPolicy == IdentifierPolicy.STABLE_PROJECT) request = request.withStableProjectIdentity(
				projectNamespace.orElseThrow(() -> new IllegalArgumentException(
						"--project-namespace is required with --identifier-policy=STABLE_PROJECT")));
		else if (projectNamespace.isPresent()) throw new IllegalArgumentException(
				"--project-namespace requires --identifier-policy=STABLE_PROJECT");
		if (!linkMappings.isEmpty()) request = request.withExternalLinkMappings(linkMappings.toArray(Path[]::new));
		if (!geometryArtifactFormats.isEmpty()) request = request.withGeometryArtifactFormats(
				geometryArtifactFormats.toArray(GeometryArtifactFormat[]::new));
		if (validate.orElse(false)) request = request.withStandardValidation();
		else if (!validationPacks.isEmpty())
			request = request.withValidation(validationPacks.toArray(ValidationShapePack[]::new));
		if (classificationResolver != ClassificationResolver.none())
			request = request.withClassificationResolver(classificationResolver);
		if (suggestEtim.orElse(false)) request = request.withEtimClassificationSuggestions();
		return request;
	}

	private static void writeOptionalModel(Optional<Path> destination, Model model) throws Exception {
		if (destination.isEmpty()) return;
		try (OutputStream output = Files.newOutputStream(destination.get())) {
			RDFDataMgr.write(output, model, RDFFormat.TURTLE_PRETTY);
		}
	}

	private void runFocusedRetrieval(ConversionResult result) throws Exception {
		boolean find = findElement.isPresent() || findType.isPresent() || findLocation.isPresent();
		int tasks = (find ? 1 : 0) + (inspectElement.isPresent() ? 1 : 0) + (linkedRecords.isPresent() ? 1 : 0);
		if (tasks == 0) return;
		if (tasks > 1) throw new IllegalArgumentException(
				"Use one focused retrieval task at a time: find criteria, --inspect-element, or --linked-records");
		GraphRetrievalService service = new GraphRetrievalService(result.getModel(), result.getExternalLinkModel(),
				result.getManifestModel(), result.getExternalLinkReportModel());
		GraphRetrievalService.Result retrieval;
		if (inspectElement.isPresent()) retrieval = service.inspectElement(inspectElement.get(), retrievalLimit);
		else if (linkedRecords.isPresent()) retrieval = service.linkedRecords(linkedRecords.get(), retrievalOffset, retrievalLimit);
		else retrieval = service.findElements(new GraphRetrievalService.ElementQuery(findElement.orElse(null),
				findType.orElse(null), findLocation.orElse(null)), retrievalOffset, retrievalLimit);
		String json = new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(retrieval);
		if (retrievalOutput.isPresent()) Files.writeString(retrievalOutput.get(), json + System.lineSeparator(),
				StandardCharsets.UTF_8);
		else System.out.println(json);
	}

	private ClassificationResolver prepareClassificationResolver() {
		boolean refresh = loadEtimMetadata.orElse(false) || !loadEtimCodes.isEmpty()
				|| !loadEtimCandidateEntities.isEmpty();
		boolean configured = refresh || etimDictionary.isPresent() || classificationCache.isPresent()
				|| classificationCacheVersion.isPresent() || suggestEtim.orElse(false);
		if (!configured) return ClassificationResolver.none();
		if (etimDictionary.isEmpty())
			throw new IllegalArgumentException("ETIM cache options require --etim-dictionary");
		Path directory = classificationCache.orElse(Path.of(".ifctolbd", "classification-cache"));
		String edition = BsddClassificationResolver.dictionaryEdition(etimDictionary.get());
		String cacheVersion = classificationCacheVersion.orElse("bsdd-etim-" + (edition == null ? "unspecified" : edition));
		if (refresh) {
			var online = new EtimClassificationResolver(etimDictionary.get());
			var loader = new VersionedClassificationResolverCache(directory, cacheVersion, online);
			if (loadEtimMetadata.orElse(false)) loader.refreshDictionary("ETIM");
			for (String code : new java.util.TreeSet<>(loadEtimCodes)) {
				String classUri = etimDictionary.get().replaceFirst("/+$", "") + "/class/" + code;
				if (loader.refresh(new ClassificationResolver.Request("ETIM", edition, code, null, classUri)).isEmpty())
					throw new IllegalArgumentException("bSDD did not resolve ETIM class " + code);
			}
			for (String entity : new java.util.TreeSet<>(loadEtimCandidateEntities))
				loader.refreshCandidates(new ClassificationResolver.CandidateRequest("ETIM", entity));
		}
		// Construct the resolver used by conversion without a registry client.
		return new VersionedClassificationResolverCache(directory, cacheVersion);
	}

	private int compareRevisions(File currentIfc, Path outputFile) throws Exception {
		boolean stableProject = identifierPolicy == IdentifierPolicy.STABLE_PROJECT && projectNamespace.isPresent();
		if (profile.isEmpty() || !"revision-ready".equalsIgnoreCase(profile.get())
				|| (!stableProject && modelScope.isEmpty())) {
			throw new IllegalArgumentException("--compare-to requires --profile=revision-ready and either "
					+ "--model-scope or STABLE_PROJECT with --project-namespace");
		}
		File previous = previousIfc.orElseThrow().toFile();
		if (!previous.isFile()) throw new IllegalArgumentException("Cannot read earlier IFC file: " + previous);
		try (ConversionSession oldSession = new ConversionSession(staging.orElse(ConversionSession.Storage.MEMORY));
				ConversionSession newSession = new ConversionSession(staging.orElse(ConversionSession.Storage.MEMORY));
				IFCtoLBDConverter oldConverter = new IFCtoLBDConverter(oldSession,
						uriBase.orElse("https://lbd.example.com/"), hasPropertiesBlankNodes.orElse(false), props_level.orElse(1));
				IFCtoLBDConverter newConverter = new IFCtoLBDConverter(newSession,
						uriBase.orElse("https://lbd.example.com/"), hasPropertiesBlankNodes.orElse(false), props_level.orElse(1));
				ConversionResult oldResult = oldConverter.convert(createRequest(previous));
				ConversionResult newResult = newConverter.convert(createRequest(currentIfc));
				ConversionDiff diff = new RevisionComparator().compare(oldResult, newResult);
				OutputStream output = Files.newOutputStream(outputFile)) {
			RDFDataMgr.write(output, diff.getChangeModel(), RDFFormat.TURTLE_PRETTY);
			runSavedQuery(diff.getChangeModel());
			System.out.println("Revision comparison: " + diff.getAddedCount() + " added and "
					+ diff.getRemovedCount() + " removed statements; " + diff.getRetainedGlobalIdCount()
					+ " retained, " + diff.getAddedGlobalIdCount() + " added, and "
					+ diff.getRemovedGlobalIdCount() + " removed GlobalIds; "
					+ diff.getOrphanedLinkCount() + " links target missing elements.");
		}
		return 0;
	}

	private void runSavedQuery(Model model) throws Exception {
		if (queryFile.isEmpty()) return;
		String queryText = Files.readString(queryFile.get(), StandardCharsets.UTF_8);
		Query query = QueryFactory.create(queryText);
		String result;
		try (QueryExecution execution = QueryExecutionFactory.create(query, model)) {
			if (query.isSelectType()) result = ResultSetFormatter.asText(execution.execSelect());
			else if (query.isAskType()) result = "ASK result: " + execution.execAsk() + System.lineSeparator();
			else if (query.isConstructType()) result = modelText(execution.execConstruct());
			else if (query.isDescribeType()) result = modelText(execution.execDescribe());
			else throw new IllegalArgumentException("Unsupported saved query type");
		}
		if (queryResultFile.isPresent()) Files.writeString(queryResultFile.get(), result, StandardCharsets.UTF_8);
		else System.out.print(result);
	}

	private static String modelText(Model model) {
		try (java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
			RDFDataMgr.write(output, model, RDFFormat.TURTLE_PRETTY);
			return output.toString(StandardCharsets.UTF_8);
		} catch (java.io.IOException impossible) {
			throw new IllegalStateException(impossible);
		} finally {
			model.close();
		}
	}

	private ConversionProperties legacyProperties() {
		ConversionProperties properties = new ConversionProperties();
		properties.setHasBuildingElements(hasBuildingElements.orElse(false));
		properties.setHasSeparateBuildingElementsModel(hasSeparateBuildingElementsModel.orElse(false));
		properties.setHasBuildingProperties(hasBuildingProperties.orElse(false));
		properties.setHasSeparatePropertiesModel(hasSeparatePropertiesModel.orElse(false));
		properties.setHasGeolocation(hasGeolocation.orElse(false));
		boolean wireframe = hasWireframe.orElse(false);
		properties.setHasGeometry(hasGeometry.orElse(false) || wireframe);
		properties.setExportIfcOWL(exportIfcOWL.orElse(false));
		properties.setHasUnits(hasUnits.orElse(false));
		properties.setHasBoundingBoxWKT(hasBoundingBoxWKT.orElse(false));
		properties.setHasWireframe(wireframe);
		properties.setHasHierarchicalNaming(hasHierarchicalNaming.orElse(false));
		if (namingStrategy.isPresent()) properties.setNamingStrategy(namingStrategy.get());
		properties.setHasPerformanceBoost(hasPerformanceBoost.orElse(false));
		properties.setHasNonLBDElement(hasIfc_based_elements.orElse(false));
		applyTopologyOptions(properties);
		if (propertiesAsPropertySets.orElse(false)) properties.setPropertyMode(ConversionProperties.PropertyMode.OPM);
		else if (hasSimpleProperties.orElse(false)) properties.setPropertyMode(ConversionProperties.PropertyMode.SIMPLE);
		propertyMappings.ifPresent(json -> {
			try { properties.setPropertyMappings(new ObjectMapper().readValue(json, new TypeReference<List<PropertyMappingRule>>() {})); }
			catch (Exception e) { throw new IllegalArgumentException("Invalid --property-mappings JSON", e); }
		});
		return properties;
	}

	private void applyTopologyOptions(ConversionProperties properties) {
		hasInterfaces.ifPresent(properties::setGeometryInferredInterfaces);
		ifcSpaceBoundaries.ifPresent(properties::setIfcSpaceBoundaries);
		ifcZones.ifPresent(properties::setIfcZones);
	}

	public static void main(String[] args) {
		JenaSystem.init();
		IFCtoLBDConverter_CLI cli = new IFCtoLBDConverter_CLI();
		int exitCode = new CommandLine(cli).execute(args);
		System.exit(exitCode);
	}

	public static final class ManifestVersionProvider implements CommandLine.IVersionProvider {
		@Override public String[] getVersion() {
			String version = IFCtoLBDConverter.class.getPackage().getImplementationVersion();
			return new String[] { version == null || version.isBlank() ? "development build" : version };
		}
	}

}
