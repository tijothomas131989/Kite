package app.kite.probe.domain.repository

import app.kite.probe.domain.model.ScreenLayoutChoice
import kotlinx.coroutines.flow.StateFlow

/** App settings the user changes in Settings. Implemented in the data layer (D48). */
interface SettingsRepository {
    val screenLayout: StateFlow<ScreenLayoutChoice>
    fun setScreenLayout(choice: ScreenLayoutChoice)

    /** The screen size being previewed (a [app.kite.probe.domain.model.PreviewSizes] id), or null. */
    val previewSize: StateFlow<String?>
    fun setPreviewSize(id: String?)
}

/** Fixed facts about the device that decide the screen profile. */
interface DeviceFeatures {
    val isTelevision: Boolean
    val hasTouchscreen: Boolean
}
