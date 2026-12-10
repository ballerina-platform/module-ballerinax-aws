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

const TLS_WARNING_LOG = "target/tls-warning-test.log";

@test:Config {
    groups: ["clientConfig"]
}
isolated function testInsecureClientConfigIsLoggedOnceWithBallerinaLog() returns error? {
    check log:setOutputFile(TLS_WARNING_LOG, log:OVERWRITE);
    logInsecureClientConfig(());
    logInsecureClientConfig({});
    logInsecureClientConfig({cert: "/etc/ssl/private-ca.pem"});
    logInsecureClientConfig({enable: false});
    logInsecureClientConfig({verifyHostName: false});
    logInsecureClientConfig({enable: false, verifyHostName: false}, "aws.s3");

    string[] lines = from string line in check io:fileReadLines(TLS_WARNING_LOG)
        where line.trim() != ""
        select line;
    test:assertEquals(lines.length(), 3, lines.toString());
    test:assertTrue(lines[0].includes("WARN") && lines[0].includes("secureSocket.enable = false"), lines[0]);
    test:assertTrue(lines[0].includes("ballerinax/aws"), lines[0]);
    test:assertTrue(lines[0].includes("client=\"auth:CredentialProvider\""), lines[0]);
    test:assertTrue(lines[1].includes("WARN") && lines[1].includes("secureSocket.verifyHostName = false"), lines[1]);
    test:assertTrue(lines[2].includes("secureSocket.enable = false"), lines[2]);
    test:assertTrue(lines[2].includes("client=\"aws.s3\""), lines[2]);
}
