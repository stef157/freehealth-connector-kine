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

/**
 * The business content of an eAttest v3 send reply, read out of its `Detail`.
 *
 * @property kmehrMessage the KMEHR bytes the caller gets back as `kmehrMessage`
 * @property xades the signature that came with it: the XAdES inside the `EncryptedKnownContent`
 * @property decrypted what the detail unsealed to, for the conversation
 */
internal class EattestV3SendReply(
    val sendTransactionResponse: SendTransactionResponse,
    val kmehrMessage: ByteArray,
    val xades: ByteArray?,
    val signatureVerificationResult: SignatureVerificationResult,
    val decrypted: ByteArray?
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
 */
internal class EattestV3SendReplyReader(
    private val unseal: (ByteArray) -> ByteArray?,
    private val verifyInnerXades: (unsealed: ByteArray, xades: ByteArray) -> SignatureVerificationResult,
    private val emptyReply: (decrypted: ByteArray?) -> RuntimeException,
    private val unreadableReply: (cause: Exception, decrypted: ByteArray?) -> RuntimeException
) {
    fun read(detail: BlobType?): EattestV3SendReply {
        val content = detail?.value
        if (isEmptyBusinessContent(content)) throw emptyReply(null)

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
        fun sendTransactionResponseOf(content: ByteArray): SendTransactionResponse =
            MarshallerHelper(SendTransactionResponse::class.java, SendTransactionResponse::class.java).toObject(content)

        fun signatureNotPresent() = SignatureVerificationResult().apply {
            errors.add(SignatureVerificationError.SIGNATURE_NOT_PRESENT)
        }
    }
}
