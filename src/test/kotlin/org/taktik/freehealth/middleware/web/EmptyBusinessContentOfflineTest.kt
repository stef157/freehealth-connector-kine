package org.taktik.freehealth.middleware.web

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver
import org.taktik.freehealth.middleware.dto.ExceptionDto
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetConversation
import org.taktik.freehealth.middleware.exception.EmptyBusinessContentException
import org.taktik.freehealth.middleware.exception.isEmptyBusinessContent
import org.taktik.freehealth.middleware.sentry.SentryScrubber

/**
 * An insurer's reply that decrypts to nothing (OA 900 on acceptance, 12/11/2026, Sentry KINEDESK-SATELLITE-H) is a
 * named 502 carrying the conversation — no longer a bare 500 "Premature end of file".
 */
class EmptyBusinessContentOfflineTest {
    private fun emptyReply() = EmptyBusinessContentException(
        "eAttest v3 send", "20261112214415", "NIP-REF-1",
        MycarenetConversation(
            soapRequest = "<request/>",
            soapResponse = "<response/>",
            transactionRequest = "<SendTransactionRequest/>",
            transactionResponse = "<EncryptedKnownContent><BusinessContent/></EncryptedKnownContent>"
        )
    )

    @Test
    fun nothingAParserCouldReadIsEmpty() {
        assertThat(isEmptyBusinessContent(null)).isTrue()
        assertThat(isEmptyBusinessContent(ByteArray(0))).isTrue()
        assertThat(isEmptyBusinessContent(" \r\n\t".toByteArray())).isTrue()
        assertThat(isEmptyBusinessContent("<a/>".toByteArray())).isFalse()
    }

    @Test
    fun theAdviceAnswersIt502WithTheConversation() {
        assertThat(ExceptionHandlerMethodResolver(ExceptionHandlers::class.java).resolveMethodByThrowable(emptyReply())!!.name)
            .isEqualTo("handleEmptyBusinessContentException")
        val response = ExceptionHandlers().handleEmptyBusinessContentException(
            MockHttpServletRequest("POST", "/eattestv3/send/x/verbose"), emptyReply()
        )
        assertThat(response.statusCode.value()).isEqualTo(502)
        val conversation = response.body!!.mycarenetConversation!!
        assertThat(conversation.soapRequest).isEqualTo("<request/>")
        assertThat(conversation.soapResponse).isEqualTo("<response/>")
        assertThat(conversation.transactionRequest).isEqualTo("<SendTransactionRequest/>")
        assertThat(conversation.transactionResponse).contains("BusinessContent")
    }

    @Test
    fun theMessageNamesTheCaseItsReferencesAndKeepsTheMarkersKineDataMatches() {
        val message = emptyReply().message!!
        assertThat(message).startsWith(EmptyBusinessContentException.CODE)
            .contains("inputReference=20261112214415", "nipReference=NIP-REF-1")
            // kine-data FhcFault::EMPTY_REPLY_MARKERS, both required
            .contains("Premature end of file", "Unable to (un)marchall class")
            .doesNotContain("<request/>", "<response/>")
    }

    @Test
    fun theScrubbedMessageStillNamesTheCaseAndItsReferences() {
        // KINEDESK-SATELLITE-J: an apostrophe in "insurer's" opened a quote the scrubber ran to the next one
        val scrubbed = SentryScrubber.scrub(emptyReply().message)!!
        assertThat(scrubbed).startsWith(EmptyBusinessContentException.CODE)
            .contains("decrypts to no business content", "inputReference=[digits]", "nipReference=NIP-REF-1")
    }

    @Test
    fun theConversationIsFoundThroughAWrapper() {
        val body = ObjectMapper().writeValueAsString(
            ExceptionDto(HttpStatus.BAD_GATEWAY, IllegalStateException(emptyReply()), "/eattestv3/send/x/verbose")
        )
        assertThat(body).contains("\"mycarenetConversation\"", "<SendTransactionRequest/>")
    }
}
