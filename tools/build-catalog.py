#!/usr/bin/env python3
"""Gera o catálogo de animes/séries (data/cat + data/ep) a partir do meusdoramas.

A API bloqueia requisições com Origin de outros sites, então este script roda
fora do navegador (sem cabeçalho Origin). O app não chama a API: só abre os
links dos episódios no player do site.

Saída (tudo carregado por <script>, funciona até via file://):
  data/cat/index.js       quantos títulos cada letra tem, por categoria (anime/live)
  data/cat/<LETRA>.js     títulos da letra ("#" = num.js)
  data/cat/featured.js    tela inicial: mantém os mesmos títulos, com os dados novos
  data/ep/t<id>.js        temporadas e links de um título, por áudio

Anime ou série: tools/anime-ids.js (lista local de ids TMDB de animes).

Uso: python tools/build-catalog.py [--out DIR] [--max-posts N]
Requer apenas Python 3 (biblioteca padrão).
"""
import argparse
import collections
import concurrent.futures as cf
import json
import os
import re
import shutil
import time
import unicodedata
import urllib.parse
import urllib.request

BASE = "https://serv01.meusdoramas.club"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"


def fetch_json(url, tries=4):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    for i in range(tries):
        try:
            with urllib.request.urlopen(req, timeout=30) as res:
                return json.loads(res.read().decode("utf-8"))
        except Exception:
            if i == tries - 1:
                raise
            time.sleep(1.5 * (i + 1))


def clean_title(t):
    t = (t or "").strip()
    return re.sub(r"^\d+\s*[-–—]\s*", "", t).strip()


def norm_title(t):
    t = unicodedata.normalize("NFKD", t).encode("ascii", "ignore").decode()
    return re.sub(r"\s+", " ", t).strip().lower()


def sort_key(v):
    return (0, int(v)) if str(v).isdigit() else (1, str(v))


# Link da página do episódio no player do site (o embed do Blogger não deixa
# tocar fora dele). Só entram episódios que têm vídeo na API.
def build_seasons(eps, tmdb):
    out = {}
    for s in sorted(eps.keys(), key=sort_key):
        season = {}
        for e in sorted((eps.get(s) or {}).keys(), key=sort_key):
            link = ((eps[s].get(e) or {}).get("episode_link") or "").strip()
            if link:
                season[f"Episódio {e}"] = f"{BASE}/#/video/{tmdb}/{s}/{e}/"
        if season:
            out[f"Temporada {s}"] = season
    return out


def episode_count(eps):
    return sum(len(v or {}) for v in eps.values())


def load_anime_ids():
    path = os.path.join(ROOT, "tools", "anime-ids.js")
    if not os.path.exists(path):
        return set()
    text = open(path, encoding="utf-8-sig").read()
    m = re.search(r"window\.ANIME_IDS\s*=\s*(\[.*?\]);", text, re.S)
    return set(json.loads(m.group(1))) if m else set()


def fetch_posts(max_posts=None):
    first = fetch_json(f"{BASE}/posts/posts.php?page=1")
    total_pages = int(first.get("totalPages") or 1)
    posts = {p["post_id"]: p for p in first.get("posts", [])}
    pages = list(range(2, total_pages + 1))
    with cf.ThreadPoolExecutor(max_workers=8) as ex:
        results = ex.map(lambda pg: fetch_json(f"{BASE}/posts/posts.php?page={pg}"), pages)
        for pg, data in zip(pages, results):
            for p in data.get("posts", []):
                posts[p["post_id"]] = p
            if pg % 50 == 0:
                print(f"[posts] página {pg}/{total_pages}", flush=True)
    items = sorted(posts.values(), key=lambda p: int(p["post_id"]) if str(p["post_id"]).isdigit() else 0)
    if max_posts:
        items = items[:max_posts]
    return items


def fetch_episodes(posts):
    def one(p):
        return p["post_id"], fetch_json(f"{BASE}/posts/get-post.php?id={urllib.parse.quote(str(p['post_id']))}")

    out = {}
    with cf.ThreadPoolExecutor(max_workers=10) as ex:
        futs = [ex.submit(one, p) for p in posts]
        for i, fut in enumerate(cf.as_completed(futs), 1):
            pid, data = fut.result()
            out[pid] = data
            if i % 200 == 0:
                print(f"[eps] {i}/{len(posts)}", flush=True)
    return out


def group_posts(rows, anime_ids):
    posts = []
    for pid, d in rows:
        eps = d.get("episodes") or {}
        if not eps:
            continue
        tmdb = str(d.get("tmdb") or "").strip()
        clean = clean_title(d.get("title") or "")
        is_dub = bool(re.search(r"\bDublado\s*$", clean, re.I))
        disp = re.sub(r"\s*Dublado\s*$", "", clean, flags=re.I).strip()
        image = d.get("image_url") or ""
        base = tmdb[:-1] if (is_dub and tmdb.endswith("1")) else tmdb
        posts.append({
            "pid": str(pid), "tmdb": tmdb, "disp": disp, "norm": norm_title(disp),
            "is_dub": is_dub, "poster": image.replace("/w185/", "/w500/") if image else "",
            "seasons": build_seasons(eps, tmdb), "count": episode_count(eps),
            "anime": tmdb in anime_ids or (is_dub and base in anime_ids),
        })

    groups = {}
    for p in posts:
        if p["is_dub"]:
            continue
        gk = (p["tmdb"], p["norm"])
        g = groups.get(gk)
        if not g:
            groups[gk] = {"primary": p, "audios": {"Legendado": p}}
        elif p["count"] > g["audios"]["Legendado"]["count"]:
            g["primary"] = p
            g["audios"]["Legendado"] = p

    standalone = {}
    for p in posts:
        if not p["is_dub"]:
            continue
        target = None
        if p["tmdb"].endswith("1"):
            base_tmdb = p["tmdb"][:-1]
            cands = [g for (tmdb, _), g in groups.items() if tmdb == base_tmdb]
            if cands:
                same = [g for g in cands if g["primary"]["norm"] == p["norm"]]
                target = (same or cands)[0]
        if target:
            cur = target["audios"].get("Dublado")
            if not cur or p["count"] > cur["count"]:
                target["audios"]["Dublado"] = p
            continue
        dk = (p["tmdb"], p["norm"])
        g = standalone.get(dk)
        if not g:
            standalone[dk] = {"primary": p, "audios": {"Dublado": p}}
        elif p["count"] > g["audios"]["Dublado"]["count"]:
            g["primary"] = p
            g["audios"]["Dublado"] = p
    return list(groups.values()) + list(standalone.values())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(ROOT, "data"))
    ap.add_argument("--max-posts", type=int, default=None)
    args = ap.parse_args()

    anime_ids = load_anime_ids()
    posts = fetch_posts(args.max_posts)
    print(f"[posts] {len(posts)} posts", flush=True)
    episodes = fetch_episodes(posts)
    groups = group_posts(list(episodes.items()), anime_ids)

    used = set()
    titles = []
    episodes = {}
    total_links = 0
    for g in groups:
        primary = g["primary"]
        name = primary["disp"]
        if not name:
            continue
        unique, n = name, 2
        while unique in used:
            unique = f"{name} ({n})"
            n += 1
        used.add(unique)
        audios = {}
        for label in ("Legendado", "Dublado"):
            p = g["audios"].get(label)
            if p and p["seasons"]:
                audios[label] = p["seasons"]
                total_links += sum(len(season) for season in p["seasons"].values())
        if not audios:
            continue
        key = primary["pid"]
        episodes[key] = audios
        titles.append({
            "name": unique,
            "tmdb": primary["tmdb"],
            "poster": primary["poster"],
            "anime": primary["anime"],
            "key": key,
            "file": f"data/ep/t{key}.js",
            "audios": list(audios.keys()),
        })
    titles.sort(key=lambda t: norm_title(t["name"]))
    write_catalog(args.out, titles, episodes)
    anime = sum(1 for t in titles if t["anime"])
    print(f"ok: {len(titles)} títulos ({anime} animes, {len(titles)-anime} séries), "
          f"{total_links} links", flush=True)


def dump(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def write_js(path, text):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


# Igual ao slug()/firstLetter() do app.js.
def first_letter(name):
    s = unicodedata.normalize("NFD", name.lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    c = (re.sub(r"[^a-z0-9]+", "_", s).strip("_") or " ")[0]
    return c.upper() if "a" <= c <= "z" else "#"


def write_catalog(out, titles, episodes):
    cat_dir, ep_dir = os.path.join(out, "cat"), os.path.join(out, "ep")
    os.makedirs(cat_dir, exist_ok=True)
    shutil.rmtree(ep_dir, ignore_errors=True)
    os.makedirs(ep_dir)
    for key, audios in episodes.items():
        f = f"data/ep/t{key}.js"
        write_js(os.path.join(ep_dir, f"t{key}.js"),
                 f"(window.PONYFLIX_EP = window.PONYFLIX_EP || {{}})[{dump(f)}] = {dump({key: audios})};\n")

    letters = collections.defaultdict(list)
    counts = {"anime": collections.Counter(), "live": collections.Counter()}
    for t in titles:
        L = first_letter(t["name"])
        letters[L].append(t)
        counts["anime" if t["anime"] else "live"][L] += 1
    for name in os.listdir(cat_dir):                  # letras que sumiram
        if name not in ("index.js", "featured.js"):
            os.remove(os.path.join(cat_dir, name))
    for L, lst in letters.items():
        fname = "num" if L == "#" else L
        write_js(os.path.join(cat_dir, f"{fname}.js"),
                 f"(window.PONYFLIX_CAT = window.PONYFLIX_CAT || {{}})[{dump(L)}] = {dump(lst)};\n")
    write_js(os.path.join(cat_dir, "index.js"),
             '// Quantos títulos cada letra tem por categoria (gerado). Arquivos: data/cat/<LETRA>.js ("#" = num.js)\n'
             f"window.PONYFLIX_CAT_INDEX = {dump({k: dict(v) for k, v in counts.items()})};\n")

    # Destaques: mesmos nomes do featured.js atual, com os dados novos.
    feat_path = os.path.join(cat_dir, "featured.js")
    old = {}
    if os.path.exists(feat_path):
        m = re.search(r"=\s*(\{.*\});", open(feat_path, encoding="utf-8").read(), re.S)
        old = json.loads(m.group(1)) if m else {}
    by_name = {t["name"]: t for t in titles}
    featured = {cat: [by_name[x["name"]] for x in old.get(cat, []) if x["name"] in by_name]
                for cat in ("anime", "live")}
    write_js(feat_path,
             "// Títulos da tela inicial (a lista que existia antes do catálogo). Gerado.\n"
             f"window.PONYFLIX_FEATURED = {dump(featured)};\n")


if __name__ == "__main__":
    main()
