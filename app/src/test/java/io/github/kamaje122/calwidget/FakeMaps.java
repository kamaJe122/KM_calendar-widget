package io.github.kamaje122.calwidget;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/** Stands in for Google's Maps server; answers in the shape its tool descriptions promise. */
final class FakeMaps implements AutoCloseable {

    static final String KEY = "good-key";

    final List<JSONObject> questions = Collections.synchronizedList(new ArrayList<>());
    volatile int seconds = 1500;
    /** Seconds for a mode that takes another time than {@link #seconds}; 0 for no way at all. */
    final java.util.Map<String, Integer> byMode = new java.util.concurrent.ConcurrentHashMap<>();
    private final MockWebServer server = new MockWebServer();
    private final String before = MapsMcp.endpoint;

    FakeMaps() throws IOException {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                try {
                    return new MockResponse().setBody(answer(request).toString());
                } catch (JSONException e) {
                    return new MockResponse().setResponseCode(400);
                }
            }
        });
        server.start();
        MapsMcp.endpoint = server.url("/mcp").toString();
    }

    private JSONObject answer(RecordedRequest request) throws JSONException {
        JSONObject q = new JSONObject(request.getBody().readUtf8());
        JSONObject result = new JSONObject();
        String text;
        if (!KEY.equals(request.getHeader("X-Goog-Api-Key"))) {
            result.put("isError", true);
            text = "API key not valid. Please pass a valid API key.";
        } else {
            questions.add(q.getJSONObject("params"));
            String mode = q.getJSONObject("params").getJSONObject("arguments").optString("travelMode");
            int takes = byMode.getOrDefault(mode, seconds);
            text = "resolve_maps_urls".equals(q.getJSONObject("params").getString("name"))
                    ? "{\"entities\":[{\"place\":\"places/ChIJabc\"}]}" : takes == 0 ? "{\"routes\":[]}"
                    : "{\"routes\":[{\"duration\":\"" + takes + "s\",\"distanceMeters\":12345}]}";
        }
        result.put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", text)));
        return new JSONObject().put("jsonrpc", "2.0").put("id", q.get("id")).put("result", result);
    }

    JSONObject last() throws JSONException {
        return questions.get(questions.size() - 1).getJSONObject("arguments");
    }

    @Override
    public void close() {
        MapsMcp.endpoint = before;
        try {
            server.shutdown();
        } catch (IOException ignored) {
        }
    }
}
