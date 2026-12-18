using AngleSharp.Html.Parser;
using System.Globalization;
using System.Diagnostics;
using System.ComponentModel;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

internal sealed partial class MaiSource
{
    private const string CatalogUrl = "https://mai.ru/education/studies/schedule/groups.php";
    private const string DataUrl = "https://public.mai.ru/schedule/data/";
    private static readonly string[] TimeFormats = ["H:mm:ss", "H:mm", "HH:mm:ss", "HH:mm"];

    public async Task<string[]> ListGroupsAsync(int institute, CancellationToken cancellationToken)
    {
        var url = new Uri(CatalogUrl + "?department=" + Uri.EscapeDataString($"Институт №{institute}") + "&course=all");
        var html = await DownloadTextAsync(url, cancellationToken);
        var page = await new HtmlParser().ParseDocumentAsync(html, cancellationToken);

        var groups = page.QuerySelectorAll("a[href]")
            .Select(link => Uri.TryCreate(url, link.GetAttribute("href"), out var href) &&
                Microsoft.AspNetCore.WebUtilities.QueryHelpers.ParseQuery(href.Query)
                    .TryGetValue("group", out var group) ? group.ToString() : "")
            .Select(code => code.Trim())
            .Where(code => GroupInstitute(code) == institute)
            .DistinctBy(GroupKey)
            .Order(StringComparer.Ordinal)
            .ToArray();

        if (groups.Length == 0)
            throw new InvalidDataException($"В каталоге МАИ отсутствуют группы института №{institute}.");
        return groups;
    }

    public async Task<Lesson[]> GetScheduleAsync(string group, CancellationToken cancellationToken)
    {
        JsonDocument document;
        try
        {
            document = await DownloadAsync(group, cancellationToken);
        }
        catch (HttpRequestException error) when (group[2] is 'О' or '0' &&
            error.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Gone)
        {
            var alternative = group[..2] + (group[2] == 'О' ? "0" : "О") + group[3..];
            document = await DownloadAsync(alternative, cancellationToken);
        }

        using (document)
        {
            return ParseSchedule(document.RootElement, group);
        }
    }

    private async Task<JsonDocument> DownloadAsync(string group, CancellationToken cancellationToken)
    {
        // МАИ именует файлы расписания по MD5 номера группы.
        var name = Convert.ToHexStringLower(MD5.HashData(Encoding.UTF8.GetBytes(group)));
        var json = await DownloadTextAsync(new Uri(DataUrl + name + ".json"), cancellationToken);
        return JsonDocument.Parse(json);
    }

    private static async Task<string> DownloadTextAsync(Uri url, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var start = new ProcessStartInfo(OperatingSystem.IsWindows() ? "curl.exe" : "curl")
        {
            UseShellExecute = false,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
        };
        var certificate = Path.Combine(AppContext.BaseDirectory, "Certificates", "russian_trusted_root_ca.pem");
        foreach (var arg in new[]
        {
            "--disable", "--silent", "--show-error", "--proto", "=https", "--tlsv1.2",
            "--max-time", "10", "--max-filesize", "4194304", "--cacert", certificate,
            "--user-agent", "MaeSchedule/0.1", "--write-out", "\n%{http_code}", url.AbsoluteUri,
        })
        {
            start.ArgumentList.Add(arg);
        }

        try
        {
            using var process = Process.Start(start) ?? throw new IOException("Не удалось запустить curl.");
            using var registration = cancellationToken.Register(() =>
            {
                try { process.Kill(); }
                catch (InvalidOperationException) { }
            });
            var output = process.StandardOutput.ReadToEndAsync(cancellationToken);
            var errors = process.StandardError.ReadToEndAsync(cancellationToken);
            await Task.WhenAll(output, errors, process.WaitForExitAsync(cancellationToken));
            if (process.ExitCode != 0)
                throw new HttpRequestException("Не удалось связаться с сайтом МАИ: " + (await errors).Trim());

            var response = await output;
            if (response.Length < 4 || response[^4] != '\n' ||
                !int.TryParse(response.AsSpan(response.Length - 3), out var code))
                throw new InvalidDataException("Не удалось прочитать ответ МАИ.");
            if (code is < 200 or >= 300)
                throw new HttpRequestException($"Сайт МАИ вернул HTTP {code}.", null, (HttpStatusCode)code);
            return response[..^4];
        }
        catch (Win32Exception error)
        {
            throw new IOException("Не удалось запустить curl. Проверьте, что он установлен и доступен в PATH.", error);
        }
    }

    internal static Lesson[] ParseSchedule(JsonElement root, string group)
    {
        var expectedGroup = GroupKey(group);
        if (expectedGroup is null || root.ValueKind != JsonValueKind.Object ||
            !root.TryGetProperty("group", out var sourceGroup) ||
            GroupKey(sourceGroup.GetString() ?? "") != expectedGroup)
        {
            throw new InvalidDataException("Источник вернул расписание другой группы или неизвестный формат.");
        }

        var lessons = new List<Lesson>();
        foreach (var day in root.EnumerateObject())
        {
            if (day.Name is "group") continue;
            var date = DateOnly.ParseExact(day.Name, "dd.MM.yyyy", CultureInfo.InvariantCulture);
            var pairs = day.Value.GetProperty("pairs");
            if (pairs.ValueKind == JsonValueKind.Array && pairs.GetArrayLength() == 0) continue;

            foreach (var slot in pairs.EnumerateObject())
            {
                foreach (var subject in slot.Value.EnumerateObject())
                {
                    var entry = subject.Value;
                    var start = FormatTime(entry.GetProperty("time_start").GetString() ?? "");
                    var rawEnd = entry.TryGetProperty("time_end", out var end) ? end.GetString() : null;
                    lessons.Add(new Lesson(date, start, string.IsNullOrWhiteSpace(rawEnd) ? null : FormatTime(rawEnd),
                        subject.Name.Trim(), Labels(entry, "type", true), Labels(entry, "room"),
                        Labels(entry, "lector")));
                }
            }
        }
        return lessons.OrderBy(lesson => lesson.Date).ThenBy(lesson => lesson.Start, StringComparer.Ordinal)
            .ThenBy(lesson => lesson.Name, StringComparer.Ordinal).ToArray();
    }

    private static string FormatTime(string time) =>
        TimeOnly.ParseExact(time.Trim(), TimeFormats, CultureInfo.InvariantCulture)
            .ToString("HH:mm", CultureInfo.InvariantCulture);

    private static string[] Labels(JsonElement entry, string field, bool useKeys = false) =>
        entry.TryGetProperty(field, out var value) && value.ValueKind == JsonValueKind.Object
            ? value.EnumerateObject().Select(property => useKeys ? property.Name :
                    property.Value.ValueKind == JsonValueKind.String ? property.Value.GetString() ?? "" : "")
                .Select(label => label.Trim()).Where(label => label.Length > 0).Distinct().Order().ToArray()
            : [];

    internal static int? GroupInstitute(string value) =>
        GroupKey(value) is { } group ? group[1] - '0' : null;

    internal static string? GroupKey(string value)
    {
        var group = string.Concat(value.Where(character => !char.IsWhiteSpace(character))).ToUpperInvariant()
            .Replace('M', 'М').Replace('O', 'О').Replace('B', 'В').Replace('–', '-').Replace('‑', '-');
        if (!GroupPattern().IsMatch(group)) return null;
        return group[2] == '0' ? group[..2] + "О" + group[3..] : group;
    }

    [GeneratedRegex(@"\AМ[38][О0В]-[0-9]{3}[А-ЯЁA-Z]{1,8}-[0-9]{2}\z")]
    private static partial Regex GroupPattern();
}

internal sealed record Lesson(DateOnly Date, string Start, string? End, string Name,
    string[] Types, string[] Rooms, string[] Lecturers);
