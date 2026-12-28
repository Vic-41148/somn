package dev.vic41148.somn.core.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Calendar

/**
 * E1 DST regression cover for [Alarm.nextTriggerMillis]: every instant is
 * built in an explicit zone, so nothing here depends on the host timezone.
 * 2026 transitions used: America/New_York springs forward Sun 2026-03-08
 * (02:00 EST -> 03:00 EDT, 23h day) and falls back Sun 2026-11-01 (02:00 EDT
 * -> 01:00 EST, 25h day); Europe/Berlin springs forward Sun 2026-03-29
 * (02:00 CET -> 03:00 CEST) and falls back Sun 2026-10-25 (03:00 CEST ->
 * 02:00 CET).
 *
 * Pinned semantics: a wall time inside the spring gap fires shifted
 * forward out of the gap (02:30 -> 03:30); a wall time inside the fall
 * overlap fires at its earlier occurrence (the first 01:30 in New York,
 * the first 02:30 in Berlin), and nextTriggerAfterFire steps past it so a
 * repeating alarm cannot ring again in the repeated hour.
 */
class AlarmDstTransitionTest {

    private val newYork: ZoneId = ZoneId.of("America/New_York")
    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")

    private fun at(zone: ZoneId, date: LocalDate, hour: Int, minute: Int): Long =
        ZonedDateTime.of(date, java.time.LocalTime.of(hour, minute), zone)
            .toInstant().toEpochMilli()

    private fun atLocal(
        zone: ZoneId,
        dateTime: LocalDateTime,
        preferredOffset: ZoneOffset
    ): Long = ZonedDateTime.ofLocal(dateTime, zone, preferredOffset)
        .toInstant().toEpochMilli()

    private fun fields(millis: Long, zone: ZoneId): Triple<LocalDate, java.time.LocalTime, ZoneOffset> =
        ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), zone).let {
            Triple(it.toLocalDate(), it.toLocalTime(), it.offset)
        }

    @Test
    fun `new york spring gap alarm fires shifted forward out of the gap`() {
        val alarm = Alarm(hour = 2, minute = 30)
        val now = at(newYork, LocalDate.of(2026, 3, 7), 12, 0)
        val result = alarm.nextTriggerMillis(now, newYork)
        assertEquals(
            Triple(
                LocalDate.of(2026, 3, 8),
                java.time.LocalTime.of(3, 30),
                ZoneOffset.ofHours(-4)
            ),
            fields(result, newYork)
        )
    }

    @Test
    fun `new york spring gap alarm set the same morning still fires today`() {
        val alarm = Alarm(hour = 2, minute = 30)
        // 01:00 EST exists on Mar 8; the 02:30 setting lands in the gap.
        val now = at(newYork, LocalDate.of(2026, 3, 8), 1, 0)
        val result = alarm.nextTriggerMillis(now, newYork)
        assertEquals(
            Triple(
                LocalDate.of(2026, 3, 8),
                java.time.LocalTime.of(3, 30),
                ZoneOffset.ofHours(-4)
            ),
            fields(result, newYork)
        )
    }

    @Test
    fun `new york fall overlap alarm fires at the first daylight time occurrence`() {
        val alarm = Alarm(hour = 1, minute = 30)
        val now = at(newYork, LocalDate.of(2026, 10, 31), 12, 0)
        val result = alarm.nextTriggerMillis(now, newYork)
        val firstOccurrence = atLocal(
            newYork, LocalDateTime.of(2026, 11, 1, 1, 30), ZoneOffset.ofHours(-4)
        )
        assertEquals(firstOccurrence, result)
        assertEquals(
            Triple(
                LocalDate.of(2026, 11, 1),
                java.time.LocalTime.of(1, 30),
                ZoneOffset.ofHours(-4)
            ),
            fields(result, newYork)
        )
    }

    @Test
    fun `berlin spring gap alarm fires shifted forward out of the gap`() {
        val alarm = Alarm(hour = 2, minute = 30)
        val now = at(berlin, LocalDate.of(2026, 3, 28), 12, 0)
        val result = alarm.nextTriggerMillis(now, berlin)
        assertEquals(
            Triple(
                LocalDate.of(2026, 3, 29),
                java.time.LocalTime.of(3, 30),
                ZoneOffset.ofHours(2)
            ),
            fields(result, berlin)
        )
    }

    @Test
    fun `berlin fall overlap alarm fires at the first daylight time occurrence`() {
        val alarm = Alarm(hour = 2, minute = 30)
        val now = at(berlin, LocalDate.of(2026, 10, 24), 12, 0)
        val result = alarm.nextTriggerMillis(now, berlin)
        val firstOccurrence = atLocal(
            berlin, LocalDateTime.of(2026, 10, 25, 2, 30), ZoneOffset.ofHours(2)
        )
        assertEquals(firstOccurrence, result)
    }

    @Test
    fun `repeating sunday alarms land on the transition sunday in both zones`() {
        val sundays = setOf(Calendar.SUNDAY)

        val nySpring = Alarm(hour = 2, minute = 30, repeatDays = sundays)
            .nextTriggerMillis(at(newYork, LocalDate.of(2026, 3, 7), 12, 0), newYork)
        assertEquals(
            Triple(
                LocalDate.of(2026, 3, 8),
                java.time.LocalTime.of(3, 30),
                ZoneOffset.ofHours(-4)
            ),
            fields(nySpring, newYork)
        )

        val nyFall = Alarm(hour = 1, minute = 30, repeatDays = sundays)
            .nextTriggerMillis(at(newYork, LocalDate.of(2026, 10, 31), 12, 0), newYork)
        assertEquals(LocalDate.of(2026, 11, 1), fields(nyFall, newYork).first)
        assertEquals(ZoneOffset.ofHours(-4), fields(nyFall, newYork).third)

        val berlinSpring = Alarm(hour = 2, minute = 30, repeatDays = sundays)
            .nextTriggerMillis(at(berlin, LocalDate.of(2026, 3, 28), 12, 0), berlin)
        assertEquals(
            Triple(
                LocalDate.of(2026, 3, 29),
                java.time.LocalTime.of(3, 30),
                ZoneOffset.ofHours(2)
            ),
            fields(berlinSpring, berlin)
        )

        val berlinFall = Alarm(hour = 2, minute = 30, repeatDays = sundays)
            .nextTriggerMillis(at(berlin, LocalDate.of(2026, 10, 24), 12, 0), berlin)
        assertEquals(LocalDate.of(2026, 10, 25), fields(berlinFall, berlin).first)
        assertEquals(ZoneOffset.ofHours(2), fields(berlinFall, berlin).third)
    }

    @Test
    fun `re-arm after a fall overlap firing moves to the next sunday not the repeated hour`() {
        val alarm = Alarm(hour = 1, minute = 30, repeatDays = setOf(Calendar.SUNDAY))
        val scheduled = alarm.nextTriggerMillis(
            at(newYork, LocalDate.of(2026, 10, 31), 12, 0), newYork
        )
        // Smart wake fires 20 minutes before the scheduled first occurrence.
        val result = alarm.nextTriggerAfterFire(
            firedAtMillis = scheduled - 20 * 60_000L,
            scheduledTriggerMillis = scheduled,
            zone = newYork
        )
        assertEquals(
            Triple(
                LocalDate.of(2026, 11, 8),
                java.time.LocalTime.of(1, 30),
                ZoneOffset.ofHours(-5)
            ),
            fields(result, newYork)
        )
    }

    @Test
    fun `re-arm after a spring gap firing lands at the plain wall time next sunday`() {
        val alarm = Alarm(hour = 2, minute = 30, repeatDays = setOf(Calendar.SUNDAY))
        val scheduled = alarm.nextTriggerMillis(
            at(berlin, LocalDate.of(2026, 3, 28), 12, 0), berlin
        )
        val result = alarm.nextTriggerAfterFire(
            firedAtMillis = scheduled - 20 * 60_000L,
            scheduledTriggerMillis = scheduled,
            zone = berlin
        )
        assertEquals(
            Triple(
                LocalDate.of(2026, 4, 5),
                java.time.LocalTime.of(2, 30),
                ZoneOffset.ofHours(2)
            ),
            fields(result, berlin)
        )
    }
}
