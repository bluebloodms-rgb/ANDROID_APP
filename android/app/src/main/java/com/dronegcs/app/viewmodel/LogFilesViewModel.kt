package com.dronegcs.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dronegcs.app.data.logging.LogFileInfo
import com.dronegcs.app.data.logging.LogFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * Drives the in-app log manager (control panel → LOG → FILES): listing,
 * tail-viewing and hand-deletion of on-device log files. There is NO
 * auto-prune — the only deletion paths are [delete] and [deleteAllExceptLive],
 * and the live session file ([liveFile]) is untouchable per
 * [LogFilesRepository]'s guards (the [com.dronegcs.app.data.logging.FileLogTree]
 * writer holds it open for the whole process).
 */
@HiltViewModel
class LogFilesViewModel @Inject constructor(
    private val repository: LogFilesRepository
) : ViewModel() {

    private val _files = MutableStateFlow<List<LogFileInfo>?>(null)

    /** null = still loading; empty = no managed log files on disk yet. */
    val files = _files.asStateFlow()

    /** Name of the live session file — the writer's file, never deletable. */
    val liveFileName: String get() = repository.liveFileName

    /** The live session file, for the LIVE tab's tail view. */
    val liveFile: File get() = repository.liveFile

    /** (Re)read the directory listing. */
    fun refresh() {
        viewModelScope.launch { _files.value = repository.list() }
    }

    /** Delete one file (no-op for the live file), then refresh the listing. */
    fun delete(info: LogFileInfo) {
        viewModelScope.launch {
            repository.delete(info)
            _files.value = repository.list()
        }
    }

    /** Delete every log file except the live one, then refresh the listing. */
    fun deleteAllExceptLive() {
        viewModelScope.launch {
            repository.deleteAllExceptLive()
            _files.value = repository.list()
        }
    }

    /** Delete the checkbox-selected files (live file skipped), then refresh. */
    fun deleteSelected(infos: List<LogFileInfo>) {
        viewModelScope.launch {
            repository.deleteSelected(infos)
            _files.value = repository.list()
        }
    }

    /** Tail text of [file], capped at [maxBytes] on Dispatchers.IO. */
    suspend fun readTail(file: File, maxBytes: Long): Pair<String, Boolean> =
        repository.readTail(file, maxBytes)
}
