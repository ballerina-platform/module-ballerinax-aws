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

import aws;

# A long-lived AWS credential provider which caches resolved
# credentials and refreshes expiring ones (STS, SSO, instance-profile)
# automatically.
public isolated class CredentialProvider {

    # Initializes the credential provider for the given configuration.
    # ```ballerina
    # auth:CredentialProvider credProvider = check new ({
    #   profileName: "default",
    #   credentialsFilePath: "~/.aws/credentials"
    # });
    # ```
    #
    # The optional `proxy`, `secureSocket`, `timeout`, `retryConfig` and `poolConfig` (the fields of `aws:ClientConfig`)
    # apply to the HTTP calls the provider itself makes (STS for assume-role and web identity, SSO and SSO-OIDC for
    # IAM Identity Center). STS/SSO calls that the AWS SDK makes for credentials it discovers from environment
    # variables or profile files (`DEFAULT_CREDENTIALS`, `ProfileAuthConfig`) do not use them. They are
    # validated here, so an invalid setting is reported at initialization and not on the first request.
    # ```ballerina
    # auth:CredentialProvider credProvider = check new (
    #   {roleArn: "arn:aws:iam::111111111111:role/app", sourceCredentials: auth:DEFAULT_CREDENTIALS},
    #   proxy = {host: "proxy.internal", port: 3128},
    #   secureSocket = {cert: "/etc/ssl/private-ca.pem"},
    #   timeout = 10
    # );
    # ```
    #
    # The settings can be built as typed values first and passed as named arguments, or together as one
    # `aws:ClientConfig` value. Spreading a record (`...cfg`) is not supported.
    # ```ballerina
    # aws:ProxyConfig proxy = {host: "proxy.internal", port: 3128};
    # aws:ClientSecureSocket secureSocket = {cert: "/etc/ssl/private-ca.pem"};
    # auth:CredentialProvider p1 = check new (authConfig, proxy = proxy, secureSocket = secureSocket, timeout = 10);
    #
    # aws:ClientConfig clientConfig = {proxy: proxy, secureSocket: secureSocket, timeout: 10};
    # auth:CredentialProvider p2 = check new (authConfig, clientConfig);
    # ```
    #
    # A `secureSocket` that turns off certificate validation or host name verification logs a warning (see
    # `aws:logInsecureClientConfig`).
    #
    # + config - The credential source configuration
    # + clientConfig - The HTTP client configuration (`proxy`, `secureSocket`, `timeout`, `retryConfig`, `poolConfig`)
    # of the provider's HTTP calls
    # + return - An `auth:CredentialResolutionError` if the configuration (including the client configuration) is
    # invalid, or `()`
    public isolated function init(AuthConfig config, *aws:ClientConfig clientConfig)
            returns CredentialResolutionError? {
        aws:logInsecureClientConfig(clientConfig?.secureSocket);
        return externInitProvider(self, config, clientConfig);
    }

    # Returns currently-valid credentials for signing a request. Fresh
    # credentials are served from the provider's in-memory cache; expiring
    # temporary credentials are renewed transparently before being returned.
    # ```ballerina
    # auth:Credentials credentials = check credProvider.getCredentials();
    # ```
    #
    # + return - The resolved `Credentials`, or an `auth:CredentialResolutionError` if the
    # configured source cannot supply credentials
    public isolated function getCredentials() returns Credentials|CredentialResolutionError {
        return externGetCredentials(self);
    }

    # Releases the resources held by the underlying credential provider
    # (background refresh threads, HTTP connections for STS/SSO). Call when the
    # provider is no longer needed
    # ```ballerina
    # check credProvider.close();
    # ```
    #
    # + return - An `auth:Error` if releasing the resources fails, or `()`
    public isolated function close() returns Error? {
        return externCloseProvider(self);
    }
}
