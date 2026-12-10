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

import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.utils.SdkAutoCloseable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Delegates to a credentials provider and, on {@link #close()}, also closes the other resources that
 * {@link ProviderFactory} created for it: the STS, SSO and SSO-OIDC clients (including those of nested
 * {@code sourceCredentials}) and the source providers. The SDK providers close only their own cache and refresh
 * thread, not the clients they were given, so without this the clients and their HTTP connections would leak.
 * <p>
 * {@link #close()} is idempotent and keeps going when one resource fails to close; the first failure is rethrown
 * afterwards, with the others added as suppressed exceptions.
 */
final class ClosingCredentialsProvider implements AwsCredentialsProvider, SdkAutoCloseable {

    private final AwsCredentialsProvider delegate;
    private final List<AutoCloseable> resources;
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * @param delegate  the provider to delegate to; closed first
     * @param resources the resources to close after it, in the order they were created (closed in reverse)
     */
    ClosingCredentialsProvider(AwsCredentialsProvider delegate, List<? extends AutoCloseable> resources) {
        this.delegate = delegate;
        this.resources = List.copyOf(resources);
    }

    @Override
    public AwsCredentials resolveCredentials() {
        return delegate.resolveCredentials();
    }

    int resourceCount() {
        return resources.size();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<Exception> failures = new ArrayList<>();
        if (delegate instanceof AutoCloseable closeable) {
            closeQuietly(closeable, failures);
        }
        for (int i = resources.size() - 1; i >= 0; i--) {
            closeQuietly(resources.get(i), failures);
        }
        if (!failures.isEmpty()) {
            RuntimeException error = new IllegalStateException("Failed to close the credential provider resources: "
                    + failures.get(0).getMessage(), failures.get(0));
            failures.subList(1, failures.size()).forEach(error::addSuppressed);
            throw error;
        }
    }

    private static void closeQuietly(AutoCloseable closeable, List<Exception> failures) {
        try {
            closeable.close();
        } catch (Exception e) {
            failures.add(e);
        }
    }
}
