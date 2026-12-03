package app.magpie.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

final class ModelClient {
    static final class HttpError extends IOException {
        public final int status;

        HttpError(int status, String message) {
            super("HTTP " + status + (message.isEmpty() ? "" : " · " + message));
            this.status = status;
        }
    }

    private final String key;
    private final AtomicReference<HttpURLConnection> active = new AtomicReference<>();

    ModelClient(String key) {
        this.key = key == null || key.trim().isEmpty() ? "magpie" : key.trim();
    }

    LinkedHashMap<String, List<String>> models() throws IOException, JSONException {
        JSONArray data = request("/models", null).getJSONArray("data");
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject row = data.getJSONObject(i);
            String id = row.getString("id");
            if (!id.isEmpty()) groups.computeIfAbsent(providerId(row, id), key -> new ArrayList<>()).add(id);
        }
        return groups;
    }

    private static String providerId(JSONObject row, String id) {
        if (id.startsWith("group/") || "group".equals(row.opt("source"))
                || "group".equals(row.opt("owned_by")) || "group".equals(row.opt("provider"))) return "group";
        for (String field : new String[]{"provider", "owned_by"}) {
            Object value = row.opt(field);
            if (!(value instanceof String)) continue;
            String provider = ((String) value).trim();
            if (!provider.isEmpty() && !"magpie".equalsIgnoreCase(provider)) return provider;
        }
        int separator = id.indexOf('/');
        return separator > 0 ? id.substring(0, separator) : "Magpie";
    }

    String complete(String model, String prompt) throws IOException, JSONException {
        JSONObject user = new JSONObject().put("role", "user").put("content", prompt);
        JSONObject body = new JSONObject().put("model", model)
                .put("messages", new JSONArray().put(user)).put("stream", false);
        JSONArray choices = request("/chat/completions", body).optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IOException("网关未返回任何候选答复。");
        JSONObject choice = choices.getJSONObject(0);
        JSONObject message = choice.optJSONObject("message");
        Object content = message == null ? null : message.opt("content");
        StringBuilder text = new StringBuilder();
        if (content instanceof String) {
            text.append(content);
        } else if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null && "text".equals(part.optString("type"))) text.append(part.optString("text"));
            }
        }
        if (!text.toString().trim().isEmpty()) return text.toString();
        if (message != null && !message.isNull("refusal")) {
            String refusal = message.optString("refusal");
            if (!refusal.isEmpty()) return refusal;
        }
        String reason = choice.isNull("finish_reason") ? "" : choice.optString("finish_reason");
        throw new IOException(reason.isEmpty() ? "模型未返回文本答复。" : "模型未返回文本答复（" + reason + "）。");
    }

    void cancel() {
        HttpURLConnection connection = active.getAndSet(null);
        if (connection != null) connection.disconnect();
    }

    private JSONObject request(String path, JSONObject body) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(GatewayService.API_URL + path)
                .openConnection(Proxy.NO_PROXY);
        if (!active.compareAndSet(null, connection)) throw new IOException("已有请求正在进行。");
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(180000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            boolean ok = status >= 200 && status < 300;
            String raw;
            try (InputStream input = ok ? connection.getInputStream() : connection.getErrorStream()) {
                raw = readText(input);
            }
            if (!ok) {
                String description = raw;
                try {
                    description = errorMessage(new JSONObject(raw), raw);
                } catch (JSONException ignored) { }
                if (description.isEmpty()) description = connection.getResponseMessage();
                throw new HttpError(status, description == null ? "" : description);
            }
            if (raw.trim().isEmpty()) throw new IOException("网关返回了空响应（HTTP " + status + "）。");
            JSONObject result = new JSONObject(raw);
            if (!result.isNull("error")) throw new IOException(errorMessage(result, raw));
            return result;
        } finally {
            active.compareAndSet(connection, null);
            connection.disconnect();
        }
    }

    private static String errorMessage(JSONObject result, String fallback) {
        Object error = result.opt("error");
        JSONObject details = error instanceof JSONObject ? (JSONObject) error : result;
        Object message = details.opt("message");
        if (message instanceof String && !((String) message).isEmpty()) return (String) message;
        return error instanceof String ? (String) error : fallback;
    }

    private static String readText(InputStream input) throws IOException {
        if (input == null) return "";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] bytes = new byte[8192];
        int size;
        while ((size = input.read(bytes)) != -1) buffer.write(bytes, 0, size);
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }
}
