// scan_5ky.cpp - tim seed trung >= MIN_HITS ky tren TOAN BO lich su, chi co tham so D1 (ky dau tien cua seed).
//   Mega 6/45: g++ -DMEGA ... ; Lotto 5/35 (+ so dac biet): khong dinh nghia MEGA.
// Voi D1: moi seed trung ky D1 ung voi 1 k: mixed = rank1 + C*k -> seed = (inv_mix(mixed) - D1*M2) * M1^-1.
// Moi seed trung D1: dem hit o cac ky sau D1 (ky truoc D1 co hit -> loai de D1 luon la hit DAU, khong trung lap giua cac D1). Ghi neu tong hit >= MIN_HITS.
// Khong con tham so d2. Chi phi ~ (so seed trung D1) x (so ky sau D1): Mega ~1.5e3 gio-nhan khi D1 = 1; Lotto ~2e3 gio-nhan.
// Dung: ./scan_5ky DRAWS_RANK.txt D1 K_BEGIN K_END THREADS OUT.txt [MIN_HITS=5] [TIME_LIMIT_SEC=0]
// TIME_LIMIT_SEC > 0: het gio thi DUNG (moi luong xong khoi dang xu ly) va in 'NEXT_K=<k>': phan [kb, NEXT_K) da xong, phan [NEXT_K, ke) chua quet (de chay tiep, khong mat/khong trung).
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include <thread>
#include <atomic>
#include <mutex>
#include <chrono>
#include <fstream>
#include <map>
#include <algorithm>
using u64 = uint64_t;
constexpr u64 M1 = 0x9E3779B97F4A7C15ULL, M2 = 0xD1B54A32D192ED03ULL, M3 = 0xBF58476D1CE4E5B9ULL, M4 = 0x94D049BB133111EBULL;
#ifdef MEGA
constexpr u64 C = 8145060ULL;
#else
constexpr u64 C = 324632ULL;
#endif
static inline u64 mix64(u64 x) { x ^= x >> 30; x *= M3; x ^= x >> 27; x *= M4; x ^= x >> 31; return x; }
static u64 inv_mul(u64 a) { u64 x = a; for (int i = 0; i < 6; i++) x *= 2 - a * x; return x; }
static inline u64 inv_xs(u64 y, int s) { u64 x = y; for (int t = s; t < 64; t += s) x ^= y >> t; return x; }
static u64 M3I, M4I, M1I;
static inline u64 inv_mix(u64 y) { y = inv_xs(y, 31); y *= M4I; y = inv_xs(y, 27); y *= M3I; y = inv_xs(y, 30); return y; }
struct Draw { int id; u64 rank; int sp; };
static inline bool hit(const Draw& d, u64 seed) {
    u64 mx = mix64(seed * M1 + (u64)d.id * M2);
    if (mx % C != d.rank) return false;
#ifdef MEGA
    return true;
#else
    return mix64(mx) % 12 == (u64)(d.sp - 1);
#endif
}
int main(int argc, char** argv) {
    if (argc < 7) { fprintf(stderr, "Dung: %s DRAWS_RANK.txt D1 K_BEGIN K_END THREADS OUT.txt [MIN_HITS=5]\n", argv[0]); return 1; }
    M3I = inv_mul(M3); M4I = inv_mul(M4); M1I = inv_mul(M1);
    for (u64 t : {1ULL, 12345ULL, 0xDEADBEEFCAFEBABEULL, ~0ULL}) if (inv_mix(mix64(t)) != t || t * M1 * M1I != t) { fprintf(stderr, "LOI phep dao\n"); return 2; }
    std::vector<Draw> draws; std::map<int, Draw> byid;
    { std::ifstream f(argv[1]); Draw d; while (f >> d.id >> d.rank >> d.sp) { draws.push_back(d); byid[d.id] = d; } }
    std::sort(draws.begin(), draws.end(), [](const Draw& x, const Draw& y) { return x.id < y.id; });
    int D1 = atoi(argv[2]); u64 kb = strtoull(argv[3], 0, 10), ke = strtoull(argv[4], 0, 10); int nt = atoi(argv[5]); int minhits = argc > 7 ? atoi(argv[7]) : 5; double tlimit = argc > 8 ? atof(argv[8]) : 0;
    Draw a = byid.at(D1); u64 Ktot = (~0ULL - a.rank) / C + 1; if (ke == 0 || ke > Ktot) ke = Ktot;
    std::vector<Draw> before, after; for (auto& d : draws) { if (d.id < D1) before.push_back(d); else if (d.id > D1) after.push_back(d); }
    fprintf(stderr, "d1=%d | K_total=%llu | chay k=[%llu,%llu) | %zu ky sau d1, can >= %d hit\n", D1, (unsigned long long)Ktot, (unsigned long long)kb, (unsigned long long)ke, after.size(), minhits);
    const u64 offd1 = (u64)D1 * M2; std::atomic<u64> next(kb), cand(0), rej(0); std::mutex mu; std::ofstream out(argv[6]);
    std::map<int, u64> hist; const u64 CH = 1 << 20; auto t0 = std::chrono::steady_clock::now();
    std::atomic<bool> stop(false);
    auto work = [&]() {
        u64 lc = 0, lrej = 0; std::map<int, u64> lh;
        for (;;) {
            if (stop.load()) break;
            if (tlimit > 0 && std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count() > tlimit) { stop = true; break; }
            u64 s = next.fetch_add(CH); if (s >= ke) break; u64 e = s + CH < ke ? s + CH : ke;
            for (u64 k = s; k < e; k++) {
                u64 mixed = a.rank + C * k;
#ifndef MEGA
                if (mix64(mixed) % 12 != (u64)(a.sp - 1)) continue;          // so dac biet ky d1
#endif
                u64 seed = (inv_mix(mixed) - offd1) * M1I; lc++;
                bool ok = true; for (auto& d : before) if (hit(d, seed)) { ok = false; break; }
                if (!ok) { lrej++; continue; }
                int hits = 1; std::vector<int> hl{D1};
                const size_t n = after.size();
                for (size_t i = 0; i < n; i++) {
                    if (hits + (int)(n - i) < minhits) break;                  // khong con du ky de dat MIN_HITS
                    if (hit(after[i], seed)) { hits++; hl.push_back(after[i].id); }
                }
                lh[hits]++;
                if (hits >= minhits) { std::lock_guard<std::mutex> g(mu); out << seed << " " << hits << " "; for (size_t i = 0; i < hl.size(); i++) out << (i ? "," : "") << hl[i]; out << "\n"; out.flush(); }
            }
        }
        cand += lc; rej += lrej; std::lock_guard<std::mutex> g(mu); for (auto& p : lh) hist[p.first] += p.second;
    };
    std::vector<std::thread> th; for (int i = 0; i < nt; i++) th.emplace_back(work);
    std::thread prog([&]() {                                                        // log tien do moi 10 phut
        for (;;) { for (int i = 0; i < 600; i++) { std::this_thread::sleep_for(std::chrono::seconds(1)); if (stop.load() || next.load() >= ke) return; }
            double sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(); u64 n = next.load() < ke ? next.load() : ke;
            fprintf(stderr, "tien do: %.2f%% (%llu/%llu k) sau %.0f phut\n", 100.0 * (n - kb) / (ke - kb), (unsigned long long)(n - kb), (unsigned long long)(ke - kb), sec / 60); } });
    for (auto& t : th) t.join(); stop = true; prog.join();
    double sec = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    { u64 nk = next.load() < ke ? next.load() : ke; printf("k=[%llu,%llu) | seed trung d1: %llu | loai (co hit truoc d1): %llu | %.1fs (%.3f trieu k/s)\n", (unsigned long long)kb, (unsigned long long)nk, (unsigned long long)cand.load(), (unsigned long long)rej.load(), sec, (nk - kb) / sec / 1e6); }
    { u64 nk = next.load() < ke ? next.load() : ke; printf("NEXT_K=%llu (hoan tat %s)\n", (unsigned long long)nk, nk >= ke ? "toan bo phan" : "mot phan - het gio"); }
    printf("Phan bo so hit (tren %zu ky) cua seed hop le (chi dem day du khi du MIN_HITS):", draws.size()); for (auto& p : hist) printf(" %d:%llu", p.first, (unsigned long long)p.second); printf("\n");
    return 0;
}
