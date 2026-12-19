package com.mykeypad.app;

import android.annotation.SuppressLint;
import android.content.res.Configuration;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 키패드 본체. 화면과 자판 동작은 전부 index.html(웹 화면)에 있고,
 * 이 서비스는 그 화면을 띄우고 "글자 넣기" 같은 요청을 폰에 전달하는 껍데기다.
 */
public class KeypadService extends InputMethodService {
    private static final String HOST = "keypad.local";
    private static final String PAGE = "https://" + HOST + "/index.html";
    private static final int DEFAULT_HEIGHT_DP = 290;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private int loadedRevision = -1;
    private volatile String info = "{}";
    private boolean composing;
    private long lastComposeAt;
    private long lastCheckAt;
    private boolean checking;
    private String pendingStatus;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public View onCreateInputView() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        boolean dark = isDark();
        web = new WebView(this);
        web.setBackgroundColor(dark ? Color.rgb(0x1b, 0x1c, 0x1f) : Color.rgb(0xe4, 0xe6, 0xea));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setHapticFeedbackEnabled(true);
        web.setLongClickable(false);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);
        s.setSupportZoom(false);

        web.setWebViewClient(new Client());
        web.addJavascriptInterface(new Bridge(), "Keypad");

        int dp = KeypadStore.prefs(this).getInt("height", DEFAULT_HEIGHT_DP);
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(dp)));
        info = buildInfo();
        reload();
        return root;
    }

    @Override
    public void onStartInputView(EditorInfo editorInfo, boolean restarting) {
        super.onStartInputView(editorInfo, restarting);
        composing = false;
        info = buildInfo();
        if (web == null) return;
        if (loadedRevision != KeypadStore.revision) reload();
        else js("window.onKeypadStart&&window.onKeypadStart(" + info + ")");
        checkUpdate(false);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        composing = false;
        js("window.onKeypadFinish&&window.onKeypadFinish()");
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        if (!composing) return;
        if (candidatesStart != -1) {
            // 조합 중에 사용자가 커서를 다른 곳으로 옮겼다 → 조합을 끝낸다.
            if (newSelStart != candidatesEnd || newSelEnd != candidatesEnd) resetComposing(true);
        } else if (SystemClock.uptimeMillis() - lastComposeAt > 150) {
            // 앱이 입력창을 비웠다(메시지 전송 등) → 키패드 쪽 조합 상태도 비운다.
            resetComposing(false);
        }
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private void resetComposing(boolean finish) {
        composing = false;
        if (finish) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
        }
        js("window.onKeypadReset&&window.onKeypadReset()");
    }

    private void reload() {
        if (web == null) return;
        if (composing) resetComposing(true);
        loadedRevision = KeypadStore.revision;
        web.loadUrl(PAGE + "?r=" + loadedRevision);
    }

    private void checkUpdate(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (checking || (!force && now - lastCheckAt < 5000)) return;
        if (KeypadStore.url(this).isEmpty()) {
            if (force) js("window.onKeypadUpdate&&window.onKeypadUpdate('nourl')");
            return;
        }
        checking = true;
        lastCheckAt = now;
        new Thread(() -> {
            final String status = KeypadStore.update(getApplicationContext(), force);
            main.post(() -> {
                checking = false;
                if (web == null) return;
                if ("updated".equals(status)) {
                    pendingStatus = status;
                    reload();
                } else if (force) {
                    js("window.onKeypadUpdate&&window.onKeypadUpdate(" + JSONObject.quote(status) + ")");
                }
            });
        }).start();
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    private boolean isDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private int px(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private String buildInfo() {
        try {
            JSONObject o = new JSONObject();
            EditorInfo ei = getCurrentInputEditorInfo();
            o.put("inputType", ei == null ? 0 : ei.inputType);
            o.put("imeOptions", ei == null ? 0 : ei.imeOptions);
            o.put("dark", isDark());
            o.put("downloaded", KeypadStore.hasDownloaded(this));
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 화면이 불러 쓰는 파일은 앱 안의 것만 내주고, 바깥 인터넷 접속은 전부 막는다. */
    private final class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String path = uri.getPath();
            if (HOST.equals(uri.getHost()) && ("/index.html".equals(path) || "/".equals(path))) {
                try {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Cache-Control", "no-store");
                    headers.put("Content-Security-Policy",
                            "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:");
                    return new WebResourceResponse("text/html", "utf-8", 200, "OK", headers,
                            KeypadStore.openPage(KeypadService.this));
                } catch (Exception e) {
                    // 아래에서 빈 응답으로 처리
                }
            }
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return !HOST.equals(request.getUrl().getHost());
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (pendingStatus != null) {
                String status = pendingStatus;
                pendingStatus = null;
                js("window.onKeypadUpdate&&window.onKeypadUpdate(" + JSONObject.quote(status) + ")");
            }
        }
    }

    /** 웹 화면(자바스크립트)에서 window.Keypad.xxx() 로 부르는 기능들. */
    private final class Bridge {
        /** 앞 글자를 확정하면서 새 글자를 조합 중으로 올린다(한글 입력용). */
        @JavascriptInterface
        public void input(final String commit, final String compose) {
            main.post(() -> {
                InputConnection ic = getCurrentInputConnection();
                if (ic == null) return;
                ic.beginBatchEdit();
                if (commit != null && !commit.isEmpty()) ic.commitText(commit, 1);
                ic.setComposingText(compose == null ? "" : compose, 1);
                ic.endBatchEdit();
                mark(compose);
            });
        }

        @JavascriptInterface
        public void commit(final String text) {
            main.post(() -> {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.commitText(text, 1);
                composing = false;
            });
        }

        @JavascriptInterface
        public void compose(final String text) {
            main.post(() -> {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.setComposingText(text == null ? "" : text, 1);
                mark(text);
            });
        }

        @JavascriptInterface
        public void finishCompose() {
            main.post(() -> {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.finishComposingText();
                composing = false;
            });
        }

        @JavascriptInterface
        public void backspace() {
            main.post(() -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL));
        }

        @JavascriptInterface
        public void enter() {
            main.post(() -> sendKeyChar('\n'));
        }

        /** 방향키 등 일반 키 누르기. code 는 안드로이드 KeyEvent 번호(왼쪽 21, 오른쪽 22 …). */
        @JavascriptInterface
        public void key(final int code) {
            main.post(() -> sendDownUpKeyEvents(code));
        }

        @JavascriptInterface
        public void haptic() {
            main.post(() -> {
                if (web != null) web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            });
        }

        @JavascriptInterface
        public void vibrate(final int ms) {
            Vibrator v = getSystemService(Vibrator.class);
            if (v != null && ms > 0) {
                v.vibrate(VibrationEffect.createOneShot(Math.min(ms, 500), VibrationEffect.DEFAULT_AMPLITUDE));
            }
        }

        @JavascriptInterface
        public void setHeight(final int dp) {
            main.post(() -> {
                int h = Math.max(120, Math.min(dp, 520));
                KeypadStore.prefs(KeypadService.this).edit().putInt("height", h).apply();
                if (web == null) return;
                ViewGroup.LayoutParams lp = web.getLayoutParams();
                if (lp != null && lp.height != px(h)) {
                    lp.height = px(h);
                    web.setLayoutParams(lp);
                }
            });
        }

        @JavascriptInterface
        public void showPicker() {
            main.post(() -> {
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) imm.showInputMethodPicker();
            });
        }

        @JavascriptInterface
        public void hide() {
            main.post(() -> requestHideSelf(0));
        }

        @JavascriptInterface
        public void update() {
            main.post(() -> checkUpdate(true));
        }

        @JavascriptInterface
        public String info() {
            return info;
        }

        private void mark(String text) {
            composing = text != null && !text.isEmpty();
            lastComposeAt = SystemClock.uptimeMillis();
        }
    }
}
