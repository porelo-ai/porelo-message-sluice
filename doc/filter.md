# The filter

`porelo-message-sluice-filter` reads the messages in a task's mailbox, refuses the ones that carry
data instead of prose, and answers every message with what it found. It has no queue and no knowledge
of any transport: it reads a file, decides, answers and moves the file. The one connection it opens is to a
telemetry collector ([below](#telemetry)), which never learns what a message says.

What it looks for in the text is in [`detectors.md`](detectors.md). This page is the frame around
that: how it treats the directories, the envelope, the verdict and its own modes and configuration.

What Porelo and the filter hold each other to is
[the contract Filter](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/filter.md): the command
line Porelo runs, the exit codes, the mailbox's directories, `describe`, the data of an answer and the
lines a screening prints. This page does not repeat it.

## The directories

Porelo lays out the mailbox as
[the contract](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/filter.md#the-mailbox) shows it,
and `--mail <dir>` names its directories all at once. The filter creates none of them and does not start
when one is missing.

- **Every one must be a real directory, not a link.** The filter remembers what each one is - its device
  and inode - and checks it again before every pass: a directory replaced since the start, or reached
  through a parent that was, stops the pass before anything is read or filed.
- **`rejected/` and `error/` must also be `0700`**, owned by the filter's user: they hold what it
  refused, secrets included.
- **What is in `accepted/` counts as checked and is never checked again**, so nothing but the filter may
  write there.

## Per message

- Only `*.json` files are read; a file still being written is left for the next pass.
- Only a plain file is read: a link, a second hard link or a special file is refused unread. The same
  holds where the filter looks up message ids already seen: there, anything but a plain file of at most
  a message's size counts for nothing.
- **The file name** is 1 to 128 letters, digits, `.`, `_` and `-`, starts with a letter or digit and
  ends in `.json`. It travels with the message, so the detectors check it like a text.
- **The signature** beside it, when there is one, must have exactly the shape Porelo writes (an OpenSSH Ed25519 signature,
  at most 1 KiB), so nothing can ride along in it. The filter checks the shape; Porelo checks the
  signature itself.
- The JSON is parsed strictly, and **only strict UTF-8** is read.

What it does with a message:

- **It never changes it.** What it files is exactly the bytes it checked, because those are the bytes
  Porelo signs and sends.
- **Every message gets an answer**, written before the message is filed, so a crash leads at worst to a
  second answer, never to a message dropped in silence.
- **A message a crash left behind** in `incoming/` after it was filed - the same bytes, under the same
  name, in `accepted/` - is taken as filed and removed on the next pass, not refused as its own
  duplicate.
- **A message and its signature are removed only together.**

## The envelope

A message is an **A2A 1.0** `Message` or `Task` in its JSON form; a task's status, artifacts and history are
checked like a message. A2A 0.3 is refused, never converted.

| What | Rule | Severity |
|---|---|---|
| a part with `raw` | `ENVELOPE/RAW_PART_NOT_ALLOWED` | `BLOCKING` |
| a part with `url` | `ENVELOPE/URL_PART_NOT_ALLOWED` | `BLOCKING`, or `SUSPICIOUS` by `check.urlPartSeverity` |
| a part with `data`, but in a review comment | `ENVELOPE/DATA_PART_NOT_ALLOWED` | `BLOCKING` |
| a review comment of other parts than one text part or one data part | `ENVELOPE/COMMENT_PARTS_MIXED` | `BLOCKING` |
| a review comment a task sends to anyone but `review` | `ENVELOPE/COMMENT_NOT_TO_REVIEW` | `BLOCKING` |
| a part with two content fields | `ENVELOPE/AMBIGUOUS_PART` | `BLOCKING` |
| a part with none | `ENVELOPE/EMPTY_PART` | `SUSPICIOUS` |
| a role that is not allowed | `ENVELOPE/UNEXPECTED_ROLE` | `BLOCKING` |
| `filename` on a text part | `ENVELOPE/FILENAME_ON_TEXT_PART` | `SUSPICIOUS`, `BLOCKING` for a binary extension |
| a `mediaType` other than `text/plain` | `ENVELOPE/UNEXPECTED_MEDIA_TYPE` | `SUSPICIOUS`, `BLOCKING` for octet-stream, zip or JSON |
| an id too long or not `[A-Za-z0-9._:-]` | `ENVELOPE/ID_MALFORMED` | `BLOCKING` |
| `metadata.to` or `.from` neither a plain name (letters, digits, `.` `_` `-` `@`) nor a task of another project, `task:<project>:<task>` | `ENVELOPE/PEER_NAME_MALFORMED` | `BLOCKING` |
| metadata too deep or too large | `ENVELOPE/METADATA_TOO_DEEP`, `…_TOO_LARGE` | `BLOCKING` |
| too many parts, a text too long | `ENVELOPE/TOO_MANY_PARTS`, `…/TEXT_TOO_LONG` | `BLOCKING` |
| too many `referenceTaskIds` | `ENVELOPE/TOO_MANY_REFERENCES` | `BLOCKING` |
| an extension that is not a URI | `ENVELOPE/EXTENSION_MALFORMED` | `SUSPICIOUS` |
| a field A2A 1.0 does not have | `ENVELOPE/UNKNOWN_FIELD` | `SUSPICIOUS` |
| a message id seen before | `ENVELOPE/DUPLICATE_MESSAGE_ID` | `BLOCKING` |

**A review comment** (`metadata.kind` `comment` on the outer message) is either a reply in prose, one
text part, or one review document in one `data` part. The document is checked as the next section
says; every other message's data part is refused.

**Every string goes to the detectors**, not only the text parts: file names, media types, every key
and value of `metadata`, extensions, unknown fields and the ids. A UUID passes as an id; a long hex
string does not, whatever field it is in.

**Roles:** a message may be the agent's (`ROLE_AGENT`) or a person's (`ROLE_USER`); both are checked
alike. That a person really wrote it is Porelo's to check, not the filter's.

**A file that is not a message** - empty, not UTF-8, not JSON, not A2A 1.0 - goes to `error/` and still
gets an answer, so a broken file is never a way to make a message vanish.

- What `error/` keeps is the bytes that were read, never the file they came from; a file changed since
  stays for the next pass.
- A link or a special file is not read, so it is moved as it is, a link as a link, never followed.

## A review document

A comment's data part is one review profile 2 document, as Porelo's `doc/review-profile.md` and its
schema `review-profile-2.schema.json` write it. The filter walks it as a closed tree, with no data
binding and no SARIF library, and refuses what the profile does not list. **Every rule here is
`BLOCKING` and an envelope rule**, so it refuses also when the host runs the check reporting only;
what a detector finds in the document's texts is weighed like any other text.

### The direction

The host names it on the command line; a configuration file cannot.

| Direction | Where it comes from | The document it may carry |
|---|---|---|
| without `--inbound` | what a task sends | a submission (`porelo/documentKind` `submission`) addressed to `review` that names no producer |
| with `--inbound` | a forge | a page whose every result names the forge account that wrote it (`porelo/sourceKind` `forge-account`, `porelo/forgeAccountId`, `porelo/forgeAccountName`) and the time the forge says it wrote it (`porelo/createdAt`) |

- **`porelo/createdAt`** is an instant in UTC in whole seconds, `2026-11-25T10:15:30Z`, a real calendar
  instant with no hour 24 and no second 60.
- **An outdated thread**, one whose lines changed since it was written, is marked on a page's result by
  `porelo/outdated`, only ever `true`, together with `porelo/originalRevisionId`, the full id of the
  commit it was written against. Either alone is refused, and a result with them carries no `fixes`.
- **A host that forgets the flag** refuses a forge's page rather than passing it outbound.

### Pages and submissions

- **A page is a pull request's**: its run names `porelo/pullRequest` and the forge's repository URL,
  never a push of Porelo's. A page holds no reject and names no thread to resolve.
- **A submission is a pull request run or a push run.** A run naming `porelo/pullRequest` is a pull
  request's. One naming instead `porelo/project`, `porelo/repository` and `porelo/push` is a push's, as
  a task reading another task's waiting push sends it.
- **A push run's three names** are each one line of 1 to 256 characters (the schema admits a line break
  or tab there; the filter does not). Its `repositoryUri` is
  `urn:porelo:repository:<project>:<repository>`, each part of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~`, `%`
  and `-`.
- **Threads to resolve:** either run may name the threads its producer marks resolved,
  `porelo/resolveThreads`: 1 to 100 distinct ids, each 1 to 64 ASCII letters, digits or `-`. A
  submission naming some may hold no result.
- **A push run's submission may hold one reject**: a result whose properties are
  `"porelo/judgment": "reject"` alone, with no location, no fix and no guid, its message the reason in at
  most 2000 characters. A pull request run holds none.

### The URLs

Both keep profile 2's forge-neutral shape:

- **A pull request run's `repositoryUri`** is `https://<host>[:<port>]` and 2 to 8 path segments.
- **Its `porelo/pullRequest`** is that URL and 1 to 3 more segments, the last all digits (`pull/42`,
  `pulls/42`, `-/merge_requests/42`).
- **Each segment** is 1 to 100 of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~` and `-`, neither `.` nor `..`: no
  percent-encoding, no empty segment and no trailing slash.
- **The host** is held to DNS labels and **the port** to 1 to 65535.

### What it refuses

| What | Rule |
|---|---|
| a document over a parser budget: 1 MiB, 32 KiB per result, 100 results, nesting 24, 100000 tokens, strings of 16384 characters, names of 128, numbers of 20 digits | `PROFILE/BUDGET_EXCEEDED` |
| a field profile 2 does not list | `PROFILE/UNKNOWN_FIELD` |
| a field it requires, missing | `PROFILE/MISSING_FIELD` |
| a value of the wrong type, word or grammar; a comment's text with a backslash not before a backslash or square bracket, a square bracket not after one, or a single brace, as SARIF reads a message | `PROFILE/VALUE_MALFORMED` |
| a format character, variation selector, line or paragraph separator, lone surrogate or control character other than line feed and tab, anywhere | `PROFILE/FORBIDDEN_CHARACTER` |
| a submission sent inbound, or a page sent outbound | `PROFILE/WRONG_DIRECTION` |
| a producer, guid, thread, thread state, time of writing or outdated mark with its original commit in a submission; a page's result by anyone but a forge account, without its account's id and name, or naming a task | `PROFILE/PRODUCER_NOT_ALLOWED` |
| a region of more than 100 lines | `PROFILE/REGION_TOO_LARGE` |
| a replacement outside its comment's lines, or more than 10 lines longer | `PROFILE/REPLACEMENT_OUTSIDE_ANCHOR` |
| a text over 8192 bytes, a reject's reason over 2000 characters, a replacement over 8 KiB, a replaced line over 400 characters | `PROFILE/TEXT_TOO_LONG` |

### What the detectors see of it

- **As prose:** `message.text`, a reject's reason with it.
- **As code** (see [the detectors](detectors.md#code)): the suggested replacement, each file's path, each
  URL's host, its path segments one by one and its whole path once more, a push run's project,
  repository and push and the two parts of its `repositoryUri`, the thread ids, each thread to resolve
  included, and the forge account's id and name.
- **Held to their grammar alone:** the guid, the commit ids, an outdated thread's original one included,
  and a result's time of writing, since a full commit id trips the encoding rules by design, and a
  URL's port and the pull request's number.
- **A field name is never shown**: a finding names an unknown field by its position, `#3`, as its writer
  chose the name.

## The verdict

Findings are `INFO`, `SUSPICIOUS` or `BLOCKING`, and no detector decides on its own:

- **`THRESHOLD`** (the default): one `BLOCKING` finding refuses, and so do `SUSPICIOUS` findings from
  two different rules (`decision.suspiciousCombineCount`).
- **`SCORE`**: findings are weighed (`decision.weight.<rule>`), and the sum refuses from
  `decision.scoreThreshold`.
- **Always refused**, whatever is configured: a `BLOCKING` envelope finding, a detector that failed,
  and a finding that could not be masked.
- Detector rules can be switched off (`decision.disabledRules`) and their categories re-graded
  (`decision.severity.<category>`).

**Reporting or blocking.** With `--blocking` the verdict above refuses. Without it the filter only
reports: only the envelope refuses, and each answer says what blocking would have refused
(`wouldReject: true`). **Porelo runs it blocking**, for what a task sends and for what arrives from a
peer it does not vouch for. A project may set its outgoing check to report only, on purpose
(`mail.outgoing_filter: reporting`); Porelo then holds every message the filter would have refused,
and every message whose answer is missing, until a person releases it, and shows the verdict there.

## The answers

Every message gets one answer in `feedback/`: a **receipt** when it passed (`receiptOnApproval=false`
switches these off, but never for a message blocking would have refused: its receipt is how the host
learns it was flagged), a **rejection** when it did not. An answer is itself an A2A 1.0 message:

- a text part listing every finding: severity, rule, where, and the reason in English;
- a `data` part for a program to read, the contract's `Verdict`, or its `Refusal` for a file that is not a
  message. The filter writes both through the records `porelo-contracts` generates.

**`summary` of a finding says in one short sentence for a person what it means**, beside its rule and its longer
`reason`, for every message that was refused or, while only reporting, would have been:

- **A fixed sentence**, chosen by the finding's category and rule, so it holds nothing of the message, not even masked:
  "It looks like encoded data, which could hide a secret."
- **Findings that mean the same carry the same sentence**, and a reader shows it once.
- **An `INFO` finding has none**, but where only the sum of `INFO` findings refused (`SCORE`): each then says that several
  small signs together speak against the message.
- **The text part does not hold it**, which is written for the agent that sent the message.

**Nothing a rule matched appears in clear text** - not in an answer, a log line or a file name:

| `redaction.mode` | What an excerpt shows |
|---|---|
| `PARTIAL` (the default) | up to 12 stars, after the first four characters of a match of 16 or more, each shown only if it is an ASCII letter or digit, else `?` |
| `FULL` | `[REDACTED:<category>]` |
| `HASH` | `sha256:` and the first 12 hex characters of the match's SHA-256 |

- **A file kept in `rejected/` or `error/`** loses its name when the name itself was suspicious.
- **A key of `metadata` above a finding**, and a field the envelope reports, is named by its position
  (`metadata.#0`, `#3`), never in clear: a name is text its writer chose.

## The command line

What Porelo runs is in
[the contract](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/filter.md#the-command-lines).
Beside it the filter has modes and options of its own:

```
porelo-message-sluice-filter --mail <dir> [--watch] [--config <file>] [--<key> <value> ...]   # and the contract's options
porelo-message-sluice-filter --dry-run --file <message> [--blocking] [--inbound]   # checks one file, moves nothing
porelo-message-sluice-filter --calibrate [--dir <messages>]            # prints a configuration
porelo-message-sluice-filter --agent-card --mail <dir>                 # prints its A2A agent card
porelo-message-sluice-filter --screen <file> [--config <file>]         # and the contract's options
```

The package installs it as `/usr/libexec/porelo/adapters/sluice/adapter`, and `install-local.sh` as
`$XDG_DATA_HOME/porelo/adapters/sluice/adapter`. The `.deb` and the `.rpm` provide `porelo-message-filter`, so
Porelo installs a filter by that name and never names this package.

**`--inbound`** decides only which review document a comment may carry ([the direction](#the-direction)).
`--stabilityDelayMillis` and `--receiptOnApproval` are configuration keys here, given as `--<key> <value>`.

**`--agent-card`, `--calibrate`, `--dry-run`, `--screen` and `--watch` exclude each other:** a command line asking
for two of them, or for `--file` or `--dir` without its mode, runs nothing and exits with 2.

**Its exit codes** are
[the contract's](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/filter.md#exit-codes). 64 is
only for a `--limits` line that cannot be used and for `describe` given anything more; any other command
line that cannot be used exits with 2.

- **One instance runs per mailbox**; a second exits with 2.
- **`--watch` keeps running** and checks whenever a file arrives. It ends with 2 when the lock file
  `filter/.lock` was removed or replaced, since a second instance could then lock a new one; a lock
  file removed or replaced while it is being taken stops the start with 2.
- **Not caught:** a lock file replaced, while it is being taken, by a copy holding the same `pid <n>`
  line. Java reads no identity from the open file, so the filter can only compare the file at the name
  by its identity and content. Whoever can write `filter/` can do that, which is the host, or a second
  instance that has the same pid in another pid namespace and shares the directory.
- **Whatever the exit code, `accepted/` holds only what was checked and passed:** a file that met a
  technical error is not judged, nothing of it is filed, and it stays in `incoming/` for the next pass.
  Exit 2 puts nothing in `accepted/` in doubt.

**Configuration**, later beating earlier: the defaults, `--config <file>` (a properties file), and
`--<key> <value>`.

- **No setting comes from the environment**, so nothing a shell exported can switch a rule off. The
  filter reads three variables there, and they only say where [telemetry](#telemetry) goes.
- **An unknown key stops the start**, and the configuration in force is logged at start, each key with
  where its value came from.
- The detectors' keys are in [`detectors.md`](detectors.md#configuration).

**Porelo's limit factors** come as the contract's `--limits <line>`, or as the key `limits` in the
properties file:

- **Only `polling` has a use here**: `stabilityDelayMillis` (200) and `watchIntervalMillis` (2000) take
  effect times it, rounded up to a whole millisecond, so `polling=2` looks half as often.
- **The other three are read and checked but change nothing**, since no verdict waits for an outside
  service and the filter starts no program and retries nothing. The limits of the telemetry are fixed, so
  that it never holds a pass up longer.
- **Without a line all four are 1.0.**
- **A line that cannot be used stops the start**, an empty line, an unknown and a repeated name included:
  given with `--limits` with 64, in the properties file with 2.

## Telemetry

For each message a pass judges and each file `--screen` judges, the filter tells an OpenTelemetry collector
that it did, over OTLP (HTTP with protobuf):

| What | Holds |
|---|---|
| a span `sluice.judge` | `sluice.outcome`: `ACCEPTED`, `REJECTED`, `UNPROCESSABLE`, `ERROR` or `SET_ASIDE`; on `ERROR` also `error.type` with the fixed word `technical_error` |
| a duration `sluice.judge.duration`, in seconds | the same `sluice.outcome`, sent as added amounts |
| a log line with the span's id | the outcome, the number of findings, and each severity and rule id with how often it was found |

Each of them names the program, `porelo-sluice`, and its version.

- **Nothing of a message or file is in it**: no text, no excerpt, no file name, no id, no metadata key and
  no place. The lines the filter prints are not sent, since they show a file's name and the first
  characters of a match.
- **It never changes a verdict, an exit code or what is printed.** Whatever fails in it is ignored, but for one
  line on standard error when an address was given and no collector answers there; the line does not repeat
  the address.
- **It holds a pass up by at most about 700 ms**: 200 to learn whether the collector's port answers, 500
  to send, after the verdicts are printed.
- **`--watch` sends after each pass** and leaves a collector alone for 60 seconds that did not answer or did not
  take the durations, so one that takes only spans gets few of them. What it judged meanwhile is not sent later.
- **`describe`, `--dry-run`, `--calibrate` and `--agent-card` send nothing** and ask no collector.
- **One result, one span**: a message that stays in `incoming/`, for instance after a technical error, is
  judged and recorded again on the next pass. A file gone, or still being written, gives nothing, and a
  `--screen` that stops at a file it cannot screen gives one span, `ERROR`, and none for the others;
  one given more files than it takes reads none and gives no span.

| Variable | Meaning |
|---|---|
| `OTEL_EXPORTER_OTLP_ENDPOINT` | the collector's address, `http` or `https`; without it `http://127.0.0.1:4318`, and nothing is said when none answers there |
| `TRACEPARENT` | the caller's span, which each `sluice.judge` is put directly under; without it, or when it cannot be read, each message starts a trace of its own |
| `OTEL_SDK_DISABLED` | `true` switches it off, and no collector is asked |

An address with a user name, a query or a fragment is not used, and counts as one where nothing answers.

## Found as an installed adapter

Porelo finds the filter as the one installed adapter whose `describe` offers the service `filter`. The
filter is the adapter `sluice` and offers the contract's three functions, `mailbox`, `inbound` and `screen`.

- **It takes no credential**, so Porelo lends it none.

## Installed and removed alone

The filter is a feature of the machine's installation, on by default in every installation, the
minimal one included, and installed or removed alone with its one package,
`porelo-message-sluice-filter` (Porelo installs it by `porelo-message-filter`). It needs nothing but
Porelo, which starts it anew for each mailbox, so an installed filter is used from the next pass on.

- **Its feature lock**: the package ships `/usr/lib/tmpfiles.d/porelo-feature-filter.conf`, which
  makes `/run/porelo-features/filter.lock` and the holders' records directory `filter.d/`, at its
  install and at every boot. Porelo holds that lock shared for each task whose messages the filter
  screens, as Porelo's feature locks define it.
- **A removal is refused while a task holds it.** Before any file goes, the package (deb `prerm` on
  a removal, a purge's included; rpm `%preun` when no package is left) runs `porelo feature take
  filter` with the package manager's process: it takes the lock exclusively without waiting and keeps
  it until the package manager is done, so no task starts that would screen with a filter about to go.
  After the files, `postrm` deletes the lock file and the records while that lock is kept, unless
  another package still ships the filter's `tmpfiles.d` file.

  | Exit of the removal's script | Meaning | What is removed |
  |---|---|---|
  | 0 | nobody holds the filter | the package, then the lock file and the records |
  | 75 | a task holds it; every holder is printed with its reason | nothing |
  | 69 | it cannot be checked: the lock file missing, or a call that is neither a removal nor an upgrade | nothing |

  There is no force: the holders end first, and the removal is run again.
- **An upgrade takes no lock**: dpkg and rpm replace the file by rename, and a running filter keeps
  its copy.
- **An install that cannot make the lock fails**, naming the command to run: Porelo takes a filter
  whose lock file is missing as not installed and sends nothing, so an install without it would only
  look done. `systemd-tmpfiles` makes it, which both packages require, from `systemd` or
  `systemd-standalone-tmpfiles`.
- **A removal that fails after the lock was taken** gives it back: deb's `postinst abort-remove` runs
  `porelo feature give-back filter`. rpm has no such step, so there the lock ends with the package
  manager, or at Porelo's time limit for a kept lock when the package manager is a service that stays
  running, such as PackageKit or `dnf5daemon`; until then no task starts.
- **Without Porelo**, which rpm may erase in the same transaction after the filter's `%preun`
  refused, the removal tests the lock with `flock` alone: held stops it (75, its holders unnamed),
  free lets it go on, since nothing of Porelo's can start a new hold.

### Without the filter

Deselecting the filter is removing it, and it is unsafe: the filter is what checks that a message an
agent sends carries prose and no data, so without it a manipulated agent's secrets, credentials or
encoded files could leave unchecked. Porelo therefore never sends without it: while no filter is
installed, Porelo sends nothing a task writes and holds what comes in from a peer the project does
not vouch for. A vouched peer's message is still delivered, but no task can answer it until a filter
is installed again.

## Screening files given to a task

Before a task starts, Porelo hands the filter each file the task is given, once per `--screen <file>`.
What it prints and how it exits is in
[the contract](https://github.com/porelo-ai/porelo-contracts/blob/main/doc/filter.md#screening); a finding
is printed as a dry run prints it, and Porelo names the refused file, never a finding.

- **The name and the text are checked as a message's text is**, by every detector. A name a rule
  matched, a name holding a pin's hash, and a name that cannot stand at the start of its line - a
  leading blank, a control, format or line-breaking character - is shown only as `sha256-` and the
  first 12 hex characters of its hash, and refused, the last two by `FRAME/FILE_NAME_NOT_SHOWN`.
- **It refuses as in blocking mode, always**: a configuration that only reports does not apply, since
  nobody holds a given file for a person to release. Only `--config` and `--limits` are taken beside it.
- **It reads a plain file with one name only**, at most 1 MiB and strict UTF-8, and all of them before
  any verdict, and stops reading a file one byte past the most. A link, a second name, a special
  file, a larger file, a file changed while it was read, or one that is not UTF-8 - a byte-order mark
  or a NUL byte included - gets no verdict: nothing is printed for any file, the reason names the file
  by its position, and the exit is 2.
- **It moves, copies and writes nothing.**
- **Not caught:** what a given file says in words rather than carries as data, as with a message.
- **The host guarantees** that nobody else can write the files or the directories above them while
  they are screened and until the task has them: Porelo writes them into a fresh directory only its
  own account reaches. A link in a directory above a file is followed, and a file changed after its
  verdict is not screened again.

## What the operator has to guarantee

1. **The agent has no other way out.** A filter the agent can send around checks only part of what
   leaves.
2. **Nothing but the filter writes into `accepted/`**, and nothing but Porelo's sending takes from it.

## Known limits

| Limit | What would lift it |
|---|---|
| A secret described in words (*"the dog's name plus 77"*) | only a model, which this filter refuses to be |
| Information hidden in word choice | out of scope |
| A2A 1.0 only | a lossless conversion in front |
| Files only, no A2A protocol operation | a transport adapter; the checks would stay the same |
| A repeated message id is found only among this mailbox's files | Porelo's own check, by id |
