package com.neocat.client

import spock.lang.Specification

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * 现场烟测：用真实 {@link HttpMessageSender} 上报，再从目录和报表读回。
 *
 * <p>默认 Surefire 只收 {@code *Spec}，{@code mvn test} 不会跑到这里，因此不破坏无网络单测。
 * 运行前后端须已启动。地址和凭据来自系统属性、环境变量或 {@code e2e/.env}，不写进源码。
 */
class NeoCatLiveReportIT extends Specification {

    private static final long REPORT_TIMEOUT_MILLIS = 20_000L

    private static final String TX_NAME = "GET /sdk-live"

    private static final String EVENT_NAME = "sdk.live"

    private static final String METRIC_NAME = "sdk.live.gauge"

    private static final String INSTANCE_ID = "sdk-live-1"

    private String baseUrl

    private String serviceName

    private HttpClient http

    private boolean started

    def setup() {
        Map<String, String> file = loadDotEnv()
        baseUrl = value(file, "NEOCAT_API_BASE_URL", "")
        if (baseUrl.isBlank()) {
            String port = value(file, "NEOCAT_API_PORT", "8080")
            baseUrl = "http://127.0.0.1:" + port
        }
        baseUrl = baseUrl.replaceAll(/\/$/, "")
        serviceName = "sdk-live-" + Long.toString(System.currentTimeMillis(), 36)
        CookieManager cookies = new CookieManager()
        cookies.setCookiePolicy(CookiePolicy.ACCEPT_ALL)
        http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(3))
                .build()
        Map<String, Object> initStatus = (Map<String, Object>) getJson("/api/platform/init-status")
        if (!Boolean.TRUE.equals(initStatus.get("initialized"))) {
            throw new IllegalStateException("平台尚未初始化，先完成超管初始化再跑 SDK 现场烟测")
        }
    }

    def cleanup() {
        if (started) {
            NeoCat.shutdown(3_000L)
        }
    }

    def "真实 SDK 上报被接受，目录和报表能看到 Transaction、Event、Problem、Metric、Host"() {
        given:
        Map<String, String> file = loadDotEnv()
        Map<String, String> labels = new LinkedHashMap<>()
        labels.put("probe", serviceName)
        ClientConfig config = ClientConfig.builder()
                .queueCapacity(100)
                .batchSize(1)
                .flushIntervalMillis(200L)
                .sendTimeoutMillis(5_000L)
                .endpoint(baseUrl + "/api/v1/ingest")
                .serviceName(serviceName)
                .instanceId(INSTANCE_ID)
                .token(value(file, "NEOCAT_INGEST_TOKEN", ""))
                .build()
        NeoCat.init(config)
        started = true
        long from = System.currentTimeMillis() - 3_600_000L
        long to = System.currentTimeMillis() + 60_000L

        when:
        try (Transaction ignored = NeoCat.newTransaction("URL", TX_NAME)) {
            // 完成即投递一棵 URL 事务树。
        }
        NeoCat.logEvent("business", EVENT_NAME, "0")
        NeoCat.logError("Exception", EVENT_NAME, new IllegalStateException("sdk-live-smoke"))
        NeoCat.logMetric(METRIC_NAME, 1d, labels)
        NeoCat.logJvmHeartbeat()
        boolean flushed = NeoCat.awaitFlush(8_000L)
        NeoCatStats stats = NeoCat.stats()

        then:
        flushed
        stats.getSendFailures() == 0L
        stats.getRejectedBatches() == 0L
        stats.getServerDroppedTrees() == 0L
        stats.getOfferedTrees() >= 5L
        stats.getSentTrees() >= 5L

        when:
        login(value(file, "NEOCAT_SUPER_USER", ""), value(file, "NEOCAT_SUPER_PASS", ""))
        String serviceQuery = "service=" + encode(serviceName) + "&range=RECENT_1H"
        String window = "kind=TRANSACTION&from=" + from + "&to=" + to
        List<Map<String, Object>> services = pollList("/api/services?" + window) { List rows ->
            rows.any { Objects.equals(it.get("name"), serviceName) }
        }
        List<Map<String, Object>> transactions = pollList(
                "/api/reports/transaction/names?" + serviceQuery + "&type=URL") { List rows ->
            rows.any { Objects.equals(it.get("name"), TX_NAME) && totalAtLeastOne(it) }
        }
        List<Map<String, Object>> events = pollList(
                "/api/reports/event/names?" + serviceQuery + "&type=business") { List rows ->
            rows.any { Objects.equals(it.get("name"), EVENT_NAME) && totalAtLeastOne(it) }
        }
        List<Map<String, Object>> problems = pollList(
                "/api/reports/problem/names?" + serviceQuery + "&category=EXCEPTION") { List rows ->
            rows.any { String.valueOf(it.get("name")).contains("IllegalStateException") && totalAtLeastOne(it) }
        }
        List<Map<String, Object>> metrics = pollList("/api/reports/metric/metrics?" + serviceQuery) { List rows ->
            rows.any { Objects.equals(it.get("name"), METRIC_NAME) }
        }
        List<Map<String, Object>> hosts = pollList(
                "/api/reports/heartbeat/instances?" + serviceQuery + "&metric=heap-used") { List rows ->
            rows.any { Objects.equals(it.get("instance"), INSTANCE_ID) && Objects.nonNull(it.get("value")) }
        }

        then:
        services.any { Objects.equals(it.get("name"), serviceName) && instancesOf(it).contains(INSTANCE_ID) }
        transactions.any { Objects.equals(it.get("name"), TX_NAME) }
        events.any { Objects.equals(it.get("name"), EVENT_NAME) }
        problems.any { String.valueOf(it.get("name")).contains("IllegalStateException") }
        metrics.any { Objects.equals(it.get("name"), METRIC_NAME) }
        hosts.any { Objects.equals(it.get("instance"), INSTANCE_ID) }
    }

    private void login(String user, String password) {
        if (user.isBlank() || password.isBlank()) {
            throw new IllegalStateException("缺少超管账号或口令，无法核对报表。请在 e2e/.env 配置 NEOCAT_SUPER_USER / NEOCAT_SUPER_PASS")
        }
        String body = "{\"userAccount\":" + jsonString(user) + ",\"password\":" + jsonString(password) + "}"
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build())
        if (response.statusCode() != 200) {
            throw new IllegalStateException("登录失败，HTTP " + response.statusCode())
        }
    }

    private List<Map<String, Object>> pollList(String path, Closure<Boolean> ready) {
        long deadline = System.currentTimeMillis() + REPORT_TIMEOUT_MILLIS
        Object last = null
        while (System.currentTimeMillis() < deadline) {
            last = getJson(path)
            if (last instanceof List && ready.call((List) last)) {
                return (List<Map<String, Object>>) last
            }
            sleep(300L)
        }
        throw new AssertionError("报表超时未出现 " + path + " 。最后响应：" + preview(last))
    }

    private Object getJson(String path) {
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "application/json")
                .GET()
                .build())
        if (response.statusCode() != 200) {
            throw new IllegalStateException("GET " + path + " -> HTTP " + response.statusCode())
        }
        return parseJson(response.body())
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (IOException e) {
            throw new IllegalStateException("无法连接 " + baseUrl + " ，请确认后端已启动", e)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException("请求被中断", e)
        }
    }

    private static boolean totalAtLeastOne(Map<String, Object> row) {
        Object total = row.get("total")
        return total instanceof Number && ((Number) total).longValue() >= 1L
    }

    private static List<String> instancesOf(Map<String, Object> service) {
        Object instances = service.get("instances")
        List<String> names = new ArrayList<>()
        if (instances instanceof List) {
            for (Object instance : (List) instances) {
                names.add(String.valueOf(instance))
            }
        }
        return names
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
    }

    private static String preview(Object value) {
        String text = Objects.isNull(value) ? "" : String.valueOf(value)
        return text.length() > 500 ? text.substring(0, 500) : text
    }

    private static String jsonString(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2)
        out.append('"')
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i)
            if (current == '"' || current == '\\') {
                out.append('\\')
            }
            out.append(current)
        }
        out.append('"')
        return out.toString()
    }

    private static String value(Map<String, String> file, String key, String fallback) {
        String property = System.getProperty(key)
        if (Objects.nonNull(property) && !property.isBlank()) {
            return property.trim()
        }
        String env = System.getenv(key)
        if (Objects.nonNull(env) && !env.isBlank()) {
            return env.trim()
        }
        String fromFile = file.get(key)
        if (Objects.nonNull(fromFile) && !fromFile.isBlank()) {
            return fromFile.trim()
        }
        return fallback
    }

    private static Map<String, String> loadDotEnv() {
        Path env = findEnvFile()
        Map<String, String> values = new LinkedHashMap<>()
        if (Objects.isNull(env)) {
            return values
        }
        for (String line : Files.readAllLines(env, StandardCharsets.UTF_8)) {
            String trimmed = line.trim()
            if (trimmed.isBlank() || trimmed.startsWith("#")) {
                continue
            }
            int split = trimmed.indexOf('=')
            if (split <= 0) {
                continue
            }
            String key = trimmed.substring(0, split).trim()
            String raw = trimmed.substring(split + 1).trim()
            if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw = raw.substring(1, raw.length() - 1)
            }
            values.put(key, raw)
        }
        return values
    }

    private static Path findEnvFile() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        for (int i = 0; i < 6 && Objects.nonNull(dir); i++) {
            Path candidate = dir.resolve("e2e").resolve(".env")
            if (Files.isRegularFile(candidate)) {
                return candidate
            }
            dir = dir.getParent()
        }
        return null
    }

    private static Object parseJson(String text) {
        return new JsonCursor(text).parseValue()
    }

    /**
     * 只解析现场烟测会读到的 JSON：对象、数组、字符串、数字、布尔和 null。
     */
    private static final class JsonCursor {

        private final String text

        private int index

        private JsonCursor(String text) {
            this.text = Objects.requireNonNullElse(text, "").trim()
        }

        private Object parseValue() {
            skip()
            if (index >= text.length()) {
                throw new IllegalStateException("响应体为空")
            }
            char current = text.charAt(index)
            if (current == '{') {
                return parseObject()
            }
            if (current == '[') {
                return parseArray()
            }
            if (current == '"') {
                return parseString()
            }
            if (current == 't' || current == 'f') {
                return parseBoolean()
            }
            if (current == 'n') {
                expect("null")
                return null
            }
            return parseNumber()
        }

        private Map<String, Object> parseObject() {
            expect("{")
            Map<String, Object> values = new LinkedHashMap<>()
            skip()
            if (peek('}')) {
                index++
                return values
            }
            while (index < text.length()) {
                skip()
                String key = parseString()
                skip()
                expect(":")
                values.put(key, parseValue())
                skip()
                if (peek('}')) {
                    index++
                    return values
                }
                expect(",")
            }
            throw new IllegalStateException("JSON 对象没有结束")
        }

        private List<Object> parseArray() {
            expect("[")
            List<Object> values = new ArrayList<>()
            skip()
            if (peek(']')) {
                index++
                return values
            }
            while (index < text.length()) {
                values.add(parseValue())
                skip()
                if (peek(']')) {
                    index++
                    return values
                }
                expect(",")
            }
            throw new IllegalStateException("JSON 数组没有结束")
        }

        private String parseString() {
            expect("\"")
            StringBuilder out = new StringBuilder()
            while (index < text.length()) {
                char current = text.charAt(index++)
                if (current == '"') {
                    return out.toString()
                }
                if (current == '\\' && index < text.length()) {
                    char escaped = text.charAt(index++)
                    out.append(escaped == 'n' ? '\n' : escaped == 'r' ? '\r' : escaped == 't' ? '\t' : escaped)
                    continue
                }
                out.append(current)
            }
            throw new IllegalStateException("JSON 字符串没有结束")
        }

        private Boolean parseBoolean() {
            if (text.startsWith("true", index)) {
                index += 4
                return Boolean.TRUE
            }
            if (text.startsWith("false", index)) {
                index += 5
                return Boolean.FALSE
            }
            throw new IllegalStateException("无法解析布尔值")
        }

        private Number parseNumber() {
            int start = index
            while (index < text.length()) {
                char current = text.charAt(index)
                if ((current >= '0' && current <= '9') || current == '-' || current == '+'
                        || current == '.' || current == 'e' || current == 'E') {
                    index++
                    continue
                }
                break
            }
            String raw = text.substring(start, index)
            return raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0
                    ? Double.valueOf(raw) : Long.valueOf(raw)
        }

        private void skip() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++
            }
        }

        private boolean peek(char expected) {
            return index < text.length() && text.charAt(index) == expected
        }

        private void expect(String token) {
            skip()
            if (!text.startsWith(token, index)) {
                throw new IllegalStateException("JSON 缺少 " + token)
            }
            index += token.length()
        }
    }
}
