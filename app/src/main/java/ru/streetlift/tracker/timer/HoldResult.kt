package ru.streetlift.tracker.timer

/**
 * Результат удержания: если «Стоп» нажат после сигнала цели [cap], пишется цель —
 * время, пока подходишь к телефону, не засчитывается. Сорвался раньше — как есть.
 */
fun holdResult(elapsedSec: Int, cap: Int?): Int = if (cap != null && cap > 0 && elapsedSec >= cap) cap else elapsedSec

/** Засчитываем только полные секунды, в том числе при ручном вводе. */
fun parseResult(value: String, seconds: Boolean): Int? {
    val raw = value.trim()
    if (!seconds) return raw.toIntOrNull()?.takeIf { it >= 0 }
    if (!Regex("[0-9]+([.,][0-9]*)?").matches(raw)) return null
    return raw.takeWhile { it.isDigit() }.toIntOrNull()
}
