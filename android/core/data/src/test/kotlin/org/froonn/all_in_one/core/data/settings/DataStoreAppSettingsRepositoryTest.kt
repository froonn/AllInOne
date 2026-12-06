package org.froonn.all_in_one.core.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreAppSettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsThemeAndFeaturePreferences() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.newFolder(), "settings.preferences_pb") },
        )
        val repository = DataStoreAppSettingsRepository(dataStore)

        val initial = repository.settings.first()
        assertEquals(ThemeMode.SYSTEM, initial.themeMode)
        assertTrue(initial.dynamicColor)
        assertFalse(initial.amoledBlack)

        repository.setThemeMode(ThemeMode.DARK)
        repository.setDynamicColor(false)
        repository.setAmoledBlack(true)
        repository.setFeatureVisible(FeatureId("metro"), visible = false)
        repository.setFeatureOrder(listOf(FeatureId("bridge"), FeatureId("metro")))

        val updated = repository.settings.first()
        assertEquals(ThemeMode.DARK, updated.themeMode)
        assertFalse(updated.dynamicColor)
        assertTrue(updated.amoledBlack)
        assertEquals(setOf("metro"), updated.hiddenFeatureIds)
        assertEquals(listOf("bridge", "metro"), updated.featureOrder)
    }
}
