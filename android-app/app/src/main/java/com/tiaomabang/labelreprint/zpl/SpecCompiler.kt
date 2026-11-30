package com.tiaomabang.labelreprint.zpl

import com.fasterxml.jackson.databind.ObjectMapper
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * spec 方言编译器：模型只输出毫米 JSON，这里确定性地生成 ZPL。
 *
 * 与 Python 参考实现 `E:/workspace/nl2zpl/spec_io.py` 逐字节对齐（golden 用例见
 * `app/src/test/resources/spec_cases.json`）。模型不做算术，设备端也不重算布局——
 * 两端必须用同一份规则，否则同一句话在两台机器上排出来的标签不一样。
 *
 *     MODE:SPEC
 *     {"dpi":203,"w":76.0,"h":70.0,"gap":3.0}
 *     {"t":"txt","x":10.0,"y":6.0,"data":"有机苹果 500g"}
 *     {"t":"bc","x":10.0,"sym":"code128","hh":12.0,"data":"AB123456"}
 *     {"t":"rtc","fmt":"%m/%d/%y %H:%M"}
 */
object SpecCompiler {

    const val MARK = "MODE:SPEC"
    const val MARGIN_MM = 2.0
    const val GAP_MM = 2.0
    const val HRI_MM = 2.5              // 人眼可读字符默认字高（^A 定义）
    private val DPIS = listOf(200, 203, 300, 600)
    private val NO_HRI = setOf("qrcode", "datamatrix", "aztec", "pdf417", "micropdf417",
        "maxicode", "upsmaxicode", "tlc39", "gs1databar")

    /** 带校验位的客户码 → 数据位（打印机自己算校验位，^BE/^BU 收到 13/12 位会打错） */
    private val NEED = mapOf("ean13" to 12, "upca" to 11, "ean8" to 7, "upce" to 6)

    private val SYM_ALIAS = mapOf(
        "128" to "code128", "code-128" to "code128", "code_128" to "code128", "128码" to "code128",
        "39" to "code39", "code-39" to "code39", "93" to "code93", "11" to "code11",
        "ean13" to "ean13", "ean-13" to "ean13", "ean8" to "ean8", "ean-8" to "ean8",
        "upca" to "upca", "upc-a" to "upca", "upce" to "upce", "upc-e" to "upce",
        "i2of5" to "i2of5", "itf" to "i2of5", "itf14" to "i2of5", "interleaved2of5" to "i2of5",
        "qr" to "qrcode", "qrcode" to "qrcode", "qr码" to "qrcode",
        "dm" to "datamatrix", "datamatrix" to "datamatrix", "data-matrix" to "datamatrix",
        "pdf417" to "pdf417", "aztec" to "aztec", "codabar" to "codabar", "msi" to "msi",
    )

    data class Result(val zpl: String = "", val error: String = "", val warnings: List<String> = emptyList()) {
        val ok: Boolean get() = error.isEmpty()
    }

    private data class Field(
        val type: String,
        val xMm: Double? = null,
        val yMm: Double? = null,
        val data: String = "",
        // text
        val font: String? = null,
        val fontFile: String? = null,
        val sizeMm: Double? = null,
        val widthMm: Double? = null,
        // barcode
        val sym: String = "",
        val heightMm: Double? = null,
        val rowHeightMm: Double? = null,
        val moduleWidth: Int? = null,
        val moduleRatio: Double? = null,
        val hriMm: Double = 0.0,
        // box / circle
        val boxW: Double = 0.0,
        val boxH: Double = 0.0,
        val thickness: Int? = null,
        val cornerRounding: Int? = null,
        val diameterMm: Double = 0.0,
        val orientation: String = "N",
        // rtc
        val fmt: String = "%H:%M:%S",
    ) {
        fun withXY(x: Double?, y: Double?) = copy(xMm = x, yMm = y)
        fun withSize(h: Double) = copy(sizeMm = h)
        fun withFontFile(f: String) = copy(fontFile = f)
        fun withHri(h: Double) = copy(hriMm = h)
    }

    private data class Spec(
        val dpi: Int,
        val wMm: Double,
        val hMm: Double,
        val gapMm: Double? = null,
        val fields: List<Field> = emptyList(),
    )

    private val mapper = ObjectMapper()

    // ---------------------------------------------------------------- 入口

    fun compile(text: String): Result {
        val (spec, parseErr) = parse(text)
        if (spec == null) return Result(error = parseErr)

        // 1) HRI 默认值要在排版前给：它占版面高度
        var fields = spec.fields.map { f ->
            if (f.type == "barcode" && f.sym !in NO_HRI && f.hriMm <= 0.0) f.withHri(HRI_MM) else f
        }
        // 2) 缺省坐标 -> 顺序竖排
        fields = autoLayout(fields, spec.dpi, spec.gapMm ?: GAP_MM)
        // 3) 中文必须走 ^A@ 内存字体（内置 A-Z 没有汉字码点）
        fields = fields.map { f ->
            if (f.type == "text" && f.fontFile == null && isCjk(f.data)) {
                f.withFontFile("E:SIMSUN.TTF").let { if (it.sizeMm == null) it.withSize(3.0) else it }
            } else f
        }

        val warnings = mutableListOf<String>()
        val out = mutableListOf("^XA")
        out += "^PW${dots(spec.wMm, spec.dpi)}"
        out += "^LL${dots(spec.hMm, spec.dpi)}"
        if (fields.any { it.type == "text" && isCjk(it.data) }) out += "^CI28"

        for (f in fields) {
            when (f.type) {
                "text" -> out += textField(f, spec.dpi)
                "barcode" -> {
                    val z = barcodeField(f, spec.dpi, warnings)
                    if (z == null) return Result(error = "不支持的码制：${f.sym}（Kotlin 端待移植）")
                    out += z
                }
                "box" -> out += boxField(f, spec.dpi)
                "circle" -> out += circleField(f, spec.dpi)
                "rtc" -> out += rtcField(f, spec.dpi)
                else -> return Result(error = "未知字段类型 ${f.type}")
            }
        }
        out += "^XZ"
        // 不加结尾换行：与 Python 参考实现 canonical() 逐字节一致（打印机不要求结尾 CRLF）
        return Result(out.joinToString("\r\n"), warnings = warnings)
    }

    // ---------------------------------------------------------------- 解析

    private fun parse(text: String): Pair<Spec?, String> {
        val lines = text.replace("\r\n", "\n").split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null to "空输出"
        val body = if (lines[0].startsWith("MODE:")) lines.drop(1) else lines
        if (body.isEmpty()) return null to "没有 JSON 对象"

        val objs = ArrayList<Map<String, Any?>>()
        for (ln in body) {
            if (!ln.startsWith("{")) return null to "不是 JSON 行：${ln.take(40)}"
            try {
                @Suppress("UNCHECKED_CAST")
                objs += mapper.readValue(ln, Map::class.java) as Map<String, Any?>
            } catch (e: Exception) {
                return null to "JSON 解析失败：${e.message?.take(60)}"
            }
        }
        val head = objs.first()
        val dpi = (head["dpi"] as? Number)?.toInt() ?: 203
        if (dpi !in DPIS) return null to "分辨率 $dpi 不在 $DPIS"
        val w = (head["w"] as? Number)?.toDouble() ?: 0.0
        val h = (head["h"] as? Number)?.toDouble() ?: 0.0
        if (w < 10 || w > 1000 || h < 5 || h > 1000) return null to "标签尺寸不合理：${w}x${h} mm"
        val gap = (head["gap"] as? Number)?.toDouble()

        val fields = ArrayList<Field>()
        for (o in objs.drop(1)) {
            val f: Field = when (val t = o["t"] as? String) {
                "txt" -> parseText(o)
                "bc" -> parseBarcode(o)
                "box" -> parseBox(o)
                "cir" -> parseCircle(o)
                "rtc" -> parseRtc(o)
                else -> return null to "未知字段类型 ${t ?: "(缺失)"}"
            }
            fields += f
        }
        if (fields.isEmpty()) return null to "没有任何字段"
        return Spec(dpi, w, h, gap, fields) to ""
    }

    private fun xy(o: Map<String, Any?>, f: Field): Field {
        val x = (o["x"] as? Number)?.toDouble()
        val y = (o["y"] as? Number)?.toDouble()
        return f.copy(xMm = x, yMm = y)
    }

    private fun parseText(o: Map<String, Any?>): Field {
        var font: String? = null
        var fontFile: String? = null
        val raw = (o["font"] as? String)?.trim()?.uppercase()
        if (raw != null) {
            when {
                raw.length > 1 && raw[1] == ':' -> fontFile = raw          // E:SIMSUN.TTF
                raw.endsWith(".TTF") || raw.endsWith(".FNT") || raw.endsWith(".TTE") ->
                    fontFile = "E:" + raw.substringAfterLast(":")
                raw.length == 1 && (raw[0].isDigit() || raw[0] in 'A'..'Z') -> font = raw
                else -> Unit      // "ARIAL" 之类：^A 不认，丢掉走默认字体（否则编译失败）
            }
        }
        var f = xy(o, Field(
            type = "text",
            data = (o["data"] as? String) ?: "",
            font = font, fontFile = fontFile,
            sizeMm = (o["h"] as? Number)?.toDouble(),
            widthMm = (o["w"] as? Number)?.toDouble(),
            orientation = ((o["o"] as? String) ?: "N").uppercase(),
        ))
        return f
    }

    private fun parseBarcode(o: Map<String, Any?>): Field {
        val sym = normSym((o["sym"] as? String) ?: "")
        val data = stripCheck(sym, (o["data"] as? String) ?: "")
        return xy(o, Field(
            type = "barcode",
            sym = sym,
            data = data,
            heightMm = (o["hh"] as? Number)?.toDouble(),
            rowHeightMm = (o["rh"] as? Number)?.toDouble(),
            moduleWidth = (o["mw"] as? Number)?.toInt(),
            moduleRatio = (o["mr"] as? Number)?.toDouble(),
            orientation = ((o["o"] as? String) ?: "N").uppercase(),
        ))
    }

    private fun parseBox(o: Map<String, Any?>): Field = xy(o, Field(
        type = "box",
        boxW = (o["w"] as? Number)?.toDouble() ?: 0.0,
        boxH = (o["h"] as? Number)?.toDouble() ?: 0.0,
        thickness = (o["th"] as? Number)?.toInt(),
        cornerRounding = (o["cr"] as? Number)?.toInt(),
    ))

    private fun parseCircle(o: Map<String, Any?>): Field = xy(o, Field(
        type = "circle",
        diameterMm = (o["d"] as? Number)?.toDouble() ?: 0.0,
        thickness = (o["th"] as? Number)?.toInt(),
    ))

    private fun parseRtc(o: Map<String, Any?>): Field = xy(o, Field(
        type = "rtc",
        fmt = (o["fmt"] as? String) ?: "%H:%M:%S",
        font = (o["font"] as? String) ?: "0",
        sizeMm = (o["h"] as? Number)?.toDouble(),
    ))

    // ---------------------------------------------------------------- 排版

    private fun autoLayout(fields: List<Field>, dpi: Int, gap: Double): List<Field> {
        var cursor = MARGIN_MM
        return fields.map { f ->
            var g = f
            if (g.xMm == null) g = g.withXY(MARGIN_MM, g.yMm)
            if (g.yMm == null) g = g.withXY(g.xMm, round2(cursor))
            val h = when (g.type) {
                "text" -> g.sizeMm ?: 0.0
                "barcode" -> (g.heightMm ?: g.rowHeightMm ?: 10.0) + g.hriMm
                "box" -> g.boxH
                "rtc" -> g.sizeMm ?: 3.0
                else -> g.diameterMm
            }
            cursor = max(cursor, g.yMm ?: cursor) + max(h, 3.0) + gap
            g
        }
    }

    // ---------------------------------------------------------------- 输出

    private fun textField(f: Field, dpi: Int): String {
        val x = dots(f.xMm ?: 0.0, dpi); val y = dots(f.yMm ?: 0.0, dpi)
        val hDots = f.sizeMm?.let { dots(it, dpi) }
        val wDots = f.widthMm?.let { dots(it, dpi) }
        val fontCmd = when {
            f.fontFile != null -> "^A@${f.orientation},${hDots ?: dots(3.0, dpi)},${wDots ?: hDots ?: dots(3.0, dpi)},${f.fontFile}"
            hDots == null -> "^A${f.font ?: "A"}${f.orientation}"          // 位图字体：只给字体名
            else -> "^A${f.font ?: "0"}${f.orientation},$hDots" + (wDots?.let { ",$it" } ?: "")
        }
        return "^FO$x,$y\r\n$fontCmd\r\n^FD${f.data}\r\n^FS"
    }

    private fun barcodeField(f: Field, dpi: Int, warnings: MutableList<String>): String? {
        val x = dots(f.xMm ?: 0.0, dpi); val y = dots(f.yMm ?: 0.0, dpi)
        val barH = f.heightMm?.let { dots(it, dpi) }
        val hri = if (f.hriMm > 0) dots(f.hriMm, dpi) else 0
        val o = f.orientation
        val cmd = when (f.sym) {
            "code128" -> "^BC$o" + (barH?.let { ",$it" } ?: "")
            "code39" -> "^B3$o,N" + (barH?.let { ",$it" } ?: "")        // o,e,h（e=校验位，默认 N）
            "code93" -> "^BK$o" + (barH?.let { ",$it" } ?: "")
            "ean13" -> "^BE$o" + (barH?.let { ",$it" } ?: "")
            "ean8" -> "^B8$o" + (barH?.let { ",$it" } ?: "")
            "upca" -> "^BU$o" + (barH?.let { ",$it" } ?: "")
            "upce" -> "^B9$o" + (barH?.let { ",$it" } ?: "")
            "i2of5" -> "^B2$o" + (barH?.let { ",$it" } ?: "")
            "msi" -> "^BM$o" + (barH?.let { ",$it" } ?: "")
            else -> return null
        }
        val by = if (f.moduleWidth != null)
            "^BY${f.moduleWidth},${fmtNum(f.moduleRatio ?: 3.0)},${barH ?: dots(10.0, dpi)}"
        else ""
        val hriCmd = if (hri > 0) "^A0N,$hri,$hri" else ""
        if (f.moduleWidth == null && f.sym in setOf("pdf417", "micropdf417"))
            warnings += "${f.sym} 未给模块宽，取打印机当前 ^BY"
        return "^FO$x,$y\r\n$hriCmd\r\n$by$cmd\r\n^FD${f.data}\r\n^FS".replace("\r\n\r\n", "\r\n")
    }

    private fun boxField(f: Field, dpi: Int): String {
        val x = dots(f.xMm ?: 0.0, dpi); val y = dots(f.yMm ?: 0.0, dpi)
        val w = max(1, dots(f.boxW, dpi)); val h = max(1, dots(f.boxH, dpi))
        val th = f.thickness ?: 3
        val cr = f.cornerRounding ?: 0
        return "^FO$x,$y\r\n^GB$w,$h,$th,B,$cr\r\n^FS"
    }

    private fun circleField(f: Field, dpi: Int): String {
        val x = dots(f.xMm ?: 0.0, dpi); val y = dots(f.yMm ?: 0.0, dpi)
        val d = max(1, dots(f.diameterMm, dpi))
        val th = f.thickness ?: 2
        return "^FO$x,$y\r\n^GC$d,$th,B\r\n^FS"
    }

    /** 实时时钟：^FC% 设主时钟指示符，^FD 里写格式码（%H:%M:%S…），打印时由 RTC 替换 */
    private fun rtcField(f: Field, dpi: Int): String {
        val x = dots(f.xMm ?: 0.0, dpi); val y = dots(f.yMm ?: 0.0, dpi)
        val hDots = dots(f.sizeMm ?: 3.0, dpi)
        return "^FO$x,$y\r\n^A${f.font ?: "0"}N,$hDots\r\n^FC%\r\n^FD${f.fmt}\r\n^FS"
    }

    // ---------------------------------------------------------------- 工具

    private fun dots(mm: Double, dpi: Int): Int = (mm * dpi / 25.4).roundToInt()

    private fun round2(v: Double): Double = (v * 100).roundToInt() / 100.0

    private fun fmtNum(v: Double): String =
        if (v == Math.floor(v)) v.toInt().toString() else v.toString()

    private fun normSym(sym: String): String {
        val s = sym.trim().lowercase().replace(" ", "")
        return SYM_ALIAS[s] ?: s
    }

    /** 客户给 13 位 EAN-13（校验位正确）时剥成 12 位数据位 */
    private fun stripCheck(sym: String, data: String): String {
        val want = NEED[sym] ?: return data
        val d = data.trim()
        if (d.length == want + 1 && d.all { it.isDigit() } && gs1Check(d)) return d.dropLast(1)
        return data
    }

    fun gs1Check(code: String): Boolean {
        if (code.length < 2 || !code.all { it.isDigit() }) return false
        val d = code.map { it - '0' }
        var sum = 0
        for (i in 0 until d.size - 1) {
            val fromRight = d.size - 1 - i
            sum += d[i] * if (fromRight % 2 == 1) 3 else 1
        }
        return (10 - sum % 10) % 10 == d.last()
    }

    fun isCjk(s: String): Boolean = s.any { ch ->
        ch in '\u4e00'..'\u9fff' || ch in '\u3000'..'\u303f' || ch in '\uff00'..'\uffef'
    }
}
