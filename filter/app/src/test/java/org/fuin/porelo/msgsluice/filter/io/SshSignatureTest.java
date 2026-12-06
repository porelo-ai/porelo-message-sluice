package org.fuin.porelo.msgsluice.filter.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The one signature Porelo writes, and everything that only looks like it. */
class SshSignatureTest {

    private static byte[] real() throws IOException {
        try (InputStream in =
                SshSignatureTest.class.getResourceAsStream("/signatures/porelo-ed25519.sig")) {
            return in.readAllBytes();
        }
    }

    /**
     * Made by ssh-keygen in the namespace the product had before it was renamed, which nothing
     * writes any more.
     */
    private static byte[] oldNamespace() throws IOException {
        try (InputStream in =
                SshSignatureTest.class.getResourceAsStream(
                        "/signatures/old-namespace-ed25519.sig")) {
            return in.readAllBytes();
        }
    }

    private static byte[] blob(final byte[] armored) {
        final String[] lines = new String(armored, StandardCharsets.US_ASCII).split("\n");
        return Base64.getDecoder()
                .decode(String.join("", Arrays.copyOfRange(lines, 1, lines.length - 1)));
    }

    private static byte[] armor(final byte[] blob) {
        final String b64 = Base64.getEncoder().encodeToString(blob);
        final StringBuilder out = new StringBuilder("-----BEGIN SSH SIGNATURE-----\n");
        for (int i = 0; i < b64.length(); i += 70) {
            out.append(b64, i, Math.min(b64.length(), i + 70)).append('\n');
        }
        return out.append("-----END SSH SIGNATURE-----\n")
                .toString()
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] replace(final byte[] bytes, final String from, final String to) {
        final String s = new String(bytes, StandardCharsets.ISO_8859_1);
        assertThat(s).contains(from);
        return s.replace(from, to).getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void theSignaturePoreloWritesIsOne() throws Exception {
        assertThat(real()).hasSize(310);
        assertThat(SshSignature.isPorelos(real())).isTrue();
        assertThat(SshSignature.isPorelos(armor(blob(real())))).isTrue();
    }

    @Test
    void aSignatureInTheNamespaceBeforeTheRenameIsRefused() throws Exception {
        assertThat(oldNamespace())
                .as("a real signature, of the size ssh-keygen wrote it")
                .hasSize(306);
        assertThat(SshSignature.isPorelos(oldNamespace()))
                .as("signed in the namespace before the rename")
                .isFalse();
    }

    @Test
    void anythingBesideTheArmorIsRefused() throws Exception {
        final String text = new String(real(), StandardCharsets.US_ASCII);

        assertThat(SshSignature.isPorelos((text + "hidden").getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
        assertThat(SshSignature.isPorelos((text + "\n").getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
        assertThat(SshSignature.isPorelos(("x" + text).getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
        assertThat(
                        SshSignature.isPorelos(
                                text.replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
    }

    @Test
    void whatIsNotArmoredOrWrappedAsOpenSshWrapsItIsRefused() throws Exception {
        final String b64 = Base64.getEncoder().encodeToString(blob(real()));

        assertThat(SshSignature.isPorelos(new byte[0])).isFalse();
        assertThat(SshSignature.isPorelos(b64.getBytes(StandardCharsets.US_ASCII))).isFalse();
        assertThat(
                        SshSignature.isPorelos(
                                ("-----BEGIN SSH SIGNATURE-----\n"
                                                + b64
                                                + "\n-----END SSH SIGNATURE-----\n")
                                        .getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
        assertThat(SshSignature.isPorelos("x".repeat(310).getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
    }

    @Test
    void aBlobOtherThanAnEd25519SignatureInPorelosNamespaceIsRefused() throws Exception {
        final byte[] blob = blob(real());

        assertThat(SshSignature.isPorelos(armor(replace(blob, "SSHSIG", "SSHSIH")))).isFalse();
        assertThat(SshSignature.isPorelos(armor(replace(blob, "porelo-message", "porelo-massage"))))
                .isFalse();
        assertThat(SshSignature.isPorelos(armor(replace(blob, "sha512", "sha256")))).isFalse();
        assertThat(SshSignature.isPorelos(armor(replace(blob, "ssh-ed25519", "ssh-ed25518"))))
                .isFalse();
        final byte[] longer = Arrays.copyOf(blob, blob.length + 3);
        assertThat(SshSignature.isPorelos(armor(longer))).isFalse();
        assertThat(SshSignature.isPorelos(armor(Arrays.copyOf(blob, blob.length - 1)))).isFalse();
    }

    @Test
    void nothingFitsInTheSignatureBesideTheKeyAndTheSignature() throws Exception {
        // The harm: a signature is filed beside an accepted message unread by any detector, so a
        // field it carries but does not need would carry a payload past the filter.
        final ByteBuffer in = ByteBuffer.wrap(blob(real()));
        final byte[] magic = new byte[6];
        in.get(magic);
        final int version = in.getInt();
        final byte[] publicKey = string(in);
        final byte[] namespace = string(in);
        final byte[] reserved = string(in);
        final byte[] hash = string(in);
        final byte[] signature = string(in);
        assertThat(
                        SshSignature.isPorelos(
                                armor(
                                        sshsig(
                                                magic, version, publicKey, namespace, reserved,
                                                hash, signature))))
                .as("the real one, taken apart and put together again")
                .isTrue();
        final byte[] payload = "a payload".getBytes(StandardCharsets.US_ASCII);

        assertThat(
                        SshSignature.isPorelos(
                                armor(
                                        sshsig(
                                                magic, 2, publicKey, namespace, reserved, hash,
                                                signature))))
                .as("another version")
                .isFalse();
        assertThat(
                        SshSignature.isPorelos(
                                armor(
                                        sshsig(
                                                magic, version, publicKey, namespace, payload, hash,
                                                signature))))
                .as("something in the reserved string")
                .isFalse();
        assertThat(
                        SshSignature.isPorelos(
                                armor(
                                        sshsig(
                                                magic,
                                                version,
                                                concat(publicKey, payload),
                                                namespace,
                                                reserved,
                                                hash,
                                                signature))))
                .as("something after the key, inside its string")
                .isFalse();
        assertThat(
                        SshSignature.isPorelos(
                                armor(
                                        sshsig(
                                                magic,
                                                version,
                                                publicKey,
                                                namespace,
                                                reserved,
                                                hash,
                                                concat(signature, payload)))))
                .as("something after the signature, inside its string")
                .isFalse();
    }

    // Each test below fails when its one refusal accepts instead: a refusal turned into an
    // acceptance unseen would let a later change file what such a signature carries beside a
    // message, past every detector.

    @Test
    void aSignatureLargerThanTheLimitIsRefused() throws Exception {
        final String text = new String(real(), StandardCharsets.US_ASCII);
        final String line = "A".repeat(70) + "\n";
        final String padded = text.replaceFirst("\n", "\n" + line.repeat(11));
        assertThat(padded.length())
                .as("past the limit by whole base64 lines")
                .isGreaterThan(SshSignature.MAX_BYTES);

        assertThat(SshSignature.isPorelos(padded.getBytes(StandardCharsets.US_ASCII)))
                .as("larger than %d bytes", SshSignature.MAX_BYTES)
                .isFalse();
    }

    @Test
    void anArmorWithoutBase64OrWithoutItsLastNewlineIsRefused() throws Exception {
        final String text = new String(real(), StandardCharsets.US_ASCII);
        final String end = "-----END SSH SIGNATURE-----\n";
        assertThat(text).endsWith("\n" + end);

        assertThat(
                        SshSignature.isPorelos(
                                ("-----BEGIN SSH SIGNATURE-----\n" + end)
                                        .getBytes(StandardCharsets.US_ASCII)))
                .as("nothing between BEGIN and END")
                .isFalse();
        final String unterminated = text.substring(0, text.length() - end.length() - 1) + end;
        assertThat(SshSignature.isPorelos(unterminated.getBytes(StandardCharsets.US_ASCII)))
                .as("the base64 not ending in a newline before END")
                .isFalse();
    }

    @Test
    void base64TheDecoderRefusesIsRefused() throws Exception {
        final String text = new String(real(), StandardCharsets.US_ASCII);
        // '=' passes the line check, which takes the padding character anywhere.
        final String broken = text.replaceFirst("U1NIU0lH", "U1=IU0lH");
        final List<String> lines = broken.lines().toList();
        final String b64 = String.join("", lines.subList(1, lines.size() - 1));
        assertThatThrownBy(() -> Base64.getDecoder().decode(b64))
                .as("the decoder refuses '=' inside the base64")
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(SshSignature.isPorelos(broken.getBytes(StandardCharsets.US_ASCII)))
                .as("base64 the decoder refuses")
                .isFalse();
    }

    @Test
    void base64ThatDoesNotEncodeBackToTheSameTextIsRefused() throws Exception {
        final String text = new String(real(), StandardCharsets.US_ASCII);
        assertThat(text).contains("BQ==\n");
        final String trailingBits = text.replace("BQ==\n", "BR==\n");
        final String noPadding = text.replace("BQ==\n", "BQ\n");

        for (final String other : new String[] {trailingBits, noPadding}) {
            assertThat(blob(other.getBytes(StandardCharsets.US_ASCII)))
                    .as("decodes to the very blob of the real signature")
                    .isEqualTo(blob(real()));
        }
        assertThat(SshSignature.isPorelos(trailingBits.getBytes(StandardCharsets.US_ASCII)))
                .as("unused bits of the last character not zero")
                .isFalse();
        assertThat(SshSignature.isPorelos(noPadding.getBytes(StandardCharsets.US_ASCII)))
                .as("the padding left off")
                .isFalse();
    }

    @Test
    void aBlobShorterThanTheMagicIsRefused() {
        assertThat(SshSignature.isPorelos(armor("SSH".getBytes(StandardCharsets.US_ASCII))))
                .as("three bytes, shorter than SSHSIG")
                .isFalse();
    }

    private static byte[] string(final ByteBuffer in) {
        final byte[] bytes = new byte[in.getInt()];
        in.get(bytes);
        return bytes;
    }

    private static byte[] sshsig(final byte[] magic, final int version, final byte[]... strings) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(magic);
        out.writeBytes(ByteBuffer.allocate(4).putInt(version).array());
        for (final byte[] string : strings) {
            out.writeBytes(ByteBuffer.allocate(4).putInt(string.length).array());
            out.writeBytes(string);
        }
        return out.toByteArray();
    }

    private static byte[] concat(final byte[] a, final byte[] b) {
        final byte[] both = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        return both;
    }
}
