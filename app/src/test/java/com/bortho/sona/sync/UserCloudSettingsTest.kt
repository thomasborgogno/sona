package com.bortho.sona.sync

import com.bortho.sona.data.AppSettings
import com.bortho.sona.data.SpeedTrainerSettings
import com.bortho.sona.sync.UserCloudSettings.Companion.changedFields
import com.bortho.sona.sync.UserCloudSettings.Companion.fromCloud
import com.bortho.sona.sync.UserCloudSettings.Companion.normalize
import com.bortho.sona.sync.UserCloudSettings.Companion.toCloud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserCloudSettingsTest {
    private val local = AppSettings(mvsepToken = "abc", tunerReferenceHz = 442f, countInEnabled = false, speedTrainer = SpeedTrainerSettings(60, 10, 110, 3))

    @Test fun roundTripKeepsEverySetting() {
        val remote = toCloud(local).mapValues { normalize(it.value)!! }
        assertEquals(local, fromCloud(remote, AppSettings()))
    }

    @Test fun cloudWinsOnlyForFieldsItHolds() {
        val merged = fromCloud(mapOf(UserCloudSettings.COUNT_IN to true, UserCloudSettings.ST_REPS to 5L), local)
        assertEquals(local.copy(countInEnabled = true, speedTrainer = local.speedTrainer.copy(repsPerStep = 5)), merged)
    }

    @Test fun emptyTokenInCloudClearsIt() {
        assertEquals("", fromCloud(mapOf(UserCloudSettings.MVSEP to ""), local).mvsepToken)
    }

    @Test fun wrongTypesAreIgnored() {
        assertEquals(local, fromCloud(mapOf(UserCloudSettings.TUNER_REF to "440", UserCloudSettings.ST_START to true), local))
    }

    @Test fun onlyChangedFieldsArePushed() {
        val cloud = toCloud(local)
        assertTrue(changedFields(cloud, cloud).isEmpty())
        val changed = changedFields(toCloud(local.copy(tunerReferenceHz = 440f)), cloud)
        assertEquals(mapOf(UserCloudSettings.TUNER_REF to 440.0), changed)
    }

    @Test fun integerNumbersCompareEqualAfterFirestore() {
        assertEquals(60L, normalize(60))
        assertEquals(442.0, normalize(442f))
    }
}
