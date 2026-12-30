package com.nihil.music.shared

enum class StatsPeriod(val label: String) {
    DAY("День"),
    WEEK("Неделя"),
    MONTH("Месяц"),
    ALL("Всё время"),
}

data class ChartBucket(
    val label: String,
    val listenedMinutes: Float,
    val plays: Int,
)

object StatsCalculations {
    fun computeDeltaPercent(period: StatsPeriod, totalMs: Long, prevMs: Long): Int? = when {
        period == StatsPeriod.ALL -> null
        prevMs <= 0L && totalMs > 0L -> 100
        prevMs <= 0L -> null
        else -> (((totalMs - prevMs).toFloat() / prevMs) * 100f).toInt()
    }

    fun computeCompletionRate(totalPlays: Int, completedPlays: Int): Int =
        if (totalPlays > 0) ((completedPlays.toFloat() / totalPlays) * 100f).toInt().coerceIn(0, 100) else 0
}
