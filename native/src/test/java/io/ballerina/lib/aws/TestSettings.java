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

import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;

/**
 * Builds {@link ClientSettings} in the tests the way a connector does: from an {@code aws:ClientConfig} map.
 */
public final class TestSettings {

    private TestSettings() {
    }

    /**
     * A Ballerina map from alternating keys and values; {@code String} values become {@code BString}.
     */
    public static BMap<BString, Object> map(Object... keyValues) {
        BMap<BString, Object> map = ValueCreator.createMapValue();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            map.put(StringUtils.fromString((String) keyValues[i]),
                    value instanceof String s ? StringUtils.fromString(s) : value);
        }
        return map;
    }

    /**
     * The settings for the given Ballerina values ({@code null} for a setting that is not set).
     */
    public static ClientSettings of(Object proxy, Object secureSocket, Object timeout, Object retry, Object pool) {
        BMap<BString, Object> config = ValueCreator.createMapValue();
        put(config, "proxy", proxy);
        put(config, "secureSocket", secureSocket);
        put(config, "timeout", timeout);
        put(config, "retryConfig", retry);
        put(config, "poolConfig", pool);
        return ClientSettings.from(config);
    }

    private static void put(BMap<BString, Object> config, String key, Object value) {
        if (value != null) {
            config.put(StringUtils.fromString(key), value);
        }
    }
}
