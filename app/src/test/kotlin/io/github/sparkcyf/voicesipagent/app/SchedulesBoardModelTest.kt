package io.github.sparkcyf.voicesipagent.app

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulesBoardModelTest {
    private val zone = ZoneId.of("Asia/Aden")
    private fun ms(d: Int, h: Int) = java.time.LocalDate.of(2026, 11, 30).plusDays(d - 30L).atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
    private val now = ms(30, 12)

    @Test fun bucketsFollowStatusAndDay() {
        assertEquals(ScheduleBucket.OVERDUE, SchedulesBoardModel.bucketOf("pending", ms(29, 9), now, zone))
        assertEquals(ScheduleBucket.OVERDUE, SchedulesBoardModel.bucketOf("queued", ms(30, 9), now, zone))
        assertEquals(ScheduleBucket.TODAY, SchedulesBoardModel.bucketOf("pending", ms(30, 18), now, zone))
        assertEquals(ScheduleBucket.UPCOMING, SchedulesBoardModel.bucketOf("pending", ms(31, 9), now, zone))
        assertEquals(ScheduleBucket.DONE, SchedulesBoardModel.bucketOf("cancelled", ms(31, 9), now, zone))
        assertEquals(ScheduleBucket.DONE, SchedulesBoardModel.bucketOf("sent", ms(29, 9), now, zone))
    }

    @Test fun ordersActiveSoonestFirstThenDoneNewestFirst() {
        val calls = listOf(
            CallSchedule(id = "a", customerId = "", phone = "+967777000001", runAt = ms(31, 9)),
            CallSchedule(id = "b", customerId = "", phone = "+967777000001", runAt = ms(29, 9)),
            CallSchedule(id = "c", customerId = "", phone = "+967777000001", runAt = ms(20, 9), status = "cancelled"),
            CallSchedule(id = "d", customerId = "", phone = "+967777000001", runAt = ms(25, 9), status = "completed"),
        )
        val ids = SchedulesBoardModel.build(calls, emptyList(), emptyList(), now, zone).map { it.id }
        assertEquals(listOf("b", "a", "d", "c"), ids)
    }

    @Test fun resolvesCustomerNameAndFallsBack() {
        val customers = listOf(VoicxCustomer(id = "c1", phone = "+967777000001", name = "علي"))
        val items = SchedulesBoardModel.build(
            listOf(CallSchedule(id = "a", customerId = "c1", phone = "+967777000001", runAt = ms(31, 9))),
            listOf(SmsSchedule(id = "s", phone = "+967733000000", runAt = ms(31, 10), message = "x")),
            customers, now, zone,
        )
        assertEquals("علي", items.first { it.id == "a" }.customerName)
        assertEquals("عميل غير محفوظ", items.first { it.id == "s" }.customerName)
        assertEquals(ScheduleKind.SMS, items.first { it.id == "s" }.kind)
        assertEquals("x", items.first { it.id == "s" }.message)
    }

    @Test fun onlyActiveNonRunningItemsAreCancellable() {
        val items = SchedulesBoardModel.build(
            listOf(
                CallSchedule(id = "p", customerId = "", phone = "+967777000001", runAt = ms(31, 9)),
                CallSchedule(id = "r", customerId = "", phone = "+967777000001", runAt = ms(31, 9), status = "running"),
                CallSchedule(id = "x", customerId = "", phone = "+967777000001", runAt = ms(31, 9), status = "cancelled"),
            ), emptyList(), emptyList(), now, zone)
        assertTrue(items.first { it.id == "p" }.cancellable)
        assertFalse(items.first { it.id == "r" }.cancellable)
        assertFalse(items.first { it.id == "x" }.cancellable)
    }

    @Test fun countsPerBucket() {
        val items = SchedulesBoardModel.build(
            listOf(CallSchedule(id = "a", customerId = "", phone = "+967777000001", runAt = ms(29, 9))), emptyList(), emptyList(), now, zone)
        assertEquals(1, SchedulesBoardModel.counts(items)[ScheduleBucket.OVERDUE])
        assertEquals(0, SchedulesBoardModel.counts(items)[ScheduleBucket.TODAY])
    }

    @Test fun labelsAreArabic() {
        assertEquals("بانتظار التنفيذ", SchedulesBoardModel.statusLabel("pending"))
        assertEquals("أسبوعي", SchedulesBoardModel.recurrenceLabel("weekly"))
        assertEquals("مرة واحدة", SchedulesBoardModel.recurrenceLabel(""))
    }

    @Test fun defaultFilterHidesFinishedAppointments() {
        val items = SchedulesBoardModel.build(
            listOf(
                CallSchedule(id = "a", customerId = "", phone = "+967777000001", runAt = ms(31, 9)),
                CallSchedule(id = "d", customerId = "", phone = "+967777000001", runAt = ms(25, 9), status = "completed"),
            ), emptyList(), emptyList(), now, zone)
        assertEquals(listOf("a"), SchedulesBoardModel.filter(items, null).map { it.id })
        assertEquals(listOf("d"), SchedulesBoardModel.filter(items, ScheduleBucket.DONE).map { it.id })
    }
}
