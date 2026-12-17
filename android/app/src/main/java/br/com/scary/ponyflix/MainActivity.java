package br.com.scary.ponyflix;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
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
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final String SITE = "https://ponyflix.scary.com.br";
    private static final long OVERLAY_TIMEOUT = 8000;   // botões somem sozinhos (controle)
    private static final long OSD_TIMEOUT = 2500;

    private WebView web;
    private Button backBtn;                  // "Voltar" flutuante sobre o site externo
    private Button prevBtn;                  // "Anterior" flutuante sobre o site externo
    private Button playBtn;                  // "Play/Pausa" (só no controle, com vídeo controlável)
    private Button nextBtn;                  // "Próximo" flutuante sobre o site externo
    private TextView osd;                    // aviso na tela: tempo, play/pause, dicas
    private CursorView cursor;               // cursor de mouse (controle remoto, site externo)
    private boolean cursorPlaced;            // já foi mostrado: mantém a posição
    private Updater updater;                 // atualização pelas Releases do GitHub
    private Connect connect;                 // controlar/ser controlado por outro app no Wi-Fi
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean hasNext;        // o app web avisa se há próximo episódio
    private volatile boolean hasPrev;        // ... e se há anterior
    private volatile boolean player;         // a página do episódio tem <video> controlável
    private int pendingStep;                 // voltando pro PonyFlix pra abrir o próximo (+1) / anterior (-1)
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
        prevBtn = overlayBtn("◀  Anterior");
        prevBtn.setOnClickListener(b -> goStep(-1));
        playBtn = overlayBtn("⏯  Play/Pausa");
        playBtn.setOnClickListener(b -> { playPause(); scheduleOverlayHide(); });
        nextBtn = overlayBtn("Próximo  ▶");
        nextBtn.setOnClickListener(b -> goStep(1));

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
        // Anterior · Play/Pausa · Próximo lado a lado, no canto de cima à direita.
        LinearLayout epNav = new LinearLayout(this);
        epNav.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lpPrev = new LinearLayout.LayoutParams(-2, -2);
        lpPrev.setMargins(0, 0, dp(12), 0);
        epNav.addView(prevBtn, lpPrev);
        LinearLayout.LayoutParams lpPlay = new LinearLayout.LayoutParams(-2, -2);
        lpPlay.setMargins(0, 0, dp(12), 0);
        epNav.addView(playBtn, lpPlay);
        epNav.addView(nextBtn, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams lpNav = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lpNav.setMargins(0, dp(16), dp(16), 0);
        root.addView(epNav, lpNav);
        FrameLayout.LayoutParams lpOsd = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lpOsd.setMargins(dp(16), 0, dp(16), dp(32));
        root.addView(osd, lpOsd);
        setContentView(root);
        immersive();

        // Cursor por cima de tudo (inclusive do vídeo em tela cheia, que fica no decor).
        cursor = new CursorView(this);
        cursor.setVisibility(View.GONE);
        ((FrameLayout) getWindow().getDecorView()).addView(cursor, new FrameLayout.LayoutParams(dp(24), dp(34)));

        updater = new Updater(this, this::showOsd);
        connect = new Connect(this, new Connect.Listener() {
            @Override public void onDevices(JSONArray names) {
                if (web != null) web.evaluateJavascript("window.__ponyDevices && window.__ponyDevices(" + names + ")", null);
            }
            @Override public void onCommand(JSONObject cmd) { onRemoteCommand(cmd); }
            @Override public void onSendResult(boolean ok, String target) {
                if (web != null) web.evaluateJavascript("window.__ponySent && window.__ponySent(" + ok + ", " + JSONObject.quote(target) + ")", null);
            }
        });
        connect.start();
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl(SITE);
            updater.check();                          // só ao abrir o app
        }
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
    //   ▼ = tempo · VOLTAR = botões, de novo = lista
    //   Opções (ou qualquer tecla sem função) = liga/desliga o cursor de mouse
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (isDpad(k)) remote = true;
        if (!remote) return super.dispatchKeyEvent(e);

        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;

        // Cursor de mouse: em qualquer tela (PonyFlix, player do MLP, site externo).
        if (cursor.getVisibility() == View.VISIBLE) return cursorKey(e);
        if (isCursorKey(e)) {
            if (down && e.getRepeatCount() == 0) showCursor();
            return true;
        }
        if (!isExternal()) return super.dispatchKeyEvent(e);

        if (k == KeyEvent.KEYCODE_BACK) {
            if (down && e.getRepeatCount() == 0) {
                if (customView != null) chrome.onHideCustomView();
                else if (overlayFocused()) backToApp();
                else showOverlay();
            }
            return true;
        }
        if ((k == KeyEvent.KEYCODE_MEDIA_NEXT || k == KeyEvent.KEYCODE_CHANNEL_UP) && hasNext) {
            if (down) goStep(1);
            return true;
        }
        if ((k == KeyEvent.KEYCODE_MEDIA_PREVIOUS || k == KeyEvent.KEYCODE_CHANNEL_DOWN) && hasPrev) {
            if (down) goStep(-1);
            return true;
        }

        // Botões "Voltar/Anterior/Play/Próximo" selecionados: setas trocam, OK clica (padrão).
        if (overlayFocused()) {
            if (down) scheduleOverlayHide();
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) moveOverlayFocus(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) moveOverlayFocus(1);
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

    // ── Cursor de mouse ─────────────────────────────────────────────────────
    // Liga com Opções ou com qualquer tecla que o app não usa (o botão extra do
    // controle vira um código desconhecido). Setas movem, OK toca na tela de
    // verdade (funciona dentro do player do site), VOLTAR ou a mesma tecla escondem.
    private boolean isCursorKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_SETTINGS) return true;
        if (e.isSystem() || isDpad(k) || e.isPrintingKey()) return false;   // texto (busca) não liga
        switch (k) {
            case KeyEvent.KEYCODE_DEL: case KeyEvent.KEYCODE_FORWARD_DEL: case KeyEvent.KEYCODE_TAB:
            case KeyEvent.KEYCODE_MOVE_HOME: case KeyEvent.KEYCODE_MOVE_END:
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_SPACE: case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_CHANNEL_UP: case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE: case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_UNKNOWN:
                return false;
        }
        return true;
    }

    private void showCursor() { showCursor(true); }

    private void showCursor(boolean hint) {
        if (overlayFocused() || overlayShown) hideOverlay();
        // Volta onde estava; só na primeira vez aparece no meio da tela.
        View root = getWindow().getDecorView();
        if (!cursorPlaced) {
            cursorPlaced = true;
            cursor.setTranslationX(root.getWidth() / 2f);
            cursor.setTranslationY(root.getHeight() / 2f);
        }
        cursor.setTranslationX(Math.min(cursor.getTranslationX(), root.getWidth() - dp(4)));
        cursor.setTranslationY(Math.min(cursor.getTranslationY(), root.getHeight() - dp(4)));
        cursor.setVisibility(View.VISIBLE);
        cursor.bringToFront();
        if (hint) showOsd("Cursor: setas movem • OK clica • VOLTAR esconde");
    }

    private void hideCursor() {
        if (cursor != null && cursor.getVisibility() == View.VISIBLE) {
            cursor.setVisibility(View.GONE);
            web.requestFocus();
        }
    }

    private boolean cursorKey(KeyEvent e) {
        int k = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (k == KeyEvent.KEYCODE_BACK || isCursorKey(e)) {
            if (down && e.getRepeatCount() == 0) hideCursor();
            return true;
        }
        int dx = 0, dy = 0;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_LEFT:  dx = -1; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: dx = 1;  break;
            case KeyEvent.KEYCODE_DPAD_UP:    dy = -1; break;
            case KeyEvent.KEYCODE_DPAD_DOWN:  dy = 1;  break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0) tap(cursor.getTranslationX(), cursor.getTranslationY());
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
        if (!down) return true;
        View root = getWindow().getDecorView();
        int step = dp(10 + Math.min(e.getRepeatCount(), 15) * 3);   // segurando, acelera
        float x = cursor.getTranslationX() + dx * step;
        float y = cursor.getTranslationY() + dy * step;
        // Na borda de cima/baixo, rola a página.
        if (customView == null && (y < 0 || y > root.getHeight() - dp(4))) web.scrollBy(0, dy * dp(80));
        cursor.setTranslationX(Math.max(0, Math.min(x, root.getWidth() - dp(4))));
        cursor.setTranslationY(Math.max(0, Math.min(y, root.getHeight() - dp(4))));
        return true;
    }

    // Toque de verdade na posição da tela (x, y), na WebView ou no vídeo em tela cheia.
    private void tap(float x, float y) {
        View target = customView != null ? customView : web;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        float lx = x - loc[0], ly = y - loc[1];
        long t = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lx, ly, 0);
        MotionEvent up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, lx, ly, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        target.dispatchTouchEvent(down);
        target.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    // Rodinha do mouse em (x, y): rola o que estiver embaixo (página ou player).
    private void wheel(float x, float y, float dy) {
        View target = customView != null ? customView : web;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
        pp.id = 0;
        pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
        pc.x = x - loc[0];
        pc.y = y - loc[1];
        pc.setAxisValue(MotionEvent.AXIS_VSCROLL, -dy / 30f);
        long t = SystemClock.uptimeMillis();
        MotionEvent ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[]{pp}, new MotionEvent.PointerCoords[]{pc},
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        target.dispatchGenericMotionEvent(ev);
        ev.recycle();
    }

    // Seta de mouse: ponta em (0, 0) da view.
    private static class CursorView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CursorView(Context c) {
            super(c);
            fill.setColor(Color.WHITE);
            stroke.setColor(Color.BLACK);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(2 * c.getResources().getDisplayMetrics().density);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            float s = w / 24f;   // desenho em 24 x 34
            path.reset();
            path.moveTo(2 * s, 2 * s);
            path.lineTo(2 * s, 28 * s);
            path.lineTo(9 * s, 22 * s);
            path.lineTo(14 * s, 32 * s);
            path.lineTo(18 * s, 30 * s);
            path.lineTo(13 * s, 20 * s);
            path.lineTo(22 * s, 20 * s);
            path.close();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawPath(path, fill);
            canvas.drawPath(path, stroke);
        }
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
        playBtn.requestFocus();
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
        return backBtn.isFocused() || prevBtn.isFocused() || playBtn.isFocused() || nextBtn.isFocused();
    }

    // ◀▶ entre os botões visíveis: Voltar · Anterior · Play/Pausa · Próximo.
    private void moveOverlayFocus(int dir) {
        Button[] order = {backBtn, prevBtn, playBtn, nextBtn};
        int cur = 0;
        for (int i = 0; i < order.length; i++) if (order[i].isFocused()) cur = i;
        for (int i = cur + dir; i >= 0 && i < order.length; i += dir) {
            if (order[i].getVisibility() == View.VISIBLE) { order[i].requestFocus(); return; }
        }
    }

    // Play/Pausa: com <video> controlável usa o __pony; senão toca no meio da tela.
    private void playPause() {
        if (player) { js("window.__pony.toggle()", v -> showInfo(v, null)); return; }
        View root = getWindow().getDecorView();
        hideOverlay();
        tap(root.getWidth() / 2f, root.getHeight() / 2f);
    }

    // Próximo (+1) / anterior (-1): volta pro PonyFlix, que abre o episódio.
    // Sem anterior/próximo, só volta pra lista.
    private void goStep(int step) {
        if (step < 0 ? !hasPrev : !hasNext) { backToApp(); return; }
        pendingStep = step;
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
        showOsd("OK: pausar   ◀▶: 10s   ▲: menu   Opções: cursor");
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
        hideCursor();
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
        prevBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        playBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        nextBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // De volta ao PonyFlix: pede pro app web abrir o próximo/anterior. Se a página
    // ainda não carregou o script, devolve null e tenta de novo no próximo evento.
    private void runPendingNext() {
        if (pendingStep == 0 || isExternal()) return;
        web.evaluateJavascript("(window.__ponyNext ? window.__ponyNext(" + pendingStep + ") : null)", value -> {
            if ("true".equals(value)) pendingStep = 0;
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

    // ── Connect: outro app PonyFlix da mesma rede manda comandos pra este ──
    private void onRemoteCommand(JSONObject cmd) {
        String t = cmd.optString("t");
        // Trackpad do celular: move o cursor, clica, rola; "mouseoff" esconde.
        switch (t) {
            case "mouse": {
                if (cursor.getVisibility() != View.VISIBLE) showCursor(false);
                View root = getWindow().getDecorView();
                float k = getResources().getDisplayMetrics().density * 1.6f;
                float x = cursor.getTranslationX() + (float) cmd.optDouble("dx", 0) * k;
                float y = cursor.getTranslationY() + (float) cmd.optDouble("dy", 0) * k;
                cursor.setTranslationX(Math.max(0, Math.min(x, root.getWidth() - dp(4))));
                cursor.setTranslationY(Math.max(0, Math.min(y, root.getHeight() - dp(4))));
                return;
            }
            case "click":
                if (cursor.getVisibility() != View.VISIBLE) showCursor(false);
                else tap(cursor.getTranslationX(), cursor.getTranslationY());
                return;
            case "scroll":
                if (cursor.getVisibility() != View.VISIBLE) showCursor(false);
                wheel(cursor.getTranslationX(), cursor.getTranslationY(), (float) cmd.optDouble("dy", 0));
                return;
            case "mouseoff":
                hideCursor();
                return;
        }
        hideCursor();
        if ("open".equals(t)) {
            // Abre a página do PonyFlix com ?pony=<comando>; o app web abre o episódio.
            if (customView != null) chrome.onHideCustomView();
            hideOverlay();
            String page = cmd.optString("page", "/");
            if (!page.startsWith("/")) page = "/" + page;
            try {
                web.loadUrl(SITE + page + "?pony=" + URLEncoder.encode(cmd.toString(), "UTF-8"));
            } catch (Exception ignored) { }
            showOsd("📱 Abrindo episódio enviado pelo celular…");
            return;
        }
        if (isExternal()) {
            if ("toggle".equals(t)) playPause();
            else if ("next".equals(t)) goStep(1);
            else if ("prev".equals(t)) goStep(-1);
        } else {
            web.evaluateJavascript("window.__ponyRemote && window.__ponyRemote(" + JSONObject.quote(t) + ")", null);
        }
    }

    // Chamado pela página (window.PonyApp). Roda fora da thread de UI.
    private class Bridge {
        @JavascriptInterface public void setHasNext(boolean v) { hasNext = v; }
        @JavascriptInterface public void setHasPrev(boolean v) { hasPrev = v; }
        // O player do PonyFlix mostra o botão Play/Pausa só no controle remoto.
        @JavascriptInterface public boolean isRemote() { return remote; }
        // Connect: procurar aparelhos, escolher um, mandar comando, desconectar.
        @JavascriptInterface public void connectScan() { ui.post(connect::scan); }
        @JavascriptInterface public void connectStop() { ui.post(connect::stopScan); }
        @JavascriptInterface public boolean connectTo(String name) { return connect.choose(name); }
        @JavascriptInterface public String connectTarget() { return connect.target(); }
        @JavascriptInterface public void connectSend(String json) { connect.send(json); }
        @JavascriptInterface public void connectOff() { connect.disconnect(); }
        // Toque de verdade em (x, y) da WebView, em pixels da tela (clicar no embed).
        @JavascriptInterface public void tapAt(float x, float y) {
            ui.post(() -> {
                int[] loc = new int[2];
                web.getLocationOnScreen(loc);
                tap(loc[0] + x, loc[1] + y);
            });
        }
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
    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        immersive();
        updater.resume();                             // voltou da permissão de instalar
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (connect != null) connect.stop();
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
            cursor.bringToFront();                    // cursor fica por cima do vídeo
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
