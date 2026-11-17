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

import be.cin.encrypted.EncryptedKnownContent
import be.fgov.ehealth.messageservices.mycarenet.core.v1.SendTransactionResponse
import be.fgov.ehealth.mycarenet.commons.core.v4.BlobType
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationError
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationResult
import org.taktik.connector.technical.exception.MarshallingException
import org.taktik.connector.technical.exception.UnsealConnectorException
import org.taktik.connector.technical.utils.MarshallerHelper
import org.taktik.freehealth.middleware.exception.isEmptyBusinessContent
import java.io.ByteArrayInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException

/**
 * The business content of an eAttest v3 send reply, read out of its `Detail`.
 *
 * @property kmehrMessage the KMEHR bytes the caller gets back as `kmehrMessage`
 * @property xades the signature that came with it: the XAdES inside the `EncryptedKnownContent` for a sealed detail,
 * the envelope's `Xades-T` for a cleartext one
 * @property decrypted what the detail unsealed to, for the conversation; null for a cleartext detail
 * @property cleartext true when the detail held the KMEHR response in clear
 */
internal class EattestV3SendReply(
    val sendTransactionResponse: SendTransactionResponse,
    val kmehrMessage: ByteArray,
    val xades: ByteArray?,
    val signatureVerificationResult: SignatureVerificationResult,
    val decrypted: ByteArray?,
    val cleartext: Boolean = false
)

/**
 * Reads the `Detail` of an eAttest v3 send reply, with no eHealth call and no certificate of its own: unsealing and
 * signature verification are handed in, so the reading itself is testable offline.
 *
 * Every way of failing is named, each with the conversation the caller builds:
 * - a content that is really empty — the raw detail, what it unseals to, or the `BusinessContent` inside — is
 *   [emptyReply] (`EMPTY_BUSINESS_CONTENT`, OA 900 on acceptance, 12/11/2026);
 * - a content that is there but cannot be read — the unseal fails, or JAXB fails on what it yields — is
 *   [unreadableReply] (`UNREADABLE_REPLY`).
 *
 * Only [UnsealConnectorException] and [MarshallingException] become an unreadable reply: anything else is not a
 * reading failure, and the empty-reply exceptions must cross untouched.
 *
 * ## A detail in clear
 *
 * The CIN workbook (`CIN Messages definition eattest v3.xlsx`, sheet GenSync, row `E-ATTEST`, as transcribed by
 * kine-data's EAT-CLAIR report of 17/11/2026) wants the send reply sealed: `EncryptedKnownContent` around the KMEHR,
 * `@ContentEncryption = encryptedForKnownRecipient`. HR-Rail (OA 900, acceptance, 14/11/2026) showed a refusal —
 * CE 267 on `decisionreference` — with the `SendTransactionResponse` in the detail, no `ContentEncryption`, no XAdES.
 * That piece is a CIN GenSync view (KMEHR as XML children), not bytes this connector received
 * ([EattestV3HrRailPieceShapeOfflineTest]); a cleartext detail encoded in base64, the form read here, is not observed.
 *
 * Such a detail is recognised **on its bytes** before anything is unsealed ([isCleartext]): no `contentEncryption`
 * attribute, and a content whose root element is the protocol `SendTransactionResponse`. It is then read as is, and
 * its signature is the envelope's `Xades-T`, verified as `cancelAttest` does (its absence is `SIGNATURE_NOT_PRESENT`).
 * Never by trying the unsealer and falling back on its failure: an unseal that fails on a sealed detail is an
 * unreadable reply, not a cue to read the CMS bytes as XML.
 */
internal class EattestV3SendReplyReader(
    private val unseal: (ByteArray) -> ByteArray?,
    private val verifyInnerXades: (unsealed: ByteArray, xades: ByteArray) -> SignatureVerificationResult,
    private val verifyEnvelopeXadesT: (xadesT: ByteArray) -> SignatureVerificationResult = { signatureNotPresent() },
    private val emptyReply: (decrypted: ByteArray?) -> RuntimeException,
    private val unreadableReply: (cause: Exception, decrypted: ByteArray?) -> RuntimeException
) {
    fun read(detail: BlobType?, envelopeXadesT: ByteArray? = null): EattestV3SendReply {
        val content = detail?.value
        if (isEmptyBusinessContent(content)) throw emptyReply(null)

        if (isCleartext(detail)) {
            val sendTransactionResponse = try {
                sendTransactionResponseOf(content!!)
            } catch (e: MarshallingException) {
                throw unreadableReply(e, content)
            }
            val signatureVerificationResult = envelopeXadesT?.let { verifyEnvelopeXadesT(it) } ?: signatureNotPresent()
            return EattestV3SendReply(sendTransactionResponse, content!!, envelopeXadesT, signatureVerificationResult, null, cleartext = true)
        }

        val unsealed = try {
            unseal(content!!)
        } catch (e: UnsealConnectorException) {
            throw unreadableReply(e, null)
        }
        if (isEmptyBusinessContent(unsealed)) throw emptyReply(null)

        val encryptedKnownContent = try {
            MarshallerHelper(EncryptedKnownContent::class.java, EncryptedKnownContent::class.java).toObject(unsealed!!)
        } catch (e: MarshallingException) {
            throw unreadableReply(e, unsealed)
        }
        val businessContent = encryptedKnownContent?.businessContent?.value
        if (isEmptyBusinessContent(businessContent)) throw emptyReply(unsealed)

        val xades = encryptedKnownContent!!.xades
        val signatureVerificationResult = xades?.let { verifyInnerXades(unsealed!!, it) } ?: signatureNotPresent()

        val sendTransactionResponse = try {
            sendTransactionResponseOf(businessContent!!)
        } catch (e: MarshallingException) {
            throw unreadableReply(e, unsealed)
        }

        return EattestV3SendReply(sendTransactionResponse, businessContent, xades, signatureVerificationResult, unsealed)
    }

    companion object {
        const val PROTOCOL_NAMESPACE = "http://www.ehealth.fgov.be/messageservices/protocol/v1"
        const val SEND_TRANSACTION_RESPONSE = "SendTransactionResponse"

        /**
         * True when [detail] holds the KMEHR response in clear: no `contentEncryption` attribute **and** a content
         * whose root element is `{protocol/v1}SendTransactionResponse`. Either alone is not enough — an attribute
         * left out of a sealed detail must not send CMS bytes to JAXB, and a cleartext response announced as
         * encrypted is not ours to second-guess.
         */
        fun isCleartext(detail: BlobType?): Boolean =
            detail != null && detail.contentEncryption.isNullOrBlank() && rootIsSendTransactionResponse(detail.value)

        /**
         * The name of the first element of [content], read by a StAX parser that resolves no DTD and no external
         * entity (these are the insurer's bytes). Anything that is not well-formed up to that element — a CMS
         * structure, nothing at all — is not a `SendTransactionResponse`.
         */
        fun rootIsSendTransactionResponse(content: ByteArray?): Boolean {
            if (content == null || content.isEmpty()) return false
            val factory = XMLInputFactory.newInstance().apply {
                setProperty(XMLInputFactory.SUPPORT_DTD, false)
                setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
                setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
            }
            return try {
                val reader = factory.createXMLStreamReader(ByteArrayInputStream(content))
                try {
                    while (reader.hasNext()) {
                        if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                            return reader.localName == SEND_TRANSACTION_RESPONSE && reader.namespaceURI == PROTOCOL_NAMESPACE
                        }
                    }
                    false
                } finally {
                    reader.close()
                }
            } catch (e: XMLStreamException) {
                false
            } catch (e: RuntimeException) {
                false
            }
        }

        fun sendTransactionResponseOf(content: ByteArray): SendTransactionResponse =
            MarshallerHelper(SendTransactionResponse::class.java, SendTransactionResponse::class.java).toObject(content)

        fun signatureNotPresent() = SignatureVerificationResult().apply {
            errors.add(SignatureVerificationError.SIGNATURE_NOT_PRESENT)
        }
    }
}
