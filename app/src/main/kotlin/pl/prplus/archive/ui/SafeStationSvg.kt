package pl.prplus.archive.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import kotlin.math.abs
import kotlin.math.ceil

/** Static geometry only, rendered by Android rather than a browser.
 * Unsupported SVG features fail closed; no href, scripts, external references,
 * animation, filters, DTD, entities, or arbitrary CSS. */
internal object SafeStationSvg {
    private const val MAX_XML = 256 * 1024
    private val numeric = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?""")
    private val pathChars = Regex("""[MmZzLlHhVvCcSsQqTtAa0-9.eE+,\s-]+""")
    private val transforms = Regex("""([a-zA-Z]+)\s*\(([^()]*)\)""")
    private val solid = Regex("""#[0-9a-fA-F]{3}(?:[0-9a-fA-F]{3})?""")
    private val styling = setOf("fill", "fill-rule", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin",
        "fill-opacity", "stroke-opacity", "opacity", "stroke-miterlimit")
    private val geometryAttrs = setOf("d", "x", "y", "width", "height", "cx", "cy", "r", "rx", "ry", "points", "x1", "x2", "y1", "y2")
    private val ordinary = setOf("id", "class", "style", "transform", "clip-rule", "viewBox", "viewbox",
        "xmlns", "xmlns:xlink", "version", "aria-label", "role", "xml:space", "preserveAspectRatio", "enable-background")
    private val shapes = setOf("path", "rect", "circle", "ellipse", "polygon", "polyline", "line")
    private data class Style(val fill: Int? = Color.BLACK, val stroke: Int? = null, val evenOdd: Boolean = false,
        val strokeWidth: Float = 1f, val cap: Paint.Cap = Paint.Cap.BUTT, val join: Paint.Join = Paint.Join.MITER,
        val miter: Float = 4f, val fillOpacity: Float = 1f, val strokeOpacity: Float = 1f, val opacity: Float = 1f)

    fun render(xml: String): Bitmap? {
        if (xml.length !in 1..MAX_XML || Regex("""<!\s*(DOCTYPE|ENTITY)""", RegexOption.IGNORE_CASE).containsMatchIn(xml)) return null
        return try { renderChecked(xml) } catch (_: RuntimeException) { null }
    }

    private fun renderChecked(xml: String): Bitmap {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val root = doc.children().singleOrNull() ?: error("SVG root")
        require(root.tagName() == "svg")
        val classes = mutableMapOf<String, Map<String, String>>()
        for (style in root.children().filter { it.tagName() == "style" }) {
            val css = style.text().ifBlank { style.data() }.replace(Regex("""/\*[\s\S]*?\*/"""), "").trim()
            val rule = Regex("""\.([a-zA-Z0-9_-]+)\s*\{([^{}]*)\}""")
            var position = 0
            for (match in rule.findAll(css)) {
                require(css.substring(position, match.range.first).isBlank())
                classes[match.groupValues[1]] = declarations(match.groupValues[2])
                position = match.range.last + 1
            }
            require(css.substring(position).isBlank() && classes.size <= 64)
        }
        val view = root.attr("viewBox").ifBlank { root.attr("viewbox") }
        val box = if (view.isNotBlank()) numbers(view, 4) else listOf(0f, 0f, length(root.attr("width")), length(root.attr("height")))
        require(box.size == 4 && box[2] in .01f..100_000f && box[3] in .01f..100_000f)
        val scale = 512f / maxOf(box[2], box[3])
        val width = ceil(box[2] * scale).toInt().coerceIn(1, 512)
        val height = ceil(box[3] * scale).toInt().coerceIn(1, 512)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(-box[0], -box[1])
        var count = 0
        var shapeCount = 0
        fun draw(element: Element, inherited: Style, depth: Int) {
            require(depth <= 12 && ++count <= 512)
            val tag = element.tagName()
            if (tag == "style") {
                require(element.parent() == root && element.attributes().all { it.key == "type" } && element.children().isEmpty())
                return
            }
            require((tag == "svg" && depth == 0) || tag == "g" || tag in shapes)
            require(element.attributes().all { it.key in styling || it.key in geometryAttrs || it.key in ordinary })
            val values = mutableMapOf<String, String>()
            for (name in styling) if (element.hasAttr(name)) values[name] = element.attr(name)
            for (name in element.classNames()) classes[name]?.let(values::putAll)
            if (element.hasAttr("style")) values.putAll(declarations(element.attr("style")))
            val style = style(inherited, values)
            canvas.save()
            try {
                if (element.hasAttr("transform")) canvas.concat(matrix(element.attr("transform")))
                val m = Matrix()
                @Suppress("DEPRECATION")
                canvas.getMatrix(m)
                val coefficients = FloatArray(9)
                m.getValues(coefficients)
                require(coefficients.all { it.isFinite() && abs(it) <= 1_000_000f })
                if (tag in shapes) {
                    require(element.children().isEmpty())
                    shapeCount++
                    val path = geometry(element)
                    path.fillType = if (style.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
                    style.fill?.let { paintPath(canvas, path, it, style.fillOpacity * style.opacity, style, false) }
                    style.stroke?.let { paintPath(canvas, path, it, style.strokeOpacity * style.opacity, style, true) }
                } else element.children().forEach { draw(it, style, depth + 1) }
            } finally { canvas.restore() }
        }
        try {
            draw(root, Style(), 0)
            require(shapeCount > 0)
            return bitmap
        } catch (e: RuntimeException) {
            bitmap.recycle()
            throw e
        }
    }

    private fun declarations(raw: String): Map<String, String> =
        raw.split(';').filter(String::isNotBlank).associate {
            val pair = it.split(':', limit = 2)
            require(pair.size == 2 && pair[0].trim() in styling)
            pair[0].trim() to pair[1].trim()
        }

    private fun color(value: String): Int? = when (value.lowercase()) {
        "none" -> null
        "black" -> Color.BLACK
        "white" -> Color.WHITE
        else -> {
            require(solid.matches(value))
            val hex = value.removePrefix("#")
            Color.parseColor("#" + if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex)
        }
    }

    private fun style(parent: Style, values: Map<String, String>): Style = parent.copy(
        fill = if ("fill" in values) color(values.getValue("fill")) else parent.fill,
        stroke = if ("stroke" in values) color(values.getValue("stroke")) else parent.stroke,
        evenOdd = values["fill-rule"]?.let { require(it in setOf("evenodd", "nonzero")); it == "evenodd" } ?: parent.evenOdd,
        strokeWidth = values["stroke-width"]?.let { length(it).also { n -> require(n in 0f..1000f) } } ?: parent.strokeWidth,
        cap = values["stroke-linecap"]?.let {
            when (it) { "butt" -> Paint.Cap.BUTT; "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; else -> error("cap") }
        } ?: parent.cap,
        join = values["stroke-linejoin"]?.let {
            when (it) { "miter" -> Paint.Join.MITER; "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; else -> error("join") }
        } ?: parent.join,
        miter = values["stroke-miterlimit"]?.let { length(it).also { n -> require(n in 1f..100f) } } ?: parent.miter,
        fillOpacity = values["fill-opacity"]?.let(::opacity) ?: parent.fillOpacity,
        strokeOpacity = values["stroke-opacity"]?.let(::opacity) ?: parent.strokeOpacity,
        opacity = parent.opacity * (values["opacity"]?.let(::opacity) ?: 1f),
    )

    private fun opacity(raw: String): Float = length(raw).also { require(it in 0f..1f) }

    private fun paintPath(canvas: Canvas, path: Path, color: Int, alpha: Float, style: Style, stroke: Boolean) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.alpha = (alpha * Color.alpha(color)).toInt().coerceIn(0, 255)
            this.style = if (stroke) Paint.Style.STROKE else Paint.Style.FILL
            strokeWidth = style.strokeWidth
            strokeCap = style.cap
            strokeJoin = style.join
            strokeMiter = style.miter
        }
        canvas.drawPath(path, paint)
    }

    private fun length(raw: String): Float {
        val value = raw.trim().removeSuffix("px")
        require(numeric.matches(value))
        return value.toFloat().also { require(it.isFinite() && abs(it) <= 100_000f) }
    }

    private fun numbers(raw: String, max: Int): List<Float> {
        val out = mutableListOf<Float>()
        var position = 0
        for (match in numeric.findAll(raw)) {
            require(raw.substring(position, match.range.first).all { it.isWhitespace() || it == ',' })
            require(out.size < max)
            out += length(match.value)
            position = match.range.last + 1
        }
        require(raw.substring(position).all { it.isWhitespace() || it == ',' })
        return out
    }

    private fun geometry(e: Element): Path {
        fun n(name: String, default: Float = 0f) = if (e.hasAttr(name)) length(e.attr(name)) else default
        return when (e.tagName()) {
            "path" -> {
                val d = e.attr("d")
                require(d.length in 1..65_536 && pathChars.matches(d))
                var count = 0
                for (value in numeric.findAll(d)) {
                    require(++count <= 25_000)
                    length(value.value)
                }
                PathParser().parsePathString(d).toPath().asAndroidPath()
            }
            "rect" -> Path().apply {
                val x = n("x"); val y = n("y"); val w = n("width"); val h = n("height")
                require(w >= 0f && h >= 0f)
                val rx = n("rx", n("ry")); val ry = n("ry", rx)
                require(rx >= 0f && ry >= 0f)
                addRoundRect(RectF(x, y, x + w, y + h), minOf(rx, w / 2), minOf(ry, h / 2), Path.Direction.CW)
            }
            "circle", "ellipse" -> Path().apply {
                val x = n("cx"); val y = n("cy")
                val rx = n("rx", n("r")); val ry = n("ry", n("r"))
                require(rx >= 0f && ry >= 0f)
                addOval(RectF(x - rx, y - ry, x + rx, y + ry), Path.Direction.CW)
            }
            "polygon", "polyline" -> Path().apply {
                val points = numbers(e.attr("points"), 4096)
                require(points.size >= 4 && points.size % 2 == 0)
                moveTo(points[0], points[1])
                for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
                if (e.tagName() == "polygon") close()
            }
            "line" -> Path().apply { moveTo(n("x1"), n("y1")); lineTo(n("x2"), n("y2")) }
            else -> error("Unsupported geometry")
        }
    }

    private fun matrix(raw: String): Matrix {
        require(raw.length <= 2048)
        val result = Matrix()
        var position = 0
        for (match in transforms.findAll(raw)) {
            require(raw.substring(position, match.range.first).all { it.isWhitespace() || it == ',' })
            val n = numbers(match.groupValues[2], 6)
            val m = Matrix()
            when (match.groupValues[1]) {
                "matrix" -> {
                    require(n.size == 6)
                    m.setValues(floatArrayOf(n[0], n[2], n[4], n[1], n[3], n[5], 0f, 0f, 1f))
                }
                "translate" -> { require(n.size in 1..2); m.setTranslate(n[0], n.getOrElse(1) { 0f }) }
                "scale" -> { require(n.size in 1..2); m.setScale(n[0], n.getOrElse(1) { n[0] }) }
                "rotate" -> {
                    require(n.size == 1 || n.size == 3)
                    if (n.size == 1) m.setRotate(n[0]) else m.setRotate(n[0], n[1], n[2])
                }
                else -> error("Unsupported transform")
            }
            result.preConcat(m)
            position = match.range.last + 1
        }
        require(raw.substring(position).all { it.isWhitespace() || it == ',' })
        return result
    }
}
