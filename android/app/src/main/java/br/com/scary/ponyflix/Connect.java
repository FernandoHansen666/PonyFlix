package br.com.scary.ponyflix;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Connect": um app PonyFlix controla outro na mesma rede Wi-Fi, sem servidor
 * de fora. Todo app aberto fica visível na rede (mDNS/NSD, tipo _ponyflix._tcp)
 * e recebe comandos numa porta TCP: uma linha JSON por conexão
 * ({"t":"open"|"toggle"|"next"|"prev", ...}). Quem controla procura os outros,
 * escolhe um e passa a mandar os episódios pra ele.
 */
class Connect {
    interface Listener {
        void onDevices(JSONArray names);          // lista atualizada na busca
        void onCommand(JSONObject cmd);           // chegou um comando (thread de UI)
        void onSendResult(boolean ok, String target);
    }

    private static final String TYPE = "_ponyflix._tcp.";

    private final Context ctx;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private final Map<String, NsdServiceInfo> found = new LinkedHashMap<>();
    private final ArrayDeque<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving;

    private ServerSocket server;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private WifiManager.MulticastLock lock;
    private volatile String myName = "";
    private final Runnable scanTimeout = this::stopScan;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();   // um envio por vez, em ordem

    // Aparelho escolhido pra controlar.
    private volatile String targetName = "";
    private volatile String targetHost;
    private volatile int targetPort;

    Connect(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
        this.nsd = (NsdManager) this.ctx.getSystemService(Context.NSD_SERVICE);
    }

    // ── Ser controlado: servidor + anúncio na rede ──────────────────────────
    void start() {
        if (server != null) return;
        try {
            server = new ServerSocket(0);
        } catch (Exception e) {
            return;
        }
        Thread t = new Thread(this::serve, "pony-connect");
        t.setDaemon(true);
        t.start();

        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(deviceName());
        info.setServiceType(TYPE);
        info.setPort(server.getLocalPort());
        registration = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) { myName = i.getServiceName(); }
            @Override public void onRegistrationFailed(NsdServiceInfo i, int err) { }
            @Override public void onServiceUnregistered(NsdServiceInfo i) { }
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int err) { }
        };
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration); } catch (Exception ignored) { }
    }

    void stop() {
        stopScan();
        if (registration != null) {
            try { nsd.unregisterService(registration); } catch (Exception ignored) { }
            registration = null;
        }
        if (server != null) {
            try { server.close(); } catch (Exception ignored) { }
            server = null;
        }
    }

    private void serve() {
        ServerSocket s = server;
        while (s != null && !s.isClosed()) {
            try (Socket c = s.accept()) {
                c.setSoTimeout(5000);
                BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                String line = in.readLine();
                OutputStream out = c.getOutputStream();
                out.write("ok\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (line == null) continue;
                JSONObject cmd = new JSONObject(line);
                ui.post(() -> listener.onCommand(cmd));
            } catch (Exception ignored) {
                // conexão ruim ou servidor fechado: segue (o while confere)
            }
        }
    }

    // Nome que aparece pros outros: o nome do aparelho nas configurações, ou o modelo.
    private String deviceName() {
        String n = null;
        try { n = Settings.Global.getString(ctx.getContentResolver(), "device_name"); } catch (Exception ignored) { }
        if (n == null || n.trim().isEmpty()) n = Build.MODEL;
        return n == null || n.trim().isEmpty() ? "PonyFlix" : n.trim();
    }

    // ── Controlar: procurar os outros ───────────────────────────────────────
    void scan() {
        stopScan();
        synchronized (found) { found.clear(); toResolve.clear(); }
        publish();
        try {
            WifiManager wifi = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            lock = wifi.createMulticastLock("pony-connect");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Exception ignored) { }
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int err) { }
            @Override public void onStopDiscoveryFailed(String type, int err) { }
            @Override public void onServiceFound(NsdServiceInfo i) {
                if (i.getServiceName().equals(myName)) return;       // eu mesmo
                synchronized (found) { toResolve.add(i); }
                resolveNext();
            }
            @Override public void onServiceLost(NsdServiceInfo i) {
                synchronized (found) { found.remove(i.getServiceName()); }
                publish();
            }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery); } catch (Exception ignored) { }
        ui.postDelayed(scanTimeout, 30000);
    }

    void stopScan() {
        ui.removeCallbacks(scanTimeout);
        if (discovery != null) {
            try { nsd.stopServiceDiscovery(discovery); } catch (Exception ignored) { }
            discovery = null;
        }
        if (lock != null) {
            try { lock.release(); } catch (Exception ignored) { }
            lock = null;
        }
    }

    // O Android resolve um serviço por vez: fila.
    private void resolveNext() {
        NsdServiceInfo next;
        synchronized (found) {
            if (resolving || toResolve.isEmpty()) return;
            next = toResolve.poll();
            resolving = true;
        }
        try {
            nsd.resolveService(next, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int err) {
                    synchronized (found) {
                        resolving = false;
                        if (err == NsdManager.FAILURE_ALREADY_ACTIVE) toResolve.add(i);
                    }
                    ui.postDelayed(Connect.this::resolveNext, 300);
                }
                @Override public void onServiceResolved(NsdServiceInfo i) {
                    synchronized (found) {
                        resolving = false;
                        found.put(i.getServiceName(), i);
                    }
                    publish();
                    resolveNext();
                }
            });
        } catch (Exception e) {
            synchronized (found) { resolving = false; }
        }
    }

    private void publish() {
        JSONArray names = new JSONArray();
        synchronized (found) { for (String n : found.keySet()) names.put(n); }
        ui.post(() -> listener.onDevices(names));
    }

    boolean choose(String name) {
        NsdServiceInfo i;
        synchronized (found) { i = found.get(name); }
        if (i == null || i.getHost() == null) return false;
        targetName = name;
        targetHost = i.getHost().getHostAddress();
        targetPort = i.getPort();
        stopScan();
        return true;
    }

    void disconnect() { targetName = ""; targetHost = null; }

    String target() { return targetName; }

    // Manda um comando pro aparelho escolhido (fora da thread de UI).
    void send(String json) {
        String host = targetHost, name = targetName;
        int port = targetPort;
        if (host == null) { listener.onSendResult(false, name); return; }
        sender.execute(() -> {
            boolean ok = false;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 3000);
                s.setSoTimeout(3000);
                OutputStream out = s.getOutputStream();
                out.write((json.replace("\n", " ") + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                String reply = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
                ok = "ok".equals(reply);
            } catch (Exception ignored) { }
            boolean r = ok;
            ui.post(() -> listener.onSendResult(r, name));
        });
    }
}
