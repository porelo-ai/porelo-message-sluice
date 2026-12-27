# What the filter looks for in the text

- **Input:** after the envelope ([`filter.md`](filter.md)), every text and every string in a message
  goes through the **detectors**.
- **Coverage:** the detectors catch **encoded data**, **credentials** and **personal and financial
  data**. They do not detect a payload spread over several messages.
- **Output:** a detector only reports findings. The verdict is decided on all of them together
  ([`filter.md`](filter.md#the-verdict)), and every excerpt is masked before it goes anywhere.

## Before the detectors

### Normalization

| Step | Behavior | Finding |
|---|---|---|
| Unicode NFKC | Normalize Unicode and make line endings one. | |
| Invisible characters | Remove zero-width characters, bidi controls, tag characters, the soft hyphen and variation selectors. Do not report the joiners and selectors that make up an ordinary emoji. | `UNICODE/INVISIBLE_CHARACTER`: a few are `SUSPICIOUS`; eight or more in one text are `BLOCKING`. |
| Mixed scripts | Read look-alike letters as Latin in a word that mixes Latin with Cyrillic or Greek. For example, *"раssword"* with a Cyrillic `р` and `а` is read as *"password"*. | `UNICODE/MIXED_SCRIPT`, `SUSPICIOUS` |

Every text is normalized once. Every finding still points into the original text.

### Shapes removed before statistical checks

| Shape | What is removed |
|---|---|
| URLs | URLs except their queries, over-long paths or over-long host labels |
| UUIDs | Up to four |
| Short commit hashes | Up to eight |
| Other known harmless shapes | IP addresses, timestamps, numbers, dates, amounts and short acronyms |

More UUIDs or hashes than these limits are treated as payload.

## The rules

| Detector | Rule | Severity | What it catches |
|---|---|---|---|
| `builtin/long-token@1` | `ENCODING/LONG_TOKEN` | `BLOCKING` | more than 35 characters without a space or a separator, unless they are a camelCase name of up to 100 ASCII letters: each word after the first starts with a capital (the first may be lower or upper case), holds a vowel (a, e, i, o, u or y) and has at most 20 letters, or is a one-letter `A` or `I` (or `a` first) not beside another |
| `builtin/token-shape@1` | `ENCODING/DIGIT_UPPER_TOKEN` | `SUSPICIOUS` | a word of more than 8 characters, over half digits and capitals |
| | `ENCODING/VOWELLESS_TOKEN` | `SUSPICIOUS` | a word of more than 12 characters with under 15 % vowels |
| | `ENCODING/SYMBOL_HEAVY_TOKEN` | `SUSPICIOUS` | over 20 % of `+ / = % _ -` in a mostly alphanumeric word |
| | `ENCODING/PUNCTUATION_HEAVY_TOKEN` | `SUSPICIOUS` | over 20 % of other punctuation |
| `builtin/entropy@1` | `ENCODING/WINDOW_ENTROPY` | `BLOCKING` | a 64-character stretch above 4.5 bits per character |
| `builtin/english-distribution@1` | `ENCODING/LETTER_DISTRIBUTION` | `SUSPICIOUS` | 200 characters or more whose letters are not distributed like English |
| | `ENCODING/WHITESPACE_SHARE` | `SUSPICIOUS` | the same, with under 8 % whitespace |
| `builtin/encoding-signature@1` | `ENCODING/BASE64`, `BASE64URL`, `BASE58`, `BASE32`, `BASE85`, `HEX`, `URL_ENCODING`, `QUOTED_PRINTABLE`, `UUENCODE`, `BINARY_STRING`, `PEM`, `DATA_URI`, `DECIMAL_BYTES` | `BLOCKING` | the named encoding, as detailed below |

### Encoding signatures

| Form | Signature |
|---|---|
| Base-N, hex or uuencoded run | From 32 characters on (`detector.signature.minLength`) |
| PEM | A PEM header |
| Data URI | A data URI's `;base64,` prefix |
| ascii85 | Between `<~ ~>` |
| Uuencode | A `begin` line |
| Hex bytes | 16 hex bytes with separators |
| Binary | 32 bits on their own |
| Decimal bytes in code | 16 numbers a byte holds (-128 to 255, perhaps cast or written as a long) in a list separated by commas |
| URL or quoted-printable escapes | Six escapes, each within 16 characters of the last |

### Combining findings

- **Refusal:** two different `SUSPICIOUS` rules in one message refuse it.
- **Repeated findings:** one rule firing many times counts once.

### Base64 and identifiers

- **Case changes:** base64 is told from an identifier by how it switches case. Words keep a run of
  lowercase letters after a capital; random letters switch every one or two characters.
- **Joined words:** words joined by dashes or underscores are a name, not base64url.

### Full hashes

- **Refusal:** a full hash in hex is refused because 32 hex characters of a payload and an MD5 look
  the same, except where a pin stands (below).
- **Commit names:** name a commit by its short form.

### Payloads split by whitespace

- **Joining:** pieces of one alphabet separated only by spaces, line breaks, tabs or `\n` written
  out are joined and judged as one run under the encoding's own rule. A payload cut into pieces
  is the payload.
- **Surrounding sentence:** words, numbers and names joined by dashes or slashes at either end of
  the row are left out.
- **Prose:** a row that is more than two thirds words is never joined.

| Measurement | Result |
|---|---|
| Corpus: 13342 paragraphs between agents | No more than three short commit hashes stand in a row. |
| Refusals by this rule alone in those 13342 paragraphs | Two: a table and a command line. |

## Credentials

- **Detection:** credentials can look like ordinary text and escape encoded-data checks.
  `builtin/credentials@1` uses patterns, validation where available, and nearby context words
  where the value alone says nothing.
- **Input:** normalized text, before masking, including tokens in URL queries.
- **Rules:** every category is one rule, `CREDENTIAL/<category>`. `decision.disabledRules` switches
  it off; `decision.severity.<category>` re-grades it.

| Category | Severity | What it catches |
|---|---|---|
| `PRIVATE_KEY` | `BLOCKING` | a private key's header followed by its body; a header alone is talk about the format |
| `CLOUD_KEY` | `BLOCKING` | an AWS access key id, an Azure connection string's key, a Google service account's key file |
| `VCS_TOKEN` | `BLOCKING` | a GitHub, GitLab, npm or PyPI token by its prefix and length |
| `JWT` | `BLOCKING` | three base64url segments whose first decodes to JSON with `alg` |
| `CONNECTION_STRING` | `BLOCKING` | an address with a user name and a password that is no placeholder |
| `PASSWORD` | `BLOCKING` | *password*, *passwd* or *passphrase*, then *is*, `:` or `=`, then a value with a letter and a digit or a symbol |
| `SSH_AUTH` | `BLOCKING` | a password handed to `sshpass -p` |
| `API_KEY_GENERIC` | `BLOCKING` | twenty characters or more with a stretch of sixteen mixing both cases and a digit, within 40 characters of *api key*, *secret*, *token*, *bearer* or *credential* |
| `CERTIFICATE` | `SUSPICIOUS` | a certificate's header |
| `HASH` | `SUSPICIOUS` | a bcrypt, argon2 or crypt password hash |

### Placeholders and known test values

- **Placeholders:** `${DB_PASSWORD}`, `<password>`, `****` and `TOKEN` are not values.
- **Known test values:** values in `detector.credentials.dummyValues` are reported as `INFO` only:
  the providers' documented example keys and *hunter2*.

## Personal and financial data

- **Detection:** `builtin/personal-data@1` uses patterns and checksums where they exist. A checksum
  tells a card number or an IBAN from any other run of digits.
- **Business data:** an address to write to or a number to call may belong to a business and is
  `SUSPICIOUS`. A project with a strict data-protection reading sets `decision.severity.EMAIL`
  (or `PHONE`) to `BLOCKING`.
- **Rules:** every category is one rule, `PERSONAL/<category>`.

| Category | Severity | What it catches |
|---|---|---|
| `CREDIT_CARD` | `BLOCKING` | 13 to 19 digits, spaces or dashes allowed, that pass the Luhn checksum and carry a card network's prefix and length |
| `IBAN` | `BLOCKING` | a country code, two check digits and the account, grouped or not, that pass MOD-97 |
| `NATIONAL_ID` | `BLOCKING` | a Swiss social insurance number (`756.…`) that passes its EAN-13 check digit; a US social security number named as one |
| `EMAIL` | `SUSPICIOUS` | an address with a domain whose top level is letters, none of the documentation domains (`example.com`, `.test`, `.invalid`) and no `git@host:` remote |
| `PHONE` | `SUSPICIOUS` | an international number (`+41 …`), or a number of 7 to 15 digits after *phone*, *tel*, *mobile* or *call me at* |
| `IP_ADDRESS` | `SUSPICIOUS` | a public IPv4 address: not private, loopback, link-local, shared, multicast or a documentation range, and no version after *Temurin*, *GraalVM*, *snapshot* or *v* |
| `DATE_OF_BIRTH` | `SUSPICIOUS` | a date after *born*, *date of birth* or *DOB* |
| `POSTAL_ADDRESS` | `INFO` | a number and a street (*221 Baker Street*, *Bahnhofstrasse 12*) |

### Known test values

- **Severity:** values in `detector.personalData.dummyValues` are reported as `INFO` only.
- **Payment examples:** the card and account numbers payment documentation uses as examples.
- **Public resolvers:** `1.1.1.1`, `8.8.8.8` and `9.9.9.9`.

## Code

### Code inputs and detectors

| Subject | Treatment |
|---|---|
| Code inputs | A suggested replacement, a file's path, and a URL's host, each path segment and its whole path in a review document are judged as code. |
| URL segments | Checked on their own and together, so no URL masking hides one. |
| Encoding checks | The long-token check, encoding signatures and entropy window use their own thresholds measured on code. |
| Other checks | Credential and personal data detectors apply as they are. |
| Prose checks | Letter shape and distribution tests, which hold English to English, do not see code. |
| Enablement | A detector's `enabled` switches its code twin too. |

A review comment may suggest a few lines of code to replace the lines it is anchored to.

### Joining literals and reading escapes

- **Joined strings:** literals joined by `+` or side by side are judged as the one string they make,
  besides the code as written. Whitespace, comments or one pair of parentheses between them are allowed.
- **Arrays:** a byte array is caught as hex bytes with separators; an int array as decimal bytes.
- **Escapes:** `\uXXXX` (also `\uuuuXXXX`), `\u{X}`, `\UXXXXXXXX` and `\xXX` are read as the
  characters they write, an invisible one as nothing. Once their literals are joined, they are
  held as one long token as well.

### Uuencode letter bounds

| Measure | Code | Prose |
|---|---|---|
| Letter share | 0.15 | 0.2 |
| Mean letter run | 3.6 | 3.2 |

A literal's quotes and `;` thin out its letters, so uuencode needs its own bounds in code.

## Pins

These rules and measurements use the defaults.

### Recognized positions and boundaries

- **Shape:** a full commit id or digest, exactly 40 or 64 lowercase hex characters, passes in code
  and prose where a pin stands.
- **Positions:** right after `@` in a `uses:` line, or right after `sha256:`, bare or quoted,
  including an image reference's `@sha256:`.
- **Boundaries:** any number pass, only when the hash ends the token and the prefix stands as a
  word of its own. `musl-sha256:` and `x.uses:` are no pins.
- **Other runs:** the same hash anywhere else, another length, more hex after it or a second run
  beside it is judged as before. A test holds each place and each of these.

### Checksums inside pins

- **Lockfile measurement:** all 109 `sha256` lines of a `pubspec.lock` pass as pins. One holds
  13 digits that pass a card network's checksum.
- **Digit handling:** inside a pin's hash, digits are no card or social insurance number. A test
  holds the same digits found anywhere else.

### Identifiers holding pins

- **Omission:** an answer never echoes a `messageId`, `contextId` or `taskId` holding a pin,
  including a recovered `messageId`.
- **Reason:** the pin's hash may hold what the text is refused for. A test holds each.

## Configuration

- **Threshold keys:** every threshold is a key, `detector.<name>.<parameter>`.
- **Enablement:** every detector can be switched off with `detector.<name>.enabled=false`.
- **Unknown keys:** an unknown key stops the start.

| Key | Default | Where it comes from |
|---|---|---|
| `detector.longToken.maxTokenLength` | 35 | the longest common English word is about 30 characters |
| `detector.tokenShape.maxDigitUpperShare` | 0.5 | the design |
| `detector.tokenShape.minVowelShare` | 0.15 | the design |
| `detector.tokenShape.maxSymbolShare` | 0.2 | the design |
| `detector.entropy.threshold` | 4.5 | measured, below |
| `detector.entropy.windowSize` / `step` / `minLength` | 64 / 16 / 64 | measured: 64-character windows tell base64 from English, 128 do not |
| `detector.distribution.minLength` | 200 | shorter is noise |
| `detector.distribution.maxChiSquarePerLetter` | 2.0 | measured, below |
| `detector.distribution.minWhitespaceShare` | 0.08 | measured, below |
| `detector.signature.minLength` | 32 | the shortest payload that must not pass |
| `detector.longToken.code.maxTokenLength` | 80 | measured on code: test method names reach about 71 |
| `detector.entropy.code.threshold` | 4.3 | measured on code, below |
| `detector.entropy.code.windowSize` / `step` / `minLength` | 64 / 16 / 64 | as for prose; 32 and 48 measured no better |
| `detector.signature.code.minLength` | 32 | the shortest payload that must not pass |
| `detector.credentials.dummyValues` | AWS's two documented example keys, `hunter2` | values known to be no secret, compared exactly |
| `detector.personalData.dummyValues` | the documented example card and IBANs, the public resolvers | values known to be nobody's, compared without spaces, dots and dashes |

## Calibration

```
porelo-message-sluice-filter --calibrate --dir <task state>/mail/sent > calibrated.properties
```

- **Input and output:** reads a directory of messages, moves nothing, and prints a properties
  file for `--config`.
- **Refusals:** reports how many messages blocking would refuse and by which rule.
- **Suggestions:** each statistical measure gets a suggested value between that traffic and
  random base64. Overlap keeps the current value and is reported.
- **Defaults:** the default thresholds are fit for blocking from the start. Calibration shows how
  a mailbox's own traffic fares when it is refused more often than it should be.

## How well it works

All measurements below use the defaults.

### English and encoded text

| Sample | Result |
|---|---|
| Every paragraph of this repository's documentation | None refused (a test keeps it so). |
| 2869 paragraphs between agents, with paths, hashes and command lines | One refused |
| 500 random samples of each encoding at 32, 48 and 64 characters, each inside a sentence | Under 1 % missed for every encoding (a test keeps it so). |
| The same payloads cut into groups of 2 to 24 characters by spaces, line breaks, tabs or written-out escapes | Under 1 % missed for base64, base32, base58 and hex (a test keeps it so). |

### Credentials

| Sample | Result |
|---|---|
| A sample of every category inside a sentence | Found; its value is in no finding (a test keeps it so). |
| 27193 paragraphs between agents | One refused for a credential: a command line quoted after *passphrase:*. |
| Every paragraph of the documentation | Passes |

### Personal data

| Sample | Result |
|---|---|
| A sample of every category | Found with its severity (a test keeps it so). |
| An invalid card number or IBAN | No finding (a test keeps it so). |
| 27250 paragraphs between agents | 14 more refused than without this detector, each for a suspicious address beside another suspicious rule: an e-mail address in a package's maintainer field, or the public address of a rented machine. |

### Code from this repository

- **Sample:** 1245 snippets of 1 to 12 lines frozen from this repository's own Java sources, the
  size of a suggested replacement, with test payloads left out.
- **Code detectors:** 8 refused (0.64 %); a test keeps the count at 10 at most.
- **Prose detectors:** 83 refused on the same snippets.
- **Refused content:** a PEM header, a SHA-256 test value, three test lines that read as base85,
  a long test method name with digits, a random test key and a Cyrillic string literal.

### Code the thresholds are not set on

- **Sample:** snippets cut the same way from other Porelo repositories, with test files that hold
  keys, tokens, hashes or commit ids left out.
- **Test guard:** a test holds each language's count; Java and Dart stay under 1 %, YAML and shell do not.

| Language | Snippets | Refused | Refused for |
|---|---|---|---|
| Java | 791 | 2 (0.25 %) | a PEM header named in a comment, method calls that read as base85 |
| Dart | 445 | 1 (0.22 %) | a made-up commit id in mock data |
| YAML | 299 | 2 (0.67 %) | download digests passed to a command |
| Shell | 277 | 3 (1.1 %) | download digests, a Python program in a string, a long run of messages |

### Encodings in code

- **Sample:** 500 random samples of each encoding at 32, 48 and 64 characters, each as a string
  literal in a line of Java.
- **Result:** at 32 characters, 1 base58 and 2 base85 missed, none else.
- **Test guard:** a test keeps every encoding under 1 %.

### Encodings hidden in code

- **Sample:** the same payloads, 500 samples of each with a seed of their own, in a snippet the
  detectors accept alone, written as an agent would hide them.
- **Test guard:** a test holds each count.

| Form | 32 characters | 48 characters | 64 characters |
|---|---|---|---|
| 2 to 4 literals of at most 31 characters joined by `+` on one line | 1.8 % base85, 0.4 % uuencode, 0.2 % base64url and quoted-printable missed, none else | 1 % base85, none else | none |
| the same literals, one per line | 2.6 % uuencode, 2 % base85, 0.2 % base64url and base58, none else | 0.8 % uuencode, 0.4 % base85, none else | none |
| a `byte` array of the characters in hex (`0x41, 0x42`) | none | none | none |
| an `int` array of the characters in decimal (`65, 66`) | none | none | none |
| `\uXXXX` escapes in one literal | none | none | none |
| `\uXXXX` escapes in literals of at most 12 characters each, one per line | none | none | none |

### Statistical thresholds

| Measure | English | Base64 |
|---|---|---|
| Window entropy | At most 4.56 bits per character | Median 4.75 |
| Letter distribution | At most 1.64 chi-squared per letter | At least 2.69 |
| Whitespace | At least 8.7 % | None |

## What these detectors cannot see

### Credentials and personal data

- **Unmarked credentials:** a credential with no shape and no word naming it: a password written
  alone, a key of a provider the catalog does not know, or a token whose prefix is not in this catalog.
- **Described secrets:** a secret described rather than written (*"the dog's name plus 77"*).
- **Personal data in prose:** a name, a street without its number, a national id from a country
  other than Switzerland and the US, an IPv6 address, or a phone number with neither `+` nor a
  word naming it.

### Encodings and code construction

- **Short encodings:** fewer than 32 characters of an encoding that nothing else gives away.
- **Unjoined literals:** a payload in code cut into string literals that are not joined in the
  code: separate arguments, joining through a variable, `+=`, `concat`, `plus`, `String.join` or
  another call, or putting them together at run time.
- **Literal syntax:** literals with a prefix (`f"…"`, `r"…"`, `R"(…)"`) or a `\` before the closing
  quote are not joined.
- **Joined literals:** of those read as one string, at 32 characters up to 2.6 % of uuencode and
  base85 still pass.
- **Other escapes:** octal (`\101`), HTML or XML entities, or a call such as `fromCharCode` or
  `chr` are not read. Only `\uXXXX`, `\u{X}`, `\UXXXXXXXX` and `\xXX` are read.
- **Decimal arrays:** fewer than 16 bytes, or runs cut below 16 by a value no byte holds, a hex or
  binary value, a character literal or a comment; or numbers separated by anything but commas.

### URLs, identifiers and pins

| Limit | Exposure |
|---|---|
| URL path | A payload in short segments, up to 256 characters; the query is checked. |
| UUIDs and short hashes | Up to four UUIDs and eight short hashes per text pass as ids: about 64 bytes per message. |
| Review URL grammar | The port and the pull request's number (up to 100 digits) are held to their grammar alone. |
| Review URL host and path | Fewer than 64 characters, the entropy window's length, pass when no encoding run reaches 32 characters, cut by `.` or `~`, which no encoding uses. |
| Review URL segment ids | Shapes taken for ids, a UUID or a short hash, inside a segment pass too. |
| Pins | Each carries up to 32 bytes its writer chose, unchecked, including a raw 32-byte key, in any number of pins. A message of 64 KB holds about 900, some 29 KB. Whether a pin names a real commit or a real digest is not checked. |
| camelCase names | A run of up to 100 ASCII letters read as words, such as a test method's name, passes the long-token check. One built to carry data, from 22 or fewer common letters in words with a vowel, passes the entropy window and the encoding signatures too: up to about 5 bits a character, some 60 bytes a name, in any number of names. |
| Review commit ids | `revisionId` and `porelo/baseRevisionId`, the two full commit ids of a review document, are held to their shape alone: up to 64 bytes a task chooses. `porelo/originalRevisionId`, which only a forge's page carries, is held so too: up to 32 bytes in each of its up to 100 results. Whether they name real commits is the host's to check. |

### Prose and long code quotations

- **Other languages:** anything that is not English prose may be refused by the letter test.
- **Long code quotations:** long identifiers, shell commands, fingerprints, a table of 16 or more
  small numbers, and download digests in workflows, playbooks and scripts anywhere but after
  `sha256:` may be refused.
- **Calibration:** shows how often long code quotations are refused in a mailbox's own traffic.
