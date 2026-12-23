package lk.supun.cam4g;

import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Exchanges the two SDP messages through Firebase Realtime Database (REST). Video never goes here. */
class Signaling {
    private final String room;

    Signaling(String dbUrl, String code) {
        room = dbUrl.replaceAll("/+$", "") + "/rooms/" + code;
    }

    void put(String key, String value) throws IOException {
        request("PUT", room + "/" + key + ".json", JSONObject.quote(value));
    }

    /** Polls until the value exists, for up to five minutes. */
    String await(String key) throws Exception {
        for (int i = 0; i < 200; i++) {
            Object v = new JSONTokener(request("GET", room + "/" + key + ".json", null)).nextValue();
            if (v instanceof String) return (String) v;
            Thread.sleep(1500);
        }
        throw new IOException("Timed out. Start again with a new code.");
    }

    void delete() {
        try { request("DELETE", room + ".json", null); } catch (IOException ignored) { }
    }

    private static String request(String method, String url, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestMethod(method);
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            if (code >= 300) throw new IOException("Firebase error " + code + ". Check URL and rules.");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[4096];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }
}
