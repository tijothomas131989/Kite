package app.kite.probe.data.settings

import android.content.Context
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Settings kept in a small private preferences file on the device. */
class PrefsSettingsRepository(context: Context) : SettingsRepository {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val layout = MutableStateFlow(
        runCatching { ScreenLayoutChoice.valueOf(prefs.getString(KEY_LAYOUT, null) ?: "AUTO") }
            .getOrDefault(ScreenLayoutChoice.AUTO),
    )
    override val screenLayout: StateFlow<ScreenLayoutChoice> = layout.asStateFlow()

    override fun setScreenLayout(choice: ScreenLayoutChoice) {
        prefs.edit().putString(KEY_LAYOUT, choice.name).apply()
        layout.value = choice
    }

    private val preview = MutableStateFlow(prefs.getString(KEY_PREVIEW, null))
    override val previewSize: StateFlow<String?> = preview.asStateFlow()

    override fun setPreviewSize(id: String?) {
        prefs.edit().putString(KEY_PREVIEW, id).apply()
        preview.value = id
    }

    private companion object {
        const val KEY_LAYOUT = "screen_layout"
        const val KEY_PREVIEW = "preview_size"
    }
}
