// The .NET client of the SignalR compatibility suite.
//
// Usage: Client <hub URL> <URL of the hub with short timeouts> <server> <unique text> <scenario>...
// It writes `runtime <version>`, and then `pass <scenario>` or `fail <scenario>: <reason>` for
// each scenario. It fails when a scenario fails.
using Microsoft.AspNetCore.SignalR;
using Microsoft.AspNetCore.SignalR.Client;

if (args.Length < 4)
{
    Console.Error.WriteLine("Usage: <hub URL> <short hub URL> <server> <unique text> <scenario>...");
    return 2;
}

Console.Out.WriteLine($"runtime {Environment.Version}");
Console.Out.Flush();
var driver = new Driver(args[0], args[1], args[3]);
var failed = false;
foreach (var id in args.Skip(4))
{
    try
    {
        await driver.Run(id).WaitAsync(TimeSpan.FromSeconds(15));
        Console.Out.WriteLine($"pass {id}");
    }
    catch (Exception error)
    {
        failed = true;
        Console.Out.WriteLine($"fail {id}: {error.GetType().Name}: {error.Message.ReplaceLineEndings(" ")}");
    }
    Console.Out.Flush();
}
return failed ? 1 : 0;

internal sealed class Driver(string hub, string shortHub, string key)
{
    private sealed record Member(HubConnection Connection, List<string> Notes);

    private static void Expect<T>(T found, T expected)
    {
        if (!EqualityComparer<T>.Default.Equals(found, expected))
        {
            throw new InvalidOperationException($"found {found}, expected {expected}");
        }
    }

    private async Task<HubConnection> Connect(string? user = null)
    {
        var connection = new HubConnectionBuilder()
            .WithUrl(hub, options =>
            {
                if (user is not null)
                {
                    options.AccessTokenProvider = () => Task.FromResult<string?>(user);
                }
            })
            .Build();
        await connection.StartAsync();
        return connection;
    }

    // Two connections of one user and one connection of another user.
    private async Task WithThree(Func<Member, Member, Member, Task> body)
    {
        async Task<Member> Open(string user)
        {
            var connection = await Connect($"{user}-{key}");
            var notes = new List<string>();
            connection.On<string>("note", text =>
            {
                lock (notes) { notes.Add(text); }
            });
            // The connect handler of the server ran before this call.
            await connection.InvokeAsync<int>("add", 0, 0);
            return new Member(connection, notes);
        }
        var a = await Open("ana");
        var b = await Open("ana");
        var c = await Open("bob");
        await body(a, b, c);
        foreach (var member in new[] { a, b, c })
        {
            await member.Connection.DisposeAsync();
        }
    }

    private static async Task ExpectNotes(params (Member Member, string[] Notes)[] expected)
    {
        for (var i = 0; i < 200 && expected.Any(e => e.Member.Notes.Count < e.Notes.Length); i++)
        {
            await Task.Delay(10);
        }
        // A note for the wrong connection has the time to arrive.
        await Task.Delay(100);
        foreach (var (member, notes) in expected)
        {
            lock (member.Notes)
            {
                Expect(string.Join("|", member.Notes), string.Join("|", notes));
            }
        }
    }

    private static async Task ExpectSeen(HubConnection connection, string text)
    {
        for (var i = 0; i < 200; i++)
        {
            if (await connection.InvokeAsync<bool>("wasSeen", text))
            {
                return;
            }
            await Task.Delay(10);
        }
        throw new InvalidOperationException($"the server did not see {text}");
    }

    private static async Task ExpectHubError(HubConnection connection, string method, params object?[] arguments)
    {
        try
        {
            await connection.InvokeCoreAsync(method, typeof(object), arguments);
        }
        catch (HubException error) when (error.Message.Contains(method))
        {
            // The connection stays open.
            Expect(await connection.InvokeAsync<int>("add", 1, 1), 2);
            return;
        }
        throw new InvalidOperationException("the call completed with no error");
    }

    private static async IAsyncEnumerable<int> Numbers(int count)
    {
        for (var n = 1; n <= count; n++)
        {
            yield return n;
            await Task.Yield();
        }
    }

    // Open a connection that reports if it wants to reconnect after its end.
    private static async Task<(bool Reconnecting, Exception? Error)> Ended(
        string url,
        TimeSpan keepAlive,
        TimeSpan serverTimeout,
        Func<HubConnection, Task> body)
    {
        var connection = new HubConnectionBuilder()
            .WithUrl(url)
            .WithAutomaticReconnect([TimeSpan.FromSeconds(30)])
            .Build();
        connection.KeepAliveInterval = keepAlive;
        connection.ServerTimeout = serverTimeout;
        var ended = new TaskCompletionSource<(bool, Exception?)>();
        connection.Reconnecting += error =>
        {
            ended.TrySetResult((true, error));
            return Task.CompletedTask;
        };
        connection.Closed += error =>
        {
            ended.TrySetResult((false, error));
            return Task.CompletedTask;
        };
        await connection.StartAsync();
        await body(connection);
        var result = await ended.Task;
        await connection.DisposeAsync();
        return result;
    }

    public async Task Run(string id)
    {
        switch (id)
        {
            case "invoke":
            {
                await using var connection = await Connect();
                Expect(await connection.InvokeAsync<int>("add", 2, 3), 5);
                break;
            }
            case "send":
            {
                await using var connection = await Connect();
                await connection.SendAsync("log", $"log-{key}");
                await ExpectSeen(connection, $"log-{key}");
                break;
            }
            case "server-stream":
            {
                await using var connection = await Connect();
                var next = 1;
                await foreach (var item in connection.StreamAsync<int>("counter", 200))
                {
                    Expect(item, next++);
                }
                Expect(next, 201);
                break;
            }
            case "upload-stream":
            {
                await using var connection = await Connect();
                Expect(await connection.InvokeAsync<int>("sum", 5, Numbers(200)), 20105);
                break;
            }
            case "stream-cancel":
            {
                await using var connection = await Connect();
                using var cancel = new CancellationTokenSource();
                var items = 0;
                try
                {
                    await foreach (var _ in connection.StreamAsync<int>("endless", $"stream-{key}", cancel.Token))
                    {
                        if (++items == 3)
                        {
                            await cancel.CancelAsync();
                        }
                    }
                }
                catch (OperationCanceledException)
                {
                }
                await ExpectSeen(connection, $"stream-{key}");
                break;
            }
            case "regular-cancel":
            {
                await using var connection = await Connect();
                // The hub runs the calls of one connection in turn, so another connection asks
                // whether the call runs.
                await using var watcher = await Connect();
                using var cancel = new CancellationTokenSource();
                var call = connection.InvokeAsync("slow", $"call-{key}", cancel.Token);
                await ExpectSeen(watcher, $"started-call-{key}");
                await cancel.CancelAsync();
                try
                {
                    await call;
                }
                catch (Exception error) when (error is OperationCanceledException or HubException)
                {
                }
                await ExpectSeen(connection, $"call-{key}");
                break;
            }
            case "others":
                await WithThree(async (a, b, c) =>
                {
                    await a.Connection.InvokeAsync("toOthers", "hi");
                    await ExpectNotes((a, []), (b, ["hi"]), (c, ["hi"]));
                });
                break;
            case "group":
                await WithThree(async (a, b, c) =>
                {
                    await a.Connection.InvokeAsync("join", $"group-{key}");
                    await b.Connection.InvokeAsync("join", $"group-{key}");
                    await c.Connection.InvokeAsync("toGroup", $"group-{key}", "hi");
                    await ExpectNotes((a, ["hi"]), (b, ["hi"]), (c, []));
                });
                break;
            case "others-in-group":
                await WithThree(async (a, b, c) =>
                {
                    await a.Connection.InvokeAsync("join", $"room-{key}");
                    await b.Connection.InvokeAsync("join", $"room-{key}");
                    await a.Connection.InvokeAsync("toOthersInGroup", $"room-{key}", "hi");
                    await ExpectNotes((a, []), (b, ["hi"]), (c, []));
                });
                break;
            case "user":
                await WithThree(async (a, b, c) =>
                {
                    await c.Connection.InvokeAsync("toUser", $"ana-{key}", "hi");
                    await ExpectNotes((a, ["hi"]), (b, ["hi"]), (c, []));
                });
                break;
            case "client-result":
            {
                await using var connection = await Connect();
                connection.On("confirm", () => true);
                Expect(await connection.InvokeAsync<bool>("ask"), true);
                break;
            }
            case "payload-round-trip":
            {
                await using var connection = await Connect();
                var echoed = await connection.InvokeAsync<Sample>("echo", Sample.Create());
                Expect(echoed.SameAs(Sample.Create()), true);
                break;
            }
            case "payload-from-server":
            {
                await using var connection = await Connect();
                var received = new TaskCompletionSource<Sample>();
                connection.On<Sample>("receiveSample", sample => received.TrySetResult(sample));
                await connection.InvokeAsync("sendSample", Sample.Create());
                Expect((await received.Task).SameAs(Sample.Create()), true);
                break;
            }
            case "invalid-arguments":
            {
                await using var connection = await Connect();
                await ExpectHubError(connection, "add", "x", 1);
                break;
            }
            case "unknown-method":
            {
                await using var connection = await Connect();
                await ExpectHubError(connection, "missing");
                break;
            }
            case "fragments":
            {
                // A text of this size is more than one WebSocket frame for some servers.
                await using var connection = await Connect();
                var text = string.Concat(Enumerable.Repeat("ana é 😀 ", 1000));
                Expect(await connection.InvokeAsync<string>("echoText", text) == text, true);
                break;
            }
            case "keep-alive-timeout":
            {
                // The server sends no Ping, so the client ends the connection.
                var (_, error) = await Ended(
                    shortHub,
                    TimeSpan.FromMilliseconds(300),
                    TimeSpan.FromSeconds(1),
                    _ => Task.CompletedTask);
                Expect(error is TimeoutException, true);
                break;
            }
            case "close-reconnect":
            {
                // The client sends its Pings too late, so the server closes the connection and
                // permits a reconnect.
                var (reconnecting, error) = await Ended(
                    shortHub,
                    TimeSpan.FromSeconds(5),
                    TimeSpan.FromSeconds(30),
                    _ => Task.CompletedTask);
                Expect(reconnecting, true);
                // The Close message of the server named an error. A stop of the client, or a
                // lost transport, gives no error or another one.
                if (error is not HubException ||
                    !error.Message.Contains("The server closed the connection with the following error"))
                {
                    throw new InvalidOperationException(
                        $"the connection ended with {error?.GetType().Name ?? "no error"}: {error?.Message}");
                }
                break;
            }
            case "server-stop":
            {
                var (reconnecting, error) = await Ended(
                    hub,
                    TimeSpan.FromSeconds(15),
                    TimeSpan.FromSeconds(30),
                    connection => connection.SendAsync("shutdown"));
                Expect(reconnecting, true);
                Expect(error, null);
                break;
            }
            default:
                throw new InvalidOperationException("this client has no code for the scenario");
        }
    }
}
