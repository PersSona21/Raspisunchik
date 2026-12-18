var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton<MaiSource>();
builder.Services.AddSingleton<ScheduleService>();
var app = builder.Build();

app.MapGet("/health", () => Results.Ok(new { status = "ok" }));
app.MapGet("/groups", async (int? institute, ScheduleService schedules, CancellationToken ct) =>
{
    var selected = institute ?? 8;
    if (selected is not (3 or 8))
        return Results.BadRequest(new { message = "Доступны институты №3 и №8." });

    return await ReadAsync<Snapshot<string[]>>(async () => await schedules.GetGroupsAsync(selected, ct));
});
app.MapGet("/schedule", async (string group, ScheduleService schedules, CancellationToken ct) =>
{
    var normalized = MaiSource.GroupKey(group);
    if (normalized is null)
        return Results.BadRequest(new { message = "Укажите номер группы института №3 или №8." });

    return await ReadAsync(async () =>
    {
        var groups = await schedules.GetGroupsAsync(normalized[1] - '0', ct);
        var published = groups.Data.FirstOrDefault(name => MaiSource.GroupKey(name) == normalized);
        return published is null ? null : await schedules.GetScheduleAsync(published, ct);
    });
});

app.Run();

static async Task<IResult> ReadAsync<T>(Func<Task<T?>> read) where T : class
{
    try
    {
        var value = await read();
        return value is null ? Results.NotFound() : Results.Ok(value);
    }
    catch (SourceUnavailableException)
    {
        return Results.Problem("Источник МАИ временно недоступен, сохранённой копии нет.",
            statusCode: StatusCodes.Status503ServiceUnavailable);
    }
}
