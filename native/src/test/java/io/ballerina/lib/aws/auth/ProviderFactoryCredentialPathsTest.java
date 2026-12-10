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

package io.ballerina.lib.aws.auth;

import com.sun.net.httpserver.HttpHandler;
import io.ballerina.lib.aws.ClientSettings;
import io.ballerina.lib.aws.StubServers;
import io.ballerina.lib.aws.TestSettings;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.utils.UserHomeDirectoryUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static io.ballerina.lib.aws.StubServers.respond;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client settings reach the STS client of the web identity path, the SSO client that calls
 * {@code GetRoleCredentials}, and the SSO-OIDC client that refreshes the access token, each tested with a forward
 * proxy and with a TLS endpoint whose certificate is only trusted through {@code secureSocket.cert}.
 */
class ProviderFactoryCredentialPathsTest {

    private static final String WEB_IDENTITY_RESPONSE =
            "<AssumeRoleWithWebIdentityResponse xmlns=\"https://sts.amazonaws.com/doc/2011-06-15/\">"
                    + "<AssumeRoleWithWebIdentityResult><Credentials><AccessKeyId>ASIAWEBIDENTITY</AccessKeyId>"
                    + "<SecretAccessKey>stubSecret</SecretAccessKey><SessionToken>stubToken</SessionToken>"
                    + "<Expiration>2099-01-01T00:00:00Z</Expiration></Credentials></AssumeRoleWithWebIdentityResult>"
                    + "<ResponseMetadata><RequestId>stub</RequestId></ResponseMetadata>"
                    + "</AssumeRoleWithWebIdentityResponse>";

    private static final String ROLE_CREDENTIALS_RESPONSE = "{\"roleCredentials\":{\"accessKeyId\":\"ASIASSO\","
            + "\"secretAccessKey\":\"stubSecret\",\"sessionToken\":\"stubToken\",\"expiration\":4102444800000}}";

    private static final String CREATE_TOKEN_RESPONSE = "{\"accessToken\":\"refreshed-token\","
            + "\"tokenType\":\"Bearer\",\"expiresIn\":3600,\"refreshToken\":\"refresh-2\"}";

    private static final String TLS_CERT = "src/test/resources/tls/server.pem";

    private final List<Path> cacheFiles = new ArrayList<>();

    @AfterEach
    void removeCacheFiles() throws IOException {
        for (Path file : cacheFiles) {
            Files.deleteIfExists(file);
        }
    }

    private static BMap<BString, Object> proxy(StubServers.Stub stub) {
        return TestSettings.map("host", "127.0.0.1", "port", (long) stub.port());
    }

    private static ClientSettings proxied(StubServers.Stub stub) {
        return TestSettings.of(proxy(stub), null, null, null, null);
    }

    private static ClientSettings trusting() {
        return TestSettings.of(null, TestSettings.map("cert", TLS_CERT), null, null, null);
    }

    /** The default trust anchors do not know the test certificate; no retries so that the failure is quick. */
    private static ClientSettings notTrusting() {
        return TestSettings.of(null, null, null, TestSettings.map("count", 0L), null);
    }

    private static void closeAfter(AwsCredentialsProvider provider, Runnable action) {
        try {
            action.run();
        } finally {
            ProviderFactory.closeProvider(provider);
        }
    }

    private static String sha1(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    /** Writes a file into the SSO token cache that the code under test reads; removed after the test. */
    private Path cacheFile(String name, String content) throws Exception {
        Path dir = Paths.get(UserHomeDirectoryUtils.userHomeDirectory(), ".aws", "sso", "cache");
        Files.createDirectories(dir);
        Path file = dir.resolve(sha1(name) + ".json");
        Files.writeString(file, content);
        cacheFiles.add(file);
        return file;
    }

    // ----- web identity (STS AssumeRoleWithWebIdentity) -----

    private static BMap<BString, Object> webIdentity(String endpoint, Path tokenFile) {
        return TestSettings.map("webIdentityTokenFile", tokenFile.toString(),
                "roleArn", "arn:aws:iam::111111111111:role/test", "stsRegion", "us-east-1",
                "stsEndpoint", TestSettings.map("customEndpoint", endpoint));
    }

    @Test
    void webIdentityCallsGoThroughTheProxy(@TempDir Path dir) throws Exception {
        Path token = Files.writeString(dir.resolve("token"), "web-identity-token");
        try (StubServers.Stub proxy = StubServers.http(
                exchange -> respond(exchange, 200, WEB_IDENTITY_RESPONSE))) {
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    webIdentity("http://sts.test.invalid", token), proxied(proxy));
            closeAfter(provider, () -> assertEquals("ASIAWEBIDENTITY", provider.resolveCredentials().accessKeyId()));
            assertEquals(1, proxy.requestCount());
            assertTrue(proxy.requestUris().get(0).startsWith("http://sts.test.invalid"), proxy.requestUris().get(0));
        }
    }

    @Test
    void webIdentityCallsHonourTheTlsSettings(@TempDir Path dir) throws Exception {
        Path token = Files.writeString(dir.resolve("token"), "web-identity-token");
        try (StubServers.Stub sts = StubServers.https(exchange -> respond(exchange, 200, WEB_IDENTITY_RESPONSE))) {
            String endpoint = "https://localhost:" + sts.port();
            AwsCredentialsProvider trusted = ProviderFactory.buildProvider(webIdentity(endpoint, token), trusting());
            closeAfter(trusted, () -> assertEquals("ASIAWEBIDENTITY", trusted.resolveCredentials().accessKeyId()));
            AwsCredentialsProvider untrusted = ProviderFactory.buildProvider(webIdentity(endpoint, token),
                    notTrusting());
            closeAfter(untrusted, () -> assertThrows(RuntimeException.class, untrusted::resolveCredentials));
        }
    }

    // ----- SSO (GetRoleCredentials), access token cached by `aws sso login` -----

    private Path cachedSsoToken(String startUrl) throws Exception {
        return cacheFile(startUrl, "{\"accessToken\":\"cached-token\"}");
    }

    private static BMap<BString, Object> sso(String startUrl, String endpoint) {
        return TestSettings.map("ssoStartUrl", startUrl, "ssoRegion", "us-east-1", "accountId", "111111111111",
                "roleName", "test-role", "ssoEndpoint", TestSettings.map("customEndpoint", endpoint));
    }

    @Test
    void ssoGetRoleCredentialsGoesThroughTheProxy() throws Exception {
        String startUrl = "https://" + UUID.randomUUID() + ".awsapps.test/start";
        cachedSsoToken(startUrl);
        try (StubServers.Stub proxy = StubServers.http(
                exchange -> respond(exchange, 200, ROLE_CREDENTIALS_RESPONSE))) {
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    sso(startUrl, "http://sso.test.invalid"), proxied(proxy));
            closeAfter(provider, () -> assertEquals("ASIASSO", provider.resolveCredentials().accessKeyId()));
            assertEquals(1, proxy.requestCount());
            assertTrue(proxy.requestUris().get(0).startsWith("http://sso.test.invalid/federation/credentials"),
                    proxy.requestUris().get(0));
        }
    }

    @Test
    void ssoGetRoleCredentialsHonoursTheTlsSettings() throws Exception {
        String startUrl = "https://" + UUID.randomUUID() + ".awsapps.test/start";
        cachedSsoToken(startUrl);
        try (StubServers.Stub sso = StubServers.https(exchange -> respond(exchange, 200, ROLE_CREDENTIALS_RESPONSE))) {
            BMap<BString, Object> config = sso(startUrl, "https://localhost:" + sso.port());
            AwsCredentialsProvider trusted = ProviderFactory.buildProvider(config, trusting());
            closeAfter(trusted, () -> assertEquals("ASIASSO", trusted.resolveCredentials().accessKeyId()));
            AwsCredentialsProvider untrusted = ProviderFactory.buildProvider(config, notTrusting());
            closeAfter(untrusted, () -> assertThrows(RuntimeException.class, untrusted::resolveCredentials));
        }
    }

    // ----- SSO-OIDC (access token refresh through CreateToken) -----

    private static BMap<BString, Object> ssoSession(String startUrl, String session, String endpoint) {
        BMap<BString, Object> config = sso(startUrl, endpoint);
        config.put(StringUtils.fromString("ssoSessionName"), StringUtils.fromString(session));
        config.put(StringUtils.fromString("ssoOidcEndpoint"),
                TestSettings.map("customEndpoint", endpoint));
        return config;
    }

    /** An expired access token with a valid refresh token: resolving it makes the SDK call CreateToken. */
    private void expiredSessionToken(String session, String startUrl) throws Exception {
        cacheFile(session, "{\"accessToken\":\"expired-token\",\"expiresAt\":\"2020-01-01T00:00:00Z\","
                + "\"refreshToken\":\"refresh-1\",\"clientId\":\"client-id\",\"clientSecret\":\"client-secret\","
                + "\"registrationExpiresAt\":\"2099-01-01T00:00:00Z\",\"region\":\"us-east-1\","
                + "\"startUrl\":\"" + startUrl + "\"}");
    }

    private static HttpHandler oidcAndSso() {
        return exchange -> respond(exchange, 200,
                exchange.getRequestURI().getPath().contains("/token") ? CREATE_TOKEN_RESPONSE
                        : ROLE_CREDENTIALS_RESPONSE);
    }

    @Test
    void ssoOidcRefreshGoesThroughTheProxy() throws Exception {
        String startUrl = "https://" + UUID.randomUUID() + ".awsapps.test/start";
        String session = "session-" + UUID.randomUUID();
        expiredSessionToken(session, startUrl);
        try (StubServers.Stub proxy = StubServers.http(oidcAndSso())) {
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    ssoSession(startUrl, session, "http://sso.test.invalid"), proxied(proxy));
            closeAfter(provider, () -> assertEquals("ASIASSO", provider.resolveCredentials().accessKeyId()));
            assertTrue(proxy.requestUris().stream().anyMatch(uri -> uri.equals("http://sso.test.invalid/token")),
                    "the OIDC refresh did not use the proxy: " + proxy.requestUris());
            assertTrue(proxy.requestUris().stream().anyMatch(uri -> uri.contains("/federation/credentials")),
                    proxy.requestUris().toString());
        }
    }

    @Test
    void ssoOidcRefreshHonoursTheTlsSettings() throws Exception {
        String startUrl = "https://" + UUID.randomUUID() + ".awsapps.test/start";
        String session = "session-" + UUID.randomUUID();
        expiredSessionToken(session, startUrl);
        try (StubServers.Stub server = StubServers.https(oidcAndSso())) {
            BMap<BString, Object> config = ssoSession(startUrl, session, "https://localhost:" + server.port());
            AwsCredentialsProvider untrusted = ProviderFactory.buildProvider(config, notTrusting());
            closeAfter(untrusted, () -> assertThrows(RuntimeException.class, untrusted::resolveCredentials));
            assertEquals(0, server.requestCount());
            AwsCredentialsProvider trusted = ProviderFactory.buildProvider(config, trusting());
            closeAfter(trusted, () -> assertEquals("ASIASSO", trusted.resolveCredentials().accessKeyId()));
            assertTrue(server.requestUris().stream().anyMatch(uri -> uri.equals("/token")),
                    server.requestUris().toString());
        }
    }
}
