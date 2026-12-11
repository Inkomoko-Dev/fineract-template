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
package org.apache.fineract.portfolio.client.domain;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ClientRepository extends JpaRepository<Client, Long>, JpaSpecificationExecutor<Client> {

    String FIND_CLIENT_BY_ACCOUNT_NUMBER = "select client from Client client where client.accountNumber = :accountNumber";

    @Query(FIND_CLIENT_BY_ACCOUNT_NUMBER)
    Client getClientByAccountNumber(@Param("accountNumber") String accountNumber);

    @Query("select client from Client client where client.isOdooCustomerPosted= :isOdooCustomerPosted")
    List<Client> findByIsOdooPosted(@Param("isOdooCustomerPosted") boolean isOdooCustomerPosted);

    @Query("select client from Client client where client.isOdooCustomerPosted = :isOdooCustomerPosted and client.id > :afterId order by client.id asc")
    List<Client> findByIsOdooPostedAfterId(@Param("isOdooCustomerPosted") boolean isOdooCustomerPosted, @Param("afterId") long afterId,
            Pageable pageable);

    @Query("select client from Client client where client.isOdooCustomerPosted= :isOdooCustomerPosted and client.isUpdatedToOdoo = :isUpdatedToOdoo")
    List<Client> getClientUpdatedDetailsByIsUpdatedToOdoo(@Param("isOdooCustomerPosted") boolean isOdooCustomerPosted,
            @Param("isUpdatedToOdoo") boolean isUpdatedToOdoo);

    @Query("select client from Client client where client.isOdooCustomerPosted = :isOdooCustomerPosted and client.isUpdatedToOdoo = :isUpdatedToOdoo and client.id > :afterId order by client.id asc")
    List<Client> findUpdatedDetailsNotPostedToOdooAfterId(@Param("isOdooCustomerPosted") boolean isOdooCustomerPosted,
            @Param("isUpdatedToOdoo") boolean isUpdatedToOdoo, @Param("afterId") long afterId, Pageable pageable);

    // targeted update so an Odoo outcome never overwrites other client fields with a stale copy
    @Transactional
    @Modifying
    @Query("update Client client set client.odooCustomerId = :partnerId, client.isOdooCustomerPosted = true, client.isUpdatedToOdoo = true where client.id = :clientId")
    int markSyncedToOdoo(@Param("clientId") Long clientId, @Param("partnerId") Integer partnerId);

    @Query("select client from Client client where client.mobileNo in :mobileNumbers")
    List<Client> findByMobileNumbers(@Param("mobileNumbers") List<String> mobileNumbers);
}
