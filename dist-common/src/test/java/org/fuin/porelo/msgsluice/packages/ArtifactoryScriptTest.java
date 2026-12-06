package org.fuin.porelo.msgsluice.packages;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The workflow's Artifactory script, run in bash against a local https stub: a refusal ends the
 * call at once with the service's answer, an outage is tried again, and the token never shows. The
 * script's pauses are replaced after it is sourced, so a run takes seconds.
 */
class ArtifactoryScriptTest {

    private static final Path SCRIPT = Path.of("../../.github/scripts/artifactory.sh");

    private static final String TOKEN = "marker-token-0001";

    @TempDir Path tmp;

    private HttpsServer server;

    private final Map<String, Deque<Answer>> answers = new ConcurrentHashMap<>();

    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();

    /** Every call's method and Authorization header, "-" for none, in order. */
    private final List<String> authorizations = new CopyOnWriteArrayList<>();

    private Path caBundle;

    /**
     * One answer the stub gives, in turn.
     *
     * @param header a header to send, "Name: value", or empty
     * @param truncated whether the body ends before the length the answer announced
     */
    private record Answer(int status, String body, String header, boolean truncated) {}

    @BeforeEach
    void startTheStub() throws Exception {
        assertThat(SCRIPT).as("the script under test").isRegularFile();
        final Path keystore = tmp.resolve("stub.p12");
        keytool(
                "-genkeypair", "-alias", "stub", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", keystore.toString(),
                "-storepass", "changeit");
        caBundle = tmp.resolve("ca.pem");
        keytool(
                "-exportcert", "-rfc", "-alias", "stub", "-keystore", keystore.toString(),
                "-storepass", "changeit", "-file", caBundle.toString());
        final KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            store.load(in, "changeit".toCharArray());
        }
        final KeyManagerFactory keys =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, "changeit".toCharArray());
        final SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach
    void stopTheStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void aRefusedUploadIsTriedOnceAndSaysWhatArtifactoryAnswered() throws Exception {
        answer("/artifactory/repo/m.deb", 403, "{\"errors\":[{\"status\":403,\"message\":\"Not enough permissions\"}]}", "");

        final Run run = put("m.deb");

        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(calls("/artifactory/repo/m.deb")).as("tries of a refused upload").isEqualTo(1);
        assertThat(run.output())
                .as("what Artifactory answered")
                .contains("HTTP 403, Artifactory 403: Not enough permissions");
        assertThat(run.output()).as("the token in no line").doesNotContain(TOKEN);
    }

    @Test
    void anOutageIsTriedAgainAndASuccessSaysNoMoreThanBefore() throws Exception {
        answer("/artifactory/repo/m.deb", 503, "{\"errors\":[{\"status\":503,\"message\":\"Down\"}]}", "");
        answer("/artifactory/repo/m.deb", 201, "{}", "");

        final Run run = put("m.deb");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(calls("/artifactory/repo/m.deb")).as("tries of an upload after a 503").isEqualTo(2);
        assertThat(run.output()).as("the outage named").contains("HTTP 503, Artifactory 503: Down");
        assertThat(run.output().lines().filter(l -> l.startsWith("::error::")).toList())
                .as("errors of an upload that succeeded")
                .isEmpty();
        assertThat(run.output()).as("the token in no line").doesNotContain(TOKEN);
    }

    @Test
    void aRateLimitShowsItsRetryAfter() throws Exception {
        answer("/artifactory/repo/m.deb", 429, "", "Retry-After: 7");
        answer("/artifactory/repo/m.deb", 201, "{}", "");

        final Run run = put("m.deb");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).as("the rate limit named").contains("HTTP 429, Retry-After 7");
        assertThat(calls("/artifactory/repo/m.deb")).as("tries of an upload after a 429").isEqualTo(2);
    }

    @Test
    void aReadBrokenOffAfterItsHeaderIsTriedAgain() throws Exception {
        answers.computeIfAbsent("/artifactory/index", k -> new ArrayDeque<>())
                .add(new Answer(200, "Filename: pool/main/p/a/a.deb\n", "", true));
        answer("/artifactory/index", 200, "Filename: pool/main/p/a/a.deb\nFilename: pool/main/p/b/b.deb\n", "");

        final Run run =
                run("artifactory_get 'the index' \"$JF_URL/artifactory/index\" \"$RUNNER_TEMP/i\"");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(calls("/artifactory/index")).as("tries of a read broken off").isEqualTo(2);
        assertThat(tmp.resolve("i")).as("the whole index").hasContent(
                "Filename: pool/main/p/a/a.deb\nFilename: pool/main/p/b/b.deb\n");
    }

    @Test
    void theTokenGoesWithTheUploadAloneAndNeverIntoALine() throws Exception {
        answer(
                "/artifactory/repo/m.deb",
                403,
                "{\"errors\":[{\"status\":403,\"message\":\"Bearer " + TOKEN + " may not deploy\"}]}",
                "");
        answer("/artifactory/index", 200, "index", "");

        final Run put = put("m.deb");
        final Run read =
                run("artifactory_get 'the index' \"$JF_URL/artifactory/index\" \"$RUNNER_TEMP/i\"");

        assertThat(authorizations)
                .as("the upload with the token, the read without")
                .containsExactly("PUT Bearer " + TOKEN, "GET -");
        assertThat(put.output()).as("Artifactory's message, the token left out").contains("Bearer *** may not deploy");
        assertThat(put.output() + read.output()).as("the token in no line").doesNotContain(TOKEN);
    }

    @Test
    void aTokenWithALineBreakNeverReachesCurlsConfig() throws Exception {
        // Balanced, so today's config reads it: the second line would add a header of its own.
        final String token = "marker-token-0002\"\nheader = \"X-Injected: yes";
        answer("/artifactory/repo/m.deb", 201, "{}", "");

        final Run run = put("m.deb", token);

        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(calls("/artifactory/repo/m.deb")).as("calls with a malformed token").isZero();
        assertThat(run.output())
                .as("the refusal, the token left out")
                .contains("JF_ACCESS_TOKEN holds a character an Artifactory token never has")
                .doesNotContain("marker-token-0002")
                .doesNotContain("X-Injected");
    }

    @Test
    void everyOtherCharacterThanATokensIsRefusedOnItsOwn() throws Exception {
        final List<String> tokens =
                List.of(
                        "marker\"token",
                        "marker\\token",
                        "marker\ntoken",
                        "marker-token\n",
                        "marker\rtoken",
                        "marker token",
                        "marker\ttoken",
                        "marker#token",
                        "",
                        "m".repeat(4097));
        for (final String token : tokens) {
            final Run run = put("m.deb", token);

            assertThat(run.exit()).as("refused: " + token.length() + " chars, " + run.output()).isNotZero();
        }
        assertThat(calls("/artifactory/repo/m.deb")).as("calls with a malformed token").isZero();
    }

    @Test
    void theLongestTokenAllowedIsSent() throws Exception {
        answer("/artifactory/repo/m.deb", 201, "{}", "");

        final Run run = put("m.deb", "m".repeat(4096));

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(calls("/artifactory/repo/m.deb")).as("calls with the longest token").isEqualTo(1);
    }

    @Test
    void aTokenShapedLikeAJwtIsSentAsItIs() throws Exception {
        final String jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJtYXJrZXIifQ.c2lnbmF0dXJl-_+/=";
        answer("/artifactory/repo/m.deb", 201, "{}", "");

        final Run run = put("m.deb", jwt);

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(authorizations).as("the token sent").containsExactly("PUT Bearer " + jwt);
    }

    @Test
    void anUploadFollowsNoRedirect() throws Exception {
        answer("/artifactory/repo/m.deb", 302, "", "Location: /artifactory/elsewhere/m.deb");

        final Run run = put("m.deb");

        assertThat(run.exit()).as(run.output()).isNotZero();
        assertThat(calls("/artifactory/elsewhere/m.deb")).as("calls the redirect named").isZero();
        assertThat(run.output()).as("the redirect named").contains("HTTP 302");
    }

    @Test
    void aMissingFileIsAFailureUnlessTheReadAllowsIt() throws Exception {
        answer("/artifactory/index", 404, "{\"errors\":[{\"status\":404,\"message\":\"Not Found\"}]}", "");
        answer("/artifactory/index", 404, "{\"errors\":[{\"status\":404,\"message\":\"Not Found\"}]}", "");

        final Run strict = run("artifactory_get 'the index' \"$JF_URL/artifactory/index\" \"$RUNNER_TEMP/i\"");
        final Run allowed =
                run(
                        "status=0; artifactory_get 'the index' \"$JF_URL/artifactory/index\""
                                + " \"$RUNNER_TEMP/i\" --missing-ok || status=$?; exit $status");

        assertThat(strict.exit()).as(strict.output()).isEqualTo(1);
        assertThat(strict.output())
                .as("a 404 named")
                .contains("the index could not be read: HTTP 404, Artifactory 404: Not Found");
        assertThat(allowed.exit()).as("a 404 allowed: " + allowed.output()).isEqualTo(2);
        assertThat(calls("/artifactory/index")).as("tries of two reads of a missing file").isEqualTo(2);
    }

    @Test
    void aRefusedConnectionNamesCurlsExitAndReason() throws Exception {
        final int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }

        final Run run =
                run(
                        "artifactory_get 'the index' \"https://127.0.0.1:"
                                + closed
                                + "/artifactory/index\" \"$RUNNER_TEMP/i\"");

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).as("curl's exit and reason named").containsPattern("no answer, curl exit 7: \\S");
    }

    private void answer(final String path, final int status, final String body, final String header) {
        answers.computeIfAbsent(path, k -> new ArrayDeque<>())
                .add(new Answer(status, body, header, false));
    }

    private int calls(final String path) {
        return calls.getOrDefault(path, new AtomicInteger()).get();
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final String path = exchange.getRequestURI().getPath();
        exchange.getRequestBody().readAllBytes();
        calls.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
        final String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(
                exchange.getRequestMethod() + " " + (authorization == null ? "-" : authorization));
        final Deque<Answer> queue = answers.get(path);
        final Answer next =
                queue == null || queue.isEmpty() ? new Answer(500, "", "", false) : queue.poll();
        if (!next.header().isEmpty()) {
            final int colon = next.header().indexOf(':');
            exchange.getResponseHeaders()
                    .add(next.header().substring(0, colon), next.header().substring(colon + 1).strip());
        }
        final byte[] body = next.body().getBytes(StandardCharsets.UTF_8);
        if (next.truncated()) {
            // Announces more than it sends, so the transfer breaks after a 200's header.
            exchange.sendResponseHeaders(next.status(), body.length + 100L);
            exchange.getResponseBody().write(body);
            exchange.getResponseBody().flush();
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(next.status(), body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private Run put(final String name) throws Exception {
        return put(name, TOKEN);
    }

    private Run put(final String name, final String token) throws Exception {
        Files.writeString(tmp.resolve(name), "marker package");
        return run("artifactory_put \"$RUNNER_TEMP/" + name + "\" repo/", token);
    }

    /** The script sourced as the workflow sources it, its clock and pauses made instant, then the command. */
    private Run run(final String command) throws Exception {
        return run(command, TOKEN);
    }

    private Run run(final String command, final String token) throws Exception {
        final String script =
                "set -euo pipefail\n"
                        + ". \"$SCRIPT\" || exit 9\n"
                        + "pinned_now() { echo 0; }\n"
                        + "sleep() { :; }\n"
                        + command
                        + "\n";
        final ProcessBuilder builder =
                new ProcessBuilder("bash", "-c", script).redirectErrorStream(true);
        final Map<String, String> env = builder.environment();
        env.put("SCRIPT", SCRIPT.toAbsolutePath().normalize().toString());
        env.put("JF_URL", "https://localhost:" + server.getAddress().getPort());
        env.put("JF_ACCESS_TOKEN", token);
        env.put("CURL_CA_BUNDLE", caBundle.toString());
        env.put("RUNNER_TEMP", tmp.toString());
        env.put("ARTIFACTORY_ATTEMPT", "20");
        final Process process = builder.start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        return new Run(process.exitValue(), output);
    }

    private record Run(int exit, String output) {}

    private static void keytool(final String... arguments) throws Exception {
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        command.addAll(List.of(arguments));
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("keytool ended").isTrue();
        assertThat(process.exitValue()).as("keytool: " + output).isZero();
    }
}
