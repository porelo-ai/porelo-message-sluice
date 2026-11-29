# porelo-message-sluice

<img src="doc/images/crazy-chicken.svg" width="350" alt="Crazy chicken - just hatched">

> **Crazy chicken - just hatched.** Interfaces, formats and even the purpose may change any day. Use it only to try ideas, never to build on.

The Sluice checks every message an AI agent sends under Porelo and lets only plain English prose through.

- **Stops data from leaving**: an encoded payload, a file in a message part, a link or data part where text
  belongs, whether the agent errs or a prompt injection told it to.
- **Checks incoming messages too**, from a peer Porelo does not vouch for.
- **Holds what it refuses** and answers with each finding, what was found masked:

```
$ porelo-message-sluice-filter --dry-run --file message.json --blocking
message.json   REJECTED  (4 findings)
  [BLOCKING] ENCODING/LONG_TOKEN  parts[0].text 32-100  dGhl************
  [SUSPICIOUS] ENCODING/DIGIT_UPPER_TOKEN  parts[0].text 32-100  dGhl************
  [BLOCKING] ENCODING/WINDOW_ENTROPY  parts[0].text 16-80  ?you************
  [BLOCKING] ENCODING/BASE64  parts[0].text 32-100  dGhl************
```

**The documentation:** <https://porelo-ai.github.io/sluice/> - what it refuses and what it does not
catch, where it sits, how it reads a message, and why it is built that way.

## Install

From the same package repository as Porelo, whose package recommends it; every transport depends on it:

```
sudo apt install porelo-message-sluice-filter      # or: sudo dnf install porelo-message-sluice-filter
```

## How it is built

**There is no language model inside it.** Fixed rules, the same verdict every time for the same
message, and every refusal names the rule that made it. A checker built on a model could be talked
round by the same text it is checking.

### Modules

[`filter`](filter/README.md) - the filter's code and its packages, the only module here. It is not
a transport: what carries a message that passed lives in a repository of its own, such as
`porelo-message-matrix`.

### Build

```
./mvnw -B -s settings.xml verify                                   # the code and its tests
JAVA_HOME=<graalvm> ./mvnw -B -s settings.xml -Pnative,dist verify # native executable and packages
```

Java 25. More in [`build.md`](https://github.com/porelo-ai/porelo-message-sluice/blob/main/build.md).
How to change it is in [`CONTRIBUTING.md`](CONTRIBUTING.md), and how to report a vulnerability in
[`SECURITY.md`](SECURITY.md).

## License

GPL-3.0-or-later, as the rest of Porelo.
