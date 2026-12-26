# Building

Nothing here needs a checkout of [Porelo](https://github.com/porelo-ai/porelo). The filter is a
standalone program: it reads files and writes files, and Porelo drives it by placing files where it
reads them.

```
./mvnw -B -s settings.xml verify                                   # the code, unit tests
JAVA_HOME=<graalvm> ./mvnw -B -s settings.xml -Pnative verify      # and the native executable
JAVA_HOME=<graalvm> ./mvnw -B -s settings.xml -Pnative,dist verify # and the packages
```

Java 25. `-s settings.xml` declares the snapshot repository and keeps a developer's own
`~/.m2/settings.xml` out of what the build resolves. The snapshots come from Sonatype unless
`MAVEN_SNAPSHOTS_URL` names a repository, as the workflows do on every forge; that repository is read with
the token in `PORELO_PACKAGES_READ_TOKEN`, which can only read.

**In a Porelo task**, the same check runs without this machine's toolchain: `porelo.yml` names its tools
(the Ubuntu image, the GraalVM, shfmt, the C toolchain and the packaging tools), and a task's image is
built from it. What a task cannot run is GitHub's own: the checkout and cache actions, `jdk --github`,
and publishing, which holds a token no task has.

## The modules

One program, a module with its code and its packages below it:

| Module | Artifact | What it is |
|---|---|---|
| `filter/app/` | `porelo-message-sluice-filter` | the filter's code: decides what may pass, knows no transport |
| `filter/dist-deb/`, `filter/dist-rpm/` | `…-filter-deb`, `…-filter-rpm` | its `.deb` and `.rpm` |

The `dist-*` modules exist only in the `dist` profile. They package a file and build nothing. The
native binary is not a Maven artifact, so they find it by path, `../app/target/<name>`. Their
dependency on `app` only orders the reactor.

## What the build is allowed to bring in

**Jackson is the only library that parses a message**; that is a requirement rather than a preference:
the fewer libraries parse an attacker's text before the rules see it, the smaller the surface. Beside it
run only `porelo-contracts-base` and `porelo-contracts-messaging`, which write the filter's `describe` and
the data of its answers, and JSpecify's annotations, which hold no code. The chi squared test and every
other statistic are written here rather than pulled in.

Test scope is JUnit 5 and AssertJ, as in every other Porelo repository.

## Native executables

**The filter ships as a native executable**, like every other Porelo tool. The profile `native`
needs a GraalVM 25 as `JAVA_HOME`, and writes `filter/app/target/porelo-message-sluice-filter`. It is
**compiled for the baseline of the architecture it is built on**, `-march=x86-64` or `-march=armv8-a`, not for
GraalVM's higher default, because a package saying `amd64` or `arm64` installs on every such CPU - see
[the decision](doc/decisions.md#the-binaries-are-compiled-for-the-baseline-of-their-architecture). `porelo-parent`
names the architecture for the packages and the compiler; on any other the build fails.

**The binary is linked dynamically against glibc and zlib.** What a host needs is the highest
symbol version the binary uses, not the build host's glibc: measured with `readelf`, `GLIBC_2.34` and
`ZLIB_1.2.2`. On arm64 it also names glibc's loader, `ld-linux-aarch64.so.1`, which only the `.rpm` for
`aarch64` requires, since `libc6` holds it for the `.deb`. A fully static binary would need a musl toolchain. Nothing in the
program uses the foreign-function API, so that option stays open.

## Mutation testing

**PIT shows which checks no test holds**, run by hand and in no workflow, with no threshold:

```
./mvnw -B -s settings.xml -Ppit test-compile org.pitest:pitest-maven:mutationCoverage -pl filter/app -am
```

`-Dpit.classes=org.fuin.porelo.msgsluice.filter.detect.*` narrows it to one change's classes, and
`-Dpit.threads=<n>` sets its workers (4 by default). The report is `filter/app/target/pit-reports/index.html`,
with `mutations.xml` beside it. The whole filter takes about 20 minutes on 4 threads. The timeout is 10 s, since a
mutant that only slows a scanning loop must finish and count as surviving, not as timed out by the machine's load. A mutant that only `MainTest`'s test of the inherited environment reaches survives without
being a gap: that test starts the filter in a JVM of its own, which loads the unmutated classes. Run it as a user other than
root, or the tests that check file permissions skip and their mutants survive.

## Packages

**One package per format**: `porelo-message-sluice-filter` installs
`/usr/libexec/porelo/adapters/sluice/adapter`, in the catalog of installed adapters Porelo looks in. Each package also carries its CycloneDX bill of materials and its copyright or licence
file, and depends on `porelo`, `libc6 (>= 2.34)` and `zlib1g (>= 1:1.2.2)`, or on the RPM names
`rpmbuild` would generate for them.

`jdeb` and `de.dentrassi.maven:rpm` run in the profile `dist`, **on `verify`, not `package`**: native-image runs on `package`,
and a packaging plugin there would pack the binary of the build before. Four things hold that:

- **`dist` requires `native` in the same run.** An enforcer rule refuses `-Pdist` alone, so no
  package holds a binary from an earlier build.
- **`LinkageIT`**, run by failsafe after native-image and before the packages are written, holds
  the packages to the binary. The RPM's `requires` are the reference: the binary needs
  exactly the libraries they name, and its highest symbol version of each is exactly the declared
  floor (`sluice.glibc.floor`, `sluice.zlib.floor` and, for aarch64's loader, `sluice.loader.floor` in the root POM) - neither above nor below it.
  The `.deb`'s `Depends` must name the same packages with the same floor properties, and the CPU
  features the binary's start-up check requires must be exactly the baseline its architecture
  promises. Its source, `dist-common/src/test/java`, is compiled into the program's tests in the
  `dist` profile, so it checks the build without becoming part of what ships.
- **`PackageVersionIT`** reads the version, the architecture, the `.rpm`'s requires and the maintainer scripts back out of both
  packages.
- **CI runs the binary unpacked from both formats**, with an empty environment so that no Java is
  involved, against the fixtures, on both architectures (`.github/scripts/packaged-fixtures.sh`). On arm64 it also
  installs both packages and asks the installed filter for `describe`.

**The version**: `0.4.0-SNAPSHOT` becomes `0.4.0~snapshot.<run>`, and a release `0.4.0` is packaged as
it is. `~` sorts below the release in
dpkg and rpm alike, and `-` would sort above it. CI passes its run number. A local build is marked
`0+local.<timestamp>`.

**Publishing happens on a push to `main` and on a tag `v<version>`**, into Porelo's two Artifactory
repositories: `porelo-dist-deb` under `pool/main/p/<package>/`, and `porelo-dist-rpm`. A push to `main`
publishes to the `snapshots` channel, a tag to `releases`. The packages of x86-64 and arm64 are built on a runner
each and published together at one version: the job `publish` needs both builds, and without the packages of either
it uploads nothing. The arm64 job runs on GitHub alone. A tag is refused unless it is `v` plus the
version the commit carries and that version is not a snapshot.

**A published release package is never replaced, and a release whose upload broke off can be finished.**
Before a release's first upload `porelo-release artifactory left` compares each package with the published
file of its name, and only what is missing is uploaded. A published file with other bytes refuses the release,
and so does one whose packages are all published; when none is, `artifactory unreleased` asks each
architecture's index too. The missing packages are uploaded by *Re-run failed jobs* of the same run, which by
GitHub's description hands over the packages the first attempt built. *Re-run all jobs* builds them anew, so
their bytes differ and the release is refused, and a later *Re-run failed jobs* probably gets those new
packages too. GitHub allows a re-run for 30 days, as long as a release's packages are kept as artifacts.

The upload goes over Artifactory's REST interface with `curl` alone, with `JF_URL` as a repository variable
and `JF_ACCESS_TOKEN` as a secret, which reaches `curl` on standard input. The `.deb`'s properties are what put it into the index. Then the step *"The packages are
indexed, not merely stored"* reads the index of each architecture and the RPM one back, anonymously and with `-L`, until they name the
very files just uploaded. Every call goes through `.github/scripts/artifactory.sh`, with a time limit for each
attempt. A 429, a 5xx or a missing answer is tried again; any other refusal ends the step at once. A failure
prints Artifactory's answer: its HTTP status, error and message, the `Retry-After` it gave, or `curl`'s exit
status and reason. The token is left out of every line, and one holding a character an Artifactory token never has
is refused before it reaches `curl`.

**The bill of materials is not made offline.** `cyclonedx-maven-plugin` skips itself in Maven's
offline mode and only warns, and the packaging then fails for the missing file. Build packages
online.

## Installed for real, before a push

The packages are installed on a rented machine before they are pushed, never only unpacked: Porelo's
`porelo-machines acceptance` (profile `ci-tools`) installs Porelo and the candidate packages with the
package manager and runs [`buildtools/acceptance.sh`](buildtools/acceptance.sh) as an unprivileged
user. That script checks what an operator would: the package is registered, the binary sits where
Porelo looks and runs with no Java, and it refuses a payload and passes prose.

## On this machine

`./install-local.sh` after a native build copies the binary to `$XDG_DATA_HOME/porelo/adapters/sluice/adapter`,
where Porelo finds its installed adapters; `--uninstall` removes it again.

**Fixtures** for running the filter against something known are in
[`filter/app/src/test/resources/fixtures/`](filter/app/src/test/resources/fixtures/README.md). A test
keeps every one of them true.
