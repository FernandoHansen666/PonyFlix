#!/usr/bin/env python3
"""Gera os dados do EmbedMovies (embedmovies.org) usados pelo PonyFlix.

- data/em/sNN.js: séries/animes/doramas que existem lá ({tmdb: temporadas}),
  divididos em 32 arquivos por tmdb % 32 (o app só carrega o do título aberto).
  Esses títulos tocam pelo player do myembed.biz; o resto segue no meusdoramas.
- data/filmes/<LETRA>.js + index.js + featured.js: catálogo de filmes
  (mesmo formato de data/cat, para a página filmes.html).

Uso: python tools/build-embedmovies.py [--out DIR] [--max-pages N]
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

API = "https://embedmovies.org/inc/Ajax.php"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
POSTER = "https://image.tmdb.org/t/p/w500"
BUCKETS = 32
FEATURED = 60


def fetch_page(kind, page, tries=4):
    body = urllib.parse.urlencode({"type": kind, "page": page}).encode()
    req = urllib.request.Request(API, data=body, headers={
        "User-Agent": UA, "X-Requested-With": "XMLHttpRequest",
        "Content-Type": "application/x-www-form-urlencoded",
    })
    for i in range(tries):
        try:
            with urllib.request.urlopen(req, timeout=30) as res:
                return json.loads(res.read().decode("utf-8"))
        except Exception:
            if i == tries - 1:
                raise
            time.sleep(2 * (i + 1))


def fetch_all(kind, max_pages=None):
    first = fetch_page(kind, 1)
    total = int(first.get("total_pages") or 1)
    if max_pages:
        total = min(total, max_pages)
    items = list(first.get("results") or [])
    with cf.ThreadPoolExecutor(max_workers=4) as ex:
        for i, data in enumerate(ex.map(lambda p: fetch_page(kind, p), range(2, total + 1)), 2):
            items.extend(data.get("results") or [])
            if i % 50 == 0:
                print(f"[{kind}] página {i}/{total}", flush=True)
    print(f"[{kind}] {len(items)} itens", flush=True)
    return items


def pick(obj):
    if isinstance(obj, dict):
        for k in ("pt", "en"):
            if isinstance(obj.get(k), str) and obj[k].strip():
                return obj[k].strip()
        for v in obj.values():
            if isinstance(v, str) and v.strip():
                return v.strip()
    return ""


# Igual ao slug()/firstLetter() do app.js.
def slug(name):
    s = unicodedata.normalize("NFD", name.lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"[^a-z0-9]+", "_", s).strip("_")


def first_letter(name):
    c = (slug(name) or " ")[0]
    return c.upper() if "a" <= c <= "z" else "#"


def letter_file(letter):
    return "num" if letter == "#" else letter


def write_js(path, text):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def dump(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def build_series(items, out):
    buckets = collections.defaultdict(dict)
    for it in items:
        tmdb = it.get("tmdb_id") or (it.get("external_ids") or {}).get("tmdb")
        if not tmdb or it.get("is_adult"):
            continue
        buckets[f"s{int(tmdb) % BUCKETS:02d}"][str(tmdb)] = int(it.get("season_count") or 0)
    em_dir = os.path.join(out, "em")
    shutil.rmtree(em_dir, ignore_errors=True)
    os.makedirs(em_dir)
    for name in (f"s{i:02d}" for i in range(BUCKETS)):
        write_js(os.path.join(em_dir, f"{name}.js"),
                 f"(window.PONYFLIX_EM = window.PONYFLIX_EM || {{}})[{dump(name)}] = {dump(buckets.get(name, {}))};\n")
    total = sum(len(b) for b in buckets.values())
    print(f"ok: {total} séries/animes/doramas em {em_dir}", flush=True)


def build_movies(items, out):
    seen, movies = set(), []
    for it in items:
        if it.get("is_adult") or not it.get("embed"):
            continue
        key = it.get("id") or it.get("embed")
        if key in seen:
            continue
        seen.add(key)
        name = pick(it.get("title"))
        if not name:
            continue
        poster = (it.get("images") or {}).get("poster")
        movies.append({
            "name": name,
            "year": (it.get("release_date") or "")[:4],
            "tmdb": str(it.get("tmdb_id") or ""),
            "poster": POSTER + poster if poster else "",
            "embed": it["embed"],
            "pop": it.get("popularity") or 0,
        })

    # Nomes repetidos ganham o ano (e um número, se ainda repetir).
    count = collections.Counter(m["name"] for m in movies)
    used = set()
    for m in movies:
        name = m["name"]
        if count[name] > 1 and m["year"]:
            name = f"{name} ({m['year']})"
        unique, n = name, 2
        while unique in used:
            unique = f"{name} ({n})"
            n += 1
        used.add(unique)
        m["name"] = unique

    def entry(m):
        return {"name": m["name"], "tmdb": m["tmdb"], "poster": m["poster"], "anime": False, "embed": m["embed"]}

    letters = collections.defaultdict(list)
    for m in movies:
        letters[first_letter(m["name"])].append(m)
    fdir = os.path.join(out, "filmes")
    shutil.rmtree(fdir, ignore_errors=True)
    os.makedirs(fdir)
    counts = {}
    for letter, lst in letters.items():
        lst.sort(key=lambda m: slug(m["name"]))
        counts[letter] = len(lst)
        write_js(os.path.join(fdir, f"{letter_file(letter)}.js"),
                 f"(window.PONYFLIX_CAT = window.PONYFLIX_CAT || {{}})[{dump(letter)}] = {dump([entry(m) for m in lst])};\n")
    write_js(os.path.join(fdir, "index.js"),
             "// Quantos filmes cada letra tem (gerado por tools/build-embedmovies.py).\n"
             f"window.PONYFLIX_CAT_INDEX = {dump({'movie': counts})};\n")
    top = sorted(movies, key=lambda m: -m["pop"])[:FEATURED]
    write_js(os.path.join(fdir, "featured.js"),
             "// Filmes da tela inicial: os mais populares (gerado).\n"
             f"window.PONYFLIX_FEATURED = {dump({'movie': [entry(m) for m in top]})};\n")
    print(f"ok: {len(movies)} filmes em {len(letters)} letras em {fdir}", flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(ROOT, "data"))
    ap.add_argument("--max-pages", type=int, default=None, help="limite de páginas por tipo (teste)")
    args = ap.parse_args()

    series = []
    for kind in ("tv", "anime", "dorama"):
        series.extend(fetch_all(kind, args.max_pages))
    build_series(series, args.out)
    build_movies(fetch_all("movie", args.max_pages), args.out)


if __name__ == "__main__":
    main()
