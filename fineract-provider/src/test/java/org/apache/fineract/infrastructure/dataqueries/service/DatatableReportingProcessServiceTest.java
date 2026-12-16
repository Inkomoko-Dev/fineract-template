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
package org.apache.fineract.infrastructure.dataqueries.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.ws.rs.core.MultivaluedMap;
import javax.ws.rs.core.Response;
import org.apache.fineract.infrastructure.core.serialization.ToApiJsonSerializer;
import org.apache.fineract.infrastructure.dataqueries.data.GenericResultsetData;
import org.apache.fineract.infrastructure.dataqueries.data.ReportData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetColumnHeaderData;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRepository;
import org.glassfish.jersey.internal.util.collection.MultivaluedStringMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class DatatableReportingProcessServiceTest {

    private static final String REPORT = "Repeat Loan Pipeline Eligibility";

    @Mock
    private ReadReportingService readReportingService;
    @Mock
    private GenericDataService genericDataService;
    @Mock
    private ToApiJsonSerializer<ReportData> toApiJsonSerializer;
    @Mock
    private LoanProductRepository loanProductRepository;

    private DatatableReportingProcessService service;
    private GenericResultsetData result;

    @BeforeEach
    void setUp() {
        service = new DatatableReportingProcessService(readReportingService, genericDataService, toApiJsonSerializer,
                loanProductRepository);
        List<ResultsetColumnHeaderData> headers = new ArrayList<>();
        headers.add(ResultsetColumnHeaderData.basic("Interest Outstanding", "DECIMAL"));
        result = new GenericResultsetData(headers, new ArrayList<>());
        given(readReportingService.retrieveGenericResultset(eq(REPORT), anyString(), anyMap(), anyBoolean(), any(), any(),
                anyBoolean())).willReturn(result);
        given(toApiJsonSerializer.serializePretty(anyBoolean(), any(GenericResultsetData.class))).willReturn("{}");
    }

    @Test
    void severalLoanProductsReturnTheScreenRowsWithoutLookingUpAProduct() {
        Response response = service.processRequest(REPORT, screenRequest("16.1"));

        assertThat(response.getStatus()).isEqualTo(200);
        verify(loanProductRepository, never()).findById(anyLong());
        assertThat(result.getColumnHeaders().get(0).getColumnName()).isEqualTo("Interest Outstanding");
    }

    @Test
    void oneIslamicLoanProductStillShowsProfitInsteadOfInterest() {
        LoanProduct islamic = mock(LoanProduct.class);
        given(islamic.isIslamic()).willReturn(true);
        given(loanProductRepository.findById(16L)).willReturn(Optional.of(islamic));

        Response response = service.processRequest(REPORT, screenRequest("16"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(result.getColumnHeaders().get(0).getColumnName()).isEqualTo("Profit Outstanding");
    }

    @Test
    void allLoanProductsKeepsTheInterestColumnName() {
        given(loanProductRepository.findById(-1L)).willReturn(Optional.empty());

        Response response = service.processRequest(REPORT, screenRequest("-1"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(result.getColumnHeaders().get(0).getColumnName()).isEqualTo("Interest Outstanding");
    }

    private static MultivaluedMap<String, String> screenRequest(String loanProductId) {
        MultivaluedMap<String, String> queryParams = new MultivaluedStringMap();
        queryParams.putSingle("R_officeId", "1");
        queryParams.putSingle("R_loanProductId", loanProductId);
        queryParams.putSingle("limit", "15");
        queryParams.putSingle("offset", "0");
        queryParams.putSingle("includeCount", "true");
        return queryParams;
    }
}
