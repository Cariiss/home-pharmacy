package ru.homepharmacy

import kotlinx.coroutines.runBlocking

import org.junit.Assert.*
import org.junit.Test
import ru.homepharmacy.data.*

class ExpiryTest {
    private val item = PackageItem(1, 1, "C", "2026-12-26", 2, null, 7, "expiring")

    @Test fun thresholdInclusive() = assertTrue(shouldNotify(item, 7, false))
    @Test fun lastDay() = assertTrue(shouldNotify(item.copy(daysLeft = 0), 7, false))
    @Test fun noRepeat() = assertFalse(shouldNotify(item, 7, true))
    @Test fun pastDate() = assertFalse(shouldNotify(item.copy(daysLeft = -1), 7, false))
    @Test fun newThreshold() = assertFalse(shouldNotify(item.copy(daysLeft = 8), 7, false))
    @Test fun otherStatus() = assertFalse(shouldNotify(item.copy(status = "ok"), 7, false))

    @Test fun cancelOnlyDeletedPackageAfterSuccess() = runBlocking {
        val actions = mutableListOf<String>()
        Expiry.deletePackage(42, { actions.add("delete $it") }, { actions.add("cancel $it") })
        assertEquals(listOf("delete 42", "cancel 42"), actions)
    }

    @Test fun keepNotificationWhenDeletionFails() = runBlocking {
        val result = runCatching {
            Expiry.deletePackage(42, { error("offline") }, { fail("Notification was cancelled") })
        }
        assertEquals("offline", result.exceptionOrNull()?.message)
    }
}
