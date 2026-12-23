# app

The filter's code: it reads a message from the mailbox, decides from fixed rules whether it may
pass, answers it and moves it. With `-Pnative` it becomes the native executable the packages carry.
It is not a transport, and it holds no queue. Its telemetry is the only part that opens a connection.

- **No language model inside it**, and Jackson is the only library that parses a message - every library that
  parses an attacker's text before the rules see it is surface. The two jars of `porelo-contracts` only write
  the filter's own answers, and OpenTelemetry's library sends only outcomes and rule ids. Why:
  [`doc/decisions.md`](../../doc/decisions.md).
- **What it refuses and how it reads a message:** [`doc/filter.md`](../../doc/filter.md) and
  [`doc/detectors.md`](../../doc/detectors.md).
