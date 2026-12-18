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
package org.apache.fineract.infrastructure.bulkimport.importhandler.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.bulkimport.constants.ClientEntityConstants;
import org.apache.fineract.infrastructure.bulkimport.constants.ClientPersonConstants;
import org.apache.fineract.infrastructure.bulkimport.constants.TemplatePopulateImportConstants;
import org.apache.fineract.infrastructure.bulkimport.data.Count;
import org.apache.fineract.infrastructure.bulkimport.populator.OfficeSheetPopulator;
import org.apache.fineract.infrastructure.bulkimport.populator.PersonnelSheetPopulator;
import org.apache.fineract.infrastructure.bulkimport.populator.client.ClientEntityWorkbookPopulator;
import org.apache.fineract.infrastructure.bulkimport.populator.client.ClientPersonWorkbookPopulator;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.office.data.OfficeData;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class ClientImportAddressLocationAndMigrationTest {

    private static final String DATE_FORMAT = "dd MMMM yyyy";
    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final OfficeData KENYA_CAPITAL = office(5L, "Kenya Capital");
    private static final OfficeData KENYA = office(3L, "Kenya");
    private static final OfficeData HEAD_OFFICE = office(1L, "Head Office");

    private final PortfolioCommandSourceWritePlatformService commands = mock(PortfolioCommandSourceWritePlatformService.class);

    @BeforeEach
    public void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
    }

    @AfterEach
    public void tearDown() {
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    public void personTemplateHasALocationColumnAndKeepsTheMigratedColumnsInPlace() {
        final Sheet sheet = personTemplate().getSheet(TemplatePopulateImportConstants.CLIENT_PERSON_SHEET_NAME);
        final Row header = sheet.getRow(TemplatePopulateImportConstants.ROWHEADER_INDEX);

        assertThat(header.getCell(ClientPersonConstants.LOCATION_COL).getStringCellValue()).isEqualTo("Location*");
        assertThat(header.getCell(ClientPersonConstants.IS_ACTIVE_ADDRESS_COL).getStringCellValue()).startsWith("Is active Address");
        assertThat(header.getCell(ClientPersonConstants.MIGRATED_COL).getStringCellValue()).isEqualTo("Migrated");
        assertThat(header.getCell(ClientPersonConstants.MIGRATED_ON_DATE_COL).getStringCellValue()).isEqualTo("Migrated On Date");
        assertThat(header.getCell(ClientPersonConstants.MIGRATED_FROM_OFFICE_COL).getStringCellValue()).isEqualTo("Migrated From Office");
    }

    @Test
    public void entityTemplateHasALocationColumnAndNoLongerHidesTheActiveAddressHeader() {
        final Sheet sheet = entityTemplate().getSheet(TemplatePopulateImportConstants.CLIENT_ENTITY_SHEET_NAME);
        final Row header = sheet.getRow(TemplatePopulateImportConstants.ROWHEADER_INDEX);

        assertThat(header.getCell(ClientEntityConstants.LOCATION_COL).getStringCellValue()).isEqualTo("Location*");
        assertThat(header.getCell(ClientEntityConstants.IS_ACTIVE_ADDRESS_COL).getStringCellValue()).startsWith("Is active Address");
    }

    @Test
    public void migratedPersonRowSendsLocationMigratedOnDateAndSourceOffice() {
        final Workbook workbook = personTemplate();
        final Row row = workbook.getSheet(TemplatePopulateImportConstants.CLIENT_PERSON_SHEET_NAME).createRow(1);
        fillPerson(row, "Westlands");
        row.createCell(ClientPersonConstants.MIGRATED_COL).setCellValue(true);
        row.createCell(ClientPersonConstants.MIGRATED_ON_DATE_COL).setCellValue(date(2026, 11, 1));
        row.createCell(ClientPersonConstants.MIGRATED_FROM_OFFICE_COL).setCellValue("Kenya");

        final Count count = new ClientPersonImportHandler(commands).process(workbook, "en", DATE_FORMAT);

        assertThat(count.getSuccessCount()).isEqualTo(1);
        final JsonObject payload = sentPayload();
        assertThat(payload.get("migrated").getAsBoolean()).isTrue();
        assertThat(payload.get("migratedOnDate").getAsString()).isEqualTo("01 November 2026");
        assertThat(payload.get("migratedFromOfficeId").getAsLong()).isEqualTo(3L);
        assertThat(payload.getAsJsonArray("address").get(0).getAsJsonObject().get("location").getAsString()).isEqualTo("Westlands");
    }

    @Test
    public void nonMigratedPersonRowSendsLocationAndNoMigrationProvenance() {
        final Workbook workbook = personTemplate();
        fillPerson(workbook.getSheet(TemplatePopulateImportConstants.CLIENT_PERSON_SHEET_NAME).createRow(1), "Westlands");

        new ClientPersonImportHandler(commands).process(workbook, "en", DATE_FORMAT);

        final JsonObject payload = sentPayload();
        assertThat(payload.get("migrated").getAsBoolean()).isFalse();
        assertThat(payload.has("migratedOnDate")).isFalse();
        assertThat(payload.has("migratedFromOfficeId")).isFalse();
        assertThat(payload.getAsJsonArray("address").get(0).getAsJsonObject().get("location").getAsString()).isEqualTo("Westlands");
    }

    @Test
    public void migratedEntityRowSendsLocationMigratedOnDateAndSourceOffice() {
        final Workbook workbook = entityTemplate();
        final Row row = workbook.getSheet(TemplatePopulateImportConstants.CLIENT_ENTITY_SHEET_NAME).createRow(1);
        row.createCell(ClientEntityConstants.NAME_COL).setCellValue("Acme Ltd");
        row.createCell(ClientEntityConstants.OFFICE_NAME_COL).setCellValue("Kenya_Capital");
        row.createCell(ClientEntityConstants.ACTIVE_COL).setCellValue(true);
        row.createCell(ClientEntityConstants.ACTIVATION_DATE_COL).setCellValue(date(2015, 6, 1));
        row.createCell(ClientEntityConstants.SUBMITTED_ON_COL).setCellValue(date(2015, 6, 1));
        row.createCell(ClientEntityConstants.MIGRATED_COL).setCellValue(true);
        row.createCell(ClientEntityConstants.MIGRATED_ON_DATE_COL).setCellValue(date(2026, 11, 1));
        row.createCell(ClientEntityConstants.MIGRATED_FROM_OFFICE_COL).setCellValue("Kenya");
        row.createCell(ClientEntityConstants.ADDRESS_ENABLED).setCellValue(true);
        row.createCell(ClientEntityConstants.STREET_COL).setCellValue("Kenyatta Avenue");
        row.createCell(ClientEntityConstants.IS_ACTIVE_ADDRESS_COL).setCellValue(true);
        row.createCell(ClientEntityConstants.LOCATION_COL).setCellValue("Westlands");

        new ClientEntityImportHandler(commands).process(workbook, "en", DATE_FORMAT);

        final JsonObject payload = sentPayload();
        assertThat(payload.get("migratedOnDate").getAsString()).isEqualTo("01 November 2026");
        assertThat(payload.get("migratedFromOfficeId").getAsLong()).isEqualTo(3L);
        assertThat(payload.getAsJsonArray("address").get(0).getAsJsonObject().get("location").getAsString()).isEqualTo("Westlands");
    }

    @Test
    public void rejectedRowStatusNamesEachFieldInsteadOfTheGenericMessage() {
        final Workbook workbook = personTemplate();
        final Sheet sheet = workbook.getSheet(TemplatePopulateImportConstants.CLIENT_PERSON_SHEET_NAME);
        fillPerson(sheet.createRow(1), null);
        when(commands.logCommandSource(any())).thenThrow(new PlatformApiDataValidationException("validation.msg.validation.errors.exist",
                "Validation errors exist.",
                List.of(ApiParameterError.parameterError("validation.msg.Address.location.cannot.be.blank", "Location is required",
                        "address"),
                        ApiParameterError.parameterError("validation.msg.client.migratedOnDate.cannot.be.blank",
                                "The parameter `migratedOnDate` is mandatory.", "migratedOnDate"))));

        final Count count = new ClientPersonImportHandler(commands).process(workbook, "en", DATE_FORMAT);

        assertThat(count.getErrorCount()).isEqualTo(1);
        assertThat(sheet.getRow(1).getCell(ClientPersonConstants.STATUS_COL).getStringCellValue())
                .isEqualTo("address: Location is required; The parameter `migratedOnDate` is mandatory.");
    }

    private JsonObject sentPayload() {
        final ArgumentCaptor<CommandWrapper> captor = ArgumentCaptor.forClass(CommandWrapper.class);
        verify(commands).logCommandSource(captor.capture());
        return JsonParser.parseString(captor.getValue().getJson()).getAsJsonObject();
    }

    private static void fillPerson(final Row row, final String location) {
        row.createCell(ClientPersonConstants.FIRST_NAME_COL).setCellValue("Jane");
        row.createCell(ClientPersonConstants.LAST_NAME_COL).setCellValue("Doe");
        row.createCell(ClientPersonConstants.OFFICE_NAME_COL).setCellValue("Kenya_Capital");
        row.createCell(ClientPersonConstants.ACTIVE_COL).setCellValue(true);
        row.createCell(ClientPersonConstants.ACTIVATION_DATE_COL).setCellValue(date(2015, 6, 1));
        row.createCell(ClientPersonConstants.SUBMITTED_ON_COL).setCellValue(date(2015, 6, 1));
        row.createCell(ClientPersonConstants.ADDRESS_ENABLED_COL).setCellValue(true);
        row.createCell(ClientPersonConstants.STREET_COL).setCellValue("Moi Avenue");
        row.createCell(ClientPersonConstants.IS_ACTIVE_ADDRESS_COL).setCellValue(true);
        if (location != null) {
            row.createCell(ClientPersonConstants.LOCATION_COL).setCellValue(location);
        }
    }

    private static Workbook personTemplate() {
        final List<OfficeData> downloadedFor = List.of(KENYA_CAPITAL);
        final Workbook workbook = new HSSFWorkbook();
        new ClientPersonWorkbookPopulator(new OfficeSheetPopulator(downloadedFor, List.of(HEAD_OFFICE, KENYA, KENYA_CAPITAL)),
                new PersonnelSheetPopulator(List.of(), downloadedFor), List.of(), List.of(), List.of(), List.of(), List.of(), List.of())
                        .populate(workbook, DATE_FORMAT);
        return workbook;
    }

    private static Workbook entityTemplate() {
        final List<OfficeData> downloadedFor = List.of(KENYA_CAPITAL);
        final Workbook workbook = new HSSFWorkbook();
        new ClientEntityWorkbookPopulator(new OfficeSheetPopulator(downloadedFor, List.of(HEAD_OFFICE, KENYA, KENYA_CAPITAL)),
                new PersonnelSheetPopulator(List.of(), downloadedFor), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of()).populate(workbook, DATE_FORMAT);
        return workbook;
    }

    private static Date date(final int year, final int month, final int day) {
        return Date.from(LocalDate.of(year, month, day).atStartOfDay(NAIROBI).toInstant());
    }

    private static OfficeData office(final Long id, final String name) {
        return new OfficeData(id, name, name, null, LocalDate.of(2020, 1, 1), ".", null, null, null);
    }
}
