// The console program of the signal runs of the SignalR compatibility suite, for Windows.
//
// Windows has no signals. A console program gets console events, and an event goes to each
// process of a console. The runner is a JVM, which cannot start a process in a new console and
// must not join the console of a server. So this program stands between the two.
//
//   ConsoleEvents host <program> <argument>...
//     Runs the program in a hidden console of its own, with Ctrl+C turned on and with the three
//     standard streams of this process, and ends with its exit code. It sends Ctrl+C to that
//     console when a sender asks for it.
//   ConsoleEvents send ctrl-c <process ID of a host>
//     Asks that host to send Ctrl+C. Ends with 0 when the host sent it, with 4 when the process
//     ID is no host, and with 7 when the host did not answer in 3 seconds. One host takes one
//     sender at a time: two senders at once give the program two events.
//   ConsoleEvents check
//     Tests the two verbs above with a child of its own kind, writes `pass <check>` or
//     `FAIL <check>: <reason>` for each check, and ends with 1 when one failed.
//
// `wait` is the child of `check`: it ends with 42 when it got Ctrl+C.
using System.Diagnostics;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Text;
using Microsoft.Win32.SafeHandles;

if (!OperatingSystem.IsWindows())
{
    Console.Error.WriteLine("ConsoleEvents sends console events, which only Windows has.");
    return Exit.Usage;
}
switch (args)
{
    case ["host", _, ..]:
        return ConsoleHost.Run(args[1..]);
    case ["send", "ctrl-c", var text] when uint.TryParse(text, out var host):
        return Sender.CtrlC(host);
    case ["check"]:
        return Check.Run();
    case ["wait"]:
        return Waiter.Run();
    default:
        Console.Error.WriteLine(
            "Usage: ConsoleEvents host <program> <argument>... | send ctrl-c <process ID> | check");
        return Exit.Usage;
}

/// The exit codes of this program. A host ends with the code of its program.
static class Exit
{
    public const int Usage = 2;
    public const int NotStarted = 3;
    public const int NoHost = 4;
    public const int NotSent = 7;
    public const int GotCtrlC = 42;
    public const int GotNothing = 43;
}

/// The two events of one host, named after its process ID. They exist while the host runs.
static class Names
{
    public static string Ask(uint host) => $@"Local\moon-lander-console-events-{host}-ask";
    public static string Sent(uint host) => $@"Local\moon-lander-console-events-{host}-sent";

    /// Most time for a host to send the event, and for a sender to wait for it.
    public static readonly TimeSpan Limit = TimeSpan.FromSeconds(3);
}

/// The handler of this process for console events. It takes each event, so no event ends the
/// process, and says that one came.
static class Taken
{
    public static readonly ManualResetEventSlim Event = new(false);
    public static readonly Native.Handler Handler = _ =>
    {
        Event.Set();
        return true;
    };
}

[SupportedOSPlatform("windows")]
static class ConsoleHost
{
    public static int Run(string[] command)
    {
        var self = (uint)Environment.ProcessId;
        using var ask = new EventWaitHandle(false, EventResetMode.AutoReset, Names.Ask(self));
        using var sent = new EventWaitHandle(false, EventResetMode.AutoReset, Names.Sent(self));
        // A process inherits "ignore Ctrl+C" from its parent. This turns Ctrl+C on for this
        // process, and so for its child.
        if (!Native.SetConsoleCtrlHandler(null, false)) return Fail("SetConsoleCtrlHandler");
        var job = Native.CreateJobObjectW(0, null);
        var limits = new Native.JOBOBJECT_EXTENDED_LIMIT_INFORMATION();
        limits.BasicLimitInformation.LimitFlags = Native.KillOnJobClose;
        var size = (uint)Marshal.SizeOf<Native.JOBOBJECT_EXTENDED_LIMIT_INFORMATION>();
        if (job == 0 || !Native.SetInformationJobObject(job, Native.ExtendedLimits, ref limits, size))
            return Fail("the job");
        // The program starts as a member of the job. No step lies between its start and the
        // job, so no fault of this process leaves a program that outlives it.
        if (JobList.Of(job) is not { } members) return Fail("the job of the program");
        var start = new Native.STARTUPINFOEXW
        {
            StartupInfo = new Native.STARTUPINFOW
            {
                cb = (uint)Marshal.SizeOf<Native.STARTUPINFOEXW>(),
                dwFlags = Native.UseShowWindow | Native.UseStdHandles,
                wShowWindow = Native.Hide,
                hStdInput = Inheritable(Native.StdInput),
                hStdOutput = Inheritable(Native.StdOutput),
                hStdError = Inheritable(Native.StdError),
            },
            lpAttributeList = members.Attributes,
        };
        var line = new StringBuilder(string.Join(' ', command.Select(Quote)));
        var flags = Native.NewConsole | Native.ExtendedStartup | Native.UnicodeEnvironment;
        var started =
            Native.CreateProcessW(null, line, 0, 0, true, flags, 0, null, ref start, out var made);
        var fault = LastError();
        members.Free();
        if (!started) return Fail($"the start of {command[0]}", fault);
        using var ended = new ManualResetEvent(false)
        {
            SafeWaitHandle = new SafeWaitHandle(made.hProcess, ownsHandle: false),
        };
        // 0 is the end of the program, and 1 a sender that asks for Ctrl+C.
        while (WaitHandle.WaitAny([ended, ask]) == 1)
        {
            if (SendCtrlC(made.dwProcessId)) sent.Set();
        }
        return Native.GetExitCodeProcess(made.hProcess, out var code)
            ? unchecked((int)code)
            : Fail("the exit code");
    }

    /// Join the console of the program, send Ctrl+C to it, and leave it again. This process is in
    /// that console for these steps only, and leaves after its own handler took the event: a
    /// process that leaves earlier can be ended by the event.
    static bool SendCtrlC(uint program)
    {
        Native.FreeConsole();
        if (!Native.AttachConsole(program))
        {
            Console.Error.WriteLine($"ConsoleEvents: no console of the program ({LastError()}).");
            return false;
        }
        Taken.Event.Reset();
        Native.SetConsoleCtrlHandler(Taken.Handler, true);
        var sent = Native.GenerateConsoleCtrlEvent(Native.CtrlC, 0);
        var error = LastError();
        var took = sent && Taken.Event.Wait(Names.Limit);
        Native.SetConsoleCtrlHandler(Taken.Handler, false);
        Native.FreeConsole();
        if (!sent) Console.Error.WriteLine($"ConsoleEvents: Ctrl+C was not sent ({error}).");
        else if (!took) Console.Error.WriteLine("ConsoleEvents: Ctrl+C did not come back.");
        return took;
    }

    static nint Inheritable(int which)
    {
        var handle = Native.GetStdHandle(which);
        Native.SetHandleInformation(handle, Native.Inherit, Native.Inherit);
        return handle;
    }

    static int Fail(string step, string? error = null)
    {
        Console.Error.WriteLine($"ConsoleEvents host: {step} failed ({error ?? LastError()}).");
        return Exit.NotStarted;
    }

    static string LastError() => $"error {Marshal.GetLastPInvokeError()}";

    /// One argument of a Windows command line, as the C runtime reads it back.
    static string Quote(string argument)
    {
        if (argument.Length > 0 && argument.IndexOfAny([' ', '\t', '"']) < 0) return argument;
        var quoted = new StringBuilder("\"");
        var slashes = 0;
        foreach (var c in argument)
        {
            if (c == '\\')
            {
                slashes++;
                continue;
            }
            if (c == '"') quoted.Append('\\', slashes * 2 + 1).Append('"');
            else quoted.Append('\\', slashes).Append(c);
            slashes = 0;
        }
        return quoted.Append('\\', slashes * 2).Append('"').ToString();
    }
}

/// The attributes of a new process that make it a member of one job from its first step.
[SupportedOSPlatform("windows")]
readonly record struct JobList(nint Attributes, nint Jobs)
{
    public static JobList? Of(nint job)
    {
        nuint size = 0;
        // The first call fails and gives the size of the list.
        Native.InitializeProcThreadAttributeList(0, 1, 0, ref size);
        var list = new JobList(Marshal.AllocHGlobal((nint)size), Marshal.AllocHGlobal(nint.Size));
        Marshal.WriteIntPtr(list.Jobs, job);
        if (Native.InitializeProcThreadAttributeList(list.Attributes, 1, 0, ref size) &&
            Native.UpdateProcThreadAttribute(
                list.Attributes, 0, Native.JobListAttribute, list.Jobs, (nuint)nint.Size, 0, 0))
            return list;
        Marshal.FreeHGlobal(list.Attributes);
        Marshal.FreeHGlobal(list.Jobs);
        return null;
    }

    public void Free()
    {
        Native.DeleteProcThreadAttributeList(Attributes);
        Marshal.FreeHGlobal(Attributes);
        Marshal.FreeHGlobal(Jobs);
    }
}

[SupportedOSPlatform("windows")]
static class Sender
{
    public static int CtrlC(uint host)
    {
        if (!EventWaitHandle.TryOpenExisting(Names.Ask(host), out var ask) ||
            !EventWaitHandle.TryOpenExisting(Names.Sent(host), out var sent))
        {
            Console.Error.WriteLine($"ConsoleEvents send: the process {host} is no host.");
            return Exit.NoHost;
        }
        using (ask)
        using (sent)
        {
            ask.Set();
            if (sent.WaitOne(Names.Limit)) return 0;
            Console.Error.WriteLine($"ConsoleEvents send: the host {host} did not send Ctrl+C.");
            return Exit.NotSent;
        }
    }
}

/// The child of `check`: it says `waiting <process ID>`, and ends with 42 for Ctrl+C. It leaves
/// "ignore Ctrl+C" as it inherited it, so it gets the event only when its host turned it on.
[SupportedOSPlatform("windows")]
static class Waiter
{
    public static int Run()
    {
        Native.SetConsoleCtrlHandler(Taken.Handler, true);
        Console.Out.WriteLine($"waiting {Environment.ProcessId}");
        Console.Out.Flush();
        return Taken.Event.Wait(TimeSpan.FromSeconds(20)) ? Exit.GotCtrlC : Exit.GotNothing;
    }
}

[SupportedOSPlatform("windows")]
static class Check
{
    static readonly TimeSpan Limit = TimeSpan.FromSeconds(15);

    public static int Run()
    {
        // The worst parent: a child of this process inherits "ignore Ctrl+C".
        Native.SetConsoleCtrlHandler(null, true);
        (string Name, Func<string?> Fault)[] checks =
        [
            ("ctrl-c-reaches-the-program", CtrlCReachesTheProgram),
            ("no-host", NoHost),
            ("end-of-the-host-ends-the-program", EndOfTheHostEndsTheProgram),
        ];
        var failed = false;
        foreach (var (name, fault) in checks)
        {
            var reason = fault();
            Console.Out.WriteLine(reason is null ? $"pass {name}" : $"FAIL {name}: {reason}");
            failed |= reason is not null;
        }
        return failed ? 1 : 0;
    }

    static string? CtrlCReachesTheProgram()
    {
        using var host = Start("host", [.. Self(), "wait"]);
        if (Waiting(host) is null) return "the program did not start: " + Tail(host);
        using var send = Start("send", ["ctrl-c", host.Id.ToString()]);
        if (!send.WaitForExit(Limit)) return "the sender did not end";
        if (send.ExitCode != 0) return $"the sender ended with {send.ExitCode}";
        if (!host.WaitForExit(Limit)) return Stop(host, "the host did not end");
        return host.ExitCode == Exit.GotCtrlC ? null : $"the host ended with {host.ExitCode}";
    }

    static string? NoHost()
    {
        using var send = Start("send", ["ctrl-c", Environment.ProcessId.ToString()]);
        if (!send.WaitForExit(Limit)) return Stop(send, "the sender did not end");
        return send.ExitCode == Exit.NoHost ? null : $"the sender ended with {send.ExitCode}";
    }

    static string? EndOfTheHostEndsTheProgram()
    {
        using var host = Start("host", [.. Self(), "wait"]);
        if (Waiting(host) is not { } program) return "the program did not start: " + Tail(host);
        host.Kill();
        var until = Stopwatch.StartNew();
        while (until.Elapsed < Limit)
        {
            if (!Running(program)) return null;
            Thread.Sleep(50);
        }
        return $"the program {program} still runs";
    }

    /// The process ID that the program of `host` wrote, and none when it wrote another line.
    static int? Waiting(Process host)
    {
        var read = host.StandardOutput.ReadLineAsync();
        if (!read.Wait(Limit)) return null;
        var words = (read.Result ?? "").Split(' ');
        return words is ["waiting", var id] && int.TryParse(id, out var program) ? program : null;
    }

    static bool Running(int process)
    {
        try
        {
            using var found = Process.GetProcessById(process);
            return !found.HasExited;
        }
        catch (ArgumentException)
        {
            return false;
        }
    }

    static string Stop(Process process, string reason)
    {
        process.Kill();
        return reason;
    }

    static string Tail(Process process)
    {
        process.Kill();
        return process.StandardError.ReadToEnd().ReplaceLineEndings(" ").Trim();
    }

    /// The command of this program: the program itself, or `dotnet` and its assembly.
    static string[] Self()
    {
        var path = Environment.ProcessPath ?? "dotnet";
        var name = Path.GetFileNameWithoutExtension(path);
        return name.Equals("dotnet", StringComparison.OrdinalIgnoreCase)
            ? [path, Assembly.GetExecutingAssembly().Location]
            : [path];
    }

    /// This program again with `verb`, with no window, and with its streams as pipes.
    static Process Start(string verb, string[] arguments)
    {
        var self = Self();
        var info = new ProcessStartInfo(self[0])
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var argument in (string[])[.. self[1..], verb, .. arguments])
            info.ArgumentList.Add(argument);
        return Process.Start(info) ?? throw new InvalidOperationException($"{verb} did not start");
    }
}

static class Native
{
    public delegate bool Handler(uint e);

    public const uint KillOnJobClose = 0x2000;
    public const int ExtendedLimits = 9;
    public const uint UseShowWindow = 0x1;
    public const uint UseStdHandles = 0x100;
    public const ushort Hide = 0;
    public const uint NewConsole = 0x10;
    public const uint ExtendedStartup = 0x80000;
    // PROC_THREAD_ATTRIBUTE_JOB_LIST
    public const nuint JobListAttribute = 0x2000D;
    public const uint UnicodeEnvironment = 0x400;
    public const int StdInput = -10;
    public const int StdOutput = -11;
    public const int StdError = -12;
    public const uint Inherit = 0x1;
    public const uint CtrlC = 0;

    [StructLayout(LayoutKind.Sequential)]
    public struct PROCESS_INFORMATION
    {
        public nint hProcess, hThread;
        public uint dwProcessId, dwThreadId;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    public struct STARTUPINFOW
    {
        public uint cb;
        public nint lpReserved, lpDesktop, lpTitle;
        public uint dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
        public ushort wShowWindow, cbReserved2;
        public nint lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct STARTUPINFOEXW
    {
        public STARTUPINFOW StartupInfo;
        public nint lpAttributeList;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct JOBOBJECT_BASIC_LIMIT_INFORMATION
    {
        public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
        public uint LimitFlags;
        public nuint MinimumWorkingSetSize, MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public nuint Affinity;
        public uint PriorityClass, SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct IO_COUNTERS
    {
        public ulong ReadOperations, WriteOperations, OtherOperations, ReadBytes, WriteBytes, OtherBytes;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct JOBOBJECT_EXTENDED_LIMIT_INFORMATION
    {
        public JOBOBJECT_BASIC_LIMIT_INFORMATION BasicLimitInformation;
        public IO_COUNTERS IoInfo;
        public nuint ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed, PeakJobMemoryUsed;
    }

    const string Kernel = "kernel32";

    [DllImport(Kernel, SetLastError = true, CharSet = CharSet.Unicode)]
    public static extern nint CreateJobObjectW(nint attributes, string? name);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool SetInformationJobObject(
        nint job, int kind, ref JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits, uint size);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool InitializeProcThreadAttributeList(
        nint list, uint count, uint flags, ref nuint size);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool UpdateProcThreadAttribute(
        nint list, uint flags, nuint attribute, nint value, nuint size, nint previous, nint returned);

    [DllImport(Kernel)]
    public static extern void DeleteProcThreadAttributeList(nint list);

    [DllImport(Kernel, SetLastError = true, CharSet = CharSet.Unicode)]
    public static extern bool CreateProcessW(
        string? application, StringBuilder line, nint processAttributes, nint threadAttributes,
        bool inherit, uint flags, nint environment, string? directory, ref STARTUPINFOEXW start,
        out PROCESS_INFORMATION made);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool GetExitCodeProcess(nint process, out uint code);

    [DllImport(Kernel)]
    public static extern nint GetStdHandle(int which);

    [DllImport(Kernel)]
    public static extern bool SetHandleInformation(nint handle, uint mask, uint flags);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool FreeConsole();

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool AttachConsole(uint process);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool SetConsoleCtrlHandler(Handler? handler, bool add);

    [DllImport(Kernel, SetLastError = true)]
    public static extern bool GenerateConsoleCtrlEvent(uint e, uint group);
}
