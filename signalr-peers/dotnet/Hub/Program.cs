// The ASP.NET Core hub of the SignalR compatibility suite. It serves the scenario hub on a free
// port of the loopback address, says which runtime runs it and where it listens, and ends when
// its standard input ends.
using Microsoft.AspNetCore.Hosting.Server;
using Microsoft.AspNetCore.Hosting.Server.Features;
using Microsoft.AspNetCore.SignalR;

var builder = WebApplication.CreateBuilder(args);
builder.WebHost.UseUrls("http://127.0.0.1:0");
// The standard output holds the lines that the runner reads, so logs go to the standard error.
builder.Logging.ClearProviders();
builder.Logging.AddConsole(options => options.LogToStandardErrorThreshold = LogLevel.Trace);
builder.Logging.SetMinimumLevel(LogLevel.Warning);
builder.Services.AddSignalR();

var app = builder.Build();
app.MapHub<ScenarioHub>("/scenarios");
app.MapHub<ScenarioHub>("/short");
await app.StartAsync();

var addresses = app.Services.GetRequiredService<IServer>().Features.Get<IServerAddressesFeature>();
var port = new Uri(addresses!.Addresses.First()).Port;
Console.Out.WriteLine($"runtime {Environment.Version}");
Console.Out.WriteLine($"ready {port} {port}");
Console.Out.Flush();

// The runner holds the other end of the standard input. Its end ends this program.
while (Console.In.Read() >= 0) { }
await app.StopAsync();

public sealed class ScenarioHub : Hub
{
    public int Add(int a, int b) => a + b;
}
