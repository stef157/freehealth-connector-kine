package org.taktik.connector.business.genericasync.service.impl

import be.cin.nip.async.generic.GetResponse
import jakarta.xml.bind.JAXBContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.Test
import org.taktik.connector.technical.validator.ValidatorHelper
import java.io.StringReader
import javax.xml.transform.stream.StreamSource

/**
 * The schema the GenAsync handler chain validates a get response against, offline: no eHealth/MyCareNet call,
 * no identity, no secret. The schemas are the classpath files that [GenAsyncServiceImpl.build] loads, reached
 * through [GenAsyncServiceImpl.schemaFor], not a copy and not a file outside the repository.
 *
 * Why (23/11/2026): the eAgreement get of 13:00 on dev failed with "cvc-complex-type.3.2.2: Attribute
 * 'MessageVersion' is not allowed to appear in element 'ns2:Detail'". OA 100 had just granted an agreement,
 * and its response carries Blob/@MessageVersion, which commonTypes-v1.5 declares (optional) and v1.4 does not.
 * One refused message fails the whole get, so every decision in the mailbox was stuck behind it.
 */
class GenAsyncSchemaVersionOfflineTest {
    private fun getResponse(detailAttributes: String) = """
        <ns3:getResponse xmlns:ns3="urn:be:cin:nip:async:generic" xmlns:ns2="urn:be:cin:types:v1"
                         xmlns:ns4="urn:be:cin:mycarenet:esb:common:v2">
          <ns3:return MsgCount="1" TAckCount="0">
            <ns3:MsgResponse>
              <ns3:CommonOutput>
                <ns4:InputReference>TEST-INPUT-REF</ns4:InputReference>
                <ns4:NIPReference>TEST-NIP-REF</ns4:NIPReference>
              </ns3:CommonOutput>
              <ns3:Detail ContentType="text/xml" ContentEncoding="deflate"
                          ContentEncryption="encryptedForKnownRecipient" MessageName="eAgreement-response"
                          Reference="TEST-REFERENCE"$detailAttributes>AAAA</ns3:Detail>
              <ns3:Xades-t>AAAA</ns3:Xades-t>
            </ns3:MsgResponse>
          </ns3:return>
        </ns3:getResponse>
    """.trimIndent()

    private val withMessageVersion = getResponse(""" MessageVersion="test-version"""")
    private val withoutMessageVersion = getResponse("")

    private fun validate(xml: String, schema: String) =
        ValidatorHelper.validate(StreamSource(StringReader(xml)), false, schema)

    @Test
    fun theEagreementChannelAcceptsADetailWithMessageVersion() {
        validate(withMessageVersion, GenAsyncServiceImpl.schemaFor("eagreement"))
    }

    @Test
    fun theEagreementChannelStillAcceptsADetailWithoutMessageVersion() {
        validate(withoutMessageVersion, GenAsyncServiceImpl.schemaFor("eagreement"))
    }

    /** The failure of 23/11/2026, reproduced: what the eAgreement channel validated against until then. */
    @Test
    fun theV14SchemaRefusesMessageVersion() {
        validate(withoutMessageVersion, GenAsyncServiceImpl.GENERIC_ASYNC_V1_4)
        assertThatThrownBy { validate(withMessageVersion, GenAsyncServiceImpl.GENERIC_ASYNC_V1_4) }
            .hasMessageContaining("MessageVersion")
    }

    /** MemberData, eFact and DMG were not measured on 1.5: they keep the schema they had. */
    @Test
    fun theOtherChannelsKeepTheV14Schema() {
        listOf("mda", "invoicing", "invoicing-mediprima", "dmg").forEach {
            assertThat(GenAsyncServiceImpl.schemaFor(it)).isEqualTo(GenAsyncServiceImpl.GENERIC_ASYNC_V1_4)
        }
        assertThat(GenAsyncServiceImpl.schemaFor("eagreement")).isEqualTo(GenAsyncServiceImpl.GENERIC_ASYNC_V1_5)
    }

    /** The value reaches the JAXB object, hence the `transactionResponse` piece the get returns. */
    @Test
    fun messageVersionIsUnmarshalled() {
        val response = JAXBContext.newInstance(GetResponse::class.java).createUnmarshaller()
            .unmarshal(StreamSource(StringReader(withMessageVersion)), GetResponse::class.java).value
        val detail = response.`return`.msgResponses.single().detail
        assertThat(detail.messageVersion).isEqualTo("test-version")
        assertThat(detail.messageName).isEqualTo("eAgreement-response")
    }
}
