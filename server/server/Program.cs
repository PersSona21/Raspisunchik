var builder = WebApplication.CreateBuilder(args);
builder.Services.AddSingleton<MaiSource>();
builder.Services.AddSingleton<ScheduleService>();
var app = builder.Build();

app.MapGet("/health", () => Results.Ok(new { status = "ok" }));
app.MapGet("/groups", async (ScheduleService schedules, CancellationToken ct) =>
    await ReadAsync<Snapshot<string[]>>(async () => await schedules.GetGroupsAsync(ct)));
app.MapGet("/schedule", async (string group, ScheduleService schedules, CancellationToken ct) =>
{
    var normalized = MaiSource.GroupKey(group);
    if (normalized is null)
        return Results.BadRequest(new { message = "Ожидается группа формата М8О-3XXБВ-24." });

    return await ReadAsync(async () =>
    {
        var groups = await schedules.GetGroupsAsync(ct);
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
