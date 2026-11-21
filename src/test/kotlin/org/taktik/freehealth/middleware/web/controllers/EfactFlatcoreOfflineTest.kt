/*
 * Copyright (C) 2018 Taktik SA
 *
 * This file is part of iCureBackend.
 *
 * iCureBackend is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2 as published by
 * the Free Software Foundation.
 *
 * iCureBackend is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with iCureBackend.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.taktik.freehealth.middleware.web.controllers

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.client.TestRestTemplate
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.junit4.SpringRunner
import org.taktik.freehealth.middleware.MyTestsConfiguration
import org.taktik.freehealth.middleware.format.efact.segments.Record20Description

/**
 * `/efact/flatcore` renders the flat file locally: no keystore, no token, no MyCareNet call. Used here to prove that
 * a physiotherapy invoice carrying an agreement number produces an ET 52 with the number in zone 19 (positions
 * 132-151), per INAMI annexe 6.8 / annexe 26.4.
 */
@RunWith(SpringRunner::class)
@Import(MyTestsConfiguration::class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EfactFlatcoreOfflineTest {
    @LocalServerPort
    private val port: Int = 0

    @Autowired
    private val restTemplate: TestRestTemplate? = null

    private val agreementNumber = "30600000000000000103"

    /** readType 1 / deviceType 1: an eID chip reading, which fills ET 52 Z 9 and Z 10. */
    private val eidItem = """
        "eidItem": { "readDate": 20260729000000, "readHour": 1030, "readValue": "5910212346",
                     "readType": "1", "deviceType": "1", "vignetteReason": 0, "justificationDocumentNumber": 1 }
    """.trimIndent()

    private fun batch(itemExtras: String, invoiceExtras: String = "") = """
        {
          "invoicingYear": 2026, "invoicingMonth": 7,
          "batchRef": "TESTBATCH0001", "uniqueSendNumber": 1, "numericalRef": 1,
          "ioFederationCode": "300", "invoiceContent": 40,
          "sender": {
            "nihii": 54123456789, "bce": 999999922, "ssin": "12345678901",
            "firstName": "Jean", "lastName": "Kine", "phoneNumber": 32470000000, "conventionCode": 0,
            "professionCode": 50
          },
          "invoices": [{
            "ioCode": "306", "invoiceNumber": 1, "invoiceRef": "TESTINV0001", "reason": "Other"$invoiceExtras,
            "patient": { "ssin": "86103130262", "firstName": "Test", "lastName": "Patient" },
            "items": [{
              "codeNomenclature": 567011, "dateCode": 20260729, "reimbursedAmount": 1000,
              "doctorIdentificationNumber": "54123456789"$itemExtras
            }]
          }]
        }
    """.trimIndent()

    private fun post(body: String) = restTemplate!!.postForEntity(
        "http://localhost:$port/efact/flatcore",
        HttpEntity(body, HttpHeaders().apply { contentType = MediaType.APPLICATION_JSON }),
        String::class.java)

    private fun flatcore(body: String): List<String> {
        val response = post(body)
        assertThat(response.statusCode.value()).isEqualTo(200)
        val flatFile = ObjectMapper().readTree(response.body).get("flatFile").asText()
        return flatFile.chunked(350).also { records -> assertThat(records).allMatch { it.length == 350 } }
    }

    @Test
    fun flatcoreNeedsNoAuthenticationAndEmitsNoRecord52WithoutAgreementNumber() {
        assertThat(flatcore(batch("")).map { it.take(2) }).containsExactly("10", "20", "50", "80", "90")
    }

    @Test
    fun anAgreementNumberEmitsARecord52CarryingItInZone19() {
        val records = flatcore(batch(""", "agreementNumber": "$agreementNumber", $eidItem"""))

        assertThat(records.map { it.take(2) }).containsExactly("10", "20", "50", "52", "80", "90")
        val record52 = records.single { it.startsWith("52") }
        assertThat(record52.substring(131, 151)).isEqualTo(agreementNumber)
    }

    /**
     * The batch a physiotherapy practice really composes: an agreement number and no card reading. The zone
     * descriptions ET 52 ZONE 9 (p. 543) and ZONE 10 (p. 544) make those zones "facultative jusqu'a ce que la
     * verification de l'identite du patient par lecture du document d'identite devienne obligatoire", so the
     * record is written and the two zones stay blank. This test replaces the one that locked the 400.
     */
    @Test
    fun anAgreementNumberAloneEmitsARecord52ForAPhysiotherapist() {
        val records = flatcore(batch(""", "agreementNumber": "$agreementNumber""""))

        assertThat(records.map { it.take(2) }).containsExactly("10", "20", "50", "52", "80", "90")
        val record52 = records.single { it.startsWith("52") }
        assertThat(record52.substring(131, 151)).isEqualTo(agreementNumber)
        assertThat(record52.substring(48, 50)).isEqualTo("  ")   // Z 9 and Z 10, 1 A each, at their default
    }

    @Test
    fun aMalformedAgreementNumberIsRefusedWithoutEchoingTheNumber() {
        val response = post(batch(""", "agreementNumber": "306", $eidItem"""))

        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("expected exactly 20 digits")
    }

    @Test
    fun insuranceRefStillEmitsRecord51AndNotRecord52() {
        val records = flatcore(batch(""", "insuranceRef": "1234567890", "insuranceRefDate": 20260729"""))

        assertThat(records.map { it.take(2) }).containsExactly("10", "20", "50", "51", "80", "90")
    }

    // -------------------------------------------------------------------------------------------------------
    // ET 20 Z 42-43-44-45, the payment approval the MDA returns. Source: instructions de facturation
    // electronique, edition 2021, p. 275 (48 A = 32 A + 10 N + 2 N + 1 N + 3 N), named by annexe 26.2 p. 202
    // as "N° engagement de paiement (MDA)". Positions 213-260 of the type 20 record.
    // -------------------------------------------------------------------------------------------------------

    private val paymentApproval = "41D862C7BDCB08F4CB9C30D96ED1C446"

    private fun record20Zone4245(records: List<String>) =
        records.single { it.startsWith("20") }.substring(212, 260)

    @Test
    fun aPaymentApprovalReachesRecord20Zone4245() {
        val records = flatcore(batch("", """, "paymentApproval": "$paymentApproval""""))

        assertThat(records.map { it.take(2) }).containsExactly("10", "20", "50", "80", "90")
        assertThat(record20Zone4245(records)).isEqualTo("41D862C7BDCB08F4CB9C30D96ED1C4460000000000002000")
    }

    /** The zone is on the invoice, so both lines of one invoice share the engagement and the record says it once. */
    @Test
    fun withoutAPaymentApprovalTheZoneHolds48Zeroes() {
        assertThat(record20Zone4245(flatcore(batch("")))).isEqualTo("0".repeat(48))
    }

    /**
     * 204217 F, "Donnees de reference reseau different de zero et enregistrement de type 51 present": an
     * insuranceRef on any item of the invoice emits an ET 51, which the OA refuses beside a filled Z 42-45.
     */
    @Test
    fun aPaymentApprovalBesideAnEt51IsRefused() {
        val response = post(batch(""", "insuranceRef": "1234567890123"""",
            """, "paymentApproval": "$paymentApproval""""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("204217")
    }

    /** A wrong length is refused, not completed: catalogue 204225 F. */
    @Test
    fun aMalformedPaymentApprovalIsRefused() {
        val response = post(batch("", """, "paymentApproval": "41D862C7""""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("ET 20 Z 42-45")
    }

    /**
     * #117: the 400 that kept HR Rail's September batch at home. Its engagement carries a `+`; the zone is
     * alphanumerical, which the instructions read as any printable ASCII character (p. 71, p. 13). Synthetic value.
     */
    @Test
    fun aPaymentApprovalWithASignReachesRecord20Zone4245() {
        val approval = "41D862C7+DCB08F4/B9C30D96ED1C4=="
        val records = flatcore(batch("", """, "paymentApproval": "$approval""""))
        assertThat(record20Zone4245(records)).isEqualTo(approval + "0000000000002000")
    }

    /** What stays refused is what would cost the record a byte: outside $20-$7E. */
    @Test
    fun aPaymentApprovalOutsidePrintableAsciiIsRefused() {
        val response = post(batch("", """, "paymentApproval": "41D862C7BDCB08F4CB9C30D96ED1C44é""""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("ET 20 Z 42-45")
    }

    /** The reason feeds ET 20 Z 17; read with `!!`, a missing one was a bare 500 naming nothing. */
    @Test
    fun anInvoiceWithoutReasonIsANamed400() {
        val body = batch("").replace(""", "reason": "Other"""", "")
        assertThat(body).doesNotContain("reason")
        val response = post(body)
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("empty reason")
    }

    // An item date was read with `!!` twice, the field then its parse: missing or impossible, a bare 500.

    @Test
    fun anItemWithoutDateCodeIsANamed400() {
        val response = post(batch("").replace(""""dateCode": 20260729, """, ""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("items[].dateCode is required (ET 50 Z 5)")
    }

    @Test
    fun anImpossibleDateCodeIsANamed400() {
        val response = post(batch("").replace(""""dateCode": 20260729""", """"dateCode": 20261345"""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("items[].dateCode is not a valid date (ET 50 Z 5)")
    }

    @Test
    fun anInsuranceRefWithoutItsDateIsANamed400() {
        val response = post(batch(""", "insuranceRef": "1234567890123""""))
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("items[].insuranceRefDate is required (ET 51 Z 55)")
    }

    /** /efact/flat writes the ET 96 footer from ioFederationCode, read with `!!`; /flatcore does not write it. */
    @Test
    fun aFlatFileWithoutIoFederationCodeIsANamed400() {
        val body = batch("").replace(""""ioFederationCode": "300", """, """"fileRef": "TESTFILE01", """)
        val response = restTemplate!!.postForEntity("http://localhost:$port/efact/flat", HttpEntity(body, HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            accept = listOf(MediaType.TEXT_PLAIN, MediaType.APPLICATION_JSON)
        }), String::class.java)
        assertThat(response.statusCode.value()).isEqualTo(400)
        assertThat(response.body).contains("IoFederationCode cannot be null")
    }

    /**
     * ET 20 Z 32 flags whether the patient is identified by a NISS. It was written `patient.ssin!!.isNullOrBlank()`:
     * the `!!` ran before the test it guarded, so a patient identified only by an insurability number, which the
     * writer otherwise handles (Z 8a), was a bare 500. Such a patient now writes the flag 0.
     */
    @Test
    fun aPatientWithoutSsinWritesTheFlagZero() {
        val body = batch("").replace(""""ssin": "86103130262", """, """"insurabilities": [{ "identificationNumber": "22222222222" }], """)
        assertThat(body).doesNotContain("86103130262")
        val zone32 = Record20Description.zoneDescriptionsByZone.getValue("32").position - 1
        val records = flatcore(body)
        assertThat(records.single { it.startsWith("20") }[zone32]).isEqualTo('0')
        assertThat(flatcore(batch("")).single { it.startsWith("20") }[zone32]).isEqualTo('1')
    }
}
