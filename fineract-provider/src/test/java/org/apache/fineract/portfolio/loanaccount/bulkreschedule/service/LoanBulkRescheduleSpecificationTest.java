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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import javax.persistence.criteria.CriteriaBuilder;
import javax.persistence.criteria.JoinType;
import javax.persistence.criteria.Predicate;
import javax.persistence.criteria.Root;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleFilterDto;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.junit.jupiter.api.Test;

class LoanBulkRescheduleSpecificationTest {

    @Test
    @SuppressWarnings("unchecked")
    void previewRequiresTheExactRateAndIncludesOtherInterestMethodsForReporting() {
        final Root<Loan> root = mock(Root.class, RETURNS_DEEP_STUBS);
        final CriteriaBuilder builder = mock(CriteriaBuilder.class, RETURNS_DEEP_STUBS);
        final BulkRescheduleFilterDto filters = new BulkRescheduleFilterDto();
        filters.setOfficeId(2L);
        filters.setCurrentInterestRate(new BigDecimal("15"));
        filters.setInterestMethod("FLAT");
        final var officeIds = List.of(2L, 3L);
        final var storedOfficeId = root.join("office", JoinType.LEFT).<Long>get("id");
        final var clientOfficeId = root.join("client", JoinType.LEFT).join("office", JoinType.LEFT).<Long>get("id");
        final var groupOfficeId = root.join("group", JoinType.LEFT).join("office", JoinType.LEFT).<Long>get("id");
        final var effectiveOffice = builder.<Long>coalesce().value(storedOfficeId).value(clientOfficeId).value(groupOfficeId);
        final var detail = root.get("loanRepaymentScheduleDetail");
        final var rate = detail.get("nominalInterestRatePerPeriod");
        final var method = detail.get("interestMethod");

        LoanBulkRescheduleSpecification.createPreviewSpecification(filters, officeIds).toPredicate(root, null, builder);

        verify(effectiveOffice).in(officeIds);
        verify(builder).equal(rate, filters.getCurrentInterestRate());
        verify(builder, never()).equal(method, InterestMethod.FLAT);
    }

    @Test
    @SuppressWarnings("unchecked")
    void standardMatchingStillRequiresTheSelectedInterestMethod() {
        final Root<Loan> root = mock(Root.class, RETURNS_DEEP_STUBS);
        final CriteriaBuilder builder = mock(CriteriaBuilder.class, RETURNS_DEEP_STUBS);
        final BulkRescheduleFilterDto filters = new BulkRescheduleFilterDto();
        filters.setInterestMethod("FLAT");
        final var method = root.get("loanRepaymentScheduleDetail").get("interestMethod");

        LoanBulkRescheduleSpecification.createSpecification(filters, List.of(2L)).toPredicate(root, null, builder);

        verify(builder).equal(method, InterestMethod.FLAT);
    }

    @Test
    void emptyOfficeFilterMatchesNoLoans() {
        final CriteriaBuilder builder = mock(CriteriaBuilder.class);
        final Predicate matchesNothing = mock(Predicate.class);
        when(builder.disjunction()).thenReturn(matchesNothing);

        assertThat(LoanBulkRescheduleSpecification.byOfficeIds(List.of()).toPredicate(null, null, builder)).isSameAs(matchesNothing);
    }
}
