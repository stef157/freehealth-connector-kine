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
 * The insurer answered, MyCareNet relayed the answer, and it decrypts to **no business content**: no
 * `SendTransactionResponse`, hence no acknowledgement, no error, nothing that says whether the attestation was recorded.
 *
 * Measured on acceptance, 12-13/11/2026 (Sentry KINEDESK-SATELLITE-H, kine-data `ehealth_exchanges`): OA 900 answered
 * nine eAttest v3 sends that way, and the very same requests, sent again, got a readable refusal (CE 267, CE 274) —
 * so the empty reply stood for a refusal the insurer did not render. It used to surface as a bare 500
 * `Unable to (un)marchall class … Premature end of file`, JAXB failing on the first byte of nothing.
 *
 * The request **left**: the status is 502, never below 500 (a client reads < 500 as proof nothing was sent). The body
 * carries the conversation — the envelope that left, the reply, the business request and what the reply decrypted to —
 * so the case can be shown to the insurer or the eHealth service desk with its references.
 *
 * ⚠️ The message keeps the two phrases of the old one: kine-data's `FhcFault::EMPTY_REPLY_MARKERS` names the case by
 * matching both. Drop them only once it matches [CODE] instead. Like any `mycarenetConversation`, `soapRequest` carries
 * the CIN licence in clear; the envelopes never reach [message] (logs, Sentry).
 *
 * The message holds **no apostrophe** outside its one quoted phrase: `SentryScrubber` reads `'…'` as a quoted value,
 * and an `insurer's` once swallowed everything up to that phrase, references included (KINEDESK-SATELLITE-J).
 */
class EmptyBusinessContentException(
    operation: String,
    val inputReference: String?,
    val nipReference: String?,
    val mycarenetConversation: MycarenetConversation
) : RuntimeException(
    "$CODE: $operation — the reply from the insurer decrypts to no business content: no acknowledgement, so neither its " +
        "errors nor whether the request was recorded can be read from it " +
        "(inputReference=${inputReference ?: "-"}, nipReference=${nipReference ?: "-"}). " +
        "Formerly reported as 'Unable to (un)marchall class … Premature end of file'."
) {
    companion object {
        const val CODE = "EMPTY_BUSINESS_CONTENT"
    }
}

/** True when [content] holds nothing an XML parser could read: null, empty, or whitespace only. */
fun isEmptyBusinessContent(content: ByteArray?): Boolean =
    content == null || content.all { it == ' '.code.toByte() || it == '\n'.code.toByte() || it == '\r'.code.toByte() || it == '\t'.code.toByte() }

/** The first [EmptyBusinessContentException] in the cause chain of [e], if any. */
fun emptyBusinessContentIn(e: Throwable): EmptyBusinessContentException? {
    val seen = mutableSetOf<Throwable>()
    var current: Throwable? = e
    while (current != null && seen.add(current)) {
        if (current is EmptyBusinessContentException) {
            return current
        }
        current = current.cause
    }
    return null
}
