/*
 * PonyFlix Web — versão leve estática
 * By: ScaryHollow
 *
 * Dados: MLP em episodios.js; animes/séries em data/cat/<LETRA>.js + data/ep/*.js
 *   (carregados por <script>, então funciona abrindo o index.html direto / file://)
 *   { "Titulo": { "Temporada N": { "Ep": "url" } } }  — links embed tocam no player, o resto abre no site
 * Capas: assets/covers/<slug>.webp (título)  e  assets/tN.png (temporada)
 * Progresso: localStorage
 */

const $  = (sel) => document.querySelector(sel);
const el = (tag, cls) => { const e = document.createElement(tag); if (cls) e.className = cls; return e; };

const PROGRESS_KEY = "ponyflix_progress";

let DATA = {};
let catalogByTitle = new Map();   // títulos das letras já carregadas
const episodeCache = {};
let progress = loadProgress();

// estado de navegação
const state = { title: null, season: null };
// contexto do player
let playerCtx = null;
// home: itens atuais + letra do alfabeto selecionada
let homeItems = [];
let activeLetter = null;
// config opcional da página (definida em window.APP_CONFIG antes deste script)
const CONFIG = window.APP_CONFIG || {};

// ── Progresso ──────────────────────────────────────────
function loadProgress() {
  try { return JSON.parse(localStorage.getItem(PROGRESS_KEY)) || {}; }
  catch { return {}; }
}
function saveProgress() {
  try { localStorage.setItem(PROGRESS_KEY, JSON.stringify(progress)); }
  catch (e) { console.warn("saveProgress", e); }
}
function markWatched(title, season, epNum) {
  progress[title] = progress[title] || {};
  progress[title][season] = progress[title][season] || {};
  progress[title][season].episodio = epNum;
  saveProgress();
}

// ── Helpers de capa ────────────────────────────────────
function slug(name) {
  return name.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "")
             .replace(/[^a-z0-9]+/g, "_").replace(/^_+|_+$/g, "");
}
function titleCover(title) { return `assets/covers/${slug(title)}.webp`; }
function seasonCover(season) {
  const num = season.trim().split(/\s+/).pop();
  return /^\d+$/.test(num) ? `assets/t${num}.png` : null;
}

// ── Catálogo ───────────────────────────────────────────
// MLP (episodios.js) usa DATA local; animes/séries carregam o catálogo por letra
// (data/cat/<LETRA>.js, só a letra aberta) e os episódios em data/ep/.
// Nada é buscado no servidor dos vídeos: busca, letras e capas são locais.
// Carrega um .js de dados uma vez (script tag funciona em http:// e file://).
const scriptLoads = {};
function loadScript(src) {
  return scriptLoads[src] || (scriptLoads[src] = new Promise((ok, fail) => {
    const sc = document.createElement("script");
    sc.src = src;
    sc.onload = ok;
    sc.onerror = () => { delete scriptLoads[src]; fail(new Error("falha ao carregar " + src)); };
    document.head.appendChild(sc);
  }));
}

// ── Catálogo por letra ──
let CAT_COUNTS = {};              // { "A": 121, ... } letras com títulos nesta categoria
let FEATURED = [];                // títulos da tela inicial (data/cat/featured.js)
const letterLoads = {};
function letterFile(L) { return `data/cat/${L === "#" ? "num" : L}.js`; }
function inCategory(t) { return !CONFIG.cat || (CONFIG.cat === "anime" ? t.anime : !t.anime); }
function ensureLetter(L) {
  return letterLoads[L] || (letterLoads[L] = loadScript(letterFile(L)).then(() => {
    const list = ((window.PONYFLIX_CAT || {})[L] || []).filter(inCategory);
    for (const t of list) catalogByTitle.set(t.name, t);
    return list;
  }).catch((e) => { delete letterLoads[L]; throw e; }));
}
const ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#";
function catalogLetters() { return [...ALPHABET].filter((L) => CAT_COUNTS[L] > 0); }
// Busca precisa de tudo: carrega todas as letras (só na 1ª busca).
async function ensureAllLetters() {
  const lists = await Promise.all(catalogLetters().map(ensureLetter));
  return lists.flat();
}
function toItem(t) { return { name: t.name, tmdb: t.tmdb, poster: t.poster }; }

function seasonsOf(title) {
  const cached = episodeCache[title];
  if (cached) return cached[audioPref(title)] || Object.values(cached)[0];
  return DATA[title];
}

async function openTitle(item) {
  if (CONFIG.catalog) {
    let meta = catalogByTitle.get(item.name);
    if (!episodeCache[item.name]) {
      showView(msgEl("Carregando…"));
      try {
        if (!meta) { await ensureLetter(firstLetter(item.name)); meta = catalogByTitle.get(item.name); }
        if (!meta) throw new Error("título não está no catálogo");
        await loadScript(meta.file);
        const chunk = (window.PONYFLIX_EP || {})[meta.file] || {};
        const data = chunk[meta.key];
        if (!data) throw new Error("título sem episódios");
        episodeCache[meta.name] = data;
      } catch (e) {
        console.error("[episodios]", e);
        showView(msgEl("Erro ao carregar episódios."));
        return;
      }
    }
    return goSeasons(item.name);
  }
  if (seasonsOf(item.name)) goSeasons(item.name);
}

// Legendado/Dublado do título (só animes/séries do catálogo têm áudio).
function audioLabelsOf(title) {
  const cached = episodeCache[title];
  return cached ? Object.keys(cached) : [];
}

// ── Favoritos (localStorage, separado por página via CONFIG.favKey) ──
function favKey() { return CONFIG.favKey || "favs"; }
function loadFavs() { try { return JSON.parse(localStorage.getItem(favKey())) || []; } catch { return []; } }
function saveFavs(f) { try { localStorage.setItem(favKey(), JSON.stringify(f)); } catch {} }
function isFav(name) { return loadFavs().some((x) => x.name === name); }
function toggleFav(item) {
  const f = loadFavs();
  saveFavs(f.some((x) => x.name === item.name)
    ? f.filter((x) => x.name !== item.name) : f.concat([item]));
}

// Pôster do catálogo (TMDB), se o título já está carregado.
function posterOf(title) {
  const meta = catalogByTitle.get(title);
  return (meta && meta.poster) || null;
}

// ── Componente card ────────────────────────────────────
// Pôster do TMDB no tamanho do card: w185 (~17 KB) ou w342 em telas maiores,
// em vez do w500 (~90 KB). Outras imagens ficam como estão.
const TMDB_IMG = /^(https?:\/\/image\.tmdb\.org\/t\/p\/)w\d+(\/.*)$/;
function setPosterSrc(img, src) {
  const m = String(src).match(TMDB_IMG);
  if (!m) { img.src = src; return; }
  img.sizes = "(min-width: 1280px) 20vw, (min-width: 960px) 25vw, (min-width: 640px) 33vw, 50vw";
  img.srcset = `${m[1]}w185${m[2]} 185w, ${m[1]}w342${m[2]} 342w`;
  img.src = `${m[1]}w185${m[2]}`;
}

function makeCard(coverSrc, label, badge, onClick) {
  const card = el("div", "card");
  card.tabIndex = 0; card.setAttribute("role", "button");
  card.addEventListener("click", onClick);

  if (coverSrc) {
    const img = el("img");
    img.loading = "lazy";
    img.decoding = "async";
    img.alt = label;
    setPosterSrc(img, coverSrc);
    img.onerror = () => { img.remove(); addFallback(card, label); };
    card.appendChild(img);
  } else {
    addFallback(card, label);
  }

  const shade = el("div", "shade"); card.appendChild(shade);
  const lbl = el("div", "label"); lbl.textContent = label; card.appendChild(lbl);
  if (badge) { const b = el("div", "badge"); b.textContent = badge; card.appendChild(b); }
  return card;
}
function addFallback(card, label) {
  const fb = el("div", "fallback");
  fb.textContent = (label[0] || "?").toUpperCase();
  card.appendChild(fb);
}

// ── Telas ──────────────────────────────────────────────
function showView(node) {
  const view = $("#view");
  view.innerHTML = "";
  view.appendChild(node);
  view.scrollTop = 0;
  // reinicia animação
  view.style.animation = "none"; view.offsetHeight; view.style.animation = "";
}

function goTitles() {
  state.title = null; state.season = null;
  setHeader(CONFIG.homeTitle || "PONYFLIX", false, CONFIG.search);
  if (CONFIG.search) setupHeaderSearch();
  renderHome();
}

// Títulos da lista local (MLP), em ordem alfabética.
function dataItems() {
  return Object.keys(DATA)
    .sort((a, b) => a.localeCompare(b, "pt-BR"))
    .map((name) => ({ name }));
}

// Home = favoritos; sem favoritos, os destaques (a lista de antes) ou a lista local.
// As letras carregam o catálogo só quando clicadas.
function renderHome() {
  const favs = CONFIG.catalog ? loadFavs() : loadFavs().filter((f) => DATA[f.name]);
  homeItems = favs.length ? favs : (CONFIG.catalog ? FEATURED.map(toItem) : dataItems());
  if (CONFIG.catalog && !homeItems.length && !activeLetter) activeLetter = catalogLetters()[0] || null;
  drawHome();
}

// Desenha a home: alfabeto + (favoritos/lista) OU (títulos da letra escolhida).
let drawSeq = 0;
function drawHome() {
  const seq = ++drawSeq;
  const wrap = el("div", "home");
  if (CONFIG.search) wrap.appendChild(buildAlphabet());
  const body = el("div", "home-body");
  wrap.appendChild(body);
  showView(wrap);
  if (!activeLetter) { body.appendChild(buildTitleGrid(homeItems, !loadFavs().length)); return; }
  if (!CONFIG.catalog) {
    body.appendChild(buildTitleGrid(dataItems().filter((it) => firstLetter(it.name) === activeLetter)));
    return;
  }
  body.appendChild(msgEl("Carregando…"));
  ensureLetter(activeLetter).then((list) => {
    if (seq !== drawSeq) return;            // usuário já clicou em outra letra
    body.innerHTML = "";
    body.appendChild(buildTitleGrid(list.map(toItem)));
  }).catch((e) => {
    console.error("[letra]", e);
    if (seq !== drawSeq) return;
    body.innerHTML = "";
    body.appendChild(msgEl("Erro ao carregar a letra. Tente de novo."));
  });
}

// Primeira letra do título (sem acento); não-letra vira "#".
function firstLetter(name) {
  const c = (slug(name) || "")[0] || "";
  return /[a-z]/.test(c) ? c.toUpperCase() : "#";
}

// Barra A-Z abaixo da busca; letra sem títulos na lista fica desabilitada.
function buildAlphabet() {
  const bar = el("div", "alpha");
  const avail = new Set(CONFIG.catalog ? catalogLetters() : dataItems().map((it) => firstLetter(it.name)));
  // Catálogo: "★ Favoritos" (se houver) ou "Início" (destaques); lista local: "Todos".
  const all = el("button", "alpha-btn alpha-all" + (activeLetter ? "" : " active"));
  all.textContent = !CONFIG.catalog ? "Todos" : (loadFavs().length ? "★ Favoritos" : "Início");
  all.addEventListener("click", () => { activeLetter = null; renderHome(); });
  bar.appendChild(all);
  for (const L of ALPHABET) {
    const b = el("button", "alpha-btn");
    b.textContent = L;
    if (!avail.has(L)) { b.disabled = true; bar.appendChild(b); continue; }
    if (activeLetter === L) b.classList.add("active");
    b.addEventListener("click", () => {
      if (CONFIG.catalog && activeLetter === L) return;   // no catálogo a letra fica marcada
      activeLetter = activeLetter === L ? null : L;
      if (!activeLetter) renderHome(); else drawHome();
    });
    bar.appendChild(b);
  }
  return bar;
}

// Monta a grade de cards a partir de uma lista { name, tmdb, poster }.
// Monta aos poucos: GRID_BATCH cards agora, o resto conforme rola a tela.
const GRID_BATCH = 36;
function buildTitleGrid(items, isDefaults) {
  const grid = el("div", "grid");
  if (!items.length) { grid.appendChild(msgEl("Nada por aqui.")); return grid; }
  let next = 0;
  const addCard = (it) => {
    const prog = progress[it.name];
    const last = prog && Object.keys(prog).length ? Object.keys(prog).slice(-1)[0] : null;
    const cover = it.poster || (CONFIG.autoCovers ? posterOf(it.name) : titleCover(it.name));
    const card = makeCard(cover, it.name, last ? "▸ " + last : null, () => openTitle(it));
    card.dataset.q = slug(it.name);
    if (CONFIG.favKey) addStar(card, it, isDefaults);
    grid.appendChild(card);
  };
  const more = () => {
    const end = Math.min(items.length, next + GRID_BATCH);
    for (; next < end; next++) addCard(items[next]);
  };
  more();
  if (next < items.length) {
    if (!("IntersectionObserver" in window)) { while (next < items.length) more(); return grid; }
    const sentinel = el("div", "grid-sentinel");
    const io = new IntersectionObserver((entries) => {
      if (!entries.some((e) => e.isIntersecting)) return;
      more();
      if (next >= items.length) { io.disconnect(); sentinel.remove(); }
      else grid.appendChild(sentinel);              // mantém o sentinela no fim
    }, { rootMargin: "800px 0px" });
    grid.appendChild(sentinel);
    io.observe(sentinel);
  }
  return grid;
}

function msgEl(text) { const d = el("div", "empty-msg"); d.textContent = text; return d; }

// Estrela de favoritar/desfavoritar no canto do card.
function addStar(card, item, rerenderOnRemove) {
  const star = el("button", "fav-star");
  star.tabIndex = -1;
  const upd = () => {
    const on = isFav(item.name);
    star.textContent = on ? "★" : "☆";
    star.classList.toggle("on", on);
    star.setAttribute("aria-label", on ? "Remover dos favoritos" : "Adicionar aos favoritos");
  };
  upd();
  star.addEventListener("click", (e) => {
    e.stopPropagation();
    toggleFav({ name: item.name, tmdb: item.tmdb, poster: item.poster });
    upd();
  });
  card.appendChild(star);
}

// Busca por texto na lista salva (local, instantânea); vazio volta pra home.
function setupHeaderSearch() {
  const input = $("#headerSearch");
  if (!input) return;
  input.value = "";
  let seq = 0;
  input.oninput = async () => {
    const my = ++seq;
    activeLetter = null;   // busca por texto zera o filtro de letra
    const q = slug(input.value.trim());
    if (!q) return renderHome();
    let pool;
    if (CONFIG.catalog) {
      if (catalogLetters().some((L) => !letterLoads[L])) showView(msgEl("Carregando catálogo…"));
      try { pool = (await ensureAllLetters()).map(toItem); }
      catch (e) { console.error("[busca]", e); if (my === seq) showView(msgEl("Erro ao carregar o catálogo.")); return; }
    } else {
      pool = dataItems();
    }
    if (my !== seq) return;               // chegou outra tecla no meio
    const found = pool.filter((it) => slug(it.name).includes(q));
    const MAX = 120;                       // limita a grade para não travar
    const grid = buildTitleGrid(found.slice(0, MAX));
    if (found.length > MAX) grid.appendChild(msgEl(`Mostrando ${MAX} de ${found.length}. Digite mais para refinar.`));
    showView(found.length ? grid : msgEl("Nada encontrado."));
  };
}

// Botões Legendado/Dublado (só quando o título tem os dois). onPick roda após trocar.
function buildAudioPicker(title, onPick) {
  const labels = audioLabelsOf(title);
  if (labels.length < 2) return null;
  const box = el("div", "audio-sel header-audio");
  box.id = "headerAudio";
  const cur = audioPref(title);
  for (const label of labels) {
    const b = el("button", "audio-btn" + (label === cur ? " active" : ""));
    b.textContent = label;
    b.addEventListener("click", () => {
      if (label === cur) return;
      setAudioPref(title, label);
      onPick();
    });
    box.appendChild(b);
  }
  return box;
}

function goSeasons(title) {
  state.title = title; state.season = null;
  setHeader(title.toUpperCase(), true);
  const seasons = seasonsOf(title) || {};
  // Legendado/Dublado no cabeçalho, na linha do título.
  setHeaderAudio(buildAudioPicker(title, () => goSeasons(title)));
  const wrap = el("div", "home");
  const grid = el("div", "grid");
  wrap.appendChild(grid);
  for (const season of Object.keys(seasons)) {
    const ep = progress[title]?.[season]?.episodio;
    // MLP usa a arte tN.png; animes reaproveitam o pôster da série em cada temporada.
    const cover = CONFIG.seasonCovers ? seasonCover(season)
                : CONFIG.autoCovers ? posterOf(title) : null;
    const card = makeCard(cover, season, ep ? "▸ ep." + ep : null, () => goEpisodes(title, season));
    grid.appendChild(card);
  }
  showView(wrap);
}

function goEpisodes(title, season) {
  state.season = season;
  setHeader(season.toUpperCase(), true);
  const eps = Object.entries(seasonsOf(title)?.[season] || {}); // [ [name, url], ... ]
  const lastEp = progress[title]?.[season]?.episodio;

  const list = el("div", "ep-list");
  // Mesmo seletor das temporadas; se a temporada não existe no outro áudio, volta pra elas.
  setHeaderAudio(buildAudioPicker(title, () =>
    (seasonsOf(title) || {})[season] ? goEpisodes(title, season) : goSeasons(title)));
  eps.forEach(([name, url], idx) => {
    const num = idx + 1;
    const isCurrent = lastEp === num;
    const row = el("div", "ep-row" + (isCurrent ? " current" : ""));
    row.tabIndex = 0; row.setAttribute("role", "button");
    row.addEventListener("click", () => openPlayer(title, season, eps, idx));

    const n = el("div", "ep-num"); n.textContent = String(num).padStart(2, "0");
    const info = el("div", "ep-info");
    const nm = el("div", "ep-name"); nm.textContent = name; info.appendChild(nm);
    const bar = el("div", "ep-bar"); const fill = el("i");
    fill.style.width = isCurrent ? "100%" : "0";
    bar.appendChild(fill); info.appendChild(bar);
    const play = el("div", "ep-play");
    play.textContent = (isCurrent ? "▶ Continuar" : "▶") + (isEmbed(url) ? "" : " ↗");

    row.append(n, info, play);
    list.appendChild(row);
  });
  showView(list);
}

// ── Episódios externos (sites que não deixam ser embutidos) ──
// pony.tube (/embed/) toca no player; animes/séries abrem no player do site de origem.
function isEmbed(url) {
  return /\/embed\//.test(url)
      || /^https?:\/\/streamable\.com\/e\//.test(url)
      || /^https?:\/\/ok\.ru\/videoembed\//.test(url)
      || /^https?:\/\/[^/]+\/e\/\?/.test(url);
}
// Áudio escolhido (salvo por título); padrão = o primeiro (Legendado).
function audioPref(title) {
  const labels = audioLabelsOf(title);
  let saved = audioMem[title] || null;
  try { saved = saved || localStorage.getItem("audio_" + title); } catch {}
  return saved && labels.includes(saved) ? saved : labels[0] || null;
}
// Guarda em memória também (localStorage pode falhar, ex.: file:// em alguns navegadores).
const audioMem = {};
function setAudioPref(title, label) {
  audioMem[title] = label;
  try { localStorage.setItem("audio_" + title, label); } catch {}
}

function openExternal(title, season, eps, idx) {
  const url = eps[idx][1];
  // O site de origem não permite iframe: abre a página do episódio lá.
  // No app Android (WebView) a navegação fica dentro do app; no PC abre nova aba.
  markWatched(title, season, idx + 1);
  if (/\bwv\b/.test(navigator.userAgent)) {
    // Ao voltar, a página recarrega: guarda onde estava pra reabrir os episódios.
    try { sessionStorage.setItem(RETURN_KEY, JSON.stringify({ title, season, idx })); } catch {}
    try { window.PonyApp && window.PonyApp.setHasNext(idx + 1 < eps.length); } catch {}
    try { window.PonyApp && window.PonyApp.setHasPrev(idx > 0); } catch {}   // app 1.5+
    openNoReferrer(url, "_self");      // app Android (WebView): abre lá; VOLTAR retorna
  } else {
    openNoReferrer(url, "_blank");
    goEpisodes(title, season);         // reflete o progresso
  }
}

// Abre sem enviar Referer, como se o link tivesse sido colado direto na barra.
function openNoReferrer(url, target) {
  const a = document.createElement("a");
  a.href = url;
  a.target = target;
  a.rel = "noreferrer noopener";
  a.referrerPolicy = "no-referrer";
  document.body.appendChild(a);
  a.click();
  a.remove();
}

// ── Player ─────────────────────────────────────────────
function openPlayer(title, season, eps, idx, local) {
  // Connect: com outro aparelho escolhido, o episódio vai tocar lá.
  if (!local && connectTarget()) return connectOpen(title, season, eps, idx);
  if (!isEmbed(eps[idx][1])) return openExternal(title, season, eps, idx);
  const labels = audioLabelsOf(title);
  playerCtx = { title, season, eps, idx, labels, audioLabel: audioPref(title), viaConnect: !!local };
  buildAudioSelector();
  loadEp(idx);
  $("#player").classList.remove("hidden");
  // Controle remoto (app Android): o vídeo não recebe foco, então o botão
  // Play/Pausa já vem selecionado — OK nele dá play/pausa pela API do pony.tube.
  const pp = $("#playPause");
  pp.classList.toggle("hidden", !remoteApp());
  if (remoteApp()) pp.focus();
}

// App Android usado com controle remoto (TV/projetor). No celular é false.
function remoteApp() {
  try { return !!(window.PonyApp && window.PonyApp.isRemote()); } catch { return false; }
}
// ── API do player do pony.tube (PeerTube, ?api=1) ──
// Conversa por postMessage (protocolo jschannel): o embed pede um "__ready",
// a página responde, e aí aceita play/pause/isPlaying. Só no controle remoto.
const pt = { seq: 0, waits: {}, autoplay: false };
addEventListener("message", (e) => {
  const frame = $("#videoFrame");
  if (!frame || e.source !== frame.contentWindow) return;
  let m;
  try { m = typeof e.data === "string" ? JSON.parse(e.data) : e.data; } catch { return; }
  if (!m) return;
  if (m.method === "peertube::__ready" && m.params && m.params.type === "publish-request") {
    e.source.postMessage(JSON.stringify({ method: "peertube::__ready", params: { type: "publish-reply", publish: [] } }), "*");
    if (pt.autoplay) { pt.autoplay = false; ptCall("play"); }   // projetor: já começa tocando
  } else if (m.id !== undefined && pt.waits[m.id]) {
    pt.waits[m.id](m.result);
    delete pt.waits[m.id];
  }
});
function ptCall(method, params) {
  return new Promise((resolve) => {
    const id = ++pt.seq;
    pt.waits[id] = resolve;
    $("#videoFrame").contentWindow.postMessage(JSON.stringify({ id, method: "peertube::" + method, params }), "*");
    setTimeout(() => { if (pt.waits[id]) { delete pt.waits[id]; resolve(null); } }, 3000);
  });
}
async function togglePlay() {
  // No app: clique de verdade no meio do vídeo (como o cursor faz).
  if (window.PonyApp && window.PonyApp.tapAt) {
    const r = $("#videoFrame").getBoundingClientRect(), d = devicePixelRatio || 1;
    window.PonyApp.tapAt((r.left + r.width / 2) * d, (r.top + r.height / 2) * d);
    setTimeout(() => $("#playPause").focus(), 400);   // controle continua no botão
    return;
  }
  const playing = await ptCall("isPlaying");
  ptCall(playing ? "pause" : "play");
}
// Nos apps o embed do pony.tube liga a API (play/pausa por comando). Começa
// sozinho no controle remoto ou quando o episódio veio pelo Connect.
function embedUrl(url) {
  if (!(remoteApp() || connectAvailable()) || !/\/videos\/embed\//.test(url)) return url;
  pt.autoplay = remoteApp() || !!(playerCtx && playerCtx.viaConnect);
  return url + (url.includes("?") ? "&" : "?") + "api=1" + (pt.autoplay ? "&autoplay=1" : "");
}
function epUrl(idx) { return playerCtx.eps[idx][1]; }

// Botões Legendado/Dublado no topo do player (só quando há 2+ versões).
function buildAudioSelector() {
  const box = $("#audioSel"); box.innerHTML = "";
  const labels = playerCtx.labels || [];
  if (labels.length < 2) return;   // só mostra se houver dub
  for (const label of labels) {
    const b = el("button", "audio-btn" + (label === playerCtx.audioLabel ? " active" : ""));
    b.textContent = label;
    b.addEventListener("click", () => {
      if (label === playerCtx.audioLabel) return;
      setAudioPref(playerCtx.title, label);
      const seasons = episodeCache[playerCtx.title][label] || {};
      playerCtx.audioLabel = label;
      playerCtx.eps = Object.entries(seasons[playerCtx.season] || {});
      playerCtx.idx = Math.max(0, Math.min(playerCtx.idx, playerCtx.eps.length - 1));
      buildAudioSelector();       // re-destaca o ativo
      loadEp(playerCtx.idx);      // recarrega no mesmo episódio
    });
    box.appendChild(b);
  }
}

function loadEp(idx) {
  const { title, season, eps } = playerCtx;
  idx = Math.max(0, Math.min(idx, eps.length - 1));
  playerCtx.idx = idx;
  const [name] = eps[idx];
  $("#playerTitle").textContent = name;
  $("#prevEp").disabled = idx === 0;
  $("#nextEp").disabled = idx === eps.length - 1;
  markWatched(title, season, idx + 1);

  if (isCasting()) {
    // Toca na TV em vez do iframe
    $("#videoFrame").src = "";
    castLoadCurrent();
  } else {
    $("#castPanel").classList.add("hidden");
    $("#videoFrame").src = embedUrl(epUrl(idx));
  }
}
function closePlayer() {
  $("#player").classList.add("hidden");
  $("#videoFrame").src = "";  // para o vídeo (a TV, se estiver transmitindo, segue)
  if (playerCtx) goEpisodes(playerCtx.title, playerCtx.season); // reflete progresso
  playerCtx = null;
}

// ── Chromecast (Google Cast) ───────────────────────────
let castContext = null;

function isCasting() {
  return !!(castContext && castContext.getCurrentSession());
}

// O SDK chama isto quando cast_sender.js termina de carregar.
window.__onGCastApiAvailable = function (available) {
  if (!available || !window.cast || !window.chrome) return;
  castContext = cast.framework.CastContext.getInstance();
  castContext.setOptions({
    receiverApplicationId: chrome.cast.media.DEFAULT_MEDIA_RECEIVER_APP_ID,
    autoJoinPolicy: chrome.cast.AutoJoinPolicy.ORIGIN_SCOPED,
  });
  castContext.addEventListener(
    cast.framework.CastContextEventType.SESSION_STATE_CHANGED,
    (e) => {
      const S = cast.framework.SessionState;
      if (e.sessionState === S.SESSION_STARTED || e.sessionState === S.SESSION_RESUMED) {
        if (playerCtx) { $("#videoFrame").src = ""; castLoadCurrent(); }
      } else if (e.sessionState === S.SESSION_ENDED) {
        // Voltou pro celular/PC: retoma o iframe do episódio atual
        $("#castPanel").classList.add("hidden");
        if (playerCtx) $("#videoFrame").src = epUrl(playerCtx.idx);
      }
    }
  );
};

// Resolve a URL direta (HLS/MP4) a partir do embed do pony.tube (PeerTube API).
async function resolveDirectUrl(embedUrl) {
  const m    = embedUrl.match(/\/embed\/([a-zA-Z0-9\-_]+)/);
  const host = embedUrl.match(/https?:\/\/([^/]+)/);
  if (!m || !host) return null;
  const api = `https://${host[1]}/api/v1/videos/${m[1]}`;
  const res = await fetch(api);
  if (!res.ok) throw new Error("API " + res.status);
  const d = await res.json();

  const resId = (f) => (f.resolution && typeof f.resolution === "object")
    ? (f.resolution.id || 0) : (f.resolution || 0);

  // 1) MP4 progressivo na maior resolução (top-level ou dentro do HLS)
  let files = (d.files && d.files.length) ? d.files
            : (d.streamingPlaylists || []).flatMap((p) => p.files || []);
  files = files.slice().sort((a, b) => resId(b) - resId(a));
  const mp4 = files.map((f) => f.fileUrl || f.fileDownloadUrl).find(Boolean);
  if (mp4) return { url: mp4, type: "video/mp4" };

  // 2) HLS adaptativo
  const hls = (d.streamingPlaylists || []).map((p) => p.playlistUrl).find(Boolean);
  if (hls) return { url: hls, type: "application/x-mpegurl" };
  return null;
}

async function castLoadCurrent() {
  const session = castContext && castContext.getCurrentSession();
  if (!session || !playerCtx) return;
  const name = playerCtx.eps[playerCtx.idx][0];
  const panel = $("#castPanel");
  $("#castEp").textContent = name;
  $("#castStatus").textContent = "Carregando…";
  panel.classList.remove("hidden");
  try {
    const media = await resolveDirectUrl(epUrl(playerCtx.idx));
    if (!media) throw new Error("sem fonte de vídeo");
    const info = new chrome.cast.media.MediaInfo(media.url, media.type);
    info.metadata = new chrome.cast.media.GenericMediaMetadata();
    info.metadata.title = name;
    await session.loadMedia(new chrome.cast.media.LoadRequest(info));
    $("#castStatus").textContent = "Reproduzindo na TV";
  } catch (err) {
    console.error("[cast]", err);
    $("#castStatus").textContent = "Não foi possível transmitir este episódio.";
  }
}

// ── Header / navegação ─────────────────────────────────
// Coloca (ou tira) o seletor Legendado/Dublado ao lado do título do cabeçalho.
function setHeaderAudio(node) {
  const old = $("#headerAudio"); if (old) old.remove();
  if (node) $("#headerTitle").after(node);
}
function setHeader(text, showBack, showSearch) {
  setHeaderAudio(null);
  const t = $("#headerTitle");
  t.textContent = text;
  t.classList.toggle("header-title--logo", !!showSearch);   // logo compacta à esquerda
  $("#backBtn").classList.toggle("hidden", !showBack);
  const hs = $("#headerSearch");
  if (hs) hs.classList.toggle("hidden", !showSearch);
}
function goBack() {
  if (state.season !== null) goSeasons(state.title);
  else if (state.title !== null) goTitles();
}

// Botão VOLTAR do controle no app Android (WebView). Retorna false = já na home,
// então o app nativo fecha. Qualquer outra coisa navega e retorna true.
window.__ponyBack = function () {
  const cm = $("#connectModal");
  if (cm && !cm.classList.contains("hidden")) { connectClose(); return true; }
  if (!$("#player").classList.contains("hidden")) { closePlayer(); return true; }
  if (state.season !== null) { goSeasons(state.title); return true; }
  if (state.title !== null) { goTitles(); return true; }
  const hs = $("#headerSearch");
  if (hs && hs.value) { hs.value = ""; renderHome(); return true; }  // limpa a busca
  return false;   // home → app pode sair
};

// ── Boot ───────────────────────────────────────────────
async function boot() {
  try {
    if (CONFIG.catalog) {
      await loadScript(CONFIG.catalog);   // só o índice de letras (pequeno)
      const idx = window.PONYFLIX_CAT_INDEX;
      if (!idx) throw new Error("índice do catálogo vazio");
      CAT_COUNTS = (CONFIG.cat ? idx[CONFIG.cat] : Object.assign({}, idx.anime, idx.live)) || {};
      try {
        await loadScript(CONFIG.catalog.replace(/[^/]*$/, "featured.js"));
        const fx = window.PONYFLIX_FEATURED || {};
        FEATURED = (CONFIG.cat ? fx[CONFIG.cat] : [].concat(fx.anime || [], fx.live || [])) || [];
        for (const t of FEATURED) catalogByTitle.set(t.name, t);
      } catch (e) { console.warn("[destaques]", e); }
    } else {
      // MLP: dados embutidos (episodios.js) — funciona até via file://
      DATA = window.PONYFLIX_DATA;
      if (!DATA) throw new Error("episodios.js não carregou");
    }
  } catch (e) {
    $("#loading").textContent = "Erro ao carregar episódios.";
    $("#loading").style.color = "var(--accent)";
    console.error(e);
    return;
  }
  goTitles();
  const returning = (await remoteOpenFromUrl()) || (await restoreReturn());
  setTimeout(() => {
    const sp = $("#splash");
    sp.style.opacity = "0";
    setTimeout(() => sp.classList.add("hidden"), 500);
    $("#app").classList.remove("hidden");
  }, returning ? 0 : 900);
}

// Volta do episódio externo (app Android): reabre a lista de episódios da temporada.
const RETURN_KEY = "pony_return";
let lastReturn = null;            // episódio externo de onde voltou { title, season, idx }
async function restoreReturn() {
  let ret = null;
  try { ret = JSON.parse(sessionStorage.getItem(RETURN_KEY)); sessionStorage.removeItem(RETURN_KEY); } catch {}
  if (!ret || !ret.title) return false;
  lastReturn = ret;
  await openTitle({ name: ret.title });
  if (state.title === ret.title && (seasonsOf(ret.title) || {})[ret.season]) goEpisodes(ret.title, ret.season);
  return true;
}
// Se a WebView restaurar a página do cache (sem recarregar), só atualiza a lista.
let bootReady = null;
window.addEventListener("pageshow", (e) => { if (e.persisted) bootReady = restoreReturn(); });

// Botões "Próximo"/"Anterior" do app Android: o app volta pra cá e pede o
// episódio seguinte (step = 1) ou o anterior (step = -1).
window.__ponyNext = function (step = 1) {
  Promise.resolve(bootReady).then(() => {
    const r = lastReturn;
    lastReturn = null;
    if (!r || state.title !== r.title || state.season !== r.season) return;
    const eps = Object.entries(seasonsOf(r.title)?.[r.season] || {});
    const to = r.idx + step;
    if (to >= 0 && to < eps.length) openPlayer(r.title, r.season, eps, to);
  });
  return true;
};

// animação dos "..." do loading
let dotsTick = 0;
const dotsTimer = setInterval(() => {
  const d = ["carregando", "carregando ·", "carregando ··", "carregando ···"];
  dotsTick = (dotsTick + 1) % d.length;
  const l = $("#loading");
  if (l && l.style.color !== "var(--accent)") l.textContent = d[dotsTick];
}, 450);

// ── Navegação por controle (D-pad / teclado) ───────────
// Foco espacial: as setas movem o foco para o elemento vizinho na direção.
function navScope() {
  const cm = $("#connectModal");
  if (cm && !cm.classList.contains("hidden")) return cm;
  if (!$("#player").classList.contains("hidden")) return $("#player");
  if (!$("#app").classList.contains("hidden")) return $("#app");
  return document.body;
}
function focusables() {
  return [...navScope().querySelectorAll('.card,.ep-row,button:not(.fav-star),a[href],input,[tabindex="0"]')]
    .filter((el) => !el.disabled && el.offsetParent !== null && el.getClientRects().length
                    && el.style.display !== "none");
}
function spatialNav(dir) {
  const list = focusables();
  if (!list.length) return;
  const cur = document.activeElement;
  if (!cur || !list.includes(cur)) { list[0].focus(); return; }
  const r = cur.getBoundingClientRect();
  const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
  let best = null, bestScore = Infinity;
  for (const el of list) {
    if (el === cur) continue;
    const b = el.getBoundingClientRect();
    const dx = b.left + b.width / 2 - cx, dy = b.top + b.height / 2 - cy;
    let primary, cross;
    if (dir === "right")     { if (dx <= 1)  continue; primary = dx;  cross = Math.abs(dy); }
    else if (dir === "left") { if (dx >= -1) continue; primary = -dx; cross = Math.abs(dy); }
    else if (dir === "down") { if (dy <= 1)  continue; primary = dy;  cross = Math.abs(dx); }
    else                     { if (dy >= -1) continue; primary = -dy; cross = Math.abs(dx); }
    const score = primary + cross * 2;   // prioriza a direção, penaliza desvio lateral
    if (score < bestScore) { bestScore = score; best = el; }
  }
  if (best) best.focus();
}

// ── Connect (app Android): controlar outro app PonyFlix do mesmo Wi-Fi ──
// O app nativo acha os aparelhos (mDNS) e leva os comandos; aqui fica a tela.
// Quem controla manda {t:"open", page, title, season, idx, audio} e
// {t:"toggle"|"next"|"prev"}; quem recebe abre a página com ?pony=<comando>.
function connectAvailable() {
  try { return !!(window.PonyApp && window.PonyApp.connectScan); } catch { return false; }
}
function connectTarget() {
  try { return (connectAvailable() && window.PonyApp.connectTarget()) || ""; } catch { return ""; }
}
function connectSend(cmd) { window.PonyApp.connectSend(JSON.stringify(cmd)); }

function connectOpen(title, season, eps, idx) {
  markWatched(title, season, idx + 1);
  connectSend({ t: "open", page: location.pathname, title, season, idx, audio: audioPref(title) });
  toast(`📺 ${connectTarget()}: ${eps[idx][0]}`);
}

function toast(text) {
  let t = $("#toast");
  if (!t) { t = el("div", "toast"); t.id = "toast"; document.body.appendChild(t); }
  t.textContent = text;
  t.classList.add("show");
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => t.classList.remove("show"), 3000);
}

function setupConnect() {
  if (!connectAvailable()) return;          // só no app; no navegador não aparece
  const credit = $(".footer .credit");
  if (credit) {
    const b = el("button", "footer-link connect-btn");
    b.id = "connectBtn";
    b.addEventListener("click", connectOpenModal);
    credit.before(b);
  }
  // Lista de aparelhos
  const m = el("div", "connect-modal hidden");
  m.id = "connectModal";
  m.innerHTML = `<div class="connect-box">
      <h3>📡 Connect</h3>
      <p class="connect-msg"></p>
      <div class="connect-list"></div>
      <div class="connect-actions">
        <button class="nav-btn" id="connectOff">Desconectar</button>
        <button class="nav-btn" id="connectClose">Fechar</button>
      </div></div>`;
  document.body.appendChild(m);
  m.addEventListener("click", (e) => { if (e.target === m) connectClose(); });
  $("#connectClose").addEventListener("click", connectClose);
  $("#connectOff").addEventListener("click", () => { window.PonyApp.connectOff(); connectRefresh(); connectClose(); });
  // Controle do aparelho escolhido
  const bar = el("div", "connect-bar hidden");
  bar.id = "connectBar";
  bar.innerHTML = `<span class="connect-name"></span>
      <button class="nav-btn" data-t="prev">&#9198;</button>
      <button class="nav-btn" data-t="toggle">&#9199;</button>
      <button class="nav-btn" data-t="next">&#9197;</button>
      <button class="nav-btn" id="padBtn" title="Trackpad">&#128433;&#65039;</button>`;
  bar.querySelectorAll("button[data-t]").forEach((b) => b.addEventListener("click", () => connectSend({ t: b.dataset.t })));
  document.body.appendChild(bar);
  setupTrackpad();
  connectRefresh();
}
// Trackpad: arrastar move o cursor no outro aparelho, tocar clica, 2 dedos rolam.
// Os movimentos são somados e enviados no máximo a cada 40 ms.
function setupTrackpad() {
  const pad = el("div", "connect-pad hidden");
  pad.id = "connectPad";
  pad.innerHTML = `<span>Arraste para mover · toque para clicar · 2 dedos rolam</span>`;
  document.body.appendChild(pad);
  const btn = $("#padBtn");
  btn.addEventListener("click", () => {
    const open = pad.classList.toggle("hidden") === false;
    btn.classList.toggle("active", open);
    if (!open) connectSend({ t: "mouseoff" });
  });

  const pts = new Map();          // dedos na tela: id → {x, y}
  let acc = { dx: 0, dy: 0, sy: 0 }, timer = null;
  let start = null, moved = 0, multi = false;
  const flush = () => {
    timer = null;
    if (acc.dx || acc.dy) connectSend({ t: "mouse", dx: Math.round(acc.dx), dy: Math.round(acc.dy) });
    if (acc.sy) connectSend({ t: "scroll", dy: Math.round(acc.sy) });
    acc = { dx: 0, dy: 0, sy: 0 };
  };
  const queue = () => { if (!timer) timer = setTimeout(flush, 40); };

  pad.addEventListener("pointerdown", (e) => {
    e.preventDefault();
    pad.setPointerCapture(e.pointerId);
    pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (pts.size === 1) { start = Date.now(); moved = 0; multi = false; }
    else multi = true;
  });
  pad.addEventListener("pointermove", (e) => {
    const p = pts.get(e.pointerId);
    if (!p) return;
    const dx = e.clientX - p.x, dy = e.clientY - p.y;
    p.x = e.clientX; p.y = e.clientY;
    moved += Math.abs(dx) + Math.abs(dy);
    if (pts.size >= 2) acc.sy += dy / pts.size;     // dois dedos: rola
    else if (!multi) { acc.dx += dx; acc.dy += dy; }
    queue();
  });
  const up = (e) => {
    if (!pts.delete(e.pointerId)) return;
    if (pts.size === 0) {
      flush();
      if (!multi && moved < 10 && Date.now() - start < 300) connectSend({ t: "click" });   // toque = clique
    }
  };
  pad.addEventListener("pointerup", up);
  pad.addEventListener("pointercancel", up);
}

function connectRefresh() {
  const name = connectTarget();
  const b = $("#connectBtn");
  if (b) b.textContent = name ? "📺 " + name : "📡 Connect";
  const bar = $("#connectBar");
  if (bar) {
    bar.classList.toggle("hidden", !name);
    if (!name) { $("#connectPad")?.classList.add("hidden"); $("#padBtn")?.classList.remove("active"); }
    bar.querySelector(".connect-name").textContent = "📺 " + name;
  }
}
function connectOpenModal() {
  const m = $("#connectModal");
  m.classList.remove("hidden");
  $("#connectOff").classList.toggle("hidden", !connectTarget());
  m.querySelector(".connect-msg").textContent = "Procurando aparelhos com o PonyFlix aberto no mesmo Wi-Fi…";
  m.querySelector(".connect-list").innerHTML = "";
  window.PonyApp.connectScan();
  $("#connectClose").focus();
}
function connectClose() {
  $("#connectModal").classList.add("hidden");
  try { window.PonyApp.connectStop(); } catch {}
  $("#connectBtn")?.focus();
}
// Chamado pelo app com a lista de nomes achados.
window.__ponyDevices = function (names) {
  const m = $("#connectModal");
  if (!m || m.classList.contains("hidden")) return;
  const list = m.querySelector(".connect-list");
  list.innerHTML = "";
  m.querySelector(".connect-msg").textContent = names.length
    ? "Escolha onde os episódios vão tocar:"
    : "Procurando aparelhos com o PonyFlix aberto no mesmo Wi-Fi…";
  for (const n of names) {
    const b = el("button", "connect-dev" + (n === connectTarget() ? " active" : ""));
    b.textContent = "📺 " + n;
    b.addEventListener("click", () => {
      if (!window.PonyApp.connectTo(n)) return toast("Não deu pra conectar, tente de novo.");
      connectRefresh();
      connectClose();
      toast(`Conectado: ${n}. Escolha um episódio.`);
    });
    list.appendChild(b);
  }
  if (names.length && !list.contains(document.activeElement)) list.firstChild.focus();
};
// Resultado de cada comando enviado.
window.__ponySent = function (ok, name) {
  if (!ok) toast(`Não achei ${name || "o aparelho"} no Wi-Fi. Abra o PonyFlix lá e use o Connect de novo.`);
};
// Quem recebe: comandos de play/pausa/próximo/anterior no player daqui.
window.__ponyRemote = function (t) {
  if (!playerCtx || $("#player").classList.contains("hidden")) return;
  if (t === "toggle") togglePlay();
  else if (t === "next" && playerCtx.idx + 1 < playerCtx.eps.length) loadEp(playerCtx.idx + 1);
  else if (t === "prev" && playerCtx.idx > 0) loadEp(playerCtx.idx - 1);
};
// Quem recebe: a página foi aberta com ?pony=<comando open>.
async function remoteOpenFromUrl() {
  const q = new URLSearchParams(location.search).get("pony");
  if (!q) return false;
  history.replaceState(null, "", location.pathname);
  let c = null;
  try { c = JSON.parse(q); } catch {}
  if (!c || c.t !== "open" || !c.title) return false;
  if (c.audio) setAudioPref(c.title, c.audio);
  await openTitle({ name: c.title });
  const eps = Object.entries(seasonsOf(c.title)?.[c.season] || {});
  if (state.title !== c.title || !eps[c.idx]) return false;
  goEpisodes(c.title, c.season);
  openPlayer(c.title, c.season, eps, c.idx, true);
  return true;
}

// listeners
$("#backBtn").addEventListener("click", goBack);
$("#playerBack").addEventListener("click", closePlayer);
$("#prevEp").addEventListener("click", () => loadEp(playerCtx.idx - 1));
$("#nextEp").addEventListener("click", () => loadEp(playerCtx.idx + 1));
$("#playPause").addEventListener("click", togglePlay);
document.addEventListener("keydown", (e) => {
  const inPlayer = !$("#player").classList.contains("hidden");
  // Digitando na busca: setas/OK ficam nativos; só ArrowDown "sai" p/ a grade.
  const ae = document.activeElement;
  if (ae && (ae.tagName === "INPUT" || ae.tagName === "TEXTAREA")) {
    if (e.key === "ArrowDown") { e.preventDefault(); spatialNav("down"); }
    else if (e.key === "Escape") { ae.blur(); }
    return;
  }
  switch (e.key) {
    case "ArrowRight": e.preventDefault(); spatialNav("right"); break;
    case "ArrowLeft":  e.preventDefault(); spatialNav("left");  break;
    case "ArrowDown":  e.preventDefault(); spatialNav("down");  break;
    case "ArrowUp":    e.preventDefault(); spatialNav("up");    break;
    case "Enter": case " ": {
      const el = document.activeElement;
      if (el && (el.classList.contains("card") || el.classList.contains("ep-row"))) {
        e.preventDefault(); el.click();
      }
      break;
    }
    // Voltar do controle (Escape / Backspace / tecla BACK do Android)
    case "Escape": case "Backspace": case "GoBack": case "BrowserBack":
      e.preventDefault();
      if ($("#connectModal") && !$("#connectModal").classList.contains("hidden")) connectClose();
      else if (inPlayer) closePlayer(); else goBack();
      break;
  }
});

window.addEventListener("beforeunload", () => clearInterval(dotsTimer));

// PWA: registra o service worker (necessário para instalar / gerar APK)
if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => navigator.serviceWorker.register("sw.js").catch(() => {}));
}

setupConnect();
bootReady = boot();
