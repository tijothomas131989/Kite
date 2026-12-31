package app.kite.probe.presentation.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kite.probe.domain.model.DiagnosticsSummary
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.domain.usecase.DiagnosticsStats
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One problem as the page shows it. */
data class ProblemRow(val id: Long, val kind: ProblemKind, val whenText: String, val title: String, val details: String)

data class DiagnosticsUiState(
    val summary: DiagnosticsSummary? = null,
    val problems: List<ProblemRow> = emptyList(),
    /** Only this kind is listed; null for all. */
    val filter: ProblemKind? = null,
) {
    val listed: List<ProblemRow> get() = if (filter == null) problems else problems.filter { it.kind == filter }
}

class DiagnosticsViewModel(private val recorder: DiagnosticsRepository) : ViewModel() {
    private val _state = MutableStateFlow(DiagnosticsUiState())
    val state: StateFlow<DiagnosticsUiState> = _state
    private var raw: List<Problem> = emptyList()

    fun load() {
        viewModelScope.launch {
            val zone = ZoneId.systemDefault()
            val (problems, summary) = withContext(Dispatchers.IO) {
                val problems = recorder.problems()
                problems to DiagnosticsStats.summarize(
                    problems, recorder.journal(JOURNAL_LINES), recorder.storedBytes(), System.currentTimeMillis(), zone,
                )
            }
            raw = problems
            _state.update { it.copy(summary = summary, problems = problems.map { p -> row(p, zone) }) }
        }
    }

    fun filter(kind: ProblemKind?) = _state.update { it.copy(filter = if (it.filter == kind) null else kind) }

    fun deleteAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { recorder.deleteAll() }
            load()
        }
    }

    /** The numbers and the newest problems as text; empty until loaded. */
    fun summaryText(): String {
        val s = _state.value.summary ?: return ""
        return DiagnosticsStats.text(s, raw, recorder.about(), ZoneId.systemDefault())
    }

    /** One problem with its details, as text. */
    fun problemText(id: Long): String {
        val p = _state.value.problems.firstOrNull { it.id == id } ?: return ""
        return "Kite, ${recorder.about()}\n${p.whenText}  ${p.title}\n\n${p.details}"
    }

    /** Writes the report zip to [open]'s stream; false when it could not be written. */
    suspend fun writeReport(open: () -> OutputStream?): Boolean {
        val text = summaryText()
        return withContext(Dispatchers.IO) {
            runCatching {
                val out = open() ?: return@runCatching false
                out.use { recorder.writeReport(it, text) }
                true
            }.getOrElse {
                recorder.note("diagnostics", "Report not written: ${it.javaClass.simpleName}: ${it.message}")
                false
            }
        }
    }

    private fun row(p: Problem, zone: ZoneId) = ProblemRow(
        p.id, p.kind, DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()).format(Instant.ofEpochMilli(p.atMs).atZone(zone)),
        p.title, p.details,
    )

    private companion object {
        /** Enough for days of beats; a few MB at most. */
        const val JOURNAL_LINES = 20_000
    }
}
