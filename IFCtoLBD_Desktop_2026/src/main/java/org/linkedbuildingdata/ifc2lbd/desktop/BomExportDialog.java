package org.linkedbuildingdata.ifc2lbd.desktop;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.linkedbuildingdata.ifc2lbd.BomProfile;
import org.linkedbuildingdata.ifc2lbd.ConversionProperties;
import org.linkedbuildingdata.ifc2lbd.ConversionRequest;
import org.linkedbuildingdata.ifc2lbd.ConversionSession;
import org.linkedbuildingdata.ifc2lbd.EngineeringBom;
import org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter;
import org.linkedbuildingdata.ifc2lbd.ManufacturingBom;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

/** Review of a local BOM profile and draft results before writing a ZIP. */
final class BomExportDialog {
	private final Stage window = new Stage();
	private final Path ifcFile;
	private final String baseUri;
	private final int level;
	private final boolean blankNodes;
	private final Set<String> selectedTypes;
	private final Set<String> selectedPropertySets;
	private final ChoiceBox<String> grouping = new ChoiceBox<>();
	private final Label status = new Label("Choose a versioned E-BOM profile.");
	private final TextArea preview = new TextArea();
	private final Button export = new Button("Export bill of materials");
	private Path profileFile;
	private Path catalogueFile;
	private Path approvalsFile;
	private Path rulesFile;
	private EngineeringBom engineering;
	private ManufacturingBom manufacturing;
	private volatile long generation;

	BomExportDialog(Stage owner, Path ifcFile, String baseUri, int level, boolean blankNodes,
			Set<String> selectedTypes, Set<String> selectedPropertySets) {
		this.ifcFile = ifcFile;
		this.baseUri = baseUri;
		this.level = level;
		this.blankNodes = blankNodes;
		this.selectedTypes = Set.copyOf(selectedTypes);
		this.selectedPropertySets = Set.copyOf(selectedPropertySets);
		window.initOwner(owner);
		window.initModality(Modality.NONE);
		window.setTitle("Export bill of materials");
		Button profile = new Button("Choose E-BOM profile");
		profile.setOnAction(event -> {
			Path chosen = choose("Choose E-BOM profile");
			if (chosen != null) { profileFile = chosen; analyze(); }
		});
		Button catalogue = new Button("Choose catalogue for draft M-BOM");
		catalogue.setOnAction(event -> {
			Path chosen = choose("Choose local catalogue");
			if (chosen != null) { catalogueFile = chosen; analyze(); }
		});
		Button approvals = new Button("Import approved selections");
		approvals.setOnAction(event -> {
			Path chosen = choose("Choose approved selections");
			if (chosen != null) { approvalsFile = chosen; analyze(); }
		});
		Button rules = new Button("Choose installation rules");
		rules.setOnAction(event -> {
			Path chosen = choose("Choose project rules");
			if (chosen != null) { rulesFile = chosen; analyze(); }
		});
		grouping.getItems().setAll("Profile default", "All", "System", "Storey", "Apartment",
				"Location", "Work package");
		grouping.setValue("Profile default");
		grouping.setOnAction(event -> analyze());
		preview.setEditable(false);
		preview.setWrapText(true);
		preview.setPrefRowCount(12);
		export.setDisable(true);
		export.setOnAction(event -> write());
		VBox content = new VBox(10, new Label("Scope: selected IFC element types"), profile,
				new Label("Group roll-ups by"), grouping, catalogue, approvals, rules,
				new Label("Readiness and unresolved lines"), preview, status, export);
		content.setStyle("-fx-padding: 16;");
		window.setScene(new Scene(content, 590, 650));
		window.setOnHidden(event -> generation++);
	}

	void show() { window.show(); }

	private Path choose(String title) {
		FileChooser chooser = new FileChooser();
		chooser.setTitle(title);
		chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON", "*.json"));
		var file = chooser.showOpenDialog(window);
		return file == null ? null : file.toPath();
	}

	private void analyze() {
		if (profileFile == null) return;
		if (catalogueFile == null && (approvalsFile != null || rulesFile != null)) {
			status.setText("Choose a catalogue to use approved selections or installation rules.");
			export.setDisable(true);
			return;
		}
		status.setText("Reading IFC and checking BOM lines…");
		export.setDisable(true);
		long current = ++generation;
		Path profileInput = profileFile;
		Path catalogueInput = catalogueFile;
		Path approvalsInput = approvalsFile;
		Path rulesInput = rulesFile;
		String selectedGrouping = grouping.getValue();
		new Thread(() -> {
			try {
				BomProfile selected = BomProfile.read(profileInput);
				List<String> dimensions = switch (selectedGrouping) {
					case "All" -> List.of(); case "System" -> List.of("system");
					case "Storey" -> List.of("storey"); case "Apartment" -> List.of("apartment");
					case "Location" -> List.of("location"); case "Work package" -> List.of("work-package");
					default -> selected.groupingDimensions();
				};
				BomProfile profile = new BomProfile(selected.schemaVersion(), selected.id(), selected.version(),
						selected.items(), dimensions, selected.occurrencePrecedence(), selected.countingLevel(),
						selected.allocations(), selected.technicalTolerances(), selected.allowedSuppliers(),
						selected.workPackages(), selected.apartments(), selected.allocationSplits());
				ConversionProperties properties = new ConversionProperties();
				properties.setHasBuildingElements(true);
				properties.setHasBuildingProperties(true);
				properties.setHasNonLBDElement(true);
				properties.setIfcZones(true);
				EngineeringBom bom;
				try (ConversionSession session = new ConversionSession(ConversionSession.Storage.MEMORY);
						IFCtoLBDConverter converter = new IFCtoLBDConverter(session, baseUri, blankNodes, level)) {
					bom = converter.exportBillOfMaterials(new ConversionRequest(ifcFile.toString(), properties)
							.withSelectedTypes(selectedTypes).withSelectedPropertySets(selectedPropertySets), profile);
				}
				ManufacturingBom draft = catalogueInput == null ? null : ManufacturingBom.enrich(bom,
						ManufacturingBom.Catalogue.read(catalogueInput),
						approvalsInput == null ? null : ManufacturingBom.Approvals.read(approvalsInput),
						rulesInput == null ? null : ManufacturingBom.Rules.read(rulesInput),
						profile.technicalTolerances(), profile.allowedSuppliers());
				StringBuilder report = new StringBuilder("E-BOM: " + bom.occurrences().size() + " occurrences, "
						+ bom.rollups().size() + " roll-ups\nReadiness: " + bom.readiness() + "\n");
				for (EngineeringBom.Line line : bom.occurrences()) if (!line.diagnostics().isEmpty())
					report.append(line.globalId()).append(": ").append(line.diagnostics()).append('\n');
				if (draft != null) report.append("\nDraft M-BOM: ").append(draft.lines().size())
						.append(" lines; diagnostics: ").append(draft.diagnostics()).append('\n');
				Platform.runLater(() -> {
					if (current != generation) return;
					engineering = bom; manufacturing = draft;
					preview.setText(report.toString());
					status.setText("Review the draft and export a ZIP."); export.setDisable(false);
				});
			} catch (Exception error) {
				Platform.runLater(() -> {
					if (current == generation) status.setText("BOM preview failed: " + error.getMessage());
				});
			}
		}, "ifctolbd-bom-preview").start();
	}

	private void write() {
		FileChooser chooser = new FileChooser();
		chooser.setTitle("Export bill of materials");
		chooser.setInitialFileName("bill-of-materials.zip");
		chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("ZIP", "*.zip"));
		var file = chooser.showSaveDialog(window);
		if (file == null) return;
		try { engineering.writeZip(file.toPath(), manufacturing); status.setText("Exported " + file); }
		catch (Exception error) { status.setText("BOM export failed: " + error.getMessage()); }
	}
}
