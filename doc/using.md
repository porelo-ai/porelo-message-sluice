# Using the filter

Porelo runs the filter for you: every message a task sends passes it first. You meet it when a message
is held, or when you want to know beforehand whether one will pass.

In detail: [The filter](filter.md) and [What it looks for](detectors.md).

## Check a message before it is sent

You want to know whether a message will pass.

1. Save the message as a file, for example `message.json`.
2. Run the filter on it. It checks the file and moves nothing:

   ```
   porelo-message-sluice-filter --dry-run --file message.json --blocking
   ```

3. Read the first line: `ACCEPTED` or `REJECTED`, with the number of findings.

```
message.json   ACCEPTED
```

The exit code says the same: `0` passed, `1` refused, `2` a technical error.

## Understand why a message was refused

You want to know what the filter found. Each finding is one line:

```
message.json   REJECTED  (4 findings)
  [BLOCKING] ENCODING/BASE64  parts[0].text 32-100  dGhl************
```

With the defaults:

- **`[BLOCKING]`** refuses the message on its own. **`[SUSPICIOUS]`** refuses it only together with a
  second, different suspicious rule. `[INFO]` never refuses.
- **`ENCODING/BASE64`** is the rule. [What it looks for](detectors.md#the-rules) lists every rule.
- **`parts[0].text 32-100`** is where: the first part's text, characters 32 to 100.
- **`dGhl************`** is what was found, masked: at most the first four characters, then stars. The
  filter never shows a match in full.

The sender gets the same lines as an answer.

## Send what the filter would refuse

You want to say something that looks like data. Most often a plain way passes:

- **A commit:** name it by its short hash, such as `5f0d29b`. A full hash is refused.
- **A pinned version:** a full hash passes right after `sha256:` and after `@` in a workflow's `uses:` line.
- **A file or an attachment:** say where it lies instead. A message carries text only.
- **A secret:** never in a message; the filter refuses the ones it knows.

## Let a person decide instead of the filter

You want the filter to only report on a task's messages, never refuse them. Set this in the project's
`project.yml`:

```yaml
mail:
  outgoing_filter: reporting
```

Porelo then holds each message the filter would have refused, until a person releases it, and shows
what was found. Messages that come in from a peer are still refused.

## See the filter's work in your traces

You want each message the filter judges to appear in your OpenTelemetry collector.

1. Set the collector's address where you start the filter. A collector on the same machine, on port 4318, is
   found without it:

   ```
   export OTEL_EXPORTER_OTLP_ENDPOINT=http://collector.example:4318
   ```

2. Set `TRACEPARENT` to put the filter's spans under one of your own.
3. To send nothing, set `OTEL_SDK_DISABLED=true`.

A span says what became of a message and never what it says: [Telemetry](filter.md#telemetry).

## Your messages are refused too often

You want to see how your project's own messages fare.

1. Run the calibration on the messages a task sent before:

   ```
   porelo-message-sluice-filter --calibrate --dir <task state>/mail/sent > calibrated.properties
   ```

2. Read the file. It says how many messages would be refused, by which rule, and suggests a value for
   each threshold.
3. Use it with the filter you start yourself: `--config calibrated.properties`.

The defaults are made for blocking from the start; calibration only shows how your own messages fare.
