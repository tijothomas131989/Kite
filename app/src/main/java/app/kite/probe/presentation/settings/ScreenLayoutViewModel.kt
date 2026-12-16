package app.kite.probe.presentation.settings

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.StateFlow

/** Settings → Screen layout. The first screen built the clean way (D48): state in, events out. */
class ScreenLayoutViewModel(private val settings: SettingsRepository) : ViewModel() {
    val choice: StateFlow<ScreenLayoutChoice> = settings.screenLayout

    fun choose(choice: ScreenLayoutChoice) = settings.setScreenLayout(choice)
}
