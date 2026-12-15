import java.nio.file.Path;

import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.vocabulary.RDF;
import org.linkedbuildingdata.ifc2lbd.ConversionProfiles;
import org.linkedbuildingdata.ifc2lbd.ConversionRequest;
import org.linkedbuildingdata.ifc2lbd.ConversionSession;
import org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter;
import org.linkedbuildingdata.ifc2lbd.NoGeometryProvider;
import org.linkedbuildingdata.ifc2lbd.QtoCalculationService;
import org.linkedbuildingdata.ifc2lbd.QtoConversionResult;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;
import org.linkedbuildingdata.ifc2lbd.namespace.IFCtoLBDMapping;

/** Fixture-only example: the supplied IFC has one storey and one concrete material. */
public final class DeclaredSubtotalCsvExample {
	public static void main(String[] args) throws Exception {
		if (args.length != 2)
			throw new IllegalArgumentException("Usage: DeclaredSubtotalCsvExample <qto-storey-ifc4.ifc> <new-items.csv>");
		String modelIri = "https://example.test/models/qto-storey";
		String revisionIri = modelIri + "/revisions/1";
		try (ConversionSession session = new ConversionSession(NoGeometryProvider.INSTANCE);
				IFCtoLBDConverter converter = new IFCtoLBDConverter(session, "https://example.test/lbd/");
				QtoConversionResult result = converter.convertForQuantityTakeoff(
						new ConversionRequest(Path.of(args[0]).toAbsolutePath().toString(),
								ConversionProfiles.MATERIALS_BMO), modelIri, revisionIri, false)) {
			var topology = result.getConversion().getModel();
			String storeyIri = topology.listResourcesWithProperty(RDF.type, BOT.storey).next().getURI();
			String materialIri = topology.listStatements(null, IFCtoLBDMapping.assignedMaterial,
					(RDFNode) null).next().getResource().getURI();
			var service = new QtoCalculationService(result);
			var report = service.summarizeDeclaredMaterialVolume(storeyIri, materialIri, revisionIri);
			service.exportDeclaredMaterialVolumeCsv(report, Path.of(args[1]));
			System.out.println("Declared subtotal: " + report.declaredSubtotalCubicMetres()
					+ " m3; contributors: " + report.contributors().size()
					+ "; exclusions: " + report.exclusions().size());
		}
	}
}
