
package org.linkedbuildingdata.ifc2lbd;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.sys.JenaSystem;
import org.linkedbuildingdata.ifc2lbd.application_messaging.events.IFCtoLBD_SystemErrorEvent;
import org.linkedbuildingdata.ifc2lbd.application_messaging.events.IFCtoLBD_SystemStatusEvent;
import org.linkedbuildingdata.ifc2lbd.core.IFCtoLBDConverterCore;
import org.linkedbuildingdata.ifc2lbd.core.utils.FileUtils;
import org.linkedbuildingdata.ifc2lbd.core.utils.IfcOWLUtils;
import org.linkedbuildingdata.ifc2lbd.namespace.IfcOWL;

import be.ugent.IfcSpfReader;
import de.rwth_aachen.dc.lbd.IFCGeometry;

/*
 *  Copyright (c) 2017,2018,2019, 2020, 2024 Jyrki Oraskari (Jyrki.Oraskari@gmail.f)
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

// The Class diagram source code:
/*
 * @startuml doc-graphs/IFCtoLBDConverter_class_diagram.png class
 * IFCtoLBDConverter { Model ifcowl_model String uriBase IfcOWLNameSpace ifcOWL
 * Map<String, List<Resource>> ifcowl_product_map
 * 
 * Model readAndConvertIFC(String ifc_file, String uriBase) void
 * readInOntologies(String ifc_file) void createIfcLBDProductMapping() void
 * addNamespaces(String uriBase, int props_level, boolean hasBuildingElements,
 * boolean hasBuildingProperties) void handlePropertySetData(int props_level,
 * boolean hasPropertiesBlankNodes) void conversion(String target_file, boolean
 * hasBuildingElements, boolean hasSeparateBuildingElementsModel, boolean
 * hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean
 * hasGeolocation) } IFCtoLBDConverter - IfcOWLUtils: use > IFCtoLBDConverter -
 * RDFUtils: use > IFCtoLBDConverter - FileUtils: use > IFCtoLBDConverter o--
 * PropertySet IfcOWLUtils .. RDFStep IfcOWLUtils .. InvRDFStep
 * 
 * @enduml
 */

public class IFCtoLBDConverter extends IFCtoLBDConverterCore implements AutoCloseable {
	private volatile ConversionTimings lastTimings;
	public static final String DEFAULT_BASE_URI = "https://dot.dc.rwth-aachen.de/IFCtoLBDset#";
	private static final String SUPPORTED_SCHEMA_MESSAGE =
			"IFC2X3_FINAL, IFC2X3_TC1, IFC4_ADD1, IFC4_ADD2, IFC4, IFC4x1, IFC4x3_RC1";

	private int ios = 0;
	private String lastReadInPhaseSignature;
	private boolean readInPhaseReusable = false;
	private boolean exportIfcSpaceBoundaries = true;
	private boolean exportIfcZones = false;
	private boolean exportMaterialsBmo = false;

	/** Configures the optional identity wrapper for the next legacy/desktop conversion phase. */
	public void setIdentifierPolicy(IdentifierPolicy policy, String projectNamespace) {
		Objects.requireNonNull(policy, "policy");
		setUriPolicy(policy == IdentifierPolicy.STABLE_PROJECT
				? new StableProjectUriPolicy(projectNamespace) : LegacyUriPolicy.INSTANCE);
	}

	/** Resolves a mapping against the currently converted model and writes separate link/report graphs. */
	public void exportExternalLinks(java.nio.file.Path mapping, java.nio.file.Path linkOutput,
			java.nio.file.Path reportOutput) {
		ExternalLinkProcessor.Result result = ExternalLinkProcessor.process(List.of(mapping), resourcesByGlobalId());
		try (java.io.OutputStream links = java.nio.file.Files.newOutputStream(linkOutput);
				java.io.OutputStream report = java.nio.file.Files.newOutputStream(reportOutput)) {
			RDFDataMgr.write(links, result.links(), RDFFormat.TURTLE_PRETTY);
			RDFDataMgr.write(report, result.report(), RDFFormat.TURTLE_PRETTY);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException("Could not write external-link output", e);
		}
	}

	@Override
	protected boolean exportsIfcSpaceBoundaries() {
		return exportIfcSpaceBoundaries;
	}
	private final ExecutorService geometryExecutor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "ifctolbd-geometry");
		thread.setDaemon(true);
		return thread;
	});

	/**
	 * IFCtoLBD constructor The construction method for the converter process. This
	 * does the whole process.
	 * 
	 * @param ifc_filename                     The absolute path for the IFC file
	 *                                         that will be converted
	 * @param uriBase                          The URI base for all the elements
	 *                                         that will be created
	 * @param target_file                      The main file name for the output. If
	 *                                         there are many, they will be sharing
	 *                                         the same beginning
	 * @param props_level                      The levels described in
	 *                                         https://github.com/w3c-lbd-cg/lbd/blob/gh-pages/presentations/props/presentation_LBDcall_20180312_final.pdf
	 * @param hasBuildingElements              The Building Elements will be created
	 *                                         in the output
	 * @param hasSeparateBuildingElementsModel The Building elements will have a
	 *                                         separate file
	 * @param hasBuildingProperties            The properties will be added into the
	 *                                         output
	 * @param hasSeparatePropertiesModel       The properties will be written in a
	 *                                         separate file
	 * @param hasPropertiesBlankNodes          Blank nodes are used
	 * @param hasGeolocation                   Geolocation, i.e., the latitude and
	 *                                         longitude are added.
	 */

	public IFCtoLBDConverter(String ifc_filename, String uriBase, String target_file, int props_level,
			boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties,
			boolean hasSeparatePropertiesModel, boolean hasPropertiesBlankNodes, boolean hasGeolocation) {
		super();
		this.hasPropertiesBlankNodes = hasPropertiesBlankNodes;
		this.props_level = props_level;
		String uri = normalizeBaseUri(uriBase);
		this.uriBase = Optional.of(uri);
		initialise();

		convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, true, false, false);
	}

	/**
	 * IFCtoLBD constructor: Geometry selection version
	 * 
	 * @param ifc_filename                     The absolute path for the IFC file
	 *                                         that will be converted
	 * @param uriBase                          The URI base for all the elements
	 *                                         that will be created
	 * @param target_file                      The main file name for the output. If
	 *                                         there are many, they will be sharing
	 *                                         the same beginning
	 * @param props_level                      The levels described in
	 *                                         https://github.com/w3c-lbd-cg/lbd/blob/gh-pages/presentations/props/presentation_LBDcall_20180312_final.pdf
	 * @param hasBuildingElements              The Building Elements will be created
	 *                                         in the output
	 * @param hasSeparateBuildingElementsModel The Building elements will have a
	 *                                         separate file
	 * @param hasBuildingProperties            The properties will be added into the
	 *                                         output
	 * @param hasSeparatePropertiesModel       The properties will be written in a
	 *                                         separate file
	 * @param hasPropertiesBlankNodes          Blank nodes are used
	 * @param hasGeolocation                   Geolocation, i.e., the latitude and
	 *                                         longitude are added.
	 * @param hasGeometry                      If bounding boxes are created for
	 *                                         elements.
	 */
	public IFCtoLBDConverter(String ifc_filename, String uriBase, String target_file, int props_level,
			boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties,
			boolean hasSeparatePropertiesModel, boolean hasPropertiesBlankNodes, boolean hasGeolocation,
			boolean hasGeometry) {
		super();
		this.hasPropertiesBlankNodes = hasPropertiesBlankNodes;
		this.props_level = props_level;
		String uri = normalizeBaseUri(uriBase);
		this.uriBase = Optional.of(uri);
		initialise();

		convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, false, false);
	}

	/**
	 * IFCtoLBD constructor
	 * 
	 * @param uriBase     The URI base for all the elements that will be created
	 * @param props_level The levels described in
	 *                    https://github.com/w3c-lbd-cg/lbd/blob/gh-pages/presentations/props/presentation_LBDcall_20180312_final.pdf
	 * 
	 */
	public IFCtoLBDConverter(String uriBase, Integer... props_level) {
		super();
		configure(uriBase, true, props_level);
	}

	/**
	 * Creates a converter backed by an explicitly managed conversion session.
	 */
	public IFCtoLBDConverter(ConversionSession session, String uriBase, Integer... props_level) {
		super(session);
		configure(uriBase, true, props_level);
	}

	public IFCtoLBDConverter(ConversionSession session, String uriBase, boolean hasPropertiesBlankNodes,
			Integer... props_level) {
		super(session);
		configure(uriBase, hasPropertiesBlankNodes, props_level);
	}

	/** Creates a converter that owns a session configured for external geometry artifacts. */
	public IFCtoLBDConverter(GeometryArtifactStore artifactStore, String uriBase,
			boolean hasPropertiesBlankNodes, Integer... propsLevel) {
		super(new ConversionSession(Objects.requireNonNull(artifactStore, "artifactStore")), true);
		configure(uriBase, hasPropertiesBlankNodes, propsLevel);
	}

	private void configure(String uriBase, boolean propertiesBlankNodes, Integer... propsLevel) {
		if (propsLevel.length > 0)
			this.props_level = propsLevel[0];
		else
			this.props_level = 1;
		this.hasPropertiesBlankNodes = propertiesBlankNodes;

		String uri = normalizeBaseUri(uriBase);
		this.uriBase = Optional.of(uri);
		initialise();
	}

	/**
	 * IFCtoLBD constructor
	 * 
	 * @param uriBase                 The URI base for all the elements that will be
	 *                                created
	 * @param hasPropertiesBlankNodes Blank nodes are used
	 * 
	 * @param props_level             The levels described in
	 *                                https://github.com/w3c-lbd-cg/lbd/blob/gh-pages/presentations/props/presentation_LBDcall_20180312_final.pdf
	 *                                longitude are added.
	 * 
	 */
	public IFCtoLBDConverter(String uriBase, boolean hasPropertiesBlankNodes, Integer... props_level) {
		super();
		if (props_level.length > 0) {
			this.props_level = props_level[0];
		} else
			this.props_level = 1;
		this.hasPropertiesBlankNodes = hasPropertiesBlankNodes;

		String uri = normalizeBaseUri(uriBase);
		this.uriBase = Optional.of(uri);
		initialise();
	}

	private static String normalizeBaseUri(String uriBase) {
		String uri = uriBase == null ? "" : uriBase.trim();
		if (uri.isEmpty()) {
			return DEFAULT_BASE_URI;
		}
		return uri.endsWith("#") || uri.endsWith("/") ? uri : uri + "#";
	}

	/**
	 * Convert an IFC STEP file into LBD
	 * 
	 * @param ifc_filename The absolute path for the IFC file that will be converted
	 * @param target_file  The main file name for the output. If there are many,
	 *                     they will be sharing
	 * @return The model as a Jena-model
	 */
	public Model convert(String ifc_filename, String target_file) {

		boolean hasBuildingElements = true;
		boolean hasSeparateBuildingElementsModel = false;
		boolean hasBuildingProperties = true;
		boolean hasSeparatePropertiesModel = false;
		boolean hasGeolocation = true;
		boolean hasGeometry = false;
		boolean exportIfcOWL = false;
		boolean hasUnits = false;

		convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits);
		return this.lbd_general_output_model;
	}

	/**
	 * Convert an IFC STEP file into LBD
	 * 
	 * @param ifc_filename The absolute path for the IFC file that will be converted
	 * @return The model as a Jena-model
	 */
	public Model convert(String ifc_filename) {

		boolean hasBuildingElements = true;
		boolean hasSeparateBuildingElementsModel = false;
		boolean hasBuildingProperties = true;
		boolean hasSeparatePropertiesModel = false;
		boolean hasGeolocation = false;
		boolean hasGeometry = false;
		boolean exportIfcOWL = true;
		boolean hasUnits = false;

		convert(ifc_filename, null, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits);
		return this.lbd_general_output_model;
	}

	/**
	 * Convert an IFC STEP file into LBD
	 * 
	 * @param ifc_filename The absolute path for the IFC file that will be converted
	 * @param props        conversion properties
	 * @return The model as a Jena-model
	 */
	public Model convert(String ifc_filename, ConversionProperties props) {
		Objects.requireNonNull(props, "props");
		if (props.hasStableIdentity())
			throw new IllegalArgumentException("modelScope is required when stable identity is enabled; use ConversionRequest.withModelScope or a scoped convert overload");
		return convert(ifc_filename, props, conversionSession.getUriPolicy());
	}

	/** Convert with an explicit persistent model scope. */
	public Model convert(String ifcFilename, ConversionProperties props, String modelScope) {
		Objects.requireNonNull(props, "props");
		if (!props.hasStableIdentity())
			throw new IllegalArgumentException("modelScope is only applicable when stable identity is enabled");
		return convert(ifcFilename, props, new StableGuidUriPolicy(modelScope));
	}

	private Model convert(String ifc_filename, ConversionProperties props, UriPolicy uriPolicy) {
		setUriPolicy(uriPolicy);
		setHasSimplified_properties(props.getPropertyMode() == ConversionProperties.PropertyMode.SIMPLE);
		setPropertiesAsPropertySets(props.getPropertyMode() == ConversionProperties.PropertyMode.OPM);
		setGeometryArtifactsEnabled(props.hasGeometryArtifacts());
		setGeometryArtifactFormats(props.getGeometryArtifactFormats());
		this.exportIfcSpaceBoundaries = props.hasIfcSpaceBoundaries();
		this.exportIfcZones = props.hasIfcZones();

		boolean hasBuildingElements = props.isHasBuildingElements();
		boolean hasSeparateBuildingElementsModel = props.isHasSeparateBuildingElementsModel();
		boolean hasBuildingProperties = props.isHasBuildingProperties();
		boolean hasSeparatePropertiesModel = props.isHasSeparatePropertiesModel();
		boolean hasGeolocation = props.isHasGeolocation();
		boolean hasGeometry = props.isHasGeometry();
		boolean exportIfcOWL = props.isExportIfcOWL();
		boolean hasUnits = props.isHasUnits();
		boolean hasBoundingBoxWKT = props.hasBoundingBoxWKT();
		boolean hasHierarchicalNaming = props.hasHierarchicalNaming();
		boolean hasPerformanceBoost = props.hasPerformanceBoost();
		boolean hasInterfaces = props.hasGeometryInferredInterfaces();
		boolean hasWireframe = props.hasWireframe();

		this.hasNonLBDElement = props.hasNonLBDElement();

		// Cannot ne used if ifcOWL is exported
		if (hasPerformanceBoost && exportIfcOWL)
			hasPerformanceBoost = !hasPerformanceBoost;

		convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasPerformanceBoost,
				hasBoundingBoxWKT, hasHierarchicalNaming, hasInterfaces, hasWireframe);
		return this.lbd_general_output_model;
	}

	@Override
	protected void mapAdditionalIfcStructures(Model ifcModel) {
		if (!exportIfcSpaceBoundaries && !exportIfcZones && !exportMaterialsBmo) return;
		if (exportIfcSpaceBoundaries)
			IfcSpaceBoundaryStage.map(ifcModel, this.ifcOWL, this.lbd_general_output_model,
					this.lbdResourceByIfcResource, this::mapIfcResource, this::mapIfcMetadata);
		if (exportIfcZones)
			IfcZoneStage.map(ifcModel, this.ifcOWL, this.lbd_general_output_model,
					this.lbdResourceByIfcResource, this::mapIfcResource, this::mapIfcMetadata);
		if (exportMaterialsBmo) {
			ConversionContext context = new ConversionContext(
					new ConversionRequest("desktop-materials.ifc", ConversionProfiles.MATERIALS_BMO));
			context.attachMappedData(ifcModel, this.ifcOWL, this.lbd_general_output_model,
					this.lbd_product_output_model, this.lbd_property_output_model,
					this.lbdResourceByIfcResource, this::mapIfcResource);
			ConversionProfiles.MATERIALS_BMO_MODULE.map(context);
		}
	}

	/** Enables BMO material mapping in the reusable legacy/desktop conversion phase. */
	public void setMaterialsBmoEnabled(boolean enabled) {
		this.exportMaterialsBmo = enabled;
	}

	/** Convert using a named, immutable module profile. */
	public Model convert(String ifcFilename, ConversionProfile profile) {
		return convert(ifcFilename, Objects.requireNonNull(profile, "profile").toConversionProperties());
	}

	/** Convert a named profile with an explicit persistent model scope. */
	public Model convert(String ifcFilename, ConversionProfile profile, String modelScope) {
		return convert(ifcFilename, Objects.requireNonNull(profile, "profile").toConversionProperties(), modelScope);
	}

	/**
	 * Converts a request and returns an output snapshot independent of this
	 * converter's mutable models.
	 */
	public ConversionResult convert(ConversionRequest request) {
		long totalStarted = System.nanoTime();
		Objects.requireNonNull(request, "request");
		this.target_file = request.getTargetFile().orElse(null);
		List<ConversionModule> modules = request.getProfile().map(ConversionProfile::modules).orElse(List.of());
		ConversionContext context = new ConversionContext(request);
		modules.forEach(module -> module.configure(context));
		setOntologyLoading(request.getProfile().isEmpty() || context.usesProductOntologies());
		setSelected_types(request.getSelectedTypes());
		setSelected_psets(request.getSelectedPropertySets());
		setProperty_replace_map(request.getPropertyReplacements());
		setPropertyMappings(request.getProperties().getPropertyMappings());
		UriPolicy uriPolicy;
		if (request.getIdentifierPolicy() == IdentifierPolicy.STABLE_PROJECT) {
			uriPolicy = new StableProjectUriPolicy(request.getProjectNamespace().orElseThrow(() ->
					new IllegalArgumentException("projectNamespace is required for STABLE_PROJECT identity")));
		} else if (request.getProperties().hasStableIdentity()) {
			String modelScope = request.getModelScope().orElseThrow(() -> new IllegalArgumentException(
					"modelScope is required when stable identity is enabled"));
			uriPolicy = new StableGuidUriPolicy(modelScope);
		} else {
			uriPolicy = conversionSession.getUriPolicy();
		}
		long phaseStarted = System.nanoTime();
		Model model = convert(request.getIfcFilename(), request.getProperties(), uriPolicy);
		long coreMillis = elapsedMillis(phaseStarted);
		if (model == null) {
			throw new IllegalStateException("IFC conversion failed for " + request.getIfcFilename());
		}
		phaseStarted = System.nanoTime();
		var stagingDataset = getStagingDataset();
		stagingDataset.begin(org.apache.jena.query.ReadWrite.READ);
		try {
			context.attachMappedData(stagingDataset.getDefaultModel(), this.ifcOWL, this.lbd_general_output_model,
					this.lbd_product_output_model, this.lbd_property_output_model, this.lbdResourceByIfcResource,
					this::mapIfcResource);
			modules.forEach(module -> module.map(context));
			modules.forEach(module -> module.enrich(context));
			modules.forEach(module -> module.validate(context));
		} finally {
			stagingDataset.end();
		}
		long modulesMillis = elapsedMillis(phaseStarted);
		ExternalLinkProcessor.Result externalLinks = ExternalLinkProcessor.process(
				request.getExternalLinkMappings(), resourcesByGlobalId());
		phaseStarted = System.nanoTime();
		ValidationStage.Result validation = ValidationStage.validate(request, context.validationResources(),
				this.lbd_general_output_model,
				this.lbd_product_output_model, this.lbd_property_output_model, context.diagnosticsModel());
		long validationMillis = elapsedMillis(phaseStarted);
		phaseStarted = System.nanoTime();
		SemanticOutputAudit.Result audit = SemanticOutputAudit.audit(this.lbd_general_output_model,
				this.lbd_product_output_model, this.lbd_property_output_model);
		long auditMillis = elapsedMillis(phaseStarted);
		phaseStarted = System.nanoTime();
		ConversionManifest.Created manifest = ConversionManifest.create(request, conversionSession.now(), validation, audit, getUriPolicy(),
				conversionSession.getGeometryProvider(), conversionSession.getGeometryArtifactStore(),
				getGeometryArtifacts(), uriBase.orElse(""), context.usesProductOntologies());
		if (request.getProfile().map(ConversionProfile::id).filter("evidence"::equals).isPresent()) {
			Model traceability = EvidenceTraceabilityStage.create(Path.of(request.getIfcFilename()), this.ifcOWL,
					this.lbdResourceByIfcResource);
			try {
				manifest.model().add(traceability);
			} finally {
				traceability.close();
			}
		}
		Model validationAndAudit = org.apache.jena.rdf.model.ModelFactory.createDefaultModel()
				.add(validation.report()).add(audit.report()).add(context.diagnosticsModel());
		// Legacy output builds a materialized union in the general graph. Structured
		// results keep each statement in exactly one physical graph.
		this.lbd_general_output_model.remove(this.lbd_product_output_model);
		this.lbd_general_output_model.remove(this.lbd_property_output_model);
		Model identityReport = getUriPolicy() instanceof StableProjectUriPolicy stable
				? stable.report() : org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		if (request.getValidationShapePacks().contains(ValidationShapePack.TRACEABILITY)) {
			Model traceData = org.apache.jena.rdf.model.ModelFactory.createDefaultModel()
					.add(this.lbd_general_output_model).add(this.lbd_product_output_model)
					.add(this.lbd_property_output_model).add(manifest.model()).add(externalLinks.links())
					.add(externalLinks.report()).add(identityReport);
			try {
				ValidationStage.Result traceValidation = ValidationStage.validateResources(
						List.of(ValidationShapePack.TRACEABILITY.resource()), traceData);
				validationAndAudit.add(traceValidation.report());
				String finalStatus = "violations".equals(validation.status()) || "violations".equals(traceValidation.status())
						? "violations" : "conforms";
				manifest.model().listResourcesWithProperty(org.apache.jena.vocabulary.RDF.type,
						manifest.model().createResource(ConversionManifest.NS + "Conversion")).forEachRemaining(conversion ->
						conversion.removeAll(manifest.model().createProperty(ConversionManifest.NS + "validationStatus"))
								.addLiteral(manifest.model().createProperty(ConversionManifest.NS + "validationStatus"), finalStatus));
				traceValidation.report().close();
			} finally {
				traceData.close();
			}
		}
		ConversionResult result = ConversionResult.of(this.lbd_general_output_model, this.lbd_product_output_model,
				this.lbd_property_output_model, manifest.model(), validationAndAudit, externalLinks.links(),
				externalLinks.report(), identityReport, manifest.graphNames());
		lastTimings = new ConversionTimings(coreMillis, modulesMillis, validationMillis, auditMillis,
				elapsedMillis(phaseStarted), elapsedMillis(totalStarted));
		return result;
	}

	/**
	 * Converts normally and returns a detached, opt-in sidecar of source IFC quantities.
	 * The caller owns the returned model. The normal RDF graphs are unchanged.
	 */
	public Model extractDeclaredQuantities(ConversionRequest request, String modelIri, String revisionIri) {
		try (ConversionResult ignored = convert(request)) {
			var staging = getStagingDataset();
			staging.begin(org.apache.jena.query.ReadWrite.READ);
			try {
				return QtoDeclaredQuantities.extract(staging.getDefaultModel(), this.ifcOWL,
						this.lbdResourceByIfcResource, modelIri, revisionIri);
			} finally {
				staging.end();
			}
		}
	}

	/**
	 * Returns the normal conversion and a separate quantity sidecar. Geometry is
	 * loaded only when requested. A QTO failure is reported in the sidecar while
	 * the successful legacy conversion remains available to the caller.
	 */
	public QtoConversionResult convertForQuantityTakeoff(ConversionRequest request,
			String modelIri, String revisionIri, boolean measureGeometry) {
		Objects.requireNonNull(request, "request");
		if (request.getTargetFile().isPresent())
			throw new IllegalArgumentException("QTO conversion requires a request without a legacy output file");
		requireQtoIri(modelIri, "modelIri");
		requireQtoIri(revisionIri, "revisionIri");
		ConversionResult legacy = convert(request);
		Model quantities = org.apache.jena.rdf.model.ModelFactory.createDefaultModel();
		String status = "complete";
		try {
			var staging = getStagingDataset();
			staging.begin(org.apache.jena.query.ReadWrite.READ);
			try {
				Model declared = QtoDeclaredQuantities.extract(staging.getDefaultModel(), this.ifcOWL,
						this.lbdResourceByIfcResource, modelIri, revisionIri);
				try { quantities.add(declared); }
				finally { declared.close(); }
			} finally { staging.end(); }
			if (measureGeometry) {
				CompletableFuture<GeometryResult> loading = CompletableFuture.supplyAsync(
						() -> conversionSession.getGeometryProvider()
								.load(java.nio.file.Path.of(request.getIfcFilename())), geometryExecutor);
				GeometryResult loaded;
				try {
					loaded = loading.get(240, TimeUnit.SECONDS);
				} catch (TimeoutException timeout) {
					loading.thenAccept(result -> { if (result != null) result.close(); });
					qtoFailure(quantities, modelIri, "QTO_GEOMETRY_TIMEOUT");
					return new QtoConversionResult(legacy, quantities, "failed");
				} catch (InterruptedException interrupted) {
					loading.thenAccept(result -> { if (result != null) result.close(); });
					Thread.currentThread().interrupt();
					qtoFailure(quantities, modelIri, "QTO_INTERRUPTED");
					return new QtoConversionResult(legacy, quantities, "failed");
				} catch (ExecutionException failed) {
					qtoFailure(quantities, modelIri, "QTO_GEOMETRY_LOAD_FAILED");
					return new QtoConversionResult(legacy, quantities, "failed");
				}
				try (GeometryResult geometry = loaded) {
					staging.begin(org.apache.jena.query.ReadWrite.READ);
					try {
						Model derived = QtoGeometryQuantities.extract(this.lbdResourceByIfcResource,
								this.ifcOWL, geometry::getTessellatedMesh, geometry.metadata(), modelIri, revisionIri);
						try { quantities.add(derived); }
						finally { derived.close(); }
					} finally { staging.end(); }
				}
			}
			if (quantities.contains(null, quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode")))
				status = "incomplete";
		} catch (RuntimeException failure) {
			status = "failed";
			qtoFailure(quantities, modelIri, "QTO_OPERATION_FAILED");
		}
		return new QtoConversionResult(legacy, quantities, status);
	}

	private static void qtoFailure(Model quantities, String modelIri, String code) {
		quantities.createResource(modelIri + "/qto/report")
				.addProperty(org.apache.jena.vocabulary.RDF.type,
						quantities.createResource(QtoDeclaredQuantities.NS + "Finding"))
				.addLiteral(quantities.createProperty(QtoDeclaredQuantities.NS + "diagnosticCode"), code);
	}

	private static void requireQtoIri(String value, String name) {
		try {
			java.net.URI iri = java.net.URI.create(Objects.requireNonNull(value, name));
			if (("http".equalsIgnoreCase(iri.getScheme()) || "https".equalsIgnoreCase(iri.getScheme()))
					&& iri.getHost() != null) return;
		} catch (IllegalArgumentException invalid) {
			// Use one actionable message for malformed and unsupported IRIs.
		}
		throw new IllegalArgumentException(name + " must be an absolute HTTP(S) IRI with a host");
	}

	/** Converts an IFC file and returns a detached engineering bill of materials. */
	public EngineeringBom exportBillOfMaterials(ConversionRequest request, BomProfile profile) {
		try (ConversionResult result = convert(request)) {
			var staging = getStagingDataset();
			staging.begin(org.apache.jena.query.ReadWrite.READ);
			try {
				if (request.getProfile().map(conversionProfile -> !conversionProfile.modules().contains(BuiltInConversionModule.SUPPLY_CHAIN))
						.orElse(true))
					SupplyChainStage.enrichSupplyChain(staging.getDefaultModel(), this.ifcOWL,
							this.lbd_product_output_model, this.lbd_property_output_model,
							this.lbdResourceByIfcResource, request.getClassificationResolver(),
							request.getEtimPropertyMappings());
				return EngineeringBom.extract(request, profile, staging.getDefaultModel(), this.ifcOWL,
						this.lbdResourceByIfcResource, result.getModel());
			} finally {
				staging.end();
			}
		}
	}

	private Map<String, List<Resource>> resourcesByGlobalId() {
		var stagingDataset = getStagingDataset();
		boolean ownsTransaction = !stagingDataset.isInTransaction();
		if (ownsTransaction) stagingDataset.begin(org.apache.jena.query.ReadWrite.READ);
		try {
			Map<String, List<Resource>> result = new LinkedHashMap<>();
			for (Map.Entry<Resource, Resource> entry : this.lbdResourceByIfcResource.entrySet()) {
				String globalId = IfcOWLUtils.getGUID(entry.getKey(), this.ifcOWL);
				if (globalId != null && !globalId.isBlank())
					result.computeIfAbsent(globalId, ignored -> new ArrayList<>()).add(entry.getValue());
			}
			return result;
		} finally {
			if (ownsTransaction) stagingDataset.end();
		}
	}

	/** Complete the mapped area inventory for a scoped spatial export. */
	public Map<String, List<Resource>> mappedSpatialResourcesByGlobalId() {
		var stagingDataset = getStagingDataset();
		boolean ownsTransaction = !stagingDataset.isInTransaction();
		if (ownsTransaction) stagingDataset.begin(org.apache.jena.query.ReadWrite.READ);
		try {
			for (String kind : List.of("IfcSpace", "IfcSpatialZone")) {
				for (Resource source : IfcMappingSupport.instances(stagingDataset.getDefaultModel(), kind)) {
					if (lbdResourceByIfcResource.containsKey(source)) continue;
					if (org.linkedbuildingdata.ifc2lbd.core.utils.IfcOWLUtils.getGUID(source, ifcOWL) == null) continue;
					Resource target = mapIfcResource(source, kind.equals("IfcSpace") ? "Space" : "Zone");
					target.addProperty(org.apache.jena.vocabulary.RDF.type,
							kind.equals("IfcSpace") ? org.linkedbuildingdata.ifc2lbd.namespace.BOT.space
									: org.linkedbuildingdata.ifc2lbd.namespace.BOT.zone);
					mapIfcMetadata(source, target);
				}
			}
			IfcZoneStage.map(stagingDataset.getDefaultModel(), ifcOWL, lbd_general_output_model,
					lbdResourceByIfcResource, this::mapIfcResource, this::mapIfcMetadata);
			return Map.copyOf(resourcesByGlobalId());
		} finally {
			if (ownsTransaction) stagingDataset.end();
		}
	}

	/** Timings for the last successfully completed structured conversion. */
	public Optional<ConversionTimings> getLastTimings() {
		return Optional.ofNullable(lastTimings);
	}

	private static long elapsedMillis(long startedNanos) {
		return (System.nanoTime() - startedNanos) / 1_000_000;
	}

	/**
	 * Convert an IFC STEP file into LBD
	 * 
	 * @param ifc_filename                     The absolute path for the IFC file
	 *                                         that will be converted
	 * @param target_file                      The main file name for the output. If
	 *                                         there are many, they will be sharing
	 *                                         the same beginning
	 * @param hasBuildingElements              The Building Elements will be created
	 *                                         in the output
	 * @param hasSeparateBuildingElementsModel The Building elements will have a
	 *                                         separate file
	 * @param hasBuildingProperties            The properties will be added into the
	 *                                         output
	 * @param hasSeparatePropertiesModel       The properties will be written in a
	 *                                         separate file
	 * @param hasGeolocation                   Geolocation, i.e., the latitude and
	 *                                         longitude are added.
	 * @param hasGeometry                      If bounding boxes are created for
	 *                                         elements.
	 * @return The model as a Jena-model
	 */

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits) {
		boolean hasBoundingBoxWKT = false;

		return convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel,
				hasBuildingProperties, hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits,
				!exportIfcOWL, hasBoundingBoxWKT, false);
	}

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits,
			boolean hasHierarchicalNaming) {
		boolean hasBoundingBoxWKT = false;

		return convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel,
				hasBuildingProperties, hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits,
				!exportIfcOWL, hasBoundingBoxWKT, hasHierarchicalNaming);
	}

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits,
			boolean hasPerformanceBoost, boolean hasBoundingBoxWKT) {

		if (convert_read_in_phase(ifc_filename, target_file, hasGeometry, hasPerformanceBoost, exportIfcOWL,
				hasBuildingElements, hasBuildingProperties, hasBoundingBoxWKT, hasUnits, false)) {
			if (this.hasSimplified_properties)
				setHasSimplified_properties(true); // for the read property sets
			if (this.propertiesAsPropertySets)
				setPropertiesAsPropertySets(true); // for the read property sets

			return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
					hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasBoundingBoxWKT,
					false, false);
		}

		return null;
	}

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits,
			boolean hasPerformanceBoost, boolean hasBoundingBoxWKT, boolean hasHierarchicalNaming,
			boolean hasInterfaces) {

		return convert(ifc_filename, target_file, hasBuildingElements, hasSeparateBuildingElementsModel,
				hasBuildingProperties, hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits,
				hasPerformanceBoost, hasBoundingBoxWKT, hasHierarchicalNaming, hasInterfaces, false);
	}

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits,
			boolean hasPerformanceBoost, boolean hasBoundingBoxWKT, boolean hasHierarchicalNaming,
			boolean hasInterfaces, boolean hasWireframe) {

		boolean geometryRequired = hasGeometry || hasWireframe;
		if (convert_read_in_phase(ifc_filename, target_file, geometryRequired, hasPerformanceBoost, exportIfcOWL,
				hasBuildingElements, hasBuildingProperties, hasBoundingBoxWKT, hasUnits, false)) {
			if (this.hasSimplified_properties)
				setHasSimplified_properties(true); // for the read property sets
			if (this.propertiesAsPropertySets)
				setPropertiesAsPropertySets(true); // for the read property sets
			return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
					hasSeparatePropertiesModel, hasGeolocation, geometryRequired, exportIfcOWL, hasUnits,
					hasBoundingBoxWKT, hasHierarchicalNaming, hasInterfaces, hasWireframe);
		}

		return null;
	}

	public Model convert(String ifc_filename, String target_file, boolean hasBuildingElements,
			boolean hasSeparateBuildingElementsModel, boolean hasBuildingProperties, boolean hasSeparatePropertiesModel,
			boolean hasGeolocation, boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits,
			boolean hasPerformanceBoost, boolean hasBoundingBoxWKT, boolean hasHierarchicalNaming) {

		if (convert_read_in_phase(ifc_filename, target_file, hasGeometry, hasPerformanceBoost, exportIfcOWL,
				hasBuildingElements, hasBuildingProperties, hasBoundingBoxWKT, hasUnits, false)) {
			if (this.hasSimplified_properties)
				setHasSimplified_properties(true); // for the read property sets
			if (this.propertiesAsPropertySets)
				setPropertiesAsPropertySets(true); // for the read property sets
			return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
					hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasBoundingBoxWKT,
					hasHierarchicalNaming, false);
		}

		return null;
	}

	private String target_file;
	private String loadedExpressSchema;

	public void setTargetFile(String target_file) {
		this.target_file = target_file;
	}

	/** Returns the EXPRESS schema detected during the latest successful read-in. */
	public String getLoadedExpressSchema() {
		return this.loadedExpressSchema;
	}

	public void exportExistingOutput(String target_file, boolean hasSeparatePropertiesModel, boolean createTrig,
			boolean export_as_JSON_LD) {
		this.target_file = target_file;
		super.exportExistingOutput(target_file, hasSeparatePropertiesModel, createTrig, export_as_JSON_LD);
	}

	/** Packages the current distinct output models and original IFC as an ICDD file. */
	public void exportExistingOutputAsIcdd(String targetFile, String sourceIfcFile) throws java.io.IOException {
		IcddPackageWriter.write(java.nio.file.Path.of(targetFile), java.nio.file.Path.of(sourceIfcFile),
				this.lbd_general_output_model, this.lbd_product_output_model, this.lbd_property_output_model);
		this.eventBus.post(new IFCtoLBD_SystemStatusEvent("Done. ICDD package is: " + targetFile));
	}

	public boolean convert_read_in_phase(String ifc_filename, String target_file, boolean hasGeometry,
			boolean hasPerformanceBoost, boolean exportIfcOWL, boolean hasBuildingElements,
			boolean hasBuildingProperties, boolean hasBoundingBoxWKT, boolean hasUnits) {
		return convert_read_in_phase(ifc_filename, target_file, hasGeometry, hasPerformanceBoost, exportIfcOWL,
				hasBuildingElements, hasBuildingProperties, hasBoundingBoxWKT, hasUnits, false);
	}

	public boolean convert_read_in_phase(String ifc_filename, String target_file, boolean hasGeometry,
			boolean hasPerformanceBoost, boolean exportIfcOWL, boolean hasBuildingElements,
			boolean hasBuildingProperties, boolean hasBoundingBoxWKT, boolean hasUnits, boolean hasInterfaces) {
		try {
		this.target_file = target_file;

		File ifcFile = new File(ifc_filename);
		if (!ifcFile.isFile()) {
			String message = "Cannot read IFC file: " + ifc_filename
					+ " (resolved path: " + ifcFile.getAbsolutePath() + ")";
			System.err.println(message);
			eventBus.post(new IFCtoLBD_SystemStatusEvent(message));
			return false;
		}

		if (ifc_filename.endsWith(".ifczip"))
			ifc_filename = unzip(ifc_filename);

		String expressSchema = IfcSpfReader.getExpressSchema(ifc_filename);
		if (expressSchema == null || expressSchema.isBlank()) {
			eventBus.post(new IFCtoLBD_SystemStatusEvent("Not a valid IFC version."));
			return false;
		}
		if (!isSupportedExpressSchema(expressSchema)) {
			eventBus.post(new IFCtoLBD_SystemStatusEvent("Unsupported IFC schema: " + expressSchema
					+ ". Supported: " + SUPPORTED_SCHEMA_MESSAGE + "."));
			return false;
		}

		String readInPhaseSignature = readInPhaseSignature(ifc_filename, target_file, hasGeometry, hasPerformanceBoost,
				exportIfcOWL, hasBuildingElements, hasBuildingProperties, hasBoundingBoxWKT, hasUnits, hasInterfaces,
				expressSchema);
		if (readInPhaseReusable && readInPhaseSignature.equals(this.lastReadInPhaseSignature)) {
			eventBus.post(new IFCtoLBD_SystemStatusEvent("Reusing existing read-in phase"));
			return true;
		}
		this.readInPhaseReusable = false;

		CompletableFuture<GeometryResult> future_ifc_geometry = null;
		if (hasGeometry)
			future_ifc_geometry = loadGeometry(ifc_filename);

		if (hasPerformanceBoost)
			readAndConvertIFC2ifcOWL(ifc_filename, uriBase.get(), false, target_file,
					hasPerformanceBoost);
		else
			readAndConvertIFC2ifcOWL(ifc_filename, uriBase.get(), !exportIfcOWL, target_file,
					hasPerformanceBoost); // Before:

		if (this.ontURI.isEmpty()) {
			System.out.println("No ifcOWL ontology available.");
			eventBus.post(new IFCtoLBD_SystemStatusEvent("No ifcOWL ontology available."));
			return false;
		}

		// Before:
		//if (this.ifcowl_model == null)
		//	return false;

		// readInOntologies(ifc_filename);

		if (future_ifc_geometry != null) {
			try {
				this.ifc_geometry = future_ifc_geometry.get(240, TimeUnit.SECONDS); // max 240 sec
			} catch (TimeoutException e) {
				future_ifc_geometry.cancel(true);
				eventBus.post(new IFCtoLBD_SystemErrorEvent(getClass().getSimpleName(),
						"Geometry loading timed out after 240 seconds"));
			} catch (InterruptedException e) {
				future_ifc_geometry.cancel(true);
				Thread.currentThread().interrupt();
				return false;
			} catch (ExecutionException e) {
				eventBus.post(new IFCtoLBD_SystemErrorEvent(getClass().getSimpleName(),
						"Geometry handling was not done. " + e.getCause().getMessage()));
			}
		}

		eventBus.post(new IFCtoLBD_SystemStatusEvent("Reading in ontologies"));
		readInOntologies(ifc_filename);
		createIfcLBDProductMapping();

		eventBus.post(new IFCtoLBD_SystemStatusEvent(
				"Model ready in the memory. Select \"Convert out to RDF\" to continue."));

		this.hasBoundingBoxWKT = hasBoundingBoxWKT;
		resetModels();

		addNamespaces(uriBase.get(), props_level, hasBuildingElements, hasBuildingProperties);

		eventBus.post(new IFCtoLBD_SystemStatusEvent("IFC->LBD"));
		this.ifcOWL = new IfcOWL(this.ontURI.get());

		if (hasBuildingProperties) {
			handleUnitsAndPropertySetData(props_level, hasPropertiesBlankNodes, hasUnits);
		}
		this.loadedExpressSchema = expressSchema;
		this.lastReadInPhaseSignature = readInPhaseSignature;
		this.readInPhaseReusable = true;
		}
		catch (Exception e) {
			e.printStackTrace();
			this.readInPhaseReusable = false;
			return false;
		}
		return true;
	}

	private String readInPhaseSignature(String ifcFilename, String targetFile, boolean hasGeometry,
			boolean hasPerformanceBoost, boolean exportIfcOWL, boolean hasBuildingElements,
			boolean hasBuildingProperties, boolean hasBoundingBoxWKT, boolean hasUnits, boolean hasInterfaces,
			String expressSchema) {
		File ifcFile = new File(ifcFilename);
		return String.join("|", ifcFile.getAbsolutePath(), Long.toString(ifcFile.lastModified()),
				Long.toString(ifcFile.length()), Objects.toString(targetFile, ""), Boolean.toString(hasGeometry),
				Boolean.toString(hasPerformanceBoost), Boolean.toString(exportIfcOWL),
				Boolean.toString(hasBuildingElements), Boolean.toString(hasBuildingProperties),
				Boolean.toString(hasBoundingBoxWKT), Boolean.toString(hasUnits), Boolean.toString(hasInterfaces),
				Objects.toString(expressSchema, ""), Objects.toString(this.uriBase.orElse(null), ""),
				Integer.toString(this.props_level), Boolean.toString(this.hasPropertiesBlankNodes));
	}

	public Model convert_LBD_phase(boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel,
			boolean hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean hasGeolocation,
			boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits, boolean hasBoundingBoxWKT,
			boolean hasHierarchicalNaming) {

		return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasBoundingBoxWKT,
				hasHierarchicalNaming, false);
	}

	
	public Model convert_LBD_phase(boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel,
			boolean hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean hasGeolocation,
			boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits, boolean hasBoundingBoxWKT,
			boolean hasHierarchicalNaming, boolean hasInterfaces, boolean createTrig, boolean export_as_JSON_LD) {

		return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasBoundingBoxWKT,
				hasHierarchicalNaming, hasInterfaces, createTrig, export_as_JSON_LD, false);
	}

	public Model convert_LBD_phase(boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel,
			boolean hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean hasGeolocation,
			boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits, boolean hasBoundingBoxWKT,
			boolean hasHierarchicalNaming, boolean hasInterfaces, boolean createTrig, boolean export_as_JSON_LD,
			boolean hasWireframe) {
		
		    this.createTrig=createTrig;
		    this.export_as_JSON_LD=export_as_JSON_LD;
			return convert_LBD_phase( hasBuildingElements,  hasSeparateBuildingElementsModel,
					 hasBuildingProperties,  hasSeparatePropertiesModel,  hasGeolocation,
					 hasGeometry,  exportIfcOWL,  hasUnits,  hasBoundingBoxWKT,
					 hasHierarchicalNaming,  hasInterfaces, hasWireframe);
			
			
	}
	
	public Model convert_LBD_phase(boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel,
			boolean hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean hasGeolocation,
			boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits, boolean hasBoundingBoxWKT,
			boolean hasHierarchicalNaming, boolean hasInterfaces) {

		return convert_LBD_phase(hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
				hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, hasUnits, hasBoundingBoxWKT,
				hasHierarchicalNaming, hasInterfaces, false);
	}

	public Model convert_LBD_phase(boolean hasBuildingElements, boolean hasSeparateBuildingElementsModel,
			boolean hasBuildingProperties, boolean hasSeparatePropertiesModel, boolean hasGeolocation,
			boolean hasGeometry, boolean exportIfcOWL, boolean hasUnits, boolean hasBoundingBoxWKT,
			boolean hasHierarchicalNaming, boolean hasInterfaces, boolean hasWireframe) {

		boolean namedGraphs = false;
		try {
			this.readInPhaseReusable = false;
			resetModels();
			addNamespaces(this.uriBase.get(), this.props_level, hasBuildingElements, hasBuildingProperties);
			
			conversion(this.target_file, hasBuildingElements, hasSeparateBuildingElementsModel, hasBuildingProperties,
					hasSeparatePropertiesModel, hasGeolocation, hasGeometry, exportIfcOWL, namedGraphs,
					hasHierarchicalNaming, hasInterfaces, hasWireframe);
		} catch (Exception e) {
			e.printStackTrace();
			eventBus.post(new IFCtoLBD_SystemErrorEvent(this.getClass().getSimpleName(),
					"Conversion: " + e.getMessage() + " line:" + e.getStackTrace()[0].getLineNumber()));

		}
		eventBus.post(new IFCtoLBD_SystemStatusEvent("Conversion done"));
		return lbd_general_output_model;

	}

	private static String unzip(String ifcZipFile) {
		int BUFFER_SIZE = 32 * 1024; // 32KB
		try (ZipInputStream zis = new ZipInputStream(
				new BufferedInputStream(new FileInputStream(ifcZipFile), BUFFER_SIZE))) {
			byte[] buffer = new byte[1024];

			ZipEntry zipEntry = zis.getNextEntry();
			while (zipEntry != null) {
				File newFile = File.createTempFile("ifc", ".ifc");

				// JO 2024
				try (// write file content
						FileOutputStream fos = new FileOutputStream(newFile)) {
					int len;
					while ((len = zis.read(buffer)) > 0) {
						fos.write(buffer, 0, len);
					}
				}
				zipEntry = zis.getNextEntry();
				zis.close();
				newFile.deleteOnExit();
				return newFile.getAbsolutePath();
			}

		} catch (Exception e) {
			e.printStackTrace();
		}
		return null;
	}

	public CompletableFuture<IFCGeometry> getgeom(String ifc_filename) {
		return loadGeometry(ifc_filename).thenApply(GeometryResult::unwrap);
	}

	private CompletableFuture<GeometryResult> loadGeometry(String ifc_filename) {
		return CompletableFuture.supplyAsync(() -> {
			GeometryResult ifc_geometry = GeometryResult.unavailable();
			Timer timer = new Timer("ifctolbd-geometry-status", true);
			try {
				this.eventBus.post(new IFCtoLBD_SystemStatusEvent("ifcOpenShell for the geometry"));
				this.ios = 0;
				// final long start = System.currentTimeMillis();
				timer.schedule(new TimerTask() {
					@Override
					public void run() {
						IFCtoLBDConverter.this.eventBus.post(new IFCtoLBD_SystemStatusEvent(
								"ifcOpenShell running  " + IFCtoLBDConverter.this.ios++));
					}
				}, 1000, 1000); // delay in milliseconds before the message is to be send, and how often

				ifc_geometry = conversionSession.getGeometryProvider().load(java.nio.file.Path.of(ifc_filename));
			} catch (Exception e) {
				this.eventBus.post(new IFCtoLBD_SystemErrorEvent(this.getClass().getSimpleName(),
						"Geometry handling was not done. " + e.getMessage()));
				e.printStackTrace();
			} finally {
				timer.cancel();
			}
			return ifc_geometry;
		}, geometryExecutor);
	}

	@SuppressWarnings("unused")
	public static void main(String[] args) {
		JenaSystem.init();
		if (args.length > 3) {
			int level = 2;
			try {
				level = Integer.parseInt(args[3]);
			} catch (Exception e) {
				System.out.println("OPT level was not a number: Example: ");
				return;
			}
			System.out.println("Base URI: " + args[0]);
			System.out.println("Selected IFC File: " + args[1]);
			System.out.println("Targer TTL File: " + args[2]);
			System.out.println("OPM Level: " + level);
			try (IFCtoLBDConverter c = new IFCtoLBDConverter(args[1], args[0], args[2], level, true, false, true, false,
					false, true);) {
				;
			}
		} else if (args.length > 2) {
			System.out.println("Base URI: " + args[0]);
			System.out.println("Selected IFC File: " + args[1]);
			System.out.println("Targer TTL File: " + args[2]);
			System.out.println("OPM Level: " + 2);
			try (IFCtoLBDConverter c = new IFCtoLBDConverter(args[1], args[0], args[2], 2, true, false, true, false,
					false, true);) {
				;
			}
		} else if (args.length == 1) {
			// directory upload
			final List<String> inputFiles;
			// final List<String> outputFiles; //TODO Check this
			inputFiles = FileUtils.listFiles(args[0]);
			// outputFiles = null;

			for (final String inputFile : inputFiles) {
				String outputFile;
				if (inputFile.endsWith(".ifc")) {
					// TODO Check this
					// if (outputFiles == null) {
					outputFile = inputFile.substring(0, inputFile.length() - 4) + ".ttl";
					// } else {
					// outputFile = outputFiles.get(i);
					// }

					outputFile = outputFile.replaceAll(args[0], args[0] + "\\___out\\");
					String copyFile = inputFile.replaceAll(args[0], args[0] + "\\___done\\");

					// move file to output directory
					System.out.println("--------- converting: " + inputFile);
					try (IFCtoLBDConverter c = new IFCtoLBDConverter(inputFile, "https://dot.ugent.be/IFCtoLBDset#",
							outputFile, 0, true, false, true, false, false, false);) {
						;
					}

					// move original file to output directory
					File afile = new File(inputFile);
					afile.renameTo(new File(copyFile));
					System.out.println("--------- done ");
				}
			}
		} else {
			System.out.println("Usage:");
			System.out.println("IFCtoLBDConverter ifc_filename base_uri targer_file ");
			System.out.println("With an OPM level :");
			System.out.println("IFCtoLBDConverter ifc_filename base_uri targer_file level");
			System.out.println(
					"Example: java -jar IFCtoLBD_Java_15.jar  http://lbd.example.com/ c:\\IFC\\Duplex_A_20110505.ifc c:\\IFC\\Duplex_A_20110505.ttl");
		}
	}

	private static boolean isSupportedExpressSchema(String expressSchema) {
		return switch (expressSchema.toUpperCase(Locale.ROOT)) {
		case "IFC2X3_FINAL", "IFC2X3_TC1", "IFC4_ADD2", "IFC4_ADD1", "IFC4", "IFC4X1", "IFC4X3_RC1" -> true;
		default -> false;
		};
	}

	@Override
	public void close() {
		unregisterEventHandlers();
		geometryExecutor.shutdownNow();

		if (this.lbd_general_output_model != null) {
			if (!lbd_general_output_model.isClosed())
			{
				if (lbd_general_output_model.size() > 0)
					lbd_general_output_model.removeAll();
				lbd_general_output_model.close();
			}

		}
		if (this.lbd_product_output_model != null) {
			if (!lbd_product_output_model.isClosed())
			{
				if (lbd_product_output_model.size() > 0)
					lbd_product_output_model.removeAll();
				lbd_product_output_model.close();
			}
		}
		if (this.lbd_property_output_model != null) {
			if (!lbd_property_output_model.isClosed())
			{
				if (lbd_property_output_model.size() > 0)
					lbd_property_output_model.removeAll();
			   lbd_property_output_model.close();
			}
		}
		if (this.ontology_model != null) {
			if (!ontology_model.isClosed())
			{
				if (ontology_model.size() > 0)
					ontology_model.removeAll();
				ontology_model.close();
			}
		}
		//NOTE  new model
		/*if (this.ifcowl_model != null) {
			if (!ifcowl_model.isClosed())
			{
				if (ifcowl_model.size() > 0)
					ifcowl_model.removeAll();
			  ifcowl_model.close();
			}
		}*/
		this.ifcowl_product_map.clear();
		this.propertysets.clear();
		this.rtree = null;
		this.rtree_walls = null;
		this.rtree_map.clear();

		this.has_geometry.clear();
		if (this.ifc_geometry != null)
			this.ifc_geometry.close();
		closeOwnedConversionSession();
	}

}
