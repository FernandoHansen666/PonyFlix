/*
 * PonyFlix Web — versão leve estática
 * By: ScaryHollow
 *
 * Dados: MLP em episodios.js; animes/séries em data/catalogo.js + data/ep/*.js
 *   (carregados por <script>, então funciona abrindo o index.html direto / file://)
 *   { "Titulo": { "Temporada N": { "Ep": "url" } } }  — links embed tocam no player, o resto abre no site
 * Capas: assets/covers/<slug>.png (título)  e  assets/tN.png (temporada)
 * Progresso: localStorage
 */

const $  = (sel) => document.querySelector(sel);
const el = (tag, cls) => { const e = document.createElement(tag); if (cls) e.className = cls; return e; };

const PROGRESS_KEY = "ponyflix_progress";

let DATA = {};
let CATALOG = [];
let catalogByTitle = new Map();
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
// MLP (episodios.js) usa DATA local; animes/séries usam CATALOG + chunks em data/ep/.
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
function hasTitle(title) { return catalogByTitle.has(title) || !!DATA[title]; }

function seasonsOf(title) {
  const cached = episodeCache[title];
  if (cached) return cached[audioPref(title)] || Object.values(cached)[0];
  return DATA[title];
}

async function openTitle(item) {
  const meta = catalogByTitle.get(item.name) || item;
  if (CATALOG.length) {
    if (!episodeCache[meta.name]) {
      showView(msgEl("Carregando…"));
      try {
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
    return goSeasons(meta.name);
  }
  if (seasonsOf(meta.name)) goSeasons(meta.name);
}

// Dub/Leg do título (chunks novos: labels por áudio; listas antigas: PONYFLIX_AUDIOS).
function audioLabelsOf(title) {
  const cached = episodeCache[title];
  if (cached) return Object.keys(cached);
  const legacy = window.PONYFLIX_AUDIOS && window.PONYFLIX_AUDIOS[title];
  return legacy ? Object.keys(legacy) : [];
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

// ── Capas automáticas (só cache local, sem rede) ───────
// id TMDB = número em .../video/<id>/... do 1º episódio.
function tmdbOf(title) {
  const seasons = seasonsOf(title); if (!seasons) return null;
  const firstSeason = Object.values(seasons)[0]; if (!firstSeason) return null;
  const firstUrl = Object.values(firstSeason)[0]; if (!firstUrl) return null;
  const m = firstUrl.match(/\/video\/(\d+)\//);
  return m ? m[1] : null;
}
// Pôster salvo em visitas anteriores (localStorage "poster_<id>"), se houver.
function cachedPoster(title) {
  const id = tmdbOf(title);
  try { return id ? localStorage.getItem("poster_" + id) : null; } catch { return null; }
}
function posterOf(title) {
  const meta = catalogByTitle.get(title);
  if (meta && meta.poster) return meta.poster;
  return cachedPoster(title);
}

// ── Componente card ────────────────────────────────────
function makeCard(coverSrc, label, badge, onClick) {
  const card = el("div", "card");
  card.tabIndex = 0; card.setAttribute("role", "button");
  card.addEventListener("click", onClick);

  if (coverSrc) {
    const img = el("img");
    img.loading = "lazy";
    img.alt = label;
    img.src = coverSrc;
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

// Todos os títulos do catálogo/lista, em ordem alfabética.
function allItems() {
  if (CATALOG.length) {
    return CATALOG.slice()
      .sort((a, b) => a.name.localeCompare(b.name, "pt-BR"))
      .map((t) => ({ name: t.name, tmdb: t.tmdb, poster: t.poster }));
  }
  return Object.keys(DATA)
    .sort((a, b) => a.localeCompare(b, "pt-BR"))
    .map((name) => ({ name, tmdb: tmdbOf(name) }));
}

// Home = favoritos do usuário (que existem no catálogo); se não tiver, a lista toda.
function renderHome() {
  const favs = loadFavs().filter((f) => hasTitle(f.name));
  homeItems = favs.length ? favs : allItems();
  drawHome();
}

// Desenha a home: alfabeto + (sua lista) OU (títulos da lista com a letra).
function drawHome() {
  const wrap = el("div", "home");
  if (CONFIG.search) wrap.appendChild(buildAlphabet());
  const items = activeLetter
    ? allItems().filter((it) => firstLetter(it.name) === activeLetter)
    : homeItems;
  wrap.appendChild(buildTitleGrid(items, !activeLetter && !loadFavs().length));
  showView(wrap);
}

// Primeira letra do título (sem acento); não-letra vira "#".
function firstLetter(name) {
  const c = (slug(name) || "")[0] || "";
  return /[a-z]/.test(c) ? c.toUpperCase() : "#";
}

// Barra A-Z abaixo da busca; letra sem títulos na lista fica desabilitada.
function buildAlphabet() {
  const bar = el("div", "alpha");
  const avail = new Set(allItems().map((it) => firstLetter(it.name)));
  const all = el("button", "alpha-btn alpha-all" + (activeLetter ? "" : " active"));
  all.textContent = "Todos";
  all.addEventListener("click", () => { activeLetter = null; drawHome(); });
  bar.appendChild(all);
  for (const L of "ABCDEFGHIJKLMNOPQRSTUVWXYZ#") {
    const b = el("button", "alpha-btn");
    b.textContent = L;
    if (!avail.has(L)) { b.disabled = true; bar.appendChild(b); continue; }
    if (activeLetter === L) b.classList.add("active");
    b.addEventListener("click", () => { activeLetter = activeLetter === L ? null : L; drawHome(); });
    bar.appendChild(b);
  }
  return bar;
}

// Monta a grade de cards a partir de uma lista { name, tmdb, poster }.
function buildTitleGrid(items, isDefaults) {
  const grid = el("div", "grid");
  if (!items.length) { grid.appendChild(msgEl("Nada por aqui.")); return grid; }
  for (const it of items) {
    const prog = progress[it.name];
    const last = prog && Object.keys(prog).length ? Object.keys(prog).slice(-1)[0] : null;
    const cover = it.poster || (CONFIG.autoCovers ? posterOf(it.name) : titleCover(it.name));
    const card = makeCard(cover, it.name, last ? "▸ " + last : null, () => openTitle(it));
    card.dataset.q = slug(it.name);
    if (CONFIG.favKey) addStar(card, it, isDefaults);
    grid.appendChild(card);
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
  input.oninput = () => {
    activeLetter = null;   // busca por texto zera o filtro de letra
    const q = slug(input.value.trim());
    if (!q) return renderHome();
    const found = allItems().filter((it) => slug(it.name).includes(q));
    showView(found.length ? buildTitleGrid(found) : msgEl("Nada encontrado na lista."));
  };
}

// Botões Legendado/Dublado (só quando o título tem os dois). onPick roda após trocar.
function buildAudioPicker(title, onPick) {
  const labels = audioLabelsOf(title);
  if (labels.length < 2) return null;
  const box = el("div", "audio-sel ep-audio");
  const catalogAudio = !!episodeCache[title];
  const legacy = window.PONYFLIX_AUDIOS && window.PONYFLIX_AUDIOS[title];
  const firstSeason = Object.values(seasonsOf(title) || {})[0] || {};
  const cur = catalogAudio ? audioPref(title) : audioPref(title, Object.entries(firstSeason));
  for (const label of labels) {
    const val = catalogAudio ? label : (legacy ? legacy[label] : label);
    const b = el("button", "audio-btn" + (String(val) === String(cur) ? " active" : ""));
    b.textContent = label;
    b.addEventListener("click", () => {
      if (String(val) === String(cur)) return;
      setAudioPref(title, val);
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
  const wrap = el("div", "home");
  const picker = buildAudioPicker(title, () => goSeasons(title));
  if (picker) wrap.appendChild(picker);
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
  const picker = buildAudioPicker(title, () =>
    (seasonsOf(title) || {})[season] ? goEpisodes(title, season) : goSeasons(title));
  if (picker) list.appendChild(picker);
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
function audioPref(title, eps) {
  const labels = audioLabelsOf(title);
  if (episodeCache[title]) {
    let saved = null;
    try { saved = localStorage.getItem("audio_" + title); } catch {}
    if (saved && labels.includes(saved)) return saved;
    return labels[0] || null;
  }
  try { const v = localStorage.getItem("audio_" + title); if (v) return v; } catch {}
  if (!eps) {
    const legacy = window.PONYFLIX_AUDIOS && window.PONYFLIX_AUDIOS[title];
    return legacy ? legacy[labels[0]] : null;
  }
  const m = eps[0] && eps[0][1].match(/\/video\/(\d+)\//);   // padrão = id da URL (legendado)
  return m ? m[1] : null;
}
function setAudioPref(title, id) { try { localStorage.setItem("audio_" + title, String(id)); } catch {} }

function openExternal(title, season, eps, idx) {
  let url = eps[idx][1];
  if (!episodeCache[title]) {
    const id = audioPref(title, eps);
    if (id) url = url.replace(/(\/video\/)\d+(\/)/, `$1${id}$2`);
  }
  // O site de origem não permite iframe: abre a página do episódio lá.
  // No app Android (WebView) a navegação fica dentro do app; no PC abre nova aba.
  markWatched(title, season, idx + 1);
  if (/\bwv\b/.test(navigator.userAgent)) {
    location.href = url;               // app Android (WebView): abre lá; VOLTAR retorna
  } else {
    window.open(url, "_blank", "noopener");
    goEpisodes(title, season);         // reflete o progresso
  }
}

// ── Player ─────────────────────────────────────────────
function openPlayer(title, season, eps, idx) {
  if (!isEmbed(eps[idx][1])) return openExternal(title, season, eps, idx);
  const labels = audioLabelsOf(title);
  const catalogAudio = !!episodeCache[title];
  playerCtx = { title, season, eps, idx, labels, catalogAudio, audioLabel: null, audioId: null };
  if (catalogAudio) {
    playerCtx.audioLabel = audioPref(title);
  } else {
    // áudio padrão = o id que já está na URL do episódio (o base/legendado)
    const m = eps[0] && eps[0][1].match(/\/video\/(\d+)\//);
    playerCtx.audioId = m ? m[1] : null;
  }
  buildAudioSelector();
  loadEp(idx);
  $("#player").classList.remove("hidden");
}

// URL do episódio já com o áudio (dub/leg) selecionado aplicado.
function epUrl(idx) {
  let u = playerCtx.eps[idx][1];
  if (!playerCtx.catalogAudio && playerCtx.audioId) u = u.replace(/(\/video\/)\d+(\/)/, `$1${playerCtx.audioId}$2`);
  return u;
}

// Botões Legendado/Dublado no topo do player (só quando há 2+ versões).
function buildAudioSelector() {
  const box = $("#audioSel"); box.innerHTML = "";
  const labels = playerCtx.labels || [];
  if (labels.length < 2) return;   // só mostra se houver dub
  const catalogAudio = playerCtx.catalogAudio;
  const legacy = window.PONYFLIX_AUDIOS && window.PONYFLIX_AUDIOS[playerCtx.title];
  for (const label of labels) {
    const val = catalogAudio ? label : (legacy ? legacy[label] : label);
    const active = catalogAudio ? label === playerCtx.audioLabel : String(val) === String(playerCtx.audioId);
    const b = el("button", "audio-btn" + (active ? " active" : ""));
    b.textContent = label;
    b.addEventListener("click", () => {
      if (catalogAudio) {
        if (label === playerCtx.audioLabel) return;
        setAudioPref(playerCtx.title, label);
        const seasons = episodeCache[playerCtx.title][label] || {};
        playerCtx.audioLabel = label;
        playerCtx.eps = Object.entries(seasons[playerCtx.season] || {});
        playerCtx.idx = Math.max(0, Math.min(playerCtx.idx, playerCtx.eps.length - 1));
        buildAudioSelector();       // re-destaca o ativo
        loadEp(playerCtx.idx);      // recarrega no mesmo episódio
      } else {
        if (String(val) === String(playerCtx.audioId)) return;
        playerCtx.audioId = String(val);
        buildAudioSelector();
        loadEp(playerCtx.idx);
      }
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
    $("#videoFrame").src = epUrl(idx);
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
function setHeader(text, showBack, showSearch) {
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
      await loadScript(CONFIG.catalog);
      const cat = window.PONYFLIX_CATALOG;
      if (!cat) throw new Error("catálogo vazio");
      const titles = (cat.titles || []).filter((t) => !CONFIG.cat || (CONFIG.cat === "anime" ? t.anime : !t.anime));
      CATALOG = titles;
      catalogByTitle = new Map(titles.map((t) => [t.name, t]));
    } else if (window.PONYFLIX_DATA) {
      // Preferência: dados embutidos (episodios.js) — funciona ate via file://
      DATA = window.PONYFLIX_DATA;
    } else {
      const res = await fetch("episodios.json");
      if (!res.ok) throw new Error("HTTP " + res.status);
      DATA = await res.json();
    }
  } catch (e) {
    $("#loading").textContent = "Erro ao carregar episódios.";
    $("#loading").style.color = "var(--accent)";
    console.error(e);
    return;
  }
  goTitles();
  setTimeout(() => {
    const sp = $("#splash");
    sp.style.opacity = "0";
    setTimeout(() => sp.classList.add("hidden"), 500);
    $("#app").classList.remove("hidden");
  }, 900);
}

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

// listeners
$("#backBtn").addEventListener("click", goBack);
$("#playerBack").addEventListener("click", closePlayer);
$("#prevEp").addEventListener("click", () => loadEp(playerCtx.idx - 1));
$("#nextEp").addEventListener("click", () => loadEp(playerCtx.idx + 1));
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
      if (inPlayer) closePlayer(); else goBack();
      break;
  }
});

window.addEventListener("beforeunload", () => clearInterval(dotsTimer));

// PWA: registra o service worker (necessário para instalar / gerar APK)
if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => navigator.serviceWorker.register("sw.js").catch(() => {}));
}

boot();
