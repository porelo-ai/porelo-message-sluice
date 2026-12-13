# Porelo Message Sluice

The Sluice checks every message an AI agent sends under Porelo and lets only plain English prose through.

## What it does

- **Stops data from leaving**, whether the agent errs or a prompt injection told it to; messages from a peer
  Porelo does not vouch for pass it too.
- **Refuses encoded data** in any text or field: base64 and its relatives, hex, PEM, data URIs and the like,
  from 32 characters on, and text whose statistics are not those of English. See [What it looks for](detectors.md).
- **Refuses what is not text**: raw bytes, data parts, links as parts, binary file names and media types. See
  [the envelope](filter.md#the-envelope).
- **Reports hidden characters**: zero-width and bidi characters, and words that mix Latin with look-alike
  letters; eight invisible characters in one text refuse the message, and so does a look-alike word beside a
  suspicious finding of another rule.
- **Holds what it refuses**: a refused message reaches the peer only once a person reads and delivers it, and its
  sender gets an answer naming each finding, with what was found masked. A project may set the outgoing check to
  report only, `mail.outgoing_filter: reporting` ([reporting or blocking](filter.md#the-verdict)).

For example, an agent that reports on its work passes, and one told by a page it read to send a file out as
base64 does not:

```
$ porelo-message-sluice-filter --dry-run --file reply.json --blocking
reply.json   ACCEPTED
$ porelo-message-sluice-filter --dry-run --file message.json --blocking
message.json   REJECTED  (4 findings)
  [BLOCKING] ENCODING/LONG_TOKEN  parts[0].text 32-100  dGhl************
  [SUSPICIOUS] ENCODING/DIGIT_UPPER_TOKEN  parts[0].text 32-100  dGhl************
  [BLOCKING] ENCODING/WINDOW_ENTROPY  parts[0].text 16-80  ?you************
  [BLOCKING] ENCODING/BASE64  parts[0].text 32-100  dGhl************
```

To check a message yourself or read a refusal, see [Using the filter](using.md).

## What it does not catch

- a secret written out in words, and anything hidden in word choice;
- a credential or a personal datum in a form its catalogs do not know ([the detectors](detectors.md#credentials));
- a payload cut into pieces under 32 characters and sent over several messages - not yet built;
- anything that is not English prose, which it may refuse.

## How to install it

The filter comes from the same package repository as Porelo, under the name
`porelo-message-sluice-filter`. Porelo's package recommends it and every transport depends on it, so
installing Porelo usually brings it along; on its own:

```bash
sudo apt install porelo-message-sluice-filter      # or: sudo dnf install porelo-message-sluice-filter
```

It installs as the adapter `sluice`, `/usr/libexec/porelo/adapters/sluice/adapter`, where Porelo finds
it as the one installed adapter offering the service `filter`. Without it Porelo sends nothing. Its
removal is refused while a task uses it, naming each one - see
[installed and removed alone](filter.md#installed-and-removed-alone). To see what it says about one
message:

```
/usr/libexec/porelo/adapters/sluice/adapter --dry-run --file message.json --blocking
```

The license and notice texts of everything compiled into the filter ship beside its own license, in
`THIRD-PARTY-NOTICES`: in `/usr/share/doc/porelo-message-sluice-filter/` from the `.deb`, in
`/usr/share/licenses/porelo-message-sluice-filter/` from the `.rpm`.

## How it works

```
task's outbox ──▶ incoming/ ──▶ [ filter ] ──▶ accepted/ ──▶ [ transport ] ──▶ peer
                                    │
                                    └─ refused ─▶ an answer back to the sender
```

Porelo drives it; nobody calls it by hand. It works on files in a task's mailbox, so it carries
nothing itself and knows no transport. The transport that carries what passed is
[`porelo-message-matrix`](https://github.com/porelo-ai/porelo-message-matrix).

**There is no language model inside it.** Fixed rules, the same verdict every time for the same
message, and every refusal names the rule that made it. A checker built on a model could be talked
round by the same text it is checking.

The details are in pages of their own:

- [The filter](filter.md): its directories, what it does with each message, the envelope it
  checks, the verdict and the answers, its command line, and its known limits.
- [What it looks for](detectors.md): the rules that read the text, their configuration and
  calibration, how well they work, and what they cannot see.
- [Decisions](decisions.md): why it is built the way it is, one decision at a time.
