// PonyFlix para Windows: uma janela com o site (WebView2 do Edge) + Connect.
// Um .exe só: as DLLs do WebView2 e o external.js do app Android vão embutidos.
// Compilar: windows/build.ps1 (usa o csc que já vem no Windows).
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

[assembly: AssemblyTitle("PonyFlix")]
[assembly: AssemblyProduct("PonyFlix")]
[assembly: AssemblyVersion("1.0.0.0")]

namespace PonyFlix
{
    static class Program
    {
        // Dados do app (perfil do navegador, loader do WebView2): %LOCALAPPDATA%\PonyFlix
        public static readonly string Dir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PonyFlix");

        [STAThread]
        static void Main()
        {
            Directory.CreateDirectory(Dir);
            // Erro inesperado: registra em %LOCALAPPDATA%\PonyFlix\erro.log em vez de fechar mudo.
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Application.ThreadException += (s, e) => Log(e.Exception);
            AppDomain.CurrentDomain.UnhandledException += (s, e) => Log(e.ExceptionObject as Exception);
            // DLLs do WebView2 embutidas no .exe.
            AppDomain.CurrentDomain.AssemblyResolve += (s, e) =>
            {
                byte[] b = Res(new AssemblyName(e.Name).Name + ".dll");
                return b == null ? null : Assembly.Load(b);
            };
            string loader = Path.Combine(Dir, "WebView2Loader.dll");
            byte[] lb = Res("WebView2Loader.dll");
            try
            {
                if (!File.Exists(loader) || new FileInfo(loader).Length != lb.Length) File.WriteAllBytes(loader, lb);
            }
            catch { /* outra janela aberta usando: serve a que já está lá */ }
            LoadLibrary(loader);
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Run();
        }

        // Separado do Main pra só carregar os tipos do WebView2 depois do AssemblyResolve.
        [MethodImpl(MethodImplOptions.NoInlining)]
        static void Run() { Application.Run(new MainForm()); }

        public static void Log(Exception ex)
        {
            try { File.AppendAllText(Path.Combine(Dir, "erro.log"), DateTime.Now + "  " + ex + "\r\n\r\n"); } catch { }
        }

        public static byte[] Res(string name)
        {
            using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream(name))
            {
                if (s == null) return null;
                MemoryStream m = new MemoryStream();
                s.CopyTo(m);
                return m.ToArray();
            }
        }

        [DllImport("kernel32", CharSet = CharSet.Unicode)]
        static extern IntPtr LoadLibrary(string path);
    }

    class MainForm : Form
    {
        const string SITE = "https://ponyflix.scary.com.br";
        static readonly Color BG = Color.FromArgb(8, 3, 15);
        static readonly Color PANEL = Color.FromArgb(18, 8, 32);
        static readonly Color PINK = Color.FromArgb(230, 56, 200);

        // window.PonyApp no site, igual ao app Android (só o que faz sentido no PC).
        const string BridgeJs = @"(function () {
  if (window.top !== window || !window.chrome || !chrome.webview || !chrome.webview.hostObjects) return;
  var h = chrome.webview.hostObjects.sync.pony;
  window.PonyApp = {
    isRemote: function () { return false; },
    setHasNext: function (v) { h.SetHasNext(!!v); },
    setHasPrev: function (v) { h.SetHasPrev(!!v); },
    setPlayer: function (v) { h.SetPlayer(!!v); },
    connectScan: function () { h.ConnectScan(); },
    connectStop: function () { h.ConnectStop(); },
    connectTo: function (n) { return h.ConnectTo(String(n)); },
    connectTarget: function () { return h.ConnectTarget(); },
    connectSend: function (j) { h.ConnectSend(String(j)); },
    connectOff: function () { h.ConnectOff(); }
  };
})();";

        readonly WebView2 web;
        readonly FlowLayoutPanel bar;
        internal Connect connect;
        string externalJs;
        string lastSiteUrl = SITE;
        int pendingStep;
        internal bool player, hasNext, hasPrev;
        bool fullscreen;
        FormWindowState prevState;

        public MainForm()
        {
            Text = "PonyFlix";
            BackColor = BG;
            Size = new Size(1280, 800);
            MinimumSize = new Size(640, 420);
            StartPosition = FormStartPosition.CenterScreen;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            // Barra do episódio no site externo: Voltar · Anterior · Play/Pausa · Próximo.
            bar = new FlowLayoutPanel();
            bar.Dock = DockStyle.Top;
            bar.AutoSize = true;
            bar.BackColor = PANEL;
            bar.Padding = new Padding(8, 6, 8, 6);
            bar.Visible = false;
            bar.Controls.Add(BarButton("◀  Voltar", delegate { BackToApp(); }));
            bar.Controls.Add(BarButton("◀  Anterior", delegate { GoStep(-1); }));
            bar.Controls.Add(BarButton("⏯  Play/Pausa", delegate { PlayPause(); }));
            bar.Controls.Add(BarButton("Próximo  ▶", delegate { GoStep(1); }));

            web = new WebView2();
            web.Dock = DockStyle.Fill;
            web.DefaultBackgroundColor = BG;
            Controls.Add(bar);
            Controls.Add(web);
            web.BringToFront();

            byte[] ext = Program.Res("external.js");
            if (ext != null) externalJs = Encoding.UTF8.GetString(ext);

            Load += async (s, e) =>
            {
                try
                {
                    CoreWebView2Environment env = await CoreWebView2Environment.CreateAsync(null, Path.Combine(Program.Dir, "data"));
                    await web.EnsureCoreWebView2Async(env);
                }
                catch (Exception ex)
                {
                    MessageBox.Show("O PonyFlix precisa do WebView2 da Microsoft (já vem no Windows 11 e com o Edge).\n\n" + ex.Message,
                        "PonyFlix", MessageBoxButtons.OK, MessageBoxIcon.Error);
                    Close();
                    return;
                }
                CoreWebView2 cw = web.CoreWebView2;
                // "wv" faz o site agir como no app Android: episódio externo abre aqui
                // mesmo e, ao voltar, reabre a lista de episódios.
                cw.Settings.UserAgent = cw.Settings.UserAgent + " PonyFlixWin wv";
                cw.Settings.IsStatusBarEnabled = false;
                cw.AddHostObjectToScript("pony", new Bridge(this));
                await cw.AddScriptToExecuteOnDocumentCreatedAsync(BridgeJs);
                cw.NewWindowRequested += (o, a) => { a.Handled = true; };      // popups de anúncio
                cw.ContainsFullScreenElementChanged += (o, a) => SetFullscreen(cw.ContainsFullScreenElement);
                cw.NavigationStarting += (o, a) => { player = false; };
                cw.SourceChanged += (o, a) => OnUrl();
                cw.NavigationCompleted += (o, a) => OnLoaded();
                cw.Navigate(SITE);

                connect = new Connect();
                connect.OnDevices = names => Ui(() => Js("window.__ponyDevices && window.__ponyDevices(" + Json(names) + ")"));
                connect.OnCommand = (cmd, raw) => Ui(() => OnRemoteCommand(cmd, raw));
                connect.OnSent = (ok, name) => Ui(() => Js("window.__ponySent && window.__ponySent(" + (ok ? "true" : "false") + ", " + Json(name) + ")"));
                connect.Start();
            };
            FormClosing += (s, e) => { if (connect != null) connect.Stop(); };
        }

        Button BarButton(string text, EventHandler click)
        {
            Button b = new Button();
            b.Text = text;
            b.AutoSize = true;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderColor = PINK;
            b.FlatAppearance.MouseOverBackColor = PINK;
            b.BackColor = Color.FromArgb(25, 13, 43);
            b.ForeColor = Color.White;
            b.Font = new Font("Segoe UI", 11f, FontStyle.Bold);
            b.Padding = new Padding(10, 2, 10, 2);
            b.Margin = new Padding(4);
            b.Cursor = Cursors.Hand;
            b.Click += click;
            return b;
        }

        void Ui(Action a)
        {
            if (IsDisposed) return;
            try { BeginInvoke(a); } catch { }
        }

        void Js(string code)
        {
            if (web.CoreWebView2 != null) web.CoreWebView2.ExecuteScriptAsync(code);
        }

        static string Json(object o) { return new JavaScriptSerializer().Serialize(o); }

        bool IsExternal()
        {
            Uri u = web.Source;
            return u != null && !u.ToString().StartsWith(SITE);
        }

        void OnUrl()
        {
            bool ext = IsExternal();
            if (!ext && web.Source != null) lastSiteUrl = web.Source.GetLeftPart(UriPartial.Path);
            bar.Visible = ext && !fullscreen;
        }

        // Página carregada: no episódio externo injeta o controle do vídeo (o mesmo
        // do Android); de volta ao PonyFlix, pede o próximo/anterior se foi o caso.
        async void OnLoaded()
        {
            if (IsExternal())
            {
                if (externalJs != null) Js(externalJs);
                return;
            }
            if (pendingStep == 0) return;
            string r = await web.CoreWebView2.ExecuteScriptAsync(
                "window.__ponyNext ? window.__ponyNext(" + pendingStep + ") : null");
            if (r == "true") pendingStep = 0;
        }

        // Volta pra página do PonyFlix; o site reabre a lista de episódios.
        void BackToApp()
        {
            if (web.CoreWebView2 != null) web.CoreWebView2.Navigate(lastSiteUrl);
        }

        void GoStep(int step)
        {
            if (step < 0 ? !hasPrev : !hasNext) { BackToApp(); return; }
            pendingStep = step;
            BackToApp();
        }

        void PlayPause()
        {
            if (player) Js("window.__pony && window.__pony.toggle()");
        }

        // Comando de outro app PonyFlix da mesma rede (Connect).
        void OnRemoteCommand(Dictionary<string, object> cmd, string raw)
        {
            object v;
            string t = cmd.TryGetValue("t", out v) ? v as string : null;
            // Trackpad do celular: mexe o mouse de verdade do PC.
            if (t == "mouse")
            {
                mx += Num(cmd, "dx") * 1.6;
                my += Num(cmd, "dy") * 1.6;
                int ix = (int)mx, iy = (int)my;
                mx -= ix; my -= iy;
                Point p = Cursor.Position;
                Cursor.Position = new Point(p.X + ix, p.Y + iy);
                return;
            }
            if (t == "click") { mouse_event(0x0002 | 0x0004, 0, 0, 0, UIntPtr.Zero); return; }
            if (t == "scroll") { mouse_event(0x0800, 0, 0, (uint)(int)(-Num(cmd, "dy") * 4), UIntPtr.Zero); return; }
            if (t == "mouseoff") return;
            if (t == "open")
            {
                string page = cmd.TryGetValue("page", out v) ? v as string : null;
                if (string.IsNullOrEmpty(page)) page = "/";
                if (!page.StartsWith("/")) page = "/" + page;
                if (fullscreen) SetFullscreen(false);
                if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
                Activate();
                web.CoreWebView2.Navigate(SITE + page + "?pony=" + Uri.EscapeDataString(raw));
                return;
            }
            if (IsExternal())
            {
                if (t == "toggle") PlayPause();
                else if (t == "next") GoStep(1);
                else if (t == "prev") GoStep(-1);
            }
            else if (t != null)
            {
                Js("window.__ponyRemote && window.__ponyRemote(" + Json(t) + ")");
            }
        }

        double mx, my;   // sobra fracionária do movimento

        static double Num(Dictionary<string, object> cmd, string key)
        {
            object v;
            try { return cmd.TryGetValue(key, out v) && v != null ? Convert.ToDouble(v) : 0; } catch { return 0; }
        }

        [DllImport("user32.dll")]
        static extern void mouse_event(uint flags, int dx, int dy, uint data, UIntPtr extra);

        // Tela cheia: vídeo pedindo (requestFullscreen) ou F11.
        void SetFullscreen(bool on)
        {
            if (on == fullscreen) return;
            fullscreen = on;
            if (on)
            {
                prevState = WindowState;
                FormBorderStyle = FormBorderStyle.None;
                WindowState = FormWindowState.Normal;
                WindowState = FormWindowState.Maximized;
            }
            else
            {
                FormBorderStyle = FormBorderStyle.Sizable;
                WindowState = prevState;
            }
            bar.Visible = IsExternal() && !on;
        }

        protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
        {
            if (keyData == Keys.F11) { SetFullscreen(!fullscreen); return true; }
            return base.ProcessCmdKey(ref msg, keyData);
        }
    }

    // Chamado pelo site (window.PonyApp → chrome.webview.hostObjects.sync.pony), na thread de UI.
    [ComVisible(true)]
    [ClassInterface(ClassInterfaceType.AutoDual)]
    public class Bridge
    {
        readonly MainForm f;
        internal Bridge(MainForm f) { this.f = f; }
        public void SetHasNext(bool v) { f.hasNext = v; }
        public void SetHasPrev(bool v) { f.hasPrev = v; }
        public void SetPlayer(bool v) { f.player = v; }
        public void ConnectScan() { if (f.connect != null) f.connect.Scan(); }
        public void ConnectStop() { if (f.connect != null) f.connect.StopScan(); }
        public bool ConnectTo(string name) { return f.connect != null && f.connect.Choose(name); }
        public string ConnectTarget() { return f.connect != null ? f.connect.Target : ""; }
        public void ConnectSend(string json) { if (f.connect != null) f.connect.Send(json); }
        public void ConnectOff() { if (f.connect != null) f.connect.Disconnect(); }
    }

    // Connect: igual ao app Android. Anuncia este PC na rede (mDNS, _ponyflix._tcp),
    // recebe uma linha JSON por conexão TCP e responde "ok"; procura os outros apps.
    class Connect
    {
        public Action<List<string>> OnDevices;
        public Action<Dictionary<string, object>, string> OnCommand;
        public Action<bool, string> OnSent;

        TcpListener server;
        string myName;
        readonly Dictionary<string, IPEndPoint> found = new Dictionary<string, IPEndPoint>();
        System.Threading.Timer scanTimer;
        volatile string targetName = "";
        volatile IPEndPoint target;
        readonly BlockingCollection<string> outbox = new BlockingCollection<string>();

        public string Target { get { return targetName; } }

        public void Start()
        {
            server = new TcpListener(IPAddress.Any, 0);
            server.Start();
            int port = ((IPEndPoint)server.LocalEndpoint).Port;
            Thread t = new Thread(Serve);
            t.IsBackground = true;
            t.Start();
            myName = Environment.GetEnvironmentVariable("PONYFLIX_NAME");
            if (string.IsNullOrEmpty(myName)) myName = "PC " + Environment.MachineName;
            try { Mdns.Register(myName, port); } catch { }
            Thread w = new Thread(() => { foreach (string j in outbox.GetConsumingEnumerable()) SendNow(j); });
            w.IsBackground = true;
            w.Start();
        }

        public void Stop()
        {
            StopScan();
            try { Mdns.Unregister(); } catch { }
            try { server.Stop(); } catch { }
        }

        void Serve()
        {
            while (true)
            {
                TcpClient c;
                try { c = server.AcceptTcpClient(); } catch { return; }
                try
                {
                    using (c)
                    {
                        c.ReceiveTimeout = 5000;
                        NetworkStream st = c.GetStream();
                        string line = new StreamReader(st, new UTF8Encoding(false)).ReadLine();
                        byte[] ok = Encoding.UTF8.GetBytes("ok\n");
                        st.Write(ok, 0, ok.Length);
                        st.Flush();
                        if (line == null) continue;
                        Dictionary<string, object> cmd = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(line);
                        if (cmd != null && OnCommand != null) OnCommand(cmd, line);
                    }
                }
                catch { }
            }
        }

        public void Scan()
        {
            StopScan();
            lock (found) found.Clear();
            Publish();
            Mdns.Browse((name, ep) =>
            {
                if (name == myName) return;                                  // eu mesmo
                lock (found) found[name] = ep;
                Publish();
            });
            scanTimer = new System.Threading.Timer(_ => StopScan(), null, 30000, Timeout.Infinite);
        }

        public void StopScan()
        {
            if (scanTimer != null) { scanTimer.Dispose(); scanTimer = null; }
            Mdns.StopBrowse();
        }

        void Publish()
        {
            List<string> names;
            lock (found) names = new List<string>(found.Keys);
            if (OnDevices != null) OnDevices(names);
        }

        public bool Choose(string name)
        {
            IPEndPoint ep;
            lock (found) { if (!found.TryGetValue(name, out ep)) return false; }
            targetName = name;
            target = ep;
            StopScan();
            return true;
        }

        public void Disconnect() { targetName = ""; target = null; }

        // Um envio por vez, em ordem (mover → clicar).
        public void Send(string json) { outbox.Add(json); }

        void SendNow(string json)
        {
            IPEndPoint ep = target;
            string name = targetName;
            {
                bool ok = false;
                if (ep != null)
                {
                    try
                    {
                        using (TcpClient c = new TcpClient())
                        {
                            IAsyncResult ar = c.BeginConnect(ep.Address, ep.Port, null, null);
                            if (ar.AsyncWaitHandle.WaitOne(3000) && c.Connected)
                            {
                                c.EndConnect(ar);
                                c.ReceiveTimeout = 3000;
                                NetworkStream st = c.GetStream();
                                byte[] b = Encoding.UTF8.GetBytes(json.Replace("\n", " ") + "\n");
                                st.Write(b, 0, b.Length);
                                ok = new StreamReader(st, Encoding.UTF8).ReadLine() == "ok";
                            }
                        }
                    }
                    catch { }
                }
                if (OnSent != null) OnSent(ok, name);
            }
        }
    }

    // mDNS/DNS-SD pela API do Windows (dnsapi.dll, Windows 10 1809+).
    static class Mdns
    {
        const string TYPE = "_ponyflix._tcp.local";

        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        delegate void InstanceCallback(uint status, IntPtr ctx, IntPtr instance);
        [UnmanagedFunctionPointer(CallingConvention.StdCall)]
        delegate void BrowseCallback(uint status, IntPtr ctx, IntPtr records);

        [StructLayout(LayoutKind.Sequential)]
        struct RegisterRequest
        {
            public uint Version, InterfaceIndex;
            public IntPtr Instance, Callback, Context, Credentials;
            public int UnicastEnabled;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct QueryRequest   // serve pra browse e resolve (mesmo formato)
        {
            public uint Version, InterfaceIndex;
            public IntPtr QueryName, Callback, Context;
        }

        [DllImport("dnsapi.dll", CharSet = CharSet.Unicode)]
        static extern IntPtr DnsServiceConstructInstance(string name, string host, ref uint ip4, IntPtr ip6,
            ushort port, ushort priority, ushort weight, uint props, IntPtr keys, IntPtr values);
        [DllImport("dnsapi.dll")] static extern void DnsServiceFreeInstance(IntPtr instance);
        [DllImport("dnsapi.dll")] static extern uint DnsServiceRegister(IntPtr request, IntPtr cancel);
        [DllImport("dnsapi.dll")] static extern uint DnsServiceDeRegister(IntPtr request, IntPtr cancel);
        [DllImport("dnsapi.dll")] static extern uint DnsServiceBrowse(IntPtr request, IntPtr cancel);
        [DllImport("dnsapi.dll")] static extern uint DnsServiceBrowseCancel(IntPtr cancel);
        [DllImport("dnsapi.dll")] static extern uint DnsServiceResolve(IntPtr request, IntPtr cancel);
        [DllImport("dnsapi.dll")] static extern void DnsRecordListFree(IntPtr records, int freeType);

        // Callbacks nativos não podem ser coletados enquanto o Windows pode chamá-los.
        static readonly List<object> keep = new List<object>();
        static IntPtr regRequest, browseCancel;

        static IntPtr Alloc<T>(T s)
        {
            IntPtr p = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(T)));
            Marshal.StructureToPtr(s, p, false);
            return p;
        }

        static IntPtr NewCancel()
        {
            IntPtr p = Marshal.AllocHGlobal(IntPtr.Size);
            Marshal.WriteIntPtr(p, IntPtr.Zero);
            return p;
        }

        public static void Register(string name, int port)
        {
            uint ip = LocalIp4();
            InstanceCallback cb = (st, ctx, inst) => { if (inst != IntPtr.Zero) DnsServiceFreeInstance(inst); };
            keep.Add(cb);
            RegisterRequest r = new RegisterRequest();
            r.Version = 1;
            r.Instance = DnsServiceConstructInstance(name + "." + TYPE, Environment.MachineName + ".local",
                ref ip, IntPtr.Zero, (ushort)port, 0, 0, 0, IntPtr.Zero, IntPtr.Zero);
            r.Callback = Marshal.GetFunctionPointerForDelegate(cb);
            regRequest = Alloc(r);
            DnsServiceRegister(regRequest, IntPtr.Zero);
        }

        public static void Unregister()
        {
            if (regRequest == IntPtr.Zero) return;
            DnsServiceDeRegister(regRequest, IntPtr.Zero);
            regRequest = IntPtr.Zero;
            Thread.Sleep(300);   // dá tempo de avisar a rede antes de fechar
        }

        public static void Browse(Action<string, IPEndPoint> onFound)
        {
            StopBrowse();
            BrowseCallback cb = (st, ctx, rec) =>
            {
                try
                {
                    int ps = IntPtr.Size;
                    // DNS_RECORD: pNext, pName, wType, ..., Data (PTR → nome da instância)
                    for (IntPtr p = rec; p != IntPtr.Zero; p = Marshal.ReadIntPtr(p))
                    {
                        if ((ushort)Marshal.ReadInt16(p, 2 * ps) != 12) continue;       // só PTR
                        string inst = Marshal.PtrToStringUni(Marshal.ReadIntPtr(p, 2 * ps + 16));
                        if (inst != null) Resolve(inst, onFound);
                    }
                }
                catch { }
                if (rec != IntPtr.Zero) DnsRecordListFree(rec, 1);
            };
            lock (keep) keep.Add(cb);
            QueryRequest r = new QueryRequest();
            r.Version = 1;
            r.QueryName = Marshal.StringToHGlobalUni(TYPE);
            r.Callback = Marshal.GetFunctionPointerForDelegate(cb);
            browseCancel = NewCancel();
            DnsServiceBrowse(Alloc(r), browseCancel);
        }

        public static void StopBrowse()
        {
            if (browseCancel == IntPtr.Zero) return;
            DnsServiceBrowseCancel(browseCancel);
            browseCancel = IntPtr.Zero;
        }

        static void Resolve(string inst, Action<string, IPEndPoint> onFound)
        {
            InstanceCallback cb = null;
            cb = (st, ctx, pi) =>
            {
                try
                {
                    if (st == 0 && pi != IntPtr.Zero)
                    {
                        // DNS_SERVICE_INSTANCE: nome, host, *ip4, *ip6, porta, ...
                        int ps = IntPtr.Size;
                        IntPtr ip4 = Marshal.ReadIntPtr(pi, 2 * ps);
                        ushort port = (ushort)Marshal.ReadInt16(pi, 4 * ps);
                        if (ip4 != IntPtr.Zero)
                        {
                            IPAddress addr = new IPAddress(BitConverter.GetBytes(Marshal.ReadInt32(ip4)));
                            onFound(ShortName(inst), new IPEndPoint(addr, port));
                        }
                    }
                }
                catch { }
                if (pi != IntPtr.Zero) DnsServiceFreeInstance(pi);
                lock (keep) keep.Remove(cb);
            };
            lock (keep) keep.Add(cb);
            QueryRequest r = new QueryRequest();
            r.Version = 1;
            r.QueryName = Marshal.StringToHGlobalUni(inst);
            r.Callback = Marshal.GetFunctionPointerForDelegate(cb);
            DnsServiceResolve(Alloc(r), NewCancel());
        }

        // "Projetor\032Sala._ponyflix._tcp.local" → "Projetor Sala"
        static string ShortName(string inst)
        {
            int k = inst.IndexOf("._ponyflix", StringComparison.OrdinalIgnoreCase);
            string n = k > 0 ? inst.Substring(0, k) : inst;
            n = Regex.Replace(n, @"\\(\d{3})", m => ((char)int.Parse(m.Groups[1].Value)).ToString());
            return Regex.Replace(n, @"\\(.)", "$1");
        }

        // IPv4 da rede local (interface ativa com gateway), na ordem de rede.
        static uint LocalIp4()
        {
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                IPInterfaceProperties props = ni.GetIPProperties();
                bool gw = false;
                foreach (GatewayIPAddressInformation g in props.GatewayAddresses)
                    if (g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any)) gw = true;
                if (!gw) continue;
                foreach (UnicastIPAddressInformation a in props.UnicastAddresses)
                    if (a.Address.AddressFamily == AddressFamily.InterNetwork)
                        return BitConverter.ToUInt32(a.Address.GetAddressBytes(), 0);
            }
            return 0;
        }
    }
}
