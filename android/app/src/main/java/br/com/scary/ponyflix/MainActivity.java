package br.com.scary.ponyflix;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.os.Bundle;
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
import android.widget.FrameLayout;

public class MainActivity extends Activity {

    private static final String SITE = "https://ponyflix.scary.com.br";

    private WebView web;
    private Button backBtn;                  // "Voltar" flutuante sobre o site externo
    private Button nextBtn;                  // "Próximo" flutuante sobre o site externo
    private volatile boolean hasNext;        // o app web avisa se há próximo episódio
    private boolean pendingNext;             // voltando pro PonyFlix pra abrir o próximo
    private FullscreenChrome chrome;         // client guardado (getWebChromeClient é API 26+)
    private View customView;                 // vídeo em tela cheia (HTML5)
    private WebChromeClient.CustomViewCallback customCallback;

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
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                updateBackBtn();
                runPendingNext();
            }
            @Override public void onPageFinished(WebView v, String url) {
                runPendingNext();
            }
        });
        web.addJavascriptInterface(new Bridge(), "PonyApp");
        chrome = new FullscreenChrome();
        web.setWebChromeClient(chrome);

        // Botões "Voltar" e "Próximo" por cima da página quando o episódio está
        // no site externo (somem em tela cheia).
        backBtn = overlayBtn("\u25C0  Voltar");
        backBtn.setOnClickListener(b -> backToApp());
        nextBtn = overlayBtn("Pr\u00F3ximo  \u25B6");
        nextBtn.setOnClickListener(b -> { pendingNext = true; backToApp(); });

        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams lpBack = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lpBack.setMargins(dp(16), dp(16), 0, 0);
        root.addView(backBtn, lpBack);
        FrameLayout.LayoutParams lpNext = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lpNext.setMargins(0, dp(16), dp(16), 0);
        root.addView(nextBtn, lpNext);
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

    // Botão VOLTAR do controle: se estiver em vídeo cheio, fecha; senão delega
    // pro app web (voltar tela) e só sai quando já está na home.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (customView != null) {                 // sai do vídeo em tela cheia
                chrome.onHideCustomView();
                return true;
            }
            // Fora do PonyFlix (episódio aberto no site externo): volta direto pra
            // página do PonyFlix (lista de episódios), pulando as páginas do site.
            if (isExternal()) { backToApp(); return true; }
            web.evaluateJavascript("(window.__ponyBack ? window.__ponyBack() : true)", value -> {
                if ("false".equals(value)) finish();  // já na home → fecha o app
            });
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private boolean isExternal() {
        String cur = web.getUrl();
        return cur != null && !cur.startsWith(SITE);
    }

    // Volta pra última página do PonyFlix no histórico (a lista de episódios).
    private void backToApp() {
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

    // Visíveis só no site externo e fora da tela cheia.
    private void updateBackBtn() {
        boolean show = isExternal() && customView == null;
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
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC000000);
        bg.setCornerRadius(dp(24));
        bg.setStroke(dp(1), 0x66FFFFFF);
        b.setBackground(bg);
        b.setPadding(dp(18), dp(8), dp(18), dp(8));
        b.setVisibility(View.GONE);
        return b;
    }

    // Chamado pelo app web (window.PonyApp) antes de abrir um episódio externo.
    private class Bridge {
        @JavascriptInterface public void setHasNext(boolean v) { hasNext = v; }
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

