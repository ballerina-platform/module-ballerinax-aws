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
import ballerina/crypto;

# AWS regions.
public enum Region {
    AF_SOUTH_1 = "af-south-1",
    AP_EAST_1 = "ap-east-1",
    AP_EAST_2 = "ap-east-2",
    AP_NORTHEAST_1 = "ap-northeast-1",
    AP_NORTHEAST_2 = "ap-northeast-2",
    AP_NORTHEAST_3 = "ap-northeast-3",
    AP_SOUTH_1 = "ap-south-1",
    AP_SOUTH_2 = "ap-south-2",
    AP_SOUTHEAST_1 = "ap-southeast-1",
    AP_SOUTHEAST_2 = "ap-southeast-2",
    AP_SOUTHEAST_3 = "ap-southeast-3",
    AP_SOUTHEAST_4 = "ap-southeast-4",
    AP_SOUTHEAST_5 = "ap-southeast-5",
    AP_SOUTHEAST_6 = "ap-southeast-6",
    AP_SOUTHEAST_7 = "ap-southeast-7",
    AWS_GLOBAL = "aws-global",
    AWS_CN_GLOBAL = "aws-cn-global",
    AWS_US_GOV_GLOBAL = "aws-us-gov-global",
    AWS_ISO_GLOBAL = "aws-iso-global",
    AWS_ISO_B_GLOBAL = "aws-iso-b-global",
    AWS_ISO_E_GLOBAL = "aws-iso-e-global",
    AWS_ISO_F_GLOBAL = "aws-iso-f-global",
    CA_CENTRAL_1 = "ca-central-1",
    CA_WEST_1 = "ca-west-1",
    CN_NORTH_1 = "cn-north-1",
    CN_NORTHWEST_1 = "cn-northwest-1",
    EU_CENTRAL_1 = "eu-central-1",
    EU_CENTRAL_2 = "eu-central-2",
    EU_NORTH_1 = "eu-north-1",
    EU_SOUTH_1 = "eu-south-1",
    EU_SOUTH_2 = "eu-south-2",
    EU_WEST_1 = "eu-west-1",
    EU_WEST_2 = "eu-west-2",
    EU_WEST_3 = "eu-west-3",
    EU_ISOE_WEST_1 = "eu-isoe-west-1",
    EUSC_DE_EAST_1 = "eusc-de-east-1",
    IL_CENTRAL_1 = "il-central-1",
    ME_CENTRAL_1 = "me-central-1",
    ME_SOUTH_1 = "me-south-1",
    MX_CENTRAL_1 = "mx-central-1",
    SA_EAST_1 = "sa-east-1",
    US_EAST_1 = "us-east-1",
    US_EAST_2 = "us-east-2",
    US_GOV_EAST_1 = "us-gov-east-1",
    US_GOV_WEST_1 = "us-gov-west-1",
    US_ISO_EAST_1 = "us-iso-east-1",
    US_ISO_WEST_1 = "us-iso-west-1",
    US_ISOB_EAST_1 = "us-isob-east-1",
    US_ISOB_WEST_1 = "us-isob-west-1",
    US_ISOF_EAST_1 = "us-isof-east-1",
    US_ISOF_SOUTH_1 = "us-isof-south-1",
    US_WEST_1 = "us-west-1",
    US_WEST_2 = "us-west-2"
}

# Endpoint resolution options.
public type EndpointConfig record {|
    # Use the FIPS 140-validated endpoint variant (`{service}-fips.{region}...`)
    boolean fips = false;
    # Use the dualstack (IPv4/IPv6) endpoint variant (`...api.aws`)
    boolean dualstack = false;
    # Full endpoint URL override (e.g. `http://localhost:4566`). When set,
    # all other options are ignored and the value is returned as given
    string customEndpoint?;
|};

# Forward (HTTP) proxy that the HTTP clients built by this package and its connectors (the service client and the
# STS, SSO and SSO-OIDC clients of the credential provider) route their traffic through. When set, it takes
# precedence over the `HTTP_PROXY`/`HTTPS_PROXY`/`NO_PROXY` environment variables and the
# `http.proxyHost` family of JVM system properties, which are then ignored for those clients.
# All their requests, including those to a custom endpoint, go through the proxy. It does not reach the STS and SSO
# calls the AWS SDK makes on its own for credentials discovered from environment variables or profile files, and
# it must allow the STS and SSO hosts of the credential source in use
public type ProxyConfig record {|
    # Host name or IP address of the proxy
    string host;
    # Port of the proxy
    int port;
    # User name for proxy authentication
    string userName?;
    # Password for proxy authentication. It requires `userName`
    string password?;
|};

# A PEM client certificate and its PKCS#8 PEM private key, for mutual TLS. Same shape as `http:CertKey`.
public type CertKey record {|
    # Path of the PEM certificate file (the client certificate, followed by its chain if any)
    string certFile;
    # Path of the PKCS#8 PEM private key file (`-----BEGIN PRIVATE KEY-----` or `-----BEGIN ENCRYPTED PRIVATE KEY-----`)
    string keyFile;
    # Password of an encrypted private key
    string keyPassword?;
|};

# TLS trust settings for the connection to the AWS service (or the proxy/gateway in front
# of it). Certificates configured here are added to the JVM's default trust anchors; they
# do not replace them.
public type ClientSecureSocket record {|
    # Enable certificate validation. When `false`, every server certificate is trusted and the
    # host name is not verified, for the service calls and for the STS, SSO and SSO-OIDC credential calls alike. A
    # warning is logged once per client (see `logInsecureClientConfig`). Never use this in production, only for local
    # development and testing
    boolean enable = true;
    # Additional trusted certificates: either the path to a PEM (or DER) certificate file
    # holding one or more CA or server certificates, or a trust store (PKCS12 or JKS) given as `{path, password}`.
    # A trust store must contain at least one certificate; a PKCS12 file created with
    # `openssl pkcs12 -export -nokeys` is read as empty by Java, so use a PEM file or `keytool -importcert` instead
    crypto:TrustStore|string cert?;
    # The client private key and certificate for mutual TLS, presented when the server asks for a client certificate:
    # either a key store (PKCS12 or JKS) given as `{path, password}`, or a PEM certificate file and a PKCS#8 PEM private
    # key file given as an `aws:CertKey` (`{certFile, keyFile, keyPassword?}`); use `openssl pkcs8 -topk8` to convert
    # other key formats.
    # It is validated at initialization (a missing file, a wrong password or a store without a private key are
    # rejected) and applies even when `enable` is `false`
    crypto:KeyStore|CertKey key?;
    # Verify that the server certificate matches the host name of the request. Setting it to `false` logs a
    # warning once per client (see `logInsecureClientConfig`), because a certificate issued for another host is then
    # accepted
    boolean verifyHostName = true;
|};

# Retry settings. The AWS SDK already retries transient failures by default; this tunes how many times and how
# long to wait between the attempts.
public type RetryConfig record {|
    # Maximum number of retries after the first attempt, from `0` to `100`. `0` disables retries. The AWS SDK's retry
    # token bucket (500 tokens per client, 5 per retry, refilled by successful calls) can stop the retries earlier,
    # for example when many calls fail at the same time
    int count;
    # Base wait between attempts, in seconds. The wait before retry n is random, between half and the full value of
    # `interval` x 2^(n-1) (exponential back-off with half jitter), capped at `maxWaitInterval`. Throttling errors
    # (such as S3 `SlowDown`) back off the same way but start from at least 1 s, like the AWS SDK default, so a short
    # `interval` does not hit a throttled service again after a few milliseconds. Defaults to 0.1 s when
    # `maxWaitInterval` is set. If neither `interval` nor `maxWaitInterval`
    # is set, the AWS SDK's default back-off applies. An `interval` above 60 s without `maxWaitInterval` raises the
    # cap to that interval
    decimal interval?;
    # Upper limit of the wait between two attempts, in seconds. Defaults to 60 s when `interval` is set. If neither
    # is set, the AWS SDK's default back-off applies
    decimal maxWaitInterval?;
    # HTTP status codes to retry in addition to the ones the SDK retries by default. They apply to HTTP error
    # responses from the service; connection-level failures follow the SDK's default retry conditions
    int[] statusCodes?;
|};

# Connection pool settings. Settings that are not set keep the AWS SDK defaults.
public type PoolConfig record {|
    # Maximum number of concurrent connections
    int maxActiveConnections?;
    # Maximum time to wait for a free connection from the pool, in seconds (at least 0.001)
    decimal waitTime?;
    # Time after which an idle connection is closed, in seconds (at least 0.001)
    decimal minEvictableIdleTime?;
|};

# The HTTP client configuration shared by the AWS connectors and by the `auth:CredentialProvider`. Connectors include it
# in their `ConnectionConfig` (`*aws:ClientConfig;`) and pass the same values to the credential provider. A field that
# is not set keeps the AWS SDK default.
public type ClientConfig record {|
    # Forward proxy for the HTTP traffic
    ProxyConfig proxy?;
    # TLS settings of the connection
    ClientSecureSocket secureSocket?;
    # Connection and socket (read) timeout, in seconds, at least 0.001 (a zero timeout would mean no timeout). The AWS
    # SDK defaults apply when it is not set
    decimal timeout?;
    # Retry settings
    RetryConfig retryConfig?;
    # Connection pool settings
    PoolConfig poolConfig?;
|};
