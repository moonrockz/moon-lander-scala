// The ASP.NET Core hub of the SignalR compatibility suite. The Scala module
// moon-lander-signalr-compat has the same hub.
//
// The hub is at /scenarios. /short is the same hub with a client timeout of 3 seconds and no Ping
// in the first minute. The access token of a request is the user ID. The program serves a free
// port of the loopback address, says which runtime runs it and where it listens, and ends when
// its standard input ends or the host starts to stop, as it does for SIGINT and SIGTERM.
using System.Collections.Concurrent;
using System.Runtime.CompilerServices;
using Microsoft.AspNetCore.Hosting.Server;
using Microsoft.AspNetCore.Hosting.Server.Features;
using Microsoft.AspNetCore.SignalR;

var builder = WebApplication.CreateSlimBuilder();
// The standard output holds the lines that the runner reads, so the program logs nothing.
builder.Logging.ClearProviders();
builder.WebHost.UseUrls("http://127.0.0.1:0");
builder.Services
    .AddSignalR(options =>
    {
        // ASP.NET Core needs a second place for a hub method that waits for a client result.
        options.MaximumParallelInvocationsPerClient = 2;
    })
    .AddHubOptions<ShortHub>(options =>
    {
        options.ClientTimeoutInterval = TimeSpan.FromSeconds(3);
        options.KeepAliveInterval = TimeSpan.FromSeconds(60);
    });
builder.Services.AddSingleton<IUserIdProvider, TokenUserIdProvider>();
var app = builder.Build();
app.MapHub<ScenarioHub>("/scenarios");
app.MapHub<ShortHub>("/short");
await app.StartAsync();

var addresses = app.Services.GetRequiredService<IServer>().Features.Get<IServerAddressesFeature>();
var port = new Uri(addresses!.Addresses.First()).Port;
Console.Out.WriteLine($"runtime {Environment.Version}");
Console.Out.WriteLine($"ready {port} {port}");
Console.Out.Flush();

// The runner holds the other end of the standard input. Its end ends this program. So does a
// signal: the host of ASP.NET Core takes SIGINT and SIGTERM and announces ApplicationStopping,
// as it does under `app.Run()`. The read runs on a thread of the pool, because a read on a
// foreground thread would keep the process alive after the stop.
var inputEnded = Task.Run(() =>
{
    while (Console.In.Read() >= 0) { }
});
var stopping = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
using var registration = app.Lifetime.ApplicationStopping.Register(() => stopping.TrySetResult());
await Task.WhenAny(inputEnded, stopping.Task);
await app.StopAsync();

public sealed class TokenUserIdProvider : IUserIdProvider
{
    public string? GetUserId(HubConnectionContext connection)
    {
        var request = connection.GetHttpContext()!.Request;
        var header = request.Headers.Authorization.ToString();
        return header.StartsWith("Bearer ", StringComparison.Ordinal)
            ? header["Bearer ".Length..]
            : request.Query["access_token"].FirstOrDefault();
    }
}

public sealed class ShortHub : ScenarioHub;

public class ScenarioHub : Hub
{
    private static readonly ConcurrentDictionary<string, bool> Seen = new();

    [HubMethodName("add")]
    public int Add(int a, int b) => a + b;

    [HubMethodName("log")]
    public void Log(string text) => Seen[text] = true;

    [HubMethodName("wasSeen")]
    public bool WasSeen(string text) => Seen.ContainsKey(text);

    [HubMethodName("counter")]
    public async IAsyncEnumerable<int> Counter(int count)
    {
        for (var n = 1; n <= count; n++)
        {
            yield return n;
            await Task.Yield();
        }
    }

    [HubMethodName("sum")]
    public async Task<int> Sum(int first, IAsyncEnumerable<int> items)
    {
        var total = first;
        await foreach (var item in items)
        {
            total += item;
        }
        return total;
    }

    [HubMethodName("endless")]
    public async IAsyncEnumerable<int> Endless(
        string text,
        [EnumeratorCancellation] CancellationToken cancelled)
    {
        try
        {
            for (var n = 1; ; n++)
            {
                yield return n;
                await Task.Delay(10, cancelled);
            }
        }
        finally
        {
            Seen[text] = true;
        }
    }

#if NET11_0_OR_GREATER
    // .NET 10 has no cancel of a regular invocation, so the method exists from .NET 11.
    [HubMethodName("slow")]
    public async Task Slow(string text, CancellationToken cancelled)
    {
        try
        {
            // The client cancels only a call that runs, so it waits for this text.
            Seen[$"started-{text}"] = true;
            await Task.Delay(60000, cancelled);
        }
        finally
        {
            Seen[text] = true;
        }
    }
#endif

    [HubMethodName("join")]
    public Task Join(string group) => Groups.AddToGroupAsync(Context.ConnectionId, group);

    [HubMethodName("toOthers")]
    public Task ToOthers(string text) => Clients.Others.SendAsync("note", text);

    [HubMethodName("toGroup")]
    public Task ToGroup(string group, string text) => Clients.Group(group).SendAsync("note", text);

    [HubMethodName("toOthersInGroup")]
    public Task ToOthersInGroup(string group, string text) =>
        Clients.OthersInGroup(group).SendAsync("note", text);

    [HubMethodName("toUser")]
    public Task ToUser(string user, string text) => Clients.User(user).SendAsync("note", text);

    [HubMethodName("ask")]
    public Task<bool> Ask() =>
        Clients.Caller.InvokeAsync<bool>("confirm", Context.ConnectionAborted);

    [HubMethodName("echo")]
    public Sample Echo(Sample sample) => sample;

    [HubMethodName("sendSample")]
    public Task SendSample(Sample sample) => Clients.Caller.SendAsync("receiveSample", sample);

    [HubMethodName("echoText")]
    public string EchoText(string text) => text;
}
