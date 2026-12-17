package br.com.scary.ponyflix;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebBackForwardList;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final String SITE = "https://ponyflix.scary.com.br";
    private static final long OVERLAY_TIMEOUT = 8000;   // botões somem sozinhos (controle)
    private static final long OSD_TIMEOUT = 2500;

    private WebView web;
    private Button backBtn;                  // "Voltar" flutuante sobre o site externo
    private Button nextBtn;                  // "Próximo" flutuante sobre o site externo
    private TextView osd;                    // aviso na tela: tempo, play/pause, dicas
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean hasNext;        // o app web avisa se há próximo episódio
    private volatile boolean player;         // a página do episódio tem <video> controlável
    private boolean pendingNext;             // voltando pro PonyFlix pra abrir o próximo
    private boolean remote;                  // usando controle remoto (TV/projetor)
    private boolean overlayShown;            // controle: botões chamados (▲ ou VOLTAR)
    private String externalJs;               // assets/external.js (window.__pony)
    private FullscreenChrome chrome;         // client guardado (getWebChromeClient é API 26+)
    private View customView;                 // vídeo em tela cheia (HTML5)
    private WebChromeClient.CustomViewCallback customCallback;

    private final Runnable hideOverlayTask = this::hideOverlay;
    private final Runnable hideOsdTask = () -> osd.setVisibility(View.GONE);

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportMultipleWindows(false);   // ignora popups (window.open) de anúncio

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return false;                 // navega dentro da própria WebView
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                player = false;
                overlayShown = false;
            }
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                updateBackBtn();
                runPendingNext();
            }
            @Override public void onPageFinished(WebView v, String url) {
                runPendingNext();
                if (isExternal()) onExternalPage();
            }
        });
        web.addJavascriptInterface(new Bridge(), "PonyApp");
        chrome = new FullscreenChrome();
        web.setWebChromeClient(chrome);

        // Botões "Voltar" e "Próximo" por cima da página quando o episódio está
        // no site externo (somem em tela cheia; no controle, só quando chamados).
        backBtn = overlayBtn("◀  Voltar");
        backBtn.setOnClickListener(b -> backToApp());
        nextBtn = overlayBtn("Próximo  ▶");
        nextBtn.setOnClickListener(b -> goNext());

        osd = new TextView(this);
        osd.setTextColor(Color.WHITE);
        osd.setTextSize(20);
        osd.setGravity(Gravity.CENTER);
        osd.setBackground(pill(0xCC000000, dp(1), 0x66FFFFFF));
        osd.setPadding(dp(22), dp(10), dp(22), dp(10));
        osd.setVisibility(View.GONE);

        // TV/projetor: sem touchscreen ou em modo TV. Também vira "remoto" ao
        // primeiro toque no direcional (ver dispatchKeyEvent).
        remote = !getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
              || (getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)
                    == Configuration.UI_MODE_TYPE_TELEVISION;

        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams lpBack = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lpBack.setMargins(dp(16), dp(16), 0, 0);
        root.addView(backBtn, lpBack);
        FrameLayout.LayoutParams lpNext = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lpNext.setMargins(0, dp(16), dp(16), 0);
        root.addView(nextBtn, lpNext);
        FrameLayout.LayoutParams lpOsd = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lpOsd.setMargins(dp(16), 0, dp(16), dp(32));
        root.addView(osd, lpOsd);
        setContentView(root);
        immersive();

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(SITE);
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
              | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
              | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
              | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
              | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
              | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    // Botão VOLTAR dentro do PonyFlix: delega pro app web (voltar tela) e só
    // sai quando já está na home. No site externo, ver dispatchKeyEvent.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (customView != null) {                 // sai do vídeo em tela cheia
                chrome.onHideCustomView();
                return true;
            }
            if (isExternal()) { backToApp(); return true; }
            web.evaluateJavascript("(window.__ponyBack ? window.__ponyBack() : true)", value -> {
                if ("false".equals(value)) finish();  // já na home → fecha o app
            });
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ── Controle remoto no episódio (site externo) ──────────────────────────
    // A navegação da página do site é confusa no direcional, então o app
    // assume as teclas e controla o vídeo direto (window.__pony):
    //   OK = play/pause · ◀▶ = -/+10 s (segurando, 30 s) · ▲ = botões
    //   ▼ = tempo · Opções = qualidade · VOLTAR = botões, de novo = lista
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (isDpad(k)) remote = true;
        if (!remote || !isExternal()) return super.dispatchKeyEvent(e);

        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;

        if (k == KeyEvent.KEYCODE_BACK) {
            if (down && e.getRepeatCount() == 0) {
                if (customView != null) chrome.onHideCustomView();
                else if (overlayFocused()) backToApp();
                else showOverlay();
            }
            return true;
        }
        if ((k == KeyEvent.KEYCODE_MEDIA_NEXT || k == KeyEvent.KEYCODE_CHANNEL_UP) && hasNext) {
            if (down) goNext();
            return true;
        }

        // Botões "Voltar/Próximo" selecionados: setas trocam, OK clica (padrão).
        if (overlayFocused()) {
            if (down) scheduleOverlayHide();
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) backBtn.requestFocus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down && nextBtn.getVisibility() == View.VISIBLE) nextBtn.requestFocus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) hideOverlay();
                    return true;
            }
            return super.dispatchKeyEvent(e);
        }

        // Sem <video> controlável (ex.: player em iframe de outro site): ▲ ainda
        // chama os botões; o resto vai pra página.
        if (!player) {
            if (k == KeyEvent.KEYCODE_DPAD_UP) { if (down) showOverlay(); return true; }
            return super.dispatchKeyEvent(e);
        }

        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (down && e.getRepeatCount() == 0) js("window.__pony.toggle()", v -> showInfo(v, null));
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (down) seek(e.getRepeatCount() >= 3 ? -30 : -10);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (down) seek(e.getRepeatCount() >= 3 ? 30 : 10);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) js("window.__pony.info()", v -> showInfo(v, null));
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
                if (down && e.getRepeatCount() == 0) qualityDialog();
                return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private static boolean isDpad(int k) {
        return k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
            || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
            || k == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    private void seek(int seconds) {
        String label = (seconds > 0 ? "⏩ +" : "⏪ ") + seconds + "s";
        js("window.__pony.seek(" + seconds + ")", v -> showInfo(v, label));
    }

    // Lista de qualidades do player (o <select> do site) numa janela navegável.
    private void qualityDialog() {
        js("window.__pony.qualities()", v -> {
            try {
                JSONArray arr = new JSONArray(v);
                if (arr.length() == 0) { showOsd("Sem opções de qualidade"); return; }
                String[] labels = new String[arr.length()];
                String[] values = new String[arr.length()];
                int checked = 0;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    labels[i] = o.optString("label");
                    values[i] = o.optString("value");
                    if (o.optBoolean("selected")) checked = i;
                }
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Qualidade")
                        .setSingleChoiceItems(labels, checked, (d, which) -> {
                            js("window.__pony.setQuality(" + JSONObject.quote(values[which]) + ")", null);
                            showOsd("Qualidade: " + labels[which]);
                            d.dismiss();
                        })
                        .show();
            } catch (Exception ex) {
                showOsd("Sem opções de qualidade");
            }
        });
    }

    // {cur, dur, paused, quality} → "▶ 12:34 / 45:00 · 1080p"
    private void showInfo(String json, String prefix) {
        try {
            JSONObject o = new JSONObject(json);
            String t = fmt(o.optDouble("cur")) + " / " + fmt(o.optDouble("dur"));
            String head = prefix != null ? prefix : (o.optBoolean("paused") ? "⏸" : "▶");
            String q = o.optString("quality");
            showOsd(head + "   " + t + (q.isEmpty() ? "" : "   ·   " + q));
        } catch (Exception ignored) { }
    }

    private static String fmt(double sec) {
        if (Double.isNaN(sec) || sec <= 0) return "0:00";
        long s = (long) sec;
        long h = s / 3600, m = (s % 3600) / 60, r = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, r)
                     : String.format(Locale.US, "%d:%02d", m, r);
    }

    private void showOsd(String text) {
        osd.setText(text);
        osd.setVisibility(View.VISIBLE);
        osd.bringToFront();
        ui.removeCallbacks(hideOsdTask);
        ui.postDelayed(hideOsdTask, OSD_TIMEOUT);
    }

    private interface Result { void on(String value); }

    // Roda JS na página só se window.__pony existir; o callback recebe o JSON.
    private void js(String expr, Result r) {
        web.evaluateJavascript("(window.__pony ? " + expr + " : null)", v -> {
            if (r != null && v != null && !"null".equals(v)) r.on(v);
        });
    }

    private void showOverlay() {
        overlayShown = true;
        updateBackBtn();
        backBtn.requestFocus();
        scheduleOverlayHide();
    }

    private void hideOverlay() {
        ui.removeCallbacks(hideOverlayTask);
        overlayShown = false;
        web.requestFocus();
        updateBackBtn();
    }

    private void scheduleOverlayHide() {
        ui.removeCallbacks(hideOverlayTask);
        if (remote) ui.postDelayed(hideOverlayTask, OVERLAY_TIMEOUT);
    }

    private boolean overlayFocused() {
        return backBtn.isFocused() || nextBtn.isFocused();
    }

    private void goNext() {
        pendingNext = true;
        backToApp();
    }

    // Página de episódio carregada: injeta o controle do vídeo (escolhe a maior
    // qualidade sozinho). No controle, o vídeo ocupa a tela quando aparece.
    private void onExternalPage() {
        if (externalJs == null) externalJs = readAsset("external.js");
        if (externalJs != null) web.evaluateJavascript(externalJs, null);
        if (remote) web.requestFocus();
    }

    // Chamado (via Bridge) quando o <video> do episódio aparece.
    private void onPlayerReady() {
        if (!remote || !isExternal()) return;
        js("window.__pony.fill(true)", null);
        hideOverlay();
        showOsd("OK: pausar   ◀▶: 10s   ▲: menu   Opções: qualidade");
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception ex) {
            return null;
        }
    }

    private boolean isExternal() {
        String cur = web.getUrl();
        return cur != null && !cur.startsWith(SITE);
    }

    // Volta pra última página do PonyFlix no histórico (a lista de episódios).
    private void backToApp() {
        hideOverlay();
        osd.setVisibility(View.GONE);
        WebBackForwardList h = web.copyBackForwardList();
        for (int i = h.getCurrentIndex() - 1; i >= 0; i--) {
            String u = h.getItemAtIndex(i).getUrl();
            if (u != null && u.startsWith(SITE)) {
                web.goBackOrForward(i - h.getCurrentIndex());
                return;
            }
        }
        web.loadUrl(SITE);                            // sem histórico: abre o app de novo
    }

    // Visíveis no site externo fora da tela cheia; no controle, só quando chamados.
    private void updateBackBtn() {
        boolean show = isExternal() && customView == null && (!remote || overlayShown);
        if (!show && overlayFocused()) web.requestFocus();
        backBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        nextBtn.setVisibility(show && hasNext ? View.VISIBLE : View.GONE);
    }

    // De volta ao PonyFlix: pede pro app web abrir o próximo episódio. Se a página
    // ainda não carregou o script, devolve null e tenta de novo no próximo evento.
    private void runPendingNext() {
        if (!pendingNext || isExternal()) return;
        web.evaluateJavascript("(window.__ponyNext ? window.__ponyNext() : null)", value -> {
            if ("true".equals(value)) pendingNext = false;
        });
    }

    private Button overlayBtn(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(16);
        // Selecionado pelo controle: rosa do PonyFlix com borda branca.
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, pill(0xFFE638C8, dp(3), 0xFFFFFFFF));
        bg.addState(new int[]{android.R.attr.state_pressed}, pill(0xFFE638C8, dp(1), 0x66FFFFFF));
        bg.addState(new int[]{}, pill(0xCC000000, dp(1), 0x66FFFFFF));
        b.setBackground(bg);
        b.setPadding(dp(18), dp(8), dp(18), dp(8));
        b.setFocusable(true);
        b.setVisibility(View.GONE);
        return b;
    }

    private GradientDrawable pill(int color, int stroke, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(24));
        d.setStroke(stroke, strokeColor);
        return d;
    }

    // Chamado pela página (window.PonyApp). Roda fora da thread de UI.
    private class Bridge {
        @JavascriptInterface public void setHasNext(boolean v) { hasNext = v; }
        @JavascriptInterface public void setPlayer(boolean v) {
            player = v;
            if (v) ui.post(MainActivity.this::onPlayerReady);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override protected void onPause()  { super.onPause();  web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); immersive(); }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (web != null) {
            ((ViewGroup) web.getParent()).removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    // Vídeo HTML5 em tela cheia (alguns players usam requestFullscreen()).
    private class FullscreenChrome extends WebChromeClient {
        @Override public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) { callback.onCustomViewHidden(); return; }
            customView = view;
            customCallback = callback;
            ((FrameLayout) getWindow().getDecorView())
                    .addView(customView, new FrameLayout.LayoutParams(-1, -1));
            web.setVisibility(View.GONE);
            updateBackBtn();
            immersive();
        }
        @Override public void onHideCustomView() {
            if (customView == null) return;
            ((FrameLayout) getWindow().getDecorView()).removeView(customView);
            customView = null;
            if (customCallback != null) customCallback.onCustomViewHidden();
            web.setVisibility(View.VISIBLE);
            updateBackBtn();
            immersive();
        }
    }
}
