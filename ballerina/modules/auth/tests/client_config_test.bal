// Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
//
// WSO2 LLC. licenses this file to you under the Apache License,
// Version 2.0 (the "License"); you may not use this file except
// in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

import ballerina/io;
import ballerina/log;
import ballerina/test;
import ballerinax/aws;

// The mock STS of sts_endpoint_test.bal doubles as the forward proxy: a request to an unresolvable host only
// reaches it when the provider's STS client really goes through the configured proxy.
const UNRESOLVABLE_STS_ENDPOINT = "http://sts.proxied.invalid";

isolated function assumeRoleConfig(string endpoint) returns AssumeRoleConfig => {
    roleArn: "arn:aws:iam::111111111111:role/test-role",
    stsEndpoint: {customEndpoint: endpoint},
    sourceCredentials: staticAuth
};

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testAssumeRoleThroughProxy() returns error? {
    CredentialProvider provider = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT),
        proxy = {host: "localhost", port: MOCK_STS_PORT});
    Credentials credentials = check provider.getCredentials();
    test:assertEquals(credentials.accessKeyId, PROXIED_KEY_PREFIX + "AssumeRole");
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testAssumeRoleThroughProxyWithBasicAuth() returns error? {
    // A proxy user name turns on preemptive basic auth, whose header is encoded with commons-codec
    CredentialProvider provider = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT),
        proxy = {host: "localhost", port: MOCK_STS_PORT, userName: "proxyuser", password: "changeme"});
    Credentials credentials = check provider.getCredentials();
    test:assertEquals(credentials.accessKeyId, PROXIED_KEY_PREFIX + "AssumeRole");
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testAssumeRoleWithoutProxyCannotReachUnresolvableEndpoint() returns error? {
    CredentialProvider provider = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT),
        retryConfig = {count: 0});
    Credentials|CredentialResolutionError result = provider.getCredentials();
    test:assertTrue(result is CredentialResolutionError);
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testAllClientSettingsTogether() returns error? {
    CredentialProvider provider = check new (assumeRoleConfig(MOCK_STS_ROOT_ENDPOINT),
        secureSocket = {verifyHostName: false},
        timeout = 5,
        retryConfig = {count: 2, interval: 0.01, maxWaitInterval: 0.1, statusCodes: [429]},
        poolConfig = {maxActiveConnections: 5, waitTime: 2, minEvictableIdleTime: 30}
    );
    Credentials credentials = check provider.getCredentials();
    test:assertEquals(credentials.accessKeyId, ROOT_KEY_PREFIX + "AssumeRole");
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testClientSettingsAreIgnoredByStaticCredentials() returns error? {
    CredentialProvider provider = check new (staticAuth, proxy = {host: "localhost", port: 1}, timeout = 5);
    Credentials credentials = check provider.getCredentials();
    test:assertEquals(credentials.accessKeyId, dummyAccessKeyId);
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testBoundaryValuesAreAccepted() returns error? {
    CredentialProvider provider = check new (staticAuth, timeout = 0.001, retryConfig = {count: 100},
        poolConfig = {waitTime: 0.001, minEvictableIdleTime: 0.001});
    check provider.close();
    provider = check new (staticAuth, retryConfig = {count: 0});
    check provider.close();
}

@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testClientKeyIsAccepted() returns error? {
    // Made with openssl (self-signed, CN=test-client, valid for 100 years); the password is `changeit`
    CredentialProvider provider = check new (staticAuth,
        secureSocket = {key: {path: "modules/auth/tests/resources/client.p12", password: "changeit"}});
    check provider.close();
    provider = check new (staticAuth, secureSocket = {
        enable: false,
        key: {certFile: "modules/auth/tests/resources/client.pem", keyFile: "modules/auth/tests/resources/client-key.pem"}
    });
    check provider.close();
}

type ProviderInit function () returns CredentialProvider|CredentialResolutionError;

type InvalidSettingCase [ProviderInit, string];

// Each case creates a provider that does no network call, so only the validation of the setting can fail.
function invalidClientSettingCases() returns map<InvalidSettingCase> => {
    "proxy port zero": [() => new (staticAuth, proxy = {host: "proxy", port: 0}), "'port'"],
    "proxy port too large": [() => new (staticAuth, proxy = {host: "proxy", port: 70000}), "70000"],
    "proxy empty host": [() => new (staticAuth, proxy = {host: "", port: 3128}), "'host'"],
    "missing certificate file": [
        () => new (staticAuth, secureSocket = {cert: "modules/auth/tests/resources/missing.pem"}),
        "missing.pem"
    ],
    "certificate that is not a certificate": [
        () => new (staticAuth, secureSocket = {cert: "modules/auth/tests/resources/credentials"}),
        "credentials"
    ],
    "missing trust store": [
        () => new (staticAuth,
            secureSocket = {cert: {path: "modules/auth/tests/resources/missing.p12", password: "x"}}),
        "missing.p12"
    ],
    "proxy password without user name": [
        () => new (staticAuth, proxy = {host: "proxy", port: 3128, password: "secret"}),
        "'password' requires 'userName'"
    ],
    "trust store without certificates": [
        // Made with: openssl pkcs12 -export -nokeys -in server.pem -out nokeys-truststore.p12 -passout pass:changeit
        () => new (staticAuth, secureSocket = {
            cert: {path: "modules/auth/tests/resources/nokeys-truststore.p12", password: "changeit"}
        }),
        "does not contain any certificate"
    ],
    "sub-millisecond timeout": [() => new (staticAuth, timeout = 0.0005), "timeout"],
    "sub-millisecond pool wait time": [() => new (staticAuth, poolConfig = {waitTime: 0.0005}), "waitTime"],
    "sub-millisecond pool idle time": [
        () => new (staticAuth, poolConfig = {minEvictableIdleTime: 0.0005}),
        "minEvictableIdleTime"
    ],
    "retry count above 100": [() => new (staticAuth, retryConfig = {count: 101}), "between 0 and 100"],
    "retry count of the maximum int": [() => new (staticAuth, retryConfig = {count: 2147483647}), "2147483647"],
    "missing client key store": [
        () => new (staticAuth, secureSocket = {key: {path: "modules/auth/tests/resources/missing.p12", password: "x"}}),
        "missing.p12"
    ],
    "wrong client key store password": [
        () => new (staticAuth,
            secureSocket = {key: {path: "modules/auth/tests/resources/client.p12", password: "wrong"}}),
        "password is incorrect"
    ],
    "client key store without a private key": [
        () => new (staticAuth, secureSocket = {
            key: {path: "modules/auth/tests/resources/nokeys-truststore.p12", password: "changeit"}
        }),
        "does not contain a private key"
    ],
    "missing client key file": [
        () => new (staticAuth, secureSocket = {
            key: {certFile: "modules/auth/tests/resources/client.pem", keyFile: "modules/auth/tests/resources/no.pem"}
        }),
        "no.pem"
    ],
    "zero timeout": [() => new (staticAuth, timeout = 0), "timeout"],
    "negative timeout": [() => new (staticAuth, timeout = -3), "timeout"],
    "negative retry count": [() => new (staticAuth, retryConfig = {count: -1}), "'count'"],
    "negative retry interval": [() => new (staticAuth, retryConfig = {count: 1, interval: -1}), "interval"],
    "interval above the maximum": [
        () => new (staticAuth, retryConfig = {count: 1, interval: 5, maxWaitInterval: 1}),
        "maxWaitInterval"
    ],
    "invalid retry status code": [() => new (staticAuth, retryConfig = {count: 1, statusCodes: [42]}), "42"],
    "zero pool size": [() => new (staticAuth, poolConfig = {maxActiveConnections: 0}), "maxActiveConnections"],
    "negative pool wait time": [() => new (staticAuth, poolConfig = {waitTime: -1}), "waitTime"]
};

@test:Config {
    groups: ["credentialProvider", "clientConfig"],
    dataProvider: invalidClientSettingCases
}
function testInvalidClientSettingsFailAtInit(ProviderInit createProvider, string expectedInMessage)
        returns error? {
    // Even a source that makes no network call validates the settings at init
    CredentialProvider|CredentialResolutionError provider = createProvider();
    if provider is CredentialProvider {
        check provider.close();
        test:assertFail("expected an error for the invalid setting");
    }
    // As for every credential error, the message names the action and the cause says what is wrong
    error? cause = provider.cause();
    string causeMessage = cause is error ? cause.message() : "";
    test:assertTrue(causeMessage.includes(expectedInMessage),
        string `expected '${expectedInMessage}' in the cause: ${causeMessage}`);
}

// The forms that pass the client configuration to `init`. Each one proves that the value arrives: through the
// proxy the unresolvable STS host is reached, and an invalid value is rejected. (`...[config]` is not among them:
// Ballerina 2201.14.0 accepts it but drops the record, and `...config` does not compile.)
@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testClientConfigPassedAsNamedArgumentsPositionallyAndByParameterName() returns error? {
    aws:ClientConfig viaProxy = {proxy: {host: "localhost", port: MOCK_STS_PORT}};
    CredentialProvider named = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT),
        proxy = {host: "localhost", port: MOCK_STS_PORT});
    CredentialProvider positional = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT), viaProxy);
    CredentialProvider byName = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT), clientConfig = viaProxy);
    foreach CredentialProvider provider in [named, positional, byName] {
        Credentials credentials = check provider.getCredentials();
        test:assertEquals(credentials.accessKeyId, PROXIED_KEY_PREFIX + "AssumeRole");
        check provider.close();
    }
    aws:ClientConfig invalid = {timeout: 0};
    test:assertTrue(new CredentialProvider(staticAuth, timeout = 0) is CredentialResolutionError);
    test:assertTrue(new CredentialProvider(staticAuth, invalid) is CredentialResolutionError);
    test:assertTrue(new CredentialProvider(staticAuth, clientConfig = invalid) is CredentialResolutionError);
}

// The example of the `init` documentation: the settings built as typed values, then passed as named arguments or
// as one `aws:ClientConfig` value.
@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testDocumentedTypedSettingsExample() returns error? {
    aws:ProxyConfig proxy = {host: "localhost", port: MOCK_STS_PORT};
    aws:ClientSecureSocket secureSocket = {verifyHostName: true};
    CredentialProvider p1 = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT), proxy = proxy,
        secureSocket = secureSocket, timeout = 10);
    aws:ClientConfig clientConfig = {proxy: proxy, secureSocket: secureSocket, timeout: 10};
    CredentialProvider p2 = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT), clientConfig);
    foreach CredentialProvider provider in [p1, p2] {
        Credentials credentials = check provider.getCredentials();
        test:assertEquals(credentials.accessKeyId, PROXIED_KEY_PREFIX + "AssumeRole");
        check provider.close();
    }
}

// The provider logs no warning for a disabled TLS check: the connector that creates it calls
// aws:logInsecureClientConfig with its own name.
@test:Config {
    groups: ["credentialProvider", "clientConfig"]
}
isolated function testInsecureSecureSocketIsNotLoggedByProvider() returns error? {
    string logFile = "target/provider-tls-warning-test.log";
    check log:setOutputFile(logFile, log:OVERWRITE);
    CredentialProvider insecure = check new (assumeRoleConfig(UNRESOLVABLE_STS_ENDPOINT),
        proxy = {host: "localhost", port: MOCK_STS_PORT}, secureSocket = {enable: false});
    CredentialProvider noHostNameCheck = check new (staticAuth, secureSocket = {verifyHostName: false});
    CredentialProvider|CredentialResolutionError failed = new (staticAuth, timeout = 0,
        secureSocket = {enable: false});
    test:assertTrue(failed is CredentialResolutionError);
    string[] lines = from string line in check io:fileReadLines(logFile)
        where line.includes("secureSocket")
        select line;
    test:assertEquals(lines.length(), 0, lines.toString());
    check insecure.close();
    check noHostNameCheck.close();
}
