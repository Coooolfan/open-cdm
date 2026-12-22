/*
 * Copyright 2026 杭州开云集致科技有限公司
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.clougence.clouddm.init.component.scripts_pg;

import java.util.List;

import com.clougence.clouddm.init.component.flyway.AbstractUpgradeJavaMigration;

public class V202611260001__dm_openapi extends AbstractUpgradeJavaMigration {

    @Override
    public List<String> collectScript() {
        return List.of("""
                CREATE TABLE IF NOT EXISTS dm_openapi_nonce
                (
                    access_key_id VARCHAR(64) NOT NULL,
                    nonce_hash    CHAR(64)    NOT NULL,
                    expire_time_ms BIGINT    NOT NULL,
                    PRIMARY KEY (access_key_id, nonce_hash)
                )
                """,
            "CREATE INDEX idx_openapi_nonce_expire_time ON dm_openapi_nonce (expire_time_ms)", """
                CREATE TABLE IF NOT EXISTS dm_openapi_idempotency
                (
                    caller_uid      VARCHAR(127) NOT NULL,
                    operation_path  VARCHAR(255) NOT NULL,
                    idempotency_key VARCHAR(128) NOT NULL,
                    request_hash    CHAR(64),
                    http_status     SMALLINT,
                    response_body   TEXT,
                    expire_time_ms  BIGINT,
                    PRIMARY KEY (caller_uid, operation_path, idempotency_key)
                )
                """,
            "CREATE INDEX idx_openapi_idempotency_expire_time ON dm_openapi_idempotency (expire_time_ms)");
    }
}
