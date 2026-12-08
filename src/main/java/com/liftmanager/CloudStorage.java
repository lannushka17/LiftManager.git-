package com.liftmanager;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.util.*;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Хмарне сховище даних: Firebase Firestore через REST API (без gRPC).
 * Ліфти — колекція "lifts" (doc id = номер ліфта), роботи — колекція "actions".
 * Для ініціалізації потрібен JSON ключ сервісного акаунта.
 * Шлях: змінна FIREBASE_SERVICE_ACCOUNT або файл у ~/.liftmanager/firebase-service-account.json або LiftManagerData/serviceAccountKey.json.
 */
public class CloudStorage {

    private static final String LIFT_COLLECTION = "lifts";
    private static final String ACTIONS_COLLECTION = "actions";

    private static final String[] LIFT_HEADERS = {"Номер ліфта", "Адреса", "Статус", "Закріплений за", "Модель", "Виробник", "Замовник", "Організація", "Заводський номер", "Ціна"};
    private static final String[] ACTION_HEADERS = {"lift_number", "date", "day", "time", "job", "worker"};
    private static final String[] ACTION_CACHE_HEADERS = {"lift_number", "date", "day", "time", "job", "worker", "doc_id"};
    public static final int ACTION_DOC_ID_INDEX = 6;

    private static final int LIFT_FIELDS = 10;
    private static final int BATCH_SIZE = 200;
    private static final int DELAY_BETWEEN_BATCHES_MS = 500;

    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String FIRESTORE_SCOPE = "https://www.googleapis.com/auth/datastore";

    private static volatile String projectId;
    private static volatile String clientEmail;
    private static volatile PrivateKey rsaKey;
    private static volatile String accessToken;
    private static volatile long tokenExpiresAt;
    private static volatile boolean initFailed;
    private static volatile String lastSaveError;

    public static String getLastSaveError() {
        return lastSaveError != null ? lastSaveError : "";
    }


    private static Path getServiceAccountPath() {
        String env = System.getenv("FIREBASE_SERVICE_ACCOUNT");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) return p;
        }
        Path inJava = Path.of("java", "serviceAccountKey.json");
        if (Files.isRegularFile(inJava)) return inJava;
        Path inSrcMainJava = Path.of("src", "main", "java", "serviceAccountKey.json");
        if (Files.isRegularFile(inSrcMainJava)) return inSrcMainJava;
        Path inSrcMainJavaPkg = Path.of("src", "main", "java", "com", "liftmanager", "serviceAccountKey.json");
        if (Files.isRegularFile(inSrcMainJavaPkg)) return inSrcMainJavaPkg;
        Path inHome = Path.of(System.getProperty("user.home"), ".liftmanager", "firebase-service-account.json");
        if (Files.isRegularFile(inHome)) return inHome;
        Path inData = Path.of(System.getProperty("user.home"), "LiftManagerData", "serviceAccountKey.json");
        if (Files.isRegularFile(inData)) return inData;
        Path cwd = Path.of("serviceAccountKey.json");
        if (Files.isRegularFile(cwd)) return cwd;
        Path nextToExe = Path.of(System.getProperty("user.dir"), "serviceAccountKey.json");
        if (Files.isRegularFile(nextToExe)) return nextToExe;
        Path inApp = Path.of(System.getProperty("user.dir"), "app", "serviceAccountKey.json");
        if (Files.isRegularFile(inApp)) return inApp;
        return null;
    }

    private static synchronized boolean ensureInit() {
        if (projectId != null && rsaKey != null) return true;
        if (initFailed) return false;
        Path keyPath = getServiceAccountPath();
        if (keyPath == null) {
            System.err.println("⚠️ Firebase: не знайдено ключ сервісного акаунта. " +
                "Покладіть serviceAccountKey.json поруч з exe, у папку app/, у LiftManagerData у домашній папці або вкажіть FIREBASE_SERVICE_ACCOUNT.");
            initFailed = true;
            return false;
        }
        try {
            String json = Files.readString(keyPath, StandardCharsets.UTF_8);
            JSONObject sa = new JSONObject(json);
            projectId = sa.getString("project_id");
            clientEmail = sa.getString("client_email");
            String pkPem = sa.getString("private_key");
            String pkBase64 = pkPem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
            byte[] pkBytes = Base64.getDecoder().decode(pkBase64);
            rsaKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkBytes));
            return true;
        } catch (Exception e) {
            System.err.println("❌ Помилка ініціалізації Firebase: " + e.getMessage());
            e.printStackTrace();
            initFailed = true;
            return false;
        }
    }


    private static synchronized String getToken() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        if (accessToken != null && now < tokenExpiresAt - 60) return accessToken;

        String header = b64url("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String claimsJson = "{\"iss\":\"" + clientEmail + "\",\"scope\":\"" + FIRESTORE_SCOPE +
            "\",\"aud\":\"" + TOKEN_URL + "\",\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}";
        String claimsB64 = b64url(claimsJson.getBytes(StandardCharsets.UTF_8));

        String sigInput = header + "." + claimsB64;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKey);
        sig.update(sigInput.getBytes(StandardCharsets.UTF_8));
        String jwt = sigInput + "." + b64url(sig.sign());

        String body = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)
            + "&assertion=" + URLEncoder.encode(jwt, StandardCharsets.UTF_8);

        HttpURLConnection conn = (HttpURLConnection) URI.create(TOKEN_URL).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) throw new IOException("Token exchange failed: HTTP " + code + " " + resp);

        JSONObject tokenJson = new JSONObject(resp);
        accessToken = tokenJson.getString("access_token");
        tokenExpiresAt = now + tokenJson.getInt("expires_in");
        return accessToken;
    }

    private static String b64url(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }


    private static String readStream(InputStream is) throws IOException {
        if (is == null) return "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        }
    }

    private static final String FIRESTORE_DB = "lifts";

    private static String firestoreBase() {
        return "https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/" + FIRESTORE_DB + "/documents";
    }

    private static String docFullName(String collection, String docId) {
        return "projects/" + projectId + "/databases/" + FIRESTORE_DB + "/documents/" + collection + "/" + docId;
    }

    private static String docUrlPath(String collection, String docId) {
        String encodedId = URLEncoder.encode(docId, StandardCharsets.UTF_8).replace("+", "%20");
        return firestoreBase() + "/" + collection + "/" + encodedId;
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Authorization", "Bearer " + getToken());
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) throw new IOException("GET " + code + ": " + resp);
        return resp;
    }

    private static String httpPost(String url, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + getToken());
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(30000);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) throw new IOException("POST " + code + ": " + resp);
        return resp;
    }

    private static void httpDelete(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setRequestMethod("DELETE");
        conn.setRequestProperty("Authorization", "Bearer " + getToken());
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        int code = conn.getResponseCode();
        if (code >= 200 && code < 300) return;
        if (code == 404) return;
        String resp = readStream(conn.getErrorStream());
        throw new IOException("DELETE " + code + ": " + resp);
    }


    private static JSONObject toFirestoreFields(Map<String, String> fields) {
        JSONObject obj = new JSONObject();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            obj.put(e.getKey(), new JSONObject().put("stringValue", e.getValue() != null ? e.getValue() : ""));
        }
        return obj;
    }

    private static String fieldStringValue(JSONObject fieldsJson, String key) {
        if (!fieldsJson.has(key)) return "";
        JSONObject val = fieldsJson.optJSONObject(key);
        if (val == null) return "";
        if (val.has("stringValue")) return val.getString("stringValue");
        if (val.has("integerValue")) return String.valueOf(val.get("integerValue"));
        if (val.has("doubleValue")) return String.valueOf(val.get("doubleValue"));
        if (val.has("booleanValue")) return String.valueOf(val.get("booleanValue"));
        return "";
    }


    /**
     * Повертає список (docId, поля) для всіх документів у колекції.
     * Обробляє пагінацію (pageSize=300).
     */
    private static List<Map.Entry<String, Map<String, String>>> listAllDocuments(String collection) throws Exception {
        List<Map.Entry<String, Map<String, String>>> result = new ArrayList<>();
        String pageToken = null;
        while (true) {
            StringBuilder url = new StringBuilder(firestoreBase()).append('/').append(collection).append("?pageSize=1000");
            if (pageToken != null) url.append("&pageToken=").append(URLEncoder.encode(pageToken, StandardCharsets.UTF_8));
            String resp = httpGet(url.toString());
            JSONObject json = new JSONObject(resp);
            if (json.has("documents")) {
                JSONArray docs = json.getJSONArray("documents");
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject doc = docs.getJSONObject(i);
                    String name = doc.getString("name");
                    String docId = name.substring(name.lastIndexOf('/') + 1);
                    try {
                        docId = URLDecoder.decode(docId, StandardCharsets.UTF_8);
                    } catch (Exception ignored) { }
                    JSONObject fields = doc.optJSONObject("fields");
                    Map<String, String> fieldMap = new LinkedHashMap<>();
                    if (fields != null) {
                        for (String key : fields.keySet()) {
                            fieldMap.put(key, fieldStringValue(fields, key));
                        }
                    }
                    result.add(new AbstractMap.SimpleEntry<>(docId, fieldMap));
                }
            }
            pageToken = json.optString("nextPageToken", null);
            if (pageToken == null || pageToken.isEmpty()) break;
        }
        return result;
    }

    private static final String META_COLLECTION = "_meta";
    private static final String CHANGE_STAMP_DOC = "changeStamp";
    private static final int MAX_STORED_CHANGES = 10;
    private static volatile String lastWrittenStamp = "";
    private static Map<String, String> stampCache = new LinkedHashMap<>();
    private static final Object stampCacheLock = new Object();

    public static String getLastWrittenStamp() { return lastWrittenStamp; }

    public static Map<String, String> getChangeInfo() {
        Map<String, String> result = new LinkedHashMap<>();
        if (!ensureInit()) return result;
        try {
            String url = firestoreBase() + "/" + META_COLLECTION + "/" + CHANGE_STAMP_DOC;
            String resp = httpGet(url);
            JSONObject doc = new JSONObject(resp);
            JSONObject fields = doc.optJSONObject("fields");
            if (fields != null) {
                for (String key : fields.keySet()) result.put(key, fieldStringValue(fields, key));
            }
            synchronized (stampCacheLock) { stampCache = new LinkedHashMap<>(result); }
        } catch (Exception ignored) { }
        return result;
    }

    private static void commitWrites(JSONArray writes, String op, String col, String docId, String[] rowData) throws Exception {
        if (writes.isEmpty()) return;

        Map<String, String> existing;
        synchronized (stampCacheLock) { existing = new LinkedHashMap<>(stampCache); }

        if (existing.isEmpty()) {
            try {
                String url = firestoreBase() + "/" + META_COLLECTION + "/" + CHANGE_STAMP_DOC;
                String resp = httpGet(url);
                JSONObject doc = new JSONObject(resp);
                JSONObject fields = doc.optJSONObject("fields");
                if (fields != null) {
                    for (String key : fields.keySet()) existing.put(key, fieldStringValue(fields, key));
                }
            } catch (Exception ignored) { }
        }

        int oldCnt = 0;
        try { oldCnt = Integer.parseInt(existing.getOrDefault("cnt", "0")); } catch (Exception ignored) { }
        int newCnt = Math.min(oldCnt + 1, MAX_STORED_CHANGES);

        String stamp = String.valueOf(System.currentTimeMillis());
        Map<String, String> stampFields = new LinkedHashMap<>();
        stampFields.put("cnt", String.valueOf(newCnt));

        stampFields.put("c0_ts", stamp);
        stampFields.put("c0_op", op);
        stampFields.put("c0_col", col);
        stampFields.put("c0_did", docId != null ? docId : "");
        if (rowData != null) {
            for (int i = 0; i < rowData.length; i++) {
                stampFields.put("c0_d" + i, rowData[i] != null ? rowData[i] : "");
            }
        }

        for (int slot = 0; slot < newCnt - 1; slot++) {
            String src = "c" + slot + "_";
            String dst = "c" + (slot + 1) + "_";
            for (Map.Entry<String, String> e : existing.entrySet()) {
                if (e.getKey().startsWith(src)) {
                    stampFields.put(dst + e.getKey().substring(src.length()), e.getValue());
                }
            }
        }

        writes.put(makeUpdateWrite(META_COLLECTION, CHANGE_STAMP_DOC, stampFields));
        JSONObject body = new JSONObject().put("writes", writes);
        httpPost(firestoreBase() + ":commit", body.toString());
        lastWrittenStamp = stamp;
        synchronized (stampCacheLock) { stampCache = new LinkedHashMap<>(stampFields); }
    }

    private static void commitWrites(JSONArray writes) throws Exception {
        commitWrites(writes, "bulk", "", "", null);
    }

    private static void deleteDocumentDirect(String collection, String docId) throws Exception {
        httpDelete(docUrlPath(collection, docId));
    }

    private static void commitStampOnly(String op, String col, String docId, String[] rowData) throws Exception {
        commitWrites(new JSONArray(), op, col, docId, rowData);
    }

    private static JSONObject makeUpdateWrite(String collection, String docId, Map<String, String> fields) {
        JSONObject doc = new JSONObject();
        doc.put("name", docFullName(collection, docId));
        doc.put("fields", toFirestoreFields(fields));
        return new JSONObject().put("update", doc);
    }

    private static JSONObject makeDeleteWrite(String collection, String docId) {
        return new JSONObject().put("delete", docFullName(collection, docId));
    }

    private static List<String> runQuery(String collection, Map<String, String> equalityFilters, int limit) throws Exception {
        return runQueryDocuments(collection, equalityFilters, limit).stream()
                .map(e -> "projects/" + projectId + "/databases/" + FIRESTORE_DB + "/documents/" + collection + "/" + e.getKey())
                .toList();
    }

    /** runQuery з полями документів — для пошуку робіт за lift_number без повного скану колекції. */
    private static List<Map.Entry<String, Map<String, String>>> runQueryDocuments(
            String collection, Map<String, String> equalityFilters, int limit) throws Exception {
        JSONArray filters = new JSONArray();
        for (Map.Entry<String, String> e : equalityFilters.entrySet()) {
            filters.put(new JSONObject()
                .put("fieldFilter", new JSONObject()
                    .put("field", new JSONObject().put("fieldPath", e.getKey()))
                    .put("op", "EQUAL")
                    .put("value", new JSONObject().put("stringValue", e.getValue()))));
        }
        JSONObject where;
        if (filters.length() == 1) {
            where = filters.getJSONObject(0);
        } else {
            where = new JSONObject().put("compositeFilter",
                new JSONObject().put("op", "AND").put("filters", filters));
        }
        JSONObject query = new JSONObject()
            .put("structuredQuery", new JSONObject()
                .put("from", new JSONArray().put(new JSONObject().put("collectionId", collection)))
                .put("where", where)
                .put("limit", limit));

        String resp = httpPost(firestoreBase() + ":runQuery", query.toString());
        JSONArray arr = new JSONArray(resp);
        List<Map.Entry<String, Map<String, String>>> result = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.getJSONObject(i);
            if (!item.has("document")) continue;
            JSONObject doc = item.getJSONObject("document");
            String docId = docIdFromName(doc.getString("name"));
            JSONObject fields = doc.optJSONObject("fields");
            Map<String, String> fieldMap = new LinkedHashMap<>();
            if (fields != null) {
                for (String key : fields.keySet()) {
                    fieldMap.put(key, fieldStringValue(fields, key));
                }
            }
            result.add(new AbstractMap.SimpleEntry<>(docId, fieldMap));
        }
        return result;
    }


    private static String stringFrom(Object o) {
        return o != null ? o.toString() : "";
    }

    private static List<String> fetchLiftsFromFirestore() {
        if (!ensureInit()) return Collections.emptyList();
        try {
            List<Map.Entry<String, Map<String, String>>> docs = listAllDocuments(LIFT_COLLECTION);
            List<String[]> rows = new ArrayList<>();
            for (Map.Entry<String, Map<String, String>> entry : docs) {
                Map<String, String> data = entry.getValue();
                String[] row = new String[LIFT_FIELDS];
                for (int i = 0; i < LIFT_HEADERS.length; i++) {
                    row[i] = data.getOrDefault(LIFT_HEADERS[i], "");
                }
                if (row[0] == null || row[0].isEmpty()) row[0] = entry.getKey();
                rows.add(row);
            }
            String json = convertDataToJson(rows, LIFT_HEADERS);
            return Collections.singletonList(json);
        } catch (Exception e) {
            System.err.println("⚠️ Помилка читання ліфтів з Firestore: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    private static List<String> fetchActionsFromFirestore() {
        if (!ensureInit()) return Collections.emptyList();
        try {
            List<Map.Entry<String, Map<String, String>>> docs = listAllDocuments(ACTIONS_COLLECTION);
            rebuildActionDocIdIndex(docs);
            List<String[]> rows = new ArrayList<>();
            for (Map.Entry<String, Map<String, String>> entry : docs) {
                Map<String, String> data = entry.getValue();
                String[] row = new String[ACTION_DOC_ID_INDEX + 1];
                for (int i = 0; i < ACTION_HEADERS.length; i++) {
                    row[i] = data.getOrDefault(ACTION_HEADERS[i], "");
                }
                row[ACTION_DOC_ID_INDEX] = entry.getKey();
                rows.add(row);
            }
            String json = convertDataToJson(rows, ACTION_CACHE_HEADERS);
            return Collections.singletonList(json);
        } catch (Exception e) {
            System.err.println("⚠️ Помилка читання робіт з Firestore: " + e.getMessage());
            return Collections.emptyList();
        }
    }


    private static volatile long lastNetworkCheckTime;
    private static volatile boolean lastNetworkCheckResult;
    private static final long NETWORK_CACHE_MS = 5000;

    public static boolean isNetworkAvailable() {
        long now = System.currentTimeMillis();
        if ((now - lastNetworkCheckTime) < NETWORK_CACHE_MS) return lastNetworkCheckResult;
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("https://firestore.googleapis.com").toURL().openConnection();
            c.setRequestMethod("HEAD");
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.connect();
            c.disconnect();
            lastNetworkCheckResult = true;
        } catch (Exception e) {
            lastNetworkCheckResult = false;
        }
        lastNetworkCheckTime = now;
        return lastNetworkCheckResult;
    }

    public static List<String> loadLifts() {
        return fetchLiftsFromFirestore();
    }

    public static List<String> loadActions() {
        return fetchActionsFromFirestore();
    }

    public static List<String> loadLiftsFromCache() {
        return loadFromLocal("data_lift.json");
    }

    public static List<String> loadActionsFromCache() {
        return loadFromLocal("data_actions.json");
    }

    /** Завантажити ліфти з Firestore і оновити кеш; повертає список (порожній при помилці). */
    public static List<String> refreshLiftsFromFirestore() {
        if (!ensureInit()) return Collections.emptyList();
        try {
            List<String> list = fetchLiftsFromFirestore();
            if (!list.isEmpty()) {
                saveCacheQuietly("data_lift.json", String.join("\n", list));
            }
            return list;
        } catch (Exception e) {
            System.err.println("⚠️ Помилка оновлення кешу ліфтів: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    public static List<String> refreshActionsFromFirestore() {
        if (!ensureInit()) return Collections.emptyList();
        try {
            List<String> list = fetchActionsFromFirestore();
            if (!list.isEmpty()) {
                saveCacheQuietly("data_actions.json", String.join("\n", list));
            }
            return list;
        } catch (Exception e) {
            System.err.println("⚠️ Помилка оновлення кешу робіт: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    public static List<String> fetchLiftsFromGist() {
        return fetchLiftsFromFirestore();
    }

    public static List<String> fetchActionsFromGist() {
        return fetchActionsFromFirestore();
    }


    private static void saveCacheQuietly(String filename, String content) {
        File dataDir = new File(System.getProperty("user.home"), "LiftManagerData");
        if (!dataDir.exists()) dataDir.mkdirs();
        File file = new File(dataDir, filename);
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            pw.print(content);
        } catch (IOException e) {
            System.err.println("⚠️ Помилка оновлення кешу: " + e.getMessage());
        }
    }

    /** Оновлює локальний кеш робіт з поточного стану в пам'яті (після видалення/додавання). */
    private static final String TOMBSTONES_FILE = "deleted_tombstones.json";

    public static void persistActionsCache(Map<String, List<String[]>> allActions) {
        List<String[]> data = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        if (allActions != null) {
            for (List<String[]> actions : allActions.values()) {
                if (actions == null) continue;
                for (String[] row : actions) {
                    if (row == null || row.length < 5) continue;
                    String key = normalizedActionKey(row);
                    if (key.isEmpty() || !seenKeys.add(key)) continue;
                    String[] cacheRow = new String[ACTION_CACHE_HEADERS.length];
                    for (int i = 0; i < ACTION_HEADERS.length; i++) {
                        cacheRow[i] = row.length > i && row[i] != null ? row[i] : "";
                    }
                    cacheRow[ACTION_DOC_ID_INDEX] = row.length > ACTION_DOC_ID_INDEX
                            && row[ACTION_DOC_ID_INDEX] != null ? row[ACTION_DOC_ID_INDEX] : "";
                    data.add(cacheRow);
                }
            }
        }
        saveCacheQuietly("data_actions.json", convertDataToJson(data, ACTION_CACHE_HEADERS));
    }

    public static void persistLiftsCache(Map<String, String[]> liftInfo) {
        List<String[]> data = new ArrayList<>();
        if (liftInfo != null) {
            for (String[] row : liftInfo.values()) {
                if (row != null && row.length >= 1 && row[0] != null && !row[0].isBlank()) {
                    data.add(row);
                }
            }
        }
        data.sort(Comparator.comparing(r -> r[0] != null ? r[0] : ""));
        saveCacheQuietly("data_lift.json", convertDataToJson(data, LIFT_HEADERS));
    }

    /** Завантажує локальні «могилки» видалених записів (щоб після оновлення не повертались). */
    public static Map<String, Set<String>> loadTombstones() {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        result.put("lifts", new HashSet<>());
        result.put("actions", new HashSet<>());
        List<String> lines = loadFromLocal(TOMBSTONES_FILE);
        if (lines.isEmpty()) return result;
        try {
            JSONObject json = new JSONObject(String.join("\n", lines));
            if (json.has("lifts")) {
                JSONArray arr = json.getJSONArray("lifts");
                for (int i = 0; i < arr.length(); i++) {
                    String v = arr.optString(i, "").trim();
                    if (!v.isEmpty()) result.get("lifts").add(v);
                }
            }
            if (json.has("actions")) {
                JSONArray arr = json.getJSONArray("actions");
                for (int i = 0; i < arr.length(); i++) {
                    String v = arr.optString(i, "").trim();
                    if (!v.isEmpty()) result.get("actions").add(v);
                }
            }
        } catch (Exception e) {
            System.err.println("⚠️ Помилка читання tombstones: " + e.getMessage());
        }
        return result;
    }

    public static void saveTombstones(Set<String> deletedLifts, Set<String> deletedActions) {
        JSONObject json = new JSONObject();
        JSONArray lifts = new JSONArray();
        if (deletedLifts != null) {
            for (String s : deletedLifts.stream().sorted().toList()) lifts.put(s);
        }
        JSONArray actions = new JSONArray();
        if (deletedActions != null) {
            for (String s : deletedActions.stream().sorted().toList()) actions.put(s);
        }
        json.put("lifts", lifts);
        json.put("actions", actions);
        saveCacheQuietly(TOMBSTONES_FILE, json.toString(2));
    }

    public static void saveLocally(String filename, String content) {
        File dataDir = new File(System.getProperty("user.home"), "LiftManagerData");
        if (!dataDir.exists()) dataDir.mkdirs();
        File file = new File(dataDir, filename);
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            pw.print(content);
        } catch (IOException e) {
            System.err.println("⚠️ Помилка збереження локального файлу: " + e.getMessage());
        }
    }

    private static List<String> readLinesFromFile(File file) {
        List<String> lines = new ArrayList<>();
        if (file == null || !file.exists()) return lines;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        } catch (IOException e) {
            System.err.println("⚠️ Помилка читання " + file.getAbsolutePath() + ": " + e.getMessage());
        }
        return lines;
    }

    public static List<String> loadFromLocal(String filename) {
        List<File> candidates = new ArrayList<>();
        candidates.add(new File(System.getProperty("user.home"), "LiftManagerData" + File.separator + filename));
        candidates.add(new File(System.getProperty("user.dir"), filename));
        candidates.add(new File(System.getProperty("user.dir"), "app" + File.separator + filename));
        for (File file : candidates) {
            List<String> lines = readLinesFromFile(file);
            if (!lines.isEmpty()) {
                return lines;
            }
        }
        return Collections.emptyList();
    }


    public static List<String[]> parseJsonData(String jsonContent) {
        List<String[]> result = new ArrayList<>();
        try {
            int dataPos = jsonContent.indexOf("\"data\"");
            if (dataPos == -1) return result;
            int arrayStart = jsonContent.indexOf("[", dataPos);
            if (arrayStart == -1) return result;
            int pos = arrayStart + 1;
            while (pos < jsonContent.length()) {
                pos = skipWhitespaceAndCommas(jsonContent, pos);
                if (pos >= jsonContent.length()) break;
                if (jsonContent.charAt(pos) != '[') break;
                int rowStart = pos;
                int rowEnd = findMatchingBracket(jsonContent, rowStart);
                if (rowEnd == -1) break;
                String rowStr = jsonContent.substring(rowStart + 1, rowEnd).trim();
                if (!rowStr.isEmpty()) {
                    String[] values = parseRowValues(rowStr);
                    if (values.length > 0) result.add(values);
                }
                pos = rowEnd + 1;
            }
        } catch (Exception e) {
            System.err.println("❌ Помилка парсингу JSON: " + e.getMessage());
        }
        return result;
    }

    private static int skipWhitespaceAndCommas(CharSequence s, int pos) {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == ',') pos++;
            else return pos;
        }
        return pos;
    }

    private static int findMatchingBracket(String json, int open) {
        boolean inString = false, escape = false;
        int depth = 0;
        for (int i = open; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escape) { escape = false; continue; }
            if (c == '\\' && inString) { escape = true; continue; }
            if (c == '"') { inString = !inString; continue; }
            if (inString) continue;
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static String[] parseRowValues(String rowString) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false, escape = false;
        for (int i = 0; i < rowString.length(); i++) {
            char c = rowString.charAt(i);
            if (escape) {
                switch (c) {
                    case '"', '\\' -> current.append(c);
                    case 'n' -> current.append('\n');
                    case 'r' -> current.append('\r');
                    case 't' -> current.append('\t');
                    default -> current.append('\\').append(c);
                }
                escape = false;
            } else if (c == '\\') escape = true;
            else if (c == '"') inQuotes = !inQuotes;
            else if (c == ',' && !inQuotes) {
                values.add(current.toString().trim());
                current.setLength(0);
            } else if (c != '"' || inQuotes) current.append(c);
        }
        if (current.length() > 0) values.add(current.toString().trim());
        return values.toArray(new String[0]);
    }

    public static String convertJsonToCsv(String jsonContent) {
        StringBuilder csv = new StringBuilder();
        try {
            int headerStart = jsonContent.indexOf("\"header\":");
            int headerEnd = jsonContent.indexOf("]", headerStart);
            String headerPart = jsonContent.substring(headerStart + 9, headerEnd);
            List<String> headers = new ArrayList<>();
            for (String part : headerPart.replace("[", "").replace("]", "").split("\"")) {
                if (!part.trim().isEmpty() && !part.equals(",")) headers.add(part);
            }
            csv.append(String.join(",", headers)).append("\n");
            int dataStart = jsonContent.indexOf("\"data\":");
            String dataContent = jsonContent.substring(dataStart);
            int currentPos = 0;
            while (true) {
                int rowStart = dataContent.indexOf("[", currentPos);
                if (rowStart == -1) break;
                int rowEnd = dataContent.indexOf("]", rowStart);
                if (rowEnd == -1) break;
                String row = dataContent.substring(rowStart + 1, rowEnd);
                String[] values = row.split("\"");
                List<String> cleanValues = new ArrayList<>();
                for (String val : values) {
                    if (!val.trim().isEmpty() && !val.equals(",") && !val.equals(", ")) cleanValues.add(val);
                }
                csv.append(String.join(",", cleanValues)).append("\n");
                currentPos = rowEnd;
            }
        } catch (Exception e) {
            System.err.println("Помилка конвертації JSON: " + e.getMessage());
        }
        return csv.toString();
    }

    public static String convertDataToJson(List<String[]> data, String[] headers) {
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"header\": [");
        for (int i = 0; i < headers.length; i++) {
            json.append("\"").append(headers[i]).append("\"");
            if (i < headers.length - 1) json.append(", ");
        }
        json.append("],\n  \"data\": [\n");
        for (int i = 0; i < data.size(); i++) {
            String[] row = data.get(i);
            json.append("    [");
            for (int j = 0; j < row.length; j++) {
                json.append("\"").append(escapeJsonString(row[j] != null ? row[j] : "")).append("\"");
                if (j < row.length - 1) json.append(", ");
            }
            json.append("]");
            if (i < data.size() - 1) json.append(",\n");
            else json.append("\n");
        }
        json.append("  ]\n}");
        return json.toString();
    }

    private static String escapeJsonString(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }


    public static boolean saveLiftsToGist(List<String[]> data) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            System.err.println("⚠️ Немає інтернет-з'єднання. Запис пропущено.");
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте наявність ключа сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        try {
            for (int i = 0; i < data.size(); i += BATCH_SIZE) {
                JSONArray writes = new JSONArray();
                List<String[]> chunk = data.subList(i, Math.min(i + BATCH_SIZE, data.size()));
                for (String[] row : chunk) {
                    if (row == null || row.length < 1 || row[0] == null || row[0].isEmpty()) continue;
                    String id = String.valueOf(row[0]);
                    Map<String, String> map = new LinkedHashMap<>();
                    for (int j = 0; j < LIFT_HEADERS.length && j < row.length; j++) {
                        map.put(LIFT_HEADERS[j], row[j] != null ? row[j] : "");
                    }
                    writes.put(makeUpdateWrite(LIFT_COLLECTION, id, map));
                }
                commitWrites(writes);
                if (i + BATCH_SIZE < data.size()) Thread.sleep(DELAY_BETWEEN_BATCHES_MS);
            }
            String json = convertDataToJson(data, LIFT_HEADERS);
            saveCacheQuietly("data_lift.json", json);
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка збереження ліфтів у Firestore: " + e.getMessage());
            e.printStackTrace();
            return false;
        }
    }


    public static boolean upsertLiftToFirestore(String[] row) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте наявність ключа сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        if (row == null || row.length < 1 || row[0] == null || row[0].isBlank()) {
            lastSaveError = "Некоректний номер ліфта.";
            return false;
        }
        try {
            String id = String.valueOf(row[0]).trim();
            Map<String, String> map = new LinkedHashMap<>();
            for (int j = 0; j < LIFT_HEADERS.length; j++) {
                map.put(LIFT_HEADERS[j], (row.length > j && row[j] != null) ? row[j] : "");
            }
            JSONArray writes = new JSONArray();
            writes.put(makeUpdateWrite(LIFT_COLLECTION, id, map));
            commitWrites(writes, "upsert", LIFT_COLLECTION, id, row);
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка збереження ліфта у Firestore: " + e.getMessage());
            return false;
        }
    }

    public static boolean deleteLiftFromFirestore(String liftNumber) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте наявність ключа сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        if (liftNumber == null || liftNumber.isBlank()) {
            lastSaveError = "Некоректний номер ліфта.";
            return false;
        }
        try {
            JSONArray writes = new JSONArray();
            writes.put(makeDeleteWrite(LIFT_COLLECTION, liftNumber.trim()));
            commitWrites(writes, "delete", LIFT_COLLECTION, liftNumber.trim(), null);
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка видалення ліфта з Firestore: " + e.getMessage());
            return false;
        }
    }

    /** Швидке видалення ліфта разом з усіма його роботами (пакетно, без повного перезавантаження). */
    public static boolean deleteLiftWithActionsFromFirestore(String liftNumber, List<String[]> knownActions) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте наявність ключа сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        if (liftNumber == null || liftNumber.isBlank()) {
            lastSaveError = "Некоректний номер ліфта.";
            return false;
        }
        try {
            String trimmed = liftNumber.trim();
            Set<String> actionDocIds = new LinkedHashSet<>();
            if (knownActions != null) {
                for (String[] row : knownActions) {
                    if (row == null) continue;
                    actionDocIds.addAll(resolveActionDocIdsForDelete(row));
                }
            }
            for (String liftVariant : liftNumberVariants(trimmed)) {
                for (Map.Entry<String, Map<String, String>> entry
                        : runQueryDocuments(ACTIONS_COLLECTION, Map.of("lift_number", liftVariant), 10000)) {
                    actionDocIds.add(entry.getKey());
                }
            }

            List<String> ids = new ArrayList<>(actionDocIds);
            for (String id : ids) {
                deleteDocumentDirect(ACTIONS_COLLECTION, id);
            }

            deleteDocumentDirect(LIFT_COLLECTION, trimmed);

            if (knownActions != null) {
                for (String[] row : knownActions) {
                    if (row != null) forgetActionDocId(row);
                }
            }
            commitStampOnly("delete", LIFT_COLLECTION, trimmed, null);
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка видалення ліфта з Firestore: " + e.getMessage());
            return false;
        }
    }


    private static volatile Map<String, String> actionDocIdByNormalizedKey = Collections.emptyMap();

    private static String normalizeLiftNumber(String lift) {
        String s = stringFrom(lift).trim();
        if (s.matches("\\d+\\.00")) return s.replace(".00", "");
        return s;
    }

    private static boolean liftNumbersEqual(String a, String b) {
        return normalizeLiftNumber(a).equals(normalizeLiftNumber(b));
    }

    private static String normalizeTime(String time) {
        String t = stringFrom(time).trim();
        int dot = t.indexOf('.');
        if (dot < 0) return t;
        String hour = t.substring(0, dot).replaceFirst("^0+(?=\\d)", "");
        String minute = t.substring(dot + 1);
        if (minute.length() == 1) minute = minute + "0";
        return hour + "." + minute;
    }

    private static String normalizeJobText(String job) {
        if (job == null) return "";
        return job.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    /** Нормалізований ключ роботи для пошуку/злиття (ліфт, дата, час, робота, виконавець). */
    public static String normalizedActionKey(String[] row) {
        if (row == null || row.length < 5) return "";
        return normalizeLiftNumber(row[0]) + "|"
                + stringFrom(row[1]).trim() + "|"
                + normalizeTime(row[3]) + "|"
                + normalizeJobText(row[4]) + "|"
                + (row.length > 5 ? stringFrom(row[5]).trim() : "");
    }

    private static String actionRowKey(String[] row) {
        return normalizedActionKey(row);
    }

    private static void rebuildActionDocIdIndex(List<Map.Entry<String, Map<String, String>>> docs) {
        Map<String, String> index = new HashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : docs) {
            String key = normalizedActionKey(rowFromFirestoreMap(entry.getValue()));
            if (!key.isEmpty()) index.put(key, entry.getKey());
        }
        actionDocIdByNormalizedKey = index;
    }

    private static void forgetActionDocId(String[] row) {
        String key = normalizedActionKey(row);
        if (key.isEmpty() || actionDocIdByNormalizedKey.isEmpty()) return;
        Map<String, String> index = new HashMap<>(actionDocIdByNormalizedKey);
        index.remove(key);
        actionDocIdByNormalizedKey = index;
    }

    private static boolean documentExists(String collection, String docId) {
        if (docId == null || docId.isBlank()) return false;
        try {
            httpGet(docUrlPath(collection, docId));
            return true;
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : "";
            if (msg.contains("404") || msg.contains("NOT_FOUND")) return false;
            return false;
        }
    }

    private static String actionDocId(String[] row) {
        String key = actionRowKey(row);
        if (key.isEmpty()) return "";
        key = key.replace("/", "_");
        if (key.length() > 1500) key = key.substring(0, 1500);
        return key;
    }

    public static String actionDocumentId(String[] row) {
        return actionDocId(row);
    }

    private static String[] rowFromFirestoreFields(JSONObject fields) {
        String[] row = new String[6];
        for (int i = 0; i < ACTION_HEADERS.length; i++) {
            row[i] = fieldStringValue(fields, ACTION_HEADERS[i]);
        }
        return row;
    }

    private static String[] rowFromFirestoreMap(Map<String, String> data) {
        String[] row = new String[6];
        for (int i = 0; i < ACTION_HEADERS.length; i++) {
            row[i] = data.getOrDefault(ACTION_HEADERS[i], "");
        }
        return row;
    }

    /**
     * Усі doc id, що відповідають роботі.
     * @param allowFullScan false для додавання (лише індекс), true для видалення (повний пошук у Firestore)
     */
    private static List<String> findActionDocIdsForRow(String[] row, boolean allowFullScan) throws Exception {
        String targetKey = normalizedActionKey(row);
        if (targetKey.isEmpty()) return Collections.emptyList();

        Set<String> ids = new LinkedHashSet<>();

        if (row.length > ACTION_DOC_ID_INDEX && row[ACTION_DOC_ID_INDEX] != null && !row[ACTION_DOC_ID_INDEX].isBlank()) {
            ids.add(row[ACTION_DOC_ID_INDEX].trim());
        }

        String indexedId = actionDocIdByNormalizedKey.get(targetKey);
        if (indexedId != null && !indexedId.isBlank()) {
            ids.add(indexedId);
        }

        if (!allowFullScan) {
            return new ArrayList<>(ids);
        }

        String liftNum = stringFrom(row[0]);
        Set<String> queryMatchedIds = new LinkedHashSet<>();
        for (String liftVariant : liftNumberVariants(liftNum)) {
            List<Map.Entry<String, Map<String, String>>> docs =
                    runQueryDocuments(ACTIONS_COLLECTION, Map.of("lift_number", liftVariant), 10000);
            for (Map.Entry<String, Map<String, String>> entry : docs) {
                if (normalizedActionKey(rowFromFirestoreMap(entry.getValue())).equals(targetKey)) {
                    queryMatchedIds.add(entry.getKey());
                    rememberActionDocId(rowFromFirestoreMap(entry.getValue()), entry.getKey());
                }
            }
        }
        if (!queryMatchedIds.isEmpty()) {
            ids.clear();
            ids.addAll(queryMatchedIds);
        }

        return new ArrayList<>(ids);
    }

    private static boolean actionDocStillExistsInFirestore(String[] row) throws Exception {
        String targetKey = normalizedActionKey(row);
        if (targetKey.isEmpty()) return false;
        String liftNum = stringFrom(row[0]);
        for (String liftVariant : liftNumberVariants(liftNum)) {
            for (Map.Entry<String, Map<String, String>> entry
                    : runQueryDocuments(ACTIONS_COLLECTION, Map.of("lift_number", liftVariant), 10000)) {
                if (normalizedActionKey(rowFromFirestoreMap(entry.getValue())).equals(targetKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasStoredActionDocId(String[] row) {
        return row != null
                && row.length > ACTION_DOC_ID_INDEX
                && row[ACTION_DOC_ID_INDEX] != null
                && !row[ACTION_DOC_ID_INDEX].isBlank();
    }

    private static List<String> resolveActionDocIdsForDelete(String[] row) throws Exception {
        List<String> ids = findActionDocIdsForRow(row, true);
        if (ids.isEmpty()) {
            System.err.println("⚠️ Не знайдено doc id для видалення, ключ: " + normalizedActionKey(row));
        }
        return ids;
    }

    private static List<String> resolveActionDocIds(String[] row) {
        try {
            List<String> ids = new ArrayList<>(findActionDocIdsForRow(row, false));
            String computed = actionDocId(row);
            if (!computed.isEmpty() && !ids.contains(computed)) ids.add(computed);
            return ids;
        } catch (Exception e) {
            String computed = actionDocId(row);
            return computed.isEmpty() ? Collections.emptyList() : List.of(computed);
        }
    }

    private static String docIdFromName(String fullName) {
        String id = fullName.substring(fullName.lastIndexOf('/') + 1);
        try {
            return URLDecoder.decode(id, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return id;
        }
    }

    private static List<String> liftNumberVariants(String lift) {
        Set<String> variants = new LinkedHashSet<>();
        variants.add(lift);
        String norm = normalizeLiftNumber(lift);
        variants.add(norm);
        if (norm.matches("\\d+")) variants.add(norm + ".00");
        return new ArrayList<>(variants);
    }

    private static void rememberActionDocId(String[] row, String docId) {
        String key = normalizedActionKey(row);
        if (key.isEmpty() || docId == null || docId.isBlank()) return;
        Map<String, String> index = new HashMap<>(actionDocIdByNormalizedKey);
        index.put(key, docId);
        actionDocIdByNormalizedKey = index;
    }


    public static boolean addActionToFirestore(String[] row) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            return false;
        }
        if (row == null || row.length < 5) {
            lastSaveError = "Некоректні дані роботи.";
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте ключ сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        try {
            Map<String, String> map = new LinkedHashMap<>();
            for (int j = 0; j < ACTION_HEADERS.length && j < row.length; j++) {
                map.put(ACTION_HEADERS[j], row[j] != null ? row[j] : "");
            }
            String docId = actionDocId(row);
            if (docId.isEmpty()) {
                lastSaveError = "Не вдалося сформувати ідентифікатор роботи.";
                return false;
            }
            JSONArray writes = new JSONArray();
            String key = normalizedActionKey(row);
            String staleId = actionDocIdByNormalizedKey.get(key);
            if (staleId != null && !staleId.isBlank() && !staleId.equals(docId)) {
                writes.put(makeDeleteWrite(ACTIONS_COLLECTION, staleId));
            }
            writes.put(makeUpdateWrite(ACTIONS_COLLECTION, docId, map));
            commitWrites(writes, "upsert", ACTIONS_COLLECTION, docId, row);
            rememberActionDocId(row, docId);
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка додавання роботи в Firestore: " + e.getMessage());
            return false;
        }
    }

    public static boolean deleteActionFromFirestore(String[] row) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            return false;
        }
        if (row == null || row.length < 5) {
            lastSaveError = "Некоректні дані роботи.";
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте ключ сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        try {
            List<String> docIds = resolveActionDocIdsForDelete(row);
            if (docIds.isEmpty()) {
                lastSaveError = "Роботу не знайдено в базі.";
                return false;
            }
            JSONArray writes = new JSONArray();
            for (String id : docIds) {
                deleteDocumentDirect(ACTIONS_COLLECTION, id);
            }
            String primaryId = docIds.get(0);
            commitStampOnly("delete", ACTIONS_COLLECTION, primaryId, row);
            forgetActionDocId(row);
            if (actionDocStillExistsInFirestore(row)) {
                System.err.println("⚠️ Після commit робота все ще існує у Firestore, ключ: "
                        + normalizedActionKey(row));
                lastSaveError = "Роботу не вдалося видалити з Firestore (залишився дублікат або помилка doc id).";
                return false;
            }
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка видалення роботи з Firestore: " + e.getMessage());
            return false;
        }
    }


    public static boolean saveActionsToGist(Map<String, List<String[]>> allActions) {
        if (!isNetworkAvailable()) {
            lastSaveError = "Немає інтернет-з'єднання.";
            System.err.println("⚠️ Немає інтернет-з'єднання. Запис пропущено.");
            return false;
        }
        if (!ensureInit()) {
            lastSaveError = "Firebase не підключено. Перевірте ключ сервісного акаунта (serviceAccountKey.json).";
            return false;
        }
        List<String[]> data = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (List<String[]> actions : allActions.values()) {
            if (actions == null) continue;
            for (String[] row : actions) {
                String key = actionRowKey(row);
                if (!key.isEmpty() && seenKeys.add(key)) data.add(row);
            }
        }
        try {
            for (int i = 0; i < data.size(); i += BATCH_SIZE) {
                JSONArray writes = new JSONArray();
                List<String[]> chunk = data.subList(i, Math.min(i + BATCH_SIZE, data.size()));
                for (String[] row : chunk) {
                    if (row == null || row.length < 5) continue;
                    Map<String, String> map = new LinkedHashMap<>();
                    for (int j = 0; j < ACTION_HEADERS.length && j < row.length; j++) {
                        map.put(ACTION_HEADERS[j], row[j] != null ? row[j] : "");
                    }
                    String docId = actionDocId(row);
                    if (docId.isEmpty()) continue;
                    writes.put(makeUpdateWrite(ACTIONS_COLLECTION, docId, map));
                }
                commitWrites(writes);
                if (i + BATCH_SIZE < data.size()) Thread.sleep(DELAY_BETWEEN_BATCHES_MS);
            }
            saveCacheQuietly("data_actions.json", convertDataToJson(data, ACTION_HEADERS));
            lastSaveError = null;
            return true;
        } catch (Exception e) {
            lastSaveError = e.getMessage();
            System.err.println("❌ Помилка збереження робіт у Firestore: " + e.getMessage());
            e.printStackTrace();
            return false;
        }
    }
}
