package org.fuin.porelo.msgsluice.packages;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;

/**
 * The built packages carry the version the build means them to: the {@code .deb}'s {@code Version} and the
 * {@code .rpm}'s version and release, read from the files written, not from the configuration that should have
 * produced them, and held to the project's version as mapped here, not by the build. A plugin that takes its version
 * from a property of the same name somewhere up the parents writes a package the file name does not betray. Read in
 * Java, so the check needs neither {@code dpkg} nor {@code rpm} where it runs. The {@code dist-rpm} module runs it
 * after both packages are written.
 *
 * <p>They name the architecture they were built on, as dpkg and rpm each call it: a package that names another
 * one is refused where the program runs, or installs where it cannot start.
 *
 * <p>They also carry the removal guard: a package whose maintainer scripts or feature lock went missing in the
 * packaging would be removed while a task still uses the filter, and nothing else would notice.
 */
class PackageVersionIT {

    /**
     * The version the packages must carry, worked out here from the project's version and the run rather than taken
     * from the property the packaging uses, so a mistake in that mapping is not the answer it is held to: a snapshot
     * becomes {@code ~snapshot.<run>}, which sorts below the release in dpkg and rpm alike; a release stays as it is.
     */
    private static final String VERSION = System.getProperty("sluice.project.version", "")
            .replaceFirst("-SNAPSHOT$", "~snapshot." + System.getProperty("sluice.snapshot.run", ""));

    private static final Path DEB = Path.of(System.getProperty("sluice.deb", ""));

    private static final Path RPM = Path.of(System.getProperty("sluice.rpm", ""));

    private static final int RPM_NAME = 1000;

    private static final int RPM_VERSION = 1001;

    private static final int RPM_RELEASE = 1002;

    private static final int RPM_ARCH = 1022;

    private static final int RPM_PROVIDENAME = 1047;

    private static final int RPM_REQUIREFLAGS = 1048;

    private static final int RPM_REQUIRENAME = 1049;

    /** rpm's {@code RPMSENSE_SCRIPT_POST}: the need of {@code Requires(post)}, met before {@code %post} runs. */
    private static final int RPM_NEEDED_BY_POST = 1 << 10;

    private static final int RPM_POSTIN = 1024;

    private static final int RPM_PREUN = 1025;

    private static final int RPM_POSTUN = 1026;

    private static final int RPM_POSTINPROG = 1086;

    private static final int RPM_PREUNPROG = 1087;

    private static final int RPM_POSTUNPROG = 1088;

    private static final int RPM_BASENAMES = 1117;

    private static final int RPM_DIRNAMES = 1118;

    /** What dpkg calls the machine Java names so. */
    private static final Map<String, String> DEB_ARCHITECTURE = Map.of("amd64", "amd64", "aarch64", "arm64");

    /** What rpm calls it. */
    private static final Map<String, String> RPM_ARCHITECTURE = Map.of("amd64", "x86_64", "aarch64", "aarch64");

    /** The maintainer scripts and the lock's tmpfiles.d file both packages ship. */
    private static final Path SHARED = Path.of("../../dist-common/package");

    private static final String TMPFILES = "porelo-feature-filter.conf";

    /** What the shared postinst runs to make the lock. */
    private static final String TMPFILES_PROGRAM = "/usr/bin/systemd-tmpfiles";

    /** The name Porelo installs the filter by, whichever package provides it. */
    private static final String FILTER_CAPABILITY = "porelo-message-filter";

    @Test
    void theDebCarriesThePackageVersion() throws IOException {
        assertThat(VERSION).as("the version the build maps the project's to").isNotBlank();
        assertThat(DEB).as("the .deb written").isRegularFile();

        final Map<String, String> control = debControl(Files.readAllBytes(DEB));

        assertThat(control.get("Package")).as("the .deb's Package").isEqualTo("porelo-message-sluice-filter");
        assertThat(control.get("Version")).as("the .deb's Version").isEqualTo(VERSION);
        assertThat(control.get("Provides")).as("the .deb's Provides, the name Porelo installs it by")
                .isEqualTo(FILTER_CAPABILITY);
    }

    @Test
    void theRpmCarriesThePackageVersionAndReleaseOne() throws IOException {
        assertThat(VERSION).as("the version the build maps the project's to").isNotBlank();
        assertThat(RPM).as("the .rpm written").isRegularFile();

        final Map<Integer, String> header = rpmHeader(Files.readAllBytes(RPM));

        assertThat(header.get(RPM_NAME)).as("the .rpm's name").isEqualTo("porelo-message-sluice-filter");
        assertThat(header.get(RPM_VERSION)).as("the .rpm's version").isEqualTo(VERSION);
        assertThat(header.get(RPM_RELEASE)).as("the .rpm's release").isEqualTo("1");
        assertThat(rpmStrings(Files.readAllBytes(RPM), RPM_PROVIDENAME))
                .as("the .rpm's provides, the name Porelo installs it by")
                .contains(FILTER_CAPABILITY);
    }

    @Test
    void bothPackagesNameTheArchitectureTheyWereBuiltOn() throws IOException {
        // From the machine, not from the properties the packaging uses.
        final String machine = System.getProperty("os.arch");
        assertThat(DEB_ARCHITECTURE).as("the architectures packages are built on").containsKey(machine);

        assertThat(debControl(Files.readAllBytes(DEB)).get("Architecture")).as("the .deb's Architecture")
                .isEqualTo(DEB_ARCHITECTURE.get(machine));
        assertThat(rpmStrings(Files.readAllBytes(RPM), RPM_ARCH)).as("the .rpm's architecture")
                .containsExactly(RPM_ARCHITECTURE.get(machine));
    }

    @Test
    void theRpmRequiresPoreloItsScriptsProgramAndTheLibrariesOfItsArchitectureAlone() throws IOException {
        final List<String> expected = new ArrayList<>(List.of("porelo", TMPFILES_PROGRAM,
                "libc.so.6(GLIBC_" + floor("sluice.glibc.floor") + ")(64bit)",
                "libz.so.1(ZLIB_" + floor("sluice.zlib.floor") + ")(64bit)"));
        // No x86-64 host can meet this one, and no aarch64 host starts the binary without it.
        if ("aarch64".equals(System.getProperty("os.arch"))) {
            expected.add("ld-linux-aarch64.so.1(GLIBC_" + floor("sluice.loader.floor") + ")(64bit)");
        }

        assertThat(rpmStrings(Files.readAllBytes(RPM), RPM_REQUIRENAME))
                .filteredOn(r -> !r.startsWith("rpmlib(") && !r.equals("/bin/sh"))
                .as("the .rpm's requires, without rpm's own and the scriptlets' shell")
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void bothPackagesBringWhatTheirPostinstRunsBeforeItRuns() throws IOException {
        final byte[] rpm = Files.readAllBytes(RPM);
        final int need = rpmStrings(rpm, RPM_REQUIRENAME).indexOf(TMPFILES_PROGRAM);
        assertThat(need).as("the .rpm requires %s", TMPFILES_PROGRAM).isNotNegative();
        assertThat(rpmInts(rpm, RPM_REQUIREFLAGS).get(need) & RPM_NEEDED_BY_POST).as("before its %post runs")
                .isEqualTo(RPM_NEEDED_BY_POST);

        // dpkg configures a package only once its Depends are configured.
        assertThat(debControl(Files.readAllBytes(DEB)).get("Depends").split(", ")).as("the .deb's Depends")
                .contains("systemd | systemd-standalone-tmpfiles");
    }

    @Test
    void theDebRunsTheSharedMaintainerScriptsAndShipsTheLock() throws IOException {
        final byte[] deb = Files.readAllBytes(DEB);

        for (final String script : List.of("prerm", "postinst", "postrm")) {
            final TarFile file = tarFile(new GZIPInputStream(debMember(deb, "control.tar.gz")), script);
            assertThat(file.content()).as("the .deb's " + script + " is the shared one")
                    .isEqualTo(Files.readString(SHARED.resolve(script), StandardCharsets.UTF_8));
            assertThat(file.mode() & 0777).as("the .deb's " + script + " is executable").isEqualTo(0755);
        }
        final TarFile lock = tarFile(new GZIPInputStream(debMember(deb, "data.tar.gz")),
                "usr/lib/tmpfiles.d/" + TMPFILES);
        assertThat(lock.content()).as("the .deb's tmpfiles.d file for the filter's lock")
                .isEqualTo(Files.readString(SHARED.resolve(TMPFILES), StandardCharsets.UTF_8));
    }

    @Test
    void theRpmRunsTheSharedScriptletsAndShipsTheLock() throws IOException {
        final byte[] rpm = Files.readAllBytes(RPM);

        assertThat(scriptlet(rpm, RPM_PREUN)).as("the .rpm's %preun is the shared prerm")
                .containsExactly(shared("prerm"));
        assertThat(scriptlet(rpm, RPM_POSTIN)).as("the .rpm's %post is the shared postinst")
                .containsExactly(shared("postinst"));
        assertThat(scriptlet(rpm, RPM_POSTUN)).as("the .rpm's %postun is the shared postrm")
                .containsExactly(shared("postrm"));
        for (final int prog : new int[] {RPM_PREUNPROG, RPM_POSTINPROG, RPM_POSTUNPROG}) {
            assertThat(rpmStrings(rpm, prog)).as("each scriptlet runs in /bin/sh").containsExactly("/bin/sh");
        }
        final List<String> names = rpmStrings(rpm, RPM_BASENAMES);
        assertThat(names).as("the .rpm ships the lock's tmpfiles.d file").contains(TMPFILES);
        assertThat(rpmStrings(rpm, RPM_DIRNAMES)).as("in /usr/lib/tmpfiles.d").contains("/usr/lib/tmpfiles.d/");
    }

    private static String floor(final String property) {
        final String value = System.getProperty(property, "");
        assertThat(value).as("the floor %s", property).matches("[0-9]+(\\.[0-9]+)+");
        return value;
    }

    /** A scriptlet as the .rpm stores it, which may end in a line break the file does not. */
    private static List<String> scriptlet(final byte[] rpm, final int tag) {
        return rpmStrings(rpm, tag).stream().map(String::strip).toList();
    }

    private static String shared(final String script) throws IOException {
        return Files.readString(SHARED.resolve(script), StandardCharsets.UTF_8).strip();
    }

    /** One member of the .deb's ar archive. */
    private static InputStream debMember(final byte[] deb, final String wanted) {
        assertThat(new String(deb, 0, 8, StandardCharsets.US_ASCII)).as("the .deb's ar magic").isEqualTo("!<arch>\n");
        int at = 8;
        while (at + 60 <= deb.length) {
            final String name = new String(deb, at, 16, StandardCharsets.US_ASCII).trim();
            final int size = Integer.parseInt(new String(deb, at + 48, 10, StandardCharsets.US_ASCII).trim());
            final int data = at + 60;
            if (name.startsWith(wanted)) {
                return new ByteArrayInputStream(deb, data, size);
            }
            at = data + size + (size % 2);
        }
        throw new AssertionError("the .deb holds no " + wanted);
    }

    private record TarFile(String content, int mode) {}

    private static TarFile tarFile(final InputStream tar, final String wanted) throws IOException {
        final byte[] block = new byte[512];
        while (tar.readNBytes(block, 0, 512) == 512 && block[0] != 0) {
            final String name = new String(block, 0, 100, StandardCharsets.US_ASCII).replace("\0", "").trim();
            final int mode = Integer.parseInt(new String(block, 100, 8, StandardCharsets.US_ASCII)
                    .replace("\0", "").trim(), 8);
            final long size = Long.parseLong(new String(block, 124, 12, StandardCharsets.US_ASCII)
                    .replace("\0", "").trim(), 8);
            final byte[] content = tar.readNBytes((int) size);
            tar.skipNBytes((512 - size % 512) % 512);
            if (name.equals(wanted) || name.equals("./" + wanted)) {
                return new TarFile(new String(content, StandardCharsets.UTF_8), mode);
            }
        }
        throw new AssertionError("the archive holds no " + wanted);
    }

    /** The fields of the control file in a .deb: an ar archive whose control.tar.gz holds ./control. */
    private static Map<String, String> debControl(final byte[] deb) throws IOException {
        return fields(tarFile(new GZIPInputStream(debMember(deb, "control.tar.gz")), "control").content());
    }

    private static Map<String, String> fields(final String control) {
        final Map<String, String> fields = new HashMap<>();
        for (final String line : control.split("\n")) {
            final int colon = line.indexOf(':');
            if (colon > 0 && !line.startsWith(" ")) {
                fields.put(line.substring(0, colon), line.substring(colon + 1).trim());
            }
        }
        return fields;
    }

    /** The name, version and release of an .rpm. */
    private static Map<Integer, String> rpmHeader(final byte[] rpm) {
        final Map<Integer, String> strings = new HashMap<>();
        for (final int tag : new int[] {RPM_NAME, RPM_VERSION, RPM_RELEASE}) {
            final List<String> values = rpmStrings(rpm, tag);
            if (!values.isEmpty()) {
                strings.put(tag, values.get(0));
            }
        }
        return strings;
    }

    /**
     * The values of one string or string-array tag of an .rpm's main header: after the 96-byte lead comes the
     * signature header, padded to eight bytes, then the header; each is magic, an index of (tag, type, offset, count)
     * and a store.
     */
    private static List<String> rpmStrings(final byte[] rpm, final int wanted) {
        final ByteBuffer buffer = ByteBuffer.wrap(rpm);
        assertThat(buffer.getInt(0)).as("the .rpm's lead magic").isEqualTo(0xedabeedb);
        final int signatureEnd = headerEnd(buffer, 96);
        final int header = signatureEnd + (8 - signatureEnd % 8) % 8;
        assertThat(buffer.getInt(header) >>> 8).as("the .rpm's header magic").isEqualTo(0x8eade8);
        final int entries = buffer.getInt(header + 8);
        final int store = header + 16 + entries * 16;
        final List<String> strings = new ArrayList<>();
        for (int i = 0; i < entries; i++) {
            final int entry = header + 16 + i * 16;
            final int tag = buffer.getInt(entry);
            final int type = buffer.getInt(entry + 4);
            final int count = type == 6 ? 1 : buffer.getInt(entry + 12);
            if (tag == wanted && (type == 6 || type == 8)) {
                int at = store + buffer.getInt(entry + 8);
                for (int n = 0; n < count; n++) {
                    int end = at;
                    while (rpm[end] != 0) {
                        end++;
                    }
                    strings.add(new String(rpm, at, end - at, StandardCharsets.UTF_8));
                    at = end + 1;
                }
            }
        }
        return strings;
    }

    /** The values of one 32-bit integer tag of an .rpm's main header, found as {@link #rpmStrings} finds a string. */
    private static List<Integer> rpmInts(final byte[] rpm, final int wanted) {
        final ByteBuffer buffer = ByteBuffer.wrap(rpm);
        final int signatureEnd = headerEnd(buffer, 96);
        final int header = signatureEnd + (8 - signatureEnd % 8) % 8;
        final int entries = buffer.getInt(header + 8);
        final int store = header + 16 + entries * 16;
        final List<Integer> values = new ArrayList<>();
        for (int i = 0; i < entries; i++) {
            final int entry = header + 16 + i * 16;
            if (buffer.getInt(entry) == wanted && buffer.getInt(entry + 4) == 4) {
                for (int n = 0; n < buffer.getInt(entry + 12); n++) {
                    values.add(buffer.getInt(store + buffer.getInt(entry + 8) + n * 4));
                }
            }
        }
        return values;
    }

    private static int headerEnd(final ByteBuffer buffer, final int start) {
        assertThat(buffer.getInt(start) >>> 8).as("the .rpm's signature magic").isEqualTo(0x8eade8);
        return start + 16 + buffer.getInt(start + 8) * 16 + buffer.getInt(start + 12);
    }

}
