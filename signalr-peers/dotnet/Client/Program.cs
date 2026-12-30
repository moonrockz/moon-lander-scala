// The .NET client of the SignalR compatibility suite. Its arguments are
// <hub URL> <short hub URL> <peer> <run key> <scenario>..., as for each client of the suite. It
// says which runtime runs it, and writes "pass <scenario>" or "fail <scenario>: <reason>" for each
// scenario.
using Microsoft.AspNetCore.SignalR.Client;

if (args.Length < 4)
{
    Console.Error.WriteLine("Usage: <hub URL> <short hub URL> <peer> <run key> <scenario>...");
    return 2;
}

var hubUrl = args[0];
Console.Out.WriteLine($"runtime {Environment.Version}");
Console.Out.Flush();

var failed = false;
foreach (var scenario in args.Skip(4))
{
    string line;
    try
    {
        var work = Run(scenario);
        if (await Task.WhenAny(work, Task.Delay(TimeSpan.FromSeconds(15))) != work)
        {
            throw new TimeoutException("no result within 15 seconds");
        }
        await work;
        line = $"pass {scenario}";
    }
    catch (Exception error)
    {
        failed = true;
        var reason = error.Message.Replace('\r', ' ').Replace('\n', ' ');
        line = $"fail {scenario}: {error.GetType().Name}: {reason}";
    }
    Console.Out.WriteLine(line);
    Console.Out.Flush();
}
return failed ? 1 : 0;

async Task<HubConnection> Connect()
{
    var connection = new HubConnectionBuilder().WithUrl(hubUrl).Build();
    await connection.StartAsync();
    return connection;
}

static void Expect(bool holds, string detail)
{
    if (!holds) throw new InvalidOperationException(detail);
}

async Task Run(string scenario)
{
    switch (scenario)
    {
        case "invoke":
        {
            await using var connection = await Connect();
            var sum = await connection.InvokeAsync<int>("add", 2, 3);
            Expect(sum == 5, $"add(2, 3) gave {sum}");
            break;
        }
        default:
            throw new InvalidOperationException("the scenario is not known to this client");
    }
}
