package he.traillite

import java.io.*
import java.time.Instant
import java.time.OffsetDateTime
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.*
import org.xml.sax.helpers.DefaultHandler

object Gpx {
    const val BYTE_LIMIT = 50_000_000
    const val POINT_LIMIT = 100_000

    // Count bytes even when the document provider reports no size.
    private class Limited(input: InputStream, val deadline: Long) : FilterInputStream(input) {
        private var bytes = 0
        private fun checkRead(n: Int): Int {
            require(System.nanoTime() - deadline < 0) { "解析超时" }
            if (n > 0) bytes += n
            require(bytes <= BYTE_LIMIT) { "文件超过 50 MB" }
            return n
        }
        override fun read(): Int = super.read().also { checkRead(if (it < 0) 0 else 1) }
        override fun read(b: ByteArray, off: Int, len: Int) = checkRead(super.read(b, off, len))
    }

    // Feed the XML reader decoded UTF-8 only. Reject DTDs before expansion, including
    // tokens split across reads, on Android parsers without disallow-doctype-decl.
    private class SafeXml(input: InputStream) : Reader() {
        private val source = InputStreamReader(input, Charsets.UTF_8.newDecoder())
        private var tail = ""
        override fun close() = source.close()
        override fun read(buffer: CharArray, off: Int, len: Int): Int {
            val n = source.read(buffer, off, len)
            if (n <= 0) return n
            val chunk = tail + String(buffer, off, n)
            require("<!DOCTYPE" !in chunk && '\u0000' !in chunk) { "禁止 DTD 或非 UTF-8 内容" }
            tail = chunk.takeLast(8)
            return n
        }
    }

    fun read(input: InputStream, fallback: String = "导入轨迹"): List<Trail> {
        val handler = Tracks(fallback)
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        val stream = Limited(input, System.nanoTime() + 10_000_000_000L)
        SafeXml(stream).buffered().use { xml ->
            if (xml.readAhead() == -1) error("文件为空")
            try {
                parser.parse(InputSource(xml), handler)
            } catch (e: SAXException) {
                throw IllegalArgumentException("GPX 结构错误", e)
            }
        }
        require(handler.result.isNotEmpty()) { "没有轨迹点，请导出为轨迹 GPX" }
        return handler.result
    }

    private fun BufferedReader.readAhead(): Int {
        mark(1)
        val ch = read()
        if (ch != 0xfeff) reset()
        return ch
    }

    private class Tracks(val fallback: String) : DefaultHandler() {
        val result = mutableListOf<Trail>()
        private val path = mutableListOf<String>()
        private val text = StringBuilder()
        private var name = ""
        private var count = 0
        private var markName = ""
        private val marks = mutableListOf<Waypoint>()
        private var namespace = ""
        private var segments = mutableListOf<Segment>()
        private var points = mutableListOf<Point>()
        private lateinit var point: Point

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            error("禁止外部实体")

        override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
            require(path.size < 64) { "XML 嵌套过深" }
            if (path.isEmpty()) {
                require(local == "gpx" && attrs.getValue("version") in listOf("1.0", "1.1")) {
                    "无法识别 GPX 版本"
                }
                namespace = uri
            }
            path.add(if (uri == namespace) local else "?")
            text.setLength(0)
            when (path.joinToString("/")) {
                "gpx/trk" -> { name = fallback; segments = mutableListOf() }
                "gpx/trk/trkseg" -> points = mutableListOf()
                "gpx/wpt" -> {
                    require(marks.size < 2000) { "文件中的航点超过 2,000 个" }
                    markName = "航点 " + (marks.size + 1)
                    point = Point(requireNotNull(attrs.getValue("lat")).toDouble(),
                        requireNotNull(attrs.getValue("lon")).toDouble())
                }
                "gpx/trk/trkseg/trkpt" -> {
                    require(++count <= POINT_LIMIT) { "超过 100,000 个轨迹点" }
                    try {
                        point = Point(requireNotNull(attrs.getValue("lat")).toDouble(),
                            requireNotNull(attrs.getValue("lon")).toDouble())
                    } catch (_: IllegalArgumentException) {
                        error("第 " + count + " 个点坐标无效")
                    }
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (text.length < 1024) text.append(ch, start, minOf(length, 1024 - text.length))
        }

        override fun endElement(uri: String, local: String, q: String) {
            val value = text.toString().trim()
            when (path.joinToString("/")) {
                "gpx/trk/name" -> if (value.isNotBlank()) name = value
                "gpx/wpt/name" -> if (value.isNotBlank()) markName = value
                "gpx/wpt" -> marks.add(Waypoint(markName, point))
                "gpx/wpt/ele", "gpx/trk/trkseg/trkpt/ele" ->
                    point = point.copy(elevation = value.toDoubleOrNull()?.takeIf { it.isFinite() })
                "gpx/wpt/time", "gpx/trk/trkseg/trkpt/time" ->
                    point = point.copy(utc = runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull())
                "gpx/trk/trkseg/trkpt" -> points.add(point)
                "gpx/trk/trkseg" -> if (points.isNotEmpty()) segments.add(points)
                "gpx/trk" -> if (segments.isNotEmpty()) result.add(Trail(name, segments, marks))
            }
            path.removeAt(path.lastIndex)
            text.setLength(0)
        }
    }

    // GPX coordinates are XML decimals, which do not allow exponent notation.
    private fun decimal(value: Double): String {
        val encoded = value.toString()
        return if ('E' in encoded) java.math.BigDecimal.valueOf(value).toPlainString() else encoded
    }

    private fun escape(name: String) = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    fun write(trail: Trail, output: OutputStream) {
        val out = output.bufferedWriter(Charsets.UTF_8)
        out.write("""<?xml version="1.0" encoding="UTF-8"?>""")
        out.write("""<gpx xmlns="http://www.topografix.com/GPX/1/1" creator="TrailLite" version="1.1">""")
        for ((label, p) in trail.marks) {
            out.write("<wpt lat=\"" + decimal(p.lat) + "\" lon=\"" + decimal(p.lon) + "\">")
            p.elevation?.let { out.write("<ele>" + decimal(it) + "</ele>") }
            p.utc?.let { out.write("<time>" + Instant.ofEpochMilli(it) + "</time>") }
            out.write("<name>" + escape(label) + "</name></wpt>\n")
        }
        out.write("<trk><name>")
        out.write(escape(trail.name))
        out.write("</name>")
        for (segment in trail.segments) {
            out.write("<trkseg>")
            for (p in segment) {
                out.write("<trkpt lat=\"" + decimal(p.lat) + "\" lon=\"" + decimal(p.lon) + "\">")
                p.elevation?.let { out.write("<ele>" + decimal(it) + "</ele>") }
                p.utc?.let { out.write("<time>" + Instant.ofEpochMilli(it) + "</time>") }
                out.write("</trkpt>\n")
            }
            out.write("</trkseg>")
        }
        out.write("</trk></gpx>")
        out.flush()
    }
}
