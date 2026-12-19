package com.mykeypad.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 설치 후 처음 여는 설정 화면: 키패드 켜기·선택, 시험 입력, 새 화면 받아오기. */
public class MainActivity extends Activity {
    private TextView state;
    private TextView result;
    private EditText urlBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        box.addView(text("나만의 키패드", 24, true));
        state = text("", 14, false);
        box.addView(state);

        box.addView(text("처음 한 번만", 17, true));
        box.addView(button("① 키패드 켜기 (목록에서 '나만의 키패드'를 켭니다)", v ->
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        box.addView(button("② 지금 쓸 키패드로 선택", v -> {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showInputMethodPicker();
        }));

        box.addView(text("시험 입력", 17, true));
        EditText test = new EditText(this);
        test.setHint("여기를 눌러 키패드를 시험해 보세요");
        test.setMinLines(3);
        test.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.addView(test);

        box.addView(text("화면 업데이트", 17, true));
        box.addView(text("아래 주소의 화면 파일을 받아와 키패드에 바로 적용합니다. "
                + "주소를 넣어 두면 키패드를 열 때마다 새 화면이 있는지 자동으로 확인합니다.", 14, false));
        urlBox = new EditText(this);
        urlBox.setHint("https://…/index.html");
        urlBox.setSingleLine(true);
        urlBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlBox.setText(KeypadStore.url(this));
        box.addView(urlBox);
        box.addView(button("주소 저장하고 지금 받아오기", v -> update()));
        box.addView(button("기본 화면으로 되돌리기", v -> {
            KeypadStore.resetToBundled(this);
            result.setText("앱에 들어 있던 기본 화면으로 되돌렸습니다. "
                    + "'지금 받아오기'를 누를 때까지 자동 업데이트를 멈춥니다.");
            refreshState();
        }));
        result = text("", 14, false);
        box.addView(result);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(box);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshState();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refreshState();
    }

    private void update() {
        KeypadStore.setUrl(this, urlBox.getText().toString());
        result.setText("받아오는 중…");
        new Thread(() -> {
            final String status = KeypadStore.update(getApplicationContext(), true);
            runOnUiThread(() -> {
                if ("updated".equals(status)) result.setText("새 화면을 받아 적용했습니다.");
                else if ("same".equals(status)) result.setText("이미 최신 화면입니다.");
                else if ("nourl".equals(status)) result.setText("주소가 비어 있습니다.");
                else result.setText("받아오지 못했습니다: " + status.replaceFirst("^error:", ""));
                refreshState();
            });
        }).start();
    }

    private void refreshState() {
        boolean enabled = false;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) {
            for (InputMethodInfo i : imm.getEnabledInputMethodList()) {
                if (getPackageName().equals(i.getPackageName())) enabled = true;
            }
        }
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean selected = current != null && current.startsWith(getPackageName() + "/");
        String page = "앱 기본 화면";
        if (KeypadStore.hasDownloaded(this)) {
            long t = KeypadStore.lastUpdate(this);
            page = "받아온 화면 (" + new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(new Date(t)) + ")";
        }
        state.setText("켜짐: " + (enabled ? "예" : "아니오")
                + "   ·   선택됨: " + (selected ? "예" : "아니오")
                + "\n현재 화면: " + page);
    }

    private TextView text(String s, int sp, boolean title) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (title) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(title ? 18 : 4), 0, dp(6));
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
