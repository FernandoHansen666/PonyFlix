<div align="center">


# [PonyFlix](https://ponyflix.scary.com.br/)


Versão web leve do app PonyFlix — HTML, CSS e JavaScript puro. Sem build, sem backend, sem framework. Só abrir e assistir.

Assiste a todas as temporadas de **My Little Pony** direto do pony.tube.

<div align="left">
    
---
    
## ✨ Funcionalidades

- 🎬 **Streaming direto** dos episódios do MLP via embed do pony.tube
- ↗ **Animes e séries** abrem o episódio no player do site de origem (nova aba; no app Android, voltar retorna à lista de episódios)
- 🔎 **Busca e letras** no catálogo local de animes e séries (Legendado/Dublado)
- 📺 **Grade responsiva** de títulos e temporadas com capas personalizadas (2 a 5 colunas conforme a tela)
- 💾 **Continuar assistindo** — marca o último episódio de cada temporada (salvo no `localStorage`)
- ⏭️ **Anterior / Próximo** episódio dentro do player
- 🌐 **100% estático** — roda no GitHub Pages ou até abrindo o `index.html` direto
- 📱 Funciona em celular, tablet e PC
- 📺 **App Android** (WebView) com controle remoto para TV/projetor

---

## 🚀 Rodar localmente

Os dados ficam embutidos em `episodios.js`, então **basta abrir o `index.html`** no navegador (duplo-clique) — o vídeo precisa de internet, o resto funciona offline.

Se preferir servir por HTTP (recomendado, evita qualquer limitação de `file://`):

```bash
python -m http.server 8000
# abra http://localhost:8000
```

---

## 🗂️ Estrutura

```
PonyFlix/
├── index.html         # MLP: splash, grid e player
├── animes.html        # animes (catálogo)
├── series.html        # séries (catálogo)
├── style.css          # tema PonyFlix (roxo/rosa)
├── app.js             # navegação, player, busca, favoritos, progresso (localStorage)
├── sw.js, manifest.json # PWA (instalável, cache da shell)
├── episodios.js       # episódios do MLP (window.PONYFLIX_DATA)
├── data/
│   ├── cat/index.js    # quantos títulos cada letra tem (carrega na abertura)
│   ├── cat/featured.js # títulos da tela inicial
│   ├── cat/<LETRA>.js  # títulos da letra (carrega só ao clicar na letra)
│   └── ep/t<id>.js     # temporadas e links de um título (carrega só ao abrir o título)
├── assets/
│   ├── covers/*.webp   # capa por título do MLP (nome = slug do título)
│   └── tN.png          # capa da temporada N
├── tools/
│   ├── build-catalog.py # gera data/cat + data/ep a partir do meusdoramas
│   └── anime-ids.js     # ids TMDB de animes (separa animes de séries)
└── android/           # app Android (WebView) — gera apk/PonyFlix-v<versão>.apk
```

Navegação: **Títulos → Temporadas → Episódios → Player**.


---

## 📱 App Android

`android/` é um app WebView que abre o site. No episódio do site de origem ele mostra
**◀ Voltar · ◀ Anterior · ⏯ Play/Pausa · Próximo ▶** e,
com controle remoto (TV/projetor), assume as teclas:
OK = play/pause, ◀▶ = −/+10 s, ▲ ou VOLTAR = botões, ▼ = tempo, ⏮/⏭ ou CH−/CH+ = episódio,
Opções (ou outra tecla sem função) = cursor de mouse em qualquer tela, inclusive no
player do MLP (setas movem, OK clica como um toque, VOLTAR esconde).
No player do PonyFlix (MLP), o vídeo começa sozinho e o botão **⏯ Play/Pausa** já vem selecionado
(clica no meio do embed, como o cursor; em apps antigos usa a API do pony.tube, `?api=1`).

**📡 Connect** (rodapé, só no app): controla outro app PonyFlix do mesmo Wi-Fi, sem servidor
de fora. Escolha o aparelho (ex.: o projetor) e os episódios abertos no celular tocam lá; a
barra ⏮ ⏯ ⏭ controla. Protocolo, para outros clientes (ex.: um app de PC):
cada app se anuncia por mDNS como `_ponyflix._tcp` (nome = nome do aparelho) e aceita
conexões TCP na porta anunciada, **uma linha JSON por conexão**, respondendo `ok`:
`{"t":"open","page":"/series.html","title":"…","season":"…","idx":0,"audio":"Legendado"}`
ou `{"t":"toggle"}` / `{"t":"next"}` / `{"t":"prev"}`.

Gerar o APK (JDK 17 + Android SDK):

```bash
cd android
gradle assembleDebug     # copia para apk/PonyFlix-v<versão>.apk na raiz
```

Suba `versionCode`/`versionName` em `android/app/build.gradle` a cada versão nova.

**Atualização automática:** a cada push em `android/`, o workflow **Build APK** gera o
APK e publica a Release `v<versão>` (assinada com a chave do secret
`DEBUG_KEYSTORE_BASE64`, a mesma dos APKs instalados). Ao abrir, o app confere a
última Release e, se for mais nova, oferece atualizar: baixa e abre o instalador.

---

## 🪟 App Windows

`windows/` gera **`apk/PonyFlix-Windows.exe`**: um .exe só (~1 MB, sem instalar), uma janela
com o site no WebView2 do Edge. Tem o **📡 Connect** igual ao do Android (controla ou é
controlado pelos apps da mesma rede), a barra Voltar · Anterior · Play/Pausa · Próximo nos
episódios externos e F11 para tela cheia. Na primeira vez, o Windows pede para liberar o
firewall: permita em **redes privadas**. Dados ficam em `%LOCALAPPDATA%\PonyFlix`.

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

Usa o compilador C# que já vem no Windows; as DLLs do WebView2 são baixadas do NuGet para
`%LOCALAPPDATA%\PonyFlix-build` (fora do projeto) e vão embutidas no .exe.

---

## 🔄 Atualizar episódios

O MLP (`episodios.js`) é editado à mão, no formato `{ "Título": { "Temporada": { "Episódio": "embed_url" } } }`.

Animes e séries usam `data/cat/<LETRA>.js` + `data/ep/*.js`: um índice estático de links
para o player do meusdoramas (`/#/video/<tmdb>/<temporada>/<episódio>/`; dublado = tmdb + `1`).
O app não faz nenhuma requisição à API deles; o vídeo só é aberto no site deles.
Para atualizar o catálogo:

```bash
python tools/build-catalog.py
```

---

## 🛠️ Stack

- HTML5 + CSS3 (grid responsivo, tema custom)
- JavaScript puro (sem dependências)
- [pony.tube](https://pony.tube) — fonte dos vídeos do MLP (embeds PeerTube)
- [meusdoramas](https://serv01.meusdoramas.club) — player dos episódios de animes/séries (links externos)

---

<div align="center">

By: **[ScaryHollow](https://github.com/)**


