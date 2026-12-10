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

import io.ballerina.lib.aws.ClientSettings;
import io.ballerina.lib.aws.StubServers;
import io.ballerina.lib.aws.TestSettings;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.utils.SdkAutoCloseable;

import java.util.ArrayList;
import java.util.List;

import static io.ballerina.lib.aws.StubServers.ASSUME_ROLE_RESPONSE;
import static io.ballerina.lib.aws.StubServers.respondWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The provider built by {@link ProviderFactory} closes the clients it created, not only the SDK provider.
 */
class ClosingCredentialsProviderTest {

    private static final class Recorder implements AutoCloseable {
        private final String name;
        private final List<String> log;
        private final boolean fail;

        Recorder(String name, List<String> log, boolean fail) {
            this.name = name;
            this.log = log;
            this.fail = fail;
        }

        @Override
        public void close() {
            log.add(name);
            if (fail) {
                throw new IllegalStateException(name + " failed");
            }
        }
    }

    private static final class CloseableProvider implements AwsCredentialsProvider, SdkAutoCloseable {
        private final List<String> log;

        CloseableProvider(List<String> log) {
            this.log = log;
        }

        @Override
        public AwsCredentials resolveCredentials() {
            return AwsBasicCredentials.create("a", "b");
        }

        @Override
        public void close() {
            log.add("provider");
        }
    }

    private static BMap<BString, Object> assumeRole(String endpoint, Object source) {
        BMap<BString, Object> map = TestSettings.map("roleArn", "arn:aws:iam::111111111111:role/test",
                "stsRegion", "us-east-1", "duration", 900L,
                "stsEndpoint", TestSettings.map("customEndpoint", endpoint));
        map.put(StringUtils.fromString("sourceCredentials"), source);
        return map;
    }

    private static BMap<BString, Object> staticSource() {
        return TestSettings.map("accessKeyId", "AKIATEST", "secretAccessKey", "secret");
    }

    @Test
    void closesTheProviderFirstThenTheClientsInReverseOrder() {
        List<String> log = new ArrayList<>();
        ClosingCredentialsProvider provider = new ClosingCredentialsProvider(new CloseableProvider(log),
                List.of(new Recorder("first", log, false), new Recorder("second", log, false)));
        provider.close();
        assertEquals(List.of("provider", "second", "first"), log);
    }

    @Test
    void closeIsIdempotent() {
        List<String> log = new ArrayList<>();
        ClosingCredentialsProvider provider = new ClosingCredentialsProvider(new CloseableProvider(log),
                List.of(new Recorder("client", log, false)));
        provider.close();
        provider.close();
        assertEquals(List.of("provider", "client"), log);
    }

    @Test
    void closeContinuesAfterAFailureAndReportsIt() {
        List<String> log = new ArrayList<>();
        ClosingCredentialsProvider provider = new ClosingCredentialsProvider(new CloseableProvider(log),
                List.of(new Recorder("a", log, false), new Recorder("b", log, true), new Recorder("c", log, true)));
        IllegalStateException e = assertThrows(IllegalStateException.class, provider::close);
        assertEquals(List.of("provider", "c", "b", "a"), log);
        assertTrue(e.getMessage().contains("c failed"), e.getMessage());
        assertEquals(1, e.getSuppressed().length);
        // a second close is a no-op even after a failure
        provider.close();
        assertEquals(4, log.size());
    }

    @Test
    void delegatesCredentialResolution() {
        ClosingCredentialsProvider provider = new ClosingCredentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create("AK", "SK")), List.of());
        assertEquals("AK", provider.resolveCredentials().accessKeyId());
    }

    @Test
    void sourcesWithoutClientsAreReturnedAsTheyAre() {
        AwsCredentialsProvider provider = ProviderFactory.buildProvider(staticSource());
        assertTrue(!(provider instanceof ClosingCredentialsProvider));
    }

    @Test
    void assumeRoleTracksItsStsClient() {
        AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                assumeRole("http://sts.test.invalid", staticSource()));
        assertEquals(1, assertInstanceOf(ClosingCredentialsProvider.class, provider).resourceCount());
        ProviderFactory.closeProvider(provider);
    }

    @Test
    void nestedSourceCredentialsTrackTheirClientsAndProvider() {
        AwsCredentialsProvider provider = ProviderFactory.buildProvider(assumeRole("http://sts.test.invalid",
                assumeRole("http://sts.test.invalid", staticSource())));
        // inner STS client + inner assume-role provider (it is the outer client's credentials) + outer STS client
        assertEquals(3, assertInstanceOf(ClosingCredentialsProvider.class, provider).resourceCount());
        ProviderFactory.closeProvider(provider);
    }

    @Test
    void ssoWithASessionTracksTheSsoAndOidcClients() {
        BMap<BString, Object> sso = TestSettings.map("ssoStartUrl", "https://example.awsapps.com/start",
                "ssoRegion", "us-east-1", "accountId", "111111111111", "roleName", "r", "ssoSessionName", "s");
        AwsCredentialsProvider provider = ProviderFactory.buildProvider(sso);
        assertEquals(2, assertInstanceOf(ClosingCredentialsProvider.class, provider).resourceCount());
        ProviderFactory.closeProvider(provider);
        BMap<BString, Object> cached = TestSettings.map("ssoStartUrl", "https://example.awsapps.com/start",
                "ssoRegion", "us-east-1", "accountId", "111111111111", "roleName", "r");
        assertEquals(1, assertInstanceOf(ClosingCredentialsProvider.class, ProviderFactory.buildProvider(cached))
                .resourceCount());
    }

    @Test
    void aFailedBuildClosesTheClientsBuiltBeforeTheFailure() throws Exception {
        try (StubServers.Stub sts = StubServers.http(respondWith(200, StubServers.CALLER_IDENTITY_RESPONSE))) {
            // The outer config has no 'duration': its STS client is built, then reading the duration fails
            BMap<BString, Object> broken = TestSettings.map("roleArn", "arn:aws:iam::111111111111:role/test",
                    "stsRegion", "us-east-1", "stsEndpoint",
                    TestSettings.map("customEndpoint", "http://127.0.0.1:" + sts.port()));
            broken.put(StringUtils.fromString("sourceCredentials"), staticSource());
            List<String> log = new ArrayList<>();
            List<AutoCloseable> resources = new ArrayList<>();
            resources.add(new Recorder("earlier", log, false));
            assertThrows(RuntimeException.class,
                    () -> ProviderFactory.buildProvider(broken, ClientSettings.NONE, resources));
            // the earlier resource was closed, and the STS client built before the failure was tracked and closed
            assertEquals(List.of("earlier"), log);
            assertEquals(2, resources.size());
            StsClient built = assertInstanceOf(StsClient.class, resources.get(1));
            assertThrows(RuntimeException.class, built::getCallerIdentity);
            assertEquals(0, sts.requestCount());
        }
    }

    @Test
    void aFailureWhileCleaningUpDoesNotReplaceTheBuildError() {
        List<String> log = new ArrayList<>();
        RuntimeException buildError = new IllegalArgumentException("the real build error");
        ProviderFactory.closeAfterFailedBuild(
                List.of(new Recorder("ok", log, false), new Recorder("broken", log, true)), buildError);
        assertEquals("the real build error", buildError.getMessage());
        assertEquals(1, buildError.getSuppressed().length);
        assertTrue(buildError.getSuppressed()[0].getMessage().contains("broken failed"));
        assertEquals(List.of("broken", "ok"), log);
    }

    @Test
    void closedProviderStillClosesCleanlyThroughTheFactory() throws Exception {
        try (StubServers.Stub sts = StubServers.http(respondWith(200, ASSUME_ROLE_RESPONSE))) {
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    assumeRole("http://127.0.0.1:" + sts.port(), staticSource()));
            assertEquals("ASIASTUBPROXIED", provider.resolveCredentials().accessKeyId());
            ProviderFactory.closeProvider(provider);
            ProviderFactory.closeProvider(provider);
        }
    }
}
