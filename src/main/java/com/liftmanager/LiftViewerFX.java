package com.liftmanager;

import javafx.application.Application;
import javafx.collections.*;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.animation.FadeTransition;
import javafx.scene.image.ImageView;
import javafx.util.Duration;
import javafx.scene.layout.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleStringProperty;

import java.io.*;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;

import org.json.JSONArray;
import org.json.JSONObject;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDFont;

public class LiftViewerFX extends Application {

    private final Map<String, String[]> liftInfo = new LinkedHashMap<>();
    private final Map<String, List<String[]>> liftActions = new HashMap<>();
    private final List<String> liftList = new ArrayList<>();
    private List<String[]> currentActions = new ArrayList<>();
    private int currentLiftIndex = 0;

    private Label lblLiftNum, lblStreet, lblStatus, lblAssigned, lblModel, lblManufacturer, lblCustomer, lblOrganization, lblFactoryNumber, lblPrice, lblFooter;
    private ComboBox<String> cbYear, cbPerformer;
    private DatePicker dpDateFilter;
    private TextField searchField;
    private TextField streetSearchField;
    private ListView<String> streetSuggestionsList;
    private ListView<Node> listView;

    private static final double ZOOM_MIN = 0.5;
    private static final double ZOOM_MAX = 1.5;
    private static final double ZOOM_STEP = 0.1;
    private double zoomLevel = 1.0;
    private Label zoomLabel;
    private VBox centerContentVBox;
    private StackPane centerStack;
    private VBox reportViewPanel;
    private TableView<String[]> reportTableView;
    private Label reportSummaryLabel;
    private Label reportViewTitleLabel;
    private List<String[]> lastReportRows = new ArrayList<>();
    private int lastReportFilterType = REPORT_FILTER_NONE;
    private String lastReportFilterName;
    private boolean lastReportHideWorker = false;
    private boolean lastReportLiftCatalog = false;
    private String lastReportSavedName;
    private static final String SAVED_REPORTS_DIR = "saved_reports";
    private static final String LAST_REPORT_FILE = "__last_report__";
    private final Map<String, String> reportLiftRowColor = new HashMap<>();
    private final Map<String, String> reportLiftAccentColor = new HashMap<>();
    private static final String[] REPORT_LIFT_ROW_COLORS = {
        "rgba(59,130,246,0.14)",
        "rgba(59,130,246,0.04)"
    };
    private static final String[] REPORT_LIFT_ACCENT_COLORS = {
        "#1D4ED8",
        "#1D4ED8"
    };

    private final ExecutorService gistExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gist-worker");
        t.setDaemon(true);
        return t;
    });

    private static final int CLOUD_REFRESH_SECONDS = 60;
    /** Після збереження в Gist не перезаписувати дані застарілою вибіркою стільки мс (щоб новий ліфт не зникав). */
    private static final long KEEP_LOCAL_AFTER_SAVE_MS = 90_000;
    private volatile long lastSaveToGistTime = 0;
    /** Час останнього додавання/редагування роботи — не перезаписувати роботи з хмари поки не збережено. */
    private volatile long lastLocalActionsChangeTime = 0;
    private ScheduledExecutorService cloudRefreshScheduler;
    private volatile String lastKnownChangeStamp = "";
    /** Ключі робіт, які користувач видалив на цьому ПК — при злитті не додавати їх назад з remote. */
    private final Set<String> deletedActionKeys = new HashSet<>();
    /** Номери ліфтів, які користувач видалив на цьому ПК — при злитті не додавати їх назад з remote. */
    private final Set<String> deletedLiftNumbers = new HashSet<>();

    /** Кількість полів ліфта: номер, адреса, статус, закріплений, модель, виробник, замовник, організація, заводський номер, ціна. */
    private static final int LIFT_FIELDS = 10;

    @Override
    public void start(Stage stage) {
        BorderPane root = new BorderPane();
        root.getStyleClass().add("root");

        VBox top = new VBox(12);
        top.setPadding(new Insets(16, 24, 16, 24));
        top.getChildren().addAll(buildSearchPanel(), buildInfoPanel());
        root.setTop(top);

        centerContentVBox = new VBox(10);
        centerContentVBox.setPadding(new Insets(0, 16, 12, 16));
        centerContentVBox.setStyle("-fx-font-size: 12px;");
        centerContentVBox.getChildren().addAll(buildFilterPanel(), buildCardList());
        VBox.setVgrow(listView, Priority.ALWAYS);

        reportViewPanel = buildReportViewPanel();
        reportViewPanel.setVisible(false);

        centerStack = new StackPane();
        centerStack.getChildren().addAll(centerContentVBox, reportViewPanel);
        root.setCenter(centerStack);

        lblFooter = new Label("✨ Готово • " + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm, dd-MM-yyyy")));
        lblFooter.setPadding(new Insets(8, 24, 8, 24));
        lblFooter.getStyleClass().add("footer-label");

        HBox footerBox = new HBox(12);
        footerBox.setAlignment(Pos.CENTER_LEFT);
        footerBox.setPadding(new Insets(8, 24, 8, 24));
        footerBox.getStyleClass().add("footer-label");

        Button zoomOutBtn = createButton("−");
        zoomOutBtn.getStyleClass().add("zoom-button");
        zoomOutBtn.setTooltip(new Tooltip("Зменшити масштаб"));
        zoomOutBtn.setOnAction(e -> applyZoom(-1));

        zoomLabel = new Label("100%");
        zoomLabel.setMinWidth(45);
        zoomLabel.setAlignment(Pos.CENTER);

        Button zoomInBtn = createButton("+");
        zoomInBtn.getStyleClass().add("zoom-button");
        zoomInBtn.setTooltip(new Tooltip("Збільшити масштаб"));
        zoomInBtn.setOnAction(e -> applyZoom(1));

        footerBox.getChildren().addAll(lblFooter, zoomOutBtn, zoomLabel, zoomInBtn);
        root.setBottom(footerBox);

        loadTombstonesFromDisk();
        loadDataAsync();
        startCloudRefreshScheduler();

        Scene scene = new Scene(root, 1080, 680);
        String cssPath = resolveStylesheetUrl();
        if (cssPath != null) {
            scene.getStylesheets().add(cssPath);
        }
        stage.setTitle("LiftManager — Інформація про ліфт");
        stage.setScene(scene);
        stage.show();
    }

    /** Classpath / target/classes / src/main/resources — для запуску з IntelliJ без повної збірки. */
    private static String resolveStylesheetUrl() {
        URL fromClasspath = LiftViewerFX.class.getResource("/style.css");
        if (fromClasspath != null) return fromClasspath.toExternalForm();
        for (String relative : new String[]{
                "target/classes/style.css",
                "src/main/resources/style.css"
        }) {
            Path path = Path.of(relative);
            if (Files.isRegularFile(path)) {
                return path.toUri().toString();
            }
        }
        return null;
    }

    private HBox buildSearchPanel() {
        HBox h = new HBox(10);
        h.setAlignment(Pos.CENTER_LEFT);
        h.setPadding(new Insets(10, 20, 10, 20));
        h.getStyleClass().add("compact-search-panel");
        
        Label l = createLabelWithIcon("Пошук ліфта №", "/search.png", 16, Font.font("Inter", FontWeight.SEMI_BOLD, 14));
        l.getStyleClass().add("compact-search-label");
        
        searchField = new TextField();
        searchField.setPromptText("Введіть номер...");
        searchField.setPrefWidth(150);
        searchField.getStyleClass().add("compact-search-field");
        
        searchField.setOnAction(e -> performSearch());
        
        Label streetLabel = createLabelWithIcon("Пошук за вулицею", "/location.png", 16, Font.font("Inter", FontWeight.SEMI_BOLD, 14));
        streetLabel.getStyleClass().add("compact-search-label");
        
        VBox streetSearchBox = new VBox(0);
        streetSearchBox.setAlignment(Pos.CENTER_LEFT);
        
        streetSearchField = new TextField();
        streetSearchField.setPromptText("Введіть назву вулиці...");
        streetSearchField.setPrefWidth(250);
        streetSearchField.getStyleClass().add("compact-search-field");
        
        streetSuggestionsList = new ListView<>();
        streetSuggestionsList.setPrefHeight(0);
        streetSuggestionsList.setMaxHeight(280);
        streetSuggestionsList.setVisible(false);
        streetSuggestionsList.getStyleClass().add("street-suggestions-list");
        
        streetSearchField.textProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal == null || newVal.isEmpty()) {
                streetSuggestionsList.setVisible(false);
                streetSuggestionsList.setPrefHeight(0);
                return;
            }
            
            String searchText = normalizeForStreetSearch(newVal);
            if (searchText.isEmpty()) {
                streetSuggestionsList.setVisible(false);
                streetSuggestionsList.setPrefHeight(0);
                return;
            }
            List<String> filtered = liftInfo.values().stream()
                .map(lift -> lift.length > 1 ? normalizeStreet(lift[1]) : "")
                .filter(street -> !street.isEmpty() && addressMatchesQuery(street, searchText))
                .distinct()
                .sorted()
                .limit(50)
                .collect(Collectors.toList());
            
            if (!filtered.isEmpty()) {
                streetSuggestionsList.getItems().setAll(filtered);
                streetSuggestionsList.setVisible(true);
                streetSuggestionsList.setPrefHeight(Math.min(filtered.size() * 28.0 + 8, 280));
            } else {
                streetSuggestionsList.setVisible(false);
                streetSuggestionsList.setPrefHeight(0);
            }
        });
        
        streetSuggestionsList.setOnMouseClicked(e -> {
            String selectedStreet = streetSuggestionsList.getSelectionModel().getSelectedItem();
            if (selectedStreet != null && !selectedStreet.isEmpty()) {
                performStreetSearch(selectedStreet);
                streetSearchField.clear();
                streetSuggestionsList.setVisible(false);
                streetSuggestionsList.setPrefHeight(0);
            }
        });
        
        streetSearchField.setOnAction(e -> {
            String text = streetSearchField.getText();
            if (text != null && !text.isEmpty()) {
                performStreetSearch(text);
                streetSearchField.clear();
                streetSuggestionsList.setVisible(false);
                streetSuggestionsList.setPrefHeight(0);
            }
        });
        
        streetSearchBox.getChildren().addAll(streetSearchField, streetSuggestionsList);
        
        Button searchBtn = createAccentButton("Знайти");
        ImageView searchIcon = createIcon("/search.png", 14);
        if (searchIcon != null) {
            searchBtn.setGraphic(searchIcon);
        }
        searchBtn.getStyleClass().add("compact-search-button");
        searchBtn.setOnAction(e -> performSearch());
        
        h.getChildren().addAll(l, searchField, streetLabel, streetSearchBox, searchBtn);
        return h;
    }
    
    private String normalizeStreet(String street) {
        if (street == null) return "";
        return street.trim().replaceAll("\\s+", " ");
    }

    /** Нормалізує адресу/запит для пошуку: нижній регістр, прибирає крапки/коми/№/лапки/тире, стискає пробіли. */
    private String normalizeForStreetSearch(String s) {
        if (s == null) return "";
        String low = s.toLowerCase();
        low = low.replace('ʼ', '\'').replace('’', '\'').replace('`', '\'');
        low = low.replaceAll("[\\.,;:\"'`№/()\\[\\]\\-–—]+", " ");
        low = low.replaceAll("\\s+", " ").trim();
        return low;
    }

    private boolean addressMatchesQuery(String address, String query) {
        String addr = normalizeForStreetSearch(address);
        String q = normalizeForStreetSearch(query);
        if (addr.isEmpty() || q.isEmpty()) return false;
        String[] tokens = q.split(" ");
        for (String t : tokens) {
            if (t.isEmpty()) continue;
            if (!addr.contains(t)) return false;
        }
        return true;
    }

    private void performStreetSearch(String street) {
        if (street == null || street.isEmpty()) return;
        street = normalizeStreet(street);
        if (street.isEmpty()) return;

        List<String> matchingLifts = new ArrayList<>();
        List<String> exactMatches = new ArrayList<>();
        String normQuery = normalizeForStreetSearch(street);
        for (Map.Entry<String, String[]> entry : liftInfo.entrySet()) {
            if (entry.getValue().length <= 1) continue;
            String dataStreet = normalizeStreet(entry.getValue()[1]);
            if (dataStreet.isEmpty()) continue;
            String normData = normalizeForStreetSearch(dataStreet);
            if (normData.equals(normQuery)) {
                exactMatches.add(entry.getKey());
            }
            if (addressMatchesQuery(dataStreet, street)) {
                matchingLifts.add(entry.getKey());
            }
        }
        if (!exactMatches.isEmpty()) {
            matchingLifts = exactMatches;
        }
        
        if (!matchingLifts.isEmpty()) {
            String foundLiftNum = matchingLifts.get(0);
            currentLiftIndex = liftList.indexOf(foundLiftNum);
            if (currentLiftIndex >= 0) {
                showLift(foundLiftNum);
                
                if (matchingLifts.size() > 1) {
                    lblFooter.setText("✨ Знайдено " + matchingLifts.size() + " ліфтів на вулиці " + street + 
                        " • Показано перший (№" + foundLiftNum + ")");
                }
            }
        } else {
            showAlert(Alert.AlertType.WARNING, "Не знайдено", "Ліфт на вулиці \"" + street + "\" не знайдено.");
        }
    }
    
    private void performSearch() {
        String num = normalizeLiftNumber(searchField.getText());
        if (num == null) {
            showAlert(Alert.AlertType.WARNING, "Помилка", "Допустимі формати номера: 65 або 65.00");
            return;
        }
        if (!liftInfo.containsKey(num)) {
            showAlert(Alert.AlertType.WARNING, "Не знайдено", "Ліфт №" + num + " не існує.");
        } else {
            currentLiftIndex = liftList.indexOf(num);
            showLift(num);
        }
    }

    private Pane buildInfoPanel() {
        VBox mainPanel = new VBox(6);
        mainPanel.setAlignment(Pos.CENTER_LEFT);

        Font fLabel = Font.font("Inter", FontWeight.SEMI_BOLD, 11);
        Font fValue = Font.font("Inter", FontWeight.MEDIUM, 11);

        lblLiftNum = new Label("—");
        lblLiftNum.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblLiftNum.getStyleClass().add("lift-number");
        lblLiftNum.setMinWidth(Region.USE_PREF_SIZE);

        lblStreet = new Label("—");
        lblStreet.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblStreet.getStyleClass().add("street-address");
        lblStreet.setMinWidth(Region.USE_PREF_SIZE);
        lblStreet.setWrapText(true);

        lblStatus = new Label("—");
        lblStatus.setFont(fValue);
        lblStatus.getStyleClass().add("label-value");
        lblStatus.setMinWidth(Region.USE_PREF_SIZE);

        lblAssigned = new Label("—");
        lblAssigned.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblAssigned.getStyleClass().add("street-address");
        lblAssigned.setMinWidth(Region.USE_PREF_SIZE);

        lblModel = new Label("—");
        lblModel.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblModel.getStyleClass().add("street-address");
        lblModel.setMinWidth(Region.USE_PREF_SIZE);
        lblModel.setWrapText(true);

        lblManufacturer = new Label("—");
        lblManufacturer.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblManufacturer.getStyleClass().add("street-address");
        lblManufacturer.setMinWidth(Region.USE_PREF_SIZE);
        lblManufacturer.setWrapText(true);

        lblCustomer = new Label("—");
        lblCustomer.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblCustomer.getStyleClass().add("street-address");
        lblCustomer.setMinWidth(Region.USE_PREF_SIZE);
        lblCustomer.setWrapText(true);

        lblOrganization = new Label("—");
        lblOrganization.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblOrganization.getStyleClass().add("street-address");
        lblOrganization.setMinWidth(Region.USE_PREF_SIZE);
        lblOrganization.setWrapText(true);

        lblFactoryNumber = new Label("—");
        lblFactoryNumber.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblFactoryNumber.getStyleClass().add("street-address");
        lblFactoryNumber.setMinWidth(Region.USE_PREF_SIZE);
        lblFactoryNumber.setWrapText(true);

        lblPrice = new Label("—");
        lblPrice.setFont(Font.font("Inter", FontWeight.BOLD, 13));
        lblPrice.getStyleClass().add("street-address");
        lblPrice.setMinWidth(Region.USE_PREF_SIZE);
        lblPrice.setWrapText(true);

        lblStatus.textProperty().addListener((obs, old, val) -> {
            lblStatus.getStyleClass().removeAll("status-red", "status-orange", "status-green");
            if (val != null) {
                String status = val.toLowerCase();
                if (status.contains("знятий") || status.contains("не працює")) lblStatus.getStyleClass().add("status-red");
                else if (status.contains("ремонт")) lblStatus.getStyleClass().add("status-orange");
                else lblStatus.getStyleClass().add("status-green");
            }
        });

        FlowPane liftDataRow1 = new FlowPane(12, 4);
        liftDataRow1.setAlignment(Pos.CENTER_LEFT);
        liftDataRow1.setPadding(new Insets(6, 12, 2, 12));
        liftDataRow1.getStyleClass().add("lift-info-card");
        Label liftLbl = createLabelWithIcon("Ліфт №:", "/elevator.png", 12, fLabel);
        Label streetLbl = createLabelWithIcon("Вулиця:", "/location.png", 12, fLabel);
        Label assignedLbl = createLabelWithIcon("Закріплений:", "/human.png", 12, fLabel);
        for (Label l : new Label[]{liftLbl, streetLbl, assignedLbl}) l.setMinWidth(Region.USE_PREF_SIZE);
        liftDataRow1.getChildren().addAll(liftLbl, lblLiftNum, streetLbl, lblStreet, assignedLbl, lblAssigned);
        VBox.setVgrow(liftDataRow1, Priority.NEVER);

        FlowPane liftDataRow2 = new FlowPane(12, 4);
        liftDataRow2.setAlignment(Pos.CENTER_LEFT);
        liftDataRow2.setPadding(new Insets(2, 12, 2, 12));
        liftDataRow2.getStyleClass().add("lift-info-card");
        Label statusLbl = createLabelWithIcon("Статус:", "/status.png", 12, fLabel);
        Label modelLbl = createLabelWithIcon("Модель:", "/elevator.png", 12, fLabel);
        Label manufacturerLbl = createLabelWithIcon("Виробник:", "/elevator.png", 12, fLabel);
        for (Label l : new Label[]{statusLbl, modelLbl, manufacturerLbl}) l.setMinWidth(Region.USE_PREF_SIZE);
        liftDataRow2.getChildren().addAll(statusLbl, lblStatus, modelLbl, lblModel, manufacturerLbl, lblManufacturer);
        VBox.setVgrow(liftDataRow2, Priority.NEVER);

        FlowPane liftDataRow3 = new FlowPane(12, 4);
        liftDataRow3.setAlignment(Pos.CENTER_LEFT);
        liftDataRow3.setPadding(new Insets(2, 12, 2, 12));
        liftDataRow3.getStyleClass().add("lift-info-card");
        Label customerLbl = createLabelWithIcon("Замовник:", "/human.png", 12, fLabel);
        Label organizationLbl = createLabelWithIcon("Організація:", "/elevator.png", 12, fLabel);
        for (Label l : new Label[]{customerLbl, organizationLbl}) l.setMinWidth(Region.USE_PREF_SIZE);
        liftDataRow3.getChildren().addAll(customerLbl, lblCustomer, organizationLbl, lblOrganization);
        VBox.setVgrow(liftDataRow3, Priority.NEVER);

        FlowPane liftDataRow4 = new FlowPane(12, 4);
        liftDataRow4.setAlignment(Pos.CENTER_LEFT);
        liftDataRow4.setPadding(new Insets(2, 12, 6, 12));
        liftDataRow4.getStyleClass().add("lift-info-card");
        Label factoryNumberLbl = createLabelWithIcon("Заводський номер:", "/elevator.png", 12, fLabel);
        Label priceLbl = createLabelWithIcon("Ціна:", "/work.png", 12, fLabel);
        for (Label l : new Label[]{factoryNumberLbl, priceLbl}) l.setMinWidth(Region.USE_PREF_SIZE);
        liftDataRow4.getChildren().addAll(factoryNumberLbl, lblFactoryNumber, priceLbl, lblPrice);
        VBox.setVgrow(liftDataRow4, Priority.NEVER);

        FlowPane functionalityPanel = new FlowPane(8, 4);
        functionalityPanel.setAlignment(Pos.CENTER_LEFT);
        functionalityPanel.setPadding(new Insets(6, 10, 6, 10));
        functionalityPanel.getStyleClass().add("functionality-panel");

        Label functionalityTitle = createLabelWithIcon("Швидкі дії", "/work.png", 12, Font.font("Inter", FontWeight.BOLD, 11));
        functionalityTitle.getStyleClass().add("functionality-title");
        functionalityTitle.setMinWidth(Region.USE_PREF_SIZE);

        Button prev = createButton("");
        ImageView leftIcon = createIcon("/left.png", 12);
        if (leftIcon != null) prev.setGraphic(leftIcon);
        prev.setOnAction(e -> showPrev());
        prev.getStyleClass().add("small-nav-button");
        prev.setTooltip(new Tooltip("Попередній ліфт"));

        Button next = createButton("");
        ImageView rightIcon = createIcon("/right.png", 12);
        if (rightIcon != null) next.setGraphic(rightIcon);
        next.setOnAction(e -> showNext());
        next.getStyleClass().add("small-nav-button");
        next.setTooltip(new Tooltip("Наступний ліфт"));

        Button addLift = createAccentButton("Додати ліфт");
        ImageView plusIcon = createIcon("/plus.png", 12);
        if (plusIcon != null) addLift.setGraphic(plusIcon);
        addLift.setOnAction(e -> openLiftDialog());
        addLift.setMinWidth(Region.USE_PREF_SIZE);

        Button addJob = createAccentButton("Додати роботу");
        ImageView workIcon = createIcon("/work.png", 12);
        if (workIcon != null) addJob.setGraphic(workIcon);
        addJob.setOnAction(e -> openJobDialog());
        addJob.setMinWidth(Region.USE_PREF_SIZE);

        Button editLift = createButton("Редагувати ліфт");
        ImageView editIcon = createIcon("/edit.png", 12);
        if (editIcon != null) editLift.setGraphic(editIcon);
        editLift.setOnAction(e -> editLiftInfo());
        editLift.getStyleClass().add("btn-accent");
        editLift.setMinWidth(Region.USE_PREF_SIZE);

        Button deleteLift = createButton("Видалити ліфт");
        ImageView deleteIcon = createIcon("/delete.png", 12);
        if (deleteIcon != null) deleteLift.setGraphic(deleteIcon);
        deleteLift.setOnAction(e -> deleteLift());
        deleteLift.getStyleClass().add("btn-danger");
        deleteLift.setMinWidth(Region.USE_PREF_SIZE);

        Button exportPdf = createAccentButton("Експорт в PDF");
        exportPdf.setOnAction(e -> exportToPdf());
        exportPdf.getStyleClass().add("btn-accent");
        exportPdf.setMinWidth(Region.USE_PREF_SIZE);

        Button reportsBtn = createAccentButton("Звіти");
        ImageView reportIcon = createIcon("/work.png", 12);
        if (reportIcon != null) reportsBtn.setGraphic(reportIcon);
        reportsBtn.setOnAction(e -> openReportsDialog());
        reportsBtn.getStyleClass().add("btn-accent");
        reportsBtn.setMinWidth(Region.USE_PREF_SIZE);

        Button lastReportBtn = createButton("Останній звіт");
        ImageView lastReportIcon = createIcon("/work.png", 12);
        if (lastReportIcon != null) lastReportBtn.setGraphic(lastReportIcon);
        lastReportBtn.setOnAction(e -> openLastReport());
        lastReportBtn.getStyleClass().add("btn-accent");
        lastReportBtn.setMinWidth(Region.USE_PREF_SIZE);
        lastReportBtn.setTooltip(new Tooltip("Відкрити останній сформований звіт"));

        functionalityPanel.getChildren().addAll(
            functionalityTitle, prev, next, addLift, addJob, editLift, deleteLift, exportPdf, reportsBtn, lastReportBtn
        );
        VBox.setVgrow(functionalityPanel, Priority.NEVER);

        mainPanel.getChildren().addAll(liftDataRow1, liftDataRow2, liftDataRow3, liftDataRow4, functionalityPanel);
        return mainPanel;
    }

    private void addInfoRow(GridPane g, String text, Label val, int c, int r, Font f, String iconPath) {
        Label lbl = createLabelWithIcon(text, iconPath, 20, f);
        lbl.getStyleClass().add("field-label");
        GridPane.setConstraints(lbl, c * 2, r); 
        GridPane.setConstraints(val, c * 2 + 1, r);
        g.getChildren().addAll(lbl, val);
    }

    private void addInfoRow(GridPane g, String text, Label val, int c, int r, Font f) {
        addInfoRow(g, text, val, c, r, f, null);
    }

    private VBox createLabeledFieldRow(String labelText, Node control, Font labelFont, String labelStyleClass) {
        Label lbl = new Label(labelText);
        lbl.setFont(labelFont);
        lbl.setWrapText(true);
        lbl.setMaxWidth(Double.MAX_VALUE);
        lbl.getStyleClass().add(labelStyleClass);
        if (control instanceof Region region) {
            region.setMaxWidth(Double.MAX_VALUE);
        }
        VBox row = new VBox(4, lbl, control);
        row.setFillWidth(true);
        row.setMaxWidth(Double.MAX_VALUE);
        return row;
    }

    private VBox createReportFilterRow(String labelText, Node control, Font labelFont) {
        return createLabeledFieldRow(labelText, control, labelFont, "report-filter-label");
    }

    private VBox createFormFieldRow(String labelText, Node control) {
        return createLabeledFieldRow(labelText, control,
            Font.font("Inter", FontWeight.MEDIUM, 14), "dialog-form-label");
    }

    private void centerStageOnOwner(Stage stage) {
        javafx.stage.Window owner = stage.getOwner();
        if (owner == null || !owner.isShowing()) {
            stage.centerOnScreen();
            return;
        }
        stage.sizeToScene();
        double w = stage.getWidth();
        double h = stage.getHeight();
        stage.setX(owner.getX() + Math.max(0, (owner.getWidth() - w) / 2));
        stage.setY(owner.getY() + Math.max(0, (owner.getHeight() - h) / 2));
    }

    private Pane buildFilterPanel() {
        HBox filterRow = new HBox(10);
        filterRow.setAlignment(Pos.CENTER_LEFT);
        filterRow.setPadding(new Insets(8, 16, 8, 16));
        filterRow.getStyleClass().add("compact-filter-row");
        
        Label yearLabel = createLabelWithIcon("Рік:", "/calendar.png", 14, Font.font("Inter", FontWeight.SEMI_BOLD, 12));
        yearLabel.getStyleClass().add("compact-filter-label");
        
        cbYear = new ComboBox<>(); 
        cbYear.setPrefWidth(120); 
        cbYear.setOnAction(e -> applyFilters());
        cbYear.getStyleClass().add("compact-filter-combo");
        cbYear.valueProperty().addListener((obs, oldVal, newVal) -> {
            applyFilters();
        });
        
        Label dateLabel = createLabelWithIcon("Дата:", "/calendar.png", 14, Font.font("Inter", FontWeight.SEMI_BOLD, 12));
        dateLabel.getStyleClass().add("compact-filter-label");
        
        dpDateFilter = new DatePicker();
        dpDateFilter.setPrefWidth(180);
        dpDateFilter.setPromptText("Дата...");
        dpDateFilter.setEditable(true);
        dpDateFilter.getStyleClass().add("compact-form-field");
        dpDateFilter.valueProperty().addListener((obs, oldVal, newVal) -> {
            applyFilters();
        });
        
        Label performerLabel = createLabelWithIcon("Виконавець:", "/human.png", 14, Font.font("Inter", FontWeight.SEMI_BOLD, 12));
        performerLabel.getStyleClass().add("compact-filter-label");
        
        cbPerformer = new ComboBox<>();
        cbPerformer.setPrefWidth(150);
        cbPerformer.setPromptText("Виконавець...");
        cbPerformer.setOnAction(e -> applyFilters());
        cbPerformer.getStyleClass().add("compact-filter-combo");
        cbPerformer.valueProperty().addListener((obs, oldVal, newVal) -> {
            applyFilters();
        });
        
        Button clearFiltersBtn = createButton("Очистити");
        ImageView clearIcon = createIcon("/delete.png", 14);
        if (clearIcon != null) {
            clearFiltersBtn.setGraphic(clearIcon);
        }
        clearFiltersBtn.getStyleClass().add("compact-clear-button");
        clearFiltersBtn.setOnAction(e -> clearFilters());
        
        filterRow.getChildren().addAll(yearLabel, cbYear, dateLabel, dpDateFilter, performerLabel, cbPerformer, clearFiltersBtn);
        return filterRow;
    }

    private ImageView createIcon(String iconPath, int size) {
        try {
            javafx.scene.image.Image icon = new javafx.scene.image.Image(getClass().getResourceAsStream(iconPath));
            ImageView imageView = new ImageView(icon);
            imageView.setFitWidth(size);
            imageView.setFitHeight(size);
            imageView.setPreserveRatio(true);
            return imageView;
        } catch (Exception ex) {
            return null;
        }
    }
    
    private Label createLabelWithIcon(String text, String iconPath, int iconSize, Font font) {
        Label label = new Label();
        label.setFont(font);
        
        ImageView icon = createIcon(iconPath, iconSize);
        if (icon != null) {
            label.setGraphic(icon);
            label.setText(" " + text); // Додаємо пробіл перед текстом
        } else {
            label.setText(text); // Fallback до тексту без іконки
        }
        
        return label;
    }
    private ListView<Node> buildCardList() {
        listView = new ListView<>();
        listView.setPlaceholder(new Label("Немає даних."));
        VBox.setVgrow(listView, Priority.ALWAYS);
        listView.setPrefHeight(500); // Мінімальна висота
        listView.setMaxHeight(Double.MAX_VALUE); // Максимальна висота
        return listView;
    }

    private void rebuildTable(String yearFilter, java.time.LocalDate dateFilter, String performerFilter) {
        ObservableList<Node> nodes = FXCollections.observableArrayList();
        
        List<String[]> filteredActions = currentActions.stream()
            .filter(action -> {
                if (yearFilter != null && !yearFilter.isEmpty()) {
                    String actionYear = extractYear(action[1]);
                    if (!yearFilter.equals(actionYear)) return false;
                }
                
                if (dateFilter != null) {
                    try {
                        java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
                        java.time.LocalDate actionDate = java.time.LocalDate.parse(action[1], formatter);
                        if (!dateFilter.equals(actionDate)) return false;
                    } catch (Exception e) {
                        return false; // Якщо дата не в правильному форматі, виключаємо
                    }
                }
                
                if (performerFilter != null && !performerFilter.isEmpty()) {
                    if (!performerFilter.equals(action[5])) return false;
                }
                
                return true;
            })
            .collect(Collectors.toList());
        
        Map<String, List<String[]>> grouped = filteredActions.stream()
                .collect(Collectors.groupingBy(r -> extractYear(r[1]), TreeMap::new, Collectors.toList()));
        List<String> years = new ArrayList<>(grouped.keySet());
        Collections.reverse(years);
        
        int fontSizeHeader = Math.max(10, (int) Math.round(13 * zoomLevel));
        int fontSizeCell = Math.max(9, (int) Math.round(12 * zoomLevel));
        double padV = Math.round(5 * zoomLevel);
        double padH = Math.round(12 * zoomLevel);

        for (String y : years) {
            Label header = createLabelWithIcon((y.isEmpty() ? "Без року" : y), "/calendar.png", Math.max(8, (int)(12 * zoomLevel)), Font.font("Inter", FontWeight.BOLD, fontSizeHeader));
            header.getStyleClass().add("year-header");
            header.setPadding(new Insets(padV, 0, 4 * zoomLevel, 0));
            nodes.add(header);
            
            HBox tableHeader = new HBox(8);
            tableHeader.setPadding(new Insets(3 * zoomLevel, padH, 3 * zoomLevel, padH));
            tableHeader.setAlignment(Pos.CENTER_LEFT);
            tableHeader.getStyleClass().add("table-header");
            
            Label dateHeader = new Label("Дата");
            dateHeader.setFont(Font.font("Inter", FontWeight.BOLD, fontSizeCell));
            dateHeader.getStyleClass().add("table-header-cell");
            dateHeader.setMinWidth(140);
            dateHeader.setPrefWidth(140);
            
            Label timeHeader = new Label("Час");
            timeHeader.setFont(Font.font("Inter", FontWeight.BOLD, fontSizeCell));
            timeHeader.getStyleClass().add("table-header-cell");
            timeHeader.setMinWidth(90);
            timeHeader.setPrefWidth(90);
            
            Label jobHeader = new Label("Робота");
            jobHeader.setFont(Font.font("Inter", FontWeight.BOLD, fontSizeCell));
            jobHeader.getStyleClass().addAll("table-header-cell", "job-cell");
            jobHeader.setMinWidth(200);
            jobHeader.setMaxWidth(300);
            HBox.setHgrow(jobHeader, Priority.SOMETIMES);
            
            Label workerHeader = new Label("Виконавець");
            workerHeader.setFont(Font.font("Inter", FontWeight.BOLD, fontSizeCell));
            workerHeader.getStyleClass().add("table-header-cell");
            workerHeader.setMinWidth(150);
            workerHeader.setPrefWidth(150);
            
            Label actionsHeader = new Label("Дії");
            actionsHeader.setFont(Font.font("Inter", FontWeight.BOLD, fontSizeCell));
            actionsHeader.getStyleClass().add("table-header-cell");
            actionsHeader.setMinWidth(80);
            actionsHeader.setMaxWidth(80);
            
            tableHeader.getChildren().addAll(dateHeader, timeHeader, jobHeader, workerHeader, actionsHeader);
            nodes.add(tableHeader);
            
            List<String[]> yearActions = grouped.get(y);
            yearActions.sort((a1, a2) -> {
                try {
                    java.time.LocalDate date1 = parseDate(a1[1]);
                    java.time.LocalDate date2 = parseDate(a2[1]);
                    if (date1 == null && date2 == null) return 0;
                    if (date1 == null) return 1; // Без дати в кінець
                    if (date2 == null) return -1;
                    int dateCompare = date2.compareTo(date1);
                    if (dateCompare != 0) return dateCompare;
                    if (a1.length > 3 && a2.length > 3 && !a1[3].isEmpty() && !a2[3].isEmpty()) {
                        return a2[3].compareTo(a1[3]); // Найновіший час першим
                    }
                    return 0;
                } catch (Exception e) {
                    return 0;
                }
            });
            for (String[] action : yearActions) {
                nodes.add(makeTableRow(action));
            }
        }
        listView.setItems(nodes);
    }

    private HBox makeTableRow(String[] r) {
        int fs = Math.max(9, (int) Math.round(12 * zoomLevel));
        double rowMinH = Math.max(20, 28 * zoomLevel);
        double pad = Math.round(4 * zoomLevel);
        double padH = Math.round(10 * zoomLevel);
        int iconSize = Math.max(12, (int) Math.round(18 * zoomLevel));

        HBox row = new HBox(8);
        row.setPadding(new Insets(pad, padH, pad, padH));
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("table-row");
        row.setMinHeight(rowMinH);
        row.setPrefHeight(-1);
        row.setMaxWidth(Double.MAX_VALUE);

        Font rowFont = Font.font("Inter", FontWeight.MEDIUM, fs);

        Label dateCol = new Label(r[1] + " (" + r[2] + ")");
        dateCol.setFont(rowFont);
        dateCol.getStyleClass().add("table-cell");
        dateCol.setMinWidth(140);
        dateCol.setPrefWidth(140);
        dateCol.setWrapText(true);

        Label timeCol = new Label(r[3]);
        timeCol.setFont(rowFont);
        timeCol.getStyleClass().add("table-cell");
        timeCol.setMinWidth(90);
        timeCol.setPrefWidth(90);

        Label jobCol = new Label(r[4]);
        jobCol.setFont(rowFont);
        jobCol.getStyleClass().addAll("table-cell", "job-cell");
        jobCol.setWrapText(true);
        jobCol.setMinWidth(200);
        jobCol.setMaxWidth(300);
        HBox.setHgrow(jobCol, Priority.SOMETIMES);

        Label workerCol = new Label(r[5]);
        workerCol.setFont(rowFont);
        workerCol.getStyleClass().add("table-cell");
        workerCol.setMinWidth(150);
        workerCol.setPrefWidth(150);
        workerCol.setWrapText(true);

        HBox actionsCol = new HBox(8);
        actionsCol.setAlignment(Pos.CENTER);
        actionsCol.setMinWidth(80);
        actionsCol.setMaxWidth(80);

        Button editBtn = new Button();
        editBtn.getStyleClass().add("action-btn-small");
        editBtn.setTooltip(new Tooltip("Редагувати роботу"));
        editBtn.setOnAction(e -> editWork(normalizeActionRow(r)));
        try {
            javafx.scene.image.Image editIcon = new javafx.scene.image.Image(getClass().getResourceAsStream("/edit.png"));
            ImageView editImageView = new ImageView(editIcon);
            editImageView.setFitWidth(iconSize);
            editImageView.setFitHeight(iconSize);
            editImageView.setPreserveRatio(true);
            editBtn.setGraphic(editImageView);
        } catch (Exception ex) {
            editBtn.setText("✏️");
        }

        Button deleteBtn = new Button();
        deleteBtn.getStyleClass().add("action-btn-small");
        deleteBtn.setTooltip(new Tooltip("Видалити роботу"));
        deleteBtn.setOnAction(e -> deleteWork(normalizeActionRow(r)));
        try {
            javafx.scene.image.Image deleteIcon = new javafx.scene.image.Image(getClass().getResourceAsStream("/delete.png"));
            ImageView deleteImageView = new ImageView(deleteIcon);
            deleteImageView.setFitWidth(iconSize);
            deleteImageView.setFitHeight(iconSize);
            deleteImageView.setPreserveRatio(true);
            deleteBtn.setGraphic(deleteImageView);
        } catch (Exception ex) {
            deleteBtn.setText("🗑️");
        }

        actionsCol.getChildren().addAll(editBtn, deleteBtn);
        row.getChildren().addAll(dateCol, timeCol, jobCol, workerCol, actionsCol);
        return row;
    }

    private void showLift(String num) {
        String[] info = liftInfo.get(num); if (info == null) return;
        lblLiftNum.setText(info[0]); lblStreet.setText(info[1].isEmpty() ? "—" : info[1]);
        String status = info[2].isEmpty() ? "Активний" : info[2];
        lblStatus.setText(status);
        lblAssigned.setText(info[3].isEmpty() ? "—" : info[3]);
        lblModel.setText(info.length > 4 && info[4] != null && !info[4].isEmpty() ? info[4] : "—");
        lblManufacturer.setText(info.length > 5 && info[5] != null && !info[5].isEmpty() ? info[5] : "—");
        lblCustomer.setText(info.length > 6 && info[6] != null && !info[6].isEmpty() ? info[6] : "—");
        lblOrganization.setText(info.length > 7 && info[7] != null && !info[7].isEmpty() ? info[7] : "—");
        lblFactoryNumber.setText(info.length > 8 && info[8] != null && !info[8].isEmpty() ? info[8] : "—");
        lblPrice.setText(info.length > 9 && info[9] != null && !info[9].isEmpty() ? info[9] : "—");
        currentActions = liftActions.getOrDefault(num, new ArrayList<>());
        refreshFilters(); 
        rebuildTable(null, null, null);
        lblFooter.setText("✨ Дані для ліфта №" + num + " • " + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm, dd-MM-yyyy")));
    }

    private void refreshFilters() {
        Set<String> years = currentActions.stream().map(r -> extractYear(r[1])).filter(y -> !y.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
        List<String> yearList = new ArrayList<>(); 
        yearList.add("Усі");
        yearList.addAll(years.stream().sorted(Comparator.reverseOrder()).toList());
        cbYear.setItems(FXCollections.observableArrayList(yearList));
        cbYear.getSelectionModel().selectFirst();
        
        Set<String> performers = currentActions.stream()
                .map(r -> r[5])
                .filter(p -> p != null && !p.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
        List<String> performerList = new ArrayList<>();
        performerList.add("Усі");
        performerList.addAll(performers);
        cbPerformer.setItems(FXCollections.observableArrayList(performerList));
        cbPerformer.getSelectionModel().selectFirst();
    }

    private void applyFilters() {
        String selectedYear = cbYear.getValue();
        java.time.LocalDate selectedDate = dpDateFilter.getValue();
        String selectedPerformer = cbPerformer.getValue();
        
        if ("Усі".equals(selectedYear)) {
            selectedYear = null;
        }
        if ("Усі".equals(selectedPerformer)) {
            selectedPerformer = null;
        }
        
        rebuildTable(selectedYear, selectedDate, selectedPerformer);
    }
    
    private void clearFilters() {
        cbYear.getSelectionModel().selectFirst(); // Встановлюємо "Усі"
        dpDateFilter.setValue(null);
        cbPerformer.getSelectionModel().selectFirst(); // Встановлюємо "Усі"
        rebuildTable(null, null, null);
    }

    private void showPrev() { if (liftList.isEmpty()) return;
        currentLiftIndex = (currentLiftIndex - 1 + liftList.size()) % liftList.size();
        showLift(liftList.get(currentLiftIndex)); }
    private void showNext() { if (liftList.isEmpty()) return;
        currentLiftIndex = (currentLiftIndex + 1) % liftList.size();
        showLift(liftList.get(currentLiftIndex)); }

    private void applyZoom(int direction) {
        double newZoom = direction > 0
            ? Math.min(ZOOM_MAX, zoomLevel + ZOOM_STEP)
            : Math.max(ZOOM_MIN, zoomLevel - ZOOM_STEP);
        newZoom = Math.round(newZoom * 10) / 10.0;
        if (newZoom == zoomLevel) return;
        zoomLevel = newZoom;
        applyZoomToInfoPanel();
        if (centerContentVBox != null) {
            int fs = Math.max(10, (int) Math.round(14 * zoomLevel));
            centerContentVBox.setStyle("-fx-font-size: " + fs + "px;");
        }
        applyFilters();
        zoomLabel.setText((int) Math.round(zoomLevel * 100) + "%");
    }

    private void applyZoomToInfoPanel() {
        int fsLabel = Math.max(9, (int) Math.round(11 * zoomLevel));
        int fsValue = Math.max(10, (int) Math.round(13 * zoomLevel));
        lblLiftNum.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblStreet.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblStatus.setFont(Font.font("Inter", FontWeight.MEDIUM, fsLabel));
        lblAssigned.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblModel.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblManufacturer.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblFactoryNumber.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
        lblPrice.setFont(Font.font("Inter", FontWeight.BOLD, fsValue));
    }

    
    private void editLiftInfo() {
        String currentLift = lblLiftNum.getText();
        if (currentLift == null || currentLift.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Попередження", "Спочатку виберіть ліфт для редагування!");
            return;
        }
        
        String[] liftData = liftInfo.get(currentLift);
        if (liftData == null) {
            showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося знайти дані про ліфт!");
            return;
        }
        
        Stage dialogStage = new Stage();
        dialogStage.initOwner(lblLiftNum.getScene().getWindow());
        dialogStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.TOP_LEFT);
        card.getStyleClass().add("dialog-card");

        Label title = createLabelWithIcon("Редагувати ліфт", "/elevator.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 17));
        title.getStyleClass().addAll("label", "title");

        List<String> assignedList = liftInfo.values().stream()
            .map(i -> i.length > 3 ? i[3] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> models = liftInfo.values().stream()
            .map(i -> i.length > 4 ? i[4] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> manufacturers = liftInfo.values().stream()
            .map(i -> i.length > 5 ? i[5] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> customers = liftInfo.values().stream()
            .map(i -> i.length > 6 ? i[6] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> organizations = liftInfo.values().stream()
            .map(i -> i.length > 7 ? i[7] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> factoryNumbers = liftInfo.values().stream()
            .map(i -> i.length > 8 ? i[8] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> prices = liftInfo.values().stream()
            .map(i -> i.length > 9 ? i[9] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());

        VBox form = new VBox(10);
        form.setFillWidth(true);

        TextField tfLift = new TextField();
        tfLift.setPromptText("Номер ліфта (наприклад 65 або 65.00)...");
        tfLift.setPrefWidth(200);
        tfLift.getStyleClass().add("form-field");
        tfLift.setText(liftData[0]);

        TextField tfStreet = new TextField();
        tfStreet.setPromptText("Адреса...");
        tfStreet.setPrefWidth(200);
        tfStreet.getStyleClass().add("form-field");
        tfStreet.setText(liftData[1]);

        ComboBox<String> cbStatus = new ComboBox<>();
        cbStatus.getItems().addAll("Активний", "Неактивний");
        cbStatus.setPrefWidth(200);
        cbStatus.getStyleClass().add("form-field");
        String statusVal = liftData.length > 2 && liftData[2] != null ? liftData[2].trim() : "";
        cbStatus.setValue(statusVal.equalsIgnoreCase("Неактивний") ? "Неактивний" : "Активний");

        ComboBox<String> cbAssigned = new ComboBox<>();
        cbAssigned.setPromptText("Оберіть або введіть виконавця...");
        cbAssigned.getItems().add("");
        cbAssigned.getItems().addAll(assignedList);
        cbAssigned.setEditable(true);
        cbAssigned.setPrefWidth(200);
        cbAssigned.getStyleClass().add("form-field");
        cbAssigned.getEditor().setText(liftData.length > 3 && liftData[3] != null ? liftData[3] : "");

        ComboBox<String> cbModel = new ComboBox<>();
        cbModel.setPromptText("Оберіть або введіть модель...");
        cbModel.getItems().add("");
        cbModel.getItems().addAll(models);
        cbModel.setEditable(true);
        cbModel.setPrefWidth(200);
        cbModel.getStyleClass().add("form-field");
        cbModel.getEditor().setText(liftData.length > 4 && liftData[4] != null ? liftData[4] : "");

        ComboBox<String> cbManufacturer = new ComboBox<>();
        cbManufacturer.setPromptText("Оберіть або введіть виробника...");
        cbManufacturer.getItems().add("");
        cbManufacturer.getItems().addAll(manufacturers);
        cbManufacturer.setEditable(true);
        cbManufacturer.setPrefWidth(200);
        cbManufacturer.getStyleClass().add("form-field");
        cbManufacturer.getEditor().setText(liftData.length > 5 && liftData[5] != null ? liftData[5] : "");

        ComboBox<String> cbCustomer = new ComboBox<>();
        cbCustomer.setPromptText("Оберіть або введіть замовника...");
        cbCustomer.getItems().add("");
        cbCustomer.getItems().addAll(customers);
        cbCustomer.setEditable(true);
        cbCustomer.setPrefWidth(200);
        cbCustomer.getStyleClass().add("form-field");
        cbCustomer.getEditor().setText(liftData.length > 6 && liftData[6] != null ? liftData[6] : "");

        ComboBox<String> cbOrganization = new ComboBox<>();
        cbOrganization.setPromptText("Оберіть або введіть організацію...");
        cbOrganization.getItems().add("");
        cbOrganization.getItems().addAll(organizations);
        cbOrganization.setEditable(true);
        cbOrganization.setPrefWidth(200);
        cbOrganization.getStyleClass().add("form-field");
        cbOrganization.getEditor().setText(liftData.length > 7 && liftData[7] != null ? liftData[7] : "");

        ComboBox<String> cbFactoryNumber = new ComboBox<>();
        cbFactoryNumber.setPromptText("Введіть заводський номер...");
        cbFactoryNumber.getItems().add("");
        cbFactoryNumber.getItems().addAll(factoryNumbers);
        cbFactoryNumber.setEditable(true);
        cbFactoryNumber.setPrefWidth(200);
        cbFactoryNumber.getStyleClass().add("form-field");
        cbFactoryNumber.getEditor().setText(liftData.length > 8 && liftData[8] != null ? liftData[8] : "");

        ComboBox<String> cbPrice = new ComboBox<>();
        cbPrice.setPromptText("Введіть ціну...");
        cbPrice.getItems().add("");
        cbPrice.getItems().addAll(prices);
        cbPrice.setEditable(true);
        cbPrice.setPrefWidth(200);
        cbPrice.getStyleClass().add("form-field");
        cbPrice.getEditor().setText(liftData.length > 9 && liftData[9] != null ? liftData[9] : "");

        form.getChildren().addAll(
            createFormFieldRow("Номер ліфта", tfLift),
            createFormFieldRow("Адреса", tfStreet),
            createFormFieldRow("Статус", cbStatus),
            createFormFieldRow("Закріплений за", cbAssigned),
            createFormFieldRow("Модель", cbModel),
            createFormFieldRow("Виробник", cbManufacturer),
            createFormFieldRow("Замовник", cbCustomer),
            createFormFieldRow("Організація", cbOrganization),
            createFormFieldRow("Заводський номер", cbFactoryNumber),
            createFormFieldRow("Ціна", cbPrice)
        );
        bindEnterToNextField(tfLift, tfStreet, cbStatus, cbAssigned, cbModel, cbManufacturer, cbCustomer, cbOrganization, cbFactoryNumber, cbPrice);
        for (ComboBox<String> cb : java.util.List.of(cbStatus, cbAssigned, cbModel, cbManufacturer, cbCustomer, cbOrganization, cbFactoryNumber, cbPrice)) {
            setupComboBoxKeyboardNav(cb);
        }

        HBox btnBox = new HBox(15);
        btnBox.setAlignment(Pos.CENTER_RIGHT);

        Button cancelBtn = new Button("Відміна");
        cancelBtn.getStyleClass().add("btn-ghost");
        cancelBtn.setOnAction(e -> dialogStage.close());

        Button saveBtn = new Button("Зберегти зміни");
        saveBtn.getStyleClass().add("btn-accent");
        saveBtn.setOnAction(e -> {
            String num = normalizeLiftNumber(tfLift.getText());
            if (num == null) {
                showAlert(Alert.AlertType.WARNING, "Помилка", "Допустимі формати номера: 65 або 65.00");
                return;
            }
            String street = tfStreet.getText().trim();
            String status = cbStatus.getValue() != null ? cbStatus.getValue().trim() : "Активний";
            String assigned = cbAssigned.getEditor().getText() != null ? cbAssigned.getEditor().getText().trim() : "";
            String model = cbModel.getEditor().getText() != null ? cbModel.getEditor().getText().trim() : "";
            String manufacturer = cbManufacturer.getEditor().getText() != null ? cbManufacturer.getEditor().getText().trim() : "";
            String customer = cbCustomer.getEditor().getText() != null ? cbCustomer.getEditor().getText().trim() : "";
            String organization = cbOrganization.getEditor().getText() != null ? cbOrganization.getEditor().getText().trim() : "";
            String factoryNumber = cbFactoryNumber.getEditor().getText() != null ? cbFactoryNumber.getEditor().getText().trim() : "";
            String price = cbPrice.getEditor().getText() != null ? cbPrice.getEditor().getText().trim() : "";

            if (num.equals(currentLift)) {
                String[] prev = liftInfo.get(currentLift);
                String[] prevCopy = prev != null ? prev.clone() : null;
                liftInfo.put(currentLift, new String[]{currentLift, street, status, assigned, model, manufacturer, customer, organization, factoryNumber, price});
                showLift(currentLift);
                dialogStage.close();
                gistExecutor.execute(() -> {
                    boolean ok = CloudStorage.upsertLiftToFirestore(liftInfo.get(currentLift));
                    Platform.runLater(() -> {
                        if (ok) {
                            lastSaveToGistTime = System.currentTimeMillis();
                            lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                            showToast("Дані про ліфт успішно оновлено!");
                        } else {
                            if (prevCopy != null) liftInfo.put(currentLift, prevCopy);
                            showLift(currentLift);
                            showAlert(Alert.AlertType.WARNING, "Помилка",
                                "Не вдалося зберегти зміни в базу." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                        }
                    });
                });
                return;
            }

            if (liftInfo.containsKey(num)) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Ліфт №" + num + " вже існує! Оберіть інший номер.");
                return;
            }

            String oldNum = currentLift;
            String[] oldLiftRow = liftInfo.get(oldNum);
            String[] oldLiftCopy = oldLiftRow != null ? oldLiftRow.clone() : null;

            List<String[]> oldActions = liftActions.get(oldNum);
            List<String[]> oldActionsCopy = new ArrayList<>();
            if (oldActions != null) {
                for (String[] w : oldActions) oldActionsCopy.add(w != null ? w.clone() : null);
            }

            liftInfo.remove(currentLift);
            liftInfo.put(num, new String[]{num, street, status, assigned, model, manufacturer, customer, organization, factoryNumber, price});
            liftList.remove(currentLift);
            liftList.add(num);
            liftList.sort(liftNumberComparator());

            List<String[]> actions = liftActions.remove(currentLift);
            if (actions != null && !actions.isEmpty()) {
                for (String[] work : actions) {
                    if (work != null && work.length > 0) {
                        work[0] = num;
                    }
                }
                liftActions.put(num, actions);
            }

            currentLiftIndex = liftList.indexOf(num);
            showLift(num);
            dialogStage.close();

            gistExecutor.execute(() -> {
                boolean ok = true;
                ok &= CloudStorage.upsertLiftToFirestore(liftInfo.get(num));
                ok &= CloudStorage.deleteLiftFromFirestore(oldNum);

                if (!oldActionsCopy.isEmpty()) {
                    for (String[] oldWork : oldActionsCopy) {
                        if (oldWork == null) continue;
                        ok &= CloudStorage.deleteActionFromFirestore(oldWork);
                    }
                    for (String[] oldWork : oldActionsCopy) {
                        if (oldWork == null) continue;
                        String[] newWork = oldWork.clone();
                        if (newWork.length > 0) newWork[0] = num;
                        ok &= CloudStorage.addActionToFirestore(newWork);
                    }
                }
                final boolean okFinal = ok;
                Platform.runLater(() -> {
                    if (okFinal) {
                        lastSaveToGistTime = System.currentTimeMillis();
                        lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                        deletedLiftNumbers.remove(oldNum);
                        showToast("Ліфт перейменовано на №" + num + ". Всі роботи оновлено.");
                    } else {
                        liftInfo.remove(num);
                        if (oldLiftCopy != null) liftInfo.put(oldNum, oldLiftCopy);

                        liftList.remove(num);
                        if (!liftList.contains(oldNum)) liftList.add(oldNum);
                        liftList.sort(liftNumberComparator());

                        liftActions.remove(num);
                        if (!oldActionsCopy.isEmpty()) {
                            List<String[]> restored = new ArrayList<>();
                            for (String[] w : oldActionsCopy) restored.add(w != null ? w.clone() : null);
                            liftActions.put(oldNum, restored);
                        }

                        deletedLiftNumbers.remove(oldNum);
                        currentLiftIndex = liftList.indexOf(oldNum);
                        showLift(oldNum);
                        showAlert(Alert.AlertType.WARNING, "Помилка",
                            "Не вдалося перейменувати ліфт у базі." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                    }
                });
            });
        });

        btnBox.getChildren().addAll(cancelBtn, saveBtn);

        card.getChildren().addAll(title, form, btnBox);
        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(dialogStage, root);

        FadeTransition fadeIn = new FadeTransition(Duration.millis(200), root);
        fadeIn.setFromValue(0.0);
        fadeIn.setToValue(1.0);
        fadeIn.play();

        dialogStage.showAndWait();
    }
    
    /** Додає до byNum ліфти з JSON-рядків (лише ті, яких ще нема й не в deletedLiftNumbers). */
    private void addRemoteLiftsInto(Map<String, String[]> byNum, List<String> lines) {
        if (lines == null || lines.isEmpty()) return;
        try {
            List<String[]> rows = CloudStorage.parseJsonData(String.join("\n", lines));
            for (String[] row : rows) {
                if (row != null && row.length >= 4) {
                    String num = row[0] != null ? row[0] : "";
                    if (num.isEmpty() || byNum.containsKey(num) || deletedLiftNumbers.contains(num)) continue;
                    String[] full = new String[LIFT_FIELDS];
                    for (int i = 0; i < LIFT_FIELDS; i++) full[i] = row.length > i && row[i] != null ? row[i] : "";
                    byNum.put(num, full);
                }
            }
        } catch (Exception ignored) { }
    }

    private List<String[]> mergeLiftsWithRemote() {
        Map<String, String[]> byNum = new LinkedHashMap<>();
        for (String[] row : liftInfo.values()) {
            String[] full = new String[LIFT_FIELDS];
            for (int i = 0; i < LIFT_FIELDS; i++) full[i] = row.length > i && row[i] != null ? row[i] : "";
            byNum.put(row[0], full);
        }
        addRemoteLiftsInto(byNum, CloudStorage.fetchLiftsFromGist());
        return new ArrayList<>(byNum.values());
    }

    private boolean updateLiftCsvFile() {
        if (!CloudStorage.isNetworkAvailable()) {
            return false;
        }
        try {
            List<String[]> lifts = mergeLiftsWithRemote();
            boolean ok = CloudStorage.saveLiftsToGist(lifts);
            if (ok) System.out.println("✅ Збережено в GitHub: " + lifts.size() + " ліфтів (зі злиттям)");
            return ok;
        } catch (Exception e) {
            System.err.println("❌ Помилка збереження в GitHub: " + e.getMessage());
            return false;
        }
    }

    
    private void editWork(String[] workData) {
        Stage dialogStage = new Stage();
        dialogStage.initOwner(lblLiftNum.getScene().getWindow());
        dialogStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.TOP_LEFT);
        card.getStyleClass().add("dialog-card");

        Label title = createLabelWithIcon("Редагувати роботу", "/edit.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 17));
        title.getStyleClass().addAll("label", "title");

        TextField tfLift = new TextField();
        tfLift.setPromptText("Введіть номер ліфта...");
        tfLift.setPrefWidth(200);
        tfLift.getStyleClass().add("form-field");
        tfLift.setText(workData[0]);

        DatePicker dpDate = new DatePicker();
        dpDate.setPromptText("Оберіть дату...");
        dpDate.setPrefWidth(200);
        dpDate.getStyleClass().add("form-field");
        if (!workData[1].isEmpty()) {
            try {
                java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
                java.time.LocalDate workDate = java.time.LocalDate.parse(workData[1], formatter);
                dpDate.setValue(workDate);
            } catch (Exception e) {
            }
        }

        CheckBox cbToday = new CheckBox("Сьогодні");
        cbToday.getStyleClass().add("form-checkbox");
        
        if (!workData[1].isEmpty()) {
            try {
                java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
                java.time.LocalDate workDate = java.time.LocalDate.parse(workData[1], formatter);
                java.time.LocalDate today = java.time.LocalDate.now();
                if (workDate.equals(today)) {
                    cbToday.setSelected(true);
                }
            } catch (Exception e) {
            }
        }

        Label lblDay = new Label("—");
        lblDay.setFont(Font.font("Inter", FontWeight.MEDIUM, 14));
        lblDay.setTextFill(Color.web("#1976D2"));
        lblDay.getStyleClass().add("day-label");
        lblDay.setText(workData[2]);

        TextField tfTime = new TextField();
        tfTime.setPromptText("Час (наприклад, 14:30)");
        tfTime.setPrefWidth(200);
        tfTime.getStyleClass().add("form-field");
        tfTime.setText(workData[3]);

        TextArea taJob = new TextArea();
        taJob.setPromptText("Опишіть виконані роботи...");
        taJob.setPrefRowCount(3);
        taJob.setPrefWidth(400);
        taJob.setWrapText(true);
        taJob.getStyleClass().add("form-textarea");
        taJob.setText(workData[4]);

        VBox checkboxBox = new VBox(4);
        checkboxBox.setPrefWidth(280);
        checkboxBox.setMaxHeight(150);
        checkboxBox.getStyleClass().add("performer-checkbox-group");
        
        ScrollPane scrollPane = new ScrollPane(checkboxBox);
        scrollPane.setPrefWidth(280);
        scrollPane.setMaxHeight(150);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.getStyleClass().add("performer-scroll-pane");
        
        List<String> workers = List.of(
            "Лакіда Є.В.", "Логойда А.М.", "Пальок С.Є.", "Спех С.С.", "Кость М.М.", 
            "Джанаєв П.О.", "Риган О.І.", "Цоган І.І.", "Пазяк В.В.", "Гасій М.Г.", "Басіров С.Ц.", "Матічак М.І."
        );
        
        CheckBox[] checkBoxes = new CheckBox[workers.size()];
        for (int i = 0; i < workers.size(); i++) {
            CheckBox checkBox = new CheckBox(workers.get(i));
            checkBox.getStyleClass().add("performer-checkbox");
            checkboxBox.getChildren().add(checkBox);
            checkBoxes[i] = checkBox;
        }
        
        if (!workData[5].isEmpty()) {
            String[] currentWorkers = workData[5].split(",");
            for (String worker : currentWorkers) {
                worker = worker.trim();
                if (!worker.isEmpty()) {
                    for (int i = 0; i < workers.size(); i++) {
                        if (workers.get(i).equals(worker)) {
                            checkBoxes[i].setSelected(true);
                            break;
                        }
                    }
                }
            }
        }

        dpDate.valueProperty().addListener((obs, old, val) -> lblDay.setText(val != null ? getDayAbbr(val) : "—"));

        cbToday.selectedProperty().addListener((obs, old, sel) -> {
            if (sel) {
                var today = java.time.LocalDate.now();
                dpDate.setValue(today);
                lblDay.setText(getDayAbbr(today));
            } else {
                dpDate.setValue(null);
                lblDay.setText("—");
            }
        });

        VBox form = new VBox(10);
        form.setFillWidth(true);
        HBox dateWithToday = new HBox(10, dpDate, cbToday);
        dateWithToday.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(dpDate, Priority.ALWAYS);
        dpDate.setMaxWidth(Double.MAX_VALUE);
        Label instruction = new Label("💡 ↑/↓ — навігація, Space — вибір виконавця");
        instruction.getStyleClass().add("performer-list-instruction");
        instruction.setWrapText(true);
        form.getChildren().addAll(
            createFormFieldRow("Ліфт №", tfLift),
            createFormFieldRow("Дата", dateWithToday),
            createFormFieldRow("День", lblDay),
            createFormFieldRow("Час", tfTime),
            createFormFieldRow("Робота", wrapJobFieldWithNewlineButton(taJob)),
            createFormFieldRow("Виконавці", scrollPane),
            instruction
        );
        bindEnterToNextField(tfLift, dpDate, tfTime, taJob, scrollPane);
        setupWorkerCheckboxKeyboardNav(checkBoxes, scrollPane);

        HBox btnBox = new HBox(15);
        btnBox.setAlignment(Pos.CENTER_RIGHT);
        btnBox.setPadding(new Insets(10, 0, 0, 0));

        Button cancel = new Button("Відміна");
        cancel.getStyleClass().add("btn-ghost");

        Button save = new Button("Зберегти зміни");
        save.getStyleClass().add("btn-accent");

        btnBox.getChildren().addAll(cancel, save);
        card.getChildren().addAll(title, form, btnBox);

        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(dialogStage, root);

        cancel.setOnAction(e -> dialogStage.close());

        save.setOnAction(e -> {
            String num = normalizeLiftNumber(tfLift.getText());
            if (num == null) {
                showAlert(Alert.AlertType.WARNING, "Помилка", "Допустимі формати номера: 65 або 65.00");
                return;
            }
            if (!liftInfo.containsKey(num)) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Ліфт №" + num + " не існує!");
                return;
            }

            String date = dpDate.getValue() == null ? "" : dpDate.getValue().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"));
            String day = lblDay.getText();
            String time = tfTime.getText();
            String job = taJob.getText();
            String worker = "";
            for (CheckBox checkBox : checkBoxes) {
                if (checkBox.isSelected()) {
                    if (!worker.isEmpty()) worker += ", ";
                    worker += checkBox.getText();
                }
            }
            if (worker.isEmpty()) worker = "(невідомо)";

            String[] newData = normalizeActionRow(new String[]{num, date, day, time, job, worker});
            deletedActionKeys.remove(actionKey(newData));
            
            removeWorkFromData(workData);
            upsertWorkInData(newData);
            lastLocalActionsChangeTime = System.currentTimeMillis();
            showLift(num);
            dialogStage.close();
            String numForRevert = num;
            String[] newDataForSave = newData.clone();
            gistExecutor.execute(() -> {
                boolean delOk = CloudStorage.deleteActionFromFirestore(workData);
                boolean addOk = CloudStorage.addActionToFirestore(newDataForSave);
                boolean ok = delOk && addOk;
                Platform.runLater(() -> {
                    if (ok) {
                        newDataForSave[CloudStorage.ACTION_DOC_ID_INDEX] = CloudStorage.actionDocumentId(newDataForSave);
                        upsertWorkInData(newDataForSave);
                        lastSaveToGistTime = System.currentTimeMillis();
                        lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                        lastLocalActionsChangeTime = 0;
                        persistLocalActionsCache();
                        showLift(numForRevert);
                        showToast("Роботу успішно відредаговано!");
                    } else {
                        removeWorkFromData(newData);
                        upsertWorkInData(workData);
                        showLift(numForRevert);
                        showAlert(Alert.AlertType.WARNING, "Немає з'єднання",
                            "Немає інтернет-з'єднання. Зміни не збережено. Підключіть інтернет і спробуйте знову.");
                    }
                });
            });
        });

        card.setOpacity(0);
        javafx.animation.FadeTransition ft = new javafx.animation.FadeTransition(javafx.util.Duration.millis(200), card);
        ft.setFromValue(0);
        ft.setToValue(1);
        ft.play();

        dialogStage.showAndWait();
    }
    
    private void deleteWork(String[] workData) {
        showCustomConfirmation("Видалити роботу", 
            "Ви впевнені, що хочете видалити цю роботу?\n\n" +
            "Ліфт №" + actionVal(workData, 0) + "\n" +
            "Дата: " + actionVal(workData, 1) + " (" + actionVal(workData, 2) + ")\n" +
            "Час: " + actionVal(workData, 3) + "\n" +
            "Робота: " + actionVal(workData, 4) + "\n" +
            "Виконавець: " + actionVal(workData, 5),
            () -> {
                String[] workCopy = normalizeActionRow(workData);
                deletedActionKeys.add(actionKey(workCopy));
                persistTombstones();
                removeWorkFromData(workCopy);
                lastLocalActionsChangeTime = System.currentTimeMillis();
                String liftNum = workCopy[0];
                showLift(liftNum);
                gistExecutor.execute(() -> {
                    boolean ok = CloudStorage.deleteActionFromFirestore(workCopy);
                    Platform.runLater(() -> {
                        if (ok) {
                            lastSaveToGistTime = System.currentTimeMillis();
                            lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                            lastLocalActionsChangeTime = 0;
                            persistLocalActionsCache();
                            showToast("Роботу успішно видалено!");
                        } else {
                            deletedActionKeys.remove(actionKey(workCopy));
                            persistTombstones();
                            upsertWorkInData(workCopy);
                            showLift(workCopy[0]);
                            persistLocalActionsCache();
                            showAlert(Alert.AlertType.WARNING, "Помилка", "Не вдалося зберегти видалення в базу. Зміни відхилено." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                        }
                    });
                });
            }
        );
    }

    private void removeWorkFromData(String[] workData) {
        if (workData == null || workData.length < 5) return;
        String keyToRemove = actionKey(workData);
        for (String lift : new ArrayList<>(liftActions.keySet())) {
            List<String[]> actions = liftActions.get(lift);
            if (actions == null) continue;
            actions.removeIf(action -> keyToRemove.equals(actionKey(action)));
            if (actions.isEmpty()) liftActions.remove(lift);
        }
    }

    private void upsertWorkInData(String[] workData) {
        if (workData == null || workData.length < 5) return;
        String[] row = normalizeActionRow(workData);
        String liftNum = row[0];
        if (liftNum.isEmpty()) return;
        String key = actionKey(row);
        List<String[]> actions = liftActions.computeIfAbsent(liftNum, k -> new ArrayList<>());
        String existingDocId = null;
        for (String[] a : actions) {
            if (key.equals(actionKey(a))
                    && a.length > CloudStorage.ACTION_DOC_ID_INDEX
                    && a[CloudStorage.ACTION_DOC_ID_INDEX] != null
                    && !a[CloudStorage.ACTION_DOC_ID_INDEX].isBlank()) {
                existingDocId = a[CloudStorage.ACTION_DOC_ID_INDEX];
                break;
            }
        }
        if ((row[CloudStorage.ACTION_DOC_ID_INDEX] == null || row[CloudStorage.ACTION_DOC_ID_INDEX].isBlank()) && existingDocId != null) {
            row[CloudStorage.ACTION_DOC_ID_INDEX] = existingDocId;
        }
        actions.removeIf(a -> key.equals(actionKey(a)));
        actions.add(row);
    }

    private String[] normalizeCachedActionRow(String[] row) {
        if (row == null) return normalizeActionRow(null);
        if (row.length > CloudStorage.ACTION_DOC_ID_INDEX) return normalizeActionRow(row);
        if (row.length == CloudStorage.ACTION_DOC_ID_INDEX) {
            String[] withDocId = new String[CloudStorage.ACTION_DOC_ID_INDEX + 1];
            System.arraycopy(row, 0, withDocId, 0, CloudStorage.ACTION_DOC_ID_INDEX);
            withDocId[CloudStorage.ACTION_DOC_ID_INDEX] = "";
            return normalizeActionRow(withDocId);
        }
        return normalizeActionRow(row);
    }

    private String[] normalizeActionRow(String[] row) {
        String[] full = new String[CloudStorage.ACTION_DOC_ID_INDEX + 1];
        for (int i = 0; i < CloudStorage.ACTION_DOC_ID_INDEX; i++) {
            full[i] = row != null && i < row.length && row[i] != null ? row[i] : "";
        }
        full[CloudStorage.ACTION_DOC_ID_INDEX] = row != null
                && row.length > CloudStorage.ACTION_DOC_ID_INDEX
                && row[CloudStorage.ACTION_DOC_ID_INDEX] != null
                ? row[CloudStorage.ACTION_DOC_ID_INDEX] : "";
        return full;
    }

    private void addActionRowIfVisible(String[] row) {
        if (row == null || row.length < 5) return;
        String[] full = normalizeActionRow(row);
        String key = actionKey(full);
        if (deletedActionKeys.contains(key)) return;
        upsertWorkInData(full);
    }
    
    private void deleteLift() {
        String currentLift = lblLiftNum.getText();
        if (currentLift == null || currentLift.isEmpty() || currentLift.equals("—")) {
            showAlert(Alert.AlertType.WARNING, "Помилка", "Спочатку виберіть ліфт для видалення!");
            return;
        }
        
        String[] liftData = liftInfo.get(currentLift);
        if (liftData == null) {
            showAlert(Alert.AlertType.ERROR, "Помилка", "Ліфт не знайдено!");
            return;
        }
        
        List<String[]> actions = liftActions.get(currentLift);
        int workCount = (actions != null) ? actions.size() : 0;
        
        String message = "Ви впевнені, що хочете видалити ліфт №" + currentLift + "?\n\n" +
            "Адреса: " + (liftData.length > 1 ? liftData[1] : "—") + "\n" +
            "Статус: " + (liftData.length > 2 ? liftData[2] : "—") + "\n" +
            (liftData.length > 4 && liftData[4] != null && !liftData[4].isEmpty() ? "Модель: " + liftData[4] + "\n" : "") +
            (liftData.length > 5 && liftData[5] != null && !liftData[5].isEmpty() ? "Виробник: " + liftData[5] + "\n" : "") +
            (liftData.length > 6 && liftData[6] != null && !liftData[6].isEmpty() ? "Замовник: " + liftData[6] + "\n" : "") +
            (liftData.length > 7 && liftData[7] != null && !liftData[7].isEmpty() ? "Організація: " + liftData[7] + "\n" : "") +
            (liftData.length > 8 && liftData[8] != null && !liftData[8].isEmpty() ? "Заводський номер: " + liftData[8] + "\n" : "") +
            (liftData.length > 9 && liftData[9] != null && !liftData[9].isEmpty() ? "Ціна: " + liftData[9] + "\n" : "") +
            "Кількість робіт: " + workCount + "\n\n" +
            "⚠️ Ця дія видалить ліфт та ВСІ його роботи!\n" +
            "Скасувати цю дію буде неможливо.";
        
        showCustomConfirmation("Видалити ліфт", message, () -> {
            String deletedNum = currentLift;
            String[] liftBackup = liftData != null ? liftData.clone() : null;
            List<String[]> actionsBackup = new ArrayList<>();
            if (actions != null) {
                for (String[] w : actions) actionsBackup.add(w != null ? w.clone() : null);
            }

            deletedLiftNumbers.add(deletedNum);
            persistTombstones();
            liftInfo.remove(deletedNum);
            liftList.remove(deletedNum);
            if (actions != null) liftActions.remove(deletedNum);
            if (!liftList.isEmpty()) {
                int idx = currentLiftIndex >= liftList.size() ? liftList.size() - 1 : Math.max(0, currentLiftIndex);
                currentLiftIndex = idx;
                showLift(liftList.get(idx));
            } else {
                lblLiftNum.setText("—");
                lblStreet.setText("—");
                lblStatus.setText("—");
                lblAssigned.setText("—");
                lblModel.setText("—");
                lblManufacturer.setText("—");
                lblCustomer.setText("—");
                lblOrganization.setText("—");
                lblFactoryNumber.setText("—");
                lblPrice.setText("—");
                currentActions.clear();
                listView.getItems().clear();
            }
            int count = workCount;
            persistLocalLiftsCache();
            persistLocalActionsCache();
            gistExecutor.execute(() -> {
                boolean ok = CloudStorage.deleteLiftWithActionsFromFirestore(deletedNum, actionsBackup);
                Platform.runLater(() -> {
                    if (ok) {
                        lastSaveToGistTime = System.currentTimeMillis();
                        lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                        persistLocalLiftsCache();
                        persistLocalActionsCache();
                        showToast("Ліфт №" + deletedNum + " та всі його роботи (" + count + ") успішно видалено!");
                    } else {
                        deletedLiftNumbers.remove(deletedNum);
                        persistTombstones();
                        if (liftBackup != null) liftInfo.put(deletedNum, liftBackup);
                        if (!liftList.contains(deletedNum)) liftList.add(deletedNum);
                        liftList.sort(liftNumberComparator());
                        if (!actionsBackup.isEmpty()) {
                            List<String[]> restored = new ArrayList<>();
                            for (String[] w : actionsBackup) restored.add(w != null ? w.clone() : null);
                            liftActions.put(deletedNum, restored);
                        }
                        currentLiftIndex = liftList.indexOf(deletedNum);
                        showLift(deletedNum);
                        persistLocalLiftsCache();
                        persistLocalActionsCache();
                        showAlert(Alert.AlertType.WARNING, "Помилка",
                            "Не вдалося зберегти видалення в базу." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                    }
                });
            });
        });
    }

    private static String actionVal(String[] row, int i) {
        return (row != null && i < row.length && row[i] != null) ? row[i] : "";
    }

    /** Унікальний ключ роботи для злиття (ліфт + дата + час + робота + виконавець). Усі поля null-safe. */
    private static String actionKey(String[] row) {
        return CloudStorage.normalizedActionKey(row);
    }

    private boolean shouldSkipStaleCloudReload() {
        long now = System.currentTimeMillis();
        return (now - lastSaveToGistTime) < KEEP_LOCAL_AFTER_SAVE_MS
                || (lastLocalActionsChangeTime != 0 && (now - lastLocalActionsChangeTime) < KEEP_LOCAL_AFTER_SAVE_MS);
    }

    private void persistLocalActionsCache() {
        CloudStorage.persistActionsCache(liftActions);
    }

    private void persistLocalLiftsCache() {
        CloudStorage.persistLiftsCache(liftInfo);
    }

    private void loadTombstonesFromDisk() {
        Map<String, Set<String>> tombstones = CloudStorage.loadTombstones();
        deletedLiftNumbers.addAll(tombstones.getOrDefault("lifts", Collections.emptySet()));
        deletedActionKeys.addAll(tombstones.getOrDefault("actions", Collections.emptySet()));
    }

    private void persistTombstones() {
        CloudStorage.saveTombstones(deletedLiftNumbers, deletedActionKeys);
    }

    private Map<String, List<String[]>> remoteActionsFromLines(List<String> lines) {
        Map<String, List<String[]>> remote = new HashMap<>();
        if (lines == null || lines.isEmpty()) return remote;
        try {
            List<String[]> rows = CloudStorage.parseJsonData(String.join("\n", lines));
            for (String[] row : rows) {
                if (row != null && row.length >= 5)
                    remote.computeIfAbsent(row[0], k -> new ArrayList<>()).add(row);
            }
        } catch (Exception ignored) { }
        return remote;
    }

    private void mergeRemoteInto(Map<String, List<String[]>> base, Map<String, List<String[]>> remote) {
        for (String lift : remote.keySet()) {
            base.putIfAbsent(lift, new ArrayList<>());
            Set<String> baseKeys = new HashSet<>();
            for (String[] a : base.get(lift)) baseKeys.add(actionKey(a));
            for (String[] a : remote.get(lift)) {
                String k = actionKey(a);
                if (!baseKeys.contains(k) && !deletedActionKeys.contains(k)) {
                    base.get(lift).add(a.clone());
                    baseKeys.add(k);
                }
            }
        }
    }

    private Map<String, List<String[]>> mergeActionsWithRemote(Map<String, List<String[]>> local) {
        Map<String, List<String[]>> merged = new HashMap<>();
        for (String lift : local.keySet()) {
            List<String[]> list = local.get(lift);
            merged.put(lift, new ArrayList<>(list != null ? list : Collections.emptyList()));
        }
        mergeRemoteInto(merged, remoteActionsFromLines(CloudStorage.fetchActionsFromGist()));
        return merged;
    }

    /** Зберігає дії в хмару зі злиттям з поточним станом Gist (щоб не втрачати зміни з інших ПК). */
    private boolean updateCsvFile() {
        if (!CloudStorage.isNetworkAvailable()) {
            return false;
        }
        try {
            Map<String, List<String[]>> toSave = mergeActionsWithRemote(liftActions);
            boolean ok = CloudStorage.saveActionsToGist(toSave);
            if (ok) System.out.println("✅ Збережено дії в GitHub (зі злиттям)");
            return ok;
        } catch (Exception e) {
            System.err.println("❌ Помилка збереження дій в GitHub: " + e.getMessage());
            return false;
        }
    }

    private void openLiftDialog() {
        Stage dialogStage = new Stage();
        dialogStage.initOwner(lblLiftNum.getScene().getWindow());
        dialogStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.TOP_LEFT);
        card.getStyleClass().add("dialog-card");

        Label title = createLabelWithIcon("Додайте новий ліфт", "/elevator.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 17));
        title.getStyleClass().addAll("label", "title");

        List<String> assignedListAdd = liftInfo.values().stream()
            .map(i -> i.length > 3 ? i[3] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> modelsAdd = liftInfo.values().stream()
            .map(i -> i.length > 4 ? i[4] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> manufacturersAdd = liftInfo.values().stream()
            .map(i -> i.length > 5 ? i[5] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> customersAdd = liftInfo.values().stream()
            .map(i -> i.length > 6 ? i[6] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> organizationsAdd = liftInfo.values().stream()
            .map(i -> i.length > 7 ? i[7] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> factoryNumbersAdd = liftInfo.values().stream()
            .map(i -> i.length > 8 ? i[8] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> pricesAdd = liftInfo.values().stream()
            .map(i -> i.length > 9 ? i[9] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());

        VBox formAdd = new VBox(10);
        formAdd.setFillWidth(true);

        TextField tfNumAdd = new TextField();
        tfNumAdd.setPromptText("Номер ліфта (65 або 65.00)...");
        tfNumAdd.setPrefWidth(200);
        tfNumAdd.getStyleClass().add("form-field");

        TextField tfStreetAdd = new TextField();
        tfStreetAdd.setPromptText("Адреса...");
        tfStreetAdd.setPrefWidth(200);
        tfStreetAdd.getStyleClass().add("form-field");

        ComboBox<String> cbStatusAdd = new ComboBox<>();
        cbStatusAdd.getItems().addAll("Активний", "Неактивний");
        cbStatusAdd.setValue("Активний");
        cbStatusAdd.setPrefWidth(200);
        cbStatusAdd.getStyleClass().add("form-field");

        ComboBox<String> cbAssignedAdd = new ComboBox<>();
        cbAssignedAdd.setPromptText("Оберіть або введіть...");
        cbAssignedAdd.getItems().add("");
        cbAssignedAdd.getItems().addAll(assignedListAdd);
        cbAssignedAdd.setEditable(true);
        cbAssignedAdd.setPrefWidth(200);
        cbAssignedAdd.getStyleClass().add("form-field");

        ComboBox<String> cbModelAdd = new ComboBox<>();
        cbModelAdd.setPromptText("Оберіть або введіть...");
        cbModelAdd.getItems().add("");
        cbModelAdd.getItems().addAll(modelsAdd);
        cbModelAdd.setEditable(true);
        cbModelAdd.setPrefWidth(200);
        cbModelAdd.getStyleClass().add("form-field");

        ComboBox<String> cbManufacturerAdd = new ComboBox<>();
        cbManufacturerAdd.setPromptText("Оберіть або введіть...");
        cbManufacturerAdd.getItems().add("");
        cbManufacturerAdd.getItems().addAll(manufacturersAdd);
        cbManufacturerAdd.setEditable(true);
        cbManufacturerAdd.setPrefWidth(200);
        cbManufacturerAdd.getStyleClass().add("form-field");

        ComboBox<String> cbCustomerAdd = new ComboBox<>();
        cbCustomerAdd.setPromptText("Оберіть або введіть...");
        cbCustomerAdd.getItems().add("");
        cbCustomerAdd.getItems().addAll(customersAdd);
        cbCustomerAdd.setEditable(true);
        cbCustomerAdd.setPrefWidth(200);
        cbCustomerAdd.getStyleClass().add("form-field");

        ComboBox<String> cbOrganizationAdd = new ComboBox<>();
        cbOrganizationAdd.setPromptText("Оберіть або введіть...");
        cbOrganizationAdd.getItems().add("");
        cbOrganizationAdd.getItems().addAll(organizationsAdd);
        cbOrganizationAdd.setEditable(true);
        cbOrganizationAdd.setPrefWidth(200);
        cbOrganizationAdd.getStyleClass().add("form-field");

        ComboBox<String> cbFactoryNumberAdd = new ComboBox<>();
        cbFactoryNumberAdd.setPromptText("Введіть заводський номер...");
        cbFactoryNumberAdd.getItems().add("");
        cbFactoryNumberAdd.getItems().addAll(factoryNumbersAdd);
        cbFactoryNumberAdd.setEditable(true);
        cbFactoryNumberAdd.setPrefWidth(200);
        cbFactoryNumberAdd.getStyleClass().add("form-field");

        ComboBox<String> cbPriceAdd = new ComboBox<>();
        cbPriceAdd.setPromptText("Введіть ціну...");
        cbPriceAdd.getItems().add("");
        cbPriceAdd.getItems().addAll(pricesAdd);
        cbPriceAdd.setEditable(true);
        cbPriceAdd.setPrefWidth(200);
        cbPriceAdd.getStyleClass().add("form-field");

        formAdd.getChildren().addAll(
            createFormFieldRow("Номер ліфта", tfNumAdd),
            createFormFieldRow("Адреса", tfStreetAdd),
            createFormFieldRow("Статус", cbStatusAdd),
            createFormFieldRow("Закріплений за", cbAssignedAdd),
            createFormFieldRow("Модель", cbModelAdd),
            createFormFieldRow("Виробник", cbManufacturerAdd),
            createFormFieldRow("Замовник", cbCustomerAdd),
            createFormFieldRow("Організація", cbOrganizationAdd),
            createFormFieldRow("Заводський номер", cbFactoryNumberAdd),
            createFormFieldRow("Ціна", cbPriceAdd)
        );
        bindEnterToNextField(tfNumAdd, tfStreetAdd, cbStatusAdd, cbAssignedAdd, cbModelAdd, cbManufacturerAdd, cbCustomerAdd, cbOrganizationAdd, cbFactoryNumberAdd, cbPriceAdd);
        for (ComboBox<String> cb : java.util.List.of(cbStatusAdd, cbAssignedAdd, cbModelAdd, cbManufacturerAdd, cbCustomerAdd, cbOrganizationAdd, cbFactoryNumberAdd, cbPriceAdd)) {
            setupComboBoxKeyboardNav(cb);
        }

        HBox btnBox = new HBox(15);
        btnBox.setAlignment(Pos.CENTER_RIGHT);
        btnBox.setPadding(new Insets(10, 0, 0, 0));

        Button cancel = new Button("Відміна");
        cancel.getStyleClass().add("btn-ghost");

        Button save = new Button("Зберегти");
        save.getStyleClass().add("btn-accent");

        btnBox.getChildren().addAll(cancel, save);
        card.getChildren().addAll(title, formAdd, btnBox);

        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(dialogStage, root);

        cancel.setOnAction(e -> dialogStage.close());

        save.setOnAction(e -> {
            String num = normalizeLiftNumber(tfNumAdd.getText());
            if (num == null) {
                showAlert(Alert.AlertType.WARNING, "Помилка", "Допустимі формати номера: 65 або 65.00");
                return;
            }
            if (liftInfo.containsKey(num)) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Ліфт №" + num + " вже існує!");
                return;
            }
            String street = tfStreetAdd.getText().trim();
            String status = cbStatusAdd.getValue() != null ? cbStatusAdd.getValue().trim() : "Активний";
            String assigned = cbAssignedAdd.getEditor().getText() != null ? cbAssignedAdd.getEditor().getText().trim() : "";
            String model = cbModelAdd.getEditor().getText() != null ? cbModelAdd.getEditor().getText().trim() : "";
            String manufacturer = cbManufacturerAdd.getEditor().getText() != null ? cbManufacturerAdd.getEditor().getText().trim() : "";
            String customer = cbCustomerAdd.getEditor().getText() != null ? cbCustomerAdd.getEditor().getText().trim() : "";
            String organization = cbOrganizationAdd.getEditor().getText() != null ? cbOrganizationAdd.getEditor().getText().trim() : "";
            String factoryNumber = cbFactoryNumberAdd.getEditor().getText() != null ? cbFactoryNumberAdd.getEditor().getText().trim() : "";
            String price = cbPriceAdd.getEditor().getText() != null ? cbPriceAdd.getEditor().getText().trim() : "";

            liftInfo.put(num, new String[]{num, street, status, assigned, model, manufacturer, customer, organization, factoryNumber, price});
            liftList.add(num);
            liftList.sort(liftNumberComparator());
            showLift(num);
            dialogStage.close();
            String numForRevert = num;
            gistExecutor.execute(() -> {
                boolean ok = CloudStorage.upsertLiftToFirestore(liftInfo.get(numForRevert));
                Platform.runLater(() -> {
                    if (ok) {
                        lastSaveToGistTime = System.currentTimeMillis();
                        lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                        showToast("Ліфт №" + numForRevert + " додано!");
                    } else {
                        liftInfo.remove(numForRevert);
                        liftList.remove(numForRevert);
                        showAlert(Alert.AlertType.WARNING, "Помилка", "Не вдалося зберегти ліфт в хмару." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                    }
                });
            });
        });

        card.setOpacity(0);
        javafx.animation.FadeTransition ft = new javafx.animation.FadeTransition(javafx.util.Duration.millis(200), card);
        ft.setFromValue(0);
        ft.setToValue(1);
        ft.play();

        dialogStage.showAndWait();
    }


    private void openJobDialog() {
        Stage dialogStage = new Stage();
        dialogStage.initOwner(lblLiftNum.getScene().getWindow());
        dialogStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.TOP_LEFT);
        card.getStyleClass().add("dialog-card");

        Label title = createLabelWithIcon("Додати роботу", "/work.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 17));
        title.getStyleClass().addAll("label", "title");

        TextField tfLift = new TextField();
        tfLift.setPromptText("Введіть номер ліфта...");
        tfLift.setPrefWidth(200);
        tfLift.getStyleClass().add("form-field");
        String currentNum = lblLiftNum.getText();
        if (currentNum != null && !currentNum.isEmpty() && !currentNum.equals("—")) {
            tfLift.setText(currentNum.trim());
        } else if (!liftList.isEmpty()) {
            tfLift.setText(liftList.get(currentLiftIndex));
        }

        DatePicker dpDate = new DatePicker();
        dpDate.setPromptText("Оберіть дату...");
        dpDate.setPrefWidth(200);
        dpDate.getStyleClass().add("form-field");

        CheckBox cbToday = new CheckBox("Сьогодні");
        cbToday.getStyleClass().add("form-checkbox");

        Label lblDay = new Label("—");
        lblDay.setFont(Font.font("Inter", FontWeight.MEDIUM, 14));
        lblDay.setTextFill(Color.web("#1976D2"));
        lblDay.getStyleClass().add("day-label");

        TextField tfTime = new TextField();
        tfTime.setPromptText("Час (наприклад, 14:30)");
        tfTime.setPrefWidth(200);
        tfTime.getStyleClass().add("form-field");

        TextArea taJob = new TextArea();
        taJob.setPromptText("Опишіть виконані роботи...");
        taJob.setPrefRowCount(3);
        taJob.setPrefWidth(400);
        taJob.setWrapText(true);
        taJob.getStyleClass().add("form-textarea");

        VBox checkboxBox = new VBox(4);
        checkboxBox.setPrefWidth(280);
        checkboxBox.setMaxHeight(150);
        checkboxBox.getStyleClass().add("performer-checkbox-group");
        
        ScrollPane scrollPane = new ScrollPane(checkboxBox);
        scrollPane.setPrefWidth(280);
        scrollPane.setMaxHeight(150);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.getStyleClass().add("performer-scroll-pane");
        
        List<String> workers = List.of(
                "Лакіда Є.В.", "Логойда А.М.", "Пальок С.Є.", "Спех С.С.", "Кость М.М.",
                "Джанаєв П.О.", "Риган О.І.", "Цоган І.І.", "Пазяк В.В.", "Гасій М.Г.", "Басіров С.Ц.", "Матічак М.І."
        );
        
        CheckBox[] checkBoxes = new CheckBox[workers.size()];
        for (int i = 0; i < workers.size(); i++) {
            CheckBox checkBox = new CheckBox(workers.get(i));
            checkBox.getStyleClass().add("performer-checkbox");
            checkboxBox.getChildren().add(checkBox);
            checkBoxes[i] = checkBox;
        }

        dpDate.valueProperty().addListener((obs, old, val) -> lblDay.setText(val != null ? getDayAbbr(val) : "—"));

        cbToday.selectedProperty().addListener((obs, old, sel) -> {
            if (sel) {
                var today = java.time.LocalDate.now();
                dpDate.setValue(today);
                lblDay.setText(getDayAbbr(today));
            } else {
                dpDate.setValue(null);
                lblDay.setText("—");
            }
        });

        VBox form = new VBox(10);
        form.setFillWidth(true);
        HBox dateWithToday = new HBox(10, dpDate, cbToday);
        dateWithToday.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(dpDate, Priority.ALWAYS);
        dpDate.setMaxWidth(Double.MAX_VALUE);
        Label instruction = new Label("💡 ↑/↓ — навігація, Space — вибір виконавця");
        instruction.getStyleClass().add("performer-list-instruction");
        instruction.setWrapText(true);
        form.getChildren().addAll(
            createFormFieldRow("Ліфт №", tfLift),
            createFormFieldRow("Дата", dateWithToday),
            createFormFieldRow("День", lblDay),
            createFormFieldRow("Час", tfTime),
            createFormFieldRow("Робота", wrapJobFieldWithNewlineButton(taJob)),
            createFormFieldRow("Виконавці", scrollPane),
            instruction
        );
        bindEnterToNextField(tfLift, dpDate, tfTime, taJob, scrollPane);
        setupWorkerCheckboxKeyboardNav(checkBoxes, scrollPane);

        HBox btnBox = new HBox(15);
        btnBox.setAlignment(Pos.CENTER_RIGHT);
        btnBox.setPadding(new Insets(10, 0, 0, 0));

        Button cancel = new Button("Відміна");
        cancel.getStyleClass().add("btn-ghost");

        Button save = new Button("Зберегти");
        save.getStyleClass().add("btn-accent");

        btnBox.getChildren().addAll(cancel, save);
        card.getChildren().addAll(title, form, btnBox);

        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(dialogStage, root);

        cancel.setOnAction(e -> dialogStage.close());

        save.setOnAction(e -> {
            String num = normalizeLiftNumber(tfLift.getText());
            if (num == null) {
                showAlert(Alert.AlertType.WARNING, "Помилка", "Допустимі формати номера: 65 або 65.00");
                return;
            }
            if (!liftInfo.containsKey(num)) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Ліфт №" + num + " не існує!");
                return;
            }

            String date = dpDate.getValue() == null ? "" : dpDate.getValue().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"));
                String day = lblDay.getText();
                String time = tfTime.getText();
                String job = taJob.getText();
                String worker = "";
                for (CheckBox checkBox : checkBoxes) {
                    if (checkBox.isSelected()) {
                        if (!worker.isEmpty()) worker += ", ";
                        worker += checkBox.getText();
                    }
                }
                if (worker.isEmpty()) worker = "(невідомо)";

                String[] data = normalizeActionRow(new String[]{num, date, day, time, job, worker});
                deletedActionKeys.remove(actionKey(data));
                upsertWorkInData(data);
                lastLocalActionsChangeTime = System.currentTimeMillis();
                showLift(num);
                dialogStage.close();
                String numForRevert = num;
                String[] dataForRevert = data.clone();
                gistExecutor.execute(() -> {
                    boolean ok = CloudStorage.addActionToFirestore(dataForRevert);
                    Platform.runLater(() -> {
                        if (ok) {
                            dataForRevert[CloudStorage.ACTION_DOC_ID_INDEX] = CloudStorage.actionDocumentId(dataForRevert);
                            upsertWorkInData(dataForRevert);
                            lastSaveToGistTime = System.currentTimeMillis();
                            lastKnownChangeStamp = CloudStorage.getLastWrittenStamp();
                            lastLocalActionsChangeTime = 0;
                            persistLocalActionsCache();
                            showLift(numForRevert);
                            showToast("Дію додано до ліфта №" + numForRevert);
                        } else {
                            removeWorkFromData(dataForRevert);
                            showLift(numForRevert);
                            showAlert(Alert.AlertType.WARNING, "Помилка", "Не вдалося зберегти роботу в хмару." + (CloudStorage.getLastSaveError().isEmpty() ? "" : "\n\nПричина: " + CloudStorage.getLastSaveError()));
                        }
                    });
                });
        });

        card.setOpacity(0);
        javafx.animation.FadeTransition ft = new javafx.animation.FadeTransition(javafx.util.Duration.millis(200), card);
        ft.setFromValue(0);
        ft.setToValue(1);
        ft.play();

        dialogStage.showAndWait();
    }

    private Node wrapJobFieldWithNewlineButton(TextArea taJob) {
        Button newLineBtn = new Button("↵ Новий рядок");
        newLineBtn.getStyleClass().add("btn-ghost");
        newLineBtn.setMaxWidth(Double.MAX_VALUE);
        newLineBtn.setOnAction(e -> {
            int pos = taJob.getCaretPosition();
            String t = taJob.getText();
            taJob.setText(t.substring(0, pos) + "\n" + t.substring(pos));
            taJob.positionCaret(pos + 1);
            taJob.requestFocus();
        });
        VBox v = new VBox(4);
        v.getChildren().addAll(newLineBtn, taJob);
        return v;
    }

    private Node[] getFormFieldsInOrder(GridPane g) {
        List<Node> nodes = new ArrayList<>();
        for (Node n : g.getChildren()) {
            Integer col = GridPane.getColumnIndex(n);
            if (col != null && col == 1) nodes.add(n);
        }
        nodes.sort(Comparator.comparingInt(n -> GridPane.getRowIndex(n) != null ? GridPane.getRowIndex(n) : 0));
        return nodes.toArray(new Node[0]);
    }

    /** При натисканні Enter у полі — перехід фокусу на наступне поле внизу (за порядком). */
    private void bindEnterToNextField(Node... nodes) {
        for (int i = 0; i < nodes.length; i++) {
            final int idx = i;
            Node node = nodes[i];
            node.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                if (e.getCode() != KeyCode.ENTER) return;
                if (idx + 1 >= nodes.length) return;
                // Якщо це ComboBox і її попап зараз відкритий — даємо Enter спрацювати штатно
                // (вибрати поточний елемент і закрити попап), а не стрибати далі по полях.
                if (node instanceof ComboBox && ((ComboBox<?>) node).isShowing()) return;
                Node next = nodes[idx + 1];
                if (next instanceof ComboBox && ((ComboBox<?>) next).isEditable() && ((ComboBox<?>) next).getEditor() != null) {
                    TextField ed = ((ComboBox<?>) next).getEditor();
                    ed.requestFocus();
                    ed.end();
                } else {
                    next.requestFocus();
                    if (next instanceof TextField) ((TextField) next).end();
                    if (next instanceof TextArea) ((TextArea) next).end();
                }
                e.consume();
            });
        }
    }

    /**
     * Налаштовує клавіатурну навігацію по списку чекбоксів виконавців:
     * стрілки ↑/↓ переміщують фокус, Home/End — на перший/останній, Space перемикає вибір.
     * Якщо фокус потрапляє у сам ScrollPane (наприклад, через Enter з попереднього поля), він переадресовується на перший (або вже вибраний) чекбокс.
     */
    private void setupWorkerCheckboxKeyboardNav(CheckBox[] checkBoxes, ScrollPane scrollPane) {
        if (checkBoxes == null || checkBoxes.length == 0) return;
        for (int i = 0; i < checkBoxes.length; i++) {
            final int idx = i;
            CheckBox cb = checkBoxes[i];
            cb.setFocusTraversable(true);
            cb.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                switch (e.getCode()) {
                    case DOWN:
                        if (idx + 1 < checkBoxes.length) {
                            checkBoxes[idx + 1].requestFocus();
                            ensureCheckboxVisible(scrollPane, checkBoxes[idx + 1]);
                        }
                        e.consume();
                        break;
                    case UP:
                        if (idx - 1 >= 0) {
                            checkBoxes[idx - 1].requestFocus();
                            ensureCheckboxVisible(scrollPane, checkBoxes[idx - 1]);
                        }
                        e.consume();
                        break;
                    case HOME:
                        checkBoxes[0].requestFocus();
                        ensureCheckboxVisible(scrollPane, checkBoxes[0]);
                        e.consume();
                        break;
                    case END:
                        checkBoxes[checkBoxes.length - 1].requestFocus();
                        ensureCheckboxVisible(scrollPane, checkBoxes[checkBoxes.length - 1]);
                        e.consume();
                        break;
                    default:
                        break;
                }
            });
        }
        scrollPane.setFocusTraversable(true);
        scrollPane.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            KeyCode k = e.getCode();
            if (k == KeyCode.DOWN || k == KeyCode.UP || k == KeyCode.SPACE
                    || k == KeyCode.HOME || k == KeyCode.END) {
                int focusIdx = -1;
                for (int i = 0; i < checkBoxes.length; i++) {
                    if (checkBoxes[i].isFocused()) { focusIdx = i; break; }
                }
                if (focusIdx >= 0) return; // фокус уже на чекбоксі — обробить його фільтр
                int target = 0;
                for (int i = 0; i < checkBoxes.length; i++) {
                    if (checkBoxes[i].isSelected()) { target = i; break; }
                }
                CheckBox cb = checkBoxes[target];
                cb.requestFocus();
                ensureCheckboxVisible(scrollPane, cb);
                if (k == KeyCode.SPACE) cb.setSelected(!cb.isSelected());
                e.consume();
            }
        });
    }

    /**
     * Налаштовує клавіатурне керування для ComboBox:
     * ↑/↓ — навігація по елементах випадаючого списку (з автоматичним відкриттям попапа),
     * Space — підтверджує виділений елемент і закриває список (якщо список відкритий),
     * Home/End — перший/останній елемент,
     * Esc — закриває попап. Працює і для редагованих ComboBox (фільтр чіпляється і на самому ComboBox, і на його editor).
     */
    private void setupComboBoxKeyboardNav(ComboBox<String> cb) {
        if (cb == null) return;
        Runnable restoreFocus = () -> {
            if (cb.isEditable() && cb.getEditor() != null) {
                cb.getEditor().requestFocus();
                cb.getEditor().end();
            } else {
                cb.requestFocus();
            }
        };
        javafx.event.EventHandler<KeyEvent> handler = e -> {
            int sz = cb.getItems().size();
            if (sz == 0) return;
            switch (e.getCode()) {
                case DOWN: {
                    if (!cb.isShowing()) cb.show();
                    int cur = cb.getSelectionModel().getSelectedIndex();
                    int next = (cur < 0) ? 0 : Math.min(cur + 1, sz - 1);
                    cb.getSelectionModel().select(next);
                    String item = cb.getItems().get(next);
                    if (cb.isEditable() && item != null) cb.getEditor().setText(item);
                    Platform.runLater(restoreFocus);
                    e.consume();
                    break;
                }
                case UP: {
                    if (!cb.isShowing()) cb.show();
                    int cur = cb.getSelectionModel().getSelectedIndex();
                    int next = (cur < 0) ? sz - 1 : Math.max(cur - 1, 0);
                    cb.getSelectionModel().select(next);
                    String item = cb.getItems().get(next);
                    if (cb.isEditable() && item != null) cb.getEditor().setText(item);
                    Platform.runLater(restoreFocus);
                    e.consume();
                    break;
                }
                case HOME: {
                    if (!cb.isShowing()) cb.show();
                    cb.getSelectionModel().select(0);
                    if (cb.isEditable() && cb.getItems().get(0) != null) cb.getEditor().setText(cb.getItems().get(0));
                    Platform.runLater(restoreFocus);
                    e.consume();
                    break;
                }
                case END: {
                    if (!cb.isShowing()) cb.show();
                    cb.getSelectionModel().select(sz - 1);
                    if (cb.isEditable() && cb.getItems().get(sz - 1) != null) cb.getEditor().setText(cb.getItems().get(sz - 1));
                    Platform.runLater(restoreFocus);
                    e.consume();
                    break;
                }
                case SPACE: {
                    if (cb.isShowing()) {
                        String sel = cb.getSelectionModel().getSelectedItem();
                        if (sel != null) {
                            cb.setValue(sel);
                            if (cb.isEditable()) cb.getEditor().setText(sel);
                        }
                        cb.hide();
                        Platform.runLater(restoreFocus);
                        e.consume();
                    }
                    // Якщо попап закритий — даємо пробілу пройти (для друку в editor).
                    break;
                }
                case ESCAPE: {
                    if (cb.isShowing()) {
                        cb.hide();
                        Platform.runLater(restoreFocus);
                        e.consume();
                    }
                    break;
                }
                default:
                    break;
            }
        };
        cb.addEventFilter(KeyEvent.KEY_PRESSED, handler);
        if (cb.isEditable() && cb.getEditor() != null) {
            cb.getEditor().addEventFilter(KeyEvent.KEY_PRESSED, handler);
        }
    }

    private double dialogViewportMaxHeight() {
        javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getPrimary().getVisualBounds();
        return Math.max(280, bounds.getHeight() * 0.86);
    }

    private static final double DIALOG_SCROLL_WIDTH = 540;

    /** Обмежує ширину картки діалогу й робить її прокручуваною, якщо вміст вищий за екран. */
    private StackPane createScrollableDialogRoot(Node card) {
        if (card instanceof Region region) {
            if (region.getMaxWidth() <= 0 || region.getMaxWidth() == Double.MAX_VALUE) {
                region.setMaxWidth(DIALOG_SCROLL_WIDTH);
            }
        }
        ScrollPane scroll = new ScrollPane(card);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setPadding(Insets.EMPTY);
        scroll.setPrefViewportWidth(DIALOG_SCROLL_WIDTH);
        scroll.setMaxHeight(dialogViewportMaxHeight());
        scroll.getStyleClass().add("dialog-scroll");
        StackPane root = new StackPane(scroll);
        root.setPadding(new Insets(12));
        StackPane.setAlignment(scroll, Pos.CENTER);
        return root;
    }

    private void setDialogScene(Stage stage, StackPane root) {
        Scene scene = new Scene(root, Color.TRANSPARENT);
        String css = resolveStylesheetUrl();
        if (css != null) scene.getStylesheets().add(css);
        stage.setScene(scene);
        stage.setOnShown(e -> centerStageOnOwner(stage));
    }

    private void ensureCheckboxVisible(ScrollPane scrollPane, Node node) {
        if (scrollPane == null || node == null) return;
        Node content = scrollPane.getContent();
        if (content == null) return;
        double contentHeight = content.getBoundsInLocal().getHeight();
        double viewportHeight = scrollPane.getViewportBounds().getHeight();
        if (contentHeight <= viewportHeight || viewportHeight <= 0) return;
        double scrollMax = contentHeight - viewportHeight;
        if (scrollMax <= 0) return;
        double nodeMinY = node.getBoundsInParent().getMinY();
        double nodeMaxY = node.getBoundsInParent().getMaxY();
        double currentTop = scrollPane.getVvalue() * scrollMax;
        double currentBottom = currentTop + viewportHeight;
        if (nodeMinY < currentTop) {
            scrollPane.setVvalue(Math.max(0, nodeMinY / scrollMax));
        } else if (nodeMaxY > currentBottom) {
            scrollPane.setVvalue(Math.min(1, (nodeMaxY - viewportHeight) / scrollMax));
        }
    }

    private String getDayAbbr(java.time.LocalDate date) {
        switch (date.getDayOfWeek()) {
            case MONDAY: return "Пн";
            case TUESDAY: return "Вт";
            case WEDNESDAY: return "Ср";
            case THURSDAY: return "Чт";
            case FRIDAY: return "Пт";
            case SATURDAY: return "Сб";
            case SUNDAY: return "Нд";
            default: return "";
        }
    }

    private GridPane createForm(String[] labels) {
        GridPane g = new GridPane();
        g.setHgap(10); g.setVgap(8); g.setPadding(new Insets(15));
        for (int i = 0; i < labels.length; i++) {
            Label lbl = new Label(labels[i]);
            lbl.getStyleClass().addAll("label", "field-label");
            lbl.setFont(Font.font("Inter", 14));
            TextField tf = new TextField();
            tf.setPromptText(labels[i]);
            tf.setPrefWidth(240);
            g.add(lbl, 0, i); g.add(tf, 1, i);
        }
        return g;
    }

    private String getText(GridPane g, int r) { for (var n : g.getChildren())
        if (GridPane.getRowIndex(n) == r && GridPane.getColumnIndex(n) == 1) return ((TextField)n).getText().trim(); return ""; }

    private void showAlert(Alert.AlertType type, String title, String msg) {
        if (type == Alert.AlertType.INFORMATION) {
            showToast(msg);
            return;
        }
        showCustomAlert(type, title, msg);
    }

    /** Повідомлення 2 сек у правому верхньому куті, закривається автоматично. Білий фон, читабельний розмір. */
    private void showToast(String message) {
        Stage toastStage = new Stage();
        toastStage.initOwner(lblLiftNum != null && lblLiftNum.getScene() != null ? lblLiftNum.getScene().getWindow() : null);
        toastStage.initStyle(StageStyle.TRANSPARENT);
        toastStage.setAlwaysOnTop(true);
        VBox box = new VBox(10);
        box.setPadding(new Insets(18, 24, 18, 24));
        box.setMinWidth(320);
        box.setMaxWidth(420);
        box.getStyleClass().add("toast-box");
        Label lbl = new Label(message);
        lbl.setFont(Font.font("Inter", FontWeight.MEDIUM, 15));
        lbl.setWrapText(true);
        lbl.setMaxWidth(370);
        lbl.getStyleClass().add("toast-message");
        box.getChildren().add(lbl);
        Scene scene = new Scene(box, Color.TRANSPARENT);
        String css = resolveStylesheetUrl();
        if (css != null) scene.getStylesheets().add(css);
        toastStage.setScene(scene);
        toastStage.sizeToScene();
        javafx.stage.Window owner = toastStage.getOwner();
        toastStage.setOnShown(e -> {
            if (owner != null && owner.isShowing()) {
                double x = owner.getX() + owner.getWidth() - toastStage.getWidth() - 24;
                toastStage.setX(Math.max(owner.getX(), x));
                toastStage.setY(owner.getY() + 24);
            }
        });
        toastStage.show();
        javafx.animation.PauseTransition pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(2000));
        pause.setOnFinished(e -> toastStage.close());
        pause.play();
    }
    
    private void showCustomAlert(Alert.AlertType type, String title, String msg) {
        Stage alertStage = new Stage();
        alertStage.initOwner(lblLiftNum.getScene().getWindow());
        alertStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.CENTER);
        card.getStyleClass().add("alert-card");

        String iconPath;
        String alertClass;
        switch (type) {
            case INFORMATION:
                iconPath = "/success.png";
                alertClass = "alert-success";
                break;
            case WARNING:
                iconPath = "/warning.png";
                alertClass = "alert-warning";
                break;
            case ERROR:
                iconPath = "/error.png";
                alertClass = "alert-error";
                break;
            case CONFIRMATION:
                iconPath = "/question.png";
                alertClass = "alert-confirmation";
                break;
            default:
                iconPath = "/info.png";
                alertClass = "alert-info";
        }
        
        card.getStyleClass().add(alertClass);

        Label titleLabel = createLabelWithIcon(title, iconPath, 24, Font.font("Inter", FontWeight.BOLD, 18));
        titleLabel.getStyleClass().add("alert-title");

        Label messageLabel = new Label(msg);
        messageLabel.setFont(Font.font("Inter", FontWeight.MEDIUM, 14));
        messageLabel.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        messageLabel.setWrapText(true);
        messageLabel.setMaxWidth(360);
        messageLabel.getStyleClass().add("alert-message");

        HBox buttonBox = new HBox(15);
        buttonBox.setAlignment(Pos.CENTER);
        
        Button okButton = new Button("OK");
        okButton.getStyleClass().add("alert-button");
        okButton.setOnAction(e -> alertStage.close());
        
        buttonBox.getChildren().add(okButton);

        card.getChildren().addAll(titleLabel, messageLabel, buttonBox);

        StackPane root = createScrollableDialogRoot(card);

        setDialogScene(alertStage, root);

        card.setOpacity(0);
        card.setScaleX(0.8);
        card.setScaleY(0.8);
        
        javafx.animation.FadeTransition fadeTransition = new javafx.animation.FadeTransition(javafx.util.Duration.millis(300), card);
        fadeTransition.setFromValue(0);
        fadeTransition.setToValue(1);
        
        javafx.animation.ScaleTransition scaleTransition = new javafx.animation.ScaleTransition(javafx.util.Duration.millis(300), card);
        scaleTransition.setFromX(0.8);
        scaleTransition.setFromY(0.8);
        scaleTransition.setToX(1.0);
        scaleTransition.setToY(1.0);
        
        javafx.animation.ParallelTransition parallelTransition = new javafx.animation.ParallelTransition(fadeTransition, scaleTransition);
        parallelTransition.play();

        alertStage.showAndWait();
    }
    
    private void showCustomConfirmation(String title, String msg, Runnable onConfirm) {
        Stage confirmStage = new Stage();
        confirmStage.initOwner(lblLiftNum.getScene().getWindow());
        confirmStage.initStyle(StageStyle.TRANSPARENT);

        VBox card = new VBox(14);
        card.setPadding(new Insets(18));
        card.setAlignment(Pos.CENTER);
        card.getStyleClass().add("alert-card");
        card.getStyleClass().add("alert-confirmation");

        Label titleLabel = createLabelWithIcon(title, "/question.png", 24, Font.font("Inter", FontWeight.BOLD, 18));
        titleLabel.getStyleClass().add("alert-title");

        Label messageLabel = new Label(msg);
        messageLabel.setFont(Font.font("Inter", FontWeight.MEDIUM, 14));
        messageLabel.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        messageLabel.setWrapText(true);
        messageLabel.setMaxWidth(360);
        messageLabel.getStyleClass().add("alert-message");

        HBox buttonBox = new HBox(15);
        buttonBox.setAlignment(Pos.CENTER);
        
        Button cancelButton = new Button("Відміна");
        cancelButton.getStyleClass().add("alert-button-cancel");
        cancelButton.setOnAction(e -> confirmStage.close());
        
        Button confirmButton = new Button("Підтвердити");
        confirmButton.getStyleClass().add("alert-button-confirm");
        confirmButton.setOnAction(e -> {
            onConfirm.run();
            confirmStage.close();
        });
        
        buttonBox.getChildren().addAll(cancelButton, confirmButton);

        card.getChildren().addAll(titleLabel, messageLabel, buttonBox);

        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(confirmStage, root);

        card.setOpacity(0);
        card.setScaleX(0.8);
        card.setScaleY(0.8);
        
        javafx.animation.FadeTransition fadeTransition = new javafx.animation.FadeTransition(javafx.util.Duration.millis(300), card);
        fadeTransition.setFromValue(0);
        fadeTransition.setToValue(1);
        
        javafx.animation.ScaleTransition scaleTransition = new javafx.animation.ScaleTransition(javafx.util.Duration.millis(300), card);
        scaleTransition.setFromX(0.8);
        scaleTransition.setFromY(0.8);
        scaleTransition.setToX(1.0);
        scaleTransition.setToY(1.0);
        
        javafx.animation.ParallelTransition parallelTransition = new javafx.animation.ParallelTransition(fadeTransition, scaleTransition);
        parallelTransition.play();

        confirmStage.showAndWait();
    }

    private void loadLiftInfo(String name) {
        try {
            List<String> lines = CloudStorage.loadLifts();
            if (!lines.isEmpty()) {
                String jsonContent = String.join("\n", lines);
                
                List<String[]> data = CloudStorage.parseJsonData(jsonContent);
                
                for (String[] row : data) {
                    if (row.length >= 4) {
                        String[] full = new String[LIFT_FIELDS];
                        for (int i = 0; i < LIFT_FIELDS; i++) full[i] = row.length > i && row[i] != null ? row[i] : "";
                        liftInfo.put(row[0], full);
                    }
                }
                
                liftList.addAll(liftInfo.keySet().stream()
                    .sorted(liftNumberComparator())
                    .collect(Collectors.toList()));
                
                return;
            }
        } catch (Exception e) {
        }
        
        lblFooter.setText("⚠️ Не вдалося завантажити дані. Перевірте інтернет з'єднання.");
    }

    /** Спочатку показуємо кеш (миттєво), потім у фоні підтягуємо з Firestore і оновлюємо кеш та UI. */
    private void loadDataAsync() {
        List<String> cacheLifts = CloudStorage.loadLiftsFromCache();
        List<String> cacheActions = CloudStorage.loadActionsFromCache();
        Platform.runLater(() -> {
            if (!cacheLifts.isEmpty()) applyLiftLines(cacheLifts);
            if (!cacheActions.isEmpty()) applyActionsLines(cacheActions);
            if (!liftList.isEmpty()) showLift(liftList.get(0));
        });
        gistExecutor.execute(() -> {
            List<String> fl = Collections.emptyList();
            List<String> fa = Collections.emptyList();
            try {
                fl = CloudStorage.refreshLiftsFromFirestore();
                fa = CloudStorage.refreshActionsFromFirestore();
            } catch (Exception e) {
                System.err.println("❌ Помилка оновлення даних з Firestore: " + e.getMessage());
            }
            final List<String> flFinal = fl;
            final List<String> faFinal = fa;
            Platform.runLater(() -> {
                if (shouldSkipStaleCloudReload()) return;
                if (!flFinal.isEmpty()) applyLiftLines(flFinal);
                else if (liftInfo.isEmpty()) applyLiftLines(Collections.emptyList());
                if (!faFinal.isEmpty()) {
                    applyActionsLines(faFinal);
                } else if (liftActions.isEmpty()) applyActionsLines(Collections.emptyList());
                if (!liftList.isEmpty()) showLift(liftList.get(0));
            });
        });
    }

    /** Запускає періодичне оновлення даних з хмари — зміни з інших ПК з’являються у всіх. */
    private void startCloudRefreshScheduler() {
        if (cloudRefreshScheduler != null) return;
        cloudRefreshScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cloud-refresh");
            t.setDaemon(true);
            return t;
        });
        cloudRefreshScheduler.scheduleAtFixedRate(() -> {
            try {
                Map<String, String> info = CloudStorage.getChangeInfo();
                String latestTs = info.getOrDefault("c0_ts", "");
                if (latestTs.isEmpty() || latestTs.equals(lastKnownChangeStamp)) return;

                long now = System.currentTimeMillis();
                boolean skipApply = (now - lastSaveToGistTime) < KEEP_LOCAL_AFTER_SAVE_MS
                        || (lastLocalActionsChangeTime != 0 && (now - lastLocalActionsChangeTime) < KEEP_LOCAL_AFTER_SAVE_MS);
                if (skipApply) {
                    lastKnownChangeStamp = latestTs;
                    return;
                }

                int cnt = 0;
                try { cnt = Integer.parseInt(info.getOrDefault("cnt", "0")); } catch (Exception ignored) { }

                int matchIdx = -1;
                if (!lastKnownChangeStamp.isEmpty()) {
                    for (int i = 0; i < cnt; i++) {
                        if (lastKnownChangeStamp.equals(info.getOrDefault("c" + i + "_ts", ""))) {
                            matchIdx = i;
                            break;
                        }
                    }
                }

                lastKnownChangeStamp = latestTs;

                if (matchIdx > 0) {
                    boolean allIncremental = true;
                    for (int i = 0; i < matchIdx; i++) {
                        String op = info.getOrDefault("c" + i + "_op", "bulk");
                        String did = info.getOrDefault("c" + i + "_did", "");
                        if ("bulk".equals(op) || did.isEmpty()) { allIncremental = false; break; }
                    }
                    if (allIncremental) {
                        final List<Map<String, String>> changes = new ArrayList<>();
                        for (int i = matchIdx - 1; i >= 0; i--) {
                            String prefix = "c" + i + "_";
                            Map<String, String> change = new HashMap<>();
                            for (Map.Entry<String, String> e : info.entrySet()) {
                                if (e.getKey().startsWith(prefix)) {
                                    change.put(e.getKey().substring(prefix.length()), e.getValue());
                                }
                            }
                            changes.add(change);
                        }
                        Platform.runLater(() -> {
                            long t = System.currentTimeMillis();
                            if ((t - lastSaveToGistTime) < KEEP_LOCAL_AFTER_SAVE_MS) return;
                            if (lastLocalActionsChangeTime != 0 && (t - lastLocalActionsChangeTime) < KEEP_LOCAL_AFTER_SAVE_MS) return;
                            for (Map<String, String> c : changes) {
                                applyIncrementalChange(c.getOrDefault("op", ""), c.getOrDefault("col", ""), c.getOrDefault("did", ""), c);
                            }
                        });
                        return;
                    }
                }

                List<String> linesLifts = CloudStorage.refreshLiftsFromFirestore();
                List<String> linesActions = CloudStorage.refreshActionsFromFirestore();
                if (linesLifts.isEmpty() && linesActions.isEmpty()) return;
                final List<String> lifts = new ArrayList<>(linesLifts);
                final List<String> actions = new ArrayList<>(linesActions);
                Platform.runLater(() -> {
                    long t = System.currentTimeMillis();
                    if ((t - lastSaveToGistTime) < KEEP_LOCAL_AFTER_SAVE_MS) return;
                    if (lastLocalActionsChangeTime != 0 && (t - lastLocalActionsChangeTime) < KEEP_LOCAL_AFTER_SAVE_MS) return;
                    String currentNum = lblLiftNum != null ? lblLiftNum.getText() : null;
                    applyLiftLines(lifts);
                    applyActionsLines(actions);
                    if (currentNum != null && !currentNum.isEmpty() && !"—".equals(currentNum) && liftList.contains(currentNum)) {
                        currentLiftIndex = liftList.indexOf(currentNum);
                        showLift(currentNum);
                    } else if (!liftList.isEmpty()) {
                        currentLiftIndex = 0;
                        showLift(liftList.get(0));
                    }
                });
            } catch (Exception ignored) { }
        }, CLOUD_REFRESH_SECONDS, CLOUD_REFRESH_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void applyIncrementalChange(String op, String col, String did, Map<String, String> info) {
        String currentNum = lblLiftNum != null ? lblLiftNum.getText() : null;
        boolean needRefreshView = false;

        if ("lifts".equals(col)) {
            if ("upsert".equals(op)) {
                String[] row = new String[LIFT_FIELDS];
                for (int i = 0; i < LIFT_FIELDS; i++) row[i] = info.getOrDefault("d" + i, "");
                String num = row[0];
                if (num != null && !num.isEmpty() && !deletedLiftNumbers.contains(num)) {
                    liftInfo.put(num, row);
                    if (!liftList.contains(num)) {
                        liftList.add(num);
                        liftList.sort(liftNumberComparator());
                    }
                    needRefreshView = true;
                }
            } else if ("delete".equals(op) && !did.isEmpty()) {
                liftInfo.remove(did);
                liftList.remove(did);
                liftActions.remove(did);
                needRefreshView = true;
            }
        } else if ("actions".equals(col)) {
            if ("upsert".equals(op)) {
                String[] row = new String[CloudStorage.ACTION_DOC_ID_INDEX + 1];
                for (int i = 0; i < 6; i++) row[i] = info.getOrDefault("d" + i, "");
                row[CloudStorage.ACTION_DOC_ID_INDEX] = did != null ? did : "";
                String liftNum = row[0];
                String key = actionKey(row);
                if (liftNum != null && !liftNum.isEmpty() && !deletedActionKeys.contains(key)) {
                    upsertWorkInData(row);
                    needRefreshView = true;
                }
            } else if ("delete".equals(op)) {
                String[] row = new String[6];
                for (int i = 0; i < 6; i++) row[i] = info.getOrDefault("d" + i, "");
                String key = actionKey(row);
                boolean removedAny = false;
                for (String lift : new ArrayList<>(liftActions.keySet())) {
                    List<String[]> actions = liftActions.get(lift);
                    if (actions == null) continue;
                    int before = actions.size();
                    actions.removeIf(a -> {
                        if (!key.isEmpty() && key.equals(actionKey(a))) return true;
                        return did != null && !did.isEmpty() && did.equals(CloudStorage.actionDocumentId(a));
                    });
                    if (actions.size() < before) removedAny = true;
                    if (actions.isEmpty()) liftActions.remove(lift);
                }
                if (removedAny) needRefreshView = true;
            }
        }

        if (needRefreshView) {
            if (currentNum != null && !currentNum.isEmpty() && !"—".equals(currentNum) && liftList.contains(currentNum)) {
                currentLiftIndex = liftList.indexOf(currentNum);
                showLift(currentNum);
            } else if (!liftList.isEmpty()) {
                currentLiftIndex = 0;
                showLift(liftList.get(0));
            }
        }
    }

    private void applyLiftLines(List<String> lines) {
        liftInfo.clear();
        liftList.clear();
        if (lines == null || lines.isEmpty()) {
            lblFooter.setText("⚠️ Дані не завантажилися. Перевірте інтернет та ключ Firebase (serviceAccountKey.json поруч з exe або в app/).");
            return;
        }
        try {
            String jsonContent = String.join("\n", lines);
            List<String[]> data = CloudStorage.parseJsonData(jsonContent);
            for (String[] row : data) {
                if (row.length >= 4) {
                    String num = row[0] != null ? row[0] : "";
                    if (num.isEmpty() || deletedLiftNumbers.contains(num)) continue;
                    String[] full = new String[LIFT_FIELDS];
                    for (int i = 0; i < LIFT_FIELDS; i++) full[i] = row.length > i && row[i] != null ? row[i] : "";
                    liftInfo.put(num, full);
                }
            }
            liftList.addAll(liftInfo.keySet().stream().sorted(liftNumberComparator()).collect(Collectors.toList()));
        } catch (Exception e) {
            lblFooter.setText("⚠️ Не вдалося завантажити дані. Перевірте інтернет з'єднання.");
        }
    }

    private void applyActionsLines(List<String> lines) {
        liftActions.clear();
        if (lines == null || lines.isEmpty()) {
            lblFooter.setText("⚠️ Роботи не завантажилися. Перевірте інтернет та ключ Firebase (serviceAccountKey.json).");
            return;
        }
        try {
            String jsonContent = String.join("\n", lines);
            List<String[]> data = CloudStorage.parseJsonData(jsonContent);
            for (String[] row : data) {
                addActionRowIfVisible(normalizeCachedActionRow(row));
            }
        } catch (Exception e) {
            lblFooter.setText("⚠️ Не вдалося завантажити дії. Перевірте інтернет з'єднання.");
        }
    }

    private void loadLiftActions(String name) {
        try {
            List<String> lines = CloudStorage.loadActions();
            if (!lines.isEmpty()) {
                String jsonContent = String.join("\n", lines);
                
                List<String[]> data = CloudStorage.parseJsonData(jsonContent);
                
                for (String[] row : data) {
                    addActionRowIfVisible(normalizeCachedActionRow(row));
                }
                
                return;
            }
        } catch (Exception e) {
        }
        
        lblFooter.setText("⚠️ Не вдалося завантажити дії. Перевірте інтернет з'єднання.");
    }

    private void appendCsv(String name, String[] fields) {
        updateCsvFile();
    }

    private String[] parse(String l) { List<String> r = new ArrayList<>(); boolean q = false; StringBuilder c = new StringBuilder();
        for (char ch : l.toCharArray()) { if (q) { if (ch == '"') q = false; else c.append(ch); } else if (ch == '"') q = true;
        else if (ch == ',') { r.add(c.toString()); c.setLength(0); } else c.append(ch); } r.add(c.toString());
        return r.toArray(new String[0]); }
    private String esc(String s) { return s.contains(",") ? '"' + s + '"' : s; }
    private String extractYear(String d) { if (d == null) return ""; var m = java.util.regex.Pattern.compile("(\\d{4})").matcher(d);
        String y = ""; while (m.find()) y = m.group(1); return y; }
    
    /**
     * Парсити дату з рядка (формат dd-MM-yyyy або dd.MM.yyyy)
     * Повертає null якщо не вдалося розпарсити
     */
    private java.time.LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isEmpty()) {
            return null;
        }
        try {
            java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
            return java.time.LocalDate.parse(dateStr, formatter);
        } catch (Exception e) {
            try {
                java.time.format.DateTimeFormatter formatter2 = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy");
                return java.time.LocalDate.parse(dateStr, formatter2);
            } catch (Exception e2) {
                return null;
            }
        }
    }

    /** Парсити день.місяць (напр. 04.03 або 4.3) для фільтра звітів. Рік ігнорується. Повертає LocalDate з year=2000 або null. */
    private java.time.LocalDate parseDayMonth(String text) {
        if (text == null || (text = text.trim()).isEmpty()) return null;
        String[] parts = text.split("\\.", -1);
        if (parts.length != 2) return null;
        try {
            int day = Integer.parseInt(parts[0].trim());
            int month = Integer.parseInt(parts[1].trim());
            if (month < 1 || month > 12 || day < 1 || day > 31) return null;
            return java.time.LocalDate.of(2000, month, Math.min(day, java.time.Month.of(month).maxLength()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final String[] REPORT_MONTH_LABELS = {
        "01 — Січень", "02 — Лютий", "03 — Березень", "04 — Квітень", "05 — Травень", "06 — Червень",
        "07 — Липень", "08 — Серпень", "09 — Вересень", "10 — Жовтень", "11 — Листопад", "12 — Грудень"
    };

    private Integer parseReportMonthSelection(String selection) {
        if (selection == null || selection.isEmpty()) return null;
        String s = selection.trim();
        int dash = s.indexOf('—');
        String numPart = dash > 0 ? s.substring(0, dash).trim() : s;
        try {
            int month = Integer.parseInt(numPart);
            if (month >= 1 && month <= 12) return month;
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    /**
     * Номер ліфта: лише ціле число (65) або з .00 (65.00). Інші варіанти (.01, .0 тощо) не допускаються.
     * @return нормалізований рядок або null якщо формат недійсний
     */
    private String normalizeLiftNumber(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        if (s.matches("\\d+")) return s;           // 65
        if (s.matches("\\d+\\.00")) return s;      // 65.00
        return null;
    }

    /** Компаратор для сортування номерів ліфтів: спочатку по числу (65, 66), потім 65 перед 65.00 */
    private Comparator<String> liftNumberComparator() {
        return Comparator.<String, Integer>comparing(num -> {
            String without = num.replace(".00", "");
            return Integer.parseInt(without);
        }).thenComparing(Comparator.naturalOrder());
    }

    private static final List<String> REPORT_WORKERS = List.of(
        "Лакіда Є.В.", "Логойда А.М.", "Пальок С.Є.", "Спех С.С.", "Кость М.М.",
        "Джанаєв П.О.", "Риган О.І.", "Цоган І.І.", "Пазяк В.В.", "Гасій М.Г.", "Басіров С.Ц.", "Матічак М.І."
    );

    /** Тип фільтра звіту: за закріпленням (усі ліфти особи + усі їхні роботи) або за виконавцем (усі ліфти, тільки роботи цієї особи). */
    private static final int REPORT_FILTER_NONE = 0;
    private static final int REPORT_FILTER_ASSIGNED = 1;  // Закріплений за: ліфти цієї особи, усі роботи по цих ліфтах (колонка Виконавець показує хто виконав)
    private static final int REPORT_FILTER_PERFORMER = 2; // Виконавець: усі ліфти, тільки роботи виконавця
    private static final int REPORT_FILTER_LIFTS = 3;     // Каталог ліфтів (без робіт)

    /** Збирає відфільтровані рядки звіту: [date, time, liftNum, address, job, worker]. Дата/місяць без року; рік — окремий фільтр. */
    private List<String[]> buildReportRows(String yearSel, java.time.LocalDate dateSel, Integer monthSel, String modelSel,
            String manufacturerSel, String customerSel, String organizationSel, String assignedSel, String performerSel) {
        return buildReportRows(yearSel, dateSel, monthSel, modelSel, manufacturerSel, customerSel, organizationSel, assignedSel, performerSel, null);
    }

    private List<String[]> buildReportRows(String yearSel, java.time.LocalDate dateSel, Integer monthSel, String modelSel,
            String manufacturerSel, String customerSel, String organizationSel, String assignedSel, String performerSel, String liftSel) {
        List<String[]> rows = new ArrayList<>();
        String liftSelNorm = (liftSel != null && !liftSel.isEmpty()) ? liftSel.trim() : null;
        for (Map.Entry<String, List<String[]>> en : liftActions.entrySet()) {
            String liftNum = en.getKey();
            String[] info = liftInfo.get(liftNum);
            String address = info != null && info.length > 1 ? info[1] : "";
            String assigned = info != null && info.length > 3 ? info[3] : "";
            String model = info != null && info.length > 4 ? info[4] : "";
            String manufacturer = info != null && info.length > 5 ? info[5] : "";
            String customer = info != null && info.length > 6 ? info[6] : "";
            String organization = info != null && info.length > 7 ? info[7] : "";

            if (liftSelNorm != null && !liftSelNorm.equals(liftNum != null ? liftNum.trim() : "")) continue;
            if (assignedSel != null && !assignedSel.isEmpty() && !assignedSel.equals(assigned)) continue;
            if (modelSel != null && !modelSel.isEmpty() && !modelSel.equals(model)) continue;
            if (manufacturerSel != null && !manufacturerSel.isEmpty() && !manufacturerSel.equals(manufacturer)) continue;
            if (customerSel != null && !customerSel.isEmpty() && !customerSel.equals(customer)) continue;
            if (organizationSel != null && !organizationSel.isEmpty() && !organizationSel.equals(organization)) continue;

            for (String[] w : en.getValue()) {
                String workYear = extractYear(w[1]);
                if (yearSel != null && !yearSel.isEmpty() && !yearSel.equals("Усі") && !yearSel.equals(workYear)) continue;
                if (dateSel != null) {
                    java.time.LocalDate wDate = parseDate(w[1]);
                    if (wDate == null || wDate.getMonth() != dateSel.getMonth() || wDate.getDayOfMonth() != dateSel.getDayOfMonth()) continue;
                } else if (monthSel != null) {
                    java.time.LocalDate wDate = parseDate(w[1]);
                    if (wDate == null || wDate.getMonthValue() != monthSel) continue;
                }
                String worker = w.length > 5 ? w[5] : "";
                if (performerSel != null && !performerSel.isEmpty() && !worker.contains(performerSel)) continue;
                rows.add(new String[]{ w[1], w[3], liftNum, address, w.length > 4 ? w[4] : "", worker });
            }
        }
        rows.sort((a, b) -> {
            java.time.LocalDate da = parseDate(a[0]);
            java.time.LocalDate db = parseDate(b[0]);
            if (da == null && db == null) return 0;
            if (da == null) return 1;
            if (db == null) return -1;
            int c = db.compareTo(da);
            if (c != 0) return c;
            return (a[1] + a[2]).compareTo(b[1] + b[2]);
        });
        return rows;
    }

    /**
     * Рядки каталогу ліфтів (без робіт):
     * [номер, адреса, статус, закріплений за, модель, виробник, замовник, організація, зав.№, ціна].
     */
    private List<String[]> buildReportLiftRows(String modelSel, String manufacturerSel,
            String customerSel, String organizationSel, String assignedSel, String liftSel) {
        List<String[]> rows = new ArrayList<>();
        String liftSelNorm = (liftSel != null && !liftSel.isEmpty()) ? liftSel.trim() : null;
        for (String[] info : liftInfo.values()) {
            if (info == null || info.length == 0) continue;
            String num = info[0] != null ? info[0].trim() : "";
            String address = info.length > 1 && info[1] != null ? info[1] : "";
            String status = info.length > 2 && info[2] != null ? info[2] : "";
            String assigned = info.length > 3 && info[3] != null ? info[3] : "";
            String model = info.length > 4 && info[4] != null ? info[4] : "";
            String manufacturer = info.length > 5 && info[5] != null ? info[5] : "";
            String customer = info.length > 6 && info[6] != null ? info[6] : "";
            String organization = info.length > 7 && info[7] != null ? info[7] : "";
            String factoryNumber = info.length > 8 && info[8] != null ? info[8] : "";
            String price = info.length > 9 && info[9] != null ? info[9] : "";

            if (liftSelNorm != null && !liftSelNorm.equals(num)) continue;
            if (assignedSel != null && !assignedSel.isEmpty() && !assignedSel.equals(assigned)) continue;
            if (modelSel != null && !modelSel.isEmpty() && !modelSel.equals(model)) continue;
            if (manufacturerSel != null && !manufacturerSel.isEmpty() && !manufacturerSel.equals(manufacturer)) continue;
            if (customerSel != null && !customerSel.isEmpty() && !customerSel.equals(customer)) continue;
            if (organizationSel != null && !organizationSel.isEmpty() && !organizationSel.equals(organization)) continue;

            rows.add(new String[]{
                num, address, status, assigned, model, manufacturer, customer, organization, factoryNumber, price
            });
        }
        rows.sort((a, b) -> compareLiftNumbers(
            a != null && a.length > 0 ? a[0] : null,
            b != null && b.length > 0 ? b[0] : null));
        return rows;
    }

    private String describeLiftReportFilters(String modelSel, String manufacturerSel,
            String customerSel, String organizationSel, String assignedSel, String liftSel) {
        List<String> parts = new ArrayList<>();
        if (liftSel != null && !liftSel.trim().isEmpty()) parts.add("Ліфт № " + liftSel.trim());
        if (modelSel != null && !modelSel.isEmpty()) parts.add("Модель: " + modelSel);
        if (manufacturerSel != null && !manufacturerSel.isEmpty()) parts.add("Виробник: " + manufacturerSel);
        if (customerSel != null && !customerSel.isEmpty()) parts.add("Замовник: " + customerSel);
        if (organizationSel != null && !organizationSel.isEmpty()) parts.add("Організація: " + organizationSel);
        if (assignedSel != null && !assignedSel.isEmpty()) parts.add("Закріплений за: " + assignedSel);
        return parts.isEmpty() ? "Усі ліфти" : String.join(" · ", parts);
    }

    private VBox buildReportViewPanel() {
        VBox panel = new VBox(12);
        panel.setPadding(new Insets(16));
        panel.getStyleClass().add("report-view-panel");
        panel.setStyle("-fx-background-color: #FFFFFF; -fx-background-radius: 8;");

        reportViewTitleLabel = createLabelWithIcon("Звіт за роботами", "/work.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 18));
        reportViewTitleLabel.getStyleClass().add("title");

        reportSummaryLabel = new Label("");
        reportSummaryLabel.setFont(Font.font("Inter", FontWeight.MEDIUM, 13));
        reportSummaryLabel.setTextFill(Color.web("#374151"));

        reportTableView = new TableView<>();
        reportTableView.setPlaceholder(new Label("Немає даних звіту."));
        reportTableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        reportTableView.setPrefHeight(400);
        VBox.setVgrow(reportTableView, Priority.ALWAYS);
        configureReportTableColumns(false);
        reportTableView.setRowFactory(tv -> new TableRow<String[]>() {
            @Override protected void updateItem(String[] item, boolean empty) {
                super.updateItem(item, empty);
                setPrefHeight(lastReportLiftCatalog ? Region.USE_COMPUTED_SIZE : Region.USE_PREF_SIZE);
                int liftIdx = lastReportLiftCatalog ? 0 : 2;
                if (empty || item == null || item.length <= liftIdx) {
                    setStyle("");
                } else {
                    String color = reportLiftRowColor.get(item[liftIdx]);
                    setStyle(color != null ? "-fx-background-color: " + color + ";" : "");
                }
            }
        });

        Button backBtn = new Button("Назад до ліфта");
        backBtn.getStyleClass().add("btn-ghost");
        ImageView backIcon = createIcon("/left.png", 14);
        if (backIcon != null) backBtn.setGraphic(backIcon);
        backBtn.setOnAction(e -> {
            centerContentVBox.setVisible(true);
            reportViewPanel.setVisible(false);
        });

        Button exportPdfFromReportBtn = new Button("Завантажити звіт (PDF)");
        exportPdfFromReportBtn.getStyleClass().add("btn-accent");
        ImageView pdfIcon = createIcon("/work.png", 14);
        if (pdfIcon != null) exportPdfFromReportBtn.setGraphic(pdfIcon);
        exportPdfFromReportBtn.setOnAction(e -> {
            if (lastReportRows.isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "Звіт", "Немає даних для експорту. Сформуйте звіт у діалозі «Звіти».");
                return;
            }
            javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
            fc.setTitle("Зберегти звіт PDF");
            fc.setInitialFileName("Звіт_" + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) + ".pdf");
            fc.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("PDF", "*.pdf"));
            java.io.File file = fc.showSaveDialog(reportViewPanel.getScene().getWindow());
            if (file == null) return;
            try {
                createReportPdfDocument(file, lastReportRows, lastReportHideWorker, lastReportFilterType, lastReportFilterName, lastReportLiftCatalog);
                showToast("Звіт збережено: " + file.getName());
            } catch (Exception ex) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося створити PDF: " + ex.getMessage());
            }
        });

        Button saveJsonBtn = new Button("Зберегти звіт (JSON)");
        saveJsonBtn.getStyleClass().add("btn-ghost");
        ImageView saveIcon = createIcon("/work.png", 14);
        if (saveIcon != null) saveJsonBtn.setGraphic(saveIcon);
        saveJsonBtn.setOnAction(e -> {
            if (lastReportRows.isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "Звіт", "Немає даних для збереження. Сформуйте звіт у діалозі «Звіти».");
                return;
            }
            promptSaveReportAsJson();
        });

        HBox buttons = new HBox(10);
        buttons.getChildren().addAll(backBtn, exportPdfFromReportBtn, saveJsonBtn);

        panel.getChildren().addAll(reportViewTitleLabel, reportSummaryLabel, reportTableView, buttons);
        return panel;
    }

    private TableCell<String[], String> createReportWrappingCell() {
        return new TableCell<String[], String>() {
            private final Text text = new Text();
            {
                text.getStyleClass().add("report-cell-text");
                setGraphic(text);
                setPrefHeight(Region.USE_COMPUTED_SIZE);
                setMinHeight(Region.USE_PREF_SIZE);
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                text.wrappingWidthProperty().bind(widthProperty().subtract(16));
            }
            @Override protected void updateItem(String s, boolean empty) {
                super.updateItem(s, empty);
                if (empty || s == null || s.isEmpty()) {
                    text.setText("");
                } else {
                    text.setText(s);
                }
            }
        };
    }

    private void configureReportTableColumns(boolean liftCatalog) {
        reportTableView.getColumns().clear();
        if (liftCatalog) {
            reportTableView.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
            reportTableView.setFixedCellSize(-1);
        } else {
            reportTableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
            reportTableView.setFixedCellSize(Region.USE_PREF_SIZE);
        }
        String[] colNames;
        double[] colWidthHints;
        boolean[] wrapCols;
        int liftColIdx;
        if (liftCatalog) {
            colNames = new String[]{
                "Ліфт №", "Адреса", "Статус", "Закріплений за", "Модель", "Виробник",
                "Замовник", "Організація", "Заводський номер", "Ціна"
            };
            colWidthHints = new double[]{58, 228, 82, 122, 112, 98, 158, 210, 118, 76};
            wrapCols = new boolean[]{false, true, false, true, true, true, true, true, false, false};
            liftColIdx = 0;
        } else {
            colNames = new String[]{"Дата", "Час", "Ліфт №", "Адреса", "Робота", "Виконавець"};
            colWidthHints = new double[]{80, 70, 90, 260, 260, 140};
            wrapCols = new boolean[]{false, false, false, true, true, true};
            liftColIdx = 2;
        }
        for (int i = 0; i < colNames.length; i++) {
            final int idx = i;
            TableColumn<String[], String> col = new TableColumn<>(colNames[i]);
            col.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue() != null && c.getValue().length > idx ? c.getValue()[idx] : ""));
            col.setPrefWidth(colWidthHints[i]);
            col.setMinWidth(colWidthHints[i]);
            if (idx == liftColIdx) {
                col.setCellFactory(tc -> new TableCell<String[], String>() {
                    @Override protected void updateItem(String s, boolean empty) {
                        super.updateItem(s, empty);
                        if (empty || s == null) {
                            setText(null);
                            setStyle("");
                        } else {
                            setText(s);
                            String accent = reportLiftAccentColor.getOrDefault(s, "#1F2937");
                            setStyle("-fx-font-weight: 800; -fx-text-fill: " + accent + ";");
                        }
                    }
                });
            } else if (wrapCols[idx]) {
                col.setCellFactory(tc -> createReportWrappingCell());
            }
            reportTableView.getColumns().add(col);
        }
    }

    private void showReportInMainView(List<String[]> rows, int filterType, String filterName, boolean hideWorker) {
        showReportInMainView(rows, filterType, filterName, hideWorker, null, false);
    }

    /** Те саме, але з опційною назвою збереженого звіту (показується у підсумковому рядку). */
    private void showReportInMainView(List<String[]> rows, int filterType, String filterName, boolean hideWorker, String savedName) {
        showReportInMainView(rows, filterType, filterName, hideWorker, savedName, false);
    }

    private void showReportInMainView(List<String[]> rows, int filterType, String filterName, boolean hideWorker,
            String savedName, boolean liftCatalog) {
        List<String[]> working = new ArrayList<>(rows);
        lastReportLiftCatalog = liftCatalog;
        configureReportTableColumns(liftCatalog);
        if (reportViewTitleLabel != null) {
            reportViewTitleLabel.setText(liftCatalog ? "Звіт по ліфтах" : "Звіт за роботами");
        }

        int liftIdx = liftCatalog ? 0 : 2;
        Set<String> uniqueLifts = new LinkedHashSet<>();
        for (String[] r : working) if (r != null && r.length > liftIdx) uniqueLifts.add(r[liftIdx]);

        if (liftCatalog) {
            working.sort((a, b) -> compareLiftNumbers(
                a != null && a.length > 0 ? a[0] : null,
                b != null && b.length > 0 ? b[0] : null));
        } else if (uniqueLifts.size() > 1) {
            Comparator<String[]> byLift = (a, b) -> compareLiftNumbers(
                a != null && a.length > 2 ? a[2] : null,
                b != null && b.length > 2 ? b[2] : null);
            Comparator<String[]> byDateDesc = (a, b) -> {
                java.time.LocalDate da = parseDate(a != null && a.length > 0 ? a[0] : null);
                java.time.LocalDate db = parseDate(b != null && b.length > 0 ? b[0] : null);
                if (da == null && db == null) return 0;
                if (da == null) return 1;
                if (db == null) return -1;
                return db.compareTo(da);
            };
            Comparator<String[]> byTime = (a, b) -> {
                String ta = a != null && a.length > 1 && a[1] != null ? a[1] : "";
                String tb = b != null && b.length > 1 && b[1] != null ? b[1] : "";
                return ta.compareTo(tb);
            };
            working.sort(byLift.thenComparing(byDateDesc).thenComparing(byTime));
        }

        List<String> orderedLifts = new ArrayList<>(uniqueLifts);
        orderedLifts.sort(this::compareLiftNumbers);
        reportLiftRowColor.clear();
        reportLiftAccentColor.clear();
        for (int i = 0; i < orderedLifts.size(); i++) {
            String lift = orderedLifts.get(i);
            reportLiftRowColor.put(lift, REPORT_LIFT_ROW_COLORS[i % REPORT_LIFT_ROW_COLORS.length]);
            reportLiftAccentColor.put(lift, REPORT_LIFT_ACCENT_COLORS[i % REPORT_LIFT_ACCENT_COLORS.length]);
        }

        lastReportRows = new ArrayList<>(working);
        lastReportFilterType = filterType;
        lastReportFilterName = filterName;
        lastReportHideWorker = hideWorker;
        lastReportSavedName = savedName;
        reportTableView.setItems(FXCollections.observableArrayList(working));
        updateReportSummaryLabel();
        centerContentVBox.setVisible(false);
        reportViewPanel.setVisible(true);
        persistLastReport();
    }

    /** Постійно зберігає поточний (останній) звіт на диск, щоб його можна було повторно відкрити кнопкою «Останній звіт». */
    private void persistLastReport() {
        if (lastReportRows == null || lastReportRows.isEmpty()) return;
        try {
            java.io.File file = new java.io.File(savedReportsDir(), LAST_REPORT_FILE + ".json");
            String displayName = lastReportSavedName != null && !lastReportSavedName.isEmpty()
                ? lastReportSavedName
                : (lastReportFilterName != null && !lastReportFilterName.isEmpty() ? lastReportFilterName : "Останній звіт");
            saveReportAsJson(file, displayName, lastReportRows, lastReportFilterType, lastReportFilterName,
                lastReportHideWorker, lastReportLiftCatalog);
        } catch (Exception ex) {
            System.err.println("⚠️ Не вдалося автозберегти останній звіт: " + ex.getMessage());
        }
    }

    private void openLastReport() {
        java.io.File file = new java.io.File(savedReportsDir(), LAST_REPORT_FILE + ".json");
        if (!file.exists()) {
            showAlert(Alert.AlertType.INFORMATION, "Останній звіт",
                "Ще немає збереженого останнього звіту. Спочатку сформуйте звіт у діалозі «Звіти».");
            return;
        }
        if (!loadSavedReportByName(LAST_REPORT_FILE)) {
            return;
        }
    }

    private void updateReportSummaryLabel() {
        if (reportSummaryLabel == null) return;
        int rows = lastReportRows.size();
        int liftIdx = lastReportLiftCatalog ? 0 : 2;
        Set<String> lifts = new LinkedHashSet<>();
        for (String[] r : lastReportRows) {
            if (r != null && r.length > liftIdx && r[liftIdx] != null) lifts.add(r[liftIdx]);
        }
        StringBuilder sb = new StringBuilder();
        if (lastReportLiftCatalog) {
            sb.append("Ліфтів: ").append(rows);
        } else {
            sb.append("Записів: ").append(rows);
            if (!lifts.isEmpty()) sb.append("  ·  Ліфтів: ").append(lifts.size());
        }
        if (lastReportSavedName != null && !lastReportSavedName.isEmpty()) {
            sb.append("  ·  Збережений звіт: \"").append(lastReportSavedName).append("\"");
        } else if (lastReportFilterName != null && !lastReportFilterName.isEmpty()) {
            String prefix = lastReportFilterType == REPORT_FILTER_ASSIGNED ? "Закріплений за: "
                : lastReportFilterType == REPORT_FILTER_PERFORMER ? "Виконавець: "
                : lastReportFilterType == REPORT_FILTER_LIFTS ? "Фільтр: " : "";
            sb.append("  ·  ").append(prefix).append(lastReportFilterName);
        }
        reportSummaryLabel.setText(sb.toString());
    }

    private java.io.File savedReportsDir() {
        java.io.File dir = new java.io.File(SAVED_REPORTS_DIR);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private String sanitizeReportFileName(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        if (s.isEmpty()) s = "report";
        if (s.length() > 80) s = s.substring(0, 80);
        return s;
    }

    /** Список наявних збережених звітів (за назвою без розширення, відсортовано за датою змін). */
    private List<String> listSavedReportNames() {
        java.io.File dir = savedReportsDir();
        java.io.File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return new ArrayList<>();
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        List<String> result = new ArrayList<>();
        for (java.io.File f : files) {
            String n = f.getName();
            String base = n.substring(0, n.length() - 5);
            if (LAST_REPORT_FILE.equals(base)) continue; // службовий автозбережений файл — приховуємо
            result.add(base);
        }
        return result;
    }

    private void promptSaveReportAsJson() {
        TextInputDialog dialog = new TextInputDialog(
            lastReportSavedName != null && !lastReportSavedName.isEmpty()
                ? lastReportSavedName
                : "Звіт_" + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        );
        dialog.setTitle("Зберегти звіт (JSON)");
        dialog.setHeaderText("Введіть назву збереженого звіту");
        dialog.setContentText("Назва:");
        if (reportViewPanel.getScene() != null && reportViewPanel.getScene().getWindow() != null) {
            dialog.initOwner(reportViewPanel.getScene().getWindow());
        }
        Optional<String> res = dialog.showAndWait();
        if (res.isEmpty()) return;
        String name = res.get().trim();
        if (name.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "Збереження", "Назва не може бути порожньою.");
            return;
        }
        String safe = sanitizeReportFileName(name);
        java.io.File file = new java.io.File(savedReportsDir(), safe + ".json");
        if (file.exists()) {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "Звіт з такою назвою вже існує. Перезаписати?",
                ButtonType.YES, ButtonType.NO);
            confirm.setTitle("Збереження");
            confirm.setHeaderText(null);
            if (reportViewPanel.getScene() != null && reportViewPanel.getScene().getWindow() != null) {
                confirm.initOwner(reportViewPanel.getScene().getWindow());
            }
            Optional<ButtonType> ans = confirm.showAndWait();
            if (ans.isEmpty() || ans.get() != ButtonType.YES) return;
        }
        try {
            saveReportAsJson(file, name, lastReportRows, lastReportFilterType, lastReportFilterName,
                lastReportHideWorker, lastReportLiftCatalog);
            lastReportSavedName = name;
            updateReportSummaryLabel();
            showToast("Звіт збережено: " + file.getName());
        } catch (Exception ex) {
            showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося зберегти JSON: " + ex.getMessage());
        }
    }

    private void saveReportAsJson(java.io.File file, String name, List<String[]> rows,
                                  int filterType, String filterName, boolean hideWorker, boolean liftCatalog) throws Exception {
        JSONObject root = new JSONObject();
        root.put("name", name == null ? "" : name);
        root.put("savedAt", java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        root.put("filterType", filterType);
        root.put("filterName", filterName == null ? "" : filterName);
        root.put("hideWorker", hideWorker);
        root.put("reportKind", liftCatalog ? "lifts" : "jobs");
        JSONArray arr = new JSONArray();
        for (String[] r : rows) {
            JSONObject o = new JSONObject();
            if (liftCatalog) {
                o.put("lift", r != null && r.length > 0 ? safeStr(r[0]) : "");
                o.put("address", r != null && r.length > 1 ? safeStr(r[1]) : "");
                o.put("status", r != null && r.length > 2 ? safeStr(r[2]) : "");
                o.put("assigned", r != null && r.length > 3 ? safeStr(r[3]) : "");
                o.put("model", r != null && r.length > 4 ? safeStr(r[4]) : "");
                o.put("manufacturer", r != null && r.length > 5 ? safeStr(r[5]) : "");
                o.put("customer", r != null && r.length > 6 ? safeStr(r[6]) : "");
                o.put("organization", r != null && r.length > 7 ? safeStr(r[7]) : "");
                o.put("factoryNumber", r != null && r.length > 8 ? safeStr(r[8]) : "");
                o.put("price", r != null && r.length > 9 ? safeStr(r[9]) : "");
            } else {
                o.put("date", r != null && r.length > 0 ? safeStr(r[0]) : "");
                o.put("time", r != null && r.length > 1 ? safeStr(r[1]) : "");
                o.put("lift", r != null && r.length > 2 ? safeStr(r[2]) : "");
                o.put("address", r != null && r.length > 3 ? safeStr(r[3]) : "");
                o.put("job", r != null && r.length > 4 ? safeStr(r[4]) : "");
                o.put("worker", r != null && r.length > 5 ? safeStr(r[5]) : "");
            }
            arr.put(o);
        }
        root.put("rows", arr);
        try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
            w.write(root.toString(2));
        }
    }

    private String safeStr(String s) { return s == null ? "" : s; }

    /** Завантажити збережений звіт за назвою (без .json) і показати його у головному вікні. */
    private boolean loadSavedReportByName(String name) {
        if (name == null || name.isEmpty()) return false;
        java.io.File file = new java.io.File(savedReportsDir(), sanitizeReportFileName(name) + ".json");
        if (!file.exists()) {
            java.io.File alt = new java.io.File(savedReportsDir(), name + ".json");
            if (alt.exists()) file = alt;
            else {
                showAlert(Alert.AlertType.WARNING, "Звіт", "Файл збереженого звіту не знайдено: " + name);
                return false;
            }
        }
        try {
            String content;
            try (java.io.InputStream in = new java.io.FileInputStream(file)) {
                content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            JSONObject root = new JSONObject(content);
            String savedName = root.optString("name", name);
            int filterType = root.optInt("filterType", REPORT_FILTER_NONE);
            String filterName = root.optString("filterName", "");
            boolean hideWorker = root.optBoolean("hideWorker", false);
            boolean liftCatalog = "lifts".equals(root.optString("reportKind", "jobs"));
            JSONArray arr = root.optJSONArray("rows");
            List<String[]> rows = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    if (liftCatalog) {
                        rows.add(new String[]{
                            o.optString("lift", ""),
                            o.optString("address", ""),
                            o.optString("status", ""),
                            o.optString("assigned", ""),
                            o.optString("model", ""),
                            o.optString("manufacturer", ""),
                            o.optString("customer", ""),
                            o.optString("organization", ""),
                            o.optString("factoryNumber", ""),
                            o.optString("price", "")
                        });
                    } else {
                        rows.add(new String[]{
                            o.optString("date", ""),
                            o.optString("time", ""),
                            o.optString("lift", ""),
                            o.optString("address", ""),
                            o.optString("job", ""),
                            o.optString("worker", "")
                        });
                    }
                }
            }
            if (rows.isEmpty()) {
                showAlert(Alert.AlertType.INFORMATION, "Звіт", "Збережений звіт порожній.");
                return false;
            }
            showReportInMainView(rows, filterType, filterName.isEmpty() ? null : filterName, hideWorker, savedName, liftCatalog);
            return true;
        } catch (Exception ex) {
            showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося прочитати звіт: " + ex.getMessage());
            return false;
        }
    }

    /** Натуральне порівняння номерів ліфтів. Числові — за значенням, нечислові — за рядком. Числові завжди перед нечисловими (щоб порівняння було транзитивним). */
    private int compareLiftNumbers(String a, String b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        String aTrim = a.trim();
        String bTrim = b.trim();
        Double da = tryParseLiftNumeric(aTrim);
        Double db = tryParseLiftNumeric(bTrim);
        if (da != null && db != null) {
            int c = Double.compare(da, db);
            if (c != 0) return c;
            return aTrim.compareToIgnoreCase(bTrim);
        }
        if (da != null) return -1;
        if (db != null) return 1;
        return aTrim.compareToIgnoreCase(bTrim);
    }

    private Double tryParseLiftNumeric(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void openReportsDialog() {
        Stage stage = new Stage();
        stage.initOwner(lblLiftNum != null && lblLiftNum.getScene() != null ? lblLiftNum.getScene().getWindow() : null);
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setTitle("Звіти");

        VBox card = new VBox(12);
        card.setPadding(new Insets(18));
        card.getStyleClass().add("dialog-card");
        card.setPrefWidth(DIALOG_SCROLL_WIDTH);
        card.setMaxWidth(DIALOG_SCROLL_WIDTH);
        card.setFillWidth(true);

        Label title = createLabelWithIcon("Звіт за роботами", "/work.png", 18, Font.font("Inter", FontWeight.SEMI_BOLD, 17));
        title.getStyleClass().add("title");

        Set<String> allYears = new TreeSet<>(Comparator.reverseOrder());
        for (List<String[]> list : liftActions.values()) {
            for (String[] w : list) allYears.add(extractYear(w[1]));
        }
        allYears.remove("");
        List<String> models = liftInfo.values().stream()
            .map(i -> i.length > 4 ? i[4] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> manufacturers = liftInfo.values().stream()
            .map(i -> i.length > 5 ? i[5] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> customers = liftInfo.values().stream()
            .map(i -> i.length > 6 ? i[6] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> organizations = liftInfo.values().stream()
            .map(i -> i.length > 7 ? i[7] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> assignedList = liftInfo.values().stream()
            .map(i -> i.length > 3 ? i[3] : "").filter(s -> s != null && !s.trim().isEmpty()).distinct().sorted().collect(Collectors.toList());
        List<String> allLiftNumbers = new ArrayList<>(liftInfo.keySet());
        allLiftNumbers.removeIf(n -> n == null || n.isBlank());
        allLiftNumbers.sort(this::compareLiftNumbers);

        Font labelFont = Font.font("Inter", FontWeight.MEDIUM, 13);

        ComboBox<String> cbLift = new ComboBox<>();
        cbLift.setPromptText("— Усі ліфти —");
        cbLift.getItems().add("");
        cbLift.getItems().addAll(allLiftNumbers);
        cbLift.setEditable(true);
        cbLift.setPrefWidth(200);
        cbLift.getStyleClass().add("form-field");

        ComboBox<String> cbYear = new ComboBox<>();
        cbYear.setPromptText("Усі роки");
        cbYear.getItems().add("Усі");
        cbYear.getItems().addAll(allYears);
        cbYear.getSelectionModel().selectFirst();
        cbYear.setPrefWidth(200);
        cbYear.getStyleClass().add("form-field");
        TextField tfDate = new TextField();
        tfDate.setPromptText("дд.мм, напр. 04.03");
        tfDate.setPrefWidth(200);
        tfDate.getStyleClass().add("form-field");
        ComboBox<String> cbMonth = new ComboBox<>();
        cbMonth.setPromptText("— Усі місяці —");
        cbMonth.getItems().add("");
        cbMonth.getItems().addAll(REPORT_MONTH_LABELS);
        cbMonth.setPrefWidth(200);
        cbMonth.getStyleClass().add("form-field");
        ComboBox<String> cbModel = new ComboBox<>();
        cbModel.setPromptText("— Модель —");
        cbModel.getItems().add("");
        cbModel.getItems().addAll(models);
        cbModel.setPrefWidth(200);
        cbModel.getStyleClass().add("form-field");
        ComboBox<String> cbManufacturer = new ComboBox<>();
        cbManufacturer.setPromptText("— Виробник —");
        cbManufacturer.getItems().add("");
        cbManufacturer.getItems().addAll(manufacturers);
        cbManufacturer.setPrefWidth(200);
        cbManufacturer.getStyleClass().add("form-field");
        ComboBox<String> cbCustomer = new ComboBox<>();
        cbCustomer.setPromptText("— Замовник —");
        cbCustomer.getItems().add("");
        cbCustomer.getItems().addAll(customers);
        cbCustomer.setPrefWidth(200);
        cbCustomer.getStyleClass().add("form-field");
        ComboBox<String> cbOrganization = new ComboBox<>();
        cbOrganization.setPromptText("— Організація (фірма) —");
        cbOrganization.getItems().add("");
        cbOrganization.getItems().addAll(organizations);
        cbOrganization.setPrefWidth(200);
        cbOrganization.getStyleClass().add("form-field");
        ComboBox<String> cbAssigned = new ComboBox<>();
        cbAssigned.setPromptText("— Закріплений за —");
        cbAssigned.getItems().add("");
        cbAssigned.getItems().addAll(assignedList);
        cbAssigned.setPrefWidth(200);
        cbAssigned.getStyleClass().add("form-field");
        ComboBox<String> cbPerformerReport = new ComboBox<>();
        cbPerformerReport.setPromptText("— Виконавець —");
        cbPerformerReport.getItems().add("");
        cbPerformerReport.getItems().addAll(REPORT_WORKERS);
        cbPerformerReport.setPrefWidth(200);
        cbPerformerReport.getStyleClass().add("form-field");

        cbAssigned.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isEmpty()) cbPerformerReport.getSelectionModel().select(0);
        });
        cbPerformerReport.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isEmpty()) cbAssigned.getSelectionModel().select(0);
        });

        ComboBox<String> cbSavedReport = new ComboBox<>();
        cbSavedReport.setPromptText("— Збережений звіт —");
        cbSavedReport.getItems().add("");
        cbSavedReport.getItems().addAll(listSavedReportNames());
        cbSavedReport.setPrefWidth(260);
        cbSavedReport.setMaxWidth(Double.MAX_VALUE);
        cbSavedReport.getStyleClass().add("form-field");
        HBox.setHgrow(cbSavedReport, Priority.ALWAYS);
        Button openSavedBtn = new Button("Відкрити");
        openSavedBtn.getStyleClass().add("btn-accent");
        openSavedBtn.setMinWidth(Region.USE_PREF_SIZE);
        openSavedBtn.setOnAction(ev -> {
            String n = cbSavedReport.getSelectionModel().getSelectedItem();
            if (n == null || n.isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "Звіт", "Оберіть збережений звіт зі списку.");
                return;
            }
            if (loadSavedReportByName(n)) stage.close();
        });
        Button deleteSavedBtn = new Button("Видалити");
        deleteSavedBtn.getStyleClass().add("btn-ghost");
        deleteSavedBtn.setMinWidth(Region.USE_PREF_SIZE);
        deleteSavedBtn.setOnAction(ev -> {
            String n = cbSavedReport.getSelectionModel().getSelectedItem();
            if (n == null || n.isEmpty()) return;
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "Видалити збережений звіт «" + n + "»?",
                ButtonType.YES, ButtonType.NO);
            confirm.setTitle("Видалення");
            confirm.setHeaderText(null);
            confirm.initOwner(stage);
            Optional<ButtonType> ans = confirm.showAndWait();
            if (ans.isEmpty() || ans.get() != ButtonType.YES) return;
            java.io.File f = new java.io.File(savedReportsDir(), sanitizeReportFileName(n) + ".json");
            if (!f.exists()) f = new java.io.File(savedReportsDir(), n + ".json");
            if (f.exists() && f.delete()) {
                cbSavedReport.getItems().remove(n);
                cbSavedReport.getSelectionModel().select(0);
                showToast("Звіт видалено: " + n);
            } else {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося видалити файл звіту.");
            }
        });
        Label savedReportLabel = new Label("Збережений звіт:");
        savedReportLabel.setFont(labelFont);
        savedReportLabel.setTextFill(Color.web("#1a1a1a"));
        HBox savedControls = new HBox(8, cbSavedReport, openSavedBtn, deleteSavedBtn);
        savedControls.setAlignment(Pos.CENTER_LEFT);
        VBox savedSection = new VBox(6, savedReportLabel, savedControls);
        savedSection.getStyleClass().add("report-filters-panel");
        savedSection.setPadding(new Insets(12, 16, 12, 16));

        VBox filters = new VBox(8);
        filters.setFillWidth(true);
        filters.getChildren().addAll(
            createReportFilterRow("Ліфт №:", cbLift, labelFont),
            createReportFilterRow("Рік:", cbYear, labelFont),
            createReportFilterRow("Дата (день.місяць, без року):", tfDate, labelFont),
            createReportFilterRow("Місяць (усі дні місяця, без року):", cbMonth, labelFont),
            createReportFilterRow("Модель:", cbModel, labelFont),
            createReportFilterRow("Виробник:", cbManufacturer, labelFont),
            createReportFilterRow("Замовник:", cbCustomer, labelFont),
            createReportFilterRow("Організація (фірма):", cbOrganization, labelFont),
            createReportFilterRow("Закріплений за (усі ліфти цієї особи та усі їхні роботи):", cbAssigned, labelFont),
            createReportFilterRow("Виконавець (усі ліфти, тільки роботи цієї особи):", cbPerformerReport, labelFont)
        );

        CheckBox cbLiftCatalog = new CheckBox("Лише ліфти (без робіт) — номер і дані з картки ліфта");
        cbLiftCatalog.setFont(Font.font("Inter", FontWeight.MEDIUM, 13));
        cbLiftCatalog.setWrapText(true);
        cbLiftCatalog.setMaxWidth(Double.MAX_VALUE);
        filters.getChildren().add(cbLiftCatalog);

        Runnable applyLiftCatalogMode = () -> {
            boolean liftsOnly = cbLiftCatalog.isSelected();
            cbYear.setDisable(liftsOnly);
            tfDate.setDisable(liftsOnly);
            cbMonth.setDisable(liftsOnly);
            cbPerformerReport.setDisable(liftsOnly);
            if (liftsOnly) {
                cbYear.getSelectionModel().selectFirst();
                tfDate.clear();
                cbMonth.getSelectionModel().selectFirst();
                cbPerformerReport.getSelectionModel().selectFirst();
            }
        };
        cbLiftCatalog.selectedProperty().addListener((obs, o, n) -> applyLiftCatalogMode.run());
        applyLiftCatalogMode.run();

        for (ComboBox<String> cb : java.util.List.of(cbLift, cbYear, cbMonth, cbModel, cbManufacturer, cbCustomer, cbOrganization, cbAssigned, cbPerformerReport, cbSavedReport)) {
            setupComboBoxKeyboardNav(cb);
        }

        VBox filtersPanel = new VBox(filters);
        filtersPanel.getStyleClass().add("report-filters-panel");
        filtersPanel.setPadding(new Insets(12));

        Label hint = new Label("Звіт за роботами — фільтри року, дати (конкретний день), місяця (усі дні) або виконавця. Режим «Лише ліфти» — список ліфтів без історії робіт (фільтри за моделлю, виробником, замовником, організацією тощо).");
        hint.setFont(Font.font("Inter", 12));
        hint.setTextFill(Color.web("#555"));
        hint.setWrapText(true);

        Button viewInProgramBtn = new Button("Переглянути звіт в програмі");
        viewInProgramBtn.getStyleClass().add("btn-accent");
        ImageView viewIcon = createIcon("/work.png", 16);
        if (viewIcon != null) viewInProgramBtn.setGraphic(viewIcon);
        viewInProgramBtn.setOnAction(e -> {
            String modelVal = cbModel.getSelectionModel().getSelectedItem();
            String manufacturerVal = cbManufacturer.getSelectionModel().getSelectedItem();
            String customerVal = cbCustomer.getSelectionModel().getSelectedItem();
            String organizationVal = cbOrganization.getSelectionModel().getSelectedItem();
            String assignedVal = cbAssigned.getSelectionModel().getSelectedItem();
            String liftSel = cbLift.getEditor() != null ? cbLift.getEditor().getText() : cbLift.getSelectionModel().getSelectedItem();
            if (cbLiftCatalog.isSelected()) {
                List<String[]> rows = buildReportLiftRows(modelVal, manufacturerVal, customerVal, organizationVal, assignedVal, liftSel);
                if (rows.isEmpty()) {
                    showAlert(Alert.AlertType.INFORMATION, "Звіт", "За обраними фільтрами ліфтів не знайдено.");
                    return;
                }
                String filterName = describeLiftReportFilters(modelVal, manufacturerVal, customerVal, organizationVal, assignedVal, liftSel);
                showReportInMainView(rows, REPORT_FILTER_LIFTS, filterName, false, null, true);
                stage.close();
                return;
            }
            String yearSel = cbYear.getSelectionModel().getSelectedItem();
            if (yearSel == null) yearSel = "Усі";
            java.time.LocalDate dateFilter = parseDayMonth(tfDate.getText());
            Integer monthFilter = dateFilter != null ? null : parseReportMonthSelection(cbMonth.getSelectionModel().getSelectedItem());
            List<String[]> rows = buildReportRows(yearSel, dateFilter, monthFilter,
                modelVal, manufacturerVal, customerVal, organizationVal, assignedVal,
                cbPerformerReport.getSelectionModel().getSelectedItem(),
                liftSel);
            if (rows.isEmpty()) {
                showAlert(Alert.AlertType.INFORMATION, "Звіт", "За обраними фільтрами робіт не знайдено.");
            } else {
                String performerVal = cbPerformerReport.getSelectionModel().getSelectedItem();
                boolean hasAssigned = assignedVal != null && !assignedVal.isEmpty();
                boolean hasPerformer = performerVal != null && !performerVal.isEmpty();
                int filterType = REPORT_FILTER_NONE;
                String filterName = null;
                boolean hideWorker = false;
                if (hasAssigned) {
                    filterType = REPORT_FILTER_ASSIGNED;
                    filterName = assignedVal;
                    hideWorker = false;
                } else if (hasPerformer) {
                    filterType = REPORT_FILTER_PERFORMER;
                    filterName = performerVal;
                    hideWorker = true;
                }
                showReportInMainView(rows, filterType, filterName, hideWorker);
                stage.close();
            }
        });

        Button downloadPdfBtn = new Button("Завантажити звіт (PDF)");
        downloadPdfBtn.getStyleClass().add("btn-accent");
        ImageView pdfIcon = createIcon("/work.png", 16);
        if (pdfIcon != null) downloadPdfBtn.setGraphic(pdfIcon);
        downloadPdfBtn.setOnAction(e -> {
            String modelVal = cbModel.getSelectionModel().getSelectedItem();
            String manufacturerVal = cbManufacturer.getSelectionModel().getSelectedItem();
            String customerVal = cbCustomer.getSelectionModel().getSelectedItem();
            String organizationVal = cbOrganization.getSelectionModel().getSelectedItem();
            String assignedVal = cbAssigned.getSelectionModel().getSelectedItem();
            String liftSel = cbLift.getEditor() != null ? cbLift.getEditor().getText() : cbLift.getSelectionModel().getSelectedItem();
            final List<String[]> rows;
            final int filterType;
            final String filterName;
            final boolean hideWorker;
            final boolean liftCatalog;
            if (cbLiftCatalog.isSelected()) {
                rows = buildReportLiftRows(modelVal, manufacturerVal, customerVal, organizationVal, assignedVal, liftSel);
                if (rows.isEmpty()) {
                    showAlert(Alert.AlertType.WARNING, "Звіт", "За обраними фільтрами ліфтів не знайдено.");
                    return;
                }
                filterType = REPORT_FILTER_LIFTS;
                filterName = describeLiftReportFilters(modelVal, manufacturerVal, customerVal, organizationVal, assignedVal, liftSel);
                hideWorker = false;
                liftCatalog = true;
            } else {
                String yearSel = cbYear.getSelectionModel().getSelectedItem();
                if (yearSel == null) yearSel = "Усі";
                java.time.LocalDate dateFilter = parseDayMonth(tfDate.getText());
                Integer monthFilter = dateFilter != null ? null : parseReportMonthSelection(cbMonth.getSelectionModel().getSelectedItem());
                rows = buildReportRows(yearSel, dateFilter, monthFilter,
                    modelVal, manufacturerVal, customerVal, organizationVal, assignedVal,
                    cbPerformerReport.getSelectionModel().getSelectedItem(),
                    liftSel);
                if (rows.isEmpty()) {
                    showAlert(Alert.AlertType.WARNING, "Звіт", "За обраними фільтрами робіт не знайдено.");
                    return;
                }
                String performerVal = cbPerformerReport.getSelectionModel().getSelectedItem();
                boolean hasAssigned = assignedVal != null && !assignedVal.isEmpty();
                boolean hasPerformer = performerVal != null && !performerVal.isEmpty();
                filterType = hasAssigned ? REPORT_FILTER_ASSIGNED : hasPerformer ? REPORT_FILTER_PERFORMER : REPORT_FILTER_NONE;
                filterName = hasAssigned ? assignedVal : hasPerformer ? performerVal : null;
                hideWorker = hasPerformer;
                liftCatalog = false;
            }
            javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
            fc.setTitle("Зберегти звіт PDF");
            String pdfPrefix = liftCatalog ? "Ліфти_" : "Звіт_";
            fc.setInitialFileName(pdfPrefix + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) + ".pdf");
            fc.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("PDF", "*.pdf"));
            java.io.File file = fc.showSaveDialog(stage.getOwner());
            if (file == null) return;
            try {
                createReportPdfDocument(file, rows, hideWorker, filterType, filterName, liftCatalog);
                showToast("Звіт збережено: " + file.getName());
                stage.close();
            } catch (Exception ex) {
                showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося створити PDF: " + ex.getMessage());
            }
        });

        Button closeBtn = new Button("Закрити");
        closeBtn.getStyleClass().add("btn-ghost");
        closeBtn.setOnAction(ev -> stage.close());

        HBox buttons = new HBox(10);
        buttons.getChildren().addAll(viewInProgramBtn, downloadPdfBtn, closeBtn);

        card.getChildren().addAll(title, savedSection, filtersPanel, hint, buttons);
        StackPane root = createScrollableDialogRoot(card);
        setDialogScene(stage, root);
        stage.show();
    }

    /** PDF звіт: таблиця з переносом тексту (нічого не обрізається). filterType: REPORT_FILTER_ASSIGNED / REPORT_FILTER_PERFORMER / REPORT_FILTER_NONE, filterName — ім'я для підпису. */
    private void createReportPdfDocument(java.io.File file, List<String[]> rows, boolean hideWorkerColumn, int filterType, String filterName,
            boolean liftCatalog) throws Exception {
        if (liftCatalog) {
            createReportLiftPdfDocument(file, rows, filterName);
            return;
        }
        PDDocument document = new PDDocument();
        PDFont fontBold10 = loadCyrillicFont(document, true);
        PDFont fontRegular8 = loadCyrillicFont(document, false);
        float margin = 50;
        float pageHeight = PDRectangle.A4.getHeight();
        float lineHeight = 14;
        float tableMargin = 8;
        float cellLeft = 5;
        float cellRight = 15;
        int colCount = hideWorkerColumn ? 5 : 6;
        float[] w = { 72, 52, 42, 140, 200, 100 };
        if (hideWorkerColumn) w = new float[]{ 72, 52, 42, 160, 240 };
        float pageWidth = PDRectangle.A4.getWidth();
        float rightMargin = 55;
        float maxTableWidth = pageWidth - margin - rightMargin;
        float totalColWidth = 0;
        for (int i = 0; i < colCount; i++) totalColWidth += w[i];
        float totalTableWidth = totalColWidth + tableMargin * (colCount - 1);
        if (totalTableWidth > maxTableWidth) {
            float scale = (maxTableWidth - tableMargin * (colCount - 1)) / totalColWidth;
            for (int i = 0; i < colCount; i++) w[i] *= scale;
        }
        String[] headers = hideWorkerColumn ? new String[]{"Дата", "Час", "Ліфт №", "Адреса", "Робота"} : new String[]{"Дата", "Час", "Ліфт №", "Адреса", "Робота", "Виконавець"};

        PDPage page = new PDPage(PDRectangle.A4);
        document.addPage(page);
        PDPageContentStream cs = new PDPageContentStream(document, page);
        float y = pageHeight - margin;
        cs.beginText();
        cs.setFont(fontBold10, 16);
        cs.newLineAtOffset(margin, y);
        cs.showText("Звіт за роботами");
        cs.endText();
        y -= lineHeight * 1.5f;
        if (filterType == REPORT_FILTER_ASSIGNED && filterName != null && !filterName.isEmpty()) {
            cs.beginText();
            cs.setFont(fontBold10, 11);
            cs.newLineAtOffset(margin, y);
            cs.showText("Закріплений за: " + filterName);
            cs.endText();
            y -= lineHeight;
        } else if (filterType == REPORT_FILTER_PERFORMER && filterName != null && !filterName.isEmpty()) {
            cs.beginText();
            cs.setFont(fontBold10, 11);
            cs.newLineAtOffset(margin, y);
            cs.showText("Виконавець: " + filterName);
            cs.endText();
            y -= lineHeight;
        }
        cs.beginText();
        cs.setFont(fontRegular8, 9);
        cs.newLineAtOffset(margin, y);
        cs.showText("Усього робіт: " + rows.size());
        cs.endText();
        y -= lineHeight * 1.5f;

        float tableStartX = margin;
        float headerY = y;
        cs.setNonStrokingColor(0.85f, 0.85f, 0.85f);
        float tableWidth = 0;
        for (int i = 0; i < colCount; i++) tableWidth += w[i];
        tableWidth += tableMargin * (colCount - 1);
        cs.addRect(tableStartX, headerY - 14, tableWidth, 18);
        cs.fill();
        float cx = tableStartX;
        for (int i = 0; i < colCount; i++) {
            cs.beginText();
            cs.setFont(fontBold10, 9);
            cs.setNonStrokingColor(java.awt.Color.BLACK);
            cs.newLineAtOffset(cx + cellLeft, headerY - 5);
            cs.showText(headers[i]);
            cs.endText();
            cx += w[i] + tableMargin;
        }
        y = headerY - 22;

        float rowGap = 6f;
        java.util.Map<String, List<String[]>> byYear = rows.stream()
            .collect(Collectors.groupingBy(r -> extractYear(r[0]), java.util.TreeMap::new, Collectors.toList()));
        java.util.List<String> yearOrder = new ArrayList<>(byYear.keySet());
        Collections.reverse(yearOrder);

        for (String year : yearOrder) {
            List<String[]> yearRows = byYear.get(year);
            if (yearRows == null || yearRows.isEmpty()) continue;
            String yearLabel = year.isEmpty() ? "Без року" : year;

            if (y < margin + 60) {
                cs.close();
                page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                cs = new PDPageContentStream(document, page);
                y = pageHeight - margin - 20;
            }
            cs.setNonStrokingColor(0.92f, 0.92f, 0.95f);
            cs.addRect(tableStartX, y - 18, tableWidth, 22);
            cs.fill();
            cs.beginText();
            cs.setFont(fontBold10, 13);
            cs.setNonStrokingColor(java.awt.Color.BLACK);
            cs.newLineAtOffset(tableStartX + cellLeft, y - 8);
            cs.showText(yearLabel);
            cs.endText();
            y -= 28;

            for (String[] row : yearRows) {
                if (y < margin + 40) {
                    cs.close();
                    page = new PDPage(PDRectangle.A4);
                    document.addPage(page);
                    cs = new PDPageContentStream(document, page);
                    y = pageHeight - margin - 20;
                    cs.setNonStrokingColor(0.85f, 0.85f, 0.85f);
                    cs.addRect(tableStartX, y - 14, tableWidth, 18);
                    cs.fill();
                    cx = tableStartX;
                    for (int h = 0; h < colCount; h++) {
                        cs.beginText();
                        cs.setFont(fontBold10, 9);
                        cs.setNonStrokingColor(java.awt.Color.BLACK);
                        cs.newLineAtOffset(cx + cellLeft, y - 5);
                        cs.showText(headers[h]);
                        cs.endText();
                        cx += w[h] + tableMargin;
                    }
                    y -= 22;
                }
                float jobW = w[4] - cellLeft - cellRight;
                java.util.List<String> jobLines = wrapTextForPdf(fontRegular8, 8, row.length > 4 ? row[4] : "", jobW);
                float addrW = w[3] - cellLeft - cellRight;
                java.util.List<String> addrLines = wrapTextForPdf(fontRegular8, 8, row.length > 3 ? row[3] : "", addrW);
                int workerLines = 1;
                if (!hideWorkerColumn && row.length > 5) {
                    float workerW = w[5] - cellLeft - cellRight;
                    workerLines = wrapTextForPdf(fontRegular8, 8, row[5], workerW).size();
                }
                float rowH = Math.max(16, Math.max(jobLines.size() * 11, Math.max(addrLines.size() * 11, workerLines * 11)));

                cx = tableStartX;
                for (int col = 0; col < colCount; col++) {
                    String cell = col < row.length ? (row[col] != null ? row[col] : "") : "";
                    if (col == 3) {
                        float cy = y - 4;
                        for (String line : addrLines) {
                            cs.beginText();
                            cs.setFont(fontRegular8, 8);
                            cs.setNonStrokingColor(java.awt.Color.BLACK);
                            cs.newLineAtOffset(cx + cellLeft, cy);
                            cs.showText(line != null && !line.isEmpty() ? line : "—");
                            cs.endText();
                            cy -= 11;
                        }
                    } else if (col == 4) {
                        float cy = y - 4;
                        for (String line : jobLines) {
                            cs.beginText();
                            cs.setFont(fontRegular8, 8);
                            cs.setNonStrokingColor(java.awt.Color.BLACK);
                            cs.newLineAtOffset(cx + cellLeft, cy);
                            cs.showText(line != null && !line.isEmpty() ? line : "—");
                            cs.endText();
                            cy -= 11;
                        }
                    } else if (col == 5 && !hideWorkerColumn) {
                        float workerW = w[5] - cellLeft - cellRight;
                        java.util.List<String> wLines = wrapTextForPdf(fontRegular8, 8, cell, workerW);
                        float cy = y - 4;
                        for (String line : wLines) {
                            cs.beginText();
                            cs.setFont(fontRegular8, 8);
                            cs.setNonStrokingColor(java.awt.Color.BLACK);
                            cs.newLineAtOffset(cx + cellLeft, cy);
                            cs.showText(line != null && !line.isEmpty() ? line : "—");
                            cs.endText();
                            cy -= 11;
                        }
                    } else {
                        String show = cell.isEmpty() ? "—" : cell;
                        cs.beginText();
                        cs.setFont(fontRegular8, 8);
                        cs.setNonStrokingColor(java.awt.Color.BLACK);
                        cs.newLineAtOffset(cx + cellLeft, y - 4);
                        cs.showText(show);
                        cs.endText();
                    }
                    cx += w[col] + tableMargin;
                }
                y -= rowH + rowGap;
            }
            y -= 8;
        }
        cs.close();
        document.save(file);
        document.close();
    }

    private void createReportLiftPdfDocument(java.io.File file, List<String[]> rows, String filterName) throws Exception {
        PDDocument document = new PDDocument();
        PDFont fontBold10 = loadCyrillicFont(document, true);
        PDFont fontRegular8 = loadCyrillicFont(document, false);
        PDRectangle pageSize = new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth());
        float margin = 40;
        float pageHeight = pageSize.getHeight();
        float lineHeight = 14;
        float tableMargin = 6;
        float cellLeft = 4;
        float cellRight = 8;
        String[] headers = {
            "Ліфт №", "Адреса", "Статус", "Закріплений за", "Модель", "Виробник",
            "Замовник", "Організація", "Заводський номер", "Ціна"
        };
        float[] w = { 34, 112, 42, 68, 54, 50, 62, 78, 58, 40 };
        int colCount = headers.length;
        float tableStartX = margin;
        float pageWidth = pageSize.getWidth();
        float rightMargin = 40;
        float maxTableWidth = pageWidth - margin - rightMargin;
        float totalColWidth = 0;
        for (float v : w) totalColWidth += v;
        float totalTableWidth = totalColWidth + tableMargin * (colCount - 1);
        if (totalTableWidth > maxTableWidth) {
            float scale = (maxTableWidth - tableMargin * (colCount - 1)) / totalColWidth;
            for (int i = 0; i < colCount; i++) w[i] *= scale;
        }

        PDPage page = new PDPage(pageSize);
        document.addPage(page);
        PDPageContentStream cs = new PDPageContentStream(document, page);
        float y = pageHeight - margin;
        cs.beginText();
        cs.setFont(fontBold10, 16);
        cs.newLineAtOffset(margin, y);
        cs.showText("Звіт по ліфтах");
        cs.endText();
        y -= lineHeight * 1.5f;
        if (filterName != null && !filterName.isEmpty()) {
            cs.beginText();
            cs.setFont(fontBold10, 11);
            cs.newLineAtOffset(margin, y);
            cs.showText(filterName);
            cs.endText();
            y -= lineHeight;
        }
        cs.beginText();
        cs.setFont(fontRegular8, 9);
        cs.newLineAtOffset(margin, y);
        cs.showText("Усього ліфтів: " + rows.size());
        cs.endText();
        y -= lineHeight * 1.5f;

        float headerY = y;
        cs.setNonStrokingColor(0.85f, 0.85f, 0.85f);
        float tableWidth = 0;
        for (int i = 0; i < colCount; i++) tableWidth += w[i];
        tableWidth += tableMargin * (colCount - 1);
        cs.addRect(tableStartX, headerY - 14, tableWidth, 18);
        cs.fill();
        float cx = tableStartX;
        for (int i = 0; i < colCount; i++) {
            cs.beginText();
            cs.setFont(fontBold10, 8);
            cs.setNonStrokingColor(java.awt.Color.BLACK);
            cs.newLineAtOffset(cx + cellLeft, headerY - 5);
            cs.showText(headers[i]);
            cs.endText();
            cx += w[i] + tableMargin;
        }
        y = headerY - 22;
        float rowGap = 4f;

        for (String[] row : rows) {
            if (y < margin + 36) {
                cs.close();
                page = new PDPage(pageSize);
                document.addPage(page);
                cs = new PDPageContentStream(document, page);
                y = pageHeight - margin - 20;
            }
            float addrW = w[1] - cellLeft - cellRight;
            java.util.List<String> addrLines = wrapTextForPdf(fontRegular8, 7, row.length > 1 && row[1] != null ? row[1] : "", addrW);
            float assignedW = w[3] - cellLeft - cellRight;
            java.util.List<String> assignedLines = wrapTextForPdf(fontRegular8, 7, row.length > 3 && row[3] != null ? row[3] : "", assignedW);
            float rowH = Math.max(14, Math.max(addrLines.size() * 10, assignedLines.size() * 10));

            cx = tableStartX;
            for (int col = 0; col < colCount; col++) {
                String cell = col < row.length && row[col] != null ? row[col] : "";
                if (col == 1) {
                    float cy = y - 3;
                    for (String line : addrLines) {
                        cs.beginText();
                        cs.setFont(fontRegular8, 7);
                        cs.setNonStrokingColor(java.awt.Color.BLACK);
                        cs.newLineAtOffset(cx + cellLeft, cy);
                        cs.showText(line != null && !line.isEmpty() ? line : "—");
                        cs.endText();
                        cy -= 10;
                    }
                } else if (col == 3) {
                    float cy = y - 3;
                    for (String line : assignedLines) {
                        cs.beginText();
                        cs.setFont(fontRegular8, 7);
                        cs.setNonStrokingColor(java.awt.Color.BLACK);
                        cs.newLineAtOffset(cx + cellLeft, cy);
                        cs.showText(line != null && !line.isEmpty() ? line : "—");
                        cs.endText();
                        cy -= 10;
                    }
                } else {
                    String show = cell.isEmpty() ? "—" : cell;
                    cs.beginText();
                    cs.setFont(fontRegular8, 7);
                    cs.setNonStrokingColor(java.awt.Color.BLACK);
                    cs.newLineAtOffset(cx + cellLeft, y - 3);
                    cs.showText(show);
                    cs.endText();
                }
                cx += w[col] + tableMargin;
            }
            y -= rowH + rowGap;
        }
        cs.close();
        document.save(file);
        document.close();
    }

    private void exportToPdf() {
        String currentLift = lblLiftNum.getText();
        if (currentLift == null || currentLift.isEmpty() || currentLift.equals("—")) {
            showAlert(Alert.AlertType.WARNING, "Попередження", "Спочатку виберіть ліфт для експорту!");
            return;
        }
        
        String[] liftData = liftInfo.get(currentLift);
        if (liftData == null) {
            showAlert(Alert.AlertType.ERROR, "Помилка", "Не вдалося знайти дані про ліфт!");
            return;
        }
        
        javafx.stage.FileChooser fileChooser = new javafx.stage.FileChooser();
        fileChooser.setTitle("Зберегти PDF");
        fileChooser.setInitialFileName("Ліфт_" + currentLift + "_" + 
            java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")) + ".pdf");
        fileChooser.getExtensionFilters().add(
            new javafx.stage.FileChooser.ExtensionFilter("PDF файли", "*.pdf")
        );
        
        java.io.File file = fileChooser.showSaveDialog(lblLiftNum.getScene().getWindow());
        if (file == null) {
            return; // Користувач скасував
        }
        
        try {
            String yearValue = cbYear.getValue();
            java.time.LocalDate dateValue = dpDateFilter.getValue();
            String performerValue = cbPerformer.getValue();
            
            final String selectedYear = ("Усі".equals(yearValue)) ? null : yearValue;
            final java.time.LocalDate selectedDate = dateValue;
            final String selectedPerformer = ("Усі".equals(performerValue)) ? null : performerValue;
            
            List<String[]> filteredActions = currentActions.stream()
                .filter(action -> {
                    if (selectedYear != null && !selectedYear.isEmpty()) {
                        String actionYear = extractYear(action[1]);
                        if (!selectedYear.equals(actionYear)) return false;
                    }
                    
                    if (selectedDate != null) {
                        try {
                            java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy");
                            java.time.LocalDate actionDate = java.time.LocalDate.parse(action[1], formatter);
                            if (!selectedDate.equals(actionDate)) return false;
                        } catch (Exception e) {
                            return false; // Якщо дата не в правильному форматі, виключаємо
                        }
                    }
                    
                    if (selectedPerformer != null && !selectedPerformer.isEmpty()) {
                        if (!selectedPerformer.equals(action[5])) return false;
                    }
                    
                    return true;
                })
                .collect(Collectors.toList());
            
            createPdfDocument(file, liftData, filteredActions, selectedYear, selectedDate, selectedPerformer);
            
            String filterInfo = "";
            if (selectedYear != null || selectedDate != null || selectedPerformer != null) {
                filterInfo = "\n(Експортовано з урахуванням активних фільтрів)";
            }
            
            showAlert(Alert.AlertType.INFORMATION, "Успіх", 
                "PDF файл успішно створено!\n" + file.getAbsolutePath() + filterInfo);
        } catch (Exception e) {
            showAlert(Alert.AlertType.ERROR, "Помилка", 
                "Не вдалося створити PDF файл:\n" + e.getMessage());
            e.printStackTrace();
        }
    }
    
    private PDFont loadCyrillicFont(PDDocument document, boolean bold) throws Exception {
        String[] fontPaths = bold ? new String[]{
            "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
            "/Library/Fonts/Arial Bold.ttf",
            "/System/Library/Fonts/HelveticaNeue.ttc",
            "/System/Library/Fonts/Supplemental/HelveticaNeue-Bold.ttf",
            "C:/Windows/Fonts/arialbd.ttf",
            "C:/Windows/Fonts/ARIALBD.TTF",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
        } : new String[]{
            "/System/Library/Fonts/Supplemental/Arial.ttf",
            "/Library/Fonts/Arial.ttf",
            "/System/Library/Fonts/HelveticaNeue.ttc",
            "/System/Library/Fonts/Supplemental/HelveticaNeue-Regular.ttf",
            "C:/Windows/Fonts/arial.ttf",
            "C:/Windows/Fonts/ARIAL.TTF",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
        };
        
        try {
            java.awt.GraphicsEnvironment ge = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment();
            String[] availableFonts = ge.getAvailableFontFamilyNames();
            
            for (String fontName : availableFonts) {
                if (fontName.equalsIgnoreCase("Arial")) {
                    try {
                        String osName = System.getProperty("os.name").toLowerCase();
                        String ttfPath = null;
                        
                        if (osName.contains("mac")) {
                            ttfPath = bold ? 
                                "/System/Library/Fonts/Supplemental/Arial Bold.ttf" :
                                "/System/Library/Fonts/Supplemental/Arial.ttf";
                        } else if (osName.contains("win")) {
                            ttfPath = bold ?
                                "C:/Windows/Fonts/arialbd.ttf" :
                                "C:/Windows/Fonts/arial.ttf";
                        }
                        
                        if (ttfPath != null) {
                            java.io.File ttfFile = new java.io.File(ttfPath);
                            if (ttfFile.exists()) {
                                PDFont font = PDType0Font.load(document, ttfFile);
                                return font;
                            }
                        }
                    } catch (Exception e) {
                    }
                }
            }
        } catch (Exception e) {
        }
        
        for (String fontPath : fontPaths) {
            java.io.File fontFile = new java.io.File(fontPath);
            if (fontFile.exists()) {
                try {
                    PDFont font = PDType0Font.load(document, fontFile);
                    return font;
                } catch (Exception e) {
                }
            }
        }
        
        throw new Exception("Не вдалося знайти шрифт з підтримкою кирилиці. " +
            "Переконайтеся, що на системі встановлено Arial або Helvetica Neue.");
    }

    private static final int PDF_JOB_MAX_CHARS_PER_LINE = 38;

    /** Перенос тексту для колонки PDF по ширині (без обрізання). Якщо метрики шрифту не дають переносу — по кількості символів. */
    private java.util.List<String> wrapTextForPdf(PDFont font, float fontSize, String text, float maxWidthPoints) throws Exception {
        java.util.List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("—");
            return lines;
        }
        text = text.trim();
        float scale = fontSize / 1000f;
        String[] words = text.split("\\s+");
        StringBuilder line = new StringBuilder();
        for (String word : words) {
            String toTry = line.length() == 0 ? word : line + " " + word;
            float w;
            try {
                w = font.getStringWidth(toTry) * scale;
            } catch (Exception e) {
                w = maxWidthPoints + 1;
            }
            if (w <= maxWidthPoints && w > 0) {
                line.setLength(0);
                line.append(toTry);
            } else {
                if (line.length() > 0) {
                    lines.add(line.toString());
                    line.setLength(0);
                }
                int fit = 0;
                try {
                    for (int i = 1; i <= word.length(); i++) {
                        if (font.getStringWidth(word.substring(0, i)) * scale <= maxWidthPoints) fit = i;
                        else break;
                    }
                } catch (Exception e) {
                    fit = 0;
                }
                if (fit == 0) fit = 1;
                if (fit < word.length()) {
                    lines.add(word.substring(0, fit));
                    word = word.substring(fit);
                    while (word.length() > 0) {
                        int n = Math.min(PDF_JOB_MAX_CHARS_PER_LINE, word.length());
                        int lastSpace = word.lastIndexOf(' ', n);
                        if (lastSpace > 0) n = lastSpace;
                        lines.add(word.substring(0, n).trim());
                        word = word.substring(n).trim();
                    }
                } else {
                    line.append(word);
                }
            }
        }
        if (line.length() > 0) lines.add(line.toString());
        if (lines.isEmpty()) lines.add("—");
        if (lines.size() == 1 && lines.get(0).length() > PDF_JOB_MAX_CHARS_PER_LINE) {
            String longLine = lines.get(0);
            lines.clear();
            int pos = 0;
            while (pos < longLine.length()) {
                int end = Math.min(pos + PDF_JOB_MAX_CHARS_PER_LINE, longLine.length());
                if (end < longLine.length()) {
                    int lastSpace = longLine.lastIndexOf(' ', end);
                    if (lastSpace > pos) end = lastSpace;
                }
                lines.add(longLine.substring(pos, end).trim());
                pos = end;
                while (pos < longLine.length() && longLine.charAt(pos) == ' ') pos++;
            }
        }
        return lines;
    }

    private void createPdfDocument(java.io.File file, String[] liftData, List<String[]> actions, 
                                    String yearFilter, java.time.LocalDate dateFilter, String performerFilter) throws Exception {
        PDDocument document = new PDDocument();
        
        try {
            // Завантажуємо шрифти з підтримкою кирилиці
            PDFont fontBold18 = loadCyrillicFont(document, true);
            PDFont fontBold12 = loadCyrillicFont(document, true);
            PDFont fontBold10 = loadCyrillicFont(document, true);
            PDFont fontBold9 = loadCyrillicFont(document, true);
            PDFont fontRegular10 = loadCyrillicFont(document, false);
            PDFont fontRegular8 = loadCyrillicFont(document, false);
            PDFont fontOblique8 = loadCyrillicFont(document, false);
            
            org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage(PDRectangle.A4);
            document.addPage(page);
            
            PDPageContentStream contentStream = 
                new PDPageContentStream(document, page);
            
            float pageHeight = page.getMediaBox().getHeight();
            float margin = 50;
            float yPosition = pageHeight - margin;
            float lineHeight = 20;
            float tableMargin = 10;
            
            contentStream.beginText();
            contentStream.setFont(fontBold18, 18);
            contentStream.newLineAtOffset(margin, yPosition);
            contentStream.showText("Інформація про ліфт №" + liftData[0]);
            contentStream.endText();
            yPosition -= lineHeight * 2;
            
            contentStream.beginText();
            contentStream.setFont(fontBold12, 12);
            contentStream.newLineAtOffset(margin, yPosition);
            contentStream.showText("Деталі ліфта:");
            contentStream.endText();
            yPosition -= lineHeight * 1.5f;
            
            String[] infoLabels = {"Номер ліфта:", "Адреса:", "Статус:", "Закріплений за:", "Модель:", "Виробник:", "Замовник:", "Організація:", "Заводський номер:", "Ціна:"};
            int infoCount = Math.min(infoLabels.length, Math.max(liftData.length, LIFT_FIELDS));
            for (int i = 0; i < infoCount; i++) {
                contentStream.beginText();
                contentStream.setFont(fontBold10, 10);
                contentStream.newLineAtOffset(margin, yPosition);
                contentStream.showText(infoLabels[i]);
                contentStream.endText();
                
                contentStream.beginText();
                contentStream.setFont(fontRegular10, 10);
                contentStream.newLineAtOffset(margin + 120, yPosition);
                String raw = (i < liftData.length && liftData[i] != null) ? liftData[i] : "";
                String value;
                if (raw != null && !raw.trim().isEmpty()) value = raw.trim();
                else if (i == 2) value = "Активний"; // Статус: пусто → Активний
                else value = "—";
                contentStream.showText(value);
                contentStream.endText();
                
                yPosition -= lineHeight;
            }
            
            yPosition -= lineHeight;
            
            boolean hasFilters = (yearFilter != null && !yearFilter.isEmpty()) || 
                                 dateFilter != null || 
                                 (performerFilter != null && !performerFilter.isEmpty());
            
            if (hasFilters) {
                contentStream.beginText();
                contentStream.setFont(fontRegular10, 10);
                contentStream.setNonStrokingColor(0.4f, 0.4f, 0.4f);
                contentStream.newLineAtOffset(margin, yPosition);
                
                StringBuilder filterText = new StringBuilder("Застосовані фільтри: ");
                List<String> filterParts = new ArrayList<>();
                if (yearFilter != null && !yearFilter.isEmpty()) {
                    filterParts.add("Рік: " + yearFilter);
                }
                if (dateFilter != null) {
                    filterParts.add("Дата: " + dateFilter.format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy")));
                }
                if (performerFilter != null && !performerFilter.isEmpty()) {
                    filterParts.add("Виконавець: " + performerFilter);
                }
                filterText.append(String.join(", ", filterParts));
                
                contentStream.showText(filterText.toString());
                contentStream.endText();
                yPosition -= lineHeight * 1.5f;
            }
            
            contentStream.beginText();
            contentStream.setFont(fontBold12, 12);
            contentStream.setNonStrokingColor(java.awt.Color.BLACK);
            contentStream.newLineAtOffset(margin, yPosition);
            String workTitle = hasFilters ? "Відфільтровані роботи" : "Всі роботи";
            contentStream.showText(workTitle + " (" + actions.size() + "):");
            contentStream.endText();
            yPosition -= lineHeight * 1.5f;
            
            if (!actions.isEmpty()) {
                Map<String, List<String[]>> grouped = actions.stream()
                    .collect(Collectors.groupingBy(r -> extractYear(r[1]), TreeMap::new, Collectors.toList()));
                List<String> years = new ArrayList<>(grouped.keySet());
                Collections.reverse(years); // Найновіші роки зверху
                
                for (String year : years) {
                    List<String[]> yearActions = grouped.get(year);
                    yearActions.sort((a1, a2) -> {
                        try {
                            java.time.LocalDate date1 = parseDate(a1[1]);
                            java.time.LocalDate date2 = parseDate(a2[1]);
                            if (date1 == null && date2 == null) return 0;
                            if (date1 == null) return 1; // Без дати в кінець
                            if (date2 == null) return -1;
                            int dateCompare = date2.compareTo(date1);
                            if (dateCompare != 0) return dateCompare;
                            if (a1.length > 3 && a2.length > 3 && !a1[3].isEmpty() && !a2[3].isEmpty()) {
                                return a2[3].compareTo(a1[3]); // Найновіший час першим
                            }
                            return 0;
                        } catch (Exception e) {
                            return 0;
                        }
                    });
                }
                
                float pageWidth = page.getMediaBox().getWidth();
                float rightTableMargin = 55;
                float maxTableWidth = pageWidth - margin - rightTableMargin;
                float[] columnWidths = {80, 60, 60, 200, 120}; // Дата, День, Час, Робота, Виконавець
                float currentTableWidth = columnWidths[0] + columnWidths[1] + columnWidths[2] + columnWidths[3] + columnWidths[4] + tableMargin * 4;
                if (currentTableWidth > maxTableWidth) {
                    float scale = (maxTableWidth - tableMargin * 4) / (columnWidths[0] + columnWidths[1] + columnWidths[2] + columnWidths[3] + columnWidths[4]);
                    for (int c = 0; c < columnWidths.length; c++) columnWidths[c] *= scale;
                }
                float tableStartX = margin;
                String[] headers = {"Дата", "День", "Час", "Робота", "Виконавець"};
                
                for (String year : years) {
                    List<String[]> yearActions = grouped.get(year);
                    
                    if (yPosition < margin + 80) {
                        contentStream.close();
                        page = new PDPage(PDRectangle.A4);
                        document.addPage(page);
                        contentStream = new PDPageContentStream(document, page);
                        yPosition = pageHeight - margin - 30;
                    }
                    
                    contentStream.beginText();
                    contentStream.setFont(fontBold12, 14);
                    contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                    contentStream.newLineAtOffset(margin, yPosition);
                    String yearText = year.isEmpty() ? "Без року" : year;
                    contentStream.showText(yearText);
                    contentStream.endText();
                    yPosition -= lineHeight * 1.2f;
                    
                    // Заголовки таблиці для цього року
                    float headerY = yPosition;
                    float currentX = tableStartX;
                    
                    contentStream.setNonStrokingColor(0.8f, 0.8f, 0.8f);
                    contentStream.addRect(tableStartX, headerY - 15, 
                        columnWidths[0] + columnWidths[1] + columnWidths[2] + columnWidths[3] + columnWidths[4] + tableMargin * 4, 20);
                    contentStream.fill();
                    
                    for (int i = 0; i < headers.length; i++) {
                        contentStream.beginText();
                        contentStream.setFont(fontBold9, 9);
                        contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                        contentStream.newLineAtOffset(currentX + 5, headerY - 5);
                        contentStream.showText(headers[i]);
                        contentStream.endText();
                        currentX += columnWidths[i] + tableMargin;
                    }
                    
                    yPosition = headerY - 25;
                    
                    for (String[] action : yearActions) {
                        if (yPosition < margin + 50) {
                            contentStream.close();
                            page = new PDPage(PDRectangle.A4);
                            document.addPage(page);
                            contentStream = new PDPageContentStream(document, page);
                            yPosition = pageHeight - margin - 30;
                            
                            // Повторюємо заголовок року та заголовки таблиці
                            contentStream.beginText();
                            contentStream.setFont(fontBold12, 14);
                            contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                            contentStream.newLineAtOffset(margin, yPosition);
                            contentStream.showText(yearText);
                            contentStream.endText();
                            yPosition -= lineHeight * 1.2f;
                            
                            // Повторюємо заголовки таблиці
                            float newHeaderY = yPosition;
                            currentX = tableStartX;
                            contentStream.setNonStrokingColor(java.awt.Color.LIGHT_GRAY);
                            contentStream.addRect(tableStartX, newHeaderY - 15, 
                                columnWidths[0] + columnWidths[1] + columnWidths[2] + columnWidths[3] + columnWidths[4] + tableMargin * 4, 20);
                            contentStream.fill();
                            
                            for (int i = 0; i < headers.length; i++) {
                                contentStream.beginText();
                                contentStream.setFont(fontBold9, 9);
                                contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                                contentStream.newLineAtOffset(currentX + 5, newHeaderY - 5);
                                contentStream.showText(headers[i]);
                                contentStream.endText();
                                currentX += columnWidths[i] + tableMargin;
                            }
                            yPosition = newHeaderY - 25;
                        }
                        
                        currentX = tableStartX;
                        String[] rowData = {
                            action.length > 1 ? action[1] : "",
                            action.length > 2 ? action[2] : "",
                            action.length > 3 ? action[3] : "",
                            action.length > 4 ? action[4] : "",
                            action.length > 5 ? action[5] : ""
                        };
                        
                        float cellLeftPad = 5;
                        float cellRightPad = 15;
                        float jobColumnWidth = columnWidths[3] - cellLeftPad - cellRightPad;
                        java.util.List<String> jobLines = (rowData[3] != null && !rowData[3].isEmpty())
                            ? wrapTextForPdf(fontRegular8, 8, rowData[3], jobColumnWidth)
                            : java.util.Collections.singletonList("—");
                        float performerColumnWidth = columnWidths[4] - cellLeftPad - cellRightPad;
                        java.util.List<String> performerLines = (rowData[4] != null && !rowData[4].isEmpty())
                            ? wrapTextForPdf(fontRegular8, 8, rowData[4], performerColumnWidth)
                            : java.util.Collections.singletonList("—");
                        float rowHeight = Math.max(18, Math.max(jobLines.size() * 12, performerLines.size() * 12));
                        
                        if (yPosition - rowHeight < margin + 20) {
                            contentStream.close();
                            page = new PDPage(PDRectangle.A4);
                            document.addPage(page);
                            contentStream = new PDPageContentStream(document, page);
                            yPosition = pageHeight - margin - 30;
                            contentStream.beginText();
                            contentStream.setFont(fontBold12, 14);
                            contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                            contentStream.newLineAtOffset(margin, yPosition);
                            contentStream.showText(yearText);
                            contentStream.endText();
                            yPosition -= lineHeight * 1.2f;
                            float newHeaderY = yPosition;
                            currentX = tableStartX;
                            contentStream.setNonStrokingColor(0.8f, 0.8f, 0.8f);
                            contentStream.addRect(tableStartX, newHeaderY - 15,
                                columnWidths[0] + columnWidths[1] + columnWidths[2] + columnWidths[3] + columnWidths[4] + tableMargin * 4, 20);
                            contentStream.fill();
                            for (int h = 0; h < headers.length; h++) {
                                contentStream.beginText();
                                contentStream.setFont(fontBold9, 9);
                                contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                                contentStream.newLineAtOffset(currentX + 5, newHeaderY - 5);
                                contentStream.showText(headers[h]);
                                contentStream.endText();
                                currentX += columnWidths[h] + tableMargin;
                            }
                            yPosition = newHeaderY - 25;
                        }
                        
                        currentX = tableStartX;
                        for (int i = 0; i < rowData.length; i++) {
                            if (i == 3) {
                                float cellY = yPosition - 5;
                                for (String line : jobLines) {
                                    String text = line != null && !line.isEmpty() ? line : "—";
                                    contentStream.beginText();
                                    contentStream.setFont(fontRegular8, 8);
                                    contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                                    contentStream.newLineAtOffset(currentX + 5, cellY);
                                    contentStream.showText(text);
                                    contentStream.endText();
                                    cellY -= 12;
                                }
                            } else if (i == 4) {
                                float cellY = yPosition - 5;
                                for (String line : performerLines) {
                                    String text = line != null && !line.isEmpty() ? line : "—";
                                    contentStream.beginText();
                                    contentStream.setFont(fontRegular8, 8);
                                    contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                                    contentStream.newLineAtOffset(currentX + 5, cellY);
                                    contentStream.showText(text);
                                    contentStream.endText();
                                    cellY -= 12;
                                }
                            } else {
                                String text = rowData[i] != null && !rowData[i].isEmpty() ? rowData[i] : "—";
                                contentStream.beginText();
                                contentStream.setFont(fontRegular8, 8);
                                contentStream.setNonStrokingColor(java.awt.Color.BLACK);
                                contentStream.newLineAtOffset(currentX + 5, yPosition - 5);
                                contentStream.showText(text);
                                contentStream.endText();
                            }
                            currentX += columnWidths[i] + tableMargin;
                        }
                        
                        yPosition -= rowHeight;
                    }
                    
                    yPosition -= lineHeight * 0.5f;
                }
            } else {
                contentStream.beginText();
                contentStream.setFont(fontRegular10, 10);
                contentStream.newLineAtOffset(margin, yPosition);
                contentStream.showText("Немає записів про роботи");
                contentStream.endText();
            }
            
            contentStream.beginText();
            contentStream.setFont(fontOblique8, 8);
            contentStream.setNonStrokingColor(0.5f, 0.5f, 0.5f);
            contentStream.newLineAtOffset(margin, margin);
            contentStream.showText("Створено: " + java.time.LocalDateTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm")));
            contentStream.endText();
            
            contentStream.close();
            document.save(file);
            
        } finally {
            document.close();
        }
    }

    private Button createButton(String t) { Button b = new Button(t); b.getStyleClass().add("btn-default"); return b; }
    private Button createAccentButton(String t) { Button b = new Button(t); b.getStyleClass().add("btn-accent"); return b; }

    public static void main(String[] args) { launch(args); }
}
