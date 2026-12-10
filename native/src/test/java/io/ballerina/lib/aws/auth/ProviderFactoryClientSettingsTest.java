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
import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;

import static io.ballerina.lib.aws.StubServers.ASSUME_ROLE_RESPONSE;
import static io.ballerina.lib.aws.StubServers.respondWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client settings reach the STS client that the assume-role provider creates.
 */
class ProviderFactoryClientSettingsTest {

    private static BMap<BString, Object> map(Object... keyValues) {
        BMap<BString, Object> map = ValueCreator.createMapValue();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            map.put(StringUtils.fromString((String) keyValues[i]),
                    value instanceof String s ? StringUtils.fromString(s) : value);
        }
        return map;
    }

    private static BMap<BString, Object> assumeRole(String stsEndpoint) {
        return map("roleArn", "arn:aws:iam::111111111111:role/test",
                "stsRegion", "us-east-1",
                "duration", 900L,
                "stsEndpoint", map("customEndpoint", stsEndpoint),
                "sourceCredentials", map("accessKeyId", "AKIATEST", "secretAccessKey", "secret"));
    }

    private static ClientSettings proxy(StubServers.Stub proxy) {
        return TestSettings.of(map("host", "127.0.0.1", "port", (long) proxy.port()), null, null, null, null);
    }

    @Test
    void assumeRoleCallsGoThroughTheProxy() throws Exception {
        try (StubServers.Stub proxy = StubServers.http(respondWith(200, ASSUME_ROLE_RESPONSE))) {
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    assumeRole("http://sts.test.invalid"), proxy(proxy));
            AwsCredentials credentials = provider.resolveCredentials();
            ProviderFactory.closeProvider(provider);
            assertEquals("ASIASTUBPROXIED", credentials.accessKeyId());
            assertEquals(1, proxy.requestCount());
            assertTrue(proxy.requestUris().get(0).startsWith("http://sts.test.invalid"), proxy.requestUris().get(0));
        }
    }

    @Test
    void assumeRoleHonoursTheRetrySettingOnTheStsClient() throws Exception {
        try (StubServers.Stub sts = StubServers.http(respondWith(503, ""))) {
            ClientSettings settings = TestSettings.of(null, null, null, map("count", 2L,
                    "interval", ValueCreator.createDecimalValue("0.01")), null);
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(
                    assumeRole("http://127.0.0.1:" + sts.port()), settings);
            assertThrows(RuntimeException.class, provider::resolveCredentials);
            ProviderFactory.closeProvider(provider);
            assertEquals(3, sts.requestCount());
        }
    }

    @Test
    void settingsOfNestedSourceCredentialsAreApplied() throws Exception {
        try (StubServers.Stub proxy = StubServers.http(respondWith(200, ASSUME_ROLE_RESPONSE))) {
            BMap<BString, Object> outer = assumeRole("http://sts.test.invalid");
            outer.put(StringUtils.fromString("sourceCredentials"), assumeRole("http://sts.test.invalid"));
            AwsCredentialsProvider provider = ProviderFactory.buildProvider(outer, proxy(proxy));
            provider.resolveCredentials();
            ProviderFactory.closeProvider(provider);
            // Both the inner and the outer assume-role call use the proxy
            assertTrue(proxy.requestCount() >= 2, "requests: " + proxy.requestCount());
        }
    }

    @Test
    void oneArgumentOverloadBehavesAsBefore() throws Exception {
        try (StubServers.Stub sts = StubServers.http(respondWith(200, ASSUME_ROLE_RESPONSE))) {
            AwsCredentialsProvider provider =
                    ProviderFactory.buildProvider(assumeRole("http://127.0.0.1:" + sts.port()));
            assertEquals("ASIASTUBPROXIED", provider.resolveCredentials().accessKeyId());
            ProviderFactory.closeProvider(provider);
            assertEquals("/", sts.requestUris().get(0));
        }
    }

    @Test
    void invalidCertificateFailsAtInitializationEvenForStaticCredentials() {
        ClientSettings settings = TestSettings.of(null, map("cert", "no/such/file.pem"), null, null, null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ProviderFactory
                .buildProvider(map("accessKeyId", "AKIATEST", "secretAccessKey", "secret"), settings));
        assertTrue(e.getMessage().contains("no/such/file.pem"), e.getMessage());
    }

    @Test
    void invalidCertificateFailsAtInitializationForAssumeRole() {
        ClientSettings settings = TestSettings.of(null, map("cert", "no/such/file.pem"), null, null, null);
        assertThrows(IllegalArgumentException.class,
                () -> ProviderFactory.buildProvider(assumeRole("http://sts.test.invalid"), settings));
    }
}
