package ru.maeschedule

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

class MainActivity : ComponentActivity() {
    private val model: ScheduleViewModel by viewModels()
    private val app by lazy { application as ScheduleApplication }
    private var notificationsAllowed by mutableStateOf(false)
    private var exactAllowed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app.reminders.createChannel()
        setContent {
            val ui by model.state.collectAsStateWithLifecycle()
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFFB8C5FF))
                else lightColorScheme(primary = Color(0xFF314FA5), surface = Color(0xFFFAF9FF))) {
                ScheduleScreen(
                    ui, notificationsAllowed, exactAllowed, model,
                    onRequestNotifications = ::openNotificationSettings,
                    onRequestExact = ::openAlarmSettings,
                    onPermissionResult = ::updatePermissions,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissions()
    }

    private fun updatePermissions() {
        notificationsAllowed = app.reminders.notificationsAllowed()
        exactAllowed = app.reminders.exactAllowed()
        model.updateReminders()
    }

    private fun openNotificationSettings() {
        startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun openAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }
}

private enum class Period(val label: String) {
    DAY("День"), WEEK("Неделя"), MONTH("Месяц");

    fun range(date: LocalDate): ClosedRange<LocalDate> = when (this) {
        DAY -> date..date
        WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))..
            date.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        MONTH -> date.withDayOfMonth(1)..date.with(TemporalAdjusters.lastDayOfMonth())
    }

    fun move(date: LocalDate, amount: Long): LocalDate = when (this) {
        DAY -> date.plusDays(amount)
        WEEK -> date.plusWeeks(amount)
        MONTH -> date.plusMonths(amount)
    }
}

private val dayLabel = DateTimeFormatter.ofPattern("d MMMM", RUSSIAN)
private val fullDayLabel = DateTimeFormatter.ofPattern("EEEE, d MMMM", RUSSIAN)
private val monthLabel = DateTimeFormatter.ofPattern("LLLL yyyy", RUSSIAN)
private val updatedLabel = DateTimeFormatter.ofPattern("d MMM, HH:mm", RUSSIAN).withZone(MOSCOW)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleScreen(
    ui: ScheduleUi,
    notificationsAllowed: Boolean,
    exactAllowed: Boolean,
    model: ScheduleViewModel,
    onRequestNotifications: () -> Unit,
    onRequestExact: () -> Unit,
    onPermissionResult: () -> Unit,
) {
    var dialog by rememberSaveable { mutableStateOf(if (ui.settings.server.isEmpty()) "server" else "") }
    var period by rememberSaveable { mutableStateOf(Period.WEEK) }
    var epochDay by rememberSaveable { mutableLongStateOf(LocalDate.now(MOSCOW).toEpochDay()) }
    val date = LocalDate.ofEpochDay(epochDay)
    val range = period.range(date)
    val visibleLessons = remember(ui.schedule, range) {
        ui.schedule?.data.orEmpty().filter { it.date in range }.groupBy(Lesson::date)
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionResult()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("МАё распИсание") },
                actions = { TextButton(onClick = { dialog = "server" }) { Text("Сервер") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Институт №8 · 3 курс", style = MaterialTheme.typography.labelLarge)
                        Text(ui.settings.group ?: "Выберите группу", style = MaterialTheme.typography.headlineSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { dialog = "groups" },
                                enabled = !ui.catalog?.data.isNullOrEmpty(),
                            ) { Text("Группа") }
                            OutlinedButton(onClick = model::refresh, enabled = ui.settings.server.isNotBlank() && !ui.loading) {
                                Text("Обновить")
                            }
                        }
                    }
                }
            }
            if (ui.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (ui.settings.server.isBlank()) {
                item { Text("Укажите адрес компьютера, на котором запущен сервер.") }
            }
            ui.catalogError?.let { message -> item { StatusText(message) } }
            if (ui.catalog?.cached == true) item { StatusText("Список групп из сохранённой копии.") }
            ui.scheduleError?.let { message -> item { StatusText(message) } }

            if (ui.settings.group != null) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        val text = if (ui.settings.minutes == 0) "Напоминания выключены"
                            else "За ${ui.settings.minutes} мин до пары"
                        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { dialog = "reminders" }) { Text("Настроить") }
                    }
                    if (ui.settings.minutes > 0 && !notificationsAllowed) {
                        StatusText("Разрешите уведомления Android, чтобы получать напоминания.")
                        TextButton(onClick = onRequestNotifications) { Text("Разрешения") }
                    } else if (ui.settings.minutes > 0 && !exactAllowed) {
                        StatusText("Без разрешения на точные сигналы напоминание может задержаться.")
                        TextButton(onClick = onRequestExact) { Text("Включить точные сигналы") }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Period.entries.forEach { option ->
                            FilterChip(selected = period == option, onClick = { period = option },
                                label = { Text(option.label) })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { epochDay = period.move(date, -1).toEpochDay() }) {
                            Text("Назад")
                        }
                        TextButton(onClick = { epochDay = LocalDate.now(MOSCOW).toEpochDay() }) {
                            Text("Сегодня")
                        }
                        OutlinedButton(onClick = { epochDay = period.move(date, 1).toEpochDay() }) {
                            Text("Вперёд")
                        }
                    }
                    val label = when (period) {
                        Period.DAY -> fullDayLabel.format(date)
                        Period.WEEK -> "${dayLabel.format(range.start)} – ${dayLabel.format(range.endInclusive)}"
                        Period.MONTH -> monthLabel.format(date)
                    }
                    Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                    ui.schedule?.let {
                        val prefix = if (it.cached) "Сохранённая копия от" else "Обновлено"
                        Text("$prefix ${updatedLabel.format(it.updatedAt)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                if (visibleLessons.isEmpty() && !ui.loading && ui.schedule != null) {
                    item { Text("На этот период занятий нет.") }
                }
                for ((day, lessons) in visibleLessons) {
                    if (period != Period.DAY) item(key = day.toString()) {
                        Text(fullDayLabel.format(day), style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                    items(lessons) { LessonCard(it) }
                }
            }
        }
    }

    when (dialog) {
        "server" -> ServerDialog(ui.settings.server, onDismiss = { dialog = "" }) {
            model.setServer(it)
            dialog = ""
        }
        "groups" -> GroupsDialog(ui.catalog?.data.orEmpty(), ui.settings.group, onDismiss = { dialog = "" }) {
            model.setGroup(it)
            epochDay = LocalDate.now(MOSCOW).toEpochDay()
            dialog = ""
        }
        "reminders" -> ReminderDialog(ui.settings.minutes, onDismiss = { dialog = "" }) {
            model.setMinutes(it)
            dialog = ""
            if (it > 0 && !notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun LessonCard(lesson: Lesson) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val time = listOfNotNull(displayTime.format(lesson.start), lesson.end?.let(displayTime::format))
                .joinToString(" – ")
            Text(listOf(time, lesson.types.joinToString(", ")).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(lesson.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (lesson.rooms.isNotEmpty()) Text(lesson.rooms.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
            if (lesson.lecturers.isNotEmpty()) Text(lesson.lecturers.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatusText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ServerDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var input by rememberSaveable { mutableStateOf(current) }
    val address = validateServerAddress(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Адрес сервера") },
        text = {
            OutlinedTextField(input, { input = it }, label = { Text("IP и порт") },
                placeholder = { Text("192.168.1.10:5080") }, singleLine = true,
                supportingText = { Text("Телефон и компьютер должны быть в одной сети.") },
                isError = input.isNotBlank() && address == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        },
        confirmButton = { TextButton(onClick = { address?.let(onSave) }, enabled = address != null) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun GroupsDialog(groups: List<String>, current: String?, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matching = groups.filter { it.contains(query.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Учебная группа") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Поиск по номеру") }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(matching) { group ->
                        TextButton(onClick = { onSelect(group) }, modifier = Modifier.fillMaxWidth()) {
                            Text(group, fontWeight = if (group == current) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                    if (matching.isEmpty()) item { Text("Группа не найдена.") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ReminderDialog(current: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(current > 0) }
    var input by rememberSaveable { mutableStateOf((current.takeIf { it > 0 } ?: 15).toString()) }
    val minutes = input.toIntOrNull()?.takeIf { it in 1..1440 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Напоминания перед парами") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Напоминать о парах", Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                if (enabled) {
                    OutlinedTextField(input, { input = it.filter(Char::isDigit).take(4) },
                        label = { Text("За сколько минут") }, supportingText = { Text("От 1 до 1440 минут") },
                        singleLine = true, isError = minutes == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (enabled) requireNotNull(minutes) else 0) },
                enabled = !enabled || minutes != null) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
