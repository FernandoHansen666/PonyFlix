package br.com.scary.ponyflix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

// Atualização pelo GitHub: ao abrir o app, confere a última Release do
// repositório; se a versão for mais nova, pergunta, baixa o APK e abre o
// instalador do Android. As Releases são assinadas com a mesma chave dos
// APKs já instalados, então instalam por cima sem perder dados.
final class Updater {

    private static final String LATEST =
            "https://api.github.com/repos/FernandoHansen666/PonyFlix/releases/latest";
    static final String APK_NAME = "update.apk";

    interface Status { void show(String text); }

    private final Activity act;
    private final Status status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private File pending;                    // baixado, esperando a permissão de instalar
    private boolean busy;

    Updater(Activity act, Status status) {
        this.act = act;
        this.status = status;
    }

    void check() {
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(read(LATEST));
                String tag = rel.optString("tag_name").replaceFirst("^v", "");
                String url = null;
                JSONArray assets = rel.optJSONArray("assets");
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    // Endereço da API (sempre o arquivo atual; o link público pode
                    // vir do cache se o APK da mesma versão for substituído).
                    if (a.optString("name").endsWith(".apk")) url = a.optString("url");
                }
                String cur = currentVersion();
                if (url == null || compare(tag, cur) <= 0) return;
                String apk = url;
                ui.post(() -> ask(tag, cur, apk));
            } catch (Exception ignored) {
                // sem internet / sem release: tenta de novo na próxima abertura
            }
        }).start();
    }

    // Voltando da tela de permissão: se liberou, instala o que já foi baixado.
    void resume() {
        if (pending != null && canInstall()) {
            File f = pending;
            pending = null;
            install(f);
        }
    }

    private void ask(String tag, String cur, String url) {
        if (act.isFinishing()) return;
        AlertDialog d = new AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Atualização disponível")
                .setMessage("PonyFlix v" + tag + " (você tem a v" + cur + ").")
                .setPositiveButton("Atualizar", (x, w) -> download(url))
                .setNegativeButton("Agora não", null)
                .show();
        View ok = d.getButton(AlertDialog.BUTTON_POSITIVE);
        if (ok != null) ok.requestFocus();           // OK do controle já atualiza
    }

    private void download(String url) {
        if (busy) return;
        busy = true;
        status.show("Baixando atualização…");
        new Thread(() -> {
            File f = apkFile();
            try {
                HttpURLConnection c = open(url);
                c.setRequestProperty("Accept", "application/octet-stream");
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                    byte[] buf = new byte[16384];
                    long done = 0;
                    int last = -1;
                    for (int n; (n = in.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        done += n;
                        int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        if (pct / 10 != last / 10) {
                            last = pct;
                            String msg = "Baixando atualização… " + (pct >= 0 ? pct + "%" : "");
                            ui.post(() -> status.show(msg));
                        }
                    }
                }
                ui.post(() -> { busy = false; install(f); });
            } catch (Exception e) {
                ui.post(() -> { busy = false; status.show("Falha ao baixar a atualização"); });
            }
        }).start();
    }

    private void install(File f) {
        if (!canInstall()) {
            // Android 8+: liberar "instalar apps desconhecidos" para o PonyFlix (1ª vez).
            pending = f;
            status.show("Permita instalar apps do PonyFlix e volte");
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (ActivityNotFoundException e) {
                act.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            }
            return;
        }
        Uri uri = Build.VERSION.SDK_INT >= 24
                ? Uri.parse("content://" + ApkProvider.AUTHORITY + "/" + APK_NAME)
                : Uri.fromFile(f);
        Intent i = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(i);
        } catch (ActivityNotFoundException e) {
            status.show("Instalador do Android não encontrado");
        }
    }

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < 26 || act.getPackageManager().canRequestPackageInstalls();
    }

    // Android 7+: servido pelo ApkProvider (cache interno). Antes disso o
    // instalador lê o arquivo direto, então fica no cache externo do app.
    private File apkFile() {
        File dir = Build.VERSION.SDK_INT >= 24 ? act.getCacheDir() : act.getExternalCacheDir();
        return new File(dir != null ? dir : act.getCacheDir(), APK_NAME);
    }

    private String currentVersion() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    // "1.10" > "1.9"; partes que faltam contam como 0.
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D", "")); } catch (Exception e) { return 0; }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", "PonyFlix-Android");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);           // o APK redireciona pro CDN do GitHub
        return c;
    }

    private static String read(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
