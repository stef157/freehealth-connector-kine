/*
 *
 * Copyright (C) 2018 iCure SA
 *
 * This file is part of FreeHealthConnector.
 *
 * FreeHealthConnector is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation.
 *
 * FreeHealthConnector is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with FreeHealthConnector.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.taktik.freehealth.middleware.service.impl

import org.assertj.core.api.Assertions.assertThat
import org.joda.time.DateTime
import org.joda.time.DateTimeUtils
import org.joda.time.DateTimeZone
import org.junit.After
import org.junit.Test
import org.taktik.connector.technical.adapter.XmlDateNoTzAdapter
import org.taktik.connector.technical.adapter.XmlTimeNoTzAdapter

/**
 * eAttest v3 dates in Belgian time — offline, no eHealth call, whatever the JVM's default zone.
 *
 * Measured on 12-13/11/2026 on the client's dev: a send at 00:09 Belgian time went out with `request/date` on the
 * previous day and was rejected with CE 191 ("date de la requête < date du jour", `BE-KERR-EAT3-ALL v03r04`, case
 * 13). The client now sends Belgian wall-clock digits; `ReferenceDate` must follow, or CE 155 (case 14). And the
 * lexical form of `<time>` must not change: no offset, as the NoTz adapter writes a UTC-zoned DateTime.
 */
class EattestV3ClockOfflineTest {
    private val jvmDefault: DateTimeZone = DateTimeZone.getDefault()

    @After
    fun releaseTheClock() {
        DateTimeUtils.setCurrentMillisSystem()
        DateTimeZone.setDefault(jvmDefault)
    }

    @Test
    fun `ReferenceDate is the Belgian day at 00 09 in winter`() {
        DateTimeUtils.setCurrentMillisFixed(DateTime(2026, 11, 12, 23, 9, 0, DateTimeZone.UTC).millis)

        val now = EattestV3Clock.now()

        assertThat(now.toString("yyyyMMddHHmmss")).isEqualTo("20261113000900")
        assertThat(EattestV3Clock.referenceDate(now).toXMLFormat()).isEqualTo("2026-11-13T00:09:00.000")
    }

    @Test
    fun `ReferenceDate is the Belgian day at 00 09 in summer`() {
        DateTimeUtils.setCurrentMillisFixed(DateTime(2027, 7, 14, 22, 9, 0, DateTimeZone.UTC).millis)

        val now = EattestV3Clock.now()

        assertThat(now.toString("yyyyMMddHHmmss")).isEqualTo("20270715000900")
        assertThat(EattestV3Clock.referenceDate(now).toXMLFormat()).isEqualTo("2027-07-15T00:09:00.000")
    }

    @Test
    fun `the JVM default zone changes nothing`() {
        DateTimeUtils.setCurrentMillisFixed(DateTime(2026, 11, 12, 23, 9, 0, DateTimeZone.UTC).millis)

        for (id in listOf("UTC", "Europe/Brussels", "Asia/Tokyo")) {
            DateTimeZone.setDefault(DateTimeZone.forID(id))
            val now = EattestV3Clock.now()
            assertThat(EattestV3Clock.referenceDate(now).toXMLFormat()).`as`(id).isEqualTo("2026-11-13T00:09:00.000")
            assertThat(XmlTimeNoTzAdapter().marshal(now)).`as`(id).isEqualTo("00:09:00.000")
            assertThat(XmlTimeNoTzAdapter().marshal(EattestV3Clock.dateTime(20261113000900L))).`as`(id)
                .isEqualTo("00:09:00.000")
        }
    }

    @Test
    fun `the date parameter reaches request date and time unchanged, without an offset`() {
        val ref = EattestV3Clock.dateTime(20261113000900L)!!

        assertThat(ref.toString("yyyyMMddHHmmss")).isEqualTo("20261113000900")
        // request/date, request/time, header/date, header/time: XmlDateNoTzAdapter and XmlTimeNoTzAdapter.
        assertThat(XmlDateNoTzAdapter().marshal(ref)).isEqualTo("2026-11-13")
        assertThat(XmlTimeNoTzAdapter().marshal(ref)).isEqualTo("00:09:00.000")
    }

    @Test
    fun `a Brussels-zoned time would carry an offset - the trap the floating form avoids`() {
        val zoned = DateTime(2026, 11, 13, 0, 9, 0, EattestV3Clock.zone)

        assertThat(XmlTimeNoTzAdapter().marshal(zoned)).isEqualTo("00:09:00+01:00")
    }

    @Test
    fun `a time inside the Brussels spring-forward gap keeps its digits instead of failing`() {
        // 28/03/2027 02:30 does not exist in Brussels. Only digits derived in another zone can name it.
        val ref = EattestV3Clock.dateTime(20270328023000L)!!

        assertThat(ref.toString("yyyyMMddHHmmss")).isEqualTo("20270328023000")
        assertThat(XmlTimeNoTzAdapter().marshal(ref)).isEqualTo("02:30:00.000")
    }

    @Test
    fun `no date parameter, no date`() {
        assertThat(EattestV3Clock.dateTime(null)).isNull()
    }

    @Test
    fun `a duplicate that crosses midnight keeps ReferenceDate on the day of request date`() {
        // First attempt 23:50 on 12/11 (Belgian), duplicate replayed at 00:10 on 13/11 (23:10 UTC).
        DateTimeUtils.setCurrentMillisFixed(DateTime(2026, 11, 12, 23, 10, 0, DateTimeZone.UTC).millis)
        val now = EattestV3Clock.now()
        val firstAttempt = 20261112235000L

        val routing = EattestV3Clock.routingReferenceDate(firstAttempt, now)
        val request = EattestV3Clock.dateTime(firstAttempt)!!

        assertThat(routing.toXMLFormat()).isEqualTo("2026-11-12T23:50:00.000")
        assertThat(XmlDateNoTzAdapter().marshal(request)).isEqualTo("2026-11-12")
        assertThat(routing.toXMLFormat()).startsWith(XmlDateNoTzAdapter().marshal(request) + "T")
        // The clock alone would have said the 13th: the CE 155 this avoids.
        assertThat(EattestV3Clock.referenceDate(now).toXMLFormat()).isEqualTo("2026-11-13T00:10:00.000")
    }

    @Test
    fun `without a date parameter ReferenceDate is exactly the clock, as before`() {
        DateTimeUtils.setCurrentMillisFixed(DateTime(2026, 11, 13, 9, 15, 30, DateTimeZone.UTC).millis)
        val now = EattestV3Clock.now()

        assertThat(EattestV3Clock.routingReferenceDate(null, now).toXMLFormat())
            .isEqualTo(EattestV3Clock.referenceDate(now).toXMLFormat())
            .isEqualTo("2026-11-13T10:15:30.000")
    }

    @Test
    fun `the routing ReferenceDate keeps its zoneless lexical form whatever the JVM zone`() {
        DateTimeUtils.setCurrentMillisFixed(DateTime(2026, 11, 12, 23, 9, 0, DateTimeZone.UTC).millis)

        for (id in listOf("UTC", "Europe/Brussels", "Asia/Tokyo")) {
            DateTimeZone.setDefault(DateTimeZone.forID(id))
            val now = EattestV3Clock.now()
            assertThat(EattestV3Clock.routingReferenceDate(20261113000900L, now).toXMLFormat()).`as`(id)
                .isEqualTo("2026-11-13T00:09:00.000")
            assertThat(EattestV3Clock.routingReferenceDate(null, now).toXMLFormat()).`as`(id)
                .isEqualTo("2026-11-13T00:09:00.000")
        }
    }
}
