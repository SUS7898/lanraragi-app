package com.sus7898.lrrviewer.ui.reader

import com.sus7898.lrrviewer.data.PageSize

/** Tiles taller than this (source pixels) are split so no single bitmap exceeds the GPU texture limit. */
const val MAX_TILE_HEIGHT_PX = 2048

/** Aspect (w/h) used for pages whose size is not known yet. */
const val PENDING_ASPECT = 0.7f

/**
 * Narrowest row (w/h). A row is as wide as the screen, times the zoom, so its height is that width divided by the aspect;
 * Compose cannot lay out more than 65,534 px at such widths and throws. 0.2 keeps a 3840 px screen at 3× below it.
 */
const val MIN_ROW_ASPECT = 0.2f

/** Widest row; also the widest page of the horizontal strip. */
const val MAX_ROW_ASPECT = 50f

/** Narrowest page of the horizontal strip, which is as high as the screen: a sliver, but there. */
private const val MIN_STRIP_ASPECT = 0.02f

/** More bands than this only come from a broken or hostile size (a 1 px wide page): shown as one row. */
private const val MAX_TILES_PER_PAGE = 500

/** Aspect of a page in the horizontal strip, kept within what Compose can lay out. */
val PageSize.stripAspect: Float get() = aspect.coerceIn(MIN_STRIP_ASPECT, MAX_ROW_ASPECT)

/**
 * One LazyColumn row of the webtoon reader. [key] stays identical when a Pending page resolves into a Whole
 * page or its first Tile, so the scroll anchor does not jump when sizes arrive.
 */
sealed interface WebtoonItem {
    val page: Int
    val aspect: Float
    val key: String

    /** Size unknown: a placeholder is shown while the dimensions are read. */
    data class Pending(override val page: Int) : WebtoonItem {
        override val aspect: Float get() = PENDING_ASPECT
        override val key: String get() = "${page}_0"
    }

    /** Fits in one tile: rendered by Coil at the composable size. A row wider than the page itself shows it whole, in the middle. */
    data class Whole(override val page: Int, val size: PageSize) : WebtoonItem {
        override val aspect: Float get() = size.aspect.coerceIn(MIN_ROW_ASPECT, MAX_ROW_ASPECT)
        override val key: String get() = "${page}_0"
    }

    /** Horizontal band [top, top+height) of a tall page, decoded with BitmapRegionDecoder. */
    data class Tile(
        override val page: Int,
        val index: Int,
        val count: Int,
        val top: Int,
        val height: Int,
        val width: Int,
    ) : WebtoonItem {
        override val aspect: Float get() = width.toFloat() / height
        override val key: String get() = "${page}_$index"
    }
}

/**
 * Builds the row list for [pageCount] pages from the sizes known so far. Narrow pages get lower bands ([MIN_ROW_ASPECT]), but
 * only pages that need bands at all: the region decoder reads no GIF, so a page that fits in one bitmap stays [WebtoonItem.Whole].
 */
fun buildWebtoonItems(pageCount: Int, sizes: Map<Int, PageSize>, maxTileHeight: Int = MAX_TILE_HEIGHT_PX): List<WebtoonItem> =
    buildList {
        for (page in 0 until pageCount) {
            val size = sizes[page]
            when {
                size == null || size.width <= 0 || size.height <= 0 -> add(WebtoonItem.Pending(page))
                else -> {
                    val tileHeight = minOf(maxTileHeight, (size.width / MIN_ROW_ASPECT).toInt())
                    val count = if (size.height <= maxTileHeight) 1 else (size.height - 1) / tileHeight + 1
                    if (count == 1 || count > MAX_TILES_PER_PAGE) add(WebtoonItem.Whole(page, size))
                    else for (i in 0 until count) {
                        val top = i * tileHeight
                        add(WebtoonItem.Tile(page, i, count, top, minOf(tileHeight, size.height - top), size.width))
                    }
                }
            }
        }
    }

/** Index of the first row that belongs to [page], or null when the list is empty. */
fun List<WebtoonItem>.firstIndexOfPage(page: Int): Int? =
    indexOfFirst { it.page == page }.takeIf { it >= 0 } ?: lastIndex.takeIf { it >= 0 }

/** Largest power of two by which a [sourceWidth]px image can be downsampled and still cover [targetWidth]px. */
fun sampleSizeFor(sourceWidth: Int, targetWidth: Int): Int {
    if (sourceWidth <= 0 || targetWidth <= 0) return 1
    var sample = 1
    while (sourceWidth / (sample * 2) >= targetWidth) sample *= 2
    return sample
}

/** Auto-scroll speed: step 1..10 → 30..300 dp per second. */
fun autoScrollPxPerSecond(speedStep: Int, density: Float): Float = speedStep.coerceIn(1, 10) * 30f * density

/** True when [index] is the last row of its page (a page gap goes below it, never between the tiles of one page). */
fun List<WebtoonItem>.isPageEnd(index: Int): Boolean = getOrNull(index + 1)?.page != getOrNull(index)?.page
