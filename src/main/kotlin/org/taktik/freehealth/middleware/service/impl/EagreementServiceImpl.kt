package org.taktik.freehealth.middleware.service.impl

import org.taktik.connector.technical.ws.domain.withTransactionRequest
import be.cin.encrypted.BusinessContent
import be.cin.encrypted.EncryptedKnownContent
import be.cin.mycarenet.esb.common.v2.OrigineType
import be.cin.nip.async.generic.Confirm
import be.cin.nip.async.generic.Get
import be.cin.nip.async.generic.MsgQuery
import be.cin.nip.async.generic.Query
import be.cin.types.v1.DetailType
import be.cin.types.v1.DetailsType
import be.cin.types.v1.FaultType
import be.cin.types.v1.StringLangType
import be.fgov.ehealth.mycarenet.agreement.protocol.v2.*
import be.fgov.ehealth.mycarenet.agreement.protocol.v2.ObjectFactory
import be.fgov.ehealth.etee.crypto.utils.KeyManager
import be.fgov.ehealth.mycarenet.commons.core.v4.*
import be.fgov.ehealth.technicalconnector.signature.AdvancedElectronicSignatureEnumeration
import be.fgov.ehealth.technicalconnector.signature.SignatureBuilderFactory
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationError
import be.fgov.ehealth.technicalconnector.signature.domain.SignatureVerificationResult
import be.fgov.ehealth.technicalconnector.signature.transformers.EncapsulationTransformer
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.apache.commons.codec.binary.Base64
import org.apache.commons.lang3.StringUtils
import org.joda.time.DateTime
import org.json.JSONObject
import java.util.GregorianCalendar
import javax.xml.datatype.DatatypeFactory
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.taktik.connector.business.agreement.exception.AgreementBusinessConnectorException
import org.taktik.connector.business.domain.agreement.EAgreementResponse
import org.taktik.connector.business.genericasync.service.impl.GenAsyncServiceImpl
import org.taktik.connector.business.mycarenet.attest.domain.InputReference
import org.taktik.connector.business.mycarenetcommons.mapper.v4.BlobMapper
import org.taktik.connector.business.mycarenetdomaincommons.builders.BlobBuilderFactory
import org.taktik.connector.business.mycarenetdomaincommons.util.McnConfigUtil
import org.taktik.connector.business.mycarenetdomaincommons.util.PropertyUtil
import org.taktik.connector.business.mycarenetdomaincommons.util.WsAddressingUtil
import org.taktik.connector.technical.config.ConfigFactory
import org.taktik.connector.technical.exception.SoaErrorException
import org.taktik.connector.technical.exception.TechnicalConnectorException
import org.taktik.connector.technical.exception.TechnicalConnectorExceptionValues
import org.taktik.connector.technical.handler.domain.WsAddressingHeader
import org.taktik.connector.technical.idgenerator.IdGeneratorFactory
import org.taktik.connector.technical.service.etee.Crypto
import org.taktik.connector.technical.service.etee.CryptoFactory
import org.taktik.connector.technical.service.etee.domain.EncryptionToken
import org.taktik.connector.technical.service.keydepot.KeyDepotService
import org.taktik.connector.technical.service.keydepot.impl.KeyDepotManagerImpl
import org.taktik.connector.technical.service.sts.security.Credential
import org.taktik.connector.technical.service.sts.security.impl.KeyStoreCredential
import org.taktik.connector.technical.utils.CertificateParser
import org.taktik.connector.technical.utils.ConnectorXmlUtils
import org.taktik.connector.technical.utils.IdentifierType
import org.taktik.connector.technical.utils.MarshallerHelper
import org.taktik.freehealth.middleware.dao.User
import org.taktik.freehealth.middleware.domain.eAgreement.EAgreementBatchResponse
import org.taktik.freehealth.middleware.domain.eAgreement.EAgreementList
import org.taktik.freehealth.middleware.domain.eAgreement.EAgreementMessage
import org.taktik.freehealth.middleware.domain.memberdata.MdaStatus
import org.taktik.freehealth.middleware.dto.mycarenet.CommonOutput
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetConversation
import org.taktik.freehealth.middleware.dto.mycarenet.MycarenetError
import org.taktik.freehealth.middleware.exception.MissingTokenException
import org.taktik.freehealth.middleware.exception.UnauthorizedException
import org.taktik.freehealth.middleware.service.EagreementService
import org.taktik.freehealth.middleware.sentry.SentryReporter
import org.taktik.freehealth.middleware.service.STSService
import org.taktik.freehealth.middleware.web.controllers.EagreementController
import org.taktik.freehealth.utils.AsyncPayloadDecoder
import org.taktik.freehealth.utils.AsyncPayloadDecodingException
import org.taktik.icure.cin.saml.extensions.ResponseList
import org.taktik.icure.cin.saml.oasis.names.tc.saml._2_0.assertion.Assertion
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.StringWriter
import java.net.URI
import java.util.*
import jakarta.xml.bind.JAXBContext
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerException
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMResult
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import jakarta.xml.ws.soap.SOAPFaultException


@Service
class EagreementServiceImpl(private val stsService: STSService, private val keyDepotService: KeyDepotService) : EagreementService {
    private val agreementServiceV2: org.taktik.connector.business.agreementv2.service.AgreementService = org.taktik.connector.business.agreementv2.service.impl.AgreementServiceImpl()
    private val agreementServiceV1: org.taktik.connector.business.agreementv2.service.AgreementService = org.taktik.connector.business.agreement.service.impl.AgreementV1Bridge()

    /** `v1` (the physiotherapist contract, `MyCareNet-eAgreement_v1_1`) or `v2`; read per call, **`v1` when unset** (03/11/2026). */
    private fun agreementVersion(): String = agreementVersionOf(config.getProperty(AGREEMENT_VERSION_KEY))
    private val freehealthAgreementService: org.taktik.connector.business.agreementv2.service.AgreementService
        get() = if (agreementVersion() == "v1") agreementServiceV1 else agreementServiceV2
    private fun agreementEndpointKey(): String = if (agreementVersion() == "v1") "endpoint.agreement" else "endpoint.agreement2"

    private val keyDepotManager = KeyDepotManagerImpl.getInstance(keyDepotService)
    private val config = ConfigFactory.getConfigValidator(emptyList())
    private val genAsyncService = GenAsyncServiceImpl("eagreement")

    val agreementServiceUtils: EagreementServiceUtilsImpl = EagreementServiceUtilsImpl();

    companion object {
        /**
         * Value the CIN message definition (eAgreement **v2** workbook) mandates for the Detail's MessageVersion
         * attribute. **eAgreement v2 only**: commons v3, which v1 uses, has no such attribute, so it is never set on
         * the v1 path (and [org.taktik.connector.business.agreement.service.impl.AgreementV1Bridge] refuses it).
         */
        const val MESSAGE_VERSION = "V4"

        /** Selects the eAgreement web service: `v1` or `v2`. */
        const val AGREEMENT_VERSION_KEY = "endpoint.agreement.version"

        /**
         * The Detail's MessageVersion for the chosen service: `V4` on v2, and **none** on v1. `BlobBuilder.build(…, "3.0", …)`
         * already sets `"3.0"` on every blob, so leaving it alone on v1 is not enough: it must be cleared. Commons v3 has no
         * such attribute, and before the v2 port the v3 mapper dropped it silently. Measured on the dev, 03/11/2026: the v1
         * bridge refused the request with `cannot carry Detail/@MessageVersion`.
         */
        @JvmStatic
        fun detailMessageVersion(version: String): String? = if (version == "v1") null else MESSAGE_VERSION

        /**
         * **`v1` by default since 03/11/2026**: eHealth publishes « eAgreement V1 est destiné aux kinésithérapeutes », the
         * physiotherapist contract is `MyCareNet-eAgreement_v1_1`, and a physiotherapy `askAgreement` was measured end to
         * end over v1 that day (OA 100 answered what the MPTI manual expects for 6.1.1). `v2` only when asked for
         * explicitly; anything else — absent, blank, unknown — is `v1`.
         */
        @JvmStatic
        fun agreementVersionOf(value: String?): String = if (value?.trim()?.lowercase() == "v2") "v2" else "v1"

        /**
         * The request as it goes on the wire, for the conversation pieces. On v1 it is the v1 object the bridge builds,
         * marshalled again — what `GenericWsSender` sends — and not the v2 object the service builds, whose namespaces
         * (`protocol:v2`, `commons:v4`) never leave the connector.
         */
        @JvmStatic
        fun transactionRequestXml(version: String, request: be.fgov.ehealth.mycarenet.commons.protocol.v4.SendRequestType): String =
            if (version == "v1") org.taktik.connector.business.agreement.service.impl.AgreementV1Bridge.wireXml(request)
            else ConnectorXmlUtils.toString(request)

        /**
         * Routing reference date, per the CIN "Routing rules (kinés) V1.0" (12/07/2023, map "Routing mutations
         * accords"): claim-ask, claim-extend and claim-cancel use MIN(requested start date; today) — a request
         * for a period that began before a change of insurer must reach the former insurer. A cancel may target an
         * agreement that has already started (CIN business rules, UNAUTHORIZED_CLAIM_PREAUTHREF_NOT_CANCELLABLE: a
         * request filed the day before at the earliest is cancellable whatever its start date), so the start date of
         * the cancelled agreement matters there too. Without it, today. Every other operation uses today (consult,
         * complete; argue by-passes the filter through the insurer).
         */
        @JvmStatic
        fun routingReferenceDate(messageEventCode: String, agreementStartDate: DateTime?, now: DateTime): DateTime =
            if (messageEventCode in setOf("claim-ask", "claim-extend", "claim-cancel") &&
                agreementStartDate != null && agreementStartDate.isBefore(now)
            ) agreementStartDate else now

        /**
         * The first 8 hex digits of the SHA-256 of the business request: what the INFO log carries instead of the
         * Bundle, which holds the SSIN and the prescription PDF. Recompute it on `mycarenetConversation.businessRequest`
         * (UTF-8) to tie an archived answer to its log line.
         */
        @JvmStatic
        fun businessRequestDigest(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .take(4).joinToString("") { "%02x".format(it) }

        /**
         * Routing care receiver. The insurer is set whenever the caller gives one — with a registration number,
         * or with the SSIN alone: the routing rules use "NISS + N° mut" to by-pass the intermutualist filter for
         * claim-argue (towards the insurer that issued the WFI). It used to be set only with a registration
         * number, so an insurer given with an SSIN was silently dropped. The caller decides when to give one
         * (Kiné-Desk: never with an SSIN, except for argue).
         */
        @JvmStatic
        fun careReceiverFor(ssin: String?, io: String?, membership: String?): CareReceiverIdType =
            CareReceiverIdType().apply {
                ssin?.let { this.ssin = it }
                io?.let { mutuality = it }
                membership?.let { regNrWithMut = it }
            }
    }

    enum class RequestTypeEnum(val requestType: String) {
        ASK("claim-ask"),
        EXTEND("claim-extend"),
        ARGUE("claim-argue"),
        COMPLETE_AGREEMENT("claim-completeAgreement"),
        CANCEL("claim-cancel"),
        CONSULT_LIST("search-type")
    }

    enum class MessageEventSystemEnum(val eventSystem: String){
        MESSAGE_EVENTS("https://www.ehealth.fgov.be/standards/fhir/mycarenet/CodeSystem/message-events"),
        INTERACTION("http://hl7.org/fhir/restful-interaction")
    }

    private val log = LoggerFactory.getLogger(this.javaClass)

    /** One line at INFO that names the request without its content; the Bundle itself only at DEBUG. */
    private fun logBusinessRequest(operation: String, detailId: String, bytes: ByteArray) {
        log.info("eagreement {}: detailId={}, bundle={} bytes, sha256={}", operation, detailId, bytes.size, businessRequestDigest(bytes))
        log.debug("eagreement {} request: {}", operation, bytes.toString(Charsets.UTF_8))
    }

    private fun generateError(e: AgreementBusinessConnectorException, co: CommonOutput): EAgreementResponse {
        val error = EAgreementResponse()
        error.isAcknowledged = false
        error.errors = Arrays.asList(MycarenetError(code = e.errorCode, msgFr = e.message, msgNl = e.message))
        error.commonOutput = co
        return error
    }

    private fun generateError(e: SoaErrorException): EAgreementResponse {
        val error = EAgreementResponse()
        error.isAcknowledged = false
        error.errors = Arrays.asList(MycarenetError(code = e.errorCode, msgFr = e.message, msgNl = e.message))
        return error
    }


    override fun askAgreement(
        keystoreId: UUID,
        tokenId: UUID,
        passPhrase: String,
        requestType: RequestTypeEnum,
        hcpQuality: String,
        messageEventSystem: MessageEventSystemEnum,
        messageEventCode: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        patientSsin: String?,
        patientIo: String?,
        patientIoMembership: String?,
        pathologyStartDate: DateTime?,
        pathologyCode: String?,
        insuranceRef: String?,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        prescriberNihii: String?,
        prescriberFirstName: String?,
        prescriberLastName: String?,
        orgNihii: String?,
        organizationType: String?,
        prescription1: String?,
        prescription2: String?,
        agreementStartDate: DateTime?,
        agreementEndDate: DateTime?,
        agreementType: String?,
        numberOfSessionForPrescription1: Float?,
        numberOfSessionForPrescription2: Float?,
        sctCode: String?,
        prescriptionDate: DateTime?,
        sctDisplay: String?,
        attachments: List<EagreementController.Attachment>?
    ): EAgreementResponse? {
        val samlToken =
            stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
                ?: throw MissingTokenException("Cannot obtain token for Agreement operations")
        val keystore = stsService.getKeyStore(keystoreId, passPhrase)!!
        val credential = KeyStoreCredential(keystoreId, keystore, "authentication", passPhrase, samlToken.quality)
        val hokPrivateKeys = KeyManager.getDecryptionKeys(keystore, passPhrase.toCharArray())
        val crypto = CryptoFactory.getCrypto(credential, hokPrivateKeys)
        val detailId = "_" + IdGeneratorFactory.getIdGenerator("uuid").generateId()

        return extractEtk(credential)?.let {
            val requestBundleJSON = this.agreementServiceUtils.getBundleJSON(requestType, "Claim/Claim1", messageEventSystem, messageEventCode, patientFirstName, patientLastName, patientGender, patientSsin, patientIo, patientIoMembership, hcpNihii, hcpFirstName, hcpLastName, prescriberNihii, prescriberFirstName, prescriberLastName, orgNihii, organizationType, prescription1, prescription2, agreementStartDate, agreementEndDate, agreementType, numberOfSessionForPrescription1, numberOfSessionForPrescription2, insuranceRef, pathologyCode, pathologyStartDate, sctCode, sctDisplay, null, attachments, prescriptionDate) ?: throw IllegalArgumentException("Cannot load fhir")
            // One source for what is sealed and what is exposed as `businessRequest`: the same bytes by construction.
            val requestXml = transformXml(convertJsonObjectToXml(requestBundleJSON))

            var askAgreementRequest = AskAgreementRequest();
            askAgreementRequest.apply {
                val encryptedKnownContent = EncryptedKnownContent()
                encryptedKnownContent.replyToEtk = it.encoded
                val businessContent = BusinessContent().apply { id = detailId }
                encryptedKnownContent.businessContent = businessContent

                val byteArray = requestXml.toByteArray(Charsets.UTF_8)
                businessContent.value = byteArray

                logBusinessRequest("ask", detailId, byteArray)
                val xmlByteArray = handleEncryption(encryptedKnownContent, credential, crypto, detailId)

                val blob =
                    BlobBuilderFactory.getBlobBuilder("agreement")
                        .build(
                            xmlByteArray,
                            "none",
                            detailId,
                            "text/xml",
                            null as String?,
                            "3.0",
                            "encryptedForKnownBED"
                        )
                blob.messageName = "eAgreement-ask"
                blob.messageVersion = detailMessageVersion(agreementVersion())

                val principal = SecurityContextHolder.getContext().authentication?.principal as? User
                val packageInfo = McnConfigUtil.retrievePackageInfo("agreement", principal?.mcnLicense, principal?.mcnPassword, principal?.mcnPackageName)

                commonInput = CommonInputType().apply {
                    request =
                        RequestType()
                            .apply {
                                isIsTest = config.getProperty(agreementEndpointKey())?.contains("-acpt") ?: false
                            }
                    inputReference = InputReference().inputReference
                    origin = OriginType().apply {
                        `package` = PackageType().apply {
                            license = LicenseType().apply {
                                username = packageInfo.userName
                                password = packageInfo.password
                            }
                            name = ValueRefString().apply { value = packageInfo.packageName }
                        }
                        config.getProperty("mycarenet.${PropertyUtil.retrieveProjectNameToUse("agreement", "mycarenet.")}.site.id")?.let {
                            if (it.isNotBlank()) {
                                siteID = ValueRefString().apply { value = it }
                            }
                        }
                        careProvider = CareProviderType().apply {
                            nihii =
                                NihiiType().apply {
                                    quality = hcpQuality;
                                    value = ValueRefString().apply { value = hcpNihii }
                                }
                            physicalPerson = IdType().apply {
                                name = ValueRefString().apply { value = "$hcpFirstName $hcpLastName" }
                                ssin = ValueRefString().apply { value = hcpSsin }
                                nihii = NihiiType().apply {
                                    quality = hcpQuality;
                                    value = ValueRefString().apply { value = hcpNihii }
                                }
                            }
                        }
                    }
                }
                routing = RoutingType().apply {
                    careReceiver = careReceiverFor(patientSsin, patientIo, patientIoMembership)
                    // v4 types referenceDate as XMLGregorianCalendar, unlike v3's joda DateTime
                    referenceDate = GregorianCalendar().let { cal ->
                        cal.time = routingReferenceDate(messageEventCode, agreementStartDate, DateTime()).toDate()
                        DatatypeFactory.newInstance().newXMLGregorianCalendar(cal)
                    }
                }
                issueInstant = DateTime()
                this.detail = BlobMapper.mapBlobTypefromBlob(blob)
                this.id = IdGeneratorFactory.getIdGenerator("xsid").generateId()
            }

            try {
                val agreementResponse: AskAgreementResponse? =withTransactionRequest({ transactionRequestXml(agreementVersion(), askAgreementRequest) }, { requestXml }) {
                    freehealthAgreementService.askAgreement(samlToken, ObjectFactory().createAskAgreementRequest(askAgreementRequest).value)
                }

                val blobType = agreementResponse?.`return`?.detail
                val blob = BlobMapper.mapBlobfromBlobType(blobType!!)
                val unsealedData =
                    crypto.unseal(Crypto.SigningPolicySelector.WITHOUT_NON_REPUDIATION, blob.content).contentAsByte
                val decryptedKnownContent =
                    MarshallerHelper(EncryptedKnownContent::class.java, EncryptedKnownContent::class.java).toObject(
                        unsealedData)

                val xades = decryptedKnownContent!!.xades

                log.debug("eagreement response: {}", decryptedKnownContent.businessContent.value.toString(Charsets.UTF_8))

                val responseXML = decryptedKnownContent.businessContent.value.toString(Charsets.UTF_8)

                var commonOutput =
                    CommonOutput(
                        agreementResponse.`return`?.commonOutput?.inputReference,
                        agreementResponse.`return`?.commonOutput?.nipReference,
                        agreementResponse.`return`?.commonOutput?.outputReference
                    )

                var res = EAgreementResponse()
                res.isAcknowledged = true
                res.commonOutput = commonOutput
                res.mycarenetConversation = MycarenetConversation().apply {
                    transactionRequest = transactionRequestXml(agreementVersion(), askAgreementRequest)
                    transactionResponse = responseXML
                    agreementResponse.soapResponse?.writeTo(this.soapResponseOutputStream())
                    agreementResponse.soapRequest?.writeTo(this.soapRequestOutputStream())
                    businessRequest = requestXml
                }
                res.content = responseXML.toByteArray(Charsets.UTF_8)
                res.xades = xades
                return res;
            } catch (e: SoaErrorException) {
                throw TechnicalConnectorException(TechnicalConnectorExceptionValues.ERROR_WS, e, e.message)
            }
        }
    }

    override fun consultAgreementList(
        keystoreId: UUID,
        tokenId: UUID,
        passPhrase: String,
        requestType: RequestTypeEnum,
        hcpQuality: String,
        messageEventSystem: MessageEventSystemEnum,
        messageEventCode: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        patientSsin: String?,
        patientIo: String?,
        patientIoMembership: String?,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        subTypeCode: String,
        insuranceRef: String?,
        orgNihii: String?,
        organizationType: String?,
        agreementStartDate: DateTime?,
        agreementEndDate: DateTime?,
        agreementType: String?
    ): EAgreementResponse? {
        val samlToken =
            stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
                ?: throw MissingTokenException("Cannot obtain token for Agreement operations")
        val keystore = stsService.getKeyStore(keystoreId, passPhrase)!!
        val credential = KeyStoreCredential(keystoreId, keystore, "authentication", passPhrase, samlToken.quality)
        val hokPrivateKeys = KeyManager.getDecryptionKeys(keystore, passPhrase.toCharArray())
        val crypto = CryptoFactory.getCrypto(credential, hokPrivateKeys)
        val detailId = "_" + IdGeneratorFactory.getIdGenerator("uuid").generateId()

        return extractEtk(credential)?.let {
            val requestBundleJSON = createConsultAgreementBundle(
                requestType,
                messageEventSystem,
                messageEventCode,
                patientFirstName,
                patientLastName,
                patientGender,
                patientSsin,
                patientIo,
                patientIoMembership,
                insuranceRef,
                hcpNihii,
                hcpFirstName,
                hcpLastName,
                subTypeCode,
                orgNihii,
                organizationType,
                agreementStartDate,
                agreementEndDate,
                agreementType
            )
            val requestXml = transformXml(convertJsonObjectToXml(requestBundleJSON!!))

            var consultAgreementRequest = ConsultAgreementRequest()
            consultAgreementRequest.apply {
                val encryptedKnownContent = EncryptedKnownContent()
                encryptedKnownContent.replyToEtk = it.encoded
                val businessContent = BusinessContent().apply { id = detailId }
                encryptedKnownContent.businessContent = businessContent

                val byteArray = requestXml.toByteArray(Charsets.UTF_8)
                businessContent.value = byteArray

                logBusinessRequest("consult", detailId, byteArray)
                val xmlByteArray = handleEncryption(encryptedKnownContent, credential, crypto, detailId)

                val blob =
                    BlobBuilderFactory.getBlobBuilder("agreement")
                        .build(
                            xmlByteArray,
                            "none",
                            detailId,
                            "text/xml",
                            null as String?,
                            "3.0",
                            "encryptedForKnownBED"
                        )
                blob.messageName = "eAgreement-consult"
                blob.messageVersion = detailMessageVersion(agreementVersion())

                val principal = SecurityContextHolder.getContext().authentication?.principal as? User
                val packageInfo = McnConfigUtil.retrievePackageInfo("agreement", principal?.mcnLicense, principal?.mcnPassword, principal?.mcnPackageName)

                commonInput = CommonInputType().apply {
                    request =
                        RequestType()
                            .apply {
                                isIsTest = config.getProperty(agreementEndpointKey())?.contains("-acpt") ?: false
                            }
                    inputReference = InputReference().inputReference
                    origin = OriginType().apply {
                        `package` = PackageType().apply {
                            license = LicenseType().apply {
                                username = packageInfo.userName
                                password = packageInfo.password
                            }
                            name = ValueRefString().apply { value = packageInfo.packageName }
                        }
                        config.getProperty("mycarenet.${PropertyUtil.retrieveProjectNameToUse("agreement", "mycarenet.")}.site.id")?.let {
                            if (it.isNotBlank()) {
                                siteID = ValueRefString().apply { value = it }
                            }
                        }
                        careProvider = CareProviderType().apply {
                            nihii =
                                NihiiType().apply {
                                    quality = hcpQuality;
                                    value = ValueRefString().apply { value = hcpNihii }
                                }
                            physicalPerson = IdType().apply {
                                name = ValueRefString().apply { value = "$hcpFirstName $hcpLastName" }
                                ssin = ValueRefString().apply { value = hcpSsin }
                                nihii = NihiiType().apply {
                                    quality = hcpQuality;
                                    value = ValueRefString().apply { value = hcpNihii }
                                }
                            }
                        }
                    }
                }
                routing = RoutingType().apply {
                    careReceiver = careReceiverFor(patientSsin, patientIo, patientIoMembership)
                    // v4 types referenceDate as XMLGregorianCalendar, unlike v3's joda DateTime.
                    // Consult: « Date du jour » (CIN routing rules kiné V1.0).
                    referenceDate = GregorianCalendar().let { cal ->
                        cal.time = DateTime().toDate()
                        DatatypeFactory.newInstance().newXMLGregorianCalendar(cal)
                    }
                }
                issueInstant = DateTime()
                this.detail = BlobMapper.mapBlobTypefromBlob(blob)
                this.id = IdGeneratorFactory.getIdGenerator("xsid").generateId()
            }

            try {
                val consultAgreementResponse: ConsultAgreementResponse? = withTransactionRequest({ transactionRequestXml(agreementVersion(), consultAgreementRequest) }, { requestXml }) {
                    freehealthAgreementService.consultAgreement(samlToken, ObjectFactory().createConsultAgreementRequest(consultAgreementRequest).value)
                }

                val blobType = consultAgreementResponse?.`return`?.detail
                val blob = BlobMapper.mapBlobfromBlobType(blobType!!)
                val unsealedData =
                    crypto.unseal(Crypto.SigningPolicySelector.WITHOUT_NON_REPUDIATION, blob.content).contentAsByte
                val decryptedKnownContent =
                    MarshallerHelper(EncryptedKnownContent::class.java, EncryptedKnownContent::class.java).toObject(
                        unsealedData)

                val xades = decryptedKnownContent!!.xades

                log.debug("eagreement response: {}", decryptedKnownContent.businessContent.value.toString(Charsets.UTF_8))

                val responseXML = decryptedKnownContent.businessContent.value.toString(Charsets.UTF_8)

                var commonOutput =
                    CommonOutput(
                        consultAgreementResponse.`return`?.commonOutput?.inputReference,
                        consultAgreementResponse.`return`?.commonOutput?.nipReference,
                        consultAgreementResponse.`return`?.commonOutput?.outputReference
                    )

                var res = EAgreementResponse()
                res.isAcknowledged = true
                res.commonOutput = commonOutput
                res.mycarenetConversation = MycarenetConversation().apply {
                    // Upstream recorded the RESPONSE here; the piece is the request (03/11/2026).
                    transactionRequest = transactionRequestXml(agreementVersion(), consultAgreementRequest)
                    transactionResponse = responseXML
                    consultAgreementResponse.soapResponse?.writeTo(this.soapResponseOutputStream())
                    consultAgreementResponse.soapRequest?.writeTo(this.soapRequestOutputStream())
                    businessRequest = requestXml
                }
                res.content = responseXML.toByteArray(Charsets.UTF_8)
                res.xades = xades
                return res;
            } catch (e: SoaErrorException) {
                throw TechnicalConnectorException(TechnicalConnectorExceptionValues.ERROR_WS, e, e.message)
            }

        }
    }

    override fun getMessages(
        keystoreId: UUID,
        tokenId: UUID,
        passPhrase: String,
        hcpNihii: String,
        hcpSsin: String,
        hcpFirstName: String,
        hcpLastName: String,
        hcpQuality: String
    ): EAgreementList? {
        val samlToken = stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
            ?: throw MissingTokenException("Cannot obtain token for eAgreement asyn operations")
        val keystore = stsService.getKeyStore(keystoreId, passPhrase)!!
        val credential = KeyStoreCredential(keystoreId, keystore, "authentication", passPhrase, samlToken.quality)
        val hokPrivateKeys = KeyManager.getDecryptionKeys(keystore, passPhrase.toCharArray())
        val crypto = CryptoFactory.getCrypto(credential, hokPrivateKeys)

        val getHeader = WsAddressingHeader(URI("urn:be:cin:nip:async:generic:get:query")).apply {
            messageID = URI(IdGeneratorFactory.getIdGenerator("uuid").generateId())
            // CIN genericAsync catalogue §3.3.6: "Even if the Ws-addressing "To" header is required, its
            // value may be left empty." The handler writes <wsa:To/> for any non-null URI.
            to = URI("")
        }
        val replyToEtk = extractEtk(credential)?.encoded

        val get = Get().apply {
            this.replyToEtk = replyToEtk
            msgQuery = MsgQuery().apply {
                isInclude = true
                // ONE message per get. eAgreement responses are encryptedForKnownRecipient, and the CIN
                // genericAsync catalogue (§3.3.6, MsgQuery) sets the default to "1" when encrypted content
                // is possible -- "Use 1 to download the messages sequentially" -- and warns ("Encryption and
                // timeout") that encrypting large batches may delay the get significantly. Conformance, not
                // a cure: measured on 04/10/2026, Max=1 did not lift the 502 seen since 02/10.
                max = 1
                this.messageNames.addAll(
                    listOf(
                        "eAgreement-response"
                    )
                )
            }
            // No tACK requested. eAgreement requests go out synchronously (askAgreement & co. on the eHealth
            // web service), never through the GenAsync post, so this channel has no tACK of ours to fetch.
            // Requesting them anyway meant repeated gets without the confirm the catalogue requires
            // ("Repetitive call limitation", §3.3.6); @Include=false is the documented way to ask for none.
            tAckQuery = Query().apply {
                isInclude = false
            }
            origin = buildOriginType(hcpNihii, hcpFirstName, "physiotherapist", hcpSsin)
        }

        val response = genAsyncService.getRequest(samlToken, get, getHeader)
        val listOfEagreementDecryptedResponseContent : ArrayList<String> = arrayListOf()

        return try {
            EAgreementList(
                eAgreementMessageList = response.`return`.msgResponses?.map { msgResponse ->
                    // A message that cannot be decoded is reported on its own instead of failing the whole mailbox
                    try {
                        val decoded = AsyncPayloadDecoder.decodeDetailWithSeal(msgResponse.detail, crypto)
                        val decryptedPayload = decoded.payload
                        val decryptedPayloadXml: String? = String(decryptedPayload, Charsets.UTF_8)
                        val responseList = AsyncPayloadDecoder.unmarshal(decryptedPayload, ResponseList::class.java)
                        listOfEagreementDecryptedResponseContent.add(ConnectorXmlUtils.toString(responseList))
                        val mappedEagreementResponses = responseList.responses.map {
                            EAgreementBatchResponse(
                                status = MdaStatus(
                                    it.status.statusCode?.value,
                                    it.status.statusCode?.statusCode?.value
                                ),
                                errors = it.status?.statusDetail?.anies?.map {
                                    FaultType().apply {
                                        faultCode = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "FaultCode").item(0)?.textContent
                                        faultSource = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "FaultSource").item(0)?.textContent
                                        message = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "Message").item(0)?.let {
                                            StringLangType().apply {
                                                value = it.textContent
                                                lang = it.attributes.getNamedItem("lang")?.textContent
                                            }
                                        }

                                        it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "Detail").let {
                                            if (it.length > 0) {
                                                details = DetailsType()
                                            }
                                            for (i in 0 until it.length) {
                                                details.details.add(DetailType().apply {
                                                    it.item(i).let {
                                                        detailCode = (it as Element).getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "DetailCode").item(0)?.textContent
                                                        detailSource = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "DetailSource").item(0)?.textContent
                                                        location = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "Location").item(0)?.textContent
                                                        message = it.getElementsByTagNameWithOrWithoutNs("urn:be:cin:types:v1", "Message").item(0)?.let {
                                                            StringLangType().apply {
                                                                value = it.textContent
                                                                lang = it.attributes.getNamedItem("lang")?.textContent
                                                            }
                                                        }
                                                    }
                                                })
                                            }
                                        }
                                    }
                                },
                                issueInstant = it.issueInstant,
                                inResponseTo = it.inResponseTo,
                                issuer = it.issuer?.value,
                                responseId = it.id,
                                assertions = it.anies.map{
                                    MarshallerHelper(Assertion::class.java, Assertion::class.java).toObject(it)
                                },
                                value = it.anies.firstOrNull { element ->
                                    (element.localName ?: element.nodeName.substringAfter(':', element.nodeName)) == "Bundle"
                                }?.let { bundleElement -> ConnectorXmlUtils.toString(bundleElement) } ?: decryptedPayloadXml
                            )
                        }
                        EAgreementMessage(
                            commonOutput = CommonOutput(
                                inputReference = msgResponse.commonOutput.inputReference,
                                outputReference = msgResponse.commonOutput.outputReference,
                                nipReference = msgResponse.commonOutput.nipReference
                            ),
                                errors = null,
                                genericErrors = null,
                                reference = msgResponse.detail.reference,
                                appliesTo = null,
                                complete = null,
                                io = null,
                            xades = decoded.xades,
                            xadesT = msgResponse.xadesT?.value,
                            eagreementResponse = if (mappedEagreementResponses.isNotEmpty()) {
                                mappedEagreementResponses
                            } else {
                                decryptedPayloadXml?.let { listOf(EAgreementBatchResponse(value = it)) } ?: emptyList()
                            }
                        )
                    } catch (e: Exception) {
                        val stage = (e as? AsyncPayloadDecodingException)?.stage ?: "map response"
                        SentryReporter.asyncDecodingFailure("eagreement-async", stage, e)
                        log.error("Cannot decode eAgreement async message reference=${msgResponse.detail?.reference} messageName=${msgResponse.detail?.messageName} contentType=${msgResponse.detail?.contentType} contentEncoding=${msgResponse.detail?.contentEncoding} contentEncryption=${msgResponse.detail?.contentEncryption} nipReference=${msgResponse.commonOutput?.nipReference} at stage [$stage], payload head: ${(e as? AsyncPayloadDecodingException)?.payloadHead}", e)
                        EAgreementMessage(
                            commonOutput = CommonOutput(
                                inputReference = msgResponse.commonOutput?.inputReference,
                                outputReference = msgResponse.commonOutput?.outputReference,
                                nipReference = msgResponse.commonOutput?.nipReference
                            ),
                            genericErrors = listOf(FaultType().apply {
                                faultCode = "DECODING_ERROR"
                                faultSource = e.message
                            }),
                            reference = msgResponse.detail?.reference
                        )
                    }
                },
                mycarenetConversation = MycarenetConversation().apply {
                    this.transactionRequest = MarshallerHelper(Get::class.java, Get::class.java).toXMLByteArray(get).toString(kotlin.text.Charsets.UTF_8)
                    this.transactionResponse = MarshallerHelper(be.cin.nip.async.generic.GetResponse::class.java, be.cin.nip.async.generic.GetResponse::class.java).toXMLByteArray(response).toString(
                        Charsets.UTF_8)
                    response?.soapResponse?.writeTo(this.soapResponseOutputStream())
                    soapRequest = MarshallerHelper(Get::class.java, Get::class.java).toXMLByteArray(get).toString(Charsets.UTF_8)
                    this.decryptedResponseContent = listOfEagreementDecryptedResponseContent
                },
                date = null,
                genericErrors = null
            )
        }catch (e:SOAPFaultException){
            return EAgreementList(
                mycarenetConversation = MycarenetConversation().apply {
                    this.transactionRequest = MarshallerHelper(Get::class.java, Get::class.java).toXMLByteArray(get).toString(kotlin.text.Charsets.UTF_8)
                    this.transactionResponse = MarshallerHelper(be.cin.nip.async.generic.GetResponse::class.java, be.cin.nip.async.generic.GetResponse::class.java).toXMLByteArray(response).toString(
                        Charsets.UTF_8)
                    response?.soapResponse?.writeTo(this.soapResponseOutputStream())
                    soapRequest = MarshallerHelper(Get::class.java, Get::class.java).toXMLByteArray(get).toString(Charsets.UTF_8)
                    this.decryptedResponseContent = listOfEagreementDecryptedResponseContent
                },
                date = null,
                eAgreementMessageList =  null,
                genericErrors = listOf(FaultType().apply {
                    faultSource = e.message
                    faultCode = e.fault?.faultCode
                })
            )
        }
    }

    override fun confirmMessages(
        keystoreId: UUID,
        tokenId: UUID,
        passPhrase: String,
        hcpQuality: String?,
        hcpNihii: String,
        hcpSsin: String?,
        hcpFirstName: String,
        hcpLastName: String,
        eAgreementMessagesReference: List<String>
    ): Boolean? {
        if (eAgreementMessagesReference.isEmpty()) {
            return true
        }

        val samlToken =
            stsService.getSAMLToken(tokenId, keystoreId, passPhrase)
                ?: throw MissingTokenException("Cannot obtain token for eAgreement operations")

        val confirmheader = WsAddressingUtil.createHeader("", "urn:be:cin:nip:async:generic:confirm:hash")

        val confirm = Confirm()
        confirm.origin = buildOriginType(hcpNihii, hcpFirstName, hcpQuality ?: samlToken.quality, hcpSsin)
        confirm.msgRefValues.addAll(eAgreementMessagesReference)

        genAsyncService.confirmRequest(samlToken, confirm, confirmheader)

        return true
    }

    private fun buildOriginType(hcpNihii: String, hcpName: String, hcpQuality: String, hcpSsin: String?): OrigineType =
        OrigineType().apply {
            val principal = SecurityContextHolder.getContext().authentication?.principal as? User
            `package` = be.cin.mycarenet.esb.common.v2.PackageType().apply {
                name = be.cin.mycarenet.esb.common.v2.ValueRefString().apply { value = config.getProperty("genericasync.eagreement.package.name") }
                license = be.cin.mycarenet.esb.common.v2.LicenseType().apply {
                    // Same resolution order as every other flow: the authenticated user's licence
                    // when there is one, the configured licence otherwise.
                    username = principal?.mcnLicense
                        ?: config.getProperty("genericasync.eagreement.package.license.username")
                        ?: throw UnauthorizedException("No MCN license found")
                    password = principal?.mcnPassword
                        ?: config.getProperty("genericasync.eagreement.package.license.password")
                        ?: throw UnauthorizedException("No MCN license found")
                }
            }
            careProvider = be.cin.mycarenet.esb.common.v2.CareProviderType().apply {
                this.nihii = be.cin.mycarenet.esb.common.v2.NihiiType().apply {
                    quality = hcpQuality
                    value = be.cin.mycarenet.esb.common.v2.ValueRefString().apply { value = hcpNihii }
                }

                physicalPerson = be.cin.mycarenet.esb.common.v2.IdType().apply {
                    hcpSsin?.let {
                        ssin = be.cin.mycarenet.esb.common.v2.ValueRefString().apply {
                            value = hcpSsin;
                        }
                    }
                }


            }
        }

    fun transformElement(element: Element, doc: Document) {
        val nodeList = element.childNodes
        for (i in 0 until nodeList.length) {
            val node = nodeList.item(i)
            if (node is Element) {
                transformElement(node, doc)
            }
        }
        if (element.childNodes.length == 1 && element.firstChild.nodeType == Node.TEXT_NODE) {
            val textContent = element.textContent
            element.textContent = "" // Clear the current text content
            element.setAttribute("value", textContent)
        }
    }


    // TODO check if this is needed. This transform request the same way we receive response : <xmlTag value="hello"/> instead of <xmlTag>hello</xmlTag>
    fun transformXml(inputXml: String): String {
        // Parse the XML
        val dbFactory = DocumentBuilderFactory.newInstance()
        val dBuilder = dbFactory.newDocumentBuilder()
        val originalDoc = dBuilder.parse(inputXml.byteInputStream())

        // Transform the document
        val rootElement = originalDoc.documentElement
        rootElement.setAttribute("xmlns", "http://hl7.org/fhir")
        transformElement(rootElement, originalDoc)

        // Convert the document back to a string
        val transformerFactory = TransformerFactory.newInstance()
        val transformer = transformerFactory.newTransformer()
        val domSource = DOMSource(originalDoc)
        val writer = StringWriter()
        val result = StreamResult(writer)
        transformer.transform(domSource, result)

        return writer.toString()
    }

    fun convertJsonObjectToXml(jsonObject: ObjectNode): String {
        val xmlBuilder = java.lang.StringBuilder()
        xmlBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        xmlBuilder.append(convertElement(jsonObject.get("Bundle"), "Bundle"))
        return xmlBuilder.toString()
    }

    private fun convertElement(jsonNode: JsonNode, elementName: String): String? {
        if (jsonNode.isValueNode || jsonNode.isNull) {
            return String.format("<%s>%s</%s>", elementName, jsonNode.asText(), elementName)
        } else if (jsonNode.isObject) {
            val elementBuilder = java.lang.StringBuilder()
            elementBuilder.append(String.format("<%s>", elementName))
            jsonNode.fields().forEach { (key, value) ->
                elementBuilder.append(convertElement(value, key))
            }
            elementBuilder.append(String.format("</%s>", elementName))
            return elementBuilder.toString()
        } else if (jsonNode.isArray) {
            val arrayBuilder = java.lang.StringBuilder()
            jsonNode.forEach { item ->
                arrayBuilder.append(convertElement(item, elementName))
            }
            return arrayBuilder.toString()
        }
        return ""
    }

    fun createConsultAgreementBundle(
        requestType: RequestTypeEnum,
        messageEventSystem: MessageEventSystemEnum,
        messageEventCode: String,
        patientFirstName: String,
        patientLastName: String,
        patientGender: String,
        patientSsin: String?,
        patientIo: String?,
        patientIoMembership: String?,
        insuranceRef: String?,
        hcpNihii: String,
        hcpFirstName: String,
        hcpLastName: String,
        subTypeCode: String,
        orgNihii: String?,
        organizationType: String?,
        agreementStartDate: DateTime?,
        agreementEndDate: DateTime?,
        agreementType: String?
    ): ObjectNode?{
        return this.agreementServiceUtils.getBundleJSON(requestType, "Parameters/Parameters1", messageEventSystem, messageEventCode, patientFirstName, patientLastName, patientGender, patientSsin, patientIo, patientIoMembership, hcpNihii, hcpFirstName, hcpLastName, null, null, null, orgNihii, organizationType, null, null, agreementStartDate, agreementEndDate, agreementType, null, null, insuranceRef, null, null, null, null, subTypeCode, attachments = null, prescriptionDate = null) ?: throw IllegalArgumentException("Cannot load fhir")
    }

    private fun extractEtk(cred: KeyStoreCredential): EncryptionToken? {
        val parser = CertificateParser(cred.certificate)
        if (parser.identifier != null && !StringUtils.isEmpty(parser.id) && StringUtils.isNumeric(parser.id)) {
            try {
                return KeyDepotManagerImpl.getInstance(keyDepotService)
                    .getEtk(parser.identifier, java.lang.Long.parseLong(parser.id), parser.application, cred.keystoreId, false)
            } catch (ex: NumberFormatException) {
                log.error(TechnicalConnectorExceptionValues.ERROR_ETK_NOTFOUND.message)
                throw TechnicalConnectorException(TechnicalConnectorExceptionValues.ERROR_ETK_NOTFOUND, ex)
            }
        } else {
            log.error(TechnicalConnectorExceptionValues.ERROR_ETK_NOTFOUND.message)
            throw TechnicalConnectorException(TechnicalConnectorExceptionValues.ERROR_ETK_NOTFOUND)
        }
    }

    private fun extractErrors(jsonObject: JSONObject): Set<MycarenetError> {
        val errors = mutableSetOf<MycarenetError>()
        val entries = jsonObject.getJSONObject("Bundle").getJSONArray("entry")

        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val resource = entry.getJSONObject("resource")

            if (resource.has("OperationOutcome")) {
                val operationOutcome = resource.getJSONObject("OperationOutcome")
                if (operationOutcome.has("issue")) {
                    val issue = operationOutcome.getJSONObject("issue")
                    if (issue.has("severity") && issue.getJSONObject("severity").getString("value") == "error") {
                        val errorCode = issue.getJSONObject("details").getJSONObject("coding").getJSONObject("code").getString("value")
                        errors.add(MycarenetError(code = errorCode))
                    }
                }
            }
        }

        return errors
    }

    private fun handleEncryption(
        request: EncryptedKnownContent,
        credential: Credential,
        crypto: Crypto,
        detailId: String
    ): ByteArray? {
        val marshaller = JAXBContext.newInstance(request.javaClass).createMarshaller()
        val res = DOMResult()

        marshaller.marshal(request, res)

        val doc = res.node as Document

        val nodes = doc.getElementsByTagNameNS("urn:be:cin:encrypted", "EncryptedKnownContent")
        val content = toStringOmittingXmlDeclaration(nodes)
        val builder = SignatureBuilderFactory.getSignatureBuilder(AdvancedElectronicSignatureEnumeration.XAdES)
        val options = HashMap<String, Any>()
        val tranforms = ArrayList<String>()
        tranforms.add("http://www.w3.org/2000/09/xmldsig#base64")
        tranforms.add("http://www.w3.org/2001/10/xml-exc-c14n#")
        options.put("transformerList", tranforms)
        options.put("baseURI", detailId)
        options.put("encapsulate", true)
        options.put("encapsulate-transformer", EncapsulationTransformer { signature ->
            val result = signature.ownerDocument.createElementNS("urn:be:cin:encrypted", "Xades")
            result.textContent = Base64.encodeBase64String(ConnectorXmlUtils.toByteArray(signature))
            result
        })
        val encryptedKnownContent = builder.sign(credential, content.toByteArray(charset("UTF-8")), options)
        return crypto.seal(
            Crypto.SigningPolicySelector.WITH_NON_REPUDIATION,
            KeyDepotManagerImpl.getInstance(keyDepotService).getEtkSet(
                IdentifierType.CBE,
                820563481L,
                "MYCARENET",
                null,
                false
            ),
            encryptedKnownContent
        )
    }

    @Throws(TransformerException::class)
    private fun toStringOmittingXmlDeclaration(nodes: NodeList): String {
        val sb = StringBuilder()
        val tf = TransformerFactory.newInstance()
        val serializer = tf.newTransformer()
        serializer.setOutputProperty("omit-xml-declaration", "yes")

        for (i in 0 until nodes.length) {
            val sw = StringWriter()
            serializer.transform(DOMSource(nodes.item(i)), StreamResult(sw))
            sb.append(sw.toString())
        }

        return sb.toString()
    }

    private fun Element.getElementsByTagNameWithOrWithoutNs(ns: String, name: String): NodeList {
        return this.getElementsByTagNameNS(ns, name).let { if (it.length > 0) it else this.getElementsByTagName(name) }
    }
}

