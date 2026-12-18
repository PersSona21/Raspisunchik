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
import androidx.compose.ui.res.painterResource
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
            MaterialTheme(colorScheme = if (dark) {
                darkColorScheme(primary = Color(0xFFBAC7FF), primaryContainer = Color(0xFF25366E),
                    onPrimaryContainer = Color(0xFFDDE4FF), surface = Color(0xFF131622))
            } else {
                lightColorScheme(primary = Color(0xFF304C9E), primaryContainer = Color(0xFFE1E8FF),
                    onPrimaryContainer = Color(0xFF182B5F), surface = Color(0xFFF8F9FF))
            }) {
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
    val group = ui.settings.group
    val visibleLessons = remember(ui.schedule, range) {
        ui.schedule?.data.orEmpty().filter { it.date in range }.groupBy(Lesson::date)
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionResult()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.ic_schedule), contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(23.dp))
                        Text("МАё распИсание", fontWeight = FontWeight.SemiBold)
                    }
                },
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
                        group?.let {
                            Text("Институт №${groupInstitute(it)}", style = MaterialTheme.typography.labelLarge)
                        }
                        Text(group ?: "Расписание занятий", style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold)
                        if (ui.settings.server.isBlank()) {
                            Button(onClick = { dialog = "server" }) { Text("Подключить сервер") }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = { dialog = "groups" }) {
                                    Text(if (group == null) "Выбрать группу" else "Сменить группу")
                                }
                                OutlinedButton(onClick = model::refresh, enabled = !ui.loading,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text("Обновить", maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            if (ui.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            ui.scheduleError?.let { message -> item { StatusText(message) } }

            if (group != null) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        val text = if (ui.settings.minutes == 0) "Напоминания выключены"
                            else "За ${formatReminderInterval(ui.settings.minutes)} до пары"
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
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Period.entries.forEachIndexed { index, option ->
                            SegmentedButton(selected = period == option, onClick = { period = option },
                                shape = SegmentedButtonDefaults.itemShape(index, Period.entries.size)) {
                                Text(option.label)
                            }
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
                        Text(fullDayLabel.format(day).replaceFirstChar { it.titlecase(RUSSIAN) },
                            style = MaterialTheme.typography.titleMedium,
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
        "groups" -> GroupsDialog(ui, onDismiss = { dialog = "" }) {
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
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                    Text(displayTime.format(lesson.start), style = MaterialTheme.typography.titleSmall)
                    lesson.end?.let { Text(displayTime.format(it), style = MaterialTheme.typography.bodySmall) }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (lesson.types.isNotEmpty()) {
                    Text(lesson.types.joinToString(", "), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium)
                }
                Text(lesson.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (lesson.rooms.isNotEmpty()) {
                    Text(lesson.rooms.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
                }
                if (lesson.lecturers.isNotEmpty()) StatusText(lesson.lecturers.joinToString(", "))
            }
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
private fun GroupsDialog(ui: ScheduleUi, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val current = ui.settings.group
    var institute by rememberSaveable { mutableIntStateOf(current?.let(::groupInstitute) ?: 8) }
    var query by rememberSaveable { mutableStateOf("") }
    val catalog = ui.catalogs[institute]
    val matching = remember(catalog, query) { catalog?.data.orEmpty().filter { groupMatches(it, query) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Учебная группа") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    institutes.forEach { option ->
                        FilterChip(
                            selected = institute == option,
                            onClick = { institute = option },
                            label = { Text("Институт №$option") },
                        )
                    }
                }
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Введите номер группы") }, singleLine = true)
                val error = ui.catalogErrors[institute]
                when {
                    catalog?.cached == true -> StatusText("Список из сохранённой копии")
                    error != null -> StatusText(error)
                    catalog == null && ui.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    matching.isEmpty() -> StatusText("Группы не найдены")
                }
                key(institute, query) {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(matching, key = { it }) { group ->
                            val selected = group == current
                            TextButton(onClick = { onSelect(group) }, modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(group, Modifier.weight(1f),
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                                if (selected) Text("Выбрана", style = MaterialTheme.typography.labelSmall)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ReminderDialog(current: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(current > 0) }
    val initial = current.takeIf { it > 0 } ?: 15
    var hours by rememberSaveable { mutableStateOf((initial / 60).toString()) }
    var minutes by rememberSaveable { mutableStateOf((initial % 60).toString()) }
    val interval = reminderIntervalMinutes(hours, minutes)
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(hours, { hours = it.filter { digit -> digit in '0'..'9' }.take(2) },
                            modifier = Modifier.weight(1f), label = { Text("Часы") }, singleLine = true,
                            isError = interval == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(minutes, { minutes = it.filter { digit -> digit in '0'..'9' }.take(2) },
                            modifier = Modifier.weight(1f), label = { Text("Минуты") }, singleLine = true,
                            isError = interval == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    if (interval == null) {
                        Text("Укажите время от 1 мин до 24 ч. Минуты должны быть от 0 до 59.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (enabled) requireNotNull(interval) else 0) },
                enabled = !enabled || interval != null) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
