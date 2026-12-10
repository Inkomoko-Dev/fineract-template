/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.jobs.service;

import java.sql.Timestamp;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Persists keyset page cursors for long-running overnight jobs so a later run can resume after a mid-batch failure.
 */
@Service
@RequiredArgsConstructor
public class JobPageCursorService {

    private final JdbcTemplate jdbcTemplate;

    public long getLastId(final String jobName) {
        try {
            final Long value = this.jdbcTemplate.queryForObject("SELECT last_id FROM job_page_cursor WHERE job_name = ?", Long.class,
                    jobName);
            return value == null ? 0L : value;
        } catch (final EmptyResultDataAccessException ex) {
            return 0L;
        }
    }

    public void saveLastId(final String jobName, final long lastId) {
        final Timestamp now = Timestamp.from(Instant.now());
        final int updated = this.jdbcTemplate.update("UPDATE job_page_cursor SET last_id = ?, updated_on = ? WHERE job_name = ?", lastId, now,
                jobName);
        if (updated == 0) {
            this.jdbcTemplate.update("INSERT INTO job_page_cursor (job_name, last_id, updated_on) VALUES (?, ?, ?)", jobName, lastId, now);
        }
    }

    public void reset(final String jobName) {
        saveLastId(jobName, 0L);
    }
}
