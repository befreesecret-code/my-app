package com.mykeypad.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * 키패드 화면 파일(index.html) 보관소.
 * 받아온 화면이 있으면 그것을, 없으면 앱에 들어 있는 기본 화면을 쓴다.
 */
final class KeypadStore {
    private static final int MAX_BYTES = 5 * 1024 * 1024;

    /** 주소를 따로 넣지 않았을 때 새 화면을 받아오는 곳(이 프로젝트의 GitHub 저장소). */
    static final String DEFAULT_URL = "https://raw.githubusercontent.com/befreesecret-code/my-app/main/"
            + "keypad/app/src/main/assets/keypad/index.html";

    /** 화면 파일이 바뀔 때마다 올라간다. 키패드가 이 값을 보고 다시 불러온다. */
    static volatile int revision = 0;

    private KeypadStore() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("keypad", Context.MODE_PRIVATE);
    }

    static String url(Context c) {
        return prefs(c).getString("url", DEFAULT_URL);
    }

    static void setUrl(Context c, String url) {
        prefs(c).edit().putString("url", url.trim()).apply();
    }

    static long lastUpdate(Context c) {
        return prefs(c).getLong("lastUpdate", 0);
    }

    private static File pageFile(Context c) {
        return new File(new File(c.getFilesDir(), "keypad"), "index.html");
    }

    static boolean hasDownloaded(Context c) {
        return pageFile(c).isFile();
    }

    static InputStream openPage(Context c) throws IOException {
        File f = pageFile(c);
        if (f.isFile()) return new FileInputStream(f);
        return c.getAssets().open("keypad/index.html");
    }

    static void resetToBundled(Context c) {
        pageFile(c).delete();
        revision++;
    }

    /** 주소에서 새 화면을 받아온다. 결과: "updated", "same", "nourl", "error:이유" */
    static synchronized String update(Context c) {
        String u = url(c).trim();
        if (u.isEmpty()) return "nourl";
        if (!u.startsWith("https://")) return "error:https:// 로 시작하는 주소만 쓸 수 있습니다";
        HttpURLConnection conn = null;
        try {
            // 서버 쪽 임시 저장본 대신 항상 최신 파일을 받도록 주소 끝에 시간을 붙인다.
            String sep = u.contains("?") ? "&" : "?";
            conn = (HttpURLConnection) new URL(u + sep + "t=" + System.currentTimeMillis()).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            if (code != 200) return "error:서버 응답 " + code;
            byte[] data;
            try (InputStream in = conn.getInputStream()) {
                data = readAll(in);
            }
            String head = new String(data, 0, Math.min(data.length, 2048), StandardCharsets.UTF_8)
                    .toLowerCase(Locale.ROOT);
            if (!head.contains("<html") && !head.contains("<!doctype html")) {
                return "error:키패드 화면 파일이 아닙니다";
            }
            File f = pageFile(c);
            if (f.isFile()) {
                byte[] cur;
                try (InputStream in = new FileInputStream(f)) {
                    cur = readAll(in);
                }
                if (Arrays.equals(cur, data)) return "same";
            }
            f.getParentFile().mkdirs();
            File tmp = new File(f.getParentFile(), "index.html.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(f)) return "error:저장하지 못했습니다";
            prefs(c).edit().putLong("lastUpdate", System.currentTimeMillis()).apply();
            revision++;
            return "updated";
        } catch (Exception e) {
            String m = e.getMessage();
            return "error:" + e.getClass().getSimpleName() + (m == null ? "" : " " + m);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) {
            out.write(b, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("파일이 너무 큽니다");
        }
        return out.toByteArray();
    }
}
