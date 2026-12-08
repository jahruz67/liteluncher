package dev.liteluncher.platform

import dev.liteluncher.data.WidgetItem

/** All coordinates are zero-based. Failed placements leave persisted widgets recoverable. */
internal object WidgetGrid {
    fun overlaps(a: WidgetItem, b: WidgetItem): Boolean =
        a.page == b.page && a.column < b.column + b.columns && a.column + a.columns > b.column &&
            a.row < b.row + b.rows && a.row + a.rows > b.row

    fun fits(item: WidgetItem, others: List<WidgetItem>, columns: Int, rows: Int): Boolean =
        item.column >= 0 && item.row >= 0 && item.columns > 0 && item.rows > 0 &&
            item.columns <= columns && item.rows <= rows &&
            item.column <= columns - item.columns && item.row <= rows - item.rows &&
            others.none { it.id != item.id && overlaps(item, it) }

    fun place(item: WidgetItem, others: List<WidgetItem>, columns: Int, rows: Int): WidgetItem? {
        if (item.columns !in 1..columns || item.rows !in 1..rows) return null
        if (fits(item, others, columns, rows)) return item
        val grid = OccupiedCells(columns, rows)
        others.forEach { if (it.page == item.page && it.id != item.id) grid.reserve(it) }
        return grid.firstAvailable(item)
    }

    data class Layout(val placed: List<WidgetItem>, val overflow: List<WidgetItem>)

    fun arrange(items: List<WidgetItem>, columns: Int, rows: Int, blocked: List<WidgetItem> = emptyList()): Layout {
        if (items.isEmpty()) return Layout(emptyList(), emptyList())
        val unique = items.distinctBy { it.id }
        val grids = mutableMapOf<Int, OccupiedCells>()
        fun grid(page: Int) = grids.getOrPut(page) { OccupiedCells(columns, rows) }
        blocked.forEach { grid(it.page).reserve(it) }
        val placements = hashMapOf<Int, WidgetItem>()
        val overflow = mutableListOf<WidgetItem>()
        for (item in unique) {
            val page = grid(item.page)
            if (page.isFree(item.column, item.row, item.columns, item.rows)) {
                page.reserve(item)
                placements[item.id] = item
            }
        }
        for (item in unique) {
            if (item.id in placements) continue
            val page = grid(item.page)
            val next = page.firstAvailable(item)
            if (next == null) overflow.add(item)
            else {
                page.reserve(next)
                placements[item.id] = next
            }
        }
        return Layout(unique.mapNotNull { placements[it.id] }, overflow)
    }

    private class OccupiedCells(private val columns: Int, private val rows: Int) {
        private val cells = BooleanArray(columns * rows)

        fun reserve(item: WidgetItem) {
            if (item.columns <= 0 || item.rows <= 0) return
            val left = item.column.coerceAtLeast(0)
            val right = (item.column.toLong() + item.columns).coerceAtMost(columns.toLong()).toInt()
            val top = item.row.coerceAtLeast(0)
            val bottom = (item.row.toLong() + item.rows).coerceAtMost(rows.toLong()).toInt()
            if (left >= right || top >= bottom) return
            for (row in top until bottom) {
                cells.fill(true, row * columns + left, row * columns + right)
            }
        }

        fun isFree(column: Int, row: Int, width: Int, height: Int): Boolean {
            if (width !in 1..columns || height !in 1..rows ||
                column !in 0..(columns - width) || row !in 0..(rows - height)) return false
            for (y in row until row + height) for (x in column until column + width) {
                if (cells[y * columns + x]) return false
            }
            return true
        }

        fun firstAvailable(item: WidgetItem): WidgetItem? {
            if (item.columns !in 1..columns || item.rows !in 1..rows) return null
            for (row in 0..(rows - item.rows)) for (column in 0..(columns - item.columns)) {
                if (isFree(column, row, item.columns, item.rows)) return item.copy(column = column, row = row)
            }
            return null
        }
    }
}
