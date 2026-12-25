package vip.mystery0.pixel.telo.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vip.mystery0.pixel.telo.data.diagnostics.CrashRecord
import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticHistory
import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore
import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticRepository
import vip.mystery0.pixel.telo.data.diagnostics.UploadResult
import vip.mystery0.pixel.telo.data.diagnostics.limitDiagnosticNote

class DiagnosticReportViewModel(
    private val repository: DiagnosticRepository,
    private val initialCrash: CrashRecord? = null,
    val stack: String? = null,
) : ViewModel() {
    var crash by mutableStateOf(initialCrash)
        private set
    var history by mutableStateOf(emptyList<DiagnosticHistory>())
        private set
    var note by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    private var refreshJob: Job? = null
    var loading by mutableStateOf(initialCrash == null)
        private set
    var result by mutableStateOf<UploadResult?>(null)
        private set

    fun editNote(value: String) {
        note = value.limitDiagnosticNote()
        result = null
    }

    fun refresh() {
        // 独立报告页的记录来自 Intent，磁盘满时也能直接展示。再次回到设置页只静默刷新。
        if (initialCrash != null || busy || refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            try {
                val (items, pending) = withContext(Dispatchers.IO) {
                    DiagnosticLogStore.history() to DiagnosticLogStore.pendingCrash()
                }
                history = items
                crash = pending
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (result == null) result = UploadResult.Failure("COLLECTION")
            } finally {
                loading = false
            }
        }
    }

    fun dismiss() {
        val record = crash ?: return
        if (busy || loading) return
        refreshJob?.cancel()
        busy = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { DiagnosticLogStore.dismiss(record) }
                crash = null
                result = null
            } catch (_: Exception) {
                result = UploadResult.Failure("COLLECTION")
            } finally {
                busy = false
            }
        }
    }

    fun submit() {
        if (busy || loading) return
        refreshJob?.cancel()
        busy = true
        result = null
        viewModelScope.launch {
            try {
                val outcome = repository.upload(note, crash, stack)
                result = outcome
                if (outcome is UploadResult.Success) {
                    note = ""
                    if (initialCrash == null) {
                        crash = null
                        history = withContext(Dispatchers.IO) {
                            runCatching { DiagnosticLogStore.history() }.getOrDefault(history)
                        }
                    }
                }
            } finally {
                busy = false
            }
        }
    }
}
