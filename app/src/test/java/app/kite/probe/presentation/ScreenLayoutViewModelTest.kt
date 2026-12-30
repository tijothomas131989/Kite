package app.kite.probe.presentation

import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.repository.SettingsRepository
import app.kite.probe.presentation.settings.ScreenLayoutViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenLayoutViewModelTest {
    private class FakeSettings : SettingsRepository {
        val flow = MutableStateFlow(ScreenLayoutChoice.AUTO)
        override val screenLayout: StateFlow<ScreenLayoutChoice> = flow
        override fun setScreenLayout(choice: ScreenLayoutChoice) { flow.value = choice }
        val preview = MutableStateFlow<String?>(null)
        override val previewSize: StateFlow<String?> = preview
        override fun setPreviewSize(id: String?) { preview.value = id }
    }

    @Test fun choosingSavesAndShowsTheChoice() {
        val settings = FakeSettings()
        val vm = ScreenLayoutViewModel(settings)
        assertEquals(ScreenLayoutChoice.AUTO, vm.choice.value)
        vm.choose(ScreenLayoutChoice.TV)
        assertEquals(ScreenLayoutChoice.TV, settings.flow.value)
        assertEquals(ScreenLayoutChoice.TV, vm.choice.value)
    }

    @Test fun previewSizeIsSavedAndCleared() {
        val settings = FakeSettings()
        val vm = ScreenLayoutViewModel(settings)
        vm.choosePreview("car853")
        assertEquals("car853", vm.preview.value)
        vm.choosePreview(null)
        assertEquals(null, settings.preview.value)
    }
}
