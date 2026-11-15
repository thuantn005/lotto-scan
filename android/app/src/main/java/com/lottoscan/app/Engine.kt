package com.lottoscan.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Cau hinh tung loai xo so. Gioi han so cap: Lotto 40, Mega 400. */
class Game(
    val key: String,          // "lotto535" | "mega" (khop ten file trong chon_cap/ va Release)
    val label: String,
    val maxPairs: Int,
    var tag: String,          // tag Release chua first2_*.txt.gz (sua duoc trong Cai dat)
    val filePrefix: String,
    val isLotto: Boolean
) {
    val mod: Long = if (isLotto) 324632L else 8145060L          // C(35,5) | C(45,6)
    val total: Long = if (isLotto) 3895584L else 8145060L       // so ve co the (Lotto: 5 so + so dac biet 1..12)
    fun fileName(a: Int, b: Int) = "$filePrefix${a}_$b.txt.gz"

    companion object {
        val LOTTO = Game("lotto535", "Lotto 5/35 + ĐB", 40, "lotto535-inverse-archive", "first2_", true)
        val MEGA = Game("mega", "Mega 6/45", 400, "mega-inverse-archive", "first2_mega_", false)
    }
}

/** 1 cap (d1,d2) trong lich su: so seed, cac ky cap da sinh dung ve that. */
class PairInfo(val a: Int, val b: Int, val n: Long, val cov: List<Int>, val thru: Int) {
    val id: String get() = "${a}_$b"
    /** P(it nhat 1 seed cua cap sinh dung ve that cua 1 ky) = 1-(1-1/T)^n */
    fun pTrung(total: Long): Double = 1.0 - Math.exp(n.toDouble() * Math.log1p(-1.0 / total.toDouble()))
}

class LongBuf(cap: Int = 1024) {
    var a = LongArray(cap)
    var n = 0
    fun add(v: Long) {
        if (n == a.size) a = a.copyOf(n * 2)
        a[n++] = v
    }
}

private val M1 = 0x9E3779B97F4A7C15UL.toLong()
private val M2 = 0xD1B54A32D192ED03UL.toLong()
private val M3 = 0xBF58476D1CE4E5B9UL.toLong()
private val M4 = 0x94D049BB133111EBUL.toLong()

object Engine {
    // ---------- hash + sinh ve (khop chon_cap_release.py: tid) ----------
    fun mix(v: Long): Long {
        var x = v
        x = x xor (x ushr 30); x *= M3
        x = x xor (x ushr 27); x *= M4
        return x xor (x ushr 31)
    }

    /** id ve cua seed o ky `draw`. Lotto: rank*12 + (dac biet-1). Mega: rank. */
    fun ticketId(g: Game, seed: Long, draw: Int): Long {
        val m = mix(seed * M1 + draw.toLong() * M2)
        val r = java.lang.Long.remainderUnsigned(m, g.mod)
        return if (g.isLotto) r * 12 + java.lang.Long.remainderUnsigned(mix(m), 12L) else r
    }

    private fun binom(n: Int, k: Int): Long {
        if (k < 0 || k > n) return 0L
        var r = 1L
        for (i in 1..k) r = r * (n - k + i) / i
        return r
    }

    private val BIN = Array(46) { n -> LongArray(7) { k -> binom(n, k) } }

    fun decode(g: Game, id: Long): String {
        val k0 = if (g.isLotto) 5 else 6
        var rem = if (g.isLotto) id / 12 else id
        val nums = IntArray(k0)
        for (k in k0 downTo 1) {
            var x = k - 1
            while (BIN[x + 1][k] <= rem) x++
            nums[k0 - k] = x + 1
            rem -= BIN[x][k]
        }
        nums.sort()
        val sb = StringBuilder()
        for (i in 0 until k0) {
            if (i > 0) sb.append('-')
            if (nums[i] < 10) sb.append('0')
            sb.append(nums[i])
        }
        if (g.isLotto) {
            val sp = (id % 12).toInt() + 1
            sb.append(" + ")
            if (sp < 10) sb.append('0')
            sb.append(sp)
        }
        return sb.toString()
    }

    // ---------- doc seed tu file first2_*.txt.gz (da giai nen): "seed hits ky,ky,.." ----------
    /** Giu seed co hits >= minHits (giong seeds_of trong chon_cap_release.py). Seed la so 64-bit khong dau (tran so la dung). */
    fun readSeeds(ins: InputStream, minHits: Int = 2): LongBuf {
        val out = LongBuf(1 shl 18)
        val buf = ByteArray(1 shl 16)
        var st = 0          // 0: doc seed, 1: khoang trang, 2: doc hits, 3: bo phan con lai cua dong
        var seed = 0L; var hits = 0
        var hasSeed = false; var hasHits = false
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val c = buf[i].toInt()
                if (c == 10) {
                    if (hasSeed && hasHits && hits >= minHits) out.add(seed)
                    st = 0; seed = 0L; hits = 0; hasSeed = false; hasHits = false
                    continue
                }
                if (c == 13) continue
                when (st) {
                    0 -> if (c in 48..57) { seed = seed * 10 + (c - 48); hasSeed = true }
                         else if (c == 32 || c == 9) { if (hasSeed) st = 1 }
                         else { st = 3; hasSeed = false }
                    1 -> if (c in 48..57) { hits = hits * 10 + (c - 48); hasHits = true; st = 2 }
                         else if (c != 32 && c != 9) st = 3
                    2 -> if (c in 48..57) hits = hits * 10 + (c - 48) else st = 3
                    else -> {}
                }
            }
        }
        if (hasSeed && hasHits && hits >= minHits) out.add(seed)
        return out
    }

    // ---------- cache seed tren may ----------
    fun cacheFile(dir: File, g: Game, p: PairInfo): File = File(File(dir, "seeds/${g.key}"), "${p.id}.bin")

    fun cacheBytes(dir: File): Long {
        var s = 0L
        File(dir, "seeds").walkTopDown().forEach { if (it.isFile) s += it.length() }
        return s
    }

    fun clearCache(dir: File) { File(dir, "seeds").deleteRecursively() }

    fun writeSeeds(f: File, b: LongBuf) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        val bb = ByteBuffer.allocate(8 * 8192).order(ByteOrder.LITTLE_ENDIAN)
        FileOutputStream(tmp).use { os ->
            var i = 0
            while (i < b.n) {
                val m = minOf(8192, b.n - i)
                bb.clear()
                for (j in 0 until m) bb.putLong(b.a[i + j])
                os.write(bb.array(), 0, m * 8)
                i += m
            }
        }
        if (!tmp.renameTo(f)) { tmp.delete(); throw IOException("Không ghi được cache ${f.name}") }
    }

    /** Danh dau (loai) ve cua moi seed trong file cache o ky `draw`. Tra ve so seed da doc. */
    fun mark(g: Game, f: File, draw: Int, bits: LongArray): Int {
        val buf = ByteArray(8 * 8192)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        var total = 0
        FileInputStream(f).use { ins ->
            while (true) {
                var got = 0
                while (got < buf.size) {
                    val r = ins.read(buf, got, buf.size - got)
                    if (r < 0) break
                    got += r
                }
                if (got == 0) break
                val cnt = got / 8
                for (j in 0 until cnt) {
                    val id = ticketId(g, bb.getLong(j * 8), draw)
                    val w = (id ushr 6).toInt()
                    bits[w] = bits[w] or (1L shl (id and 63L).toInt())
                }
                total += cnt
                if (got < buf.size) break
            }
        }
        return total
    }

    fun newBits(g: Game) = LongArray(((g.total + 63) / 64).toInt())

    fun countFree(g: Game, bits: LongArray): Long {
        var used = 0L
        for (w in bits) used += java.lang.Long.bitCount(w)
        return g.total - used
    }

    /** Duyet cac id con lai theo thu tu tang dan; fn tra false de dung. */
    fun iterateFree(g: Game, bits: LongArray, fn: (Long) -> Boolean) {
        var base = 0L
        for (w in bits) {
            var f = w.inv()
            if (base + 64 > g.total) {
                val valid = (g.total - base).toInt()
                f = if (valid <= 0) 0L else f and ((1L shl valid) - 1)
            }
            while (f != 0L) {
                val t = java.lang.Long.numberOfTrailingZeros(f)
                if (!fn(base + t)) return
                f = f and (f - 1)
            }
            base += 64
        }
    }

    /** Neu con <= want thi lay het, nguoc lai lay `want` ve cach deu nhau. */
    fun sampleFree(g: Game, bits: LongArray, free: Long, want: Int): List<Long> {
        val out = ArrayList<Long>()
        if (free <= 0 || want <= 0) return out
        if (free <= want) { iterateFree(g, bits) { out.add(it); true }; return out }
        var j = 0; var c = 0L; var target = 0L
        iterateFree(g, bits) { id ->
            if (c == target) {
                out.add(id); j++
                if (j >= want) return@iterateFree false
                target = (j.toLong() * (free - 1)) / (want - 1)
            }
            c++
            true
        }
        return out
    }


    // ---------- so ket qua ----------
    /** Bitmask cac so chinh cua ve (bit n = so n). */
    fun mainMask(g: Game, id: Long): Long {
        val k0 = if (g.isLotto) 5 else 6
        var rem = if (g.isLotto) id / 12 else id
        var m = 0L
        for (k in k0 downTo 1) {
            var x = k - 1
            while (BIN[x + 1][k] <= rem) x++
            m = m or (1L shl (x + 1))
            rem -= BIN[x][k]
        }
        return m
    }

    /** id ve cua ket qua that: Lotto = 5 so + so dac biet (r[5]); Mega = 6 so. */
    fun actualId(g: Game, r: IntArray): Long {
        val k = if (g.isLotto) 5 else 6
        val s = r.copyOf(k); s.sort()
        var rank = 0L
        for (i in 0 until k) rank += BIN[s[i] - 1][i + 1]
        return if (g.isLotto) rank * 12 + (r[5] - 1) else rank
    }

    fun validateResult(g: Game, r: List<Int>): String? {
        val k = if (g.isLotto) 5 else 6
        val mx = if (g.isLotto) 35 else 45
        if (r.size != 6) return if (g.isLotto) "Cần 5 số chính + 1 số đặc biệt" else "Cần đúng 6 số"
        val main = r.take(k)
        if (main.any { it < 1 || it > mx } || main.toSet().size != k) return "Số chính phải khác nhau, trong 1..$mx"
        if (g.isLotto && (r[5] < 1 || r[5] > 12)) return "Số đặc biệt phải trong 1..12"
        return null
    }

    /** Tim ket qua ky `draw` trong data/all.csv (Lotto) hoac data/mega_all.csv (Mega). Tra ve 6 so (Lotto: 5 so + DB). */
    fun findResult(csv: String, g: Game, draw: Int): IntArray? {
        val want = if (g.isLotto) "lotto535" else "mega645"
        val n = csv.length
        var i = 0
        val f = ArrayList<String>(6)
        while (i < n) {
            f.clear()
            var idx = 0
            while (i < n) {
                val sb = StringBuilder()
                if (csv[i] == '"') {
                    i++
                    while (i < n) {
                        val c = csv[i]
                        if (c == '"') {
                            if (i + 1 < n && csv[i + 1] == '"') { sb.append('"'); i += 2 } else { i++; break }
                        } else { sb.append(c); i++ }
                    }
                } else {
                    while (i < n && csv[i] != ',' && csv[i] != '\n' && csv[i] != '\r') { sb.append(csv[i]); i++ }
                }
                if (idx < 5) f.add(sb.toString())
                idx++
                if (i < n && csv[i] == ',') { i++; continue }
                while (i < n && (csv[i] == '\r' || csv[i] == '\n')) i++
                break
            }
            if (f.size >= 5 && f[0] == want && f[1].trim().toIntOrNull() == draw) {
                try {
                    val j = JSONObject(f[4])
                    val a = j.getJSONArray("numbers")
                    val out = ArrayList<Int>()
                    for (x in 0 until a.length()) out.add(a.getInt(x))
                    if (g.isLotto) {
                        val sp = j.optJSONArray("special_numbers")
                        if (sp == null || sp.length() < 1) return null
                        out.add(sp.getInt(0))
                    }
                    if (validateResult(g, out) == null) return out.toIntArray()
                } catch (e: Exception) { }
            }
        }
        return null
    }

    /** Cap co seed nao (trong file cache) sinh ra dung id `target` o ky `draw` khong. */
    fun pairHit(g: Game, f: File, draw: Int, target: Long): Boolean {
        val buf = ByteArray(8 * 8192)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        FileInputStream(f).use { ins ->
            while (true) {
                var got = 0
                while (got < buf.size) {
                    val r = ins.read(buf, got, buf.size - got)
                    if (r < 0) break
                    got += r
                }
                if (got == 0) break
                for (j in 0 until got / 8) if (ticketId(g, bb.getLong(j * 8), draw) == target) return true
                if (got < buf.size) break
            }
        }
        return false
    }

    // ---------- doc file lich su cap / goi y ----------
    /** Dong: "d1_d2 | so seed | ky_trung,ky_trung | den ky | tu ky" */
    fun parseHistory(txt: String): List<PairInfo> {
        val res = ArrayList<PairInfo>()
        for (line in txt.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val p = line.split("|").map { it.trim() }
            if (p.size < 4) continue
            val ab = p[0].split("_")
            if (ab.size != 2) continue
            val a = ab[0].toIntOrNull() ?: continue
            val b = ab[1].toIntOrNull() ?: continue
            val n = p[1].toLongOrNull() ?: continue
            val cov = if (p[2] == "-" || p[2].isEmpty()) emptyList() else p[2].split(",").mapNotNull { it.trim().toIntOrNull() }
            val thru = p[3].toIntOrNull() ?: 0
            res.add(PairInfo(a, b, n, cov, thru))
        }
        return res
    }

    /** chon_cap_<game>_<ky>.txt: dong "d1_d2 | P | diem" */
    fun parseSuggested(txt: String): List<String> {
        val res = ArrayList<String>()
        for (line in txt.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val t = line.split("|")[0].trim()
            if (Regex("""\d+_\d+""").matches(t)) res.add(t)
        }
        return res
    }

    // ---------- tu kiem tra (vector tinh bang code Python goc cua du an) ----------
    fun selfTest(): String? {
        val lotto = arrayOf(
            arrayOf("1", "1009", "01-06-07-09-15 + 08"),
            arrayOf("9223372036854775808", "1009", "02-06-08-18-30 + 05"),
            arrayOf("18446744073709551557", "1009", "07-09-15-30-34 + 11"),
            arrayOf("14033250122123111999", "1010", "05-11-12-19-27 + 11")
        )
        val mega = arrayOf(
            arrayOf("1", "1589", "11-17-19-22-40-44"),
            arrayOf("9223372036854775808", "1589", "04-15-16-17-37-42"),
            arrayOf("18446744073709551557", "1590", "11-17-23-24-30-43"),
            arrayOf("14033250122123111999", "1590", "09-19-24-26-39-45")
        )
        for ((g, vs) in listOf(Pair(Game.LOTTO, lotto), Pair(Game.MEGA, mega))) {
            for (v in vs) {
                val got = decode(g, ticketId(g, java.lang.Long.parseUnsignedLong(v[0]), v[1].toInt()))
                if (got != v[2]) return "Tự kiểm tra lỗi (${g.key}, seed ${v[0]}, kỳ ${v[1]}): ra $got, đúng phải là ${v[2]}"
            }
        }
        val t = "18446744073709551557 2 1009,1010\n5 1 7\n12 3 1,2,3\n"
        val s = readSeeds(ByteArrayInputStream(t.toByteArray()))
        if (s.n != 2 || s.a[0] != java.lang.Long.parseUnsignedLong("18446744073709551557") || s.a[1] != 12L)
            return "Tự kiểm tra lỗi: đọc file seed sai"
        return null
    }
}

/** Truy cap GitHub: file trong repo (Contents API) + asset trong Release. */
class Net(private val owner: String, private val repo: String, private val branch: String, private val token: String) {
    private var assetIds: HashMap<String, Long>? = null

    private fun open(url: String, accept: String, sendAuth: Boolean): HttpURLConnection {
        var u = url
        var auth = sendAuth && token.isNotEmpty()
        var hops = 0
        while (true) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", accept)
            c.setRequestProperty("User-Agent", "LottoCapApp")
            if (auth) c.setRequestProperty("Authorization", "Bearer $token")
            c.connectTimeout = 20000; c.readTimeout = 120000
            val code = c.responseCode
            if (code in 300..399 && hops < 6) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect thiếu Location")
                val oldHost = URL(u).host
                c.disconnect()
                u = URL(URL(u), loc).toString()
                if (URL(u).host != oldHost) auth = false      // khong gui token sang may chu khac (S3/CDN)
                hops++
                continue
            }
            if (code != 200) {
                c.disconnect()
                throw IOException("HTTP $code (${URL(u).path.takeLast(60)})")
            }
            return c
        }
    }

    private fun contentsUrl(path: String) = "https://api.github.com/repos/$owner/$repo/contents/$path?ref=${branch.ifEmpty { "main" }}"

    fun ensureRepo() { require(owner.isNotEmpty() && repo.isNotEmpty()) { "Chưa nhập owner / repo (bấm Cài đặt)" } }

    fun text(path: String): String {
        ensureRepo()
        val c = open(contentsUrl(path), "application/vnd.github.raw+json", true)
        return c.inputStream.use { it.bufferedReader().readText() }
    }

    fun listDir(path: String): List<String> {
        ensureRepo()
        val c = open(contentsUrl(path), "application/vnd.github+json", true)
        val arr = JSONArray(c.inputStream.use { it.bufferedReader().readText() })
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
    }

    @Synchronized
    private fun assetId(tag: String, name: String): Long {
        var m = assetIds
        if (m == null) {
            m = HashMap()
            val rel = JSONObject(open("https://api.github.com/repos/$owner/$repo/releases/tags/$tag", "application/vnd.github+json", true)
                .inputStream.use { it.bufferedReader().readText() })
            val rid = rel.getLong("id")
            var page = 1
            while (true) {
                val arr = JSONArray(open("https://api.github.com/repos/$owner/$repo/releases/$rid/assets?per_page=100&page=$page",
                    "application/vnd.github+json", true).inputStream.use { it.bufferedReader().readText() })
                for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); m[o.getString("name")] = o.getLong("id") }
                if (arr.length() < 100) break
                page++
            }
            assetIds = m
        }
        return m[name] ?: throw IOException("Không thấy $name trên Release $tag")
    }

    /** Mo ket noi tai 1 file seed .gz tren Release (public: link truc tiep; co token: qua API asset). */
    fun openPair(g: Game, a: Int, b: Int): HttpURLConnection {
        ensureRepo()
        val name = g.fileName(a, b)
        return if (token.isEmpty())
            open("https://github.com/$owner/$repo/releases/download/${g.tag}/$name", "*/*", false)
        else
            open("https://api.github.com/repos/$owner/$repo/releases/assets/${assetId(g.tag, name)}", "application/octet-stream", true)
    }
}
