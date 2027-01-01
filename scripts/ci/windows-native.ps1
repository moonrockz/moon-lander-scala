# Native test programs inherit sbt's output handles. Keep the server in the
# foreground so the shell drains their output for the whole run.
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^(\w+Native|native\w+)/testFull(; (\w+Native|native\w+)/testFull)*$')]
    [string]$Commands
)

$ErrorActionPreference = 'Stop'
# On Windows the garbage collector commits 1/16 of its largest heap at the start of each program,
# and the default of that heap is the memory of the machine. sbt runs one program for each processor,
# so without this limit a busy machine has no memory left, and programs end before their first test.
if (!$env:GC_MAXIMUM_HEAP_SIZE) { $env:GC_MAXIMUM_HEAP_SIZE = '4G' }
$log = New-TemporaryFile
try {
    sbt --server $Commands *> $log.FullName
    $status = $LASTEXITCODE
    $lines = Get-Content -LiteralPath $log.FullName
    $lines
    # An sbt client can exit zero even after a failed link or test.
    if ($status -ne 0 -or $lines -match '\[error\]') {
        throw "sbt reported errors (exit $status)"
    }
    foreach ($command in $Commands -split ';') {
        $project = $command.Trim().Split('/')[0]
        $counts = "\[test-counts\] ${project}: \d+ suite\(s\), \d+ test\(s\) \([1-9]\d* passed, 0 failed,"
        if (!($lines -match $counts)) {
            throw "No passing test count for $project"
        }
    }
} finally {
    Remove-Item -LiteralPath $log.FullName
}
