package com.lagradost.cloudstream3.desktop.data.hero

internal fun heroPrefetchIndices(itemCount: Int, currentIndex: Int, lookaheadCount: Int = 3): List<Int> {
    if (itemCount <= 0 || currentIndex !in 0 until itemCount || lookaheadCount <= 0) return emptyList()
    return (0 until minOf(itemCount, lookaheadCount)).map { offset -> (currentIndex + offset) % itemCount }
}
