package org.linkedbuildingdata.ifc2lbd;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.List;

/** One Java entry point for the currently supported QTO assessments. */
public final class QtoCalculationService {
	private final QtoConversionResult result;

	/** The caller retains ownership of the conversion result and must keep it open. */
	public QtoCalculationService(QtoConversionResult result) {
		this.result = Objects.requireNonNull(result, "result");
	}

	public QtoReadinessService.Report check(String subjectIri, String revisionIri,
			QtoReadinessService.Profile profile) {
		return QtoReadinessService.check(result.getConversion().getModel(), result.getQuantities(),
				subjectIri, revisionIri, profile);
	}

	public QtoReadinessService.Report check(String subjectIri, String revisionIri,
			QtoReadinessService.Profile profile, QtoReconciler.Tolerance tolerance) {
		return QtoReadinessService.check(result.getConversion().getModel(), result.getQuantities(),
				subjectIri, revisionIri, profile, tolerance);
	}

	/** The second observation is the reference for relative difference. */
	public QtoReconciler.Comparison compare(String candidateObservationIri,
			String referenceObservationIri, QtoReconciler.Tolerance tolerance) {
		return QtoObservationReconciler.compare(result.getQuantities(), candidateObservationIri,
				referenceObservationIri, tolerance);
	}

	/** The subtotal is source-declared only; see report exclusions and coverage. */
	public QtoStoreyMaterialVolume.Report summarizeDeclaredMaterialVolume(String storeyIri,
			String materialIri, String revisionIri) {
		return QtoStoreyMaterialVolume.summarize(result.getConversion().getModel(), result.getQuantities(),
				storeyIri, materialIri, revisionIri);
	}

	/** Selects either selected assemblies or their complete selected constituents. */
	public QtoStoreyMaterialVolume.Report summarizeDeclaredMaterialVolume(String storeyIri,
			String materialIri, String revisionIri, QtoStoreyMaterialVolume.AssemblyPolicy policy) {
		return QtoStoreyMaterialVolume.summarize(result.getConversion().getModel(), result.getQuantities(),
				storeyIri, materialIri, revisionIri, Objects.requireNonNull(policy, "policy"));
	}

	/** Returns an explicitly labelled layer estimate; it is not an accepted material total. */
	public QtoLayerVolumeEstimator.Result estimateLayerVolume(String modelIri, String revisionIri,
			String elementIri, String membershipIri, QtoLayerVolumeEstimator.AreaEvidence area) {
		return QtoLayerVolumeEstimator.estimate(result.getConversion().getProductModel(),
				result.getConversion().getPropertyModel(), modelIri, revisionIri,
				elementIri, membershipIri, area);
	}

	/** Measures a supplied planar patch linked to a mapped room–wall interface. */
	public QtoRoomFacingSurface.Result measureRoomFacingSurface(QtoRoomFacingSurface.Input input) {
		return QtoRoomFacingSurface.measure(result.getConversion().getModel(), input);
	}

	public QtoRoomFacingSurface.Result measureRoomFacingSurface(QtoRoomFacingSurface.Input input,
			QtoMeasurementProfile profile) {
		return QtoRoomFacingSurface.measure(result.getConversion().getModel(), input, profile);
	}

	public QtoRoomFacingSurface.Aggregate aggregateRoomFacingSurfaces(
			List<QtoRoomFacingSurface.Result> patches, String roomIri, String revisionIri) {
		result.getQuantities(); // Reject use after the owned conversion result has closed.
		return QtoRoomFacingSurface.aggregateByRoom(patches, roomIri, revisionIri);
	}

	/** Compares two open QTO sidecars from the same model scope. */
	public QtoRevisionComparison.Report compareRevisions(QtoConversionResult previous,
			String modelIri, String previousRevisionIri, String currentRevisionIri) {
		Objects.requireNonNull(previous, "previous");
		return QtoRevisionComparison.compare(previous.getQuantities(), result.getQuantities(),
				modelIri, previousRevisionIri, currentRevisionIri);
	}

	/** Exports a source-declared subtotal and its itemized evidence as a new CSV. */
	public void exportDeclaredMaterialVolumeCsv(QtoStoreyMaterialVolume.Report report, Path output)
			throws IOException {
		QtoItemizedCsv.writeNew(report, output);
	}
}
