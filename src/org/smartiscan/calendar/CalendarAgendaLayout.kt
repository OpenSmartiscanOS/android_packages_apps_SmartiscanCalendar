package org.smartiscan.calendar

/**
 * Spacing in the phone month/week agenda, expressed in 1080-wide design pixels.
 * The A11 ListView header and cover margins overlap at their row boundaries.
 * Measured on the same 2026-12-16 card, the first cover starts 28 pixels below
 * the agenda viewport. The following 120-pixel covers are separated by 13.
 */
internal fun agendaTopMargin(first: Boolean): Int = if (first) 28 else 13
