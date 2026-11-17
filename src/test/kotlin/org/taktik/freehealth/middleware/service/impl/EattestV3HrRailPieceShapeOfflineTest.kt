package org.taktik.freehealth.middleware.service.impl

import be.fgov.ehealth.mycarenet.attest.protocol.v3.SendAttestationResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.taktik.connector.technical.utils.MarshallerHelper

/**
 * **What the HR-Rail piece is, measured against the classes the connector reads with.**
 *
 * The piece (kine-data `tests/fixtures/eattest/hr-rail-267-cleartext.xml`, OA 900, acceptance, 14/11/2026) is a
 * `sendResponse` in the CIN GenSync namespaces — `urn:be:cin:nip:sync:generic`, `urn:be:cin:mycarenet:esb:common:v2` —
 * with the `SendTransactionResponse` as **XML children** of its `Detail`. The connector reads the eHealth side of the
 * exchange: `{urn:be:fgov:ehealth:mycarenet:attest:protocol:v3}SendAttestationResponse`, whose `return` is in
 * `urn:be:fgov:ehealth:mycarenet:commons:protocol:v4` and whose `Detail` is a base64 `@XmlValue byte[]`.
 *
 * So the piece, taken as is, is not a message the connector can receive: unmarshalled with its own classes it yields
 * no `return` at all. Whatever reached the connector on 14/11 was another rendering of it — base64 in a `Detail` of
 * the eHealth namespace, sealed or not. The cleartext path of [EattestV3SendReplyReader] covers a clear **base64**
 * detail; it says nothing of a detail that would carry XML children.
 */
class EattestV3HrRailPieceShapeOfflineTest {
    @Test
    fun thePieceAsDeliveredIsNotInTheNamespacesTheConnectorReads() {
        val piece = javaClass.getResourceAsStream("hr-rail-267-cleartext-send-response-as-delivered.xml")!!.readBytes()
        val response = MarshallerHelper(SendAttestationResponse::class.java, SendAttestationResponse::class.java).toObject(piece)

        assertThat(response.`return`)
            .describedAs("the GenSync `return` is in another namespace than the connector's")
            .isNull()
    }

    /**
     * The control, and the second half of the answer: moved into the connector's namespace, the same piece does yield
     * a `return` and a `Detail` — but the XML children of that `Detail` do not become its bytes. `@XmlValue byte[]`
     * keeps the base64 text only, and the indentation around the children decodes to nothing. Such a detail would
     * read as empty (`EMPTY_BUSINESS_CONTENT`), never as the 267.
     */
    @Test
    fun movedIntoTheConnectorsNamespaceTheXmlChildrenOfTheDetailAreNotItsBytes() {
        val piece = javaClass.getResourceAsStream("hr-rail-267-cleartext-send-response-as-delivered.xml")!!.readBytes()
            .toString(Charsets.UTF_8)
            .replace("urn:be:cin:nip:sync:generic", "urn:be:fgov:ehealth:mycarenet:commons:protocol:v4")
            .replace("urn:be:cin:mycarenet:esb:common:v2", "urn:be:fgov:ehealth:mycarenet:commons:core:v4")
            // GenSync writes `return`, the eHealth schema `Return`
            .replace("<ns2:return>", "<ns2:Return>").replace("</ns2:return>", "</ns2:Return>")
            .toByteArray()
        val response = MarshallerHelper(SendAttestationResponse::class.java, SendAttestationResponse::class.java).toObject(piece)

        assertThat(response.`return`).isNotNull()
        val detail = response.`return`.detail
        assertThat(detail).isNotNull()
        assertThat(detail.contentEncryption).isNull()
        assertThat(org.taktik.freehealth.middleware.exception.isEmptyBusinessContent(detail.value))
            .describedAs("value = ${detail.value?.size} bytes")
            .isTrue()
    }
}
