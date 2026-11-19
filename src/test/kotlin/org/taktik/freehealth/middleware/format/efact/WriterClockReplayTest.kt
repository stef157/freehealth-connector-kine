package org.taktik.freehealth.middleware.format.efact

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.taktik.freehealth.middleware.domain.common.Patient
import org.taktik.freehealth.middleware.dto.efact.InvoiceSender
import org.taktik.freehealth.middleware.dto.efact.InvoicingTreatmentReasonCode
import java.io.StringWriter
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * The creation date of every record comes from the writer's clock (Kiné-Desk, RET-OLI23-D, 19/11/2026).
 *
 * `POST /efact/flatcore` wrote the day of the call, so a batch rebuilt the day after its deposit differed from the
 * file the insurer received on the creation date and on every checksum. With a fixed clock, the record written on
 * any day is the one written on the deposit day.
 */
class WriterClockReplayTest {
    private val zone = ZoneId.of("Europe/Brussels")

    private fun sender() = InvoiceSender().apply {
        nihii = 54123456789L
        bce = 999999922L
        ssin = "12345678901"
        firstName = "Jean"
        lastName = "Kine"
        phoneNumber = 32470000000L
        conventionCode = 0
        professionCode = BelgianInsuranceInvoicingFormatWriter.KINE_PROFESSION_CODE
    }

    private fun patient() = Patient().apply { ssin = "11111111111"; firstName = "Test"; lastName = "Patient" }

    private fun clockOn(day: LocalDate): Clock = Clock.fixed(day.atStartOfDay(zone).plusHours(13).toInstant(), zone)

    private fun footer(clock: Clock): String {
        val sw = StringWriter()
        BelgianInsuranceInvoicingFormatWriter(sw, clock).writeRecordFooter(
            4, sender(), 1L, InvoicingTreatmentReasonCode.Other, "REF1", patient(), "130", listOf(560011L), 2539L, 3164L, 0L,
            false, null, null, null
        )
        return sw.toString().also { assertThat(it).hasSize(350) }
    }

    @Test
    fun aFixedClockWritesTheSameRecordOnAnyDay() {
        val deposit = LocalDate.of(2026, 11, 18)

        assertThat(footer(clockOn(deposit))).isEqualTo(footer(clockOn(deposit)))
        // Sentinel: the day is really written, so another day gives another record.
        assertThat(footer(clockOn(deposit.plusDays(1)))).isNotEqualTo(footer(clockOn(deposit)))
        assertThat(footer(clockOn(deposit))).contains("20261118")
    }
}
