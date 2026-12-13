package dev.vic41148.somn.feature.alarm.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimePickerState

/**
 * Rebuild policy for the alarm time dial.
 *
 * The Material3 picker keys its needle-animation state to a single [TimePickerState]
 * instance. The built-in AM/PM toggle flips noon on that same instance, leaving the
 * needle's internal Animatable at a stale angle, the first drag after the flip can
 * orphan the draw layer so the hand stops drawing until the screen reopens (numbers
 * stay, the time still moves). Replacing the instance with a fresh one re-keys every
 * per-state animation, which heals the stale state deterministically, but only when
 * no finger is on the dial, otherwise a mid-drag rebuild would fight the user's hand.
 *
 * The rebuild must also wait for Hour selection: a fresh state initializes its dial
 * animatable at the HOUR angle, so rebuilding while Minute is selected leaves the
 * hand parked at the hour angle — the minute dial reads 8 o'clock (240°) as :40
 * while the text still says :30 (device-verified). In Hour selection the fresh
 * animatable starts at the correct hour angle. A noon flip made in Minute mode is
 * therefore deferred (callers keep lastPm stale) until Hour selection returns.
 */
internal fun alarmPickerShouldRebuild(
    pointerDown: Boolean,
    nowPm: Boolean,
    lastPm: Boolean,
    selectionIsHour: Boolean
): Boolean =
    !pointerDown && nowPm != lastPm && selectionIsHour

/** Builds a fresh [TimePickerState] that mirrors [previous] but re-keys the dial animations. */
@OptIn(ExperimentalMaterial3Api::class)
internal fun rebuiltAlarmPickerState(previous: TimePickerState): TimePickerState =
    TimePickerState(
        initialHour = previous.hour,
        initialMinute = previous.minute,
        is24Hour = previous.is24hour
    ).also { it.selection = previous.selection }