#!/usr/bin/env python3
"""
du_doan_k.py - Tao du doan Lotto 5/35 hoac Mega 6/45 theo quy trinh "K cap / ve con lai R".

Moi VONG: chon K cap (tu cac cap seed tren Release, chi dung cap co d2 < ky dich),
loai moi ve ma seed cua K cap do sinh ra cho ky dich -> phan con lai la R cua vong do.
Tuy chon --fixed F: F cap CO DINH (chon ngau nhien 1 lan, giu moi vong) + (K-F) cap ngau nhien moi vong.

CANH BAO: backtest tren du lieu that cho thay quy tac nay KHONG hon chon ngau nhien.
Moi ve chi co xac suat 1/3,895,584 (Lotto) hoac 1/8,145,060 (Mega). Khong dam bao trung.

Chay:  python du_doan_k.py --game lotto535 --k 32
       python du_doan_k.py --game mega --k 400 --fixed 10 --rounds 3
Can: numpy, pandas. Doc data/all.csv (Lotto) hoac data/mega_all.csv (Mega) de biet ky ke tiep.
"""
import argparse, csv, json, os, re, subprocess, sys, time, urllib.request
from math import comb
from concurrent.futures import ThreadPoolExecutor
import numpy as np, pandas as pd

M1 = np.uint64(0x9E3779B97F4A7C15); M2 = 0xD1B54A32D192ED03
M3 = np.uint64(0xBF58476D1CE4E5B9); M4 = np.uint64(0x94D049BB133111EB)

def _mix(x):
    x = x ^ (x >> np.uint64(30)); x = x * M3; x = x ^ (x >> np.uint64(27)); x = x * M4
    return x ^ (x >> np.uint64(31))

def tickets_of(seeds, draw, lotto):
    with np.errstate(over='ignore'):
        m = _mix(seeds * M1 + np.uint64((draw * M2) & ((1 << 64) - 1)))
        if lotto:
            r = (m % np.uint64(324632)).astype(np.int64) * 12 + (_mix(m) % np.uint64(12)).astype(np.int64)
        else:
            r = (m % np.uint64(8145060)).astype(np.int64)
    return np.unique(r).astype(np.int32)

def unrank(r, k):
    out = []
    for j in range(k, 0, -1):
        x = j - 1
        while comb(x + 1, j) <= r: x += 1
        out.append(x + 1); r -= comb(x, j)
    return sorted(out)

def fmt(v, lotto):
    if lotto:
        r, sp = divmod(int(v), 12)
        return '-'.join(f'{x:02d}' for x in unrank(r, 5)) + f' + {sp + 1:02d}'
    return '-'.join(f'{x:02d}' for x in unrank(int(v), 6))

def next_draw(game):
    path = 'data/all.csv' if game == 'lotto535' else 'data/mega_all.csv'
    ids = []
    for r in csv.DictReader(open(path, encoding='utf-8', newline='')):
        if game == 'lotto535' and r.get('product') not in (None, '', 'lotto535'): continue
        d = (r.get('draw_id') or '').strip()
        if d.isdigit(): ids.append(int(d))
    return max(ids) + 1

def list_pairs(repo, tag, lotto):
    url = f'https://github.com/{repo}/releases/expanded_assets/{tag}'
    html = urllib.request.urlopen(url, timeout=60).read().decode('utf-8', 'ignore')
    pat = r'first2_(\d+)_(\d+)\.txt\.gz' if lotto else r'first2_mega_(\d+)_(\d+)\.txt\.gz'
    return sorted({(int(a), int(b)) for a, b in re.findall(pat, html)})

def fetch(p, repo, tag, lotto, cache):
    out = f'{cache}/{p[0]}_{p[1]}.npy'
    if os.path.exists(out): return
    name = f'first2_{p[0]}_{p[1]}.txt.gz' if lotto else f'first2_mega_{p[0]}_{p[1]}.txt.gz'
    gz = f'{cache}/{p[0]}_{p[1]}.gz'
    for t in range(4):
        try:
            urllib.request.urlretrieve(f'https://github.com/{repo}/releases/download/{tag}/{name}', gz); break
        except Exception:
            time.sleep(2 + 3 * t)
    else:
        raise RuntimeError(f'khong tai duoc {name}')
    d = pd.read_csv(gz, sep=' ', header=None, usecols=[0, 1], dtype={0: np.uint64, 1: np.int32}, engine='c')
    np.save(out, d[0].to_numpy()[d[1].to_numpy() >= 2]); os.remove(gz)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--game', choices=['lotto535', 'mega'], required=True)
    ap.add_argument('--k', type=int, required=True, help='tong so cap moi vong')
    ap.add_argument('--fixed', type=int, default=0, help='so cap co dinh (trong K)')
    ap.add_argument('--rounds', type=int, default=1)
    ap.add_argument('--seed', type=int, default=None, help='hat giong ngau nhien (mac dinh = ma ky)')
    ap.add_argument('--draw', type=int, default=None, help='ma ky dich (mac dinh = ky ke tiep tu CSV)')
    ap.add_argument('--repo', default=os.environ.get('RELEASE_REPO', 'thuantn005/lotto-scan'))
    ap.add_argument('--cache', default='seeds_cache')
    ap.add_argument('--out-dir', default='du_doan')
    ap.add_argument('--skip-if-exists', action='store_true', help='bo qua neu da co file du doan cho ky nay')
    ap.add_argument('--max-list', type=int, default=500, help='so ve toi da ghi cho moi vong')
    a = ap.parse_args()
    lotto = a.game == 'lotto535'; CT = 324632 * 12 if lotto else 8145060
    tag = 'lotto535-inverse-archive' if lotto else 'mega-inverse-archive'
    N = a.draw or next_draw(a.game); seed = a.seed if a.seed is not None else N
    os.makedirs(a.cache, exist_ok=True); os.makedirs(a.out_dir, exist_ok=True)
    if a.skip_if_exists and os.path.exists(f'{a.out_dir}/{a.game}_{N}.txt'):
        print(f'da co {a.out_dir}/{a.game}_{N}.txt -> bo qua'); return
    pairs = [p for p in list_pairs(a.repo, tag, lotto) if p[1] < N]; M = len(pairs)
    if a.fixed > a.k or a.k > M: sys.exit(f'K={a.k}, fixed={a.fixed} khong hop le voi M={M} cap')
    print(f'{a.game} ky {N}: M={M} cap, K={a.k} (co dinh {a.fixed}), {a.rounds} vong, seed={seed}', flush=True)
    with ThreadPoolExecutor(8) as ex: list(ex.map(lambda p: fetch(p, a.repo, tag, lotto, a.cache), pairs))
    T = [tickets_of(np.load(f'{a.cache}/{p[0]}_{p[1]}.npy'), N, lotto) for p in pairs]
    rng = np.random.default_rng(seed)
    F = sorted(rng.choice(M, a.fixed, replace=False).tolist()) if a.fixed else []
    rest = [i for i in range(M) if i not in set(F)]
    union_R = np.zeros(CT, dtype=bool); lines = []
    for r in range(1, a.rounds + 1):
        S = F + sorted(rng.choice(rest, a.k - a.fixed, replace=False).tolist())
        cov = np.zeros(CT, dtype=bool)
        for i in S: cov[T[i]] = True
        R = np.flatnonzero(~cov); union_R[R] = True
        print(f'  vong {r}: R = {len(R):,} ve', flush=True)
        lines.append(f'# VONG {r}: R = {len(R)} ve | cap chon: ' + ','.join(f'{pairs[i][0]}_{pairs[i][1]}' for i in S))
        for v in R[:a.max_list]: lines.append(fmt(v, lotto) + f' | vong{r}')
        if len(R) > a.max_list: lines.append(f'# ... con {len(R) - a.max_list} ve nua (da cat theo --max-list)')
    name = f'{a.out_dir}/{a.game}_{N}.txt'
    hdr = [f'# Ky {N} ({a.game}): du doan theo K={a.k} cap/vong (co dinh {a.fixed}), {a.rounds} vong, M={M} cap, seed={seed}',
           f'# R hop cac vong: {int(union_R.sum()):,} ve / {CT:,} to hop',
           '# CANH BAO: khong quy tac nao hon ngau nhien; moi ve chi co xac suat ' + (f'1/{CT:,}'), '# ve | vong']
    open(name, 'w').write('\n'.join(hdr + lines) + '\n'); print('da ghi', name)

if __name__ == '__main__':
    main()
