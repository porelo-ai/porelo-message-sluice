# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Each finding in the answer to a message that was refused, or would have been, says in one short sentence for a person
  what it means, as `summary`: "It looks like encoded data, which could hide a secret." It is a fixed sentence, never
  with a part of the message, beside the rule and the explanation, which are unchanged.
- The filter is built and published for arm64 beside x86-64, as `arm64` in the `.deb` and `aarch64` in the `.rpm`, from
  the same repositories and at the same version. Its executable starts on every `armv8-a` CPU.
- The filter tells an OpenTelemetry collector of each message or file it judges: a span `sluice.judge` with
  the outcome, directly under the span `TRACEPARENT` names, a duration `sluice.judge.duration`, and a log line
  with the outcome and the rule ids. It asks `OTEL_EXPORTER_OTLP_ENDPOINT`, or `http://127.0.0.1:4318` when that is
  not set, and `OTEL_SDK_DISABLED=true` switches it off. No text, name, id or key of a message or file is
  sent, and no verdict, exit code or answer depends on it.
- The filter's removal is refused while a task uses it: the packages ship the filter's feature lock,
  `/run/porelo-features/filter.lock`, from `/usr/lib/tmpfiles.d/porelo-feature-filter.conf`, and their
  removal script (deb `prerm`, rpm `%preun`) takes it with `porelo feature take` until the package
  manager is done. It stops with 75 and every holder's reason while a task holds the filter, and with
  69 when the lock cannot be checked, removing nothing; an upgrade takes no lock. An install that
  cannot make the lock fails. `doc/filter.md` says what runs without the filter, the reason
  deselecting it is unsafe.
- The filter is an installed adapter: its packages install it as
  `/usr/libexec/porelo/adapters/sluice/adapter` and `install-local.sh` as
  `$XDG_DATA_HOME/porelo/adapters/sluice/adapter`, and `describe` names the service `filter` of the
  contract Filter 1.1 (`mailbox`, `inbound`, `screen`), which takes no credential. Porelo finds it by that
  service, not by a path or a name, and installs it by `porelo-message-filter`, which the `.deb` and the
  `.rpm` provide.
- `--screen <file>`, up to 16 times, screens files given to a task before it starts: each file's name
  and text pass the same detectors as a message's text, always refusing as in blocking mode. One line
  per file in order, `<name>`, a tab and `ACCEPTED`, or `REJECTED`, a tab and the number of findings;
  a name a rule matched is shown as its hash. Exit 0 all passed, 1 one refused, 2 a file that is a link,
  has a second name, is larger than 1 MiB or not UTF-8, with no verdict at all. It writes nothing.

- A review comment may carry one review profile 2 document in one data part. The filter walks it as a
  closed tree within strict parser budgets and refuses any field, value, producer or hidden character
  the profile does not allow, each by a `PROFILE/` rule that refuses also while it only reports. A
  task's comment must be a submission to `review`; `--inbound` names messages from a forge, whose
  comment must be a page, each of whose results says when the forge account wrote it. A suggested
  replacement is judged by detectors measured on code. A submission is a pull request's or, from a task
  reading another task's waiting push, a push run naming Porelo's project, repository and push; it may
  name up to 100 threads to resolve (`porelo/resolveThreads`), and a push run's may hold one reject, its
  reason alone in at most 2000 characters.

- A forge's review page may mark a thread as outdated: `porelo/outdated`, only `true`, together with
  `porelo/originalRevisionId`, the full commit id it was written against. Such a result carries no suggested
  replacement, and a submission carries neither field.

- The filter takes Porelo's limit factors, as `--limits <line>` or the key `limits`: its polling factor scales
  `stabilityDelayMillis` and `watchIntervalMillis`, so a slow machine is met by one setting. A line that cannot be
  read stops the start, given with `--limits` with exit 64.
- Both packages carry `THIRD-PARTY-NOTICES`, the full licenses and notices of the code compiled into the
  filter and of the runtime it is built with: in the `.deb` beside its copyright, which names it, in the
  `.rpm` as a license file.
- Credentials are refused by what they are: a private key, a cloud key, a code host's or a registry's
  token, a signed JSON Web Token, an address with a password, a password named beside its value, a
  password for `sshpass`, and a random key next to a word naming one. A certificate or a password hash is
  suspicious. Each category is one rule, `CREDENTIAL/<category>`, and the providers' documented example
  keys count as information only (`detector.credentials.dummyValues`).
- Personal and financial data is found by pattern and checksum: a payment card number (Luhn), an IBAN
  (MOD-97) and a Swiss or US national id are refused; an e-mail address, a phone number, a public IP
  address and a date of birth are suspicious, and a project grades them blocking with
  `decision.severity.<category>`. Each category is one rule, `PERSONAL/<category>`.

### Changed

- A camelCase name made of words, such as a test method's name in an issue text, is no longer refused
  as a long token, up to 100 letters in words of up to 20 that each hold a vowel; encoded data still is,
  and what such a name could carry is written down.
- A full commit id or digest, 40 or 64 lowercase hex characters, passes where a pin stands: after `@` in a `uses:`
  line and after `sha256:`, bare or quoted, an image reference's `@sha256:` included, in code and in prose alike, so
  pinned workflows, image references and lockfiles are no longer refused, not even when a pin's digits happen to pass
  a card's or a social insurance number's checksum. The same hash anywhere else is judged as before. An answer never
  echoes an id that holds a pin, since the pin's hash may hold what the message was refused for.
- In code, string literals joined by `+` or written side by side, on one line or over lines, are judged as the
  one string they make, so a payload cut into short literals is found.
- In code, the escapes `\uXXXX`, `\u{X}`, `\UXXXXXXXX` and `\xXX` are read as the characters they write, so a payload written
  as escapes is judged as itself.
- In code, 16 or more numbers a byte holds (-128 to 255) in a list separated by commas, as an array of a payload's bytes is
  written, are refused as `ENCODING/DECIMAL_BYTES`, as hex bytes already are.
- A review document's repository and pull request URLs pass only in profile 2's forge-neutral shape, and their
  host, each path segment and the whole path are judged by the code detectors, which URL masking no longer hides
  them from; what still passes within that shape is written down with the detectors.
- A peer may be named as a task of another project, `task:<project>:<task>`, as Porelo names one; a `:`
  anywhere else in a peer name is still refused as `ENVELOPE/PEER_NAME_MALFORMED`.
- The build takes `porelo-parent` 0.2.2-SNAPSHOT and `porelo-buildtools` 0.5.2-SNAPSHOT. `validate` checks
  the shared code style - `google-java-format` in its AOSP style for Java, `shfmt` for the scripts - and the
  code is formatted to it. The workflows check out without keeping the job's token.
- A command line asking for more than one of `--agent-card`, `--calibrate`, `--dry-run` and `--watch`, or for
  `--file` or `--dir` without its mode, exits with 2 and names what was asked, instead of running the first
  mode and dropping the rest.

### Fixed

- The `.deb` and the `.rpm` require `systemd-tmpfiles`, which their install runs to make the filter's lock, so
  they install on a system without systemd too, such as a container, where the install failed.
- An id is checked as text even when the envelope refuses a message before the detectors run, so a payload
  sent as an id never comes back in the answer.
- A message a crash left in `incoming/` after it was filed is finished on the next pass, not refused as its own
  duplicate. A message and its signature are removed only together, so a signature is never left behind for
  the next message of its name.
- `--watch` no longer ends when Porelo moves a file on while the archive is read, and ends with 2 when its lock
  file was removed or replaced, before a second instance could file the same messages.
- A lock file removed or replaced while the filter takes it is refused at once, and the filter does not
  start; before, such a lock counted as held, and a second instance could run beside it.
- The filter keeps its mailbox lock while it runs, so a second instance on the same mailbox ends with 2 again.
  Snapshots after 0.5.0 lost the lock right after taking it, and both could file the same messages; no
  release did.
- Names in capitals and digits joined by dashes, such as `A2A-In` or `E2E-Run1`, pass as prose instead of
  being refused as base64.
- A pass started through the Java API checks the directories when nobody did first.
- A code text whose readings report many findings is judged in n log n of them, not n²: a reading's finding is
  matched against those already reported through spans kept sorted, not one by one.
- A review comment whose text is not escaped as SARIF reads a message - a lone backslash, a square bracket or a
  single brace - is refused as `PROFILE/VALUE_MALFORMED`, as review profile 2 asks and Porelo's review refuses
  it.
- The Build runs a signed message, and one signed in the old namespace, through both packages.
- The `Shared rules check` fetches the pinned `shfmt`, which the style check needs for the two scripts in
  every Maven run.

### Security

- The filter is built by GraalVM CE 25.6.5.1, whose Base64 decoder no longer overflows on a malformed string
  (CVE-2026-114938); the filter decodes the text an agent sends. A build on an older JDK stops at its start, and a
  Porelo task on this repository is built from an image with that GraalVM.

## [0.5.0] - 2026-10-17

### Changed

- The filter is `porelo-message-sluice-filter`, published as `org.fuin.porelo` 0.5.0.
  Its packages install it at `/usr/libexec/porelo/`, depend on the package `porelo` and are published to
  `porelo-dist-deb` and `porelo-dist-rpm`; `install-local.sh` puts it in `$XDG_DATA_HOME/porelo/filter/` and
  removes nothing else. A signature beside a message passes only in the namespace `porelo-message`, the one
  Porelo writes.
- Every workflow run is titled by its workflow, branch and commit, and the shared-rules workflow is named
  `Shared rules check`.
- The `Shared rules check` runs once a day, on a pull request and by hand, no longer on every push; the
  documents are checked on the host before every hand-over.
- The build takes `porelo-parent` 0.2.0, and with it `porelo-buildtools` 0.5.0.

## [0.4.1] - 2026-10-08

### Changed

- The documents are checked by the shared `check-citations` and `check-doc-site` of the shared release tool 0.4.1, with
  the tests that read documents, in a `Shared rules` workflow on every push and pull request; the build skips a
  change to documents alone, and its own citation test is gone.
- A release refuses to build when anything it builds or packages with is a snapshot, as `check-releases` of
  the shared release tool 0.4.2 reads it from the effective pom.
- Every module has a `README.md` that links its submodules, and the `Shared rules` workflow holds it with
  `check-readmes` of the shared release tool 0.4.2.
- The build takes the shared parent pom as its parent instead of `org.fuin:pom`, and drops what it gave
  with the same values - the Java release, the plugin and tool versions, the `ci-tools` profile, publishing
  nothing, the NullAway setup of the main compile; the packages are the same, and the tests run on JUnit
  5.14.2, the parent's, instead of 5.12.2.
- The `.rpm` module reads the version back out of the built `.deb` and `.rpm` (`PackageVersionIT`) and fails
  the build when either does not carry the project's version as a package version (a snapshot as
  `~snapshot.<run>`, worked out by the test, not taken from the build), or the `.rpm`'s release is not 1.
- The build takes the shared parent pom 0.1.2, and with it the shared build tools 0.4.3.

## [0.4.0] - 2026-10-05

### Added

- Initial public version.
