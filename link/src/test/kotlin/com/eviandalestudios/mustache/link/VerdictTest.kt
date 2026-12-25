package com.eviandalestudios.mustache.link

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerdictTest {
    private val music = "music"; private val stories = "stories"
    private val zone = ZoneId.of("America/Chicago")
    // 2026-12-23 is a Wednesday, 2026-12-26 a Saturday.
    private fun at(day: Int, h: Int, m: Int = 0, year: Int = 2026) = ZonedDateTime.of(year, 12, day, h, m, 0, 0, zone)
    private fun verdict(r: Rules, now: ZonedDateTime = at(23, 12), used: Map<String, Long> = emptyMap(), free: Long = 0) =
        Verdict(r, setOf(music, stories), now, DayUsage(now.toLocalDate().toString(), used), free)

    @Test fun `no rules means the usual apps only`() {
        val v = verdict(Rules())
        assertNull(v.block(music))
        assertEquals(Block.NOT_ALLOWED, v.block("game"))
    }

    @Test fun `a parent can add and remove apps`() {
        val v = verdict(Rules(apps = mapOf("game" to AppRule(true), stories to AppRule(false))))
        assertNull(v.block("game"))
        assertEquals(Block.NOT_ALLOWED, v.block(stories))
    }

    @Test fun `bedtime runs past midnight`() {
        val r = Rules(bedtime = Bedtime(20 * 60, 7 * 60))
        assertNull(verdict(r, at(23, 19, 59)).block(music))
        assertEquals(Block.BEDTIME, verdict(r, at(23, 20)).block(music))
        assertEquals(Block.BEDTIME, verdict(r, at(23, 6, 59)).block(music))
        assertNull(verdict(r, at(23, 7)).block(music))
    }

    @Test fun `bedtime within one day`() {
        val r = Rules(bedtime = Bedtime(13 * 60, 15 * 60))
        assertNull(verdict(r, at(23, 12)).block(music))
        assertEquals(Block.BEDTIME, verdict(r, at(23, 14)).block(music))
        assertNull(verdict(r, at(23, 15)).block(music))
    }

    @Test fun `a clock that fell back to 1970 is not bedtime`() {
        assertNull(verdict(Rules(bedtime = Bedtime(20 * 60, 7 * 60)), at(23, 0, year = 1970)).block(music))
    }

    @Test fun `weekday and weekend limits count all apps together`() {
        val r = Rules(weekdayLimitMin = 60, weekendLimitMin = 120)
        val used = mapOf(music to 1800L, stories to 1800L)
        assertEquals(Block.DAY_LIMIT, verdict(r, at(23, 12), used).block(music))
        assertNull(verdict(r, at(26, 12), used).block(music))
        assertNull(verdict(r, at(23, 12), mapOf(music to 3599L)).block(music))
    }

    @Test fun `app limit stops only that app`() {
        val v = verdict(Rules(apps = mapOf(music to AppRule(true, 30))), used = mapOf(music to 1800L))
        assertEquals(Block.APP_LIMIT, v.block(music))
        assertNull(v.block(stories))
    }

    @Test fun `yesterday's use doesn't count`() {
        val v = Verdict(Rules(weekdayLimitMin = 1), setOf(music), at(23, 12), DayUsage("2026-12-22", mapOf(music to 999L)), 0)
        assertNull(v.block(music))
    }

    @Test fun `extra time beats limits and bedtime but not pause`() {
        val now = at(23, 21); val free = now.toInstant().toEpochMilli() + 1000
        val r = Rules(weekdayLimitMin = 0, bedtime = Bedtime(20 * 60, 7 * 60))
        assertNull(verdict(r, now, free = free).block(music))
        assertEquals(Block.PAUSED, verdict(r.copy(paused = true), now, free = free).block(music))
        assertEquals(Block.BEDTIME, verdict(r, now, free = free - 1000).block(music))
    }

    @Test fun `next change is the earliest of limit, bedtime, extra time and midnight`() {
        val min = 60_000L
        assertEquals(12 * 60 * min, verdict(Rules()).nextChangeMs(null))
        val r = Rules(weekdayLimitMin = 30, bedtime = Bedtime(20 * 60, 7 * 60))
        assertEquals(8 * 60 * min, verdict(r).nextChangeMs(null))
        assertEquals(20 * min, verdict(r, used = mapOf(music to 600L)).nextChangeMs(music))
        val now = at(23, 12)
        assertEquals(5 * min, verdict(r, now, free = now.toInstant().toEpochMilli() + 5 * min).nextChangeMs(music))
    }

    @Test fun `numbers a phone must never send are put right`() {
        val r = Rules(
            apps = mapOf(music to AppRule(true, -5), stories to AppRule(true, 99_999)),
            weekdayLimitMin = -1, weekendLimitMin = 5_000, bedtime = Bedtime(-60, 24 * 60 + 30),
        ).sane()
        assertEquals(0, r.apps[music]?.limitMin)
        assertEquals(DAY_MIN, r.apps[stories]?.limitMin)
        assertEquals(0, r.weekdayLimitMin)
        assertEquals(DAY_MIN, r.weekendLimitMin)
        assertEquals(Bedtime(23 * 60, 30), r.bedtime)
        // A bedtime that starts and ends at the same minute is no bedtime.
        assertNull(Rules(bedtime = Bedtime(60, 24 * 60 + 60)).sane().bedtime)
        val fine = Rules(rev = 4, apps = mapOf(music to AppRule(false, 30)), weekdayLimitMin = 60, bedtime = Bedtime(20 * 60, 7 * 60), paused = true)
        assertEquals(fine, fine.sane())
    }

    @Test fun `rules that slipped through anyway don't stop the player`() {
        for (bed in listOf(Bedtime(-1, 7 * 60), Bedtime(20 * 60, -90), Bedtime(Int.MIN_VALUE, Int.MAX_VALUE))) {
            val v = verdict(Rules(bedtime = bed, weekdayLimitMin = -3, apps = mapOf(music to AppRule(true, -3))))
            v.block(music)
            assertTrue(v.nextChangeMs(music) > 0)
        }
    }

    @Test fun `words from a newer or older version are skipped, not fatal`() {
        // A newer player names a reason this phone has never heard of, and adds a field.
        val app = LinkJson.decodeFromString(AppInfo.serializer(), """{"pkg":"a","label":"A","allowed":true,"block":"HOMEWORK_FIRST","soon":1}""")
        assertNull(app.block)
        // An older player says nothing about permissions or its time zone.
        val old = LinkJson.decodeFromString(PlayerStatus.serializer(),
            """{"model":"G7","version":"0.4.0","batteryPercent":50,"charging":false,"rules":{},"apps":[{"pkg":"a","label":"A","allowed":true}],"now":1}""")
        assertNull(old.zone); assertNull(old.apps[0].asks); assertNull(old.apps[0].may)
        // What an older phone sends still reads the same.
        assertEquals(Request.SetVolumeLimit(60), LinkJson.decodeFromString(Request.serializer(), """{"type":"volume","percent":60}"""))
        val sent = LinkJson.encodeToString(Request.serializer(), Request.SetAppPermissions("a", listOf("microphone")))
        assertEquals(Request.SetAppPermissions("a", listOf("microphone")), LinkJson.decodeFromString(Request.serializer(), sent))
    }
}
