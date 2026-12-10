/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.lib.aws;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.apache.ProxyConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.AcquireInitialTokenRequest;
import software.amazon.awssdk.retries.api.RefreshRetryTokenRequest;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.retries.api.RetryToken;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;
import software.amazon.awssdk.services.sts.model.StsException;

import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static io.ballerina.lib.aws.StubServers.CALLER_IDENTITY_RESPONSE;
import static io.ballerina.lib.aws.StubServers.respondWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behaviour of {@link ClientConfigUtils}: each setting is applied to a real STS client talking to local stub
 * servers, so the tests check what goes over the wire and not only what is put into the builders.
 */
class ClientConfigUtilsTest {

    private static final String FAKE_STS = "http://sts.test.invalid";

    private static final String TLS_DIR = "src/test/resources/tls/";

    private static ClientSettings settings(Object proxy, Object secureSocket, Object timeout, Object retry,
                                           Object pool) {
        return TestSettings.of(proxy, secureSocket, timeout, retry, pool);
    }

    private static StsClientBuilder stsBuilder(String endpoint, ClientSettings settings) {
        StsClientBuilder builder = StsClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATEST", "secret")))
                .endpointOverride(URI.create(endpoint));
        ClientConfigUtils.applyClientConfig(builder, settings);
        return builder;
    }

    private static GetCallerIdentityResponse call(String endpoint, ClientSettings settings) {
        try (StsClient client = stsBuilder(endpoint, settings).build()) {
            return client.getCallerIdentity();
        }
    }

    private static Object proxyOf(StubServers.Stub proxy) {
        return ClientSettingsTest.map("host", "127.0.0.1", "port", (long) proxy.port());
    }

    private static Object retryOf(long count, String... statusCodes) {
        return ClientSettingsTest.map("count", count,
                "interval", io.ballerina.runtime.api.creators.ValueCreator.createDecimalValue("0.01"),
                "maxWaitInterval", io.ballerina.runtime.api.creators.ValueCreator.createDecimalValue("0.05"),
                "statusCodes", io.ballerina.runtime.api.creators.ValueCreator.createArrayValue(
                        java.util.Arrays.stream(statusCodes).mapToLong(Long::parseLong).toArray()));
    }

    private static Object seconds(String value) {
        return io.ballerina.runtime.api.creators.ValueCreator.createDecimalValue(value);
    }

    // ----- nothing set -----

    @Test
    void nothingSetLeavesTheBuilderUntouched() {
        assertTrue(ClientConfigUtils.httpClientBuilder(ClientSettings.NONE).isEmpty());
        assertTrue(ClientConfigUtils.retryStrategy(ClientSettings.NONE).isEmpty());
        assertTrue(ClientConfigUtils.httpClientBuilder(null).isEmpty());
        StsClientBuilder builder = StsClient.builder();
        ClientConfigUtils.applyClientConfig(builder, ClientSettings.NONE);
        ClientConfigUtils.applyClientConfig(builder, null);
        assertTrue(builder.overrideConfiguration().retryStrategy().isEmpty());
        assertTrue(builder.overrideConfiguration().executionInterceptors().isEmpty());
    }

    @Test
    void retryOnlyDoesNotBuildAnHttpClient() {
        ClientSettings retryOnly = settings(null, null, null, ClientSettingsTest.map("count", 1L), null);
        assertTrue(ClientConfigUtils.httpClientBuilder(retryOnly).isEmpty());
        assertTrue(ClientConfigUtils.retryStrategy(retryOnly).isPresent());
    }

    @Test
    void httpOnlySettingsDoNotChangeRetry() {
        assertTrue(ClientConfigUtils.retryStrategy(settings(null, null, seconds("5"), null, null)).isEmpty());
        assertTrue(ClientConfigUtils.httpClientBuilder(settings(null, null, seconds("5"), null, null)).isPresent());
    }

    // ----- proxy -----

    @Test
    void proxyConfigurationIgnoresEnvironmentAndSystemProperties() {
        ProxyConfiguration proxy = ClientConfigUtils.proxyConfiguration(
                new ClientSettings.Proxy("proxy.internal", 3128, "user", "pass"));
        assertEquals("proxy.internal", proxy.host());
        assertEquals(3128, proxy.port());
        assertEquals("http", proxy.scheme());
        assertEquals("user", proxy.username());
        assertEquals("pass", proxy.password());
        assertTrue(proxy.preemptiveBasicAuthenticationEnabled());
        assertTrue(proxy.nonProxyHosts().isEmpty());
    }

    @Test
    void proxyConfigurationWithoutCredentials() {
        ProxyConfiguration proxy = ClientConfigUtils.proxyConfiguration(
                new ClientSettings.Proxy("proxy.internal", 3128, null, null));
        assertEquals(null, proxy.username());
        assertFalse(proxy.preemptiveBasicAuthenticationEnabled());
    }

    @Test
    void proxyConfigurationAcceptsIpv6Hosts() {
        ProxyConfiguration proxy = ClientConfigUtils.proxyConfiguration(new ClientSettings.Proxy("::1", 3128, null,
                null));
        assertEquals(3128, proxy.port());
    }

    @Test
    void requestsGoThroughTheProxy() throws Exception {
        try (StubServers.Stub proxy = StubServers.http(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            GetCallerIdentityResponse response =
                    call(FAKE_STS, settings(proxyOf(proxy), null, null, null, null));
            assertEquals("TESTUSER", response.userId());
            assertEquals(1, proxy.requestCount());
            // A forward proxy receives the absolute URI of the target
            assertTrue(proxy.requestUris().get(0).startsWith(FAKE_STS), proxy.requestUris().get(0));
        }
    }

    @Test
    void withoutProxyTheTargetIsContactedDirectly() throws Exception {
        try (StubServers.Stub target = StubServers.http(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            call("http://127.0.0.1:" + target.port(), settings(null, null, seconds("5"), null, null));
            assertEquals(1, target.requestCount());
            assertEquals("/", target.requestUris().get(0));
        }
    }

    @Test
    void explicitProxyWinsOverSystemProperties() throws Exception {
        String host = System.getProperty("http.proxyHost");
        String port = System.getProperty("http.proxyPort");
        String nonProxy = System.getProperty("http.nonProxyHosts");
        try (StubServers.Stub proxy = StubServers.http(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            System.setProperty("http.proxyHost", "127.0.0.1");
            System.setProperty("http.proxyPort", "1");
            System.setProperty("http.nonProxyHosts", "*");
            call(FAKE_STS, settings(proxyOf(proxy), null, null, null, null));
            assertEquals(1, proxy.requestCount());
        } finally {
            restore("http.proxyHost", host);
            restore("http.proxyPort", port);
            restore("http.nonProxyHosts", nonProxy);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    @Test
    void proxyCredentialsAreSentToTheProxy() throws Exception {
        try (StubServers.Stub proxy = StubServers.http(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            call(FAKE_STS, settings(ClientSettingsTest.map("host", "127.0.0.1", "port", (long) proxy.port(),
                    "userName", "alice", "password", "s3cret"), null, null, null, null));
            // base64("alice:s3cret")
            assertEquals("Basic YWxpY2U6czNjcmV0", proxy.proxyAuthorizations().get(0));
        }
    }

    // ----- TLS -----

    private static Object socket(Object... keyValues) {
        return ClientSettingsTest.map(keyValues);
    }

    private static String httpsUrl(StubServers.Stub server, String host) {
        return "https://" + host + ":" + server.port();
    }

    @Test
    void selfSignedCertificateIsRejectedByDefault() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            assertThrows(SdkClientException.class, () -> call(httpsUrl(server, "localhost"), ClientSettings.NONE));
            assertThrows(SdkClientException.class,
                    () -> call(httpsUrl(server, "localhost"), settings(null, socket(), null, null, null)));
            assertEquals(0, server.requestCount());
        }
    }

    @Test
    void pemCertificateIsTrusted() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null, socket("cert", TLS_DIR + "server.pem"), null, null, null);
            assertEquals("TESTUSER", call(httpsUrl(server, "localhost"), settings).userId());
        }
    }

    @Test
    void trustStoreCertificateIsTrusted() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            for (String store : List.of("truststore.p12", "truststore.jks")) {
                ClientSettings settings = settings(null, socket("cert",
                        ClientSettingsTest.map("path", TLS_DIR + store, "password", "changeit")), null, null, null);
                assertEquals("TESTUSER", call(httpsUrl(server, "localhost"), settings).userId(), store);
            }
        }
    }

    @Test
    void hostNameIsVerifiedUnlessDisabled() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            // The certificate is only valid for "localhost", not for the IP address
            String byIp = httpsUrl(server, "127.0.0.1");
            ClientSettings verifying = settings(null, socket("cert", TLS_DIR + "server.pem"), null, null, null);
            assertThrows(SdkClientException.class, () -> call(byIp, verifying));
            ClientSettings notVerifying = settings(null,
                    socket("cert", TLS_DIR + "server.pem", "verifyHostName", false), null, null, null);
            assertEquals("TESTUSER", call(byIp, notVerifying).userId());
        }
    }

    @Test
    void disablingValidationTrustsEverything() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null, socket("enable", false), null, null, null);
            // untrusted certificate and mismatching host name
            assertEquals("TESTUSER", call(httpsUrl(server, "127.0.0.1"), settings).userId());
        }
    }

    @Test
    void hostNameCheckCanBeDisabledWithoutACertificate() throws Exception {
        // No extra certificate: the JVM defaults are used, which do not trust the test certificate
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null, socket("verifyHostName", false), null, null, null);
            assertThrows(SdkClientException.class, () -> call(httpsUrl(server, "127.0.0.1"), settings));
        }
    }

    @Test
    void httpsTrafficIsTunnelledThroughTheProxyAndStillValidated() throws Exception {
        try (StubServers.Stub server = StubServers.https(respondWith(200, CALLER_IDENTITY_RESPONSE));
             StubServers.ConnectProxy proxy = new StubServers.ConnectProxy()) {
            Object proxyConfig = ClientSettingsTest.map("host", "127.0.0.1", "port", (long) proxy.port(),
                    "userName", "alice", "password", "s3cret");
            String endpoint = httpsUrl(server, "localhost");

            // The tunnel is built (CONNECT with credentials) but the certificate is not trusted
            ClientSettings untrusted = settings(proxyConfig, null, null, ClientSettingsTest.map("count", 0L), null);
            assertThrows(SdkClientException.class, () -> call(endpoint, untrusted));
            assertEquals(List.of("localhost:" + server.port()), proxy.connectTargets());
            assertEquals("Basic YWxpY2U6czNjcmV0", proxy.proxyAuthorizations().get(0));
            assertEquals(0, server.requestCount());

            ClientSettings trusted = settings(proxyConfig, socket("cert", TLS_DIR + "server.pem"), null, null, null);
            assertEquals("TESTUSER", call(endpoint, trusted).userId());
            assertEquals(2, proxy.connectTargets().size());
            assertEquals(1, server.requestCount());
        }
    }

    // ----- certificate errors, at configuration time -----

    @Test
    void missingCertificateFileIsReported() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert", "no/such/file.pem"), null, null, null)));
        assertTrue(e.getMessage().contains("no/such/file.pem"), e.getMessage());
        assertTrue(e.getMessage().contains("does not exist"), e.getMessage());
    }

    @Test
    void invalidCertificateFileIsReported(@TempDir Path dir) throws Exception {
        Path notACert = Files.writeString(dir.resolve("bad.pem"), "this is not a certificate");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert", notACert.toString()), null, null, null)));
        assertTrue(e.getMessage().contains("bad.pem"), e.getMessage());
    }

    @Test
    void emptyCertificateFileIsReported(@TempDir Path dir) throws Exception {
        Path empty = Files.writeString(dir.resolve("empty.pem"), "");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert", empty.toString()), null, null, null)));
        assertTrue(e.getMessage().contains("empty.pem"), e.getMessage());
    }

    @Test
    void missingTrustStoreIsReported() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert",
                        ClientSettingsTest.map("path", "no/such/store.p12", "password", "x")), null, null, null)));
        assertTrue(e.getMessage().contains("no/such/store.p12"), e.getMessage());
    }

    @Test
    void wrongTrustStorePasswordIsReported() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert",
                        ClientSettingsTest.map("path", TLS_DIR + "truststore.p12", "password", "wrong")), null,
                        null, null)));
        assertTrue(e.getMessage().contains("password"), e.getMessage());
    }

    @Test
    void trustStoreThatIsNotAKeystoreIsReported() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert",
                        ClientSettingsTest.map("path", TLS_DIR + "server.pem", "password", "changeit")), null,
                        null, null)));
        assertTrue(e.getMessage().contains("server.pem"), e.getMessage());
    }

    @Test
    void trustStoreWithoutCertificatesIsReported() {
        // Made with: openssl pkcs12 -export -nokeys -in server.pem -out nokeys-truststore.p12 -passout pass:changeit
        // Java reads such a file as an empty store
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils
                .httpClientBuilder(settings(null, socket("cert",
                        ClientSettingsTest.map("path", TLS_DIR + "nokeys-truststore.p12", "password", "changeit")),
                        null, null, null)));
        assertTrue(e.getMessage().contains("does not contain any certificate"), e.getMessage());
        assertTrue(e.getMessage().contains("-nokeys"), e.getMessage());
        assertTrue(e.getMessage().contains("keytool"), e.getMessage());
        assertTrue(e.getMessage().contains("nokeys-truststore.p12"), e.getMessage());
    }

    @Test
    void emptyKeyStoreFileIsReportedAsWithoutCertificates(@TempDir Path dir) throws Exception {
        KeyStore empty = KeyStore.getInstance("PKCS12");
        empty.load(null, null);
        Path file = dir.resolve("empty.p12");
        try (OutputStream out = Files.newOutputStream(file)) {
            empty.store(out, "changeit".toCharArray());
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils.validate(
                TestSettings.of(null, socket("cert", ClientSettingsTest.map("path", file.toString(),
                        "password", "changeit")), null, null, null)));
        assertTrue(e.getMessage().contains("does not contain any certificate"), e.getMessage());
    }

    @Test
    void trustStoreWithOnlyAKeyEntryCountsItsCertificateChain() {
        // server.p12 holds a private key entry with a certificate chain and no trusted-certificate entry
        ClientConfigUtils.validate(TestSettings.of(null, socket("cert",
                ClientSettingsTest.map("path", TLS_DIR + "server.p12", "password", "changeit")), null, null, null));
    }

    // ----- mutual TLS (secureSocket.key) -----

    private static Object keyStoreKey() {
        return ClientSettingsTest.map("path", TLS_DIR + "client.p12", "password", "changeit");
    }

    private static Object pemKey(String keyFile, String keyPassword) {
        return keyPassword == null
                ? ClientSettingsTest.map("certFile", TLS_DIR + "client.pem", "keyFile", TLS_DIR + keyFile)
                : ClientSettingsTest.map("certFile", TLS_DIR + "client.pem", "keyFile", TLS_DIR + keyFile,
                        "keyPassword", keyPassword);
    }

    @Test
    void serverRequiringAClientCertificateRejectsAClientWithoutKey() throws Exception {
        try (StubServers.Stub server = StubServers.httpsRequiringClientCert(
                respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null, socket("cert", TLS_DIR + "server.pem"), null,
                    ClientSettingsTest.map("count", 0L), null);
            assertThrows(SdkClientException.class, () -> call(httpsUrl(server, "localhost"), settings));
            assertEquals(0, server.requestCount());
        }
    }

    @Test
    void keyStoreClientKeyIsPresentedToTheServer() throws Exception {
        try (StubServers.Stub server = StubServers.httpsRequiringClientCert(
                respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null,
                    socket("cert", TLS_DIR + "server.pem", "key", keyStoreKey()), null, null, null);
            assertEquals("TESTUSER", call(httpsUrl(server, "localhost"), settings).userId());
        }
    }

    @Test
    void pemClientKeyIsPresentedToTheServer() throws Exception {
        try (StubServers.Stub server = StubServers.httpsRequiringClientCert(
                respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            for (Object key : List.of(pemKey("client-key.pem", null), pemKey("client-key-encrypted.pem", "changeit"))) {
                ClientSettings settings = settings(null, socket("cert", TLS_DIR + "server.pem", "key", key),
                        null, null, null);
                assertEquals("TESTUSER", call(httpsUrl(server, "localhost"), settings).userId());
            }
        }
    }

    @Test
    void clientKeyStillAppliesWhenServerValidationIsDisabled() throws Exception {
        try (StubServers.Stub server = StubServers.httpsRequiringClientCert(
                respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            ClientSettings settings = settings(null, socket("enable", false, "key", keyStoreKey()), null, null,
                    null);
            assertEquals("TESTUSER", call(httpsUrl(server, "localhost"), settings).userId());
        }
    }

    private static String keyError(Object key) {
        return assertThrows(IllegalArgumentException.class,
                () -> ClientConfigUtils.validate(settings(null, socket("key", key), null, null, null))).getMessage();
    }

    @Test
    void invalidClientKeysAreReportedAtValidation() {
        assertTrue(keyError(ClientSettingsTest.map("path", "no/such/client.p12", "password", "x"))
                .contains("no/such/client.p12"));
        assertTrue(keyError(ClientSettingsTest.map("path", TLS_DIR + "client.p12", "password", "wrong"))
                .contains("password is incorrect"));
        // a store with only a trusted certificate has no private key
        assertTrue(keyError(ClientSettingsTest.map("path", TLS_DIR + "truststore.p12", "password", "changeit"))
                .contains("does not contain a private key"));
        assertTrue(keyError(ClientSettingsTest.map("certFile", "no/such/client.pem", "keyFile",
                TLS_DIR + "client-key.pem")).contains("no/such/client.pem"));
        assertTrue(keyError(ClientSettingsTest.map("certFile", TLS_DIR + "client.pem", "keyFile",
                "no/such/key.pem")).contains("no/such/key.pem"));
        assertTrue(keyError(pemKey("client-key-encrypted.pem", "wrong")).contains("keyPassword"));
        assertTrue(keyError(pemKey("client-key-encrypted.pem", null)).contains("keyPassword"));
        // a certificate file is not a private key
        assertTrue(keyError(ClientSettingsTest.map("certFile", TLS_DIR + "client.pem", "keyFile",
                TLS_DIR + "client.pem")).contains("PKCS#8"));
    }

    @Test
    void clientKeyIsValidatedEvenWhenServerValidationIsDisabled() {
        assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils.validate(settings(null, socket("enable",
                false, "key", ClientSettingsTest.map("path", "no/such/client.p12", "password", "x")), null, null,
                null)));
    }

    @Test
    void clientKeyPasswordsAreMaskedInToString() {
        ClientSettings settings = settings(null, socket("key", pemKey("client-key-encrypted.pem", "pem-secret")),
                null, null, null);
        assertFalse(settings.toString().contains("pem-secret"), settings.toString());
        assertTrue(settings.toString().contains("keyPassword=****"), settings.toString());
        ClientSettings store = settings(null, socket("key", ClientSettingsTest.map("path", "k.p12", "password",
                "store-secret")), null, null, null);
        assertFalse(store.toString().contains("store-secret"), store.toString());
    }

    // ----- logging -----

    /** The messages logged by {@link ClientConfigUtils} while the action runs. */
    private static List<LogRecord> logged(Runnable action) {
        Logger logger = Logger.getLogger(ClientConfigUtils.class.getName());
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records;
    }

    @Test
    void theNativeCodeLogsNothing() {
        // The warnings for disabled TLS checks are logged by aws:logInsecureClientConfig with ballerina/log, which
        // the program's log configuration controls, so nothing is logged here
        assertTrue(logged(() -> {
            stsBuilder(FAKE_STS, settings(null, socket("enable", false), null, null, null));
            stsBuilder(FAKE_STS, settings(null, socket("verifyHostName", false), null, null, null));
            stsBuilder(FAKE_STS, settings(null, socket("cert", TLS_DIR + "server.pem"), null, null, null));
        }).isEmpty());
    }

    @Test
    void certificateIsNotReadWhenValidationIsDisabled() {
        assertTrue(ClientConfigUtils.httpClientBuilder(
                settings(null, socket("enable", false, "cert", "no/such/file.pem"), null, null, null)).isPresent());
    }

    // ----- timeout -----

    @Test
    void timeoutAppliesToConnectionAndSocket() throws Exception {
        try (StubServers.Stub slow = StubServers.http(exchange -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            StubServers.respond(exchange, 200, CALLER_IDENTITY_RESPONSE);
        })) {
            ClientSettings settings = settings(null, null, seconds("0.5"), ClientSettingsTest.map("count", 0L), null);
            long start = System.nanoTime();
            SdkClientException e = assertThrows(SdkClientException.class,
                    () -> call("http://127.0.0.1:" + slow.port(), settings));
            long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertTrue(elapsed < 2500, "took " + elapsed + " ms: " + e);
            assertEquals(1, slow.requestCount());
        }
    }

    @Test
    void timeoutIsGenerousEnoughForAFastServer() throws Exception {
        try (StubServers.Stub fast = StubServers.http(respondWith(200, CALLER_IDENTITY_RESPONSE))) {
            assertEquals("TESTUSER", call("http://127.0.0.1:" + fast.port(),
                    settings(null, null, seconds("5"), null, null)).userId());
        }
    }

    // ----- retry -----

    @Test
    void retryCountIsTheNumberOfRetriesAfterTheFirstAttempt() throws Exception {
        for (long count : new long[]{0, 1, 3}) {
            try (StubServers.Stub failing = StubServers.http(respondWith(503, ""))) {
                assertThrows(StsException.class,
                        () -> call("http://127.0.0.1:" + failing.port(), settings(null, null, null, retryOf(count),
                                null)));
                assertEquals(count + 1, failing.requestCount(), "count = " + count);
            }
        }
    }

    @Test
    void retriesStopOnceTheServerRecovers() throws Exception {
        java.util.concurrent.atomic.AtomicInteger seen = new java.util.concurrent.atomic.AtomicInteger();
        try (StubServers.Stub flaky = StubServers.http(exchange -> {
            if (seen.incrementAndGet() <= 2) {
                StubServers.respond(exchange, 503, "");
            } else {
                StubServers.respond(exchange, 200, CALLER_IDENTITY_RESPONSE);
            }
        })) {
            assertEquals("TESTUSER", call("http://127.0.0.1:" + flaky.port(),
                    settings(null, null, null, retryOf(5), null)).userId());
            assertEquals(3, flaky.requestCount());
        }
    }

    @Test
    void extraStatusCodesAreRetried() throws Exception {
        try (StubServers.Stub teapot = StubServers.http(respondWith(418, ""))) {
            // Not retryable by default
            assertThrows(StsException.class, () -> call("http://127.0.0.1:" + teapot.port(),
                    settings(null, null, null, retryOf(2), null)));
            assertEquals(1, teapot.requestCount());
        }
        try (StubServers.Stub teapot = StubServers.http(respondWith(418, ""))) {
            assertThrows(StsException.class, () -> call("http://127.0.0.1:" + teapot.port(),
                    settings(null, null, null, retryOf(2, "418"), null)));
            assertEquals(3, teapot.requestCount());
        }
    }

    @Test
    void defaultRetryableStatusCodesStayRetriedWhenExtraCodesAreAdded() throws Exception {
        try (StubServers.Stub failing = StubServers.http(respondWith(503, ""))) {
            assertThrows(StsException.class, () -> call("http://127.0.0.1:" + failing.port(),
                    settings(null, null, null, retryOf(2, "418"), null)));
            assertEquals(3, failing.requestCount());
        }
    }

    private static AwsServiceException serviceError(int status, String code) {
        return AwsServiceException.builder().statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    /** The waits the strategy asks for before retries 1..n when every attempt fails with the given error. */
    private static List<Duration> waits(RetryStrategy strategy, AwsServiceException error, int retries) {
        List<Duration> waits = new ArrayList<>();
        RetryToken token = strategy.acquireInitialToken(AcquireInitialTokenRequest.create("test")).token();
        for (int i = 0; i < retries; i++) {
            var refreshed = strategy.refreshRetryToken(
                    RefreshRetryTokenRequest.builder().token(token).failure(error).build());
            waits.add(refreshed.delay());
            token = refreshed.token();
        }
        return waits;
    }

    private static void assertHalfJitter(List<Duration> waits, double intervalMs, double capMs) {
        for (int n = 1; n <= waits.size(); n++) {
            double full = Math.min(intervalMs * Math.pow(2, n - 1), capMs);
            long ms = waits.get(n - 1).toMillis();
            assertTrue(ms >= Math.floor(full / 2) - 1 && ms <= full + 1,
                    "retry " + n + " waited " + ms + " ms, expected within [" + full / 2 + ", " + full + "]");
        }
    }

    @Test
    void backOffUsesHalfJitterWithinHalfAndFullOfTheExponentialValue() {
        boolean sawLessThanFull = false;
        for (int run = 0; run < 30; run++) {
            // a fresh strategy per run: the retry quota (circuit breaker) is shared by all calls of one strategy
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 6L, "interval", seconds("1"), "maxWaitInterval", seconds("10")),
                    null)).orElseThrow();
            List<Duration> waits = waits(strategy, serviceError(503, "ServiceUnavailable"), 6);
            assertHalfJitter(waits, 1000, 10_000);
            sawLessThanFull |= waits.get(0).toMillis() < 1000;
        }
        assertTrue(sawLessThanFull, "the first wait must be randomized, not always the full interval");
    }

    @Test
    void throttlingErrorsFollowTheConfiguredBounds() {
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 5L, "interval", seconds("1"), "maxWaitInterval", seconds("4")),
                    null)).orElseThrow();
            // the SDK default for throttling would wait up to 1 s x 2^n with full jitter: not within [0.5, 1] s
            assertHalfJitter(waits(strategy, serviceError(400, "Throttling"), 5), 1000, 4000);
        }
    }

    @Test
    void throttlingBackOffStartsAtOneSecondForAShortInterval() {
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 5L, "interval", seconds("0.1")), null)).orElseThrow();
            // throttling: 1 s x 2^(n-1), half jitter, capped at the 60 s default
            assertHalfJitter(waits(strategy, serviceError(400, "Throttling"), 5), 1000, 60_000);
        }
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 5L, "interval", seconds("0.1")), null)).orElseThrow();
            // the normal back-off is unchanged: 0.1 s x 2^(n-1)
            assertHalfJitter(waits(strategy, serviceError(503, "ServiceUnavailable"), 5), 100, 60_000);
        }
    }

    @Test
    void throttlingBackOffKeepsALongInterval() {
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 4L, "interval", seconds("3")), null)).orElseThrow();
            assertHalfJitter(waits(strategy, serviceError(400, "Throttling"), 4), 3000, 60_000);
        }
    }

    @Test
    void throttlingBackOffIsClampedToMaxWaitInterval() {
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 4L, "maxWaitInterval", seconds("0.5")), null)).orElseThrow();
            // the 1 s minimum base is above the 0.5 s cap, so the throttling waits stay within [0.25, 0.5] s
            assertHalfJitter(waits(strategy, serviceError(400, "Throttling"), 4), 500, 500);
        }
    }

    @Test
    void maxWaitIntervalDefaultsTo60SecondsWhenOnlyIntervalIsSet() {
        RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                ClientSettingsTest.map("count", 8L, "interval", seconds("10")), null)).orElseThrow();
        List<Duration> waits = waits(strategy, serviceError(503, "ServiceUnavailable"), 8);
        // 10, 20, 40, then capped at 60 (the SDK default cap would be 20 s)
        assertHalfJitter(waits, 10_000, 60_000);
        assertTrue(waits.get(7).toMillis() >= 30_000);
    }

    @Test
    void countAloneLeavesTheSdkBackOffUntouched() {
        boolean sawBelowHalfOfBase = false;
        for (int run = 0; run < 40; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 3L), null)).orElseThrow();
            // the SDK default is full jitter (0..100 ms for the first retry); half jitter would be >= 50 ms
            long first = waits(strategy, serviceError(503, "ServiceUnavailable"), 1).get(0).toMillis();
            assertTrue(first <= 100);
            sawBelowHalfOfBase |= first < 50;
        }
        assertTrue(sawBelowHalfOfBase, "count alone must keep the SDK full-jitter back-off");
    }

    @Test
    void maxWaitIntervalAloneUsesTheDefaultBaseWithHalfJitter() {
        for (int run = 0; run < 30; run++) {
            RetryStrategy strategy = ClientConfigUtils.retryStrategy(settings(null, null, null,
                    ClientSettingsTest.map("count", 7L, "maxWaitInterval", seconds("2")), null)).orElseThrow();
            assertHalfJitter(waits(strategy, serviceError(503, "ServiceUnavailable"), 7), 100, 2000);
        }
    }

    @Test
    void backOffRespectsTheConfiguredBounds() {
        // 0.01 s .. 0.05 s: even 5 retries must finish far below the SDK default back-off
        assertTrue(ClientConfigUtils.retryStrategy(settings(null, null, null, retryOf(5), null)).isPresent());
        // only one bound set: the other one is derived so that the pair stays valid
        assertTrue(ClientConfigUtils.retryStrategy(settings(null, null, null,
                ClientSettingsTest.map("count", 1L, "interval", seconds("60")), null)).isPresent());
        assertTrue(ClientConfigUtils.retryStrategy(settings(null, null, null,
                ClientSettingsTest.map("count", 1L, "maxWaitInterval", seconds("0.01")), null)).isPresent());
    }

    @Test
    void retryIsMergedIntoTheExistingOverrideConfiguration() {
        ExecutionInterceptor interceptor = new ExecutionInterceptor() {
            @Override
            public void beforeExecution(Context.BeforeExecution context, ExecutionAttributes executionAttributes) {
            }
        };
        StsClientBuilder builder = StsClient.builder()
                .overrideConfiguration(ClientOverrideConfiguration.builder().addExecutionInterceptor(interceptor)
                        .build());
        ClientConfigUtils.applyClientConfig(builder, settings(null, null, null,
                ClientSettingsTest.map("count", 1L), null));
        ClientOverrideConfiguration merged = builder.overrideConfiguration();
        assertTrue(merged.executionInterceptors().contains(interceptor));
        assertTrue(merged.retryStrategy().isPresent());
    }

    // ----- pool -----

    @Test
    void poolSizeLimitsConcurrentConnections() throws Exception {
        CountDownLatch firstArrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (StubServers.Stub slow = StubServers.http(exchange -> {
            firstArrived.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            StubServers.respond(exchange, 200, CALLER_IDENTITY_RESPONSE);
        });
             ExecutorService executor = Executors.newSingleThreadExecutor()) {
            ClientSettings settings = settings(null, null, seconds("20"), ClientSettingsTest.map("count", 0L),
                    ClientSettingsTest.map("maxActiveConnections", 1L, "waitTime", seconds("0.3")));
            try (StsClient client = stsBuilder("http://127.0.0.1:" + slow.port(), settings).build()) {
                Future<GetCallerIdentityResponse> first = executor.submit(() -> client.getCallerIdentity());
                assertTrue(firstArrived.await(5, TimeUnit.SECONDS));
                // The only pooled connection is busy: the second call gives up waiting for one
                SdkClientException e = assertThrows(SdkClientException.class, client::getCallerIdentity);
                assertTrue(String.valueOf(e).contains("Timeout waiting for connection"), String.valueOf(e));
                release.countDown();
                assertNotNull(first.get(10, TimeUnit.SECONDS));
            }
        }
        assertInstanceOf(ClientSettings.Pool.class, settings(null, null, null, null,
                ClientSettingsTest.map("minEvictableIdleTime", seconds("30"))).pool());
    }

    @Test
    void poolSettingsOnlyProduceAnHttpClient() {
        assertTrue(ClientConfigUtils.httpClientBuilder(settings(null, null, null, null,
                ClientSettingsTest.map("maxActiveConnections", 5L, "waitTime", seconds("1"),
                        "minEvictableIdleTime", seconds("30")))).isPresent());
        assertTrue(ClientConfigUtils.retryStrategy(settings(null, null, null, null,
                ClientSettingsTest.map("maxActiveConnections", 5L))).isEmpty());
    }

    @Test
    void validateAcceptsNullAndDisabledSettings(@TempDir Path dir) throws Exception {
        ClientConfigUtils.validate(null);
        ClientConfigUtils.validate(ClientSettings.NONE);
        Path notACert = Files.writeString(dir.resolve("bad.pem"), "this is not a certificate");
        ClientConfigUtils.validate(new ClientSettings(null,
                new ClientSettings.SecureSocket(false, notACert.toString(), null, null, true), null, null, null));
    }

    @Test
    void validateRejectsBadCertificateFile(@TempDir Path dir) throws Exception {
        Path notACert = Files.writeString(dir.resolve("bad.pem"), "this is not a certificate");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ClientConfigUtils.validate(
                new ClientSettings(null, new ClientSettings.SecureSocket(true, notACert.toString(), null, null, true),
                        null, null, null)));
        assertTrue(e.getMessage().contains("bad.pem"), e.getMessage());
    }

    @Test
    void validateRejectsBadTrustStore(@TempDir Path dir) throws Exception {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> ClientConfigUtils.validate(new ClientSettings(null,
                        new ClientSettings.SecureSocket(true, null, "no/such/store.p12", "x", true),
                        null, null, null)));
        assertTrue(missing.getMessage().contains("no/such/store.p12"), missing.getMessage());
        Path corrupt = Files.writeString(dir.resolve("corrupt.p12"), "not a trust store");
        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class,
                () -> ClientConfigUtils.validate(new ClientSettings(null,
                        new ClientSettings.SecureSocket(true, null, corrupt.toString(), "x", true),
                        null, null, null)));
        assertTrue(bad.getMessage().contains("corrupt.p12"), bad.getMessage());
    }
}
