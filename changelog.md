# Change Log
This file contains all the notable changes done to the Ballerina AWS package through the releases.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## Unreleased

### Fixed
- Bundle commons-codec, which the AWS SDK's Apache HTTP client needs to send proxy credentials. Without it, a call through a proxy with `userName` failed with `NoClassDefFoundError`

## [1.2.1] - 2026-12-15

### Changed
- `auth:CredentialProvider` no longer logs the warning for a disabled TLS check (`secureSocket.enable` or `secureSocket.verifyHostName` set to `false`). The connector that creates the provider calls `aws:logInsecureClientConfig` with its own name, so the warning is logged under the connector's module, for every credential source. Code that creates an `auth:CredentialProvider` directly calls `aws:logInsecureClientConfig` itself to keep the warning

### Fixed
- Log the warning of `aws:logInsecureClientConfig` under the connector's module (`ballerinax/aws.s3` for the client name `aws.s3`) instead of `ballerinax/aws`, so that a per-module log level in `Config.toml` applies to one connector

## [1.2.0] - 2026-12-10

### Added
- Add the `aws:ProxyConfig`, `aws:ClientSecureSocket`, `aws:RetryConfig` and `aws:PoolConfig` types for the HTTP client configurations of AWS connectors (proxy, additional trusted certificates, retries and connection pool; timeouts are plain `decimal` seconds)
- Add the `aws:ClientConfig` record (`proxy`, `secureSocket`, `timeout`, `retryConfig`, `poolConfig`) that connectors include in their `ConnectionConfig`
- Add `secureSocket.key` (`crypto:KeyStore|aws:CertKey`) to `aws:ClientSecureSocket` for mutual TLS
- Add the `proxy`, `secureSocket`, `timeout`, `retryConfig` and `poolConfig` parameters (as `*aws:ClientConfig`) to `auth:CredentialProvider` so that the STS, SSO and SSO-OIDC calls of assume-role, web identity and IAM Identity Center credentials honour them. They are validated at initialization
- The back-off of `aws:RetryConfig` waits a random time between half and the full value of `interval` x 2^(n-1) before retry n (capped at `maxWaitInterval`, default 60 s) when `interval` or `maxWaitInterval` is set (with only `count` the AWS SDK default back-off stays), and throttling errors such as S3 `SlowDown` back off the same way but start from at least 1 s (still capped at `maxWaitInterval`)
- Add the Java helpers `ClientSettings` and `ClientConfigUtils` that connectors use to apply the same settings to their AWS SDK clients. `ClientSettings` is created with `ClientSettings.from(BMap)` only, so that its internals can evolve without breaking connectors

### Changed
- Reject at initialization a proxy `password` without `userName`, a `timeout`, `poolConfig.waitTime` or `poolConfig.minEvictableIdleTime` below 0.001 seconds (a zero value would mean no timeout), a `retryConfig.count` outside 0-100, and a trust store without any certificate (such as a PKCS12 file made with `openssl pkcs12 -export -nokeys`)
- Add `aws:logInsecureClientConfig`, which logs a warning with `ballerina/log`, naming the client, for `secureSocket.enable = false` or `verifyHostName = false`; `auth:CredentialProvider` calls it in `init` and connectors call it once in their own `init`
- Mask the proxy and trust store passwords when `ClientSettings` is printed
- Upgrade the AWS SDK for Java to 2.42.0

### Fixed
- Close the STS, SSO and SSO-OIDC clients (and their HTTP connections) that `auth:CredentialProvider` builds when it is closed; the SDK providers closed only their own refresh thread

## [1.1.1] - 2026-10-27

### Fixed
- [[9346] Fix the path of a custom STS endpoint being dropped from assume-role and web identity requests](https://github.com/ballerina-platform/ballerina-library/issues/9346)

## [1.1.0] - 2026-10-14

### Added
- Add custom STS endpoint support for assume-role and web identity credentials
- Add custom SSO and SSO-OIDC endpoint support for IAM Identity Center credentials

### Changed
- Reject custom endpoints that are not absolute http/https URLs at client initialization instead of failing on the first request

## [1.0.2] - 2026-09-03

### Fixed
- Fix the documented resolution order of the default credential provider chain

## [1.0.1] - 2026-08-04

### Fixed
- Add IAM credential setup steps and fix broken links in the documentation
