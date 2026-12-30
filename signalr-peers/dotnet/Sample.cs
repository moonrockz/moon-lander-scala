// The payload of the compatibility suite. The Scala module moon-lander-signalr-compat holds the
// same record. The serializer settings are the defaults of SignalR.
public enum Priority
{
    Low,
    Normal,
    High,
}

public sealed record Sample(
    string UserName,
    Priority Priority,
    byte[] Data,
    DateTime SentAt,
    long Total,
    int[][] Grid)
{
    public static Sample Create() => new(
        "ana é 😀",
        Priority.High,
        [0x00, 0x01, 0xfe, 0xff],
        new DateTime(2026, 12, 1, 10, 15, 0, DateTimeKind.Utc).AddTicks(1234567),
        9007199254740991,
        [[1, 2], [], [-3]]);

    // A record compares its arrays by reference, so the test compares the parts.
    public bool SameAs(Sample other) =>
        UserName == other.UserName
        && Priority == other.Priority
        && Data.SequenceEqual(other.Data)
        && SentAt == other.SentAt
        && SentAt.Kind == other.SentAt.Kind
        && Total == other.Total
        && Grid.Length == other.Grid.Length
        && Grid.Zip(other.Grid).All(rows => rows.First.SequenceEqual(rows.Second));
}
