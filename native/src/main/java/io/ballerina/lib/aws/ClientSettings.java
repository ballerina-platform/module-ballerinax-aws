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

import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BArray;
import io.ballerina.runtime.api.values.BDecimal;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The five client settings of the shared {@code ballerinax/aws} package (the fields of {@code aws:ClientConfig}:
 * proxy, secureSocket, timeout, retryConfig, poolConfig) as validated Java values. Every component is {@code null}
 * when the user did not set it, in which case {@link ClientConfigUtils} leaves the AWS SDK default untouched.
 * <p>
 * Connectors create the settings with {@link #from(BMap)} (or use {@link #NONE}) and pass them to
 * {@link ClientConfigUtils#applyClientConfig} and the {@code ProviderFactory}; that is the whole public surface.
 * The constructor, the accessors and the nested value types are package-private so that the Java representation can
 * change (new settings are added over time) without breaking connectors that were compiled against an older version.
 * Code that needs specific values in tests either calls {@link #from(BMap)} or lives in this package.
 * <p>
 * The values are validated when the settings are created, so an invalid configuration fails at client
 * initialization and never on the first request. Certificate files are read later, by {@link ClientConfigUtils},
 * when the HTTP client is configured (also at initialization).
 */
public final class ClientSettings {

    /**
     * No setting is configured: every SDK default applies.
     */
    public static final ClientSettings NONE = new ClientSettings(null, null, null, null, null);

    /**
     * The largest accepted {@code retryConfig.count}. It is the number of retries a single call can make from a full
     * SDK retry token bucket (500 tokens, 5 per retry) when there is no other traffic; it is not a hard ceiling,
     * because the bucket can stop the retries earlier.
     */
    static final int MAX_RETRY_COUNT = 100;

    private static final BString PROXY = StringUtils.fromString("proxy");
    private static final BString SECURE_SOCKET = StringUtils.fromString("secureSocket");
    private static final BString TIMEOUT = StringUtils.fromString("timeout");
    private static final BString RETRY_CONFIG = StringUtils.fromString("retryConfig");
    private static final BString POOL_CONFIG = StringUtils.fromString("poolConfig");

    private static final BString HOST = StringUtils.fromString("host");
    private static final BString PORT = StringUtils.fromString("port");
    private static final BString USER_NAME = StringUtils.fromString("userName");
    private static final BString PASSWORD = StringUtils.fromString("password");
    private static final BString ENABLE = StringUtils.fromString("enable");
    private static final BString CERT = StringUtils.fromString("cert");
    private static final BString VERIFY_HOST_NAME = StringUtils.fromString("verifyHostName");
    private static final BString TRUST_STORE_PATH = StringUtils.fromString("path");
    private static final BString KEY = StringUtils.fromString("key");
    private static final BString CERT_FILE = StringUtils.fromString("certFile");
    private static final BString KEY_FILE = StringUtils.fromString("keyFile");
    private static final BString KEY_PASSWORD = StringUtils.fromString("keyPassword");
    private static final BString COUNT = StringUtils.fromString("count");
    private static final BString INTERVAL = StringUtils.fromString("interval");
    private static final BString MAX_WAIT_INTERVAL = StringUtils.fromString("maxWaitInterval");
    private static final BString STATUS_CODES = StringUtils.fromString("statusCodes");
    private static final BString MAX_ACTIVE_CONNECTIONS = StringUtils.fromString("maxActiveConnections");
    private static final BString WAIT_TIME = StringUtils.fromString("waitTime");
    private static final BString MIN_EVICTABLE_IDLE_TIME = StringUtils.fromString("minEvictableIdleTime");

    /**
     * Forward proxy settings.
     *
     * @param host     the proxy host
     * @param port     the proxy port
     * @param userName the proxy user name, or {@code null}
     * @param password the proxy password, or {@code null}
     */
    record Proxy(String host, int port, String userName, String password) {
        public Proxy {
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("Invalid proxy configuration: 'host' must not be empty");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException(
                        "Invalid proxy configuration: 'port' must be between 1 and 65535, but was " + port);
            }
            if (password != null && userName == null) {
                throw new IllegalArgumentException(
                        "Invalid proxy configuration: 'password' requires 'userName'");
            }
        }

        @Override
        public String toString() {
            return "Proxy[host=" + host + ", port=" + port + ", userName=" + userName + ", password="
                    + mask(password) + "]";
        }
    }

    /**
     * TLS settings. At most one of {@code certFile} and {@code trustStoreFile} is set.
     *
     * @param enable             {@code false} trusts every certificate and skips host name verification
     * @param certFile           path of a PEM (or DER) certificate file with additional trusted certificates, or
     *                           {@code null}
     * @param trustStoreFile     path of an additional PKCS12 or JKS trust store, or {@code null}
     * @param trustStorePassword the trust store password, or {@code null}
     * @param verifyHostName     {@code false} skips host name verification
     * @param key                the client key and certificate for mutual TLS, or {@code null}
     */
    record SecureSocket(boolean enable, String certFile, String trustStoreFile, String trustStorePassword,
                        boolean verifyHostName, ClientKey key) {
        SecureSocket(boolean enable, String certFile, String trustStoreFile, String trustStorePassword,
                     boolean verifyHostName) {
            this(enable, certFile, trustStoreFile, trustStorePassword, verifyHostName, null);
        }

        public SecureSocket {
            if (certFile != null && trustStoreFile != null) {
                throw new IllegalArgumentException(
                        "Invalid secureSocket configuration: 'cert' must be a path or a trust store, not both");
            }
        }

        @Override
        public String toString() {
            return "SecureSocket[enable=" + enable + ", certFile=" + certFile + ", trustStoreFile=" + trustStoreFile
                    + ", trustStorePassword=" + mask(trustStorePassword) + ", verifyHostName=" + verifyHostName + ", key="
                    + key + "]";
        }
    }

    /**
     * The client key for mutual TLS: either a key store ({@code keyStoreFile}, {@code keyStorePassword}) or a PEM
     * certificate file with a PEM private key file ({@code certFile}, {@code keyFile}, optional
     * {@code keyPassword}).
     *
     * @param keyStoreFile     path of a PKCS12 or JKS key store with the private key, or {@code null}
     * @param keyStorePassword the key store password, or {@code null}
     * @param certFile         path of the PEM client certificate (chain), or {@code null}
     * @param keyFile          path of the PEM private key (PKCS#8, optionally encrypted), or {@code null}
     * @param keyPassword      the password of an encrypted private key, or {@code null}
     */
    record ClientKey(String keyStoreFile, String keyStorePassword, String certFile, String keyFile,
                     String keyPassword) {
        @Override
        public String toString() {
            return "ClientKey[keyStoreFile=" + keyStoreFile + ", keyStorePassword=" + mask(keyStorePassword)
                    + ", certFile=" + certFile + ", keyFile=" + keyFile + ", keyPassword=" + mask(keyPassword) + "]";
        }
    }

    /**
     * Retry settings.
     *
     * @param count           the number of retries after the first attempt
     * @param interval        the initial back-off, or {@code null} for the SDK default
     * @param maxWaitInterval the back-off cap, or {@code null} for the SDK default
     * @param statusCodes     HTTP status codes to retry in addition to the SDK defaults
     */
    record Retry(int count, Duration interval, Duration maxWaitInterval, List<Integer> statusCodes) {
        public Retry {
            if (count < 0 || count > MAX_RETRY_COUNT) {
                throw new IllegalArgumentException("Invalid retryConfig: 'count' must be between 0 and "
                        + MAX_RETRY_COUNT + ", but was " + count);
            }
            requirePositive("retryConfig.interval", interval);
            requirePositive("retryConfig.maxWaitInterval", maxWaitInterval);
            if (interval != null && maxWaitInterval != null && interval.compareTo(maxWaitInterval) > 0) {
                throw new IllegalArgumentException(
                        "Invalid retryConfig: 'interval' must not be greater than 'maxWaitInterval'");
            }
            statusCodes = statusCodes == null ? List.of() : List.copyOf(statusCodes);
            for (int code : statusCodes) {
                if (code < 100 || code > 599) {
                    throw new IllegalArgumentException(
                            "Invalid retryConfig: 'statusCodes' must be HTTP status codes (100-599), but got " + code);
                }
            }
        }
    }

    /**
     * Connection pool settings.
     *
     * @param maxActiveConnections the maximum number of connections, or {@code null}
     * @param waitTime             how long to wait for a free connection, or {@code null}
     * @param minEvictableIdleTime how long a connection may stay idle before it is closed, or {@code null}
     */
    record Pool(Integer maxActiveConnections, Duration waitTime, Duration minEvictableIdleTime) {
        public Pool {
            if (maxActiveConnections != null && maxActiveConnections < 1) {
                throw new IllegalArgumentException("Invalid poolConfig: 'maxActiveConnections' must be positive, "
                        + "but was " + maxActiveConnections);
            }
            requireAtLeastOneMillisecond("poolConfig.waitTime", waitTime);
            requireAtLeastOneMillisecond("poolConfig.minEvictableIdleTime", minEvictableIdleTime);
        }
    }

    private final Proxy proxy;
    private final SecureSocket secureSocket;
    private final Duration timeout;
    private final Retry retry;
    private final Pool pool;

    ClientSettings(Proxy proxy, SecureSocket secureSocket, Duration timeout, Retry retry, Pool pool) {
        requireAtLeastOneMillisecond("timeout", timeout);
        this.proxy = proxy;
        this.secureSocket = secureSocket;
        this.timeout = timeout;
        this.retry = retry;
        this.pool = pool;
    }

    Proxy proxy() {
        return proxy;
    }

    SecureSocket secureSocket() {
        return secureSocket;
    }

    Duration timeout() {
        return timeout;
    }

    Retry retry() {
        return retry;
    }

    Pool pool() {
        return pool;
    }

    /**
     * Reads the five settings from an {@code aws:ClientConfig} value, typically the connector's
     * {@code ConnectionConfig} that includes it (fields {@code proxy}, {@code secureSocket}, {@code timeout},
     * {@code retryConfig} and {@code poolConfig}); absent fields are not set. This is the entry point for
     * connectors.
     *
     * @param bClientConfig the Ballerina client configuration, or {@code null}
     * @return the validated settings
     * @throws IllegalArgumentException if a value is invalid
     */
    @SuppressWarnings("unchecked")
    public static ClientSettings from(BMap<BString, Object> bClientConfig) {
        if (bClientConfig == null) {
            return NONE;
        }
        Object bProxy = bClientConfig.get(PROXY);
        Object bSecureSocket = bClientConfig.get(SECURE_SOCKET);
        Object bTimeout = bClientConfig.get(TIMEOUT);
        Object bRetry = bClientConfig.get(RETRY_CONFIG);
        Object bPool = bClientConfig.get(POOL_CONFIG);
        if (bProxy == null && bSecureSocket == null && bTimeout == null && bRetry == null && bPool == null) {
            return NONE;
        }
        return new ClientSettings(
                bProxy == null ? null : proxy((BMap<BString, Object>) bProxy),
                bSecureSocket == null ? null : secureSocket((BMap<BString, Object>) bSecureSocket),
                seconds(bTimeout),
                bRetry == null ? null : retry((BMap<BString, Object>) bRetry),
                bPool == null ? null : pool((BMap<BString, Object>) bPool));
    }

    /**
     * Whether any setting that applies to the HTTP client (rather than to the retry policy) is set.
     */
    boolean hasHttpClientSettings() {
        return proxy != null || secureSocket != null || timeout != null || pool != null;
    }

    @Override
    public String toString() {
        return "ClientSettings[proxy=" + proxy + ", secureSocket=" + secureSocket + ", timeout=" + timeout
                + ", retry=" + retry + ", pool=" + pool + "]";
    }

    private static String mask(String secret) {
        return secret == null ? "null" : "****";
    }

    private static Proxy proxy(BMap<BString, Object> b) {
        return new Proxy(b.getStringValue(HOST).getValue(), toInt(b.getIntValue(PORT), "proxy.port"),
                optionalString(b, USER_NAME), optionalString(b, PASSWORD));
    }

    @SuppressWarnings("unchecked")
    private static SecureSocket secureSocket(BMap<BString, Object> b) {
        boolean enable = !b.containsKey(ENABLE) || b.getBooleanValue(ENABLE);
        boolean verifyHostName = !b.containsKey(VERIFY_HOST_NAME) || b.getBooleanValue(VERIFY_HOST_NAME);
        String certFile = null;
        String trustStoreFile = null;
        String trustStorePassword = null;
        Object cert = b.get(CERT);
        if (cert instanceof BString pem) {
            certFile = pem.getValue();
        } else if (cert != null) {
            BMap<BString, Object> trustStore = (BMap<BString, Object>) cert;
            trustStoreFile = trustStore.getStringValue(TRUST_STORE_PATH).getValue();
            trustStorePassword = trustStore.getStringValue(PASSWORD).getValue();
        }
        ClientKey key = null;
        Object bKey = b.get(KEY);
        if (bKey != null) {
            BMap<BString, Object> k = (BMap<BString, Object>) bKey;
            key = k.containsKey(TRUST_STORE_PATH)
                    ? new ClientKey(k.getStringValue(TRUST_STORE_PATH).getValue(),
                            k.getStringValue(PASSWORD).getValue(), null, null, null)
                    : new ClientKey(null, null, k.getStringValue(CERT_FILE).getValue(),
                            k.getStringValue(KEY_FILE).getValue(), optionalString(k, KEY_PASSWORD));
        }
        return new SecureSocket(enable, certFile, trustStoreFile, trustStorePassword, verifyHostName, key);
    }

    private static Retry retry(BMap<BString, Object> b) {
        List<Integer> statusCodes = new ArrayList<>();
        if (b.get(STATUS_CODES) instanceof BArray codes) {
            for (int i = 0; i < codes.size(); i++) {
                statusCodes.add(toInt(codes.getInt(i), "retryConfig.statusCodes"));
            }
        }
        return new Retry(toInt(b.getIntValue(COUNT), "retryConfig.count"), seconds(b.get(INTERVAL)),
                seconds(b.get(MAX_WAIT_INTERVAL)), statusCodes);
    }

    private static Pool pool(BMap<BString, Object> b) {
        Integer max = b.containsKey(MAX_ACTIVE_CONNECTIONS)
                ? Integer.valueOf(toInt(b.getIntValue(MAX_ACTIVE_CONNECTIONS), "poolConfig.maxActiveConnections"))
                : null;
        return new Pool(max, seconds(b.get(WAIT_TIME)), seconds(b.get(MIN_EVICTABLE_IDLE_TIME)));
    }

    private static String optionalString(BMap<BString, Object> b, BString key) {
        return b.containsKey(key) ? b.getStringValue(key).getValue() : null;
    }

    private static int toInt(long value, String field) {
        if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
            throw new IllegalArgumentException("Invalid value for '" + field + "': " + value + " is out of range");
        }
        return (int) value;
    }

    /**
     * Converts a Ballerina {@code decimal} of seconds (or {@code null}) to a {@link Duration}.
     */
    private static Duration seconds(Object bDecimal) {
        if (bDecimal == null) {
            return null;
        }
        BigDecimal value = ((BDecimal) bDecimal).decimalValue();
        return seconds(value);
    }

    /**
     * Converts decimal seconds to a {@link Duration} with millisecond precision at least; negative values are
     * kept (and rejected by validation) rather than silently clamped.
     */
    static Duration seconds(BigDecimal value) {
        try {
            return Duration.ofNanos(value.movePointRight(9).setScale(0, RoundingMode.HALF_UP).longValueExact());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Invalid duration: " + value.toPlainString() + " seconds is too large",
                    e);
        }
    }

    /**
     * Rejects durations below one millisecond. The HTTP client reads a timeout of zero as "no timeout"/infinite, so
     * a sub-millisecond value (which converts to zero) must not get through, and a zero or negative one is invalid.
     */
    private static void requireAtLeastOneMillisecond(String field, Duration value) {
        if (value != null && value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("Invalid " + field + ": must be at least 0.001 seconds (1 millisecond),"
                    + " but was " + toSeconds(value) + " seconds");
        }
    }

    private static void requirePositive(String field, Duration value) {
        if (value != null && (value.isNegative() || value.isZero())) {
            throw new IllegalArgumentException("Invalid " + field + ": must be greater than zero, but was "
                    + toSeconds(value) + " seconds");
        }
    }

    private static String toSeconds(Duration value) {
        return BigDecimal.valueOf(value.getSeconds()).add(BigDecimal.valueOf(value.getNano(), 9))
                .stripTrailingZeros().toPlainString();
    }
}
