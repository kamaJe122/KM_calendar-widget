package io.github.kamaje122.calwidget;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * Google's own Maps server (Model Context Protocol, JSON-RPC over one POST). Knows nothing about this app: what to ask
 * and with which key comes from {@link GoogleMaps}.
 */
final class MapsMcp {

    /** Changed only by tests. */
    static String endpoint = "https://mapstools.googleapis.com/mcp";

    /** Something went wrong, said in a way that can be shown. */
    static final class Failure extends Exception {
        /** Asking again later can help: no network, or Google is busy. */
        final boolean temporary;

        Failure(String message, boolean temporary) {
            super(message);
            this.temporary = temporary;
        }
    }

    static final class Way {
        final int seconds;
        final int meters;

        Way(int seconds, int meters) {
            this.seconds = seconds;
            this.meters = meters;
        }

        /** Whole minutes, never too few. */
        int minutes() {
            return Math.max(1, (seconds + 59) / 60);
        }
    }

    private MapsMcp() {
    }

    // ---- What is asked

    /** @param mode one of DRIVE, TWO_WHEELER, TRANSIT, WALK */
    static JSONObject wayQuestion(JSONObject from, JSONObject to, String mode, long startMillis, long leaveMillis,
                                  long now) throws JSONException {
        JSONObject q = new JSONObject().put("origin", from).put("destination", to).put("travelMode", mode);
        boolean transit = "TRANSIT".equals(mode);
        if (transit) {
            if (startMillis > now) q.put("arrivalTime", Instant.ofEpochMilli(startMillis).toString());
        } else if (leaveMillis > now + 60_000L) {
            // Left out it means now; Google refuses a time that is over.
            q.put("departureTime", Instant.ofEpochMilli(leaveMillis).toString());
        }
        // Traffic is asked for only where there is any, because that costs more.
        if (!transit && !"WALK".equals(mode)) {
            q.put("routingPreference", "ROUTING_PREFERENCE_TRAFFIC_AWARE_OPTIMAL");
        }
        return q;
    }

    static JSONObject at(double lat, double lng) throws JSONException {
        return new JSONObject().put("latLng", new JSONObject().put("latitude", lat).put("longitude", lng));
    }

    static JSONObject address(String text) throws JSONException {
        return new JSONObject().put("address", text);
    }

    static JSONObject place(String id) throws JSONException {
        return new JSONObject().put("placeId", id);
    }

    // ---- What comes back

    /** The first route, or null when there is no way. */
    static Way way(JSONObject answer) {
        JSONArray routes = answer.optJSONArray("routes");
        JSONObject first = routes == null ? null : routes.optJSONObject(0);
        if (first == null) return null;
        int seconds = seconds(first.optString("duration"));
        return seconds <= 0 ? null : new Way(seconds, first.optInt("distanceMeters"));
    }

    /** "1234s" or "1234.5s" */
    static int seconds(String duration) {
        try {
            return (int) Math.ceil(Double.parseDouble(duration.trim().replaceFirst("s$", "")));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The id of the first place a Google Maps link leads to, or "". */
    static String placeId(JSONObject answer) {
        JSONArray found = answer.optJSONArray("entities");
        JSONObject first = found == null ? null : found.optJSONObject(0);
        return first == null ? "" : first.optString("place").replaceFirst("^places/", "");
    }

    /** Takes the answer out of its wrapping. */
    static JSONObject unwrap(int http, String body) throws Failure {
        String text = body.trim();
        if (!text.startsWith("{")) {
            // The same answer as an event stream.
            int data = text.indexOf("data:");
            text = data < 0 ? "" : text.substring(data + 5).trim();
        }
        try {
            JSONObject all = new JSONObject(text);
            JSONObject error = all.optJSONObject("error");
            if (error != null) throw failure(http, error.optString("message"));
            JSONObject result = all.getJSONObject("result");
            JSONArray content = result.optJSONArray("content");
            JSONObject first = content == null ? null : content.optJSONObject(0);
            String said = first == null ? "" : first.optString("text");
            if (result.optBoolean("isError")) throw failure(http, said);
            JSONObject structured = result.optJSONObject("structuredContent");
            return structured != null ? structured : new JSONObject(said);
        } catch (JSONException e) {
            throw failure(http, "");
        }
    }

    private static Failure failure(int http, String said) {
        String s = said.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("api key not valid") || s.contains("api key expired")) {
            return new Failure("金鑰不對，請重新複製貼上一次。", false);
        }
        if (http == 429 || s.contains("quota") || s.contains("resource_exhausted") || s.contains("rate limit")) {
            return new Failure("今天的免費次數用完了，明天會恢復。", true);
        }
        if (http == 401 || http == 403 || s.contains("permission denied") || s.contains("has not been used")
                || s.contains("is disabled")) {
            return new Failure("這把金鑰不能用在 Google 地圖 MCP。請用 Maps Demo Key，"
                    + "或在 Google Cloud 啟用「Maps Grounding Lite API」。", false);
        }
        if (http >= 500) return new Failure("Google 地圖暫時沒有回應，請晚點再試。", true);
        return new Failure("Google 地圖算不出來" + (said.isEmpty() ? "。" : "：" + said), false);
    }

    // ---- The call. Needs the network, so never on the main thread.

    static JSONObject call(String key, String tool, JSONObject arguments) throws Failure {
        HttpURLConnection conn = null;
        try {
            byte[] body = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                    .put("params", new JSONObject().put("name", tool).put("arguments", arguments))
                    .toString().getBytes(StandardCharsets.UTF_8);
            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setConnectTimeout(6_000);
            conn.setReadTimeout(12_000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            conn.setRequestProperty("X-Goog-Api-Key", key);
            conn.setFixedLengthStreamingMode(body.length);
            conn.getOutputStream().write(body);
            int http = conn.getResponseCode();
            return unwrap(http, read(http < 400 ? conn.getInputStream() : conn.getErrorStream()));
        } catch (IOException e) {
            throw new Failure("連不到 Google 地圖，請檢查網路。", true);
        } catch (JSONException | IllegalArgumentException e) {
            throw new Failure("金鑰裡有不能用的字，請重新複製貼上一次。", false);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
