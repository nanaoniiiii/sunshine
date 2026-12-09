package com.alkaidlab.sunshine.service

internal object EncoderGeometry {
    data class Size(val width: Int, val height: Int)

    fun candidates(
        requested: Size,
        maximum: Size,
        widthAlignment: Int,
        heightAlignment: Int,
        supportsSize: (Size) -> Boolean,
        supportsRate: (Size) -> Boolean
    ): List<Size> {
        if (requested.width <= 0 || requested.height <= 0) return emptyList()
        val xStep = chromaAlignment(widthAlignment)
        val yStep = chromaAlignment(heightAlignment)
        val maxWidth = maximum.width / xStep * xStep
        val maxHeight = maximum.height / yStep * yStep
        if (maxWidth <= 0 || maxHeight <= 0) return emptyList()
        val fit = CaptureGeometry.fit(requested.width, requested.height,
            minOf(requested.width, maxWidth), minOf(requested.height, maxHeight))
        val atRate = mutableListOf<Size>()
        val sizeOnly = mutableListOf<Size>()
        // Keep the closest size first. Driver rejection can fall back to a
        // proportionally smaller canvas without changing portrait/landscape.
        for (scale in listOf(16, 15, 14, 12, 10, 8)) {
            val width = (fit.width.toLong() * scale / 16).toInt().coerceAtLeast(1)
            val height = (fit.height.toLong() * scale / 16).toInt().coerceAtLeast(1)
            val nearby = neighbors(width, xStep, maxWidth).flatMap { w ->
                neighbors(height, yStep, maxHeight).map { h -> Size(w, h) }
            }.filter { size ->
                when {
                    requested.width < requested.height -> size.width <= size.height
                    requested.width > requested.height -> size.width >= size.height
                    else -> true
                }
            }.sortedBy { size ->
                val dx = (size.width - width).toDouble() / width
                val dy = (size.height - height).toDouble() / height
                dx * dx + dy * dy
            }.filter(supportsSize)
            nearby.firstOrNull()?.let(sizeOnly::add)
            nearby.firstOrNull(supportsRate)?.let(atRate::add)
        }
        return (sizeOnly.take(1) + atRate + sizeOnly).distinct().take(6)
    }

    private fun chromaAlignment(value: Int): Int {
        val alignment = value.coerceIn(1, 4096)
        return if (alignment % 2 == 0) alignment else alignment * 2
    }

    private fun neighbors(value: Int, alignment: Int, maximum: Int): List<Int> {
        val lower = value / alignment * alignment
        val upper = if (lower == value || lower >= maximum) lower else lower + alignment
        return listOf(upper, lower).distinct().filter { it in 1..maximum }
    }
}
