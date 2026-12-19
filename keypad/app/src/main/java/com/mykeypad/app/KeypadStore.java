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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /** 기본 화면으로 되돌리고, 직접 "받아오기"를 누를 때까지 자동 업데이트를 멈춘다. */
    static void resetToBundled(Context c) {
        pageFile(c).delete();
        prefs(c).edit().remove("sha").putBoolean("paused", true).apply();
        revision++;
    }

    /**
     * 주소에서 새 화면을 받아온다.
     * force 가 false 면 자동 확인(키패드를 열 때)이고, true 면 사용자가 직접 누른 것이다.
     * 결과: "updated", "same", "nourl", "paused", "error:이유"
     */
    static synchronized String update(Context c, boolean force) {
        String u = url(c).trim();
        if (u.isEmpty()) return "nourl";
        if (!u.startsWith("https://")) return "error:https:// 로 시작하는 주소만 쓸 수 있습니다";
        SharedPreferences p = prefs(c);
        if (p.getBoolean("paused", false)) {
            if (!force) return "paused";
            p.edit().remove("paused").apply();
        }
        try {
            // GitHub 주소는 최대 5분 늦게 바뀌므로, 저장소의 최신 변경 번호를 먼저 묻고
            // 그 번호가 붙은 주소(늦지 않는 주소)에서 파일을 받는다.
            String sha = null;
            String from = u;
            Matcher m = GITHUB_RAW.matcher(u);
            if (m.matches()) {
                sha = latestCommit(m.group(1), m.group(2), m.group(3));
                if (sha != null) {
                    if (pageFile(c).isFile() && sha.equals(p.getString("sha", ""))
                            && u.equals(p.getString("shaUrl", ""))) {
                        return "same";
                    }
                    from = "https://raw.githubusercontent.com/" + m.group(1) + "/" + m.group(2)
                            + "/" + sha + "/" + m.group(4);
                }
            }
            if (sha == null) {
                from = u + (u.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
            }
            byte[] data = get(from);
            String head = new String(data, 0, Math.min(data.length, 2048), StandardCharsets.UTF_8)
                    .toLowerCase(Locale.ROOT);
            if (!head.contains("<html") && !head.contains("<!doctype html")) {
                return "error:키패드 화면 파일이 아닙니다";
            }
            File f = pageFile(c);
            boolean same = false;
            if (f.isFile()) {
                try (InputStream in = new FileInputStream(f)) {
                    same = Arrays.equals(readAll(in), data);
                }
            }
            if (!same) {
                f.getParentFile().mkdirs();
                File tmp = new File(f.getParentFile(), "index.html.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(data);
                }
                if (!tmp.renameTo(f)) return "error:저장하지 못했습니다";
            }
            SharedPreferences.Editor e = p.edit();
            if (sha != null) e.putString("sha", sha).putString("shaUrl", u);
            if (!same) e.putLong("lastUpdate", System.currentTimeMillis());
            e.apply();
            if (same) return "same";
            revision++;
            return "updated";
        } catch (Exception e) {
            String msg = e.getMessage();
            return "error:" + e.getClass().getSimpleName() + (msg == null ? "" : " " + msg);
        }
    }

    private static final Pattern GITHUB_RAW = Pattern.compile(
            "^https://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$");

    /** 저장소 가지(branch)의 최신 변경 번호. 알아내지 못하면 null. */
    private static String latestCommit(String owner, String repo, String branch) {
        try {
            String refs = new String(get("https://github.com/" + owner + "/" + repo
                    + ".git/info/refs?service=git-upload-pack"), StandardCharsets.ISO_8859_1);
            Matcher m = Pattern.compile("([0-9a-f]{40}) refs/heads/" + Pattern.quote(branch) + "\\s").matcher(refs);
            return m.find() ? m.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] get(String address) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        try {
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("서버 응답 " + code);
            try (InputStream in = conn.getInputStream()) {
                return readAll(in);
            }
        } finally {
            conn.disconnect();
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
