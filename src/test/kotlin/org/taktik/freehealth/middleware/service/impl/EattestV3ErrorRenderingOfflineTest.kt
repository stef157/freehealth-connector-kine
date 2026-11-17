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

import be.fgov.ehealth.messageservices.mycarenet.core.v1.RequestType
import be.fgov.ehealth.messageservices.mycarenet.core.v1.SendTransactionRequest
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDERRORMYCARENET
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDERRORMYCARENETschemes
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDTRANSACTION
import be.fgov.ehealth.standards.kmehr.mycarenet.cd.v1.CDTRANSACTIONschemes
import be.fgov.ehealth.standards.kmehr.mycarenet.dt.v1.TextType
import be.fgov.ehealth.standards.kmehr.mycarenet.id.v1.IDHCPARTY
import be.fgov.ehealth.standards.kmehr.mycarenet.id.v1.IDHCPARTYschemes
import be.fgov.ehealth.standards.kmehr.mycarenet.id.v1.IDKMEHR
import be.fgov.ehealth.standards.kmehr.mycarenet.id.v1.IDKMEHRschemes
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.AuthorType
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.ErrorMyCarenetType
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.FolderType
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.HcpartyType
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.Kmehrmessage
import be.fgov.ehealth.standards.kmehr.mycarenet.schema.v1.TransactionType
import org.taktik.connector.business.recipeprojects.core.utils.MarshallerHelper
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.junit4.SpringRunner
import org.taktik.freehealth.middleware.MyTestsConfiguration
import org.springframework.context.annotation.Import

/**
 * What an eAttest v3 acknowledgement's errors turn into, offline: no eHealth call, no certificate — the
 * acknowledgement is built by hand and rendered against a request built by hand.
 *
 * `ErrorMyCarenetType` codes its reason under one of the two — and only two — values of
 * `CDERRORMYCARENETschemes`: `CD-ERROR` for an error, `CD-REFUSAL-MYCARENET` for a refusal. Reading only the
 * first meant a refusal produced no `MycarenetError` at all, so the response came back `iscomplete = false`
 * with `errors = []`: a refusal with no motive, which is the whole diagnostic a caller gets on eAttest.
 *
 * The other half is the catalogue. `/be/errors/eAttestErrors.json` holds 183 (path, code) entries; a pair it
 * does not hold used to render as nothing, discarding the `description` the insurer itself sent.
 */
@RunWith(SpringRunner::class)
@Import(MyTestsConfiguration::class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EattestV3ErrorRenderingOfflineTest {
    @Autowired
    private val eattestV3Service: EattestV3ServiceImpl? = null

    private val service get() = eattestV3Service!!

    /**
     * A request the error urls can be resolved against. The catalogue's paths are unprefixed — `/SendTransactionRequest/…`
     * — so the fixture is unprefixed too, which is what makes the resolved branch reachable here.
     */
    private fun request(requestId: String = "00000000000.20260907120000") =
        """<SendTransactionRequest><request><id>$requestId</id><date>20260907</date></request></SendTransactionRequest>"""
            .toByteArray()

    private fun acknowledgeError(
        code: String,
        scheme: CDERRORMYCARENETschemes?,
        url: String?,
        description: String? = null
    ) = ErrorMyCarenetType().apply {
        cds.add(CDERRORMYCARENET().apply { this.s = scheme; this.value = code })
        this.url = url
        description?.let { this.description = TextType().apply { l = "fr"; value = it } }
    }

    /** The load-bearing half: a refusal must reach the caller at all. */
    @Test
    fun aRefusalIsNotDroppedOnTheFloor() {
        val errors = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "156",
                    scheme = CDERRORMYCARENETschemes.CD_REFUSAL_MYCARENET,
                    url = "/SendTransactionRequest/request/id",
                    description = "Le dispensateur n'est pas reconnu pour cette prestation"
                )
            ),
            request()
        )

        assertThat(errors)
            .describedAs("a CD-REFUSAL-MYCARENET reason used to yield an empty set, i.e. iscomplete=false with errors=[]")
            .isNotEmpty()
        assertThat(errors.map { it.code }).contains("156")
    }

    /**
     * A (path, code) pair the catalogue does not hold keeps the words the insurer sent, rather than rendering as
     * nothing. `value` still names the offending node of our own request.
     */
    @Test
    fun anErrorAbsentFromTheCatalogueKeepsTheInsurersOwnWords() {
        val errors = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "999",
                    scheme = CDERRORMYCARENETschemes.CD_ERROR,
                    url = "/SendTransactionRequest/request/id",
                    description = "Motif que le catalogue ne traduit pas"
                )
            ),
            request(requestId = "00000000000.20260907120000")
        )

        assertThat(errors).hasSize(1)
        val error = errors.single()
        assertThat(error.code).isEqualTo("999")
        assertThat(error.msgFr).isEqualTo("Motif que le catalogue ne traduit pas")
        assertThat(error.msgNl).isEqualTo("Motif que le catalogue ne traduit pas")
        assertThat(error.path).isEqualTo("/SendTransactionRequest/request/id")
        assertThat(error.value)
            .describedAs("the offending node of our own request, which the message never names")
            .isEqualTo("00000000000.20260907120000")
    }

    /** A `cd` whose scheme attribute is absent still carries a code, and it must not be lost either. */
    @Test
    fun aCodeWithNoSchemeStillSurfaces() {
        val errors = service.errorsOf(
            listOf(acknowledgeError(code = "111", scheme = null, url = "/SendTransactionRequest/request/id")),
            request()
        )

        assertThat(errors.map { it.code }).contains("111")
    }

    /**
     * The catalogue is a set of templates, not a scratchpad.
     *
     * `eAttestErrors` is read once into the singleton `@Service`, so rendering an error by writing `value` on the
     * catalogue entry itself published one caller's offending node — here the request id, elsewhere an SSIN — into
     * the entry every other caller reads. Two renderings of the same (path, code) pair must not see each other.
     */
    @Test
    fun renderingAnErrorDoesNotWriteIntoTheSharedCatalogue() {
        fun renderOnce(requestId: String) = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "111",
                    scheme = CDERRORMYCARENETschemes.CD_ERROR,
                    url = "/SendTransactionRequest/request/id"
                )
            ),
            request(requestId = requestId)
        ).single()

        val first = renderOnce("11111111111.20260907120000")
        assertThat(first.msgFr)
            .describedAs("uid 1 of the catalogue, i.e. the matched branch and not the fallback")
            .isEqualTo("Le format de l'identification de la requête n'est pas complété ou est erroné")
        assertThat(first.value).isEqualTo("11111111111.20260907120000")

        val second = renderOnce("22222222222.20260907130000")

        assertThat(second.value).isEqualTo("22222222222.20260907130000")
        assertThat(first.value)
            .describedAs("the first caller's node, after a second caller rendered the same catalogue entry")
            .isEqualTo("11111111111.20260907120000")
        assertThat(first).isNotSameAs(second)
    }

    /**
     * The 27 catalogue entries carrying a `regex` are the "missing element" errors — the commonest kind. They
     * are reachable only if the parent resolves: the entry's `path` stops on a `transaction[…]` or an
     * `item[…]` and the `regex` carries the absent child's name, which is why the truncation lines up.
     *
     * Here uid 52 / code 100, `regex = not.+patientpaid`: the amount charged to the patient is missing from
     * the CGA transaction. And `value` must stay empty — the parent's `textContent` would be everything the
     * transaction holds, which is neither the offending value nor ours to hand back.
     */
    @Test
    fun aMissingElementResolvesItsParentAndCarriesNoValue() {
        val request = SendTransactionRequest().apply {
            kmehrmessage = Kmehrmessage().apply {
                folders.add(FolderType().apply {
                    transactions.add(TransactionType().apply {
                        cds.add(CDTRANSACTION().apply {
                            s = CDTRANSACTIONschemes.CD_TRANSACTION_MYCARENET
                            sv = "1.0"
                            value = "cga"
                        })
                        author = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY
                                    sv = "1.0"
                                    value = "00000000000"
                                })
                            })
                        }
                    })
                })
            }
        }
        val marshalled = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java)
            .toXMLByteArray(request)

        val error = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "100",
                    scheme = CDERRORMYCARENETschemes.CD_ERROR,
                    url = "/SendTransactionRequest/kmehrmessage/folder/transaction/not(*:patientpaid)"
                )
            ),
            marshalled
        ).single()

        assertThat(error.uid).describedAs("the regex entry of the catalogue was reached").isEqualTo("52")
        assertThat(error.msgFr).isEqualTo("Le  montant porté en compte au patient est manquant")
        assertThat(error.path).isEqualTo("/SendTransactionRequest/kmehrmessage/folder/transaction[cga]")
        assertThat(error.value)
            .describedAs("the parent's whole text content is not the offending value")
            .isNull()
    }

    /** No error, or no acknowledged error list at all, is not an error. */
    @Test
    fun anAcknowledgementWithoutErrorsRendersNone() {
        assertThat(service.errorsOf(null, request())).isEmpty()
        assertThat(service.errorsOf(listOf(), request())).isEmpty()
    }
    /**
     * The catalogue is consulted on the request the call sites really send.
     *
     * The inverse of what `5cb8800f3` pinned. `MarshallerHelper(SendTransactionRequest…)` marshals the
     * request qualified — root `ns5:SendTransactionRequest` under `messageservices/protocol/v1`, its children
     * under the default `messageservices/core/v1` — while the catalogue's paths are unprefixed, so the
     * unprefixed name tests matched nothing and every error fell to "xpath invalide", losing `uid`, `path`,
     * `value` and the catalogue's messages. Resolution now goes through `namespaceAgnostic`.
     */
    @Test
    fun theCatalogueIsConsultedOnARealMarshalledRequest() {
        val request = SendTransactionRequest().apply {
            this.request = RequestType().apply {
                id = IDKMEHR().apply {
                    s = IDKMEHRschemes.ID_KMEHR
                    sv = "1.0"
                    value = "00000000000.20260907120000"
                }
            }
        }
        val marshalled = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java)
            .toXMLByteArray(request)

        assertThat(String(marshalled))
            .describedAs("the request the call sites send is namespace-qualified")
            .contains("""xmlns="http://www.ehealth.fgov.be/messageservices/core/v1"""")

        // uid 1 of the catalogue: path /SendTransactionRequest/request/id, code 111 — the pair this holds.
        val error = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "111",
                    scheme = CDERRORMYCARENETschemes.CD_ERROR,
                    url = "/SendTransactionRequest/request/id"
                )
            ),
            marshalled
        ).single()

        assertThat(error.uid).describedAs("the catalogue entry was reached").isEqualTo("1")
        assertThat(error.code).isEqualTo("111")
        assertThat(error.msgFr)
            .isEqualTo("Le format de l'identification de la requête n'est pas complété ou est erroné")
        assertThat(error.locFr).isEqualTo("Id de la requête")
        assertThat(error.path).isEqualTo("/SendTransactionRequest/request/id")
        assertThat(error.value)
            .describedAs("the offending node of our own request")
            .isEqualTo("00000000000.20260907120000")
    }

    /**
     * A node deep inside the kmehr message, where the predicates `nodeDescr` rebuilds have to line up with
     * the catalogue's own — half the value of the fix, and never exercised until now.
     *
     * The entry is uid 51, code 156,
     * `/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id`: the author of the CGA
     * transaction disagreeing with the author of the request. That is the very error CLAUDE.md's smoke of
     * 31/08 reports on the author NIHII.
     */
    @Test
    fun aDeepKmehrNodeMatchesItsCataloguePredicates() {
        val request = SendTransactionRequest().apply {
            kmehrmessage = Kmehrmessage().apply {
                folders.add(FolderType().apply {
                    transactions.add(TransactionType().apply {
                        cds.add(CDTRANSACTION().apply {
                            s = CDTRANSACTIONschemes.CD_TRANSACTION_MYCARENET
                            sv = "1.0"
                            value = "cga"
                        })
                        author = AuthorType().apply {
                            hcparties.add(HcpartyType().apply {
                                ids.add(IDHCPARTY().apply {
                                    s = IDHCPARTYschemes.ID_HCPARTY
                                    sv = "1.0"
                                    value = "00000000000"
                                })
                            })
                        }
                    })
                })
            }
        }
        val marshalled = MarshallerHelper(SendTransactionRequest::class.java, SendTransactionRequest::class.java)
            .toXMLByteArray(request)

        val error = service.errorsOf(
            listOf(
                acknowledgeError(
                    code = "156",
                    scheme = CDERRORMYCARENETschemes.CD_ERROR,
                    url = "/SendTransactionRequest/kmehrmessage/folder/transaction/author/hcparty/id"
                )
            ),
            marshalled
        ).single()

        assertThat(error.uid)
            .describedAs("nodeDescr must rebuild transaction[cga] to meet the catalogue")
            .isEqualTo("51")
        assertThat(error.path)
            .isEqualTo("/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id")
        assertThat(error.value).isEqualTo("00000000000")
        assertThat(error.msgFr).contains("incohérente avec celle de l'auteur de la requête")
    }

    /**
     * **The url MyCareNet really sends for a kmehr acknowledgement error, observed on the acceptance
     * platform.** Captured twice from `mycarenetConversation.transactionResponse` on scenario 8 of the CIN
     * physiotherapist procedure — 26/08/2026 and 07/09/2026 — as the `kmehr:url` of error 156.
     *
     * Two things about its shape, and the second is why this test exists. MyCareNet writes it **already
     * namespace-agnostic**, in the `* [local-name() = 'x']` form (separator spaced out here: Kotlin nests
     * block comments and the raw form would open one). And unlike the Chapter IV location published in
     * `kmehrResponseWithError.xml`, it pins **no** `namespace-uri()`, so it stays far under the JDK's
     * `jdk.xml.xpathExprOpLimit` of 100 operators — which is why eAttest resolves where that one cannot
     * compile at all. `ObservedErrorLocationsTest` measures the Chapter IV side.
     */
    private val observedUrl =
        """*[local-name() = 'SendTransactionRequest']/*[local-name() = 'kmehrmessage']/*[local-name() = 'folder']/*[local-name() = 'transaction'][*[local-name() = 'cd'][.="cga"]]/*[local-name() = 'author']/*[local-name() = 'hcparty']/*[local-name() = 'id'][@S="ID-HCPARTY"]"""

    /**
     * The request shape the url is resolved against, with the three namespaces the wire really carries —
     * `messageservices/protocol/v1` on the root, `messageservices/core/v1` on `kmehrmessage`,
     * `standards/kmehr/schema/v1` below — measured on the same captures. Identifiers are synthetic: this
     * fixture is committed, and a real capture carries a patient SSIN.
     */
    private fun qualifiedRequest(authorNihii: String = "00000000000") =
        ("""<ns5:SendTransactionRequest xmlns:ns5="http://www.ehealth.fgov.be/messageservices/protocol/v1" """ +
            """xmlns="http://www.ehealth.fgov.be/messageservices/core/v1" """ +
            """xmlns:ns2="http://www.ehealth.fgov.be/standards/kmehr/schema/v1">""" +
            "<kmehrmessage><ns2:folder><ns2:transaction>" +
            """<ns2:cd S="CD-TRANSACTION-MYCARENET" SV="1.0">cga</ns2:cd>""" +
            """<ns2:author><ns2:hcparty><ns2:id S="ID-HCPARTY" SV="1.0">$authorNihii</ns2:id>""" +
            "</ns2:hcparty></ns2:author>" +
            "</ns2:transaction></ns2:folder></kmehrmessage></ns5:SendTransactionRequest>").toByteArray()

    /**
     * **The observed url resolves, and lands on the entry an acceptance call really returned.**
     *
     * Scenario 8 answered `iscomplete=false` with exactly one error — uid 51, code 156, path
     * `/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id`, `value` the author
     * NIHII of our own request — on 26/08/2026 and again on 07/09/2026, field for field. Since
     * `eAttestErrors.json` holds no null-path entry and code 156 carries four, only `it.path == base` can
     * produce that, so the path this test asserts is the one the catalogue correction had to get right.
     */
    @Test
    fun theUrlObservedOnAcceptanceResolvesToTheCatalogueEntry() {
        val errors = service.errorsOf(
            listOf(acknowledgeError(code = "156", scheme = CDERRORMYCARENETschemes.CD_ERROR, url = observedUrl)),
            qualifiedRequest(authorNihii = "00000000000")
        )

        assertThat(errors).hasSize(1)
        assertThat(errors.single().uid)
            .describedAs("the entry an acceptance call returned twice for this url")
            .isEqualTo("51")
        assertThat(errors.single().path)
            .isEqualTo("/SendTransactionRequest/kmehrmessage/folder/transaction[cga]/author/hcparty/id")
        assertThat(errors.single().value)
            .describedAs("value is the offending node of our own request, so resolution really happened")
            .isEqualTo("00000000000")
    }

    /**
     * The two pure steps leave the observed url alone: it arrives agnostic, and it carries no `not(` step.
     * So on eAttest the rewrite is a no-op — what made this location resolve is nothing this batch added,
     * and the smoke of 07/09/2026 is a non-regression, not a repair.
     */
    @Test
    fun theRewritesAreNoOpsOnTheObservedUrl() {
        assertThat(ErrorLocationPath.namespaceAgnostic(observedUrl)).isEqualTo(observedUrl)
        assertThat(ErrorLocationPath.resolvableSteps(observedUrl)).isEqualTo(observedUrl)
    }

    /**
     * A CGD transaction as the service builds it for a physiotherapist under an agreement: one claim, a
     * prescriber, and the `decisionreference` item whose content id carries `SL="OAreferencesystemname"`.
     * Same three namespaces as [qualifiedRequest]; the reference and the prescriber are synthetic.
     */
    private fun cgdRequest(withPatientPaid: Boolean = true) =
        ("""<ns5:SendTransactionRequest xmlns:ns5="http://www.ehealth.fgov.be/messageservices/protocol/v1" """ +
            """xmlns="http://www.ehealth.fgov.be/messageservices/core/v1" """ +
            """xmlns:ns2="http://www.ehealth.fgov.be/standards/kmehr/schema/v1">""" +
            "<kmehrmessage><ns2:folder><ns2:transaction>" +
            """<ns2:cd S="CD-TRANSACTION-MYCARENET" SV="1.0">cgd</ns2:cd>""" +
            """<ns2:item><ns2:cd S="CD-ITEM-MYCARENET" SV="1.6">claim</ns2:cd></ns2:item>""" +
            """<ns2:item><ns2:cd S="CD-ITEM" SV="1.11">requestor</ns2:cd>""" +
            """<ns2:content><ns2:hcparty><ns2:id S="ID-HCPARTY" SV="1.0">22222222222</ns2:id></ns2:hcparty></ns2:content></ns2:item>""" +
            (if (withPatientPaid) """<ns2:item><ns2:cd S="CD-ITEM-MYCARENET" SV="1.6">patientpaid</ns2:cd>""" +
                """<ns2:cost><ns2:decimal>0.00</ns2:decimal></ns2:cost></ns2:item>""" else "") +
            """<ns2:item><ns2:cd S="CD-ITEM-MYCARENET" SV="1.6">decisionreference</ns2:cd>""" +
            """<ns2:content><ns2:id S="LOCAL" SV="1.0" SL="OAreferencesystemname">12345678901234567890</ns2:id></ns2:content></ns2:item>""" +
            "</ns2:transaction></ns2:folder></kmehrmessage></ns5:SendTransactionRequest>").toByteArray()

    /** The XPath column of BE-KERR-EAT3 v03r04 for CE 267-271, 274 and 279, verbatim. */
    private val decisionReferenceUrl =
        """*[local-name() = 'SendTransactionRequest']/*[local-name() = 'kmehrmessage']/*[local-name() = 'folder']/*[local-name() = 'transaction'][*[local-name() = 'cd'][text()="cgd"]]/*[local-name() = 'item'][*[local-name() = 'cd'][text()="decisionreference"]]/*[local-name() = 'content']/*[local-name() = 'id'][@SL="OAreferencesystemname"]"""

    /**
     * **CE 267 — "La référence de la décision médicale n'existe pas dans l'OA" — scenario 2 of the CIN
     * physiotherapist procedure `FR-MPTI-EAT3-KIN` V1.0.** The catalogue held none of the decision-reference
     * codes, so these rejections came back with the insurer's own description and no `uid`. Reaching the entry
     * takes both halves: the entry itself, and `nodeDescr` writing an id that carries an `SL` as `id[SL]`.
     */
    @Test
    fun aDecisionReferenceErrorReachesItsCatalogueEntry() {
        val error = service.errorsOf(
            listOf(acknowledgeError(code = "267", scheme = CDERRORMYCARENETschemes.CD_ERROR, url = decisionReferenceUrl)),
            cgdRequest()
        ).single()

        assertThat(error.uid).isEqualTo("167")
        assertThat(error.path).isEqualTo(
            "/SendTransactionRequest/kmehrmessage/folder/transaction[cgd]/item[decisionreference]/content/id[OAreferencesystemname]"
        )
        assertThat(error.msgFr).isEqualTo("La référence de la décision médicale n'existe pas dans l'OA")
        assertThat(error.value)
            .describedAs("the decision reference of our own request")
            .isEqualTo("12345678901234567890")
    }

    /**
     * **HR-Rail, OA 900, acceptance, 14/11/2026: the same CE 267, answered with the detail in clear.** The reply is
     * read by [EattestV3SendReplyReader] without unsealing, and goes through the very result building of a sealed
     * reply ([EattestV3ServiceImpl.sendAttestResultOf]): the caller gets a refusal on the decision reference, not an
     * error. The resource is the piece's `SendTransactionResponse`, compacted (see [EattestV3SendReplyReaderOfflineTest]);
     * its url is the insurer's own, `[1]` and `and text()=` included.
     */
    @Test
    fun aRefusalAnsweredInClearReachesTheCallerAsARefusal() {
        val kmehr = javaClass.getResourceAsStream("hr-rail-267-cleartext-send-transaction-response.xml")!!.readBytes()
        val reply = EattestV3SendReplyReader(
            unseal = { error("a detail in clear must never reach the unsealer") },
            verifyInnerXades = { _, _ -> error("no inner XAdES") },
            emptyReply = { IllegalStateException("not empty") },
            unreadableReply = { e, _ -> IllegalStateException("not unreadable", e) }
        ).read(be.fgov.ehealth.mycarenet.commons.core.v4.BlobType().apply { value = kmehr; contentEncoding = "none" })

        val result = service.sendAttestResultOf(reply, cgdRequest(), "<SendTransactionRequest/>", null, "20261114144008")

        assertThat(result.acknowledge!!.iscomplete).isFalse()
        val error = result.acknowledge!!.errors!!.single()
        assertThat(error.code).isEqualTo("267")
        assertThat(error.uid).isEqualTo("167")
        assertThat(error.path).isEqualTo(
            "/SendTransactionRequest/kmehrmessage/folder/transaction[cgd]/item[decisionreference]/content/id[OAreferencesystemname]"
        )
        assertThat(result.kmehrMessage).isEqualTo(kmehr)
        assertThat(result.xades).isNull()
        assertThat(result.mycarenetConversation!!.transactionResponse).contains("267")
    }

    /** Every decision-reference code of the procedure lands on its own entry, not on a neighbour's. */
    @Test
    fun eachDecisionReferenceCodeHasItsOwnEntry() {
        val uids = listOf("267", "268", "269", "270", "271", "274", "279").associateWith { code ->
            service.errorsOf(
                listOf(acknowledgeError(code = code, scheme = CDERRORMYCARENETschemes.CD_ERROR, url = decisionReferenceUrl)),
                cgdRequest()
            ).single().uid
        }
        assertThat(uids).containsExactlyInAnyOrderEntriesOf(
            mapOf("267" to "167", "268" to "168", "269" to "169", "270" to "170", "271" to "171", "274" to "174", "279" to "179")
        )
    }

    /** CE 280 — prescription unknown to the insurer — is located on the requestor item itself. */
    @Test
    fun anUnknownPrescriptionReachesTheRequestorEntry() {
        val url =
            """*[local-name() = 'SendTransactionRequest']/*[local-name() = 'kmehrmessage']/*[local-name() = 'folder']/*[local-name() = 'transaction'][*[local-name() = 'cd'][text()="cgd"]]/*[local-name() = 'item'][*[local-name() = 'cd'][text()="requestor"]]"""
        val error = service.errorsOf(
            listOf(acknowledgeError(code = "280", scheme = CDERRORMYCARENETschemes.CD_ERROR, url = url)),
            cgdRequest()
        ).single()

        assertThat(error.uid).isEqualTo("180")
        assertThat(error.path).isEqualTo("/SendTransactionRequest/kmehrmessage/folder/transaction[cgd]/item[requestor]")
    }

    /** CE 276 names a missing patientpaid: the parent resolves, the entry is reached, `value` stays empty. */
    @Test
    fun aMissingPatientPaidInTheCgdReachesItsEntryWithoutValue() {
        val url =
            """*[local-name() = 'SendTransactionRequest']/*[local-name() = 'kmehrmessage']/*[local-name() = 'folder']/*[local-name() = 'transaction'][*[local-name() = 'cd'][text()="cgd"]][not(*[local-name() = 'item'][*[local-name() = 'cd'][text()="patientpaid"]])]"""
        val error = service.errorsOf(
            listOf(acknowledgeError(code = "276", scheme = CDERRORMYCARENETschemes.CD_ERROR, url = url)),
            cgdRequest(withPatientPaid = false)
        ).single()

        assertThat(error.uid).isEqualTo("176")
        assertThat(error.path).isEqualTo("/SendTransactionRequest/kmehrmessage/folder/transaction[cgd]")
        assertThat(error.value).isNull()
    }
}
