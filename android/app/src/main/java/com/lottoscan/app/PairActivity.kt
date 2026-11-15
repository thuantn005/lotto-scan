package com.lottoscan.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

private const val MAX_SHOW = 300      // so ve hien tren man hinh (file .txt luu du tat ca)
private const val REQ_SAVE = 7

private class CancelledException : Exception()

/**
 * Chon cap thu cong: Lotto toi da 40 cap, Mega toi da 400 cap.
 * Voi moi cap da chon: lay cac seed (first2_*.txt.gz tren Release), sinh ve cua ky dich, LOAI cac ve do.
 * VE CON LAI = ve khong seed nao cua cac cap da chon sinh ra.
 */
class PairActivity : Activity() {
    private var game: Game = Game.LOTTO
    private val pairsBy = HashMap<String, List<PairInfo>>()
    private val sugBy = HashMap<String, List<String>>()
    private val selBy = HashMap<String, MutableSet<String>>()
    private var sortMode = 0
    private val sortNames = arrayOf("mới nhất", "cũ nhất", "ít seed nhất", "đã chọn trước")

    @Volatile private var cancel = false
    @Volatile private var busy = false

    private lateinit var pickerView: View
    private lateinit var resultView: View
    private lateinit var tvInfo: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvResult: TextView
    private lateinit var progress: ProgressBar
    private lateinit var etFilter: EditText
    private lateinit var etDraw: EditText
    private lateinit var list: ListView
    private lateinit var btnCompute: Button
    private lateinit var btnCompute2: Button
    private lateinit var btnCancel: Button
    private lateinit var btnLotto: Button
    private lateinit var btnMega: Button
    private lateinit var btnSort: Button
    private lateinit var btnLoad: Button
    private val adapter = PairAdapter()

    private var onResultPage = false
    private var lastBits: LongArray? = null
    private var lastGame: Game = Game.LOTTO
    private var lastDraw = 0
    private var lastFree = 0L
    private var lastPairs: List<String> = emptyList()
    private var lastText = ""
    private var lastPairInfos: List<PairInfo> = emptyList()
    private var lastHeader = ""
    private var lastShown: List<Long> = emptyList()
    private var lastCmp = ""
    private var lastCmpSummary = ""
    private var lastActual: IntArray? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun prefs() = getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private fun sel(): MutableSet<String> = selBy.getOrPut(game.key) { HashSet() }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    private fun status(t: String) = runOnUiThread { tvStatus.text = t }
    private fun prog(v: Int, max: Int) = runOnUiThread { progress.visibility = View.VISIBLE; progress.max = max; progress.progress = v }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Game.LOTTO.tag = prefs().getString("tag_lotto", null)?.ifBlank { null } ?: Game.LOTTO.tag
        Game.MEGA.tag = prefs().getString("tag_mega", null)?.ifBlank { null } ?: Game.MEGA.tag
        game = if (prefs().getString("lastGame", "lotto535") == "mega") Game.MEGA else Game.LOTTO
        buildPicker()
        buildResult()
        setContentView(pickerView)
        loadGame()
    }

    override fun onPause() { saveDraw(); super.onPause() }

    // ================= giao dien =================
    private fun btn(t: String, action: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(dp(4), 0, dp(4), 0); minHeight = 0; minimumHeight = dp(40)
        setOnClickListener { action() }
    }

    private fun row(vararg v: View): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (x in v) r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return r
    }

    private fun full() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun buildPicker() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        root.addView(TextView(this).apply {
            text = "Chọn cặp thủ công → vé còn lại"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTypeface(null, Typeface.BOLD)
        }, full())
        btnLotto = btn("Lotto 5/35 (tối đa 40 cặp)") { switchGame(Game.LOTTO) }
        btnMega = btn("Mega 6/45 (tối đa 400 cặp)") { switchGame(Game.MEGA) }
        root.addView(row(btnLotto, btnMega), full())
        tvInfo = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(0, dp(4), 0, 0) }
        root.addView(tvInfo, full())
        tvStatus = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) }
        root.addView(tvStatus, full())
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE }
        root.addView(progress, full())

        btnLoad = btn("Tải DS cặp") { loadPairs() }
        btnSort = btn("Sắp xếp: mới nhất") { sortMode = (sortMode + 1) % sortNames.size; applyList() }
        root.addView(row(btnLoad, btn("Gợi ý") { pickSuggested() }, btn("Mới nhất") { pickNewest() }), full())
        root.addView(row(btn("Ngẫu nhiên") { pickRandom() }, btn("Bỏ chọn hết") { clearSel() }, btnSort), full())

        etFilter = EditText(this).apply {
            hint = "Lọc cặp (vd 95)"; setSingleLine(true); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { applyList() }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            })
        }
        etDraw = EditText(this).apply {
            hint = "Kỳ đích"; setSingleLine(true); inputType = InputType.TYPE_CLASS_NUMBER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        val fr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fr.addView(etFilter, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fr.addView(etDraw, LinearLayout.LayoutParams(dp(100), ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(fr, full())

        list = ListView(this)
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        btnCompute = btn("TÍNH VÉ CÒN LẠI") { compute(false) }
        btnCompute.setTypeface(null, Typeface.BOLD)
        btnCompute2 = btn("TÍNH + SO KẾT QUẢ") { compute(true) }
        btnCompute2.setTypeface(null, Typeface.BOLD)
        root.addView(row(btnCompute, btnCompute2), full())
        btnCancel = btn("Hủy") { cancel = true; status("Đang hủy...") }
        btnCancel.visibility = View.GONE
        root.addView(row(btn("Cài đặt") { showSettings() }, btnCancel, btn("Xóa cache") { confirmClearCache() }), full())
        pickerView = root
    }

    private fun buildResult() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        tvResult = TextView(this).apply { typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextIsSelectable(true) }
        val sv = ScrollView(this).apply { addView(tvResult) }
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(row(btn("So kết quả (repo)") { compareRepo() }, btn("Nhập KQ tay") { askManual() }), full())
        root.addView(row(btn("Sao chép") { copyResult() }, btn("Lưu .txt (đủ vé)") { saveTxt() }, btn("Quay lại") { showPicker() }), full())
        resultView = root
    }

    private fun showPicker() { onResultPage = false; setContentView(pickerView) }
    private fun showResultPage() { onResultPage = true; setContentView(resultView) }

    /** Ve lai man ket qua: tieu de + (neu da so) phan so ket qua + danh sach ve kem so trung. */
    private fun renderResult() {
        val g = lastGame
        val act = lastActual
        var am = 0L; var sp = 0
        if (act != null) {
            for (i in 0 until (if (g.isLotto) 5 else 6)) am = am or (1L shl act[i])
            if (g.isLotto) sp = act[5]
        }
        val sb = StringBuilder(lastHeader)
        if (lastCmp.isNotEmpty()) sb.append("\n").append(lastCmp).append("\n")
        sb.append("\n")
        lastShown.forEachIndexed { i, id ->
            sb.append("%3d. %s".format(i + 1, Engine.decode(g, id)))
            if (act != null) {
                val m = java.lang.Long.bitCount(Engine.mainMask(g, id) and am)
                sb.append("  → trùng $m số")
                if (g.isLotto && (id % 12).toInt() + 1 == sp) sb.append(" + ĐB")
            }
            sb.append("\n")
        }
        lastText = sb.toString()
        tvResult.text = lastText
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (onResultPage) showPicker() else super.onBackPressed() }

    private fun setBusy(b: Boolean) {
        btnCompute.isEnabled = !b; btnCompute2.isEnabled = !b; btnLoad.isEnabled = !b; btnLotto.isEnabled = !b; btnMega.isEnabled = !b
        btnCancel.visibility = if (b) View.VISIBLE else View.GONE
        if (!b) progress.visibility = View.GONE
    }

    // ================= danh sach cap =================
    private inner class PairAdapter : BaseAdapter() {
        var items: List<PairInfo> = emptyList()
        override fun getCount() = items.size
        override fun getItem(i: Int): Any = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convertView: View?, parent: ViewGroup?): View {
            val cb = (convertView as? CheckBox) ?: CheckBox(this@PairActivity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(dp(4), dp(8), dp(4), dp(8))
                isFocusable = false; isFocusableInTouchMode = false
            }
            val p = items[i]
            val cached = if (Engine.cacheFile(filesDir, game, p).exists()) "  ✓đã tải" else ""
            cb.text = "${p.id}  ·  ${"%,d".format(p.n)} seed  ·  P(trùng) ${"%.1f".format(p.pTrung(game.total) * 100)}%  ·  trùng ${p.cov.size} kỳ$cached"
            cb.isChecked = sel().contains(p.id)
            cb.setOnClickListener { toggle(p) }
            return cb
        }
    }

    private fun toggle(p: PairInfo) {
        val s = sel()
        if (s.contains(p.id)) s.remove(p.id)
        else if (s.size >= game.maxPairs) toast("Tối đa ${game.maxPairs} cặp cho ${game.label}")
        else s.add(p.id)
        saveSel(); updateInfo(); adapter.notifyDataSetChanged()
    }

    private fun applyList() {
        val base = pairsBy[game.key] ?: emptyList()
        val q = etFilter.text.toString().trim()
        val l0 = if (q.isEmpty()) base else base.filter { it.id.contains(q) }
        val s = sel()
        val l = when (sortMode) {
            0 -> l0.sortedWith(compareByDescending<PairInfo> { it.a }.thenByDescending { it.b })
            1 -> l0.sortedWith(compareBy<PairInfo> { it.a }.thenBy { it.b })
            2 -> l0.sortedBy { it.n }
            else -> l0.sortedWith(compareByDescending<PairInfo> { s.contains(it.id) }.thenByDescending { it.a })
        }
        adapter.items = l
        adapter.notifyDataSetChanged()
        btnSort.text = "Sắp xếp: ${sortNames[sortMode]}"
    }

    private fun updateInfo() {
        val list = pairsBy[game.key] ?: emptyList()
        val map = list.associateBy { it.id }
        var ps = 1.0
        for (id in sel()) { val p = map[id]; if (p != null) ps *= (1.0 - p.pTrung(game.total)) }
        var t = "${game.label}: đã chọn ${sel().size}/${game.maxPairs} cặp (có ${list.size} cặp trong danh sách)"
        if (sel().isNotEmpty())
            t += "\nXác suất KHÔNG cặp nào trùng kết quả thật ≈ ${fmtP(ps)} · vé còn lại ước tính ≈ ${"%,.0f".format(game.total * ps)}"
        tvInfo.text = t
    }

    private fun fmtP(p: Double) = if (p >= 0.01) "%.1f%%".format(p * 100) else "%.2e".format(p)

    private fun saveSel() { prefs().edit().putStringSet("sel_${game.key}", HashSet(sel())).apply() }
    private fun saveDraw() { if (::etDraw.isInitialized) prefs().edit().putString("draw_${game.key}", etDraw.text.toString().trim()).apply() }

    private fun switchGame(g: Game) {
        if (busy || g === game) return
        saveDraw(); saveSel()
        game = g
        prefs().edit().putString("lastGame", g.key).apply()
        loadGame()
    }

    private fun loadGame() {
        val key = game.key
        if (pairsBy[key] == null) {
            val f = File(filesDir, "pairs_$key.txt")
            if (f.exists()) pairsBy[key] = Engine.parseHistory(f.readText())
            val s = File(filesDir, "sug_$key.txt")
            if (s.exists()) sugBy[key] = Engine.parseSuggested(s.readText())
        }
        if (selBy[key] == null) {
            val st = prefs().getStringSet("sel_$key", null)
            selBy[key] = if (st != null) HashSet(st) else HashSet()
        }
        etDraw.setText(prefs().getString("draw_$key", "") ?: "")
        btnLotto.alpha = if (game === Game.LOTTO) 1f else 0.5f
        btnMega.alpha = if (game === Game.MEGA) 1f else 0.5f
        applyList(); updateInfo()
        status(if (pairsBy[key].isNullOrEmpty()) "Chưa có danh sách cặp. Cài đặt owner/repo rồi bấm 'Tải DS cặp'."
               else "Cache seed trên máy: ${"%.0f".format(Engine.cacheBytes(filesDir) / 1048576.0)} MB.")
    }

    private fun pickSuggested() {
        val ids = (pairsBy[game.key] ?: emptyList()).map { it.id }.toSet()
        val sug = (sugBy[game.key] ?: emptyList()).filter { it in ids }.take(game.maxPairs)
        if (sug.isEmpty()) { toast("Chưa có gợi ý — bấm 'Tải DS cặp'"); return }
        sel().clear(); sel().addAll(sug); afterBulk("Đã chọn ${sug.size} cặp theo file chon_cap mới nhất.")
    }

    private fun pickNewest() {
        val l = (pairsBy[game.key] ?: emptyList()).sortedWith(compareByDescending<PairInfo> { it.a }.thenByDescending { it.b }).take(game.maxPairs)
        if (l.isEmpty()) { toast("Chưa có danh sách cặp"); return }
        sel().clear(); sel().addAll(l.map { it.id }); afterBulk("Đã chọn ${l.size} cặp mới nhất.")
    }

    private fun pickRandom() {
        val l = (pairsBy[game.key] ?: emptyList()).shuffled().take(game.maxPairs)
        if (l.isEmpty()) { toast("Chưa có danh sách cặp"); return }
        sel().clear(); sel().addAll(l.map { it.id }); afterBulk("Đã chọn ngẫu nhiên ${l.size} cặp.")
    }

    private fun clearSel() { sel().clear(); afterBulk("Đã bỏ chọn hết.") }

    private fun afterBulk(msg: String) { saveSel(); updateInfo(); applyList(); status(msg) }

    // ================= tai danh sach cap tu repo =================
    private fun makeNet(): Net {
        val p = prefs()
        return Net(p.getString("owner", "")?.trim() ?: "", p.getString("repo", "")?.trim() ?: "",
            p.getString("branch", "main")?.trim() ?: "main", p.getString("token", "")?.trim() ?: "")
    }

    private fun loadPairs() {
        if (busy) return
        val g = game
        val net = makeNet()
        busy = true; setBusy(true)
        thread {
            try {
                status("Đang tải danh sách cặp...")
                val list = Engine.parseHistory(net.text("chon_cap/cap_lich_su_${g.key}.txt"))
                if (list.isEmpty()) throw Exception("File lịch sử cặp trống hoặc sai định dạng")
                var next = (list.maxOfOrNull { it.thru } ?: 0) + 1
                var sugTxt = ""
                try {
                    val rx = Regex("chon_cap_${g.key}_(\\d+)\\.txt")
                    val best = net.listDir("chon_cap").mapNotNull { rx.matchEntire(it)?.groupValues?.get(1)?.toInt() }.maxOrNull()
                    if (best != null) { next = best; sugTxt = net.text("chon_cap/chon_cap_${g.key}_$best.txt") }
                } catch (e: Exception) { /* khong co file goi y thi bo qua */ }
                File(filesDir, "pairs_${g.key}.txt").writeText(list.joinToString("\n") { "${it.id} | ${it.n} | ${if (it.cov.isEmpty()) "-" else it.cov.joinToString(",")} | ${it.thru} | 0" })
                if (sugTxt.isNotEmpty()) File(filesDir, "sug_${g.key}.txt").writeText(sugTxt)
                runOnUiThread {
                    pairsBy[g.key] = list
                    if (sugTxt.isNotEmpty()) sugBy[g.key] = Engine.parseSuggested(sugTxt)
                    if (g === game) { etDraw.setText(next.toString()); applyList(); updateInfo() }
                }
                status("Đã tải ${list.size} cặp. Kỳ đích mặc định: $next (sửa được).")
            } catch (e: Exception) { status("Lỗi: ${e.message}") }
            finally { busy = false; runOnUiThread { setBusy(false) } }
        }
    }

    // ================= tinh ve con lai =================
    private fun compute(thenCompare: Boolean) {
        if (busy) return
        val g = game
        val map = (pairsBy[g.key] ?: emptyList()).associateBy { it.id }
        val chosen = sel().mapNotNull { map[it] }.sortedWith(compareBy<PairInfo>({ it.a }, { it.b }))
        if (chosen.isEmpty()) { toast("Chưa chọn cặp nào"); return }
        val draw = etDraw.text.toString().trim().toIntOrNull()
        if (draw == null || draw <= 0) { toast("Nhập kỳ đích (số)"); return }
        saveDraw()
        val net = makeNet()
        busy = true; cancel = false; setBusy(true)
        thread {
            var doCmp = false
            try {
                Engine.selfTest()?.let { throw Exception(it) }
                val missing = chosen.filter { !Engine.cacheFile(filesDir, g, it).exists() }
                if (missing.isNotEmpty()) downloadAll(net, g, missing)
                val bits = Engine.newBits(g)
                val warns = ArrayList<String>()
                var seeds = 0L
                chosen.forEachIndexed { i, p ->
                    if (cancel) throw CancelledException()
                    status("Đang loại vé cặp ${p.id} (${i + 1}/${chosen.size})...")
                    prog(i, chosen.size)
                    val c = Engine.mark(g, Engine.cacheFile(filesDir, g, p), draw, bits)
                    seeds += c
                    if (p.n > 0 && c.toLong() != p.n) warns.add("${p.id}: file có $c seed, lịch sử ghi ${p.n}")
                }
                val free = Engine.countFree(g, bits)
                val shown = Engine.sampleFree(g, bits, free, MAX_SHOW)
                val header = buildHeader(g, draw, chosen, seeds, free, shown, warns)
                lastBits = bits; lastGame = g; lastDraw = draw; lastFree = free; lastPairs = chosen.map { it.id }
                lastPairInfos = chosen; lastHeader = header; lastShown = shown; lastCmp = ""; lastCmpSummary = ""; lastActual = null
                runOnUiThread { renderResult(); showResultPage(); applyList() }
                status("Xong: còn ${"%,d".format(free)} vé.")
                doCmp = thenCompare
            } catch (e: CancelledException) { status("Đã hủy.") }
            catch (e: Exception) { status("Lỗi: ${e.message}") }
            finally { busy = false; runOnUiThread { setBusy(false) } }
            if (doCmp) runOnUiThread { compareRepo() }
        }
    }

    private fun downloadAll(net: Net, g: Game, missing: List<PairInfo>) {
        val pool = Executors.newFixedThreadPool(4)
        val done = AtomicInteger(0)
        val failed = ConcurrentLinkedQueue<String>()
        val total = missing.size
        prog(0, total); status("Đang tải 0/$total cặp...")
        val futs = missing.map { p ->
            pool.submit(Runnable {
                if (!cancel) {
                    try { fetchPair(net, g, p) } catch (e: Exception) { failed.add("${p.id}: ${e.message}") }
                }
                val d = done.incrementAndGet()
                prog(d, total); status("Đang tải $d/$total cặp...")
            })
        }
        try { for (f in futs) f.get() } finally { pool.shutdown() }
        if (cancel) throw CancelledException()
        if (failed.isNotEmpty())
            throw IOException("Không tải được ${failed.size} cặp (bấm tính lại để tải tiếp phần còn thiếu): " + failed.take(3).joinToString("; "))
    }

    private fun fetchPair(net: Net, g: Game, p: PairInfo) {
        var last: Exception? = null
        for (attempt in 1..3) {
            if (cancel) return
            try {
                val c = net.openPair(g, p.a, p.b)
                try {
                    val seeds = GZIPInputStream(c.inputStream, 1 shl 16).use { Engine.readSeeds(it) }
                    if (seeds.n == 0) throw IOException("file rỗng hoặc không đọc được")
                    Engine.writeSeeds(Engine.cacheFile(filesDir, g, p), seeds)
                    return
                } finally { c.disconnect() }
            } catch (e: Exception) {
                last = e
                try { Thread.sleep(1500L * attempt) } catch (ie: InterruptedException) { }
            }
        }
        throw last ?: IOException("lỗi không rõ")
    }

    private fun buildHeader(g: Game, draw: Int, sel: List<PairInfo>, seeds: Long, free: Long, shown: List<Long>, warns: List<String>): String {
        val sb = StringBuilder()
        sb.append("${g.label} · kỳ $draw\n")
        sb.append("Đã loại vé của ${sel.size} cặp (${"%,d".format(seeds)} seed).\n")
        sb.append("VÉ CÒN LẠI: ${"%,d".format(free)} / ${"%,d".format(g.total)} (${"%.5f".format(free * 100.0 / g.total)}%)\n")
        sb.append("Cặp: ${sel.take(12).joinToString(", ") { it.id }}${if (sel.size > 12) ", ... (+${sel.size - 12})" else ""}\n")
        sb.append("Lưu ý: nếu có cặp nào sinh trúng kết quả thật thì vé thật đã bị loại. Danh sách này không làm tăng xác suất trúng; mỗi vé vẫn là 1/${"%,d".format(g.total)}.\n")
        if (warns.isNotEmpty()) sb.append("CẢNH BÁO số seed lệch lịch sử: ${warns.take(5).joinToString("; ")}${if (warns.size > 5) "..." else ""}\n")
        if (free > shown.size) sb.append("Hiện ${shown.size} vé cách đều trong ${"%,d".format(free)} vé; bấm 'Lưu .txt' để lấy đủ.\n")
        return sb.toString()
    }

    // ================= so ket qua =================
    private fun toastUi(t: String) = runOnUiThread { toast(t) }

    private fun compareRepo() {
        if (lastBits == null) { toast("Chưa có kết quả tính — bấm TÍNH trước"); return }
        if (busy) return
        val g = lastGame; val draw = lastDraw; val net = makeNet()
        busy = true
        toast("Đang lấy kết quả kỳ $draw từ repo...")
        thread {
            try {
                val csv = net.text(if (g.isLotto) "data/all.csv" else "data/mega_all.csv")
                val res = Engine.findResult(csv, g, draw)
                if (res == null) runOnUiThread { toast("Repo chưa có kết quả kỳ $draw — nhập tay"); askManual() }
                else doCompare(res)
            } catch (e: Exception) {
                runOnUiThread { toast("Không lấy được kết quả: ${e.message}"); askManual() }
            } finally { busy = false }
        }
    }

    private fun askManual() {
        if (lastBits == null) { toast("Chưa có kết quả tính — bấm TÍNH trước"); return }
        val g = lastGame
        val e = EditText(this).apply {
            hint = if (g.isLotto) "vd: 05-15-18-20-33 + 02" else "vd: 01-07-15-19-31-33"
            setSingleLine(true)
        }
        AlertDialog.Builder(this).setTitle("Nhập kết quả kỳ $lastDraw").setView(e)
            .setPositiveButton("So") { _, _ ->
                val nums = Regex("\\d+").findAll(e.text.toString()).mapNotNull { it.value.toIntOrNull() }.toList()
                val err = Engine.validateResult(g, nums)
                if (err != null) toast(err)
                else if (!busy) { busy = true; thread { try { doCompare(nums.toIntArray()) } finally { busy = false } } }
            }
            .setNegativeButton("Hủy", null).show()
    }

    /** Chay nen: so danh sach ve con lai + cac cap da chon voi ket qua that `res` (Lotto: 5 so + DB). */
    private fun doCompare(res: IntArray) {
        val g = lastGame; val bits = lastBits ?: return; val draw = lastDraw
        val k = if (g.isLotto) 5 else 6
        var am = 0L
        for (i in 0 until k) am = am or (1L shl res[i])
        val sp = if (g.isLotto) res[5] else 0
        val aid = Engine.actualId(g, res)
        val inFree = ((bits[(aid ushr 6).toInt()] ushr (aid and 63L).toInt()) and 1L) == 0L

        val hitPairs = ArrayList<String>(); var unknown = 0
        if (!inFree) {
            for (p in lastPairInfos) {
                val f = Engine.cacheFile(filesDir, g, p)
                if (!f.exists()) { unknown++; continue }
                if (Engine.pairHit(g, f, draw, aid)) hitPairs.add(p.id)
            }
        }

        val cnt = IntArray(7); val cntSp = IntArray(7)
        var scanned = 0L; var bestScore = -1; val best = ArrayList<Long>()
        fun eval(id: Long) {
            val m = java.lang.Long.bitCount(Engine.mainMask(g, id) and am)
            val s = g.isLotto && (id % 12).toInt() + 1 == sp
            cnt[m]++; if (s) cntSp[m]++
            scanned++
            val score = m * 2 + (if (s) 1 else 0)
            if (score > bestScore) { bestScore = score; best.clear(); best.add(id) }
            else if (score == bestScore && best.size < 10) best.add(id)
        }
        val all = lastFree <= 3_000_000L
        if (all) Engine.iterateFree(g, bits) { id -> eval(id); true } else for (id in lastShown) eval(id)

        val sb = StringBuilder()
        sb.append("═══ SO KẾT QUẢ kỳ $draw ═══\n")
        sb.append("Kết quả thật: ${Engine.decode(g, aid)}\n")
        if (inFree) {
            sb.append("→ THÀNH CÔNG: vé thật NẰM TRONG danh sách còn lại (không cặp nào trùng).\n")
        } else {
            sb.append("→ THẤT BẠI: vé thật đã BỊ LOẠI do cặp trùng, danh sách còn lại vô nghĩa.\n")
            if (hitPairs.isNotEmpty())
                sb.append("Cặp trùng (${hitPairs.size}): ${hitPairs.take(15).joinToString(", ")}${if (hitPairs.size > 15) ", ..." else ""}\n")
            else if (unknown > 0) sb.append("(Không xác định được cặp trùng vì cache seed đã bị xóa.)\n")
        }
        if (lastFree == 0L) sb.append("Danh sách còn lại rỗng.\n")
        else {
            sb.append(if (all) "Phân bố số trùng trên ${"%,d".format(scanned)} vé còn lại:\n"
                      else "Còn quá nhiều vé; chỉ xét $scanned vé đang hiển thị:\n")
            for (m in k downTo 0) if (cnt[m] > 0)
                sb.append("  $m số: ${"%,d".format(cnt[m])} vé" + (if (g.isLotto && cntSp[m] > 0) " (trong đó ${cntSp[m]} vé trùng ĐB)" else "") + "\n")
            if (best.isNotEmpty()) {
                sb.append("Vé gần nhất:\n")
                for (id in best) sb.append("  ${Engine.decode(g, id)}\n")
            }
        }
        val summary = "So KQ kỳ $draw (${Engine.decode(g, aid)}): " + (if (inFree) "THÀNH CÔNG" else "THẤT BẠI, cặp trùng ${hitPairs.size}") +
            (if (lastFree > 0) ", vé còn lại trùng nhiều nhất ${(best.firstOrNull()?.let { java.lang.Long.bitCount(Engine.mainMask(g, it) and am) } ?: 0)} số" else "")
        lastActual = res; lastCmp = sb.toString().trimEnd(); lastCmpSummary = summary
        runOnUiThread { renderResult(); if (!onResultPage) showResultPage() }
    }

    private fun copyResult() {
        if (lastText.isEmpty()) return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ve_con_lai", lastText))
        toast("Đã sao chép")
    }

    @Suppress("DEPRECATION")
    private fun saveTxt() {
        if (lastBits == null) { toast("Chưa có kết quả"); return }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "ve_con_lai_${lastGame.key}_$lastDraw.txt")
        }
        startActivityForResult(i, REQ_SAVE)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val bits = lastBits ?: return
        val g = lastGame; val draw = lastDraw; val free = lastFree; val pairs = lastPairs
        toast("Đang ghi file...")
        thread {
            try {
                contentResolver.openOutputStream(uri)?.use { os ->
                    val w = os.bufferedWriter(Charsets.UTF_8)
                    w.write("# ${g.label} kỳ $draw | ${pairs.size} cặp | còn lại ${"%,d".format(free)} / ${"%,d".format(g.total)} vé\n")
                    w.write("# cặp: ${pairs.joinToString(",")}\n")
                    if (lastCmpSummary.isNotEmpty()) w.write("# $lastCmpSummary\n")
                    Engine.iterateFree(g, bits) { id -> w.write(Engine.decode(g, id)); w.write("\n"); true }
                    w.flush()
                }
                status("Đã lưu ${"%,d".format(free)} vé vào file .txt")
            } catch (e: Exception) { status("Lỗi ghi file: ${e.message}") }
        }
    }

    // ================= cai dat / cache =================
    private fun showSettings() {
        val p = prefs()
        val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        fun field(label: String, v: String, pwd: Boolean = false): EditText {
            ll.addView(TextView(this).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            val e = EditText(this).apply {
                setText(v); setSingleLine(true)
                if (pwd) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            ll.addView(e)
            return e
        }
        val eo = field("Chủ repo (owner)", p.getString("owner", "") ?: "")
        val er = field("Tên repo", p.getString("repo", "lotto-scan") ?: "lotto-scan")
        val eb = field("Nhánh", p.getString("branch", "main") ?: "main")
        val et = field("Token (chỉ cần nếu repo private)", p.getString("token", "") ?: "", true)
        val el = field("Tag Release Lotto", Game.LOTTO.tag)
        val em = field("Tag Release Mega", Game.MEGA.tag)
        AlertDialog.Builder(this).setTitle("Cài đặt GitHub").setView(ScrollView(this).apply { addView(ll) })
            .setPositiveButton("Lưu") { _, _ ->
                p.edit().putString("owner", eo.text.toString().trim()).putString("repo", er.text.toString().trim())
                    .putString("branch", eb.text.toString().trim()).putString("token", et.text.toString().trim())
                    .putString("tag_lotto", el.text.toString().trim()).putString("tag_mega", em.text.toString().trim()).apply()
                if (el.text.isNotBlank()) Game.LOTTO.tag = el.text.toString().trim()
                if (em.text.isNotBlank()) Game.MEGA.tag = em.text.toString().trim()
                status("Đã lưu cài đặt.")
            }
            .setNegativeButton("Hủy", null).show()
    }

    private fun confirmClearCache() {
        if (busy) return
        val mb = Engine.cacheBytes(filesDir) / 1048576.0
        AlertDialog.Builder(this).setTitle("Xóa cache seed?")
            .setMessage("Đang chiếm ${"%.0f".format(mb)} MB. Xóa rồi sẽ phải tải lại file seed khi tính.")
            .setPositiveButton("Xóa") { _, _ -> Engine.clearCache(filesDir); adapter.notifyDataSetChanged(); status("Đã xóa cache.") }
            .setNegativeButton("Hủy", null).show()
    }
}
