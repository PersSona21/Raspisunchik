package ru.maeschedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ScheduleUi(
    val settings: Settings,
    val catalogs: Map<Int, Snapshot<List<String>>> = emptyMap(),
    val schedule: Snapshot<List<Lesson>>? = null,
    val loading: Boolean = false,
    val catalogErrors: Map<Int, String> = emptyMap(),
    val scheduleError: String? = null,
)

internal class ScheduleViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ScheduleApplication
    private val repository = app.repository
    private val mutableState = MutableStateFlow(ScheduleUi(repository.settings()))
    val state = mutableState.asStateFlow()
    private var refreshJob: Job? = null

    init {
        refresh()
    }

    fun setServer(server: String) {
        val settings = state.value.settings
        if (server == settings.server) {
            refresh()
            return
        }
        repository.save(settings.copy(server = server))
        mutableState.value = ScheduleUi(repository.settings())
        updateReminders()
        refresh()
    }

    fun setGroup(group: String) {
        if (group == state.value.settings.group) return
        repository.save(state.value.settings.copy(group = group))
        mutableState.update { it.copy(settings = repository.settings(), schedule = null, scheduleError = null) }
        updateReminders()
        refresh()
    }

    fun setMinutes(minutes: Int) {
        repository.save(state.value.settings.copy(minutes = minutes))
        mutableState.update { it.copy(settings = repository.settings()) }
        updateReminders()
    }

    fun updateReminders() {
        viewModelScope.launch(Dispatchers.IO) { app.reminders.reschedule() }
    }

    fun refresh() {
        refreshJob?.cancel()
        val (server, group) = state.value.settings
        if (server.isEmpty()) return
        mutableState.update { it.copy(loading = true, catalogErrors = emptyMap(), scheduleError = null) }
        refreshJob = viewModelScope.launch {
            val (catalogs, schedule) = withContext(Dispatchers.IO) {
                institutes.mapNotNull { institute ->
                    repository.cachedGroups(server, institute)?.copy(cached = true)?.let { institute to it }
                }.toMap() to group?.let { repository.cachedSchedule(server, it) }
            }
            mutableState.update {
                it.copy(catalogs = catalogs + it.catalogs,
                    schedule = it.schedule ?: schedule?.copy(cached = true))
            }
            val catalogJobs = institutes.map { institute ->
                launch {
                    val result = withContext(Dispatchers.IO) { runCatching { repository.groups(server, institute) } }
                    result.fold(
                        onSuccess = { catalog ->
                            mutableState.update { it.copy(catalogs = it.catalogs + (institute to catalog)) }
                        },
                        onFailure = { error ->
                            mutableState.update {
                                it.copy(catalogErrors = it.catalogErrors + (institute to error.toMessage()))
                            }
                        },
                    )
                }
            }
            val scheduleResult = withContext(Dispatchers.IO) {
                group?.let { runCatching { repository.schedule(server, it) } }
            }
            mutableState.update {
                it.copy(
                    schedule = scheduleResult?.getOrNull() ?: it.schedule,
                    scheduleError = scheduleResult?.exceptionOrNull()?.toMessage(),
                )
            }
            updateReminders()
            catalogJobs.forEach { it.join() }
            mutableState.update { it.copy(loading = false) }
        }
    }

    private fun Throwable.toMessage(): String = when (this) {
        is SocketTimeoutException -> "Сервер не ответил вовремя"
        is java.net.ConnectException, is java.net.UnknownHostException ->
            "Не удалось подключиться к серверу. Проверьте адрес и Wi-Fi."
        is IOException -> message ?: "Не удалось загрузить данные"
        else -> "Сервер вернул данные в неизвестном формате"
    }
}
