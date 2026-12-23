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
package org.apache.fineract.infrastructure.sms.domain;

import java.time.LocalDateTime;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SmsMessageRepository extends JpaRepository<SmsMessage, Long>, JpaSpecificationExecutor<SmsMessage> {

    Page<SmsMessage> findByStatusType(Integer status, Pageable pageable);

    Page<SmsMessage> findByStatusTypeAndIdGreaterThanOrderByIdAsc(Integer status, Long afterId, Pageable pageable);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE SmsMessage sms SET sms.statusType = :pendingStatus, sms.statusUpdatedOn = :reclaimedOn "
            + "WHERE sms.statusType = :waitingStatus AND (sms.externalId is null OR sms.externalId = '') "
            + "AND sms.statusUpdatedOn is null")
    int reclaimLegacyWaitingMessages(@Param("pendingStatus") int pendingStatus, @Param("waitingStatus") int waitingStatus,
            @Param("reclaimedOn") LocalDateTime reclaimedOn);
}
