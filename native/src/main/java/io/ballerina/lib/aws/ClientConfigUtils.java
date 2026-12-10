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

import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.awscore.client.builder.AwsSyncClientBuilder;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.SdkServiceException;
import software.amazon.awssdk.http.TlsKeyManagersProvider;
import software.amazon.awssdk.http.TlsTrustManagersProvider;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.apache.ProxyConfiguration;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.retries.api.BackoffStrategy;
import software.amazon.awssdk.retries.api.RetryStrategy;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.PrivateKey;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Applies the shared client settings ({@link ClientSettings}) to AWS SDK service client builders.
 * <p>
 * Connectors call {@link #applyClientConfig} on their service client builder before {@code build()}, and the
 * auth providers call it for the STS, SSO and SSO-OIDC clients they create, so every client on the path honours
 * the same proxy, TLS, timeout, retry and pool settings. The lower level entry points
 * ({@link #httpClientBuilder}, {@link #retryStrategy}) are public for connectors that configure a client by
 * other means.
 * <p>
 * The HTTP settings are applied by passing an {@link ApacheHttpClient.Builder} to the service client builder
 * (not a built client), so the SDK applies its own defaults for everything left unset and closes the HTTP client
 * together with the service client.
 */
public final class ClientConfigUtils {

    private static final Duration DEFAULT_BASE_DELAY = Duration.ofMillis(100);
    private static final Duration THROTTLING_MIN_BASE_DELAY = Duration.ofSeconds(1);
    private static final Duration DEFAULT_MAX_BACKOFF = Duration.ofSeconds(60);

    private ClientConfigUtils() {
    }

    /**
     * Applies the settings to a synchronous AWS client builder: proxy, TLS, timeouts and connection pool go to
     * its Apache HTTP client, the retry settings to its override configuration (merged into, not replacing, any
     * override already set, such as execution interceptors). Settings that are not set keep the SDK defaults,
     * and the builder is left untouched when nothing is set.
     *
     * @param builder  the service client builder (e.g. {@code S3Client.builder()})
     * @param settings the client settings
     * @param <B>      the builder type
     * @throws IllegalArgumentException if a certificate file or trust store cannot be read or parsed
     */
    public static <B extends AwsClientBuilder<B, ?> & AwsSyncClientBuilder<B, ?>> void applyClientConfig(
            B builder, ClientSettings settings) {
        if (settings == null) {
            return;
        }
        httpClientBuilder(settings).ifPresent(builder::httpClientBuilder);
        retryStrategy(settings).ifPresent(strategy -> {
            ClientOverrideConfiguration current = builder.overrideConfiguration();
            builder.overrideConfiguration(current.toBuilder().retryStrategy(strategy).build());
        });
    }

    /**
     * Checks the settings that can fail at load time, without building a client: reads the additional
     * certificate file or trust store so that a bad one is reported early.
     *
     * @param settings the client settings
     * @throws IllegalArgumentException if a certificate file or trust store cannot be read or parsed
     */
    public static void validate(ClientSettings settings) {
        if (settings == null || settings.secureSocket() == null) {
            return;
        }
        ClientSettings.SecureSocket secureSocket = settings.secureSocket();
        // The client key applies even when server validation is disabled
        keyManagers(secureSocket.key());
        if (!secureSocket.enable()) {
            return;
        }
        if (secureSocket.certFile() != null) {
            loadPem(secureSocket.certFile());
        } else if (secureSocket.trustStoreFile() != null) {
            loadTrustStore(secureSocket.trustStoreFile(), secureSocket.trustStorePassword());
        }
    }

    /**
     * Creates the Apache HTTP client builder for the proxy, TLS, timeout and pool settings.
     *
     * @param settings the client settings
     * @return the configured builder, or empty when none of those settings is set so the caller keeps the SDK
     *         defaults
     * @throws IllegalArgumentException if a certificate file or trust store cannot be read or parsed
     */
    public static Optional<ApacheHttpClient.Builder> httpClientBuilder(ClientSettings settings) {
        if (settings == null || !settings.hasHttpClientSettings()) {
            return Optional.empty();
        }
        ApacheHttpClient.Builder builder = ApacheHttpClient.builder();
        if (settings.proxy() != null) {
            builder.proxyConfiguration(proxyConfiguration(settings.proxy()));
        }
        if (settings.secureSocket() != null) {
            applySecureSocket(builder, settings.secureSocket());
        }
        if (settings.timeout() != null) {
            builder.connectionTimeout(settings.timeout());
            builder.socketTimeout(settings.timeout());
        }
        ClientSettings.Pool pool = settings.pool();
        if (pool != null) {
            if (pool.maxActiveConnections() != null) {
                builder.maxConnections(pool.maxActiveConnections());
            }
            if (pool.waitTime() != null) {
                builder.connectionAcquisitionTimeout(pool.waitTime());
            }
            if (pool.minEvictableIdleTime() != null) {
                builder.connectionMaxIdleTime(pool.minEvictableIdleTime());
            }
        }
        return Optional.of(builder);
    }

    /**
     * Builds the SDK retry strategy: the standard strategy with {@code count + 1} attempts, exponential back-off
     * from {@code interval} up to {@code maxWaitInterval}, and the configured status codes retried in addition
     * to the SDK's own retryable errors. The status codes apply to HTTP error responses from the service;
     * connection-level failures follow the SDK's default retry conditions.
     * <p>
     * The wait before retry n is random, between half and the full value of {@code interval x 2^(n-1)}
     * (half jitter), capped at {@code maxWaitInterval}. Throttling errors (such as
     * S3 {@code SlowDown}) use a separate back-off with a base of at least one second, like the SDK default
     * (1 s): half jitter on {@code max(interval, 1 s)}, bounded by {@code maxWaitInterval}. A short {@code interval}
     * therefore does not make a throttled service get hit again after a few milliseconds. The defaults are 0.1 s
     * and 60 s; when neither is set the SDK defaults stay untouched. A lone {@code interval} above 60 s raises the
     * cap to that interval.
     *
     * @param settings the client settings
     * @return the strategy, or empty when no retry setting is set
     */
    public static Optional<RetryStrategy> retryStrategy(ClientSettings settings) {
        if (settings == null || settings.retry() == null) {
            return Optional.empty();
        }
        ClientSettings.Retry retry = settings.retry();
        StandardRetryStrategy.Builder strategy = AwsRetryStrategy.standardRetryStrategy().toBuilder()
                .maxAttempts(retry.count() + 1);
        if (retry.interval() != null || retry.maxWaitInterval() != null) {
            Duration base = retry.interval() != null ? retry.interval()
                    : min(DEFAULT_BASE_DELAY, retry.maxWaitInterval());
            Duration max = retry.maxWaitInterval() != null ? retry.maxWaitInterval()
                    : max(DEFAULT_MAX_BACKOFF, retry.interval());
            BackoffStrategy backoff = BackoffStrategy.exponentialDelayHalfJitter(base, max);
            strategy.backoffStrategy(backoff);
            Duration throttlingBase = min(max(base, THROTTLING_MIN_BASE_DELAY), max);
            strategy.throttlingBackoffStrategy(BackoffStrategy.exponentialDelayHalfJitter(throttlingBase, max));
        }
        if (!retry.statusCodes().isEmpty()) {
            Set<Integer> codes = Set.copyOf(retry.statusCodes());
            strategy.retryOnException(t -> t instanceof SdkServiceException e && codes.contains(e.statusCode()));
        }
        return Optional.of(strategy.build());
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static Duration max(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    /**
     * Builds the SDK proxy configuration. The explicit proxy wins over the environment and JVM
     * system properties, which are switched off so that {@code NO_PROXY}/{@code http.nonProxyHosts}
     * cannot silently bypass the configured proxy.
     */
    static ProxyConfiguration proxyConfiguration(ClientSettings.Proxy proxy) {
        String host = proxy.host();
        ProxyConfiguration.Builder builder = ProxyConfiguration.builder()
                .endpoint(URI.create("http://" + (host.contains(":") && !host.startsWith("[")
                        ? "[" + host + "]" : host) + ":" + proxy.port()))
                .useSystemPropertyValues(false)
                .useEnvironmentVariableValues(false);
        if (proxy.userName() != null) {
            // Send the credentials with the first request instead of waiting for a 407 challenge
            builder.preemptiveBasicAuthenticationEnabled(true);
            builder.username(proxy.userName());
            if (proxy.password() != null) {
                builder.password(proxy.password());
            }
        }
        return builder.build();
    }

    private static void applySecureSocket(ApacheHttpClient.Builder builder,
                                          ClientSettings.SecureSocket secureSocket) {
        boolean verifyHostName = secureSocket.verifyHostName();
        KeyManager[] keyManagers = keyManagers(secureSocket.key());
        X509TrustManager trustManager;
        if (!secureSocket.enable()) {
            // aws:logInsecureClientConfig warns about this on the Ballerina side
            trustManager = new TrustAllManager();
            verifyHostName = false;
        } else if (secureSocket.certFile() != null || secureSocket.trustStoreFile() != null) {
            KeyStore extra = secureSocket.certFile() != null ? loadPem(secureSocket.certFile())
                    : loadTrustStore(secureSocket.trustStoreFile(), secureSocket.trustStorePassword());
            trustManager = new CompositeTrustManager(trustManagerOf(null), trustManagerOf(extra));
        } else {
            trustManager = null;
        }
        if (verifyHostName) {
            if (trustManager != null) {
                TrustManager[] managers = {trustManager};
                builder.tlsTrustManagersProvider((TlsTrustManagersProvider) () -> managers);
            }
            if (keyManagers != null) {
                builder.tlsKeyManagersProvider((TlsKeyManagersProvider) () -> keyManagers);
            }
            return;
        }
        // The SDK's default socket factory always verifies host names and exposes no switch,
        // so supply our own with the no-op verifier.
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagers, trustManager == null ? null : new TrustManager[]{trustManager}, null);
            builder.socketFactory(new SSLConnectionSocketFactory(sslContext, NoopHostnameVerifier.INSTANCE));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to initialize the TLS context: " + e.getMessage(), e);
        }
    }

    /**
     * Key managers presenting the client certificate for mutual TLS, or {@code null} without a client key. Fails
     * when a file is missing, a password is wrong or there is no private key.
     */
    private static KeyManager[] keyManagers(ClientSettings.ClientKey key) {
        if (key == null) {
            return null;
        }
        KeyStore keyStore;
        char[] password;
        if (key.keyStoreFile() != null) {
            keyStore = loadKeyStore(key.keyStoreFile(), key.keyStorePassword());
            password = key.keyStorePassword().toCharArray();
            try {
                boolean hasPrivateKey = false;
                for (String alias : Collections.list(keyStore.aliases())) {
                    hasPrivateKey |= keyStore.isKeyEntry(alias);
                }
                if (!hasPrivateKey) {
                    throw new IllegalArgumentException("The key store '" + key.keyStoreFile()
                            + "' does not contain a private key; 'key' needs a key store with the client private "
                            + "key and certificate");
                }
            } catch (KeyStoreException e) {
                throw new IllegalArgumentException("Failed to read the key store '" + key.keyStoreFile() + "': "
                        + e.getMessage(), e);
            }
        } else {
            password = "ballerina".toCharArray();
            keyStore = pemKeyStore(key, password);
        }
        try {
            KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore, password);
            return factory.getKeyManagers();
        } catch (UnrecoverableKeyException e) {
            throw new IllegalArgumentException(key.keyStoreFile() != null
                    ? "Failed to use the private key of the key store '" + key.keyStoreFile()
                            + "': the key password differs from the key store password"
                    : "Failed to use the private key '" + key.keyFile() + "'", e);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to initialize the client key: " + e.getMessage(), e);
        }
    }

    private static KeyStore loadKeyStore(String path, String password) {
        if (!Files.isRegularFile(Paths.get(path))) {
            throw new IllegalArgumentException("Failed to read the key store '" + path
                    + "': the file does not exist");
        }
        try {
            return KeyStore.getInstance(Paths.get(path).toFile(), password.toCharArray());
        } catch (IOException e) {
            if (e.getCause() instanceof UnrecoverableKeyException) {
                throw new IllegalArgumentException("Failed to open the key store '" + path
                        + "': the password is incorrect or the key store is corrupted", e);
            }
            throw new IllegalArgumentException("Failed to open the key store '" + path + "': " + e.getMessage()
                    + " (expected a PKCS12 or JKS key store)", e);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to open the key store '" + path + "': " + e.getMessage(), e);
        }
    }

    /**
     * An in-memory key store holding the PEM private key and certificate chain.
     */
    private static KeyStore pemKeyStore(ClientSettings.ClientKey key, char[] password) {
        KeyStore certs = loadPem(key.certFile());
        List<Certificate> chain = new ArrayList<>();
        try {
            // loadPem names the entries cert-0, cert-1, ... in file order
            List<String> aliases = Collections.list(certs.aliases());
            aliases.sort(java.util.Comparator.comparingInt(String::length).thenComparing(a -> a));
            for (String alias : aliases) {
                chain.add(certs.getCertificate(alias));
            }
        } catch (KeyStoreException e) {
            throw new IllegalArgumentException("Failed to read the certificate file '" + key.certFile() + "'", e);
        }
        PrivateKey privateKey = loadPrivateKey(key.keyFile(), key.keyPassword());
        try {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(null, null);
            keyStore.setKeyEntry("client", privateKey, password, chain.toArray(new Certificate[0]));
            return keyStore;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalArgumentException("The private key '" + key.keyFile() + "' does not fit the "
                    + "certificate '" + key.certFile() + "': " + e.getMessage(), e);
        }
    }

    /**
     * Reads a PKCS#8 PEM private key, encrypted or not. Other formats (such as the traditional
     * {@code BEGIN RSA PRIVATE KEY}) are rejected with the command that converts them.
     */
    private static PrivateKey loadPrivateKey(String path, String password) {
        String pem;
        try {
            pem = Files.readString(Paths.get(path), StandardCharsets.US_ASCII);
        } catch (NoSuchFileException e) {
            throw new IllegalArgumentException("Failed to read the private key file '" + path
                    + "': the file does not exist", e);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read the private key file '" + path + "': "
                    + e.getMessage(), e);
        }
        boolean encrypted = pem.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----");
        if (!encrypted && !pem.contains("-----BEGIN PRIVATE KEY-----")) {
            throw new IllegalArgumentException("The file '" + path + "' does not contain a PKCS#8 private key "
                    + "('-----BEGIN PRIVATE KEY-----'); convert other formats with 'openssl pkcs8 -topk8 -nocrypt'");
        }
        byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----(BEGIN|END)[A-Z ]+-----", ""));
        try {
            PKCS8EncodedKeySpec spec;
            if (encrypted) {
                if (password == null) {
                    throw new IllegalArgumentException("The private key '" + path
                            + "' is encrypted: 'keyPassword' is required");
                }
                EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(der);
                SecretKeyFactory secretKeys = SecretKeyFactory.getInstance(info.getAlgName());
                Cipher cipher = Cipher.getInstance(info.getAlgName());
                cipher.init(Cipher.DECRYPT_MODE, secretKeys.generateSecret(new PBEKeySpec(password.toCharArray())),
                        info.getAlgParameters());
                spec = info.getKeySpec(cipher);
            } else {
                spec = new PKCS8EncodedKeySpec(der);
            }
            for (String algorithm : List.of("RSA", "EC", "EdDSA", "DSA")) {
                try {
                    return KeyFactory.getInstance(algorithm).generatePrivate(spec);
                } catch (InvalidKeySpecException ignored) {
                    // try the next algorithm
                }
            }
            throw new IllegalArgumentException("The private key '" + path + "' has an unsupported key type");
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalArgumentException("Failed to read the private key '" + path + "'"
                    + (encrypted ? ": the 'keyPassword' is incorrect or the key is corrupted" : ": " + e.getMessage()),
                    e);
        }
    }

    private static KeyStore loadPem(String path) {
        Collection<? extends Certificate> certificates;
        try (InputStream in = Files.newInputStream(Paths.get(path))) {
            certificates = CertificateFactory.getInstance("X.509").generateCertificates(in);
        } catch (NoSuchFileException e) {
            throw new IllegalArgumentException("Failed to read the certificate file '" + path
                    + "': the file does not exist", e);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read the certificate file '" + path + "': "
                    + e.getMessage(), e);
        } catch (CertificateException e) {
            throw new IllegalArgumentException("Failed to parse the certificate file '" + path
                    + "': it is not a valid PEM/DER X.509 certificate file (" + e.getMessage() + ")", e);
        }
        if (certificates.isEmpty()) {
            throw new IllegalArgumentException("The certificate file '" + path
                    + "' does not contain any X.509 certificate");
        }
        try {
            KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
            keyStore.load(null, null);
            int index = 0;
            for (Certificate certificate : certificates) {
                keyStore.setCertificateEntry("cert-" + index++, certificate);
            }
            return keyStore;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalArgumentException("Failed to load the certificates from '" + path + "': "
                    + e.getMessage(), e);
        }
    }

    /**
     * Loads a PKCS12 or JKS trust store; the type is detected from the content.
     */
    private static KeyStore loadTrustStore(String path, String password) {
        Path file = Paths.get(path);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Failed to read the trust store '" + path
                    + "': the file does not exist");
        }
        try {
            KeyStore keyStore = KeyStore.getInstance(file.toFile(), password.toCharArray());
            requireCertificates(keyStore, path);
            return keyStore;
        } catch (IOException e) {
            // KeyStore reports a wrong password as an IOException caused by an UnrecoverableKeyException
            if (e.getCause() instanceof UnrecoverableKeyException) {
                throw new IllegalArgumentException("Failed to open the trust store '" + path
                        + "': the password is incorrect or the trust store is corrupted", e);
            }
            throw new IllegalArgumentException("Failed to open the trust store '" + path + "': "
                    + e.getMessage() + " (expected a PKCS12 or JKS trust store)", e);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to open the trust store '" + path + "': "
                    + e.getMessage(), e);
        }
    }

    /**
     * Fails when the user's trust store holds no certificate, which would silently add no trust anchor and surface
     * later as a confusing handshake failure. Counts the certificate entries and the certificates of key entries.
     * Java reads a PKCS12 file made with {@code openssl pkcs12 -export -nokeys} as an empty store.
     */
    private static void requireCertificates(KeyStore keyStore, String path) throws KeyStoreException {
        int certificates = 0;
        for (String alias : Collections.list(keyStore.aliases())) {
            if (keyStore.isCertificateEntry(alias)) {
                certificates++;
            } else if (keyStore.isKeyEntry(alias)) {
                Certificate[] chain = keyStore.getCertificateChain(alias);
                certificates += chain == null ? 0 : chain.length;
            }
        }
        if (certificates == 0) {
            throw new IllegalArgumentException("The trust store '" + path + "' does not contain any certificate. "
                    + "A PKCS12 file created with 'openssl pkcs12 -export -nokeys' is read as empty by Java; use a "
                    + "PEM certificate file as 'cert' instead, or create the trust store with 'keytool -importcert'");
        }
    }

    /**
     * Returns the X509 trust manager for the given store; {@code null} selects the JVM default trust anchors.
     */
    private static X509TrustManager trustManagerOf(KeyStore keyStore) {
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(keyStore);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager x509) {
                    return x509;
                }
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Failed to initialize the trust manager: " + e.getMessage(), e);
        }
        throw new IllegalArgumentException("No X509 trust manager is available");
    }

    /**
     * Trusts a chain when either the JVM default trust anchors or the configured certificates
     * accept it, i.e. the configured certificates are added to the defaults.
     */
    private static final class CompositeTrustManager implements X509TrustManager {
        private final List<X509TrustManager> delegates = new ArrayList<>();

        private CompositeTrustManager(X509TrustManager... managers) {
            delegates.addAll(List.of(managers));
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(chain, authType, true);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(chain, authType, false);
        }

        private void check(X509Certificate[] chain, String authType, boolean client) throws CertificateException {
            CertificateException first = null;
            for (X509TrustManager delegate : delegates) {
                try {
                    if (client) {
                        delegate.checkClientTrusted(chain, authType);
                    } else {
                        delegate.checkServerTrusted(chain, authType);
                    }
                    return;
                } catch (CertificateException e) {
                    if (first == null) {
                        first = e;
                    }
                }
            }
            throw first;
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> issuers = new ArrayList<>();
            for (X509TrustManager delegate : delegates) {
                issuers.addAll(List.of(delegate.getAcceptedIssuers()));
            }
            return issuers.toArray(new X509Certificate[0]);
        }
    }

    /**
     * Accepts every certificate. Only used when the user sets {@code enable = false}.
     */
    private static final class TrustAllManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
