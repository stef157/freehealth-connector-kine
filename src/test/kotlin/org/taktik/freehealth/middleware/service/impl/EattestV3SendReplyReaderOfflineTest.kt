package org.taktik.freehealth.middleware.service.impl

import be.cin.encrypted.BusinessContent
import be.cin.encrypted.EncryptedKnownContent
import be.fgov.ehealth.mycarenet.commons.core.v4.BlobType
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationError
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver
import org.taktik.connector.technical.exception.MarshallingException
import org.taktik.connector.technical.exception.UnsealConnectorException
import org.taktik.connector.technical.exception.UnsealConnectorExceptionValues
import org.taktik.connector.technical.utils.MarshallerHelper
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetConversation
import org.taktik.freehealth.middleware.exception.EmptyBusinessContentException
import org.taktik.freehealth.middleware.exception.UnreadableReplyException
import org.taktik.freehealth.middleware.web.ExceptionHandlers

/**
 * How the `Detail` of an eAttest v3 send reply is read, offline: unsealing and signature verification are stubbed, the
 * reading and its failures are the real code ([EattestV3SendReplyReader]).
 *
 * A reply that is there but cannot be read — the unseal fails, or JAXB fails on what it yields — used to surface as a
 * bare 500 with no conversation (`MarshallingException`, or the category status of `UnsealConnectorException`). It is
 * now `UNREADABLE_REPLY`, a 502 carrying the conversation, and its message never takes the phrases kine-data reads as
 * an empty reply or as a proof of no send.
 */
class EattestV3SendReplyReaderOfflineTest {
    private val conversation = MycarenetConversation(
        soapRequest = "<request/>",
        soapResponse = "<response/>",
        transactionRequest = "<SendTransactionRequest/>"
    )

    private fun reader(unseal: (ByteArray) -> ByteArray?) = EattestV3SendReplyReader(
        unseal = unseal,
        verifyInnerXades = { _, _ -> SignatureVerificationResult() },
        emptyReply = { decrypted ->
            EmptyBusinessContentException("eAttest v3 send", "20261117100000", "NIP-REF-1",
                conversation.apply { transactionResponse = decrypted?.toString(Charsets.UTF_8) })
        },
        unreadableReply = { cause, decrypted ->
            UnreadableReplyException("eAttest v3 send", "20261117100000", "NIP-REF-1",
                conversation.apply { transactionResponse = decrypted?.toString(Charsets.UTF_8) }, cause)
        }
    )

    private fun detail(content: ByteArray?, contentEncryption: String? = "encryptedForKnownRecipient") = BlobType().apply {
        value = content
        contentEncoding = "none"
        contentType = "text/xml"
        this.contentEncryption = contentEncryption
    }

    private fun sealedBytes() = "0\u0082\u0001\u0000sealed CMS stands here".toByteArray(Charsets.ISO_8859_1)

    private fun encryptedKnownContent(business: ByteArray) =
        MarshallerHelper(EncryptedKnownContent::class.java, EncryptedKnownContent::class.java).toXMLByteArray(
            EncryptedKnownContent().apply { businessContent = BusinessContent().apply { id = "_1"; value = business } }
        )

    private val acceptedResponse =
        ("""<ns5:SendTransactionResponse xmlns:ns5="http://www.ehealth.fgov.be/messageservices/protocol/v1" """ +
            """xmlns="http://www.ehealth.fgov.be/messageservices/core/v1">""" +
            "<response/><acknowledge><iscomplete>true</iscomplete></acknowledge></ns5:SendTransactionResponse>").toByteArray()

    private fun unreadable(unseal: (ByteArray) -> ByteArray?): UnreadableReplyException {
        val thrown = catchThrowable { reader(unseal).read(detail(sealedBytes())) }
        assertThat(thrown).isInstanceOf(UnreadableReplyException::class.java)
        return thrown as UnreadableReplyException
    }

    @Test
    fun aSealedReplyIsStillReadThroughItsEncryptedKnownContent() {
        val reply = reader { encryptedKnownContent(acceptedResponse) }.read(detail(sealedBytes()))

        assertThat(reply.sendTransactionResponse.acknowledge.isIscomplete).isTrue()
        assertThat(reply.kmehrMessage).isEqualTo(acceptedResponse)
        assertThat(reply.xades).isNull()
        assertThat(reply.signatureVerificationResult.errors).containsExactly(SignatureVerificationError.SIGNATURE_NOT_PRESENT)
    }

    @Test
    fun aDetailThatDoesNotUnsealIsAnUnreadableReply() {
        val e = unreadable { throw UnsealConnectorException(UnsealConnectorExceptionValues.ERROR_CRYPTO, RuntimeException("x"), "Data can't be unsealed.") }

        assertThat(e.cause).isInstanceOf(UnsealConnectorException::class.java)
        assertThat(e.mycarenetConversation.soapResponse).isEqualTo("<response/>")
        assertThat(e.mycarenetConversation.transactionResponse).isNull()
    }

    @Test
    fun anUnsealedContentJaxbCannotReadIsAnUnreadableReplyCarryingWhatItUnsealedTo() {
        val e = unreadable { "this is not xml".toByteArray() }

        assertThat(e.cause).isInstanceOf(MarshallingException::class.java)
        assertThat(e.mycarenetConversation.transactionResponse).isEqualTo("this is not xml")
    }

    @Test
    fun aBusinessContentJaxbCannotReadIsAnUnreadableReply() {
        val e = unreadable { encryptedKnownContent("<truncated".toByteArray()) }

        assertThat(e.cause).isInstanceOf(MarshallingException::class.java)
        assertThat(e.cause!!.message)
            .describedAs("the cause may say anything — which is why the message never quotes it")
            .isNotNull()
    }

    /** The empty cases keep their own exception and their markers: unchanged by this batch. */
    @Test
    fun anEmptyContentIsStillAnEmptyReplyAndNeverAnUnreadableOne() {
        assertThat(catchThrowable { reader { ByteArray(0) }.read(detail(sealedBytes())) })
            .isInstanceOf(EmptyBusinessContentException::class.java)
        assertThat(catchThrowable { reader { encryptedKnownContent(ByteArray(0)) }.read(detail(sealedBytes())) })
            .isInstanceOf(EmptyBusinessContentException::class.java)
        assertThat(catchThrowable { reader { error("never unsealed") }.read(detail(ByteArray(0))) })
            .describedAs("a detail with nothing in it is empty before it is unsealable")
            .isInstanceOf(EmptyBusinessContentException::class.java)
    }

    @Test
    fun theMessageNamesTheCaseAndNeverTheMarkersKineDataReadsOtherwise() {
        val message = unreadable { encryptedKnownContent("<truncated".toByteArray()) }.message!!

        assertThat(message).startsWith(UnreadableReplyException.CODE + ":")
            .contains("inputReference=20261117100000", "nipReference=NIP-REF-1", "MarshallingException")
            // kine-data FhcFault: EMPTY_REPLY_MARKERS (a really empty reply) and PROOF_OF_NO_SEND
            .doesNotContain("Premature end of file", "Unable to (un)marchall class", "could not be validated against XSD")
            .doesNotContain("'")
    }

    @Test
    fun theAdviceAnswersIt502WithTheConversation() {
        val e = unreadable { "this is not xml".toByteArray() }

        assertThat(ExceptionHandlerMethodResolver(ExceptionHandlers::class.java).resolveMethodByThrowable(e)!!.name)
            .isEqualTo("handleUnreadableReplyException")
        val response = ExceptionHandlers().handleUnreadableReplyException(
            MockHttpServletRequest("POST", "/eattestv3/send/x/verbose"), e
        )
        assertThat(response.statusCode.value()).isEqualTo(502)
        assertThat(response.body!!.message).startsWith(UnreadableReplyException.CODE)
        val body = response.body!!.mycarenetConversation!!
        assertThat(body.soapRequest).isEqualTo("<request/>")
        assertThat(body.soapResponse).isEqualTo("<response/>")
        assertThat(body.transactionRequest).isEqualTo("<SendTransactionRequest/>")
        assertThat(body.transactionResponse).isEqualTo("this is not xml")
    }
}
