package io.github.ccch1mneyyy.dsh_app.phone.a11y

import io.github.ccch1mneyyy.dsh_app.phone.Json
import io.github.ccch1mneyyy.dsh_app.phone.SafetyRules
import io.github.ccch1mneyyy.dsh_app.phone.VisualBounds

/** Same-capture OCR only. Numbered regions still require the original coordinate admission. */
internal object LocalOcrVisual {
    data class Region(val text: String, val risk: Boolean, val legacy: String,
        val point: Pair<Int, Int>?, val bounds: Box?)

    /** Screenshot-pixel rectangles from this OCR frame, independent of the text-output budget. */
    data class Redactions(val redactedBounds: List<Box>, val secretBounds: List<Box>,
        val omitImage: Boolean = false, internal val secretLines: Set<Int> = emptySet())

    // l10n:keep external OCR labels; action risk still uses the shared sensitiveWord matcher.
    private val codeLabel = Regex("验证码|校验码|动态码|verification\\s+code|(?<![\\p{L}\\p{N}_])(?:otp|one[-\\s]time)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE)
    private val codeValue = Regex("\\p{Nd}(?:[\\p{Zs}\\t-]*\\p{Nd}){3,7}")
    private val inlineCode = Regex("^[\\s:：=]*(?:为|是)?[\\s:：=]*\\p{Nd}(?:[\\p{Zs}\\t-]*\\p{Nd}){3,7}(?![\\p{Zs}\\t-]*\\p{Nd})")

    fun redactions(result: LocalOcrResult, rawWidth: Int, rawHeight: Int, width: Int, height: Int): Redactions {
        if (result !is LocalOcrResult.Recognized)
            return Redactions(emptyList(), emptyList())
        val boxes = result.lines.map { line ->
            if (line.left >= 0 && line.top >= 0 && line.right > line.left && line.bottom > line.top &&
                line.right <= rawWidth && line.bottom <= rawHeight) Box(line.left, line.top, line.right, line.bottom)
            else null
        }
        val secretLines = result.lines.indices.filterTo(mutableSetOf()) { SafetyRules.isSecret(result.lines[it].text) }
        val values = result.lines.indices.filter { boxes[it] != null && codeValue.matches(result.lines[it].text.trim()) }
        var omitImage = false
        for ((index, line) in result.lines.withIndex()) {
            val labels = codeLabel.findAll(line.text).toList()
            if (labels.isEmpty()) continue
            secretLines += index
            val label = boxes[index]
            if (label == null) { omitImage = true; continue }
            val nearby = values.filter { value ->
                val box = checkNotNull(boxes[value])
                if (box.left >= label.right && label.rowOverlap(box) >= .5) true
                else box.top >= label.bottom && box.top - label.bottom <= maxOf(label.height, box.height) &&
                    box.left < label.right && label.left < box.right &&
                    boxes.none { between -> between != null && between.top >= label.bottom && between.bottom <= box.top &&
                        between.left < label.right && label.left < between.right }
            }
            secretLines += nearby
            // A value in the label's own OCR block is already covered by that whole rectangle.
            val inline = labels.any { inlineCode.containsMatchIn(line.text.substring(it.range.last + 1)) }
            if (!inline && nearby.isEmpty()) omitImage = true
        }
        val redacted = mutableListOf<Box>()
        val secrets = mutableListOf<Box>()
        for ((index, line) in result.lines.withIndex()) {
            val secret = index in secretLines
            if (!secret && ScreenMask.mask(line.text) == line.text) continue
            if (boxes[index] == null || width <= 0 || height <= 0) continue
            val box = Box(floor(line.left, width, rawWidth), floor(line.top, height, rawHeight),
                ceil(line.right, width, rawWidth), ceil(line.bottom, height, rawHeight))
            redacted += box
            if (secret) secrets += box
        }
        return Redactions(redacted.distinct(), secrets.distinct(), omitImage, secretLines.toSet())
    }

    /** Visible native control from this capture, already classified as an ordinary visual target. */
    data class NativeTarget(val windowId: Int, val packageName: String?, val label: String,
        val fullText: String, val bounds: Box)

    data class Output(val text: String, val sensitiveText: Boolean, val hasPoints: Boolean,
        val elements: List<ScreenElement> = emptyList(), private val regions: List<Region> = emptyList(),
        private val truncated: Boolean = false, private val readOnlyTexts: List<String> = emptyList(),
        val redactedBounds: List<Box> = emptyList(), val secretBounds: List<Box> = emptyList()) {

        /** Call only after this capture has a coordinate candidate; it does not accept that candidate. */
        fun numbered(firstId: Int, windowId: Int, packageName: String?,
                     nativeTargets: List<NativeTarget> = emptyList()): Output {
            if (!hasPoints) return this
            // l10n:keep model OCR format
            val out = StringBuilder("本机文字区域（方括号编号可用于 tap，仍走原坐标确认；V 行只读，文字不证明页面完整或目标可点击）：\n")
            val numbered = mutableListOf<ScreenElement>()
            val readOnly = mutableListOf<String>()
            var bytes = out.toString().toByteArray(Charsets.UTF_8).size
            val reserve = TRUNCATED.toByteArray(Charsets.UTF_8).size
            var clipped = truncated
            for (region in regions) {
                // A short, complete ordinary label in the same control is already addressable
                // natively. Never merge by a clipped prefix, text alone, or partial overlap.
                val box = region.bounds
                if (!region.risk && region.point != null && box != null && packageName != null &&
                    region.text.length in 1 until ScreenFormat.LABEL_CAP &&
                    nativeTargets.count { native ->
                        native.windowId == windowId && native.packageName == packageName &&
                            native.label == region.text && native.fullText == region.text &&
                            !native.bounds.isEmpty && native.bounds.left <= box.left && native.bounds.top <= box.top &&
                            native.bounds.right >= box.right && native.bounds.bottom >= box.bottom
                    } == 1) continue
                val id = firstId + numbered.size
                val label = ScreenFormat.clip(region.text, ScreenFormat.LABEL_CAP)
                // l10n:keep model OCR format; keep recognized text quoted data
                val line = if (region.point == null) region.legacy else
                    "[$id] 文字区域 ${Json.write(label)}" + (if (region.risk) " ⚠" else "") + "\n"
                val size = line.toByteArray(Charsets.UTF_8).size
                if (bytes + size + reserve > MAX_BYTES) { clipped = true; break }
                out.append(line)
                bytes += size
                if (region.point == null) { readOnly += region.text; continue }
                val fingerprint = "ocr|w$windowId|${region.bounds}|${region.text}"
                numbered += ScreenElement(id = id, windowId = windowId, packageName = packageName,
                    ref = -1, kind = ElementKind.ITEM, role = "文字区域", label = label, // l10n:keep native role
                    fullText = ScreenFormat.clip(region.text, ScreenFormat.FULL_CAP), bounds = checkNotNull(region.bounds),
                    clickable = false, longClickable = false, editable = false, password = false, secret = false,
                    checkable = false, scroll = 0, horizontal = false, viewId = null,
                    sensitiveWord = SafetyRules.sensitiveWord(region.text), listId = null, parentId = null,
                    fingerprint = fingerprint, key = "ocr|$label", coordinate = region.point, ocrText = region.text)
            }
            if (clipped) out.append(TRUNCATED)
            return copy(text = out.toString(), hasPoints = numbered.isNotEmpty(), elements = numbered.toList(),
                truncated = clipped, readOnlyTexts = readOnly.toList())
        }

        fun appendTo(screen: FormattedScreen, renderedText: String = screen.text + "\n" + text): FormattedScreen =
            if (elements.isEmpty() && readOnlyTexts.isEmpty()) screen else FormattedScreen(renderedText, screen.elements + elements,
                screen.textNodes, screen.poorTree, screen.keys + elements.map { it.key }, screen.hidden,
                screen.readOnlyOcrTexts + readOnlyTexts)
    }

    private const val MAX_BYTES = 16 * 1024
    private const val MAX_LINES = 256
    // l10n:keep model OCR diagnostics
    private const val TRUNCATED = "\n文字识别列表已截断，结果不完整；不能据此证明页面安全。"

    /** The caller establishes ownership, bounded capture dimensions and the raw bitmap's linear
     * correspondence to viewport. MAIN scales to 1300; BG retains its bounded capture dimensions. */
    fun format(result: LocalOcrResult, rawWidth: Int, rawHeight: Int,
        viewport: VisualBounds, geometry: ImageGeometry): Output {
        if (result !is LocalOcrResult.Recognized) return Output(LocalOcrBoundary.message(result), false, false)
        val redactions = redactions(result, rawWidth, rawHeight, geometry.width, geometry.height)
        val sensitive = redactions.secretLines.isNotEmpty() || result.lines.any { ScreenMask.mask(it.text) != it.text }
        var hasPoints = false
        val regions = mutableListOf<Region>()
        var truncated = false
        // l10n:keep model OCR format
        val out = StringBuilder("本机文字区域（截图像素 ${geometry.width}×${geometry.height}）：V 编号不是 tap 的原生 id；坐标仅供 tap_xy，仍须原有确认。文字不证明完整、安全或可点击。\n")
        if (redactions.omitImage) out.append("未能定位验证码值，已省略整张截图；本机文字只读。\n") // l10n:keep model OCR result
        var bytes = out.toString().toByteArray(Charsets.UTF_8).size
        val reserve = TRUNCATED.toByteArray(Charsets.UTF_8).size
        val validGeometry = rawWidth > 0 && rawHeight > 0 && viewport.valid &&
            viewport.right.toLong() - viewport.left <= Int.MAX_VALUE &&
            viewport.bottom.toLong() - viewport.top <= Int.MAX_VALUE &&
            geometry.width > 0 && geometry.height > 0 &&
            geometry.originX == viewport.left && geometry.originY == viewport.top &&
            geometry.scaleX.isFinite() && geometry.scaleY.isFinite() &&
            geometry.scaleX > 0f && geometry.scaleY > 0f &&
            geometry.scaleX == geometry.width.toFloat() / (viewport.right - viewport.left) &&
            geometry.scaleY == geometry.height.toFloat() / (viewport.bottom - viewport.top)
        for ((index, line) in result.lines.withIndex()) {
            if (index == MAX_LINES) { out.append(TRUNCATED); truncated = true; break }
            // A code value split from its label is private in text as well as in image pixels.
            val secret = index in redactions.secretLines
            val text = if (secret) SafetyRules.MASK else ScreenMask.mask(line.text)
            val privateText = secret || text != line.text
            val risk = secret || SafetyRules.sensitiveWord(line.text) != null
            val validBox = rawWidth > 0 && rawHeight > 0 && line.left >= 0 && line.top >= 0 &&
                line.right > line.left && line.bottom > line.top && line.right <= rawWidth && line.bottom <= rawHeight
            val box = if (validBox && validGeometry) VisualBounds(
                floor(line.left, geometry.width, rawWidth), floor(line.top, geometry.height, rawHeight),
                ceil(line.right, geometry.width, rawWidth), ceil(line.bottom, geometry.height, rawHeight)) else null
            val x = if (box != null && !privateText && !redactions.omitImage) hit(box.left, box.right, viewport.left,
                viewport.right - viewport.left, rawWidth, line.left, line.right) { geometry.toScreen(it, 0)!!.first } else null
            val y = if (box != null && !privateText && !redactions.omitImage) hit(box.top, box.bottom, viewport.top,
                viewport.bottom - viewport.top, rawHeight, line.top, line.bottom) { geometry.toScreen(0, it)!!.second } else null
            val point = if (x != null && y != null && redactions.redactedBounds.none { it.contains(x, y) }) x to y else null
            // l10n:keep model OCR format; quote after masking, never interpolate raw OCR
            val record = "V${index + 1} ${Json.write(text)}" +
                (if (risk) " [敏感线索，需逐步确认或交用户]" else "") +
                (if (box != null) " box=[${box.left},${box.top},${box.right},${box.bottom})" else "") +
                (if (point != null) " point=(${point.first},${point.second})" else " [只读文字，未提供点击点]") + "\n"
            val size = record.toByteArray(Charsets.UTF_8).size
            if (bytes + size + reserve > MAX_BYTES) { out.append(TRUNCATED); truncated = true; break }
            out.append(record)
            val bounds = if (point != null) Box(
                viewport.left + floor(line.left, viewport.right - viewport.left, rawWidth),
                viewport.top + floor(line.top, viewport.bottom - viewport.top, rawHeight),
                viewport.left + ceil(line.right, viewport.right - viewport.left, rawWidth),
                viewport.top + ceil(line.bottom, viewport.bottom - viewport.top, rawHeight)) else null
            regions += Region(text, risk, record, point, bounds)
            if (point != null) hasPoints = true
            bytes += size
        }
        return Output(out.toString(), sensitive, hasPoints, regions = regions.toList(), truncated = truncated,
            readOnlyTexts = regions.map { it.text }, redactedBounds = redactions.redactedBounds, secretBounds = redactions.secretBounds)
    }

    private fun floor(value: Int, shown: Int, raw: Int): Int = (value.toLong() * shown / raw).toInt()
    private fun ceil(value: Int, shown: Int, raw: Int): Int = ((value.toLong() * shown + raw - 1) / raw).toInt()

    /** Real Float division/addition/roundToInt are monotone for finite positive scale.
     * Lower-bound search includes plateaus and saturation; the upper edge is checked separately.
     * The domain is the outward screenshot box, not the entire screenshot. Float quantization
     * may leave a valid point outside this box; we deliberately do not expose that point. */
    private fun hit(start: Int, end: Int, origin: Int, viewport: Int,
        raw: Int, low: Int, high: Int, toDevice: (Int) -> Int): Int? {
        val lower = low.toLong() * viewport
        var lo = start
        var hi = end
        while (lo < hi) {
            val mid = ((lo.toLong() + hi) / 2).toInt()
            val actual = (toDevice(mid).toLong() - origin) * raw
            if (actual < lower) lo = mid + 1 else hi = mid
        }
        if (lo == end) return null
        val actual = (toDevice(lo).toLong() - origin) * raw
        return if (actual >= lower && actual < high.toLong() * viewport) lo else null
    }
}
