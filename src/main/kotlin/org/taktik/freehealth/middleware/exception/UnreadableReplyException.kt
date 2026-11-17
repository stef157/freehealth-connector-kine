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

package org.taktik.freehealth.middleware.exception

import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetConversation

/**
 * The insurer answered, MyCareNet relayed the answer, and the connector **could not read it**: the sealed detail did
 * not unseal, or what it holds (or what a cleartext detail holds) is not the XML the domain expects. The content is
 * not empty — that case is [EmptyBusinessContentException] — it is unreadable.
 *
 * The request **left**: the status is 502, never below 500 (a client reads < 500 as proof nothing was sent, and could
 * replay an attestation). The body carries the conversation — both envelopes, the business request, and whatever the
 * reply decrypted to when it got that far — so the case can be shown to the insurer or the eHealth service desk.
 *
 * ⚠️ The message names the case by [CODE] and **never** carries the text of the cause: kine-data's `FhcFault` reads the
 * `message` alone, and two phrases mean something there — `Premature end of file` (with `Unable to (un)marchall class`)
 * marks a reply that is really empty, and `could not be validated against XSD` is read as proof that nothing left.
 * A JAXB failure on a truncated reply may well say the first, so only the class name of the cause is quoted. The cause
 * itself stays attached, for the log.
 *
 * No apostrophe in the message: `SentryScrubber` reads `'…'` as a quoted value (KINEDESK-SATELLITE-J).
 */
class UnreadableReplyException(
    operation: String,
    val inputReference: String?,
    val nipReference: String?,
    val mycarenetConversation: MycarenetConversation,
    cause: Throwable
) : RuntimeException(
    "$CODE: $operation — the reply from the insurer could not be read (${cause.javaClass.simpleName}): neither its " +
        "acknowledgement nor whether the request was recorded can be known from it " +
        "(inputReference=${inputReference ?: "-"}, nipReference=${nipReference ?: "-"}).",
    cause
) {
    companion object {
        const val CODE = "UNREADABLE_REPLY"
    }
}

/** The first [UnreadableReplyException] in the cause chain of [e], if any. */
fun unreadableReplyIn(e: Throwable): UnreadableReplyException? {
    val seen = mutableSetOf<Throwable>()
    var current: Throwable? = e
    while (current != null && seen.add(current)) {
        if (current is UnreadableReplyException) {
            return current
        }
        current = current.cause
    }
    return null
}
