using System.Collections.Concurrent;
using System.Text.Json;

internal sealed class ScheduleService(
    MaiSource source, IWebHostEnvironment environment, IConfiguration configuration,
    ILogger<ScheduleService> logger)
{
    private static readonly TimeSpan FreshFor = TimeSpan.FromMinutes(2);
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);
    private readonly string directory = Path.GetFullPath(
        configuration["Schedule:DataDirectory"] ?? "data", environment.ContentRootPath);
    private readonly ConcurrentDictionary<string, SemaphoreSlim> locks = new();

    public Task<Snapshot<string[]>> GetGroupsAsync(int institute, CancellationToken ct) =>
        ReadAsync($"groups-{institute}", token => source.ListGroupsAsync(institute, token), ct,
            fallbackKey: institute == 8 ? "groups" : null);

    public Task<Snapshot<Lesson[]>> GetScheduleAsync(string group, CancellationToken ct) =>
        ReadAsync(MaiSource.GroupKey(group)!, token => source.GetScheduleAsync(group, token), ct);

    private async Task<Snapshot<T>> ReadAsync<T>(string key, Func<CancellationToken, Task<T>> fetch,
        CancellationToken ct, string? fallbackKey = null)
    {
        var file = Path.Combine(directory, key + ".json");
        var gate = locks.GetOrAdd(key, _ => new SemaphoreSlim(1));
        await gate.WaitAsync(ct);
        try
        {
            var saved = await LoadAsync<T>(file, ct);
            if (saved is not null && DateTimeOffset.UtcNow - saved.UpdatedAt < FreshFor)
                return saved;

            Snapshot<T> current;
            try
            {
                var data = await fetch(ct);
                current = new Snapshot<T>(data, DateTimeOffset.UtcNow, false);
            }
            catch (Exception exception) when (!ct.IsCancellationRequested &&
                exception is HttpRequestException or IOException or OperationCanceledException or JsonException
                    or FormatException or InvalidOperationException or KeyNotFoundException)
            {
                logger.LogWarning(exception, "Не удалось обновить {Key} из источника МАИ", key);
                if (saved is null && fallbackKey is not null)
                    saved = await LoadAsync<T>(Path.Combine(directory, fallbackKey + ".json"), ct);
                return saved is not null ? saved with { Cached = true } : throw new SourceUnavailableException();
            }

            await SaveAsync(file, current, ct);
            return current;
        }
        finally
        {
            gate.Release();
        }
    }

    private async Task<Snapshot<T>?> LoadAsync<T>(string file, CancellationToken ct)
    {
        try
        {
            await using var input = File.OpenRead(file);
            return await JsonSerializer.DeserializeAsync<Snapshot<T>>(input, JsonOptions, ct);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or JsonException)
        {
            return null;
        }
    }

    private async Task SaveAsync<T>(string file, Snapshot<T> data, CancellationToken ct)
    {
        var temporary = file + ".tmp";
        try
        {
            Directory.CreateDirectory(directory);
            await File.WriteAllBytesAsync(temporary, JsonSerializer.SerializeToUtf8Bytes(data, JsonOptions), ct);
            File.Move(temporary, file, overwrite: true);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            logger.LogWarning(exception, "Не удалось сохранить копию {File}", file);
        }
    }
}

internal sealed record Snapshot<T>(T Data, DateTimeOffset UpdatedAt, bool Cached);
internal sealed class SourceUnavailableException : Exception;
