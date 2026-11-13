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

import org.joda.time.DateTime
import org.joda.time.DateTimeZone
import org.joda.time.LocalDateTime
import javax.xml.datatype.DatatypeConstants
import javax.xml.datatype.DatatypeFactory
import javax.xml.datatype.XMLGregorianCalendar

/**
 * The clock of eAttest v3, in Belgian time.
 *
 * MyCareNet judges `request/date` against its own day: `BE-KERR-EAT3-ALL v03r04` rejects it with CE 146 when it is
 * after today, CE 191 when it is before, and CE 155 when it differs from `Routing/ReferenceDate` (cases 12 to 14;
 * the cancellation's `BE-KERR-EATN-ALL` carries the same three). The container runs in UTC, so `DateTime.now()`
 * put `ReferenceDate` on the previous day between 00:00 and 01:00 (winter) or 02:00 (summer) Belgian time, while
 * a client that supplies `date` in Belgian wall-clock time puts `request/date` on the right day: CE 155. And a
 * client that converted its `date` to UTC to match got CE 191 instead (measured 12-13/11/2026 at 00:09).
 *
 * The neighbouring MyCareNet services already stamp in `Europe/Brussels` (`MemberDataServiceImpl.mcnTimezone`);
 * this does the same for eAttest v3 only, instead of moving the whole JVM with `-Duser.timezone`, which would also
 * move SAML, STS and every other domain.
 *
 * ## Wall-clock times are carried FLOATING, in [DateTimeZone.UTC] — and that is not a time zone
 *
 * `request/date|time` and `header/date|time` go through `XmlDateNoTzAdapter` and `XmlTimeNoTzAdapter`. The time
 * adapter prints `HH:mm:ss.SSS` with no zone **only when the DateTime's zone is UTC** (its `noTimeZone`); any
 * other zone falls back to `XmlTimeAdapter`, which prints an offset (`00:09:00+01:00`). The service has always
 * built its times as `DateTime(0).with…` fields copied from the clock — a floating local time in the JVM's
 * default zone, which is UTC in the container. A Brussels-zoned DateTime would therefore change the wire format
 * of `<time>`. So the Belgian wall-clock fields are carried in a UTC-zoned DateTime, explicitly, so the format
 * holds whatever the JVM's default zone is: the zone is the adapters' "no zone" marker, not a statement about
 * the instant. Only the source of the fields changes: the Belgian clock instead of the UTC one.
 */
internal object EattestV3Clock {
    /** The same zone as `mcnTimezone` in the MemberData and eAgreement services. */
    val zone: DateTimeZone = DateTimeZone.forID("Europe/Brussels")

    /** The zone the NoTz adapters print without an offset: a floating wall-clock time. */
    private val floating: DateTimeZone = DateTimeZone.UTC

    /** Now, as Belgian wall-clock time to the second, floating (see the class comment). */
    fun now(): DateTime = LocalDateTime.now(zone).withMillisOfSecond(0).toDateTime(floating)

    /**
     * `Routing/ReferenceDate`: the wall-clock fields of [now], without a zone — built as before, from a UTC
     * calendar whose fields are the floating ones, so the lexical form is unchanged (`yyyy-MM-ddTHH:mm:ss.SSS`).
     */
    fun referenceDate(now: DateTime): XMLGregorianCalendar =
        DatatypeFactory.newInstance()
            .newXMLGregorianCalendar(now.toLocalDateTime().toDateTime(floating).toGregorianCalendar())
            .apply { timezone = DatatypeConstants.FIELD_UNDEFINED }

    /**
     * `Routing/ReferenceDate` of a send: the request's own `refDateTime`, i.e. the `date` parameter when the client
     * supplies it, Belgian [now] otherwise (13/11/2026).
     *
     * `cross check eAttest v3.docx` (§ Date routage, reported second-hand by the client's R1 report) compares
     * `request/date` with `Routing/ReferenceDate`: CE 155 when they differ (`BE-KERR-EAT3-ALL v03r04`, case 14).
     * A duplicate keeps the first attempt's `date` (its KMEHR must not change, MPTI Duplicata 4.1.2), so a
     * `ReferenceDate` read on the clock put a duplicate that crosses midnight on two different days. Both halves
     * now come from the same value. This avoids the 155, not the 191: `request/date` is still the day before.
     *
     * A normal send is NOT strictly unchanged when the client supplies `date` (Kiné-Desk always does): the
     * `ReferenceDate` moves from the call's clock to the first attempt's stamp, usually seconds earlier, the same
     * day. Without `date`, it is exactly `referenceDate(now)` as before.
     */
    fun routingReferenceDate(longDate: Long?, now: DateTime): XMLGregorianCalendar =
        referenceDate(dateTime(longDate) ?: now)

    /**
     * The `date` parameter, a `yyyyMMddHHmmss` number, as the floating wall-clock time it names. The client sends
     * Belgian wall-clock digits; they reach `request/id`, `request/date|time` and `header/date|time` unchanged.
     * Built in UTC, a time inside the Brussels spring-forward gap cannot fail.
     */
    fun dateTime(longDate: Long?): DateTime? = longDate?.let {
        LocalDateTime(
            (it / 10000000000).toInt(),
            ((it / 100000000) % 100).toInt(),
            ((it / 1000000) % 100).toInt(),
            ((it / 10000) % 100).toInt(),
            ((it / 100) % 100).toInt(),
            (it % 100).toInt()
        ).toDateTime(floating)
    }
}
