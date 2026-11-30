package org.linkedbuildingdata.ifc2lbd.desktop;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDFS;
import org.linkedbuildingdata.ifc2lbd.ConversionProperties;
import org.linkedbuildingdata.ifc2lbd.ConversionRequest;
import org.linkedbuildingdata.ifc2lbd.ConversionResult;
import org.linkedbuildingdata.ifc2lbd.ConversionSession;
import org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter;
import org.linkedbuildingdata.ifc2lbd.SpatialAreaAnalysis;
import org.linkedbuildingdata.ifc2lbd.SpatialGraphExporter;
import org.linkedbuildingdata.ifc2lbd.namespace.BOT;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

/** Scoped preview and export window. Analysis and conversion run off the FX thread. */
final class SpatialExportDialog {
    private final Stage window = new Stage();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "ifctolbd-spatial-export");
        thread.setDaemon(true);
        return thread;
    });
    private final Path ifcFile;
    private final String baseUri;
    private final int propertiesLevel;
    private final boolean blankNodes;
    private final ConversionProperties properties;
    private final Set<String> selectedTypes;
    private final Set<String> selectedPropertySets;
    private final Set<String> selectedIds = new HashSet<>();
    private final TextField search = new TextField();
    private final TextField tolerance = new TextField("1");
    private final ChoiceBox<SpatialGraphExporter.Format> format = new ChoiceBox<>();
    private final ListView<SpatialAreaAnalysis.Area> areaList = new ListView<>();
    private final TextArea preview = new TextArea();
    private final Label status = new Label("Preparing analysis…");
    private final Label filename = new Label();
    private final Button analyze = new Button("Analyze model");
    private final Button export = new Button("Export selected areas");
    private final CheckBox inside = new CheckBox("Inside");
    private final CheckBox touching = new CheckBox("Touching boundary");
    private final CheckBox crossing = new CheckBox("Crossing boundary");
    private volatile Future<?> running;
    private volatile boolean closed;
    private volatile long operation;
    private SpatialAreaAnalysis.Result analysis;
    private ConversionSession session;
    private IFCtoLBDConverter converter;
    private ConversionResult result;
    private Map<String, List<Resource>> mapped;

    SpatialExportDialog(Stage owner, Path ifcFile, String baseUri, int propertiesLevel, boolean blankNodes,
            ConversionProperties properties, Set<String> selectedTypes, Set<String> selectedPropertySets) {
        this.ifcFile = ifcFile;
        this.baseUri = baseUri;
        this.propertiesLevel = propertiesLevel;
        this.blankNodes = blankNodes;
        this.properties = properties;
        this.selectedTypes = Set.copyOf(selectedTypes);
        this.selectedPropertySets = Set.copyOf(selectedPropertySets);
        window.initOwner(owner);
        window.initModality(Modality.NONE);
        window.setTitle("Export by space or zone");
        format.getItems().setAll(SpatialGraphExporter.Format.TURTLE, SpatialGraphExporter.Format.TRIG);
        format.setValue(SpatialGraphExporter.Format.TURTLE);
        inside.setSelected(true);
        touching.setSelected(true);
        crossing.setSelected(true);
        search.setPromptText("Search room, zone, or IFC ID");
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(5);
        areaList.setPrefHeight(330);
        areaList.setCellFactory(ignored -> new ListCell<>() {
            private final CheckBox box = new CheckBox();
            { box.setOnAction(event -> {
                SpatialAreaAnalysis.Area item = getItem();
                if (item != null) {
                    if (box.isSelected()) selectedIds.add(item.id()); else selectedIds.remove(item.id());
                    updatePreview();
                }
            }); }
            @Override protected void updateItem(SpatialAreaAnalysis.Area item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setGraphic(null); return; }
                box.setSelected(selectedIds.contains(item.id()));
                String storey = storeyName(item);
                box.setText(item.kind() + "  " + item.name()
                        + (storey.isEmpty() ? "" : "  —  " + storey) + "  [" + item.id() + "]");
                setGraphic(box);
            }
        });
        search.textProperty().addListener((observable, oldValue, newValue) -> filterAreas());
        format.valueProperty().addListener((observable, oldValue, newValue) -> updatePreview());
        for (CheckBox filter : List.of(inside, touching, crossing))
            filter.selectedProperty().addListener((observable, oldValue, newValue) -> updatePreview());
        analyze.setOnAction(event -> startAnalysis());
        export.setDisable(true);
        export.setOnAction(event -> startExport());
        Button cancel = new Button("Close");
        cancel.setOnAction(event -> window.close());
        window.setOnHidden(event -> close());
        VBox root = new VBox(10, new Label("Contact tolerance (mm)"), tolerance, analyze,
                new Label("Select spaces or zones"), search, areaList,
                new HBox(12, inside, touching, crossing), new Label("Preview"), preview,
                new HBox(12, new Label("Format"), format), filename, status, new HBox(12, export, cancel));
        root.setStyle("-fx-padding: 16;");
        window.setScene(new Scene(root, 680, 760));
        updatePreview();
    }

    void show() { window.show(); startAnalysis(); }

    private void startAnalysis() {
        double mm;
        try {
            mm = Double.parseDouble(tolerance.getText().trim());
            if (!Double.isFinite(mm) || mm < 0) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            status.setText("Enter a finite, nonnegative tolerance in millimetres.");
            return;
        }
        if (running != null && !running.isDone()) running.cancel(true);
        long currentOperation = ++operation;
        analysis = null;
        selectedIds.clear();
        areaList.getItems().clear();
        updatePreview();
        analyze.setDisable(true);
        export.setDisable(true);
        status.setText("Analyzing IFC solids…");
        running = worker.submit(() -> {
            try {
                closeResources();
                SpatialAreaAnalysis.Result next = SpatialAreaAnalysis.analyze(ifcFile, mm);
                Platform.runLater(() -> { if (!closed && currentOperation == operation) status.setText("Converting RDF…"); });
                session = new ConversionSession();
                converter = new IFCtoLBDConverter(session, baseUri, blankNodes, propertiesLevel);
                result = converter.convert(new ConversionRequest(ifcFile.toString(), properties)
                        .withSelectedTypes(selectedTypes).withSelectedPropertySets(selectedPropertySets));
                mapped = converter.mappedSpatialResourcesByGlobalId();
                analysis = SpatialAreaAnalysis.withMappedElements(next, mapped);
                Platform.runLater(() -> {
                    if (closed || currentOperation != operation) return;
                    selectedIds.clear();
                    filterAreas();
                    analyze.setDisable(false);
                    export.setDisable(false);
                    status.setText("Analysis ready. Select areas to export.");
                    updatePreview();
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (closed || currentOperation != operation) return;
                    analyze.setDisable(false);
                    status.setText("Spatial analysis failed: " + failure.getMessage());
                });
            }
        });
    }

    private void filterAreas() {
        if (analysis == null) return;
        String term = search.getText().toLowerCase(java.util.Locale.ROOT).trim();
        areaList.setItems(FXCollections.observableArrayList(analysis.areas().stream()
                .filter(area -> (area.name() + " " + area.kind() + " " + area.id())
                        .toLowerCase(java.util.Locale.ROOT).contains(term)).toList()));
    }

    private String storeyName(SpatialAreaAnalysis.Area area) {
        if (result == null || mapped == null) return "";
        for (Resource resource : mapped.getOrDefault(area.id(), List.of())) {
            var links = result.getModel().listStatements(null, BOT.hasSpace, resource).toList();
            for (var link : links) {
                var label = result.getModel().getProperty(link.getSubject(), RDFS.label);
                if (label != null && label.getObject().isLiteral()) return label.getString();
                return link.getSubject().getLocalName();
            }
        }
        return "";
    }

    private void updatePreview() {
        int count = selectedIds.size();
        String extension = format.getValue() == SpatialGraphExporter.Format.TRIG ? ".trig"
                : count <= 1 ? ".ttl" : ".zip";
        filename.setText("Output: " + ifcFile.getFileName().toString().replaceFirst("(?i)\\.ifc$", "")
                + "-spatial" + extension + (extension.equals(".zip") ? " (" + count + " area graphs)" : ""));
        if (analysis == null) { preview.setText("Analysis has not completed."); return; }
        StringBuilder text = new StringBuilder("Contact tolerance: " + analysis.contactToleranceMm() + " mm\n");
        for (SpatialAreaAnalysis.Area area : analysis.areas()) {
            if (!selectedIds.contains(area.id())) continue;
            Map<String, Long> counts = area.matches().stream().collect(java.util.stream.Collectors.groupingBy(
                    SpatialAreaAnalysis.Match::status, java.util.stream.Collectors.counting()));
            text.append(area.kind()).append(' ').append(area.name()).append(" [").append(area.id()).append("]  ")
                    .append("Inside ").append(counts.getOrDefault("INSIDE", 0L)).append(", touching ")
                    .append(counts.getOrDefault("TOUCHING", 0L)).append(", crossing ")
                    .append(counts.getOrDefault("CROSSING", 0L)).append(", unassessed ")
                    .append(counts.getOrDefault("UNASSESSED", 0L)).append('\n');
            area.diagnostics().forEach(reason -> text.append("  Incomplete: ").append(reason).append('\n'));
            for (SpatialAreaAnalysis.Match match : area.matches()) {
                text.append("  ").append(match.status()).append("  ").append(match.kind())
                        .append(" [").append(match.element()).append(']');
                if (Boolean.TRUE.equals(match.proximity())) text.append(" (within tolerance, no physical contact)");
                if (match.reason() != null) text.append(" — ").append(match.reason());
                text.append('\n');
            }
        }
        preview.setText(text.toString());
    }

    private void startExport() {
        if (selectedIds.isEmpty()) { status.setText("Select at least one space or zone."); return; }
        String extension = format.getValue() == SpatialGraphExporter.Format.TRIG ? ".trig"
                : selectedIds.size() == 1 ? ".ttl" : ".zip";
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export selected spatial graphs");
        chooser.setInitialFileName(ifcFile.getFileName().toString().replaceFirst("(?i)\\.ifc$", "") + "-spatial" + extension);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(extension.toUpperCase() + " files", "*" + extension));
        java.io.File chosen = chooser.showSaveDialog(window);
        if (chosen == null) return;
        List<String> ids = new ArrayList<>(selectedIds);
        Set<String> filters = new HashSet<>();
        if (inside.isSelected()) filters.add("INSIDE");
        if (touching.isSelected()) filters.add("TOUCHING");
        if (crossing.isSelected()) filters.add("CROSSING");
        SpatialGraphExporter.Format selectedFormat = format.getValue();
        SpatialAreaAnalysis.Result selectedAnalysis = analysis;
        ConversionResult selectedResult = result;
        Map<String, List<Resource>> selectedMapping = mapped;
        long currentOperation = ++operation;
        export.setDisable(true);
        analyze.setDisable(true);
        status.setText("Writing spatial graphs…");
        running = worker.submit(() -> {
            try {
                var delivered = SpatialGraphExporter.export(selectedResult, selectedMapping, selectedAnalysis, ids, filters,
                        selectedFormat, chosen.toPath());
                Platform.runLater(() -> {
                    if (closed || currentOperation != operation) return;
                    export.setDisable(false);
                    analyze.setDisable(false);
                    status.setText("Wrote " + delivered.graphCount() + " area graphs to " + delivered.path()
                            + "; incomplete areas: " + delivered.incompleteAreaIds());
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (closed || currentOperation != operation) return;
                    export.setDisable(false);
                    analyze.setDisable(false);
                    status.setText("Export failed: " + failure.getMessage());
                });
            }
        });
    }

    private void close() {
        if (closed) return;
        closed = true;
        operation++;
        if (running != null) running.cancel(true);
        worker.submit(this::closeResources);
        worker.shutdown();
    }

    private void closeResources() {
        if (result != null) { result.close(); result = null; }
        if (converter != null) { converter.close(); converter = null; }
        if (session != null) { session.close(); session = null; }
    }
}
