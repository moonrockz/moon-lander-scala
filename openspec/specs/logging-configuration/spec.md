# logging-configuration Specification

## Purpose

Logging configuration turns layered settings into typed logging settings before a host
opens an output. An operator sets levels, category rules, a console, named rolling files and
queue limits. A failure names the key and the source of the value and does not hold the
value.

R31 is the host rule. The change `port-logging-configuration` adds R327 to R332. R327 to
R330 port the 4 requirements of the upstream `logging-configuration` specification at the
revision pinned in `openspec/port.yaml`, and each of their 9 scenarios keeps the upstream
scenario name after its tags, except one that names the number of targets. R331 ports the
base directory type of the upstream core package. R332 holds the rules that the Scala port
adds, which `PORTING.md` lists.

## Requirements

### Requirement: R31 Bind logging settings

When a host opts into logging, the binder SHALL apply layered settings before opening outputs, default to Information on stderr, validate console, queue, category and named file settings and identify invalid paths and origins without values.

#### Scenario: @j1.configure @R31 Bind logging settings

- **WHEN** a layer misspells a console key
- **THEN** startup fails before writing files and identifies the key and layer
